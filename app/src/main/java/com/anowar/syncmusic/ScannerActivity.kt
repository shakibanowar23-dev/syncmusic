package com.anowar.syncmusic

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.TextView
import com.anowar.syncmusic.ui.Theme
import com.anowar.syncmusic.ui.applySystemBarInsets
import com.anowar.syncmusic.ui.dp
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-app QR scanner (Camera2 + ZXing core). Returns the decoded text in
 * EXTRA_RESULT. Framework camera APIs only — no CameraX/ML Kit weight.
 */
class ScannerActivity : Activity() {

    companion object { const val EXTRA_RESULT = "qr_result" }

    private lateinit var texture: TextureView
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private val done = AtomicBoolean(false)
    private val qrReader = QRCodeReader()
    private val hints = mapOf(DecodeHintType.TRY_HARDER to true)
    @Volatile private var lastDecodeAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { setBackgroundColor(Theme.BG) }
        texture = TextureView(this)
        root.addView(texture, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val hint = TextView(this).apply {
            text = "📷  Point the camera at the Host's QR code"
            textSize = 18f; setTextColor(Theme.TEXT); gravity = Gravity.CENTER
            setBackgroundColor(0xCCF8FAFC.toInt())
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        root.addView(hint, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        val cancel = TextView(this).apply {
            text = "Cancel"
            textSize = 17f; setTextColor(Theme.TEXT); gravity = Gravity.CENTER
            setBackgroundColor(Theme.BAD)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setOnClickListener { finish() }
        }
        root.addView(cancel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        // Hint below the status bar, Cancel above the navigation bar.
        applySystemBarInsets(root)
        setContentView(root)

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 21)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 21 && grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            finish() // caller shows guidance; manual join still works
        }
    }

    override fun onResume() {
        super.onResume()
        bgThread = HandlerThread("qr-camera").apply { start() }
        bgHandler = Handler(bgThread!!.looper)
        if (texture.isAvailable) openCamera()
        else texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = openCamera()
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    override fun onPause() {
        closeCamera()
        bgThread?.quitSafely()
        bgThread = null; bgHandler = null
        super.onPause()
    }

    private fun openCamera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            val manager = getSystemService(CAMERA_SERVICE) as CameraManager
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull() ?: return
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    startPreview(device)
                }
                override fun onDisconnected(device: CameraDevice) { device.close(); camera = null }
                override fun onError(device: CameraDevice, error: Int) { device.close(); camera = null }
            }, bgHandler)
        } catch (e: Exception) { }
    }

    private fun startPreview(device: CameraDevice) {
        try {
            val st = texture.surfaceTexture ?: return
            st.setDefaultBufferSize(1280, 720)
            val previewSurface = Surface(st)
            reader = ImageReader.newInstance(1280, 720, ImageFormat.YUV_420_888, 2)
            reader?.setOnImageAvailableListener({ r ->
                val image = try { r.acquireLatestImage() } catch (e: Exception) { null }
                if (image != null) {
                    try { decode(image) } catch (e: Exception) { } finally { image.close() }
                }
            }, bgHandler)
            val surfaces = listOf(previewSurface, reader!!.surface)
            @Suppress("DEPRECATION")
            device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    session = s
                    try {
                        val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(previewSurface)
                            addTarget(reader!!.surface)
                            set(CaptureRequest.CONTROL_AF_MODE,
                                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        }
                        s.setRepeatingRequest(req.build(), null, bgHandler)
                    } catch (e: Exception) { }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { }
            }, bgHandler)
        } catch (e: Exception) { }
    }

    private fun decode(image: android.media.Image) {
        if (done.get()) return
        val now = System.currentTimeMillis()
        if (now - lastDecodeAt < 250) return
        lastDecodeAt = now
        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val w = image.width; val h = image.height
        val data = ByteArray(w * h)
        if (rowStride == w) {
            buffer.get(data, 0, minOf(data.size, buffer.remaining()))
        } else {
            val row = ByteArray(rowStride)
            for (y in 0 until h) {
                buffer.position(y * rowStride)
                buffer.get(row, 0, minOf(rowStride, buffer.remaining()))
                System.arraycopy(row, 0, data, y * w, w)
            }
        }
        val source = PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        val result = try { qrReader.decode(bitmap, hints) } catch (e: Exception) { null }
        qrReader.reset()
        val text = result?.text ?: return
        if (done.compareAndSet(false, true)) {
            runOnUiThread {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_RESULT, text))
                finish()
            }
        }
    }

    private fun closeCamera() {
        try { session?.close() } catch (e: Exception) {}
        session = null
        try { camera?.close() } catch (e: Exception) {}
        camera = null
        try { reader?.close() } catch (e: Exception) {}
        reader = null
    }
}
