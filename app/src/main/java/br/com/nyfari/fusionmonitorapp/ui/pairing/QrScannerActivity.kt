package br.com.nyfari.fusionmonitorapp.ui.pairing

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Camera
import android.os.Build
import android.os.Bundle
import android.view.SurfaceHolder
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import br.com.nyfari.fusionmonitorapp.databinding.ActivityQrScannerBinding
import br.com.nyfari.fusionmonitorapp.ui.common.WindowInsetsHelper
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Leitor de QR Code 100% offline compatível com Android 4.2 (API 17+) usando `android.hardware.Camera`
 * + `ZXing core` sem dependência de CameraX, ML Kit ou Google Play Services.
 */
@Suppress("DEPRECATION")
class QrScannerActivity : AppCompatActivity(), SurfaceHolder.Callback, Camera.PreviewCallback {

    private lateinit var binding: ActivityQrScannerBinding
    private var camera: Camera? = null
    private var surfaceReady = false
    private val decoding = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    private var lastDecodeAttemptMs = 0L

    private val reader = MultiFormatReader().apply {
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java)
        hints[DecodeHintType.POSSIBLE_FORMATS] = listOf(BarcodeFormat.QR_CODE)
        hints[DecodeHintType.CHARACTER_SET] = "UTF-8"
        setHints(hints)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowInsetsHelper.enableImmersiveFullscreen(this)
        binding = ActivityQrScannerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        WindowInsetsHelper.applySystemBarPadding(binding.qrTopBar, applyBottom = false)
        WindowInsetsHelper.applySystemBarPadding(binding.qrBottomBar, applyTop = false)

        binding.btnBackQr.setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }
        binding.btnFallbackPin.setOnClickListener {
            setResult(RESULT_FALLBACK_PIN)
            finish()
        }

        binding.cameraSurface.holder.addCallback(this)
    }

    override fun onResume() {
        super.onResume()
        WindowInsetsHelper.applyImmersiveSystemUi(this)
        if (hasCameraPermission()) {
            if (surfaceReady) startCameraPreview()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.CAMERA),
                REQ_CAMERA_PERMISSION
            )
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            WindowInsetsHelper.applyImmersiveSystemUi(this)
        }
    }

    override fun onPause() {
        stopCameraPreview()
        super.onPause()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (surfaceReady) startCameraPreview()
            } else {
                binding.tvQrHint.text =
                    "Permissão de câmera negada. Use a opção abaixo para parear por PIN ou IP manual."
            }
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        if (hasCameraPermission()) {
            startCameraPreview()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        // Preview já configurado em startCameraPreview
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        stopCameraPreview()
    }

    override fun onPreviewFrame(data: ByteArray?, cam: Camera?) {
        if (data == null || cam == null || finished.get()) return
        val now = System.currentTimeMillis()
        // Limita decodificação a ~5 quadros/s para manter fluidez no Android 4.2
        if (now - lastDecodeAttemptMs < 180L) return
        if (!decoding.compareAndSet(false, true)) return
        lastDecodeAttemptMs = now

        val previewSize = try {
            cam.parameters.previewSize
        } catch (_: Exception) {
            decoding.set(false)
            return
        }

        val frameCopy = data.copyOf()
        val width = previewSize.width
        val height = previewSize.height

        Thread({
            try {
                val decoded = decodeQrFromYuv(frameCopy, width, height)
                if (decoded != null && finished.compareAndSet(false, true)) {
                    runOnUiThread {
                        val intent = Intent().putExtra(EXTRA_QR_RAW, decoded)
                        setResult(RESULT_OK, intent)
                        finish()
                    }
                }
            } finally {
                decoding.set(false)
            }
        }, "nyfm-qr-decode").start()
    }

    private fun decodeQrFromYuv(yuv: ByteArray, width: Int, height: Int): String? {
        return try {
            // Tenta decodificar diretamente (orientação natural)
            val source = PlanarYUVLuminanceSource(
                yuv, width, height, 0, 0, width, height, false
            )
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        } catch (_: Exception) {
            // QR codes são invariantes à rotação, mas tentar recorte central aumenta taxa de acerto
            try {
                val cropSize = (minOf(width, height) * 0.75f).toInt().coerceAtLeast(100)
                val left = (width - cropSize) / 2
                val top = (height - cropSize) / 2
                val centered = PlanarYUVLuminanceSource(
                    yuv, width, height, left, top, cropSize, cropSize, false
                )
                reader.decodeWithState(BinaryBitmap(HybridBinarizer(centered))).text
            } catch (_: Exception) {
                null
            }
        } finally {
            reader.reset()
        }
    }

    private fun startCameraPreview() {
        if (camera != null) return
        try {
            val cam = Camera.open()
            val params = cam.parameters
            val focusModes = params.supportedFocusModes
            if (focusModes != null) {
                when {
                    focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) -> {
                        params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                    }
                    focusModes.contains(Camera.Parameters.FOCUS_MODE_AUTO) -> {
                        params.focusMode = Camera.Parameters.FOCUS_MODE_AUTO
                    }
                }
            }
            // Escolhe resolução moderada (~720p) para decodificação rápida em aparelhos antigos
            val sizes = params.supportedPreviewSizes
            if (!sizes.isNullOrEmpty()) {
                val best = sizes.minByOrNull { kotlin.math.abs(it.width - 1280) + kotlin.math.abs(it.height - 720) }
                if (best != null) {
                    params.setPreviewSize(best.width, best.height)
                }
            }
            cam.parameters = params
            cam.setDisplayOrientation(90)
            cam.setPreviewDisplay(binding.cameraSurface.holder)
            cam.setPreviewCallback(this)
            cam.startPreview()
            camera = cam
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Não foi possível abrir a câmera. Use o pareamento por PIN.",
                Toast.LENGTH_LONG
            ).show()
            setResult(RESULT_FALLBACK_PIN)
            finish()
        }
    }

    private fun stopCameraPreview() {
        val cam = camera ?: return
        camera = null
        try {
            cam.setPreviewCallback(null)
            cam.stopPreview()
            cam.release()
        } catch (_: Exception) {
            // ignora erro ao liberar câmera
        }
    }

    private fun hasCameraPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val EXTRA_QR_RAW = "extra_qr_raw"
        const val RESULT_FALLBACK_PIN = RESULT_FIRST_USER + 1
        private const val REQ_CAMERA_PERMISSION = 1001
    }
}
