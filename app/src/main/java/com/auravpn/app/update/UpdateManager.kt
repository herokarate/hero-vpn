package com.auravpn.app.update

import com.auravpn.app.ui.L10n

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

/**
 * جانب أندرويد من التحديث التلقائي: جلب أحدث إصدار من GitHub،
 * تنزيل APK بأمان مع تقدم وإلغاء، ثم فتح مثبّت النظام.
 *
 * الأمان:
 * - HTTPS فقط، وكل إعادة توجيه تُفحص يدوياً: الوجهة يجب أن تبقى
 *   على نطاقات GitHub الرسمية (انظر [UpdateChecker.isTrustedGithubUrl]).
 * - حجم الملف المنزَّل يجب أن يطابق حجم الأصل المعلن، وبصمة
 *   SHA-256 تُتحقق إن أعلنها GitHub أو ملاحظات الإصدار.
 * - التثبيت فوق النسخة الحالية: أندرويد نفسه يرفض أي APK موقّع
 *   بمفتاح مختلف عن مفتاح النسخة المثبتة، فلا يمكن استبدال
 *   التطبيق بنسخة مزيفة عبر هذا المسار.
 * - الفحص طلب GET عام بلا أي بيانات مستخدم أو بروفايلات، ولا
 *   يُسجَّل أي رابط أو سر في السجل.
 *
 * كل الدوال الشبكية تُستدعى من خيط IO، ورسائل الأخطاء عربية
 * ولا تحتوي روابط أو نصوص استثناءات أصلية.
 */
object UpdateManager {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_REDIRECTS = 5

    /** إصدار التطبيق المثبت حالياً كما يعلنه النظام. */
    fun currentVersion(context: Context): UpdateChecker.AppVersion? {
        val name = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager
                .getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()
        return UpdateChecker.parseVersion(name)
    }

    /** معماريات الجهاز بترتيب تفضيله، لاختيار أصل APK المناسب. */
    fun supportedAbis(): List<String> =
        Build.SUPPORTED_ABIS?.toList().orEmpty()

