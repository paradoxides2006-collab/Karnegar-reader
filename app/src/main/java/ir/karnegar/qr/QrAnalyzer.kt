package ir.karnegar.qr

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.ExperimentalGetImage
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import android.os.Handler
import android.os.Looper

// Bind with a single-thread CameraX executor. One instance per transfer.
class QrAnalyzer(
    val progress: (Int, Int, IntArray) -> Unit,
    val ready: (ByteArray) -> Unit,
    val error: (String) -> Unit,
    val askPassword: () -> Unit = { error("برای ادامه رمز را وارد کنید") }
) : ImageAnalysis.Analyzer, java.io.Closeable {
    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())
    private val reader = KarnegarQrReader()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    @Volatile private var done = false
    private fun post(block: () -> Unit) { main.post { if (!closed) block() } }

    @ExperimentalGetImage
    override fun analyze(frame: ImageProxy) {
        try {
            if (closed || done) return
            val input = InputImage.fromMediaImage(frame.image ?: return, frame.imageInfo.rotationDegrees)
            val codes = com.google.android.gms.tasks.Tasks.await(scanner.process(input))
            val raw = codes.mapNotNull { it.rawValue }.firstOrNull { it.startsWith("KGD1:") || it.startsWith("KGB2") } ?: return
            if (!reader.accept(raw)) return
            val count = reader.received()
            val total = reader.total()
            val left = reader.missing()
            post { progress(count,total,left) }
            if (reader.complete()) {
                done = true
                if (reader.encrypted()) post { askPassword() } else decode(null)
            }
        } catch (_: IllegalArgumentException) {
            post { error("این کد با انتقال جاری سازگار نیست") }
        } catch (_: Exception) {
            post { error("خطا در خواندن تصویر") }
        } finally { frame.close() }
    }
    fun fileName() = reader.fileName()
    // Use the same single-thread executor as CameraX.
    fun unlock(password: CharArray) {
        try { if (!closed && reader.complete() && reader.encrypted()) decode(password) }
        finally { password.fill('\u0000') }
    }
    private fun decode(password: CharArray?) {
        try {
            val data = reader.finish(password)
            org.json.JSONObject(String(data, Charsets.UTF_8).removePrefix("\uFEFF"))
            post { ready(data) }
        } catch (_: Exception) {
            if (reader.encrypted()) post { error("رمز یا فایل معتبر نیست. دوباره تلاش کنید"); askPassword() }
            else { reader.reset(); done=false; post { error("فایل معتبر نیست. دوباره اسکن کنید") } }
        }
    }
    override fun close() { closed = true; scanner.close() }
}
