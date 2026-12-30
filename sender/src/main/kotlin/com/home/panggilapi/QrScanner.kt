package com.home.panggilapi

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.LifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.home.grandmacall.shared.PairingPayload
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Camera preview that reports the first genuine Nenek pairing code. Works without internet. */
@Composable
fun QrScanner(owner: LifecycleOwner, modifier: Modifier, onFound: (PairingPayload) -> Unit) {
    val context = LocalContext.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val camera = remember {
        LifecycleCameraController(context).apply {
            setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
            setImageAnalysisAnalyzer(executor, PairingCodeAnalyzer { payload -> context.mainExecutor.execute { onFound(payload) } })
            bindToLifecycle(owner)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            camera.unbind()
            executor.shutdown()
        }
    }
    AndroidView(factory = { PreviewView(it).apply { controller = camera } }, modifier = modifier)
}

private class PairingCodeAnalyzer(private val onFound: (PairingPayload) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = QRCodeReader()
    private val hints = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    )
    private val done = AtomicBoolean()

    override fun analyze(image: ImageProxy) = image.use {
        if (done.get()) return@use
        val payload = decode(it)?.let(PairingPayload::parse) ?: return@use
        if (done.compareAndSet(false, true)) onFound(payload)
    }

    /** The first plane is brightness, which is all a QR code needs. */
    private fun decode(image: ImageProxy): String? {
        val plane = image.planes[0]
        val buffer = plane.buffer.apply { rewind() }
        val stride = plane.rowStride
        val pixels = ByteArray(stride * image.height)
        buffer.get(pixels, 0, minOf(buffer.remaining(), pixels.size))
        val source = PlanarYUVLuminanceSource(pixels, stride, image.height, 0, 0, image.width, image.height, false)
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        } catch (e: ReaderException) {
            null
        } finally {
            reader.reset()
        }
    }
}