    /**
     * يجلب أحدث إصدار منشور من GitHub Releases API.
     * يرمي IllegalArgumentException برسالة عربية عند أي فشل.
     */
    fun fetchLatestRelease(currentVersionName: String): UpdateChecker.GithubRelease {
        var current = UpdateChecker.LATEST_RELEASE_API
        var redirects = 0
        while (true) {
            val connection = openHttps(current)
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connection.setRequestProperty(
                "User-Agent", "HeroVPN/$currentVersionName (Android)"
            )
            try {
                when (val code = connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> {
                        val declared = connection.contentLengthLong
                        require(declared < 0 || declared <= UpdateChecker.MAX_API_BYTES) {
                            L10n.t("رد خدمة التحديث أكبر من الحد المسموح. جرّب لاحقاً.")
                        }
                        val bytes = connection.inputStream.use {
                            readBounded(it, UpdateChecker.MAX_API_BYTES)
                        }
                        return UpdateChecker.parseReleaseJson(
                            bytes.toString(Charsets.UTF_8)
                        ) ?: throw IllegalArgumentException(
                            L10n.t("تعذر فهم بيانات أحدث إصدار من GitHub. جرّب لاحقاً.")
                        )
                    }
                    HttpURLConnection.HTTP_MOVED_PERM,
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    HttpURLConnection.HTTP_SEE_OTHER, 307, 308 -> {
                        current = redirectTarget(connection, current)
                        if (++redirects > MAX_REDIRECTS) {
                            throw IllegalArgumentException(
                                L10n.t("خدمة التحديث تعيد التوجيه مرات كثيرة. جرّب لاحقاً.")
                            )
                        }
                    }
                    403, 429 -> throw IllegalArgumentException(
                        L10n.t("GitHub حدّ من طلبات الفحص مؤقتاً. جرّب بعد شوية.")
                    )
                    404 -> throw IllegalArgumentException(
                        L10n.t("لا يوجد إصدار منشور بعد على GitHub.")
                    )
                    else -> throw IllegalArgumentException(
                        if (code >= 500) {
                            L10n.t("خدمة GitHub فيها مشكلة حالياً. جرّب لاحقاً.")
                        } else {
                            L10n.t("تعذر فحص التحديثات (رد غير متوقع من GitHub).")
                        }
                    )
                }
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw IllegalArgumentException(
                    L10n.t("انتهت مهلة فحص التحديثات. تأكد من الاتصال وجرّب تاني.")
                )
            } catch (e: UnknownHostException) {
                throw IllegalArgumentException(
                    L10n.t("تعذر الوصول إلى GitHub. تأكد أن الإنترنت شغال وجرّب تاني.")
                )
            } catch (e: SSLException) {
                throw IllegalArgumentException(
                    L10n.t("شهادة TLS لخدمة التحديث غير صالحة، فرفضنا الاتصال.")
                )
            } catch (e: IOException) {
                throw IllegalArgumentException(
                    L10n.t("تعذر فحص التحديثات بسبب مشكلة في الشبكة. جرّب تاني.")
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    /**
     * منزِّل APK قابل للإلغاء من خيط آخر عبر [cancel].
     * التقدم يُبلَّغ عبر [onProgress] (منزَّل، إجمالي) من خيط التنزيل.
     */
    class ApkDownloader {
        @Volatile
        private var cancelled = false

        @Volatile
        private var activeConnection: HttpURLConnection? = null

        fun cancel() {
            cancelled = true
            runCatching { activeConnection?.disconnect() }
        }

        val isCancelled: Boolean get() = cancelled

        /**
         * ينزّل [asset] إلى كاش التطبيق ويتحقق من الحجم والبصمة.
         * يعيد ملف APK الجاهز للتثبيت، أو يرمي برسالة عربية.
         * الملف الجزئي يُحذف عند الإلغاء أو الفشل دائماً.
         */
        fun download(
            context: Context,
            release: UpdateChecker.GithubRelease,
            asset: UpdateChecker.ReleaseAsset,
            onProgress: (downloaded: Long, total: Long) -> Unit
        ): File {
            require(UpdateChecker.isTrustedGithubUrl(asset.downloadUrl)) {
                L10n.t("رابط تنزيل التحديث ليس من نطاقات GitHub الرسمية، فرفضناه.")
            }
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            // تنظيف بقايا تنزيلات سابقة حتى لا تتراكم ملفات كبيرة في الكاش
            dir.listFiles()?.forEach { runCatching { it.delete() } }
            val partFile = File(dir, "hero-vpn-${release.version}.apk.part")
            val finalFile = File(dir, "hero-vpn-${release.version}.apk")
            try {
                downloadToFile(asset, partFile, onProgress)
                if (cancelled) throw DownloadCancelledException()
                verifyDownloaded(partFile, asset)
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                return finalFile
            } catch (e: Exception) {
                runCatching { partFile.delete() }
                if (cancelled && e !is DownloadCancelledException) {
                    throw DownloadCancelledException()
                }
                throw e
            }
        }

        private fun downloadToFile(
            asset: UpdateChecker.ReleaseAsset,
            target: File,
            onProgress: (Long, Long) -> Unit
        ) {
            var current = asset.downloadUrl
            var redirects = 0
            while (true) {
                if (cancelled) throw DownloadCancelledException()
                val connection = openHttps(current)
                activeConnection = connection
                connection.setRequestProperty("User-Agent", "HeroVPN (Android)")
                connection.setRequestProperty("Accept", "application/octet-stream")
                try {
                    when (val code = connection.responseCode) {
                        HttpURLConnection.HTTP_OK -> {
                            val declared = connection.contentLengthLong
                            require(
                                declared < 0 ||
                                    declared <= UpdateChecker.MAX_APK_BYTES
                            ) {
                                L10n.t("حجم ملف التحديث أكبر من الحد المسموح، فأوقفنا التنزيل.")
                            }
                            val total = if (declared > 0) declared
                            else asset.sizeBytes
                            var downloaded = 0L
                            connection.inputStream.use { input ->
                                FileOutputStream(target).use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        if (cancelled) {
                                            throw DownloadCancelledException()
                                        }
                                        val read = input.read(buffer)
                                        if (read < 0) break
                                        downloaded += read
                                        require(
                                            downloaded <= UpdateChecker.MAX_APK_BYTES
                                        ) {
                                            L10n.t("حجم ملف التحديث أكبر من الحد ") +
                                                L10n.t("المسموح، فأوقفنا التنزيل.")
                                        }
                                        output.write(buffer, 0, read)
                                        onProgress(downloaded, total)
                                    }
                                }
                            }
                            return
                        }
                        HttpURLConnection.HTTP_MOVED_PERM,
                        HttpURLConnection.HTTP_MOVED_TEMP,
                        HttpURLConnection.HTTP_SEE_OTHER, 307, 308 -> {
                            current = redirectTarget(connection, current)
                            if (++redirects > MAX_REDIRECTS) {
                                throw IllegalArgumentException(
                                    L10n.t("رابط التحديث يعيد التوجيه مرات كثيرة. جرّب لاحقاً.")
                                )
                            }
                        }
                        403, 429 -> throw IllegalArgumentException(
                            L10n.t("GitHub حدّ من طلبات التنزيل مؤقتاً. جرّب بعد شوية.")
                        )
                        404 -> throw IllegalArgumentException(
                            L10n.t("ملف التحديث لم يعد موجوداً على GitHub. ") +
                                L10n.t("افحص التحديثات من جديد.")
                        )
                        else -> throw IllegalArgumentException(
                            if (code >= 500) {
                                L10n.t("خدمة GitHub فيها مشكلة حالياً. جرّب لاحقاً.")
                            } else {
                                L10n.t("تعذر تنزيل التحديث (رد غير متوقع من GitHub).")
                            }
                        )
                    }
                } catch (e: DownloadCancelledException) {
                    throw e
                } catch (e: IllegalArgumentException) {
                    throw e
                } catch (e: SocketTimeoutException) {
                    throw IllegalArgumentException(
                        L10n.t("انتهت مهلة تنزيل التحديث. تأكد من الاتصال وجرّب تاني.")
                    )
                } catch (e: UnknownHostException) {
                    throw IllegalArgumentException(
                        L10n.t("تعذر الوصول إلى GitHub. تأكد أن الإنترنت شغال وجرّب تاني.")
                    )
                } catch (e: SSLException) {
                    throw IllegalArgumentException(
                        L10n.t("شهادة TLS لخدمة التنزيل غير صالحة، فرفضنا الاتصال.")
                    )
                } catch (e: IOException) {
                    if (cancelled) throw DownloadCancelledException()
                    throw IllegalArgumentException(
                        L10n.t("انقطع تنزيل التحديث بسبب مشكلة في الشبكة. جرّب تاني.")
                    )
                } finally {
                    activeConnection = null
                    connection.disconnect()
                }
            }
        }

        /** تحقق الحجم المعلن وبصمة SHA-256 إن وُجدت. */
        private fun verifyDownloaded(
            file: File,
            asset: UpdateChecker.ReleaseAsset
        ) {
            require(file.length() == asset.sizeBytes) {
                L10n.t("حجم ملف التحديث المنزَّل لا يطابق الحجم المعلن على GitHub، ") +
                    L10n.t("فحذفناه ولم نثبّته. جرّب التنزيل تاني.")
            }
            val expected = asset.sha256 ?: return
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (cancelled) throw DownloadCancelledException()
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            require(actual == expected) {
                L10n.t("بصمة SHA-256 لملف التحديث لا تطابق المعلنة في الإصدار، ") +
                    L10n.t("فحذفناه ولم نثبّته. جرّب التنزيل تاني.")
            }
        }
    }

    /** أُلغي التنزيل بطلب المستخدم؛ ليست خطأ يُعرض كرسالة فشل. */
    class DownloadCancelledException : Exception("cancelled")

    // -----------------------------------------------------------------
    // التثبيت وإذنه
    // -----------------------------------------------------------------

    /**
     * هل يسمح النظام لهذا التطبيق بطلب تثبيت APK؟
     * قبل أندرويد 8 لا يوجد إذن منفصل لكل تطبيق.
     */
    fun canRequestInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()

    /** Intent صفحة منح إذن «تثبيت تطبيقات غير معروفة» لهذا التطبيق. */
    fun installPermissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        )

    /**
     * يفتح مثبّت النظام لملف APK المنزَّل عبر FileProvider.
     * أندرويد يتحقق بنفسه أن توقيع الملف يطابق توقيع النسخة
     * المثبتة قبل التثبيت فوقها، ويطلب تأكيد المستخدم دائماً.
     */
    fun launchInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    // -----------------------------------------------------------------
    // أدوات شبكة مشتركة
    // -----------------------------------------------------------------

    private fun openHttps(url: String): HttpsURLConnection {
        require(UpdateChecker.isTrustedGithubUrl(url)) {
            L10n.t("رابط التحديث ليس من نطاقات GitHub الرسمية، فرفضناه.")
        }
        val connection = URL(url).openConnection()
        require(connection is HttpsURLConnection) {
            L10n.t("روابط التحديث يجب أن تكون HTTPS فقط.")
        }
        connection.instanceFollowRedirects = false
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.requestMethod = "GET"
        connection.setRequestProperty("Cache-Control", "no-cache")
        return connection
    }

    /** وجهة إعادة توجيه مُتحقق منها: HTTPS ونطاق GitHub رسمي فقط. */
    private fun redirectTarget(
        connection: HttpURLConnection,
        current: String
    ): String {
        val location = connection.getHeaderField("Location")
            ?: throw IllegalArgumentException(
                L10n.t("خدمة التحديث أعادت توجيهاً بلا وجهة. جرّب لاحقاً.")
            )
        val resolved = runCatching {
            URI(current).resolve(location).toString()
        }.getOrNull() ?: throw IllegalArgumentException(
            L10n.t("خدمة التحديث أعادت توجيهاً غير صالح. جرّب لاحقاً.")
        )
        require(UpdateChecker.isTrustedGithubUrl(resolved)) {
            L10n.t("خدمة التحديث حاولت التوجيه خارج نطاقات GitHub الرسمية، فرفضنا.")
        }
        return resolved
    }

    private fun readBounded(
        input: java.io.InputStream,
        maxBytes: Int
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            require(total <= maxBytes) {
                L10n.t("رد خدمة التحديث أكبر من الحد المسموح. جرّب لاحقاً.")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
