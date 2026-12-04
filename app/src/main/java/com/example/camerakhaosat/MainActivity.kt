package com.example.camerakhaosat

import android.Manifest
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var viewFinder: PreviewView
    private lateinit var projectSpinner: Spinner
    private lateinit var tvCounter: TextView
    private lateinit var btnFlash: Button

    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private lateinit var cameraExecutor: ExecutorService

    private var isFlashOn = false
    private var shotCount = 0
    private val projects = mutableListOf<String>()
    private lateinit var spinnerAdapter: ArrayAdapter<String>

    companion object {
        private const val REQUEST_CODE_PERMISSIONS = 10
        private const val PREFS_NAME = "CameraKhaoSatPrefs"
        private const val KEY_PROJECTS = "projects_list"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        viewFinder = findViewById(R.id.viewFinder)
        projectSpinner = findViewById(R.id.projectSpinner)
        tvCounter = findViewById(R.id.tvCounter)
        btnFlash = findViewById(R.id.btnFlash)

        cameraExecutor = Executors.newSingleThreadExecutor()

        setupProjects()

        findViewById<Button>(R.id.btnAddProject).setOnClickListener { showAddProjectDialog() }
        findViewById<Button>(R.id.btnDeleteProject).setOnClickListener { deleteCurrentProject() }
        findViewById<Button>(R.id.btnCapture).setOnClickListener { takePhoto() }
        btnFlash.setOnClickListener { toggleFlash() }

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, requiredPermissions(), REQUEST_CODE_PERMISSIONS)
        }
    }

    private fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            arrayOf(Manifest.permission.CAMERA, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            arrayOf(Manifest.permission.CAMERA)
        }
    }

    private fun allPermissionsGranted() = requiredPermissions().all {
        ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            if (allPermissionsGranted()) {
                startCamera()
            } else {
                Toast.makeText(this, "Cần cấp quyền Camera để sử dụng!", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    private fun setupProjects() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_PROJECTS, "Du_An_A|||Du_An_B") ?: "Du_An_A"
        projects.clear()
        projects.addAll(saved.split("|||").filter { it.isNotBlank() })
        if (projects.isEmpty()) projects.add("Khao_Sat_Chung")

        spinnerAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, projects)
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        projectSpinner.adapter = spinnerAdapter
    }

    private fun saveProjects() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_PROJECTS, projects.joinToString("|||")).apply()
    }

    private fun showAddProjectDialog() {
        val input = EditText(this)
        input.hint = "VD: Cong_Trinh_C"
        AlertDialog.Builder(this)
            .setTitle("Thêm tên dự án mới")
            .setView(input)
            .setPositiveButton("Thêm") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    if (!projects.contains(name)) {
                        projects.add(0, name)
                        saveProjects()
                        spinnerAdapter.notifyDataSetChanged()
                    }
                    projectSpinner.setSelection(projects.indexOf(name))
                    shotCount = 0
                    tvCounter.text = "Ảnh: 0"
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun deleteCurrentProject() {
        if (projects.size <= 1) {
            Toast.makeText(this, "Phải giữ lại ít nhất 1 dự án", Toast.LENGTH_SHORT).show()
            return
        }
        val current = projectSpinner.selectedItem?.toString() ?: return
        AlertDialog.Builder(this)
            .setTitle("Xóa dự án")
            .setMessage("Xóa \"$current\" khỏi danh sách?")
            .setPositiveButton("Xóa") { _, _ ->
                projects.remove(current)
                saveProjects()
                spinnerAdapter.notifyDataSetChanged()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(viewFinder.surfaceProvider)
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageCapture)
            } catch (e: Exception) {
                Toast.makeText(this, "Lỗi mở camera: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun toggleFlash() {
        isFlashOn = !isFlashOn
        camera?.cameraControl?.enableTorch(isFlashOn)
        btnFlash.text = if (isFlashOn) "Flash: BẬT" else "Flash: TẮT"
    }

    private fun takePhoto() {
        val imageCapture = imageCapture ?: return

        // Hiệu ứng nháy nhẹ màn hình báo đã chụp
        viewFinder.alpha = 0.3f
        viewFinder.postDelayed({ viewFinder.alpha = 1.0f }, 80)

        val rawProject = projectSpinner.selectedItem?.toString() ?: "Khao_Sat"
        val safeProject = rawProject.replace(Regex("[^a-zA-Z0-9À-ỹ_\\-]"), "_")
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val fileName = "${safeProject}_${timeStamp}"

        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/KhaoSat/$safeProject")
            }
        }

        val outputOptions = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues
        ).build()

        imageCapture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exc: ImageCaptureException) {
                    Toast.makeText(baseContext, "Lỗi lưu ảnh: ${exc.message}", Toast.LENGTH_SHORT).show()
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    shotCount++
                    tvCounter.text = "Ảnh: $shotCount"
                }
            }
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
