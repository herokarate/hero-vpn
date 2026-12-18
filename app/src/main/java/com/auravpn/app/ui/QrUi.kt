package com.auravpn.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.InvertedLuminanceSource
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** توليد صورة QR من نص (لا تُحفظ على القرص). */
fun qrBitmap(text: String, size: Int = 1024): Bitmap {
    val hints = mapOf(
        EncodeHintType.CHARACTER_SET to "UTF-8",
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 2
    )
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
    val pixels = IntArray(size * size) { i ->
        if (matrix[i % size, i / size]) AndroidColor.BLACK else AndroidColor.WHITE
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

private fun tryDecode(source: LuminanceSource, reader: MultiFormatReader): String? = try {
    reader.setHints(
        mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8"
        )
    )
    reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
} catch (e: NotFoundException) {
    null
} catch (e: Exception) {
    null
}

/** فك QR من صورة (معرض). يُرجع النص أو null. */
fun decodeQrBitmap(bitmap: Bitmap): String? {
    val scaled = if (maxOf(bitmap.width, bitmap.height) > 2048) {
        val ratio = 2048f / maxOf(bitmap.width, bitmap.height)
        Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    } else {
        bitmap
    }
    val pixels = IntArray(scaled.width * scaled.height)
    scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
    val source = RGBLuminanceSource(scaled.width, scaled.height, pixels)
    val reader = MultiFormatReader()
    return tryDecode(source, reader)
        ?: tryDecode(InvertedLuminanceSource(source), reader)
}

/** قراءة صورة من Uri وفك QR منها. */
fun decodeQrFromUri(context: android.content.Context, uri: Uri): String? {
    val bitmap = context.contentResolver.openInputStream(uri)?.use { input ->
        BitmapFactory.decodeStream(input)
    } ?: return null
    return decodeQrBitmap(bitmap)
}

/**
 * حوار مسح QR بالكاميرا. إذن الكاميرا يُطلب هنا فقط عند الفتح.
 * عند النجاح يُمرَّر النص مرة واحدة ولا يُسجَّل في أي log.
 */
@Composable
fun QrScanDialog(onDismiss: () -> Unit, onScanned: (String) -> Unit) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var permissionDenied by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
        permissionDenied = !granted
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }
    val colors = MaterialTheme.colorScheme

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        shape = RoundedCornerShape(24.dp),
        icon = {
            Icon(
                imageVector = Icons.Rounded.QrCodeScanner,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(26.dp)
            )
        },
        title = {
            Text(
                L10n.t("مسح رمز QR"),
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface
            )
        },
        text = {
            Column {
                Text(
                    text = L10n.t("وجّه الكاميرا إلى رمز QR فيه رابط VMess/VLESS أو بروفايل ") +
                        L10n.t("TLS/SSH."),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(14.dp))
                if (hasPermission) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(320.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(colors.background)
                    ) {
                        CameraPreview(
                            modifier = Modifier.fillMaxSize(),
                            onScanned = onScanned
                        )
                        // إطار توجيه بصري فوق المعاينة
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(210.dp)
                                .border(
                                    2.dp,
                                    colors.primary.copy(alpha = 0.85f),
                                    RoundedCornerShape(20.dp)
                                )
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.tertiary.copy(alpha = 0.12f))
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = colors.tertiary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = if (permissionDenied) {
                                L10n.t("إذن الكاميرا مرفوض. يمكنك بدلاً من ذلك استيراد صورة QR ") +
                                    L10n.t("من المعرض أو لصق النص يدوياً.")
                            } else {
                                L10n.t("بانتظار إذن الكاميرا…")
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.tertiary
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(L10n.t("إلغاء")) }
        }
    )
}

@Composable
private fun CameraPreview(modifier: Modifier, onScanned: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val done = remember { AtomicBoolean(false) }
    val disposed = remember { AtomicBoolean(false) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            executor.shutdownNow()
            runCatching {
                ProcessCameraProvider.getInstance(context).get().unbindAll()
            }
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val providerFuture = ProcessCameraProvider.getInstance(ctx)
            providerFuture.addListener({
                if (disposed.get()) return@addListener
                val provider = runCatching { providerFuture.get() }.getOrNull()
                    ?: return@addListener
                if (disposed.get()) return@addListener
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                val reader = MultiFormatReader()
                var lastTry = 0L
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor) { proxy: ImageProxy ->
                    try {
                        val now = System.currentTimeMillis()
                        if (!done.get() && now - lastTry >= 150L) {
                            lastTry = now
                            decodeFrame(proxy, reader)?.let { text ->
                                if (done.compareAndSet(false, true)) {
                                    ContextCompat.getMainExecutor(ctx).execute {
                                        onScanned(text)
                                    }
                                }
                            }
                        }
                    } finally {
                        proxy.close()
                    }
                }
                runCatching {
                    provider.unbindAll()
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis
                    )
                }
            }, ContextCompat.getMainExecutor(ctx))
            previewView
        }
    )
}

private fun decodeFrame(proxy: ImageProxy, reader: MultiFormatReader): String? {
    val plane = proxy.planes.firstOrNull() ?: return null
    val width = proxy.width
    val height = proxy.height
    val buffer = plane.buffer.duplicate()
    val yData = ByteArray(width * height)
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    if (pixelStride == 1) {
        for (row in 0 until height) {
            val pos = row * rowStride
            if (pos + width > buffer.capacity()) return null
            buffer.position(pos)
            buffer.get(yData, row * width, width)
        }
    } else {
        for (row in 0 until height) {
            for (col in 0 until width) {
                val pos = row * rowStride + col * pixelStride
                if (pos >= buffer.capacity()) return null
                yData[row * width + col] = buffer.get(pos)
            }
        }
    }
    val source = PlanarYUVLuminanceSource(yData, width, height, 0, 0, width, height, false)
    return tryDecode(source, reader)
}

/** حوار عرض QR لمشاركة بروفايل، مع تحذير بيانات الاعتماد. */
@Composable
fun QrShareDialog(title: String, payload: String, onDismiss: () -> Unit) {
    val bitmap = remember(payload) { runCatching { qrBitmap(payload) }.getOrNull() }
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        shape = RoundedCornerShape(24.dp),
        icon = {
            Icon(
                imageVector = Icons.Rounded.QrCode2,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(26.dp)
            )
        },
        title = {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface
            )
        },
        text = {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.tertiary.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = colors.tertiary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = L10n.t("تحذير: رمز QR ده يحتوي بيانات اعتماد الاتصال كاملة. ") +
                            L10n.t("شاركه فقط مع جهازك أو شخص تثق فيه، ولا تنشره."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.tertiary
                    )
                }
                Spacer(Modifier.height(16.dp))
                if (bitmap != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.White)
                            .border(
                                1.dp,
                                colors.outline.copy(alpha = 0.35f),
                                RoundedCornerShape(20.dp)
                            )
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = L10n.t("رمز QR للبروفايل"),
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.error.copy(alpha = 0.12f))
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = colors.error,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = L10n.t("تعذر توليد QR: البروفايل أطول من سعة رمز QR واحد."),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.error
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(12.dp)
            ) { Text(L10n.t("إغلاق")) }
        }
    )
}
