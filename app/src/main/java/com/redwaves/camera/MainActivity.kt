package com.redwaves.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.ScaleGestureDetector
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.redwaves.camera.databinding.ActivityMainBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null

    private var isFlashEnabled = true
    private var isCapturing = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.CAMERA] == true) {
            startCamera()
        } else {
            Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            permissionLauncher.launch(requiredPermissions())
        }

        updateFlashButtonUI()

        binding.btnCapture.setOnClickListener { takePhoto() }
        binding.btnZoomIn.setOnClickListener { adjustZoom(0.5f) }
        binding.btnZoomOut.setOnClickListener { adjustZoom(-0.5f) }
        binding.btnLibrary.setOnClickListener {
            startActivity(Intent(this, LibraryActivity::class.java))
        }
        binding.btnFlash.setOnClickListener {
            isFlashEnabled = !isFlashEnabled
            updateFlashButtonUI()
        }

        setupPinchToZoom()
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacksAndMessages(null)
        camera?.cameraControl?.enableTorch(false)
        isCapturing = false
        binding.btnCapture.isEnabled = true
    }

    private fun updateFlashButtonUI() {
        if (isFlashEnabled) {
            binding.btnFlash.text = "Flash: ON"
            binding.btnFlash.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#D90429"))
        } else {
            binding.btnFlash.text = "Flash: OFF"
            binding.btnFlash.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#33333D"))
        }
    }

    private fun requiredPermissions(): Array<String> {
        val list = mutableListOf(Manifest.permission.CAMERA)
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                list.add(Manifest.permission.READ_MEDIA_IMAGES)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                list.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            else -> {
                list.add(Manifest.permission.READ_EXTERNAL_STORAGE)
                list.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        return list.toTypedArray()
    }

    private fun allPermissionsGranted() = requiredPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder().build().also {
                it.surfaceProvider = binding.previewView.surfaceProvider
            }

            // Keep CameraX internal flash OFF so Android never fires a double pre-flash
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                .build()

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture
                )

                camera?.cameraControl?.enableTorch(false)

                camera?.cameraInfo?.zoomState?.observe(this) { state ->
                    binding.tvZoomLevel.text = String.format(Locale.US, "%.1fx", state.zoomRatio)
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Camera error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun adjustZoom(step: Float) {
        val cam = camera ?: return
        val state = cam.cameraInfo.zoomState.value ?: return
        val target = (state.zoomRatio + step).coerceIn(state.minZoomRatio, state.maxZoomRatio)
        cam.cameraControl.setZoomRatio(target)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPinchToZoom() {
        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val cam = camera ?: return false
                    val state = cam.cameraInfo.zoomState.value ?: return false
                    val target = (state.zoomRatio * detector.scaleFactor)
                        .coerceIn(state.minZoomRatio, state.maxZoomRatio)
                    cam.cameraControl.setZoomRatio(target)
                    return true
                }
            }
        )
        binding.previewView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            true
        }
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        if (isCapturing) return
        isCapturing = true
        binding.btnCapture.isEnabled = false

        capture.flashMode = ImageCapture.FLASH_MODE_OFF

        val cam = camera
        val shouldUseSingleFlash = isFlashEnabled && (cam?.cameraInfo?.hasFlashUnit() == true)

        if (shouldUseSingleFlash && cam != null) {
            val torchFuture = cam.cameraControl.enableTorch(true)
            torchFuture.addListener({
                mainHandler.postDelayed({
                    if (isFinishing || isDestroyed) {
                        cam.cameraControl.enableTorch(false)
                        return@postDelayed
                    }
                    executeCapture(capture, turnOffTorchAfter = true)
                }, 150L)
            }, ContextCompat.getMainExecutor(this))
        } else {
            executeCapture(capture, turnOffTorchAfter = false)
        }
    }

    private fun executeCapture(capture: ImageCapture, turnOffTorchAfter: Boolean) {
        val fileName = "Redwaves_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(System.currentTimeMillis())

        val legacyFilePath: String?
        val outputOptions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            legacyFilePath = null
            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Redwaves")
            }
            ImageCapture.OutputFileOptions.Builder(
                contentResolver,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                contentValues
            ).build()
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "Redwaves"
            ).apply { if (!exists()) mkdirs() }
            val photoFile = File(dir, "$fileName.jpg")
            legacyFilePath = photoFile.absolutePath
            ImageCapture.OutputFileOptions.Builder(photoFile).build()
        }

        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    if (turnOffTorchAfter) {
                        camera?.cameraControl?.enableTorch(false)
                    }
                    isCapturing = false
                    binding.btnCapture.isEnabled = true

                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        legacyFilePath?.let { path ->
                            MediaScannerConnection.scanFile(
                                this@MainActivity,
                                arrayOf(path),
                                arrayOf("image/jpeg"),
                                null
                            )
                        }
                    }
                    Toast.makeText(this@MainActivity, "Saved to Gallery", Toast.LENGTH_SHORT).show()
                }

                override fun onError(exc: ImageCaptureException) {
                    if (turnOffTorchAfter) {
                        camera?.cameraControl?.enableTorch(false)
                    }
                    isCapturing = false
                    binding.btnCapture.isEnabled = true
                    Toast.makeText(this@MainActivity, "Capture failed: ${exc.message}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }
}
