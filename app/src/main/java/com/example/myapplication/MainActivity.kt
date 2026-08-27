package com.example.imageupload

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.imageupload.databinding.ActivityMainBinding
import com.example.imageupload.network.ApiClient
import com.example.imageupload.network.UploadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var imageCapture: ImageCapture? = null
    private lateinit var cameraExecutor: ExecutorService

    private val REQUEST_CAMERA_PERMISSION = 100
    private val SERVER_URL = "http://10.0.0.60:3000"

    private var photoCount = 0
    private var uploadCount = 0
    private var isCapturing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Hide unnecessary views
        binding.uploadButton.visibility = View.GONE
        binding.progressBar.visibility = View.GONE

        cameraExecutor = Executors.newSingleThreadExecutor()

        // Tap camera preview to take photo
        binding.imageView.setOnClickListener {
            if (!isCapturing) {
                capturePhoto()
            }
        }

        // Request camera permission
        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA_PERMISSION
            )
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            val cameraProvider: ProcessCameraProvider = cameraProviderFuture.get()

            // Preview
            val preview = androidx.camera.core.Preview.Builder()
                .build()
                .also {
                    it.setSurfaceProvider(binding.imageView.surfaceProvider)
                }

            // Image Capture - NO TARGET RESOLUTION (use device default)
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setJpegQuality(100)
                .setFlashMode(ImageCapture.FLASH_MODE_AUTO)
                // REMOVED: .setTargetResolution() - this was causing zoom!
                .build()

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                val camera = cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageCapture!!)
                camera.cameraControl.setZoomRatio(1f)  // No zoom
                updateStatus("Ready - Tap to capture")
            } catch (exc: Exception) {
                Log.e("CameraX", "Use case binding failed", exc)
            }

        }, ContextCompat.getMainExecutor(this))
    }

    private fun capturePhoto() {
        isCapturing = true
        updateStatus("Capturing...")

        val photoFile = createImageFile()
        val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()

        imageCapture?.takePicture(
            outputOptions,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exc: ImageCaptureException) {
                    Log.e("CameraX", "Photo capture failed: ${exc.message}", exc)
                    isCapturing = false
                    updateStatus("Capture failed - Tap to retry")
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    photoCount++
                    Log.d("MainActivity", "Photo taken: #$photoCount")
                    updateStatus("Photos: $photoCount | Uploading...")

                    // Upload in background
                    uploadImageAndDelete(photoFile)
                }
            }
        )
    }

    private fun createImageFile(): File {
        val timeStamp: String = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val storageDir: File = cacheDir

        if (!storageDir.exists()) {
            storageDir.mkdirs()
        }

        return File.createTempFile(
            "IMG_${timeStamp}_",
            ".jpg",
            storageDir
        )
    }

    private fun uploadImageAndDelete(file: File) {
        CoroutineScope(Dispatchers.Main).launch {
            try {
                if (!file.exists()) {
                    Log.e("MainActivity", "File not found")
                    isCapturing = false
                    updateStatus("Ready - Tap to capture")
                    return@launch
                }

                Log.d("MainActivity", "File size: ${file.length()} bytes")

                val requestBody = file.asRequestBody("image/jpeg".toMediaType())
                val multipartBody = MultipartBody.Part.createFormData(
                    "image",
                    file.name,
                    requestBody
                )

                withContext(Dispatchers.IO) {
                    try {
                        val uploadService = ApiClient.getClient(SERVER_URL).create(UploadService::class.java)
                        val response = uploadService.uploadImage(multipartBody)

                        withContext(Dispatchers.Main) {
                            if (response.isSuccessful) {
                                uploadCount++
                                Log.d("MainActivity", "Upload successful: #$uploadCount")
                                updateStatus("Photos: $photoCount | Uploaded: $uploadCount - Ready")
                            } else {
                                Log.e("MainActivity", "Upload failed: ${response.code()}")
                                updateStatus("Upload failed - Tap to retry")
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("MainActivity", "Upload error: ${e.message}")
                        withContext(Dispatchers.Main) {
                            updateStatus("Upload error - Tap to retry")
                        }
                    } finally {
                        try {
                            if (file.exists()) {
                                file.delete()
                                Log.d("MainActivity", "File deleted: ${file.name}")
                            }
                        } catch (e: Exception) {
                            Log.e("MainActivity", "Error deleting file: ${e.message}")
                        }
                        withContext(Dispatchers.Main) {
                            isCapturing = false
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("MainActivity", "Error: ${e.message}")
                isCapturing = false
                updateStatus("Error - Tap to retry")
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA_PERMISSION) {
            if (allPermissionsGranted()) {
                startCamera()
            } else {
                Toast.makeText(this, "Camera permission required", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun allPermissionsGranted() = ContextCompat.checkSelfPermission(
        this, Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED

    private fun updateStatus(text: String) {
        binding.root.findViewById<android.widget.TextView>(android.R.id.text1)?.text = text
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}