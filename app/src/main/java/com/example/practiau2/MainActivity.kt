package com.example.practiau2

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.practiau2.databinding.ActivityMainBinding
import com.google.android.material.tabs.TabLayout
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService

    // Configuración de Cámara
    private var cameraLensFacing = CameraSelector.LENS_FACING_BACK

    // Bitmaps para procesamiento NDK y visualización
    private var processingBitmap: Bitmap? = null
    private var displayBitmap: Bitmap? = null
    private var bgBitmap: Bitmap? = null

    // --- VARIABLES DE ESTADO (PARTE 1-A: In-camera Transformation / Grayscale) ---
    private var isInCameraEffectEnabled = true
    private var transformationAlpha = 0.5f // Valor α de la fórmula

    // --- VARIABLES DE ESTADO (PARTE 1-B: Chroma Key, Ruido y Filtros) ---
    private var isChromaEnabled = false
    private var chromaColor = 0 // 0 = Verde, 1 = Azul
    private var chromaThreshold = 25

    private var isNoiseEnabled = false
    private var gaussianNoiseStd = 15f
    private var speckleNoiseStd = 0.15f
    
    private var isFilterEnabled = false
    private var filterType = 0 // 0 = Mediana, 1 = Gaussiano
    private var filterKernelSize = 3

    // Variables de rendimiento (FPS)
    private var frameCount = 0
    private var lastFpsTime = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraExecutor = Executors.newSingleThreadExecutor()

        loadBackgroundScenery()
        setupUIListeners()

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, REQUIRED_PERMISSIONS, REQUEST_CODE_PERMISSIONS)
        }
    }

    private fun loadBackgroundScenery() {
        try {
            ContextCompat.getDrawable(this, R.drawable.bg_scenery)?.let { drawable ->
                val bitmap = Bitmap.createBitmap(drawable.intrinsicWidth, drawable.intrinsicHeight, Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bitmap)
                drawable.setBounds(0, 0, canvas.width, canvas.height)
                drawable.draw(canvas)
                bgBitmap = bitmap
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error cargando fondo: ${e.message}")
        }
    }

    /**
     * Sincroniza el estado de la UI con las variables de control.
     * Permite combinar múltiples efectos simultáneamente según la rúbrica.
     */
    private fun updateActiveStates() {
        // Sincronizar el efecto de grises (Struss) con los switches
        isInCameraEffectEnabled = binding.switchGrayscaleGlobal.isChecked
        
        isChromaEnabled = binding.switchChroma.isChecked
        isNoiseEnabled = binding.switchNoise.isChecked
        isFilterEnabled = binding.switchFilter.isChecked
    }

    private fun setupUIListeners() {
        // --- CONTROL GLOBAL DE ESCALA DE GRISES (En la parte superior) ---
        binding.switchGrayscaleGlobal.setOnCheckedChangeListener { _, isChecked ->
            // Sincronizar con el switch de la pestaña Struss para evitar confusión
            binding.switchEffect.isChecked = isChecked
            updateActiveStates()
        }

        // Navegación por Tabs
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                binding.layoutStrussControls.visibility = View.GONE
                binding.layoutChromaControls.visibility = View.GONE
                binding.layoutNoiseFilterControls.visibility = View.GONE

                when (tab.position) {
                    0 -> binding.layoutStrussControls.visibility = View.VISIBLE
                    1 -> binding.layoutChromaControls.visibility = View.VISIBLE
                    2 -> binding.layoutNoiseFilterControls.visibility = View.VISIBLE
                }
                updateActiveStates()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        // --- CONTROLES PARTE 1-A (In-camera Transformation) ---
        binding.switchEffect.setOnCheckedChangeListener { _, isChecked -> 
            // Sincronizar con el switch global superior
            binding.switchGrayscaleGlobal.isChecked = isChecked
            updateActiveStates() 
        }

        binding.seekbarAlpha.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                transformationAlpha = progress / 100f
                val pesoRojo = (transformationAlpha * 100).toInt()
                val pesoAzul = 100 - pesoRojo
                binding.textAlphaVal.text = String.format("R: %d%% | B: %d%% (α=%.2f)", pesoRojo, pesoAzul, transformationAlpha)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // --- CONTROLES CHROMA KEY ---
        binding.switchChroma.setOnCheckedChangeListener { _, _ -> updateActiveStates() }
        binding.rgChromaColor.setOnCheckedChangeListener { _, checkedId ->
            chromaColor = if (checkedId == R.id.rb_color_green) 0 else 1
        }
        binding.seekbarChromaThreshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                chromaThreshold = progress
                binding.textChromaThresholdVal.text = "±$progress"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // --- CONTROLES RUIDO Y FILTROS ---
        binding.switchNoise.setOnCheckedChangeListener { _, _ -> updateActiveStates() }
        binding.seekbarNoiseGaussian.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                gaussianNoiseStd = progress.toFloat()
                binding.textNoiseGaussianVal.text = String.format("σ = %.1f", gaussianNoiseStd)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.seekbarNoiseSpeckle.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                speckleNoiseStd = progress / 100f
                binding.textNoiseSpeckleVal.text = String.format("σ = %.2f", speckleNoiseStd)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.switchFilter.setOnCheckedChangeListener { _, _ -> updateActiveStates() }
        binding.rgFilterType.setOnCheckedChangeListener { _, checkedId ->
            filterType = if (checkedId == R.id.rb_filter_median) 0 else 1
        }
        binding.seekbarFilterKernel.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                filterKernelSize = progress * 2 + 3
                binding.textFilterKernelVal.text = "${filterKernelSize}x${filterKernelSize}"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.btnSwitchCamera.setOnClickListener {
            cameraLensFacing = if (cameraLensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            startCamera()
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            try {
                val cameraProvider: ProcessCameraProvider = cameraProviderFuture.get()
                val imageAnalysis = ImageAnalysis.Builder()
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                    processImageProxy(imageProxy)
                }

                val cameraSelector = CameraSelector.Builder().requireLensFacing(cameraLensFacing).build()
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, cameraSelector, imageAnalysis)
            } catch (exc: Exception) {
                Log.e(TAG, "Error iniciando cámara: ${exc.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun processImageProxy(imageProxy: ImageProxy) {
        try {
            val plane = imageProxy.planes[0]
            val buffer = plane.buffer
            val width = imageProxy.width
            val height = imageProxy.height

            if (processingBitmap == null || processingBitmap!!.width != width || processingBitmap!!.height != height) {
                processingBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            }

            buffer.rewind()
            processingBitmap!!.copyPixelsFromBuffer(buffer)

            val startTime = System.currentTimeMillis()
            
            // LLAMADA AL NDK (JNI)
            processFrame(
                processingBitmap!!,
                transformationAlpha,
                isInCameraEffectEnabled,
                isChromaEnabled,
                chromaColor,
                chromaThreshold,
                bgBitmap,
                isNoiseEnabled,
                gaussianNoiseStd,
                speckleNoiseStd,
                isFilterEnabled,
                filterType,
                filterKernelSize
            )
            
            val latency = System.currentTimeMillis() - startTime

            // Transformación de matriz para visualización correcta
            val rotationDegrees = imageProxy.imageInfo.rotationDegrees
            val matrix = Matrix()
            if (rotationDegrees != 0) matrix.postRotate(rotationDegrees.toFloat())
            if (cameraLensFacing == CameraSelector.LENS_FACING_FRONT) {
                matrix.postScale(-1f, 1f)
                val finalWidth = if (rotationDegrees == 90 || rotationDegrees == 270) height else width
                matrix.postTranslate(finalWidth.toFloat(), 0f)
            }
            
            displayBitmap = Bitmap.createBitmap(processingBitmap!!, 0, 0, width, height, matrix, false)

            runOnUiThread {
                binding.processedImageView.setImageBitmap(displayBitmap)
                updateStats(latency)
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error en proceso: ${e.message}")
        } finally {
            imageProxy.close()
        }
    }

    private fun updateStats(latency: Long) {
        frameCount++
        val now = System.currentTimeMillis()
        if (now - lastFpsTime >= 1000) {
            val fps = (frameCount * 1000f) / (now - lastFpsTime)
            binding.textFps.text = String.format("FPS: %.1f", fps)
            frameCount = 0
            lastFpsTime = now
        }
        binding.textLatency.text = "Latencia: ${latency} ms"
    }

    private fun allPermissionsGranted() = REQUIRED_PERMISSIONS.all {
        ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            if (allPermissionsGranted()) startCamera() else finish()
        }
    }

    // DECLARACIÓN JNI (Consistente con native-lib.cpp)
    private external fun processFrame(
        bitmap: Bitmap,
        alpha: Float,
        isStrussEnabled: Boolean,
        isChromaEnabled: Boolean,
        chromaColor: Int,
        chromaThreshold: Int,
        bgBitmap: Bitmap?,
        isNoiseEnabled: Boolean,
        gaussianNoiseStdDev: Float,
        speckleNoiseStdDev: Float,
        isFilterEnabled: Boolean,
        filterType: Int,
        filterKernelSize: Int
    )

    companion object {
        private const val TAG = "MainActivity"
        private const val REQUEST_CODE_PERMISSIONS = 10
        private val REQUIRED_PERMISSIONS = arrayOf(Manifest.permission.CAMERA)

        init {
            System.loadLibrary("practiau2")
        }
    }
}