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
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.TextView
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
    private var isCaptureDone = true
    private var isFlashDone = true

    // Dropdown presets: brief ms pulses + 1 to 10 seconds
    private val presetDurationsMs = listOf(
        20L, 40L, 60L, 80L, 100L, 150L, 200L, 300L, 500L,
        1000L, 2000L, 3000L, 4000L, 5000L, 6000L, 7000L, 8000L, 9000L, 10000L
    )

    // Slider steps: 10-500ms (10ms steps), 600-900ms (100ms steps), 1-10s (0.5s steps)
    private val sliderStepsMs: List<Long> = buildList {
        for (ms in 10L..500L step 10L) add(ms)
        for (ms in 600L..900L step 100L) add(ms)
        for (ms in 1000L..10000L step 500L) add(ms)
    }

    private var flashDurationMs = 100L
    private var isUpdatingDurationUi = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private var torchOffRunnable: Runnable? = null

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

        setupFlashDurationControls()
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
        cancelTorchTimerAndTurnOff()
        isCaptureDone = true
        isFlashDone = true
        isCapturing = false
        binding.btnCapture.isEnabled = true
    }

    private fun formatDuration(ms: Long): String {
        return when {
            ms < 1000L -> "$ms ms"
            ms % 1000L == 0L -> "${ms / 1000L} s"
            else -> String.format(Locale.US, "%.1f s", ms / 1000.0)
        }
    }

    private fun formatDurationTag(ms: Long): String {
        return when {
            ms < 1000L -> "${ms}ms"
            ms % 1000L == 0L -> "${ms / 1000L}s"
            else -> String.format(Locale.US, "%.1fs", ms / 1000.0)
        }
    }

    private fun setupFlashDurationControls() {
        val presetLabels = presetDurationsMs.map { formatDuration(it) } + "Custom"

        val adapter = object : ArrayAdapter<String>(
            this,
            android.R.layout.simple_spinner_item,
            presetLabels
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                if (view is TextView) {
                    view.setTextColor(Color.WHITE)
                    view.textSize = 14f
                }
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent)
                if (view is TextView) {
                    view.setTextColor(Color.WHITE)
                    view.setBackgroundColor(Color.parseColor("#1E1E26"))
                    view.textSize = 15f
                    val pad = (12 * resources.displayMetrics.density).toInt()
                    view.setPadding(pad, pad, pad, pad)
                }
                return view
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerFlashDuration.adapter = adapter
        binding.seekBarFlashDuration.max = sliderStepsMs.lastIndex

        // Default to 100 ms (index 4 in presets)
        isUpdatingDurationUi = true
        binding.spinnerFlashDuration.setSelection(4)
        val defaultSliderPos = sliderStepsMs.indexOf(flashDurationMs).coerceAtLeast(0)
        binding.seekBarFlashDuration.progress = defaultSliderPos
        binding.tvFlashDurationValue.text = formatDuration(flashDurationMs)
        isUpdatingDurationUi = false

        binding.spinnerFlashDuration.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isUpdatingDurationUi) return
                if (position < presetDurationsMs.size) {
                    flashDurationMs = presetDurationsMs[position]
                    isUpdatingDurationUi = true
                    val sliderPos = sliderStepsMs.indexOf(flashDurationMs)
                    if (sliderPos >= 0) {
                        binding.seekBarFlashDuration.progress = sliderPos
                    }
                    binding.tvFlashDurationValue.text = formatDuration(flashDurationMs)
                    isUpdatingDurationUi = false
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.seekBarFlashDuration.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (isUpdatingDurationUi || !fromUser) return
                flashDurationMs = sliderStepsMs[progress.coerceIn(0, sliderStepsMs.lastIndex)]
                binding.tvFlashDurationValue.text = formatDuration(flashDurationMs)

                val presetIndex = presetDurationsMs.indexOf(flashDurationMs)
                val targetIndex = if (presetIndex >= 0) presetIndex else presetDurationsMs.size
                isUpdatingDurationUi = true
                binding.spinnerFlashDuration.setSelection(targetIndex)
                isUpdatingDurationUi = false
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun updateFlashButtonUI() {
        if (isFlashEnabled) {
            binding.btnFlash.text = "Flash: ON"
            binding.btnFlash.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#D90429"))
            binding.spinnerFlashDuration.isEnabled = true
            binding.seekBarFlashDuration.isEnabled = true
            binding.flashSliderRow.alpha = 1.0f
            binding.spinnerFlashDuration.alpha = 1.0f
        } else {
            binding.btnFlash.text = "Flash: OFF"
            binding.btnFlash.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#33333D"))
            binding.spinnerFlashDuration.isEnabled = false
            binding.seekBarFlashDuration.isEnabled = false
            binding.flashSliderRow.alpha = 0.4f
            binding.spinnerFlashDuration.alpha = 0.4f
        }
    }

    private fun cancelTorchTimerAndTurnOff() {
        torchOffRunnable?.let { mainHandler.removeCallbacks(it) }
        torchOffRunnable = null
        camera?.cameraControl?.enableTorch(false)
    }

    private fun checkCaptureAndFlashFinished() {
        if (isCaptureDone && isFlashDone) {
            isCapturing = false
            binding.btnCapture.isEnabled = true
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

            // Keep internal flash OFF to prevent Android's double pre-flash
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
        val durationAtClick = flashDurationMs

        if (shouldUseSingleFlash && cam != null) {
            isCaptureDone = false
            isFlashDone = false

            val torchFuture = cam.cameraControl.enableTorch(true)
            torchFuture.addListener({
                try {
                    torchFuture.get()
                } catch (e: Exception) {
                    cancelTorchTimerAndTurnOff()
                    isCaptureDone = true
                    isFlashDone = true
                    checkCaptureAndFlashFinished()
                    Toast.makeText(this, "Flash error: ${e.message}", Toast.LENGTH_SHORT).show()
                    return@addListener
                }

                if (isFinishing || isDestroyed) {
                    cancelTorchTimerAndTurnOff()
                    return@addListener
                }

                // Keep LED on for the exact selected duration (20ms up to 10s), then shut off
                val offTask = Runnable {
                    torchOffRunnable = null
                    camera?.cameraControl?.enableTorch(false)
                    isFlashDone = true
                    checkCaptureAndFlashFinished()
                }
                torchOffRunnable = offTask
                mainHandler.postDelayed(offTask, durationAtClick)

                // Trigger shutter while LED is active
                executeCapture(capture, usedFlash = true, durationMs = durationAtClick)
            }, ContextCompat.getMainExecutor(this))
        } else {
            isCaptureDone = false
            isFlashDone = true
            executeCapture(capture, usedFlash = false, durationMs = 0L)
        }
    }

    private fun executeCapture(capture: ImageCapture, usedFlash: Boolean, durationMs: Long) {
        val tag = if (usedFlash) formatDurationTag(durationMs) else "OFF"
        val fileName = "Redwaves_${tag}_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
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
                    isCaptureDone = true
                    checkCaptureAndFlashFinished()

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
                    val msg = if (usedFlash) "Saved (${formatDuration(durationMs)})" else "Saved (Flash OFF)"
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }

                override fun onError(exc: ImageCaptureException) {
                    if (usedFlash) {
                        cancelTorchTimerAndTurnOff()
                    }
                    isCaptureDone = true
                    isFlashDone = true
                    checkCaptureAndFlashFinished()
                    Toast.makeText(this@MainActivity, "Capture failed: ${exc.message}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }
}
