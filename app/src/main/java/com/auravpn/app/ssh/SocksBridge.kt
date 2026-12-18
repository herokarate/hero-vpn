package com.auravpn.app.ssh

import com.auravpn.app.ui.L10n

import com.auravpn.app.data.SshProfile
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * جسر SOCKS5 محلي (127.0.0.1، منفذ عشوائي) يحوّل طلبات hev-socks5-tunnel
 * إلى قنوات SSH: TCP عبر direct-tcpip، وUDP عبر badvpn-udpgw داخل SSH.
 * إن غاب udpgw على السيرفر، يُحوَّل DNS إلى TCP عبر SSH حتى لا يموت
 * التصفح، وتُسقَط بقية UDP مع تنبيه في السجل.
 */
class SocksBridge(
    private val connection: SshTcpOpener,
    private val profile: SshProfile,
    private val log: (String) -> Unit,
    private val traffic: (rxDelta: Long, txDelta: Long) -> Unit,
    private val socksUsername: String = "",
    private val socksPassword: String = ""
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val pool = java.util.concurrent.ThreadPoolExecutor(
        8, 128, 60, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue(256)
    ) { r -> Thread(r, "hero-socks").apply { isDaemon = true } }

    val port: Int get() = serverSocket?.localPort ?: 0

    // حالة udpgw
    @Volatile private var udpgwChannel: TcpChannel? = null
    @Volatile private var udpgwUnavailable = false
    private val udpgwLock = Any()
    private val nextConId = AtomicInteger(1)
    private data class UdpTarget(
        val socket: DatagramSocket,
        val clientAddress: InetAddress,
        val clientPort: Int,
        val lastSeenMs: Long = System.currentTimeMillis()
    )
    private val udpTargets = ConcurrentHashMap<Int, UdpTarget>()
    private val conIdByFlow = ConcurrentHashMap<String, Int>()
    @Volatile private var udpDropLogged = false

    fun start(): Int {
        val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        serverSocket = server
        running.set(true)
        pool.execute {
            while (running.get()) {
                val client = try {
                    server.accept()
                } catch (e: Exception) {
                    break
                }
                runCatching { pool.execute { handleClient(client) } }.onFailure { runCatching { client.close() } }
            }
        }
        return server.localPort
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        runCatching { udpgwChannel?.close() }
        udpgwChannel = null
        udpTargets.clear()
        conIdByFlow.clear()
        pool.shutdownNow()
    }

    private fun handleClient(client: Socket) {
        try {
            client.tcpNoDelay = true
            val input = client.getInputStream()
            val output = client.getOutputStream()
            if (!Socks5Protocol.handleGreeting(input, output, socksUsername, socksPassword)) {
                client.close()
                return
            }
            val request = Socks5Protocol.readRequest(input)
            when (request.command) {
                Socks5Protocol.CMD_CONNECT -> handleConnect(client, request, output)
                Socks5Protocol.CMD_UDP_ASSOCIATE -> handleUdpAssociate(client, output)
                else -> {
                    Socks5Protocol.writeFailure(output)
                    client.close()
                }
            }
        } catch (e: Exception) {
            runCatching { client.close() }
        }
    }

    private fun handleConnect(client: Socket, request: SocksRequest, output: OutputStream) {
        val channel = try {
            connection.openTcp(request.host, request.port)
        } catch (e: Exception) {
            runCatching { Socks5Protocol.writeFailure(output) }
            runCatching { client.close() }
            return
        }
        Socks5Protocol.writeSuccess(output, "127.0.0.1", 0)
        val clientIn = client.getInputStream()
        val clientOut = client.getOutputStream()
        val up = pool.submit {
            pump(clientIn, channel.output) { n -> traffic(0, n) }
            channel.close()
            runCatching { client.close() }
        }
        pump(channel.input, clientOut) { n -> traffic(n, 0) }
        channel.close()
        runCatching { client.close() }
        runCatching { up.cancel(true) }
    }

    private fun pump(input: InputStream, output: OutputStream, count: (Long) -> Unit) {
        val buffer = ByteArray(32 * 1024)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                output.write(buffer, 0, read)
                output.flush()
                count(read.toLong())
            }
        } catch (e: Exception) {
            // إغلاق طبيعي عند فصل أي طرف
        }
    }

    private fun handleUdpAssociate(control: Socket, output: OutputStream) {
        val udp = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        Socks5Protocol.writeSuccess(output, "127.0.0.1", udp.localPort)
        val receiver = pool.submit {
            val buffer = ByteArray(64 * 1024)
            while (running.get() && !udp.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    udp.receive(packet)
                } catch (e: Exception) {
                    break
                }
                val parsed = runCatching {
                    Socks5Protocol.parseUdpPacket(packet.data, packet.length)
                }.getOrNull() ?: continue
                traffic(0, parsed.payload.size.toLong())
                forwardUdp(udp, packet.address, packet.port, parsed)
            }
        }
        // نبقي الارتباط حياً ما دام اتصال التحكم مفتوحاً
        try {
            val buffer = ByteArray(512)
            while (control.getInputStream().read(buffer) >= 0) {
                // لا بيانات متوقعة على قناة التحكم
            }
        } catch (e: Exception) {
            // أُغلق التحكم
        }
        runCatching { udp.close() }
        receiver.cancel(true)
        runCatching { control.close() }
    }

    private fun pruneUdpFlows() {
        val now = System.currentTimeMillis()
        val stale = udpTargets.entries.filter { now - it.value.lastSeenMs > 120_000 }
        stale.forEach { (id, _) ->
            udpTargets.remove(id)
            conIdByFlow.entries.removeIf { it.value == id }
        }
        while (udpTargets.size >= 4096) {
            val oldest = udpTargets.entries.minByOrNull { it.value.lastSeenMs } ?: break
            udpTargets.remove(oldest.key)
            conIdByFlow.entries.removeIf { it.value == oldest.key }
        }
    }

    private fun forwardUdp(
        socket: DatagramSocket,
        clientAddress: InetAddress,
        clientPort: Int,
        packet: SocksUdpPacket
    ) {
        if (packet.port == 53 && !ensureUdpgw()) {
            dnsOverTcp(socket, clientAddress, clientPort, packet)
            return
        }
        if (!ensureUdpgw()) {
            if (!udpDropLogged) {
                udpDropLogged = true
                log(L10n.t("تنبيه: udpgw غير متاح على السيرفر؛ UDP (ألعاب/مكالمات) لن يعمل، وDNS يُحوَّل عبر TCP"))
            }
            return
        }
        val flowKey = "${clientAddress.hostAddress}:$clientPort>${packet.host}:${packet.port}"
        pruneUdpFlows()
        val existing = conIdByFlow[flowKey]
        val isNew = existing == null
        val conId = existing ?: run {
            var candidate = nextConId.getAndIncrement() and 0xFFFF
            var guard = 0
            while ((candidate == 0 || udpTargets.containsKey(candidate)) && guard++ < 65536) {
                candidate = nextConId.getAndIncrement() and 0xFFFF
            }
            if (guard >= 65536) return
            conIdByFlow[flowKey] = candidate
            candidate
        }
        udpTargets[conId] = UdpTarget(socket, clientAddress, clientPort)
        // udpgw يقبل عناوين IP فقط؛ أسماء النطاقات في UDP نادرة (hev يمرر IP)
        val ip = runCatching { InetAddress.getByName(packet.host).hostAddress }
            .getOrNull() ?: return
        val flags = if (isNew) UdpgwProtocol.FLAG_REBIND else 0
        val frame = try {
            UdpgwProtocol.encodeFrame(flags, conId, ip, packet.port, packet.payload)
        } catch (e: Exception) {
            return
        }
        synchronized(udpgwLock) {
            try {
                udpgwChannel?.output?.write(frame)
                udpgwChannel?.output?.flush()
            } catch (e: Exception) {
                udpgwUnavailable = true
                runCatching { udpgwChannel?.close() }
                udpgwChannel = null
            }
        }
    }

    private fun ensureUdpgw(): Boolean {
        if (udpgwUnavailable) return false
        if (udpgwChannel != null) return true
        synchronized(udpgwLock) {
            if (udpgwChannel != null) return true
            if (udpgwUnavailable) return false
            return try {
                val channel = connection.openTcp(profile.udpgwHost, profile.udpgwPort)
                udpgwChannel = channel
                pool.execute { udpgwReader(channel) }
                pool.execute { udpgwKeepalive(channel) }
                log(L10n.t("قناة UDP (udpgw) جاهزة"))
                true
            } catch (e: Exception) {
                udpgwUnavailable = true
                false
            }
        }
    }

    private fun udpgwReader(channel: TcpChannel) {
        val input = channel.input
        try {
            while (running.get()) {
                val lenBytes = readExactly(input, 2) ?: break
                val length = (lenBytes[0].toInt() and 0xFF) or
                    ((lenBytes[1].toInt() and 0xFF) shl 8)
                if (length <= 0 || length > 65535) break
                val body = readExactly(input, length) ?: break
                val decoded = runCatching {
                    UdpgwProtocol.decodeFrame(lenBytes + body, 2 + body.size)
                }.getOrNull() ?: continue
                if (decoded.isKeepalive) continue
                val target = udpTargets[decoded.conid] ?: continue
                val wrapped = Socks5Protocol.buildUdpPacket(
                    decoded.ip, decoded.port, decoded.payload
                )
                traffic(decoded.payload.size.toLong(), 0)
                runCatching {
                    target.socket.send(
                        DatagramPacket(
                            wrapped, wrapped.size,
                            target.clientAddress, target.clientPort
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // انتهت القناة
        }
        synchronized(udpgwLock) {
            if (udpgwChannel === channel) udpgwChannel = null
        }
        runCatching { channel.close() }
        if (running.get()) {
            udpgwUnavailable = true
            log(L10n.t("انقطعت قناة udpgw؛ سيُحوَّل DNS عبر TCP"))
        }
    }

    private fun udpgwKeepalive(channel: TcpChannel) {
        while (running.get() && udpgwChannel === channel) {
            try {
                Thread.sleep(20_000)
                val frame = UdpgwProtocol.encodeKeepalive()
                synchronized(udpgwLock) {
                    channel!!.output.write(frame)
                    channel!!.output.flush()
                }
            } catch (e: Exception) {
                break
            }
        }
    }

    /** DNS عبر TCP داخل SSH عندما لا يوجد udpgw */
    private fun dnsOverTcp(
        socket: DatagramSocket,
        clientAddress: InetAddress,
        clientPort: Int,
        packet: SocksUdpPacket
    ) {
        pool.execute {
            var channel: TcpChannel? = null
            try {
                val dnsServer = profile.dns.firstOrNull { it.contains('.') }
                    ?: packet.host
                channel = connection.openTcp(dnsServer, 53)
                channel!!.output.write(
                    byteArrayOf(
                        (packet.payload.size shr 8).toByte(),
                        packet.payload.size.toByte()
                    )
                )
                channel!!.output.write(packet.payload)
                channel!!.output.flush()
                val lenBytes = readExactlyTimed(channel!!, 2)
                if (lenBytes != null) {
                    val length = ((lenBytes[0].toInt() and 0xFF) shl 8) or
                        (lenBytes[1].toInt() and 0xFF)
                    val response = if (length in 1..65535) readExactlyTimed(channel!!, length) else null
                    if (response != null) {
                        val wrapped = Socks5Protocol.buildUdpPacket(
                            packet.host, packet.port, response
                        )
                        traffic(response.size.toLong(), 0)
                        socket.send(
                            DatagramPacket(
                                wrapped, wrapped.size, clientAddress, clientPort
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                // فشل DNS لهذه المحاولة؛ النظام سيعيد المحاولة
            } finally {
                runCatching { channel?.close() }
            }
        }
    }

    private fun readExactlyTimed(channel: TcpChannel, count: Int): ByteArray? {
        val future = pool.submit<ByteArray?> { readExactly(channel.input, count) }
        return try {
            future.get(5, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: Exception) {
            runCatching { channel.close() }
            future.cancel(true)
            null
        }
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray? {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) return null
            offset += read
        }
        return buffer
    }
}
