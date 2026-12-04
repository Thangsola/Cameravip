package com.example.camerakhaosat

import android.Manifest
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var viewFinder: PreviewView
    private lateinit var gridOverlay: View
    private lateinit var focusIndicator: View
    private lateinit var tvSyncStatus: TextView
    private lateinit var btnFlash: Button
    private lateinit var tvZoomLevel: TextView
    private lateinit var btnZoom06: Button
    private lateinit var btnZoom1: Button
    private lateinit var btnZoom2: Button
    private lateinit var btnZoom5: Button
    private lateinit var exposureLayout: LinearLayout
    private lateinit var seekExposure: SeekBar
    private lateinit var layoutProjectBar: LinearLayout
    private lateinit var tvSelectedProject: TextView
    private lateinit var ivLastPhoto: ImageView
    private lateinit var tvCounter: TextView
    private lateinit var btnCapture: Button
    private lateinit var tvPendingBadge: TextView

    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private lateinit var cameraExecutor: ExecutorService

    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var currentZoomRatio = 1.0f
    private var minZoomRatio = 1.0f
    private var maxZoomRatio = 5.0f

    private val projects = mutableListOf<String>()
    private var selectedProjectIndex = 0

    companion object {
        private const val REQUEST_CODE_PERMISSIONS = 10
        private const val KEY_SELECTED_INDEX = "selected_project_index"
        private const val KEY_NAME_FORMAT = "file_name_format"
        private const val KEY_GRID = "show_grid"
        private const val KEY_MAX_QUALITY = "max_quality"
    }

    private val syncReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshAllStatusUI()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        styleCustomShapes()
        cameraExecutor = Executors.newSingleThreadExecutor()

        loadProjects()
        applySavedVisualSettings()
        setupTouchGestures()
        refreshAllStatusUI()

        layoutProjectBar.setOnClickListener { showProjectPickerDialog() }

        findViewById<LinearLayout>(R.id.layoutGalleryBtn).setOnClickListener {
            val intent = Intent(this, GalleryActivity::class.java).apply {
                putExtra("FILTER_PROJECT", getCurrentProjectName())
            }
            startActivity(intent)
        }

        findViewById<LinearLayout>(R.id.layoutSyncBtn).setOnClickListener {
            val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
            val gasUrl = prefs.getString(SyncManager.KEY_GAS_URL, "") ?: ""
            if (gasUrl.isEmpty()) {
                showSettingsDialog()
            } else {
                SyncManager.triggerBackgroundSync(this)
                Toast.makeText(this, "Đang đẩy ảnh lên Google Drive...", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnSettings).setOnClickListener { showSettingsDialog() }
        btnCapture.setOnClickListener { takePhoto() }
        btnFlash.setOnClickListener { cycleFlashMode() }

        btnZoom06.setOnClickListener { setZoom(minZoomRatio) }
        btnZoom1.setOnClickListener { setZoom(1.0f) }
        btnZoom2.setOnClickListener { setZoom(2.0f) }
        btnZoom5.setOnClickListener { setZoom(5.0f) }

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, requiredPermissions(), REQUEST_CODE_PERMISSIONS)
        }

        SyncManager.purgeExpiredSyncedPhotos(this)
        if (SyncManager.getPendingCount(this) > 0) {
            SyncManager.triggerBackgroundSync(this)
        }
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this,
            syncReceiver,
            IntentFilter(SyncManager.ACTION_SYNC_UPDATED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        SyncManager.purgeExpiredSyncedPhotos(this)
        refreshAllStatusUI()
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(syncReceiver)
    }

    private fun bindViews() {
        viewFinder = findViewById(R.id.viewFinder)
        gridOverlay = findViewById(R.id.gridOverlay)
        focusIndicator = findViewById(R.id.focusIndicator)
        tvSyncStatus = findViewById(R.id.tvSyncStatus)
        btnFlash = findViewById(R.id.btnFlash)
        tvZoomLevel = findViewById(R.id.tvZoomLevel)
        btnZoom06 = findViewById(R.id.btnZoom06)
        btnZoom1 = findViewById(R.id.btnZoom1)
        btnZoom2 = findViewById(R.id.btnZoom2)
        btnZoom5 = findViewById(R.id.btnZoom5)
        exposureLayout = findViewById(R.id.exposureLayout)
        seekExposure = findViewById(R.id.seekExposure)
        layoutProjectBar = findViewById(R.id.layoutProjectBar)
        tvSelectedProject = findViewById(R.id.tvSelectedProject)
        ivLastPhoto = findViewById(R.id.ivLastPhoto)
        tvCounter = findViewById(R.id.tvCounter)
        btnCapture = findViewById(R.id.btnCapture)
        tvPendingBadge = findViewById(R.id.tvPendingBadge)
    }

    private fun styleCustomShapes() {
        layoutProjectBar.background = GradientDrawable().apply {
            setColor(0xFFE0F2FE.toInt())
            cornerRadius = 24f
            setStroke(2, 0xFF7DD3FC.toInt())
        }
        btnCapture.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xFFFFFFFF.toInt())
            setStroke(8, 0xFFCBD5E1.toInt())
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
            if (allPermissionsGranted()) startCamera() else finish()
        }
    }

    // --- QUẢN LÝ DỰ ÁN (CHỈ CẦN NHẬP TÊN) ---
    private fun loadProjects() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val jsonStr = prefs.getString(SyncManager.KEY_PROJECTS_LIST, null)
        projects.clear()

        if (jsonStr != null) {
            try {
                val arr = JSONArray(jsonStr)
                for (i in 0 until arr.length()) {
                    val name = arr.getString(i)
                    if (name.isNotBlank()) projects.add(name)
                }
            } catch (e: Exception) {}
        }

        if (projects.isEmpty()) {
            projects.add("Du_An_A")
            projects.add("Du_An_B")
            saveProjects()
        }

        selectedProjectIndex = prefs.getInt(KEY_SELECTED_INDEX, 0).coerceIn(0, projects.lastIndex)
    }

    private fun saveProjects() {
        val arr = JSONArray()
        projects.forEach { arr.put(it) }
        getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(SyncManager.KEY_PROJECTS_LIST, arr.toString())
            .putInt(KEY_SELECTED_INDEX, selectedProjectIndex)
            .apply()
    }

    private fun getCurrentProjectName(): String {
        return if (selectedProjectIndex in projects.indices) projects[selectedProjectIndex] else "Khao_Sat"
    }

    private fun showProjectPickerDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 16)
        }

        val btnNew = Button(this).apply {
            text = "+ Thêm dự án mới"
            backgroundTintList = ColorStateList.valueOf(0xFF10B981.toInt())
            setTextColor(0xFFFFFFFF.toInt())
        }
        container.addView(btnNew)

        val scroll = ScrollView(this)
        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 16, 0, 0)
        }
        scroll.addView(listLayout)
        container.addView(scroll)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Chọn dự án")
            .setView(container)
            .setNegativeButton("Đóng", null)
            .create()

        btnNew.setOnClickListener {
            dialog.dismiss()
            showAddOrEditProjectDialog(editIndex = -1)
        }

        projects.forEachIndexed { index, name ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(12, 12, 8, 12)
                if (index == selectedProjectIndex) setBackgroundColor(0xFFE0F2FE.toInt())
            }

            val tvName = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                text = "${if (index == selectedProjectIndex) "✔ " else ""}$name"
                textSize = 15f
                setTextColor(0xFF0F172A.toInt())
                setOnClickListener {
                    selectedProjectIndex = index
                    saveProjects()
                    refreshAllStatusUI()
                    dialog.dismiss()
                }
            }

            val btnEdit = Button(this).apply {
                text = "✎"
                layoutParams = LinearLayout.LayoutParams(105, 95)
                setOnClickListener {
                    dialog.dismiss()
                    showAddOrEditProjectDialog(editIndex = index)
                }
            }

            val btnDel = Button(this).apply {
                text = "🗑"
                layoutParams = LinearLayout.LayoutParams(105, 95)
                setOnClickListener {
                    if (projects.size <= 1) {
                        Toast.makeText(this@MainActivity, "Phải giữ ít nhất 1 dự án", Toast.LENGTH_SHORT).show()
                    } else {
                        projects.removeAt(index)
                        selectedProjectIndex = selectedProjectIndex.coerceIn(0, projects.lastIndex)
                        saveProjects()
                        refreshAllStatusUI()
                        dialog.dismiss()
                        showProjectPickerDialog()
                    }
                }
            }

            row.addView(tvName)
            row.addView(btnEdit)
            row.addView(btnDel)
            listLayout.addView(row)
        }

        dialog.show()
    }

    private fun showAddOrEditProjectDialog(editIndex: Int) {
        val isEdit = editIndex >= 0
        val currentName = if (isEdit) projects[editIndex] else ""

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 30, 50, 10)
        }

        val etName = EditText(this).apply {
            hint = "Nhập tên dự án (VD: A Ninh - Vinh Tan)"
            setText(currentName)
        }
        layout.addView(etName)

        AlertDialog.Builder(this)
            .setTitle(if (isEdit) "Đổi tên dự án" else "Thêm dự án mới")
            .setView(layout)
            .setPositiveButton("Lưu") { _, _ ->
                val name = etName.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(this, "Vui lòng nhập tên dự án!", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (isEdit) {
                    projects[editIndex] = name
                    selectedProjectIndex = editIndex
                } else {
                    val existIdx = projects.indexOfFirst { it.equals(name, ignoreCase = true) }
                    if (existIdx >= 0) {
                        selectedProjectIndex = existIdx
                    } else {
                        projects.add(0, name)
                        selectedProjectIndex = 0
                    }
                }
                saveProjects()
                refreshAllStatusUI()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    // --- CÀI ĐẶT GỌN NHẸ (1 LINK DRIVE GỐC + AUTO STT) ---
    private fun showSettingsDialog() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)

        val scrollView = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 30, 50, 20)
        }

        val tvGas = TextView(this).apply { text = "1. Link Google Apps Script (Web App URL):"; textSize = 14f }
        val etGas = EditText(this).apply {
            hint = "https://script.google.com/macros/s/.../exec"
            setText(prefs.getString(SyncManager.KEY_GAS_URL, ""))
        }

        val tvRoot = TextView(this).apply { text = "\n2. Link thư mục Drive gốc (tự tạo thư mục con theo tên dự án):"; textSize = 14f }
        val etRoot = EditText(this).apply {
            hint = "Dán 1 link thư mục gốc trên Drive"
            setText(prefs.getString(SyncManager.KEY_ROOT_FOLDER_ID, ""))
        }

        val tvClean = TextView(this).apply { text = "\n3. Tự động xóa ảnh trên máy sau khi lên Drive:"; textSize = 14f }
        val spClean = Spinner(this)
        val cleanModes = listOf(
            "Tự xóa sau 24 giờ (Giữ lại xem & gửi Zalo trong ngày)",
            "Xóa ngay lập tức khi Drive nhận xong 100%"
        )
        spClean.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, cleanModes)
        spClean.setSelection(prefs.getInt(SyncManager.KEY_CLEANUP_MODE, 0))

        val tvFormat = TextView(this).apply { text = "\n4. Kiểu đặt tên file ảnh (Tự động tăng số thứ tự):"; textSize = 14f }
        val spFormat = Spinner(this)
        val formats = listOf(
            "TênDựÁn_001 (Số thứ tự tự động)",
            "TênDựÁn_NgàyGiờ (20261204_215300)",
            "TênDựÁn_Ngày_001 (20261204_001)"
        )
        spFormat.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, formats)
        spFormat.setSelection(prefs.getInt(KEY_NAME_FORMAT, 0))

        val cbMaxQuality = CheckBox(this).apply {
            text = "Ảnh nét tối đa (Chất lượng gốc)"
            isChecked = prefs.getBoolean(KEY_MAX_QUALITY, true)
        }
        val cbGrid = CheckBox(this).apply {
            text = "Hiện lưới căn chỉnh 3x3"
            isChecked = prefs.getBoolean(KEY_GRID, false)
        }

        layout.addView(tvGas)
        layout.addView(etGas)
        layout.addView(tvRoot)
        layout.addView(etRoot)
        layout.addView(tvClean)
        layout.addView(spClean)
        layout.addView(tvFormat)
        layout.addView(spFormat)
        layout.addView(cbMaxQuality)
        layout.addView(cbGrid)
        scrollView.addView(layout)

        AlertDialog.Builder(this)
            .setTitle("Cài đặt Drive & Camera")
            .setView(scrollView)
            .setPositiveButton("Lưu") { _, _ ->
                val oldQuality = prefs.getBoolean(KEY_MAX_QUALITY, true)
                val newQuality = cbMaxQuality.isChecked
                val cleanGas = etGas.text.toString().trim()
                val cleanRoot = SyncManager.extractDriveFolderId(etRoot.text.toString())

                prefs.edit()
                    .putString(SyncManager.KEY_GAS_URL, cleanGas)
                    .putString(SyncManager.KEY_ROOT_FOLDER_ID, cleanRoot)
                    .putInt(SyncManager.KEY_CLEANUP_MODE, spClean.selectedItemPosition)
                    .putInt(KEY_NAME_FORMAT, spFormat.selectedItemPosition)
                    .putBoolean(KEY_MAX_QUALITY, newQuality)
                    .putBoolean(KEY_GRID, cbGrid.isChecked)
                    .apply()

                applySavedVisualSettings()
                refreshAllStatusUI()
                if (oldQuality != newQuality) startCamera()
                if (cleanGas.isNotEmpty() && SyncManager.getPendingCount(this) > 0) {
                    SyncManager.triggerBackgroundSync(this)
                }
                Toast.makeText(this, "Đã lưu cài đặt", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun applySavedVisualSettings() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        gridOverlay.visibility = if (prefs.getBoolean(KEY_GRID, false)) View.VISIBLE else View.GONE
    }

    private fun refreshAllStatusUI() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val gasUrl = prefs.getString(SyncManager.KEY_GAS_URL, "") ?: ""
        val currentProjName = getCurrentProjectName()
        val records = SyncManager.getAllRecords(this)
        val pendingCount = records.count { it.status == "PENDING" }
        val projectPhotoCount = records.count { it.projectName == currentProjName }

        tvSelectedProject.text = "📁 $currentProjName"
        tvCounter.text = projectPhotoCount.toString()

        val latestRecord = records.firstOrNull { it.projectName == currentProjName } ?: records.firstOrNull()
        if (latestRecord != null) {
            updateThumbnail(Uri.parse(latestRecord.uri))
        } else {
            ivLastPhoto.setImageResource(android.R.drawable.ic_menu_gallery)
        }

        if (pendingCount > 0) {
            tvPendingBadge.visibility = View.VISIBLE
            tvPendingBadge.text = pendingCount.toString()
        } else {
            tvPendingBadge.visibility = View.GONE
        }

        if (gasUrl.isEmpty()) {
            tvSyncStatus.text = "⚠ Chưa dán link GAS (Bấm ⚙)"
            tvSyncStatus.setTextColor(0xFFFACC15.toInt())
        } else if (pendingCount > 0) {
            tvSyncStatus.text = "⏳ Chờ mạng đẩy Drive: $pendingCount ảnh"
            tvSyncStatus.setTextColor(0xFFFB923C.toInt())
        } else {
            tvSyncStatus.text = "✅ Đã đồng bộ Drive"
            tvSyncStatus.setTextColor(0xFF4ADE80.toInt())
        }
    }

    // --- CAMERAX, ZOOM DỌC, FOCUS & CHỈNH SÁNG ---
    private fun startCamera() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val isMaxQuality = prefs.getBoolean(KEY_MAX_QUALITY, true)

        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(viewFinder.surfaceProvider)
            }

            val captureMode = if (isMaxQuality) {
                ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
            } else {
                ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(captureMode)
                .setFlashMode(flashMode)
                .setJpegQuality(95)
                .build()

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
                setupZoomAndExposure()
            } catch (e: Exception) {
                Toast.makeText(this, "Lỗi mở camera: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun setupZoomAndExposure() {
        val cam = camera ?: return
        val zoomState = cam.cameraInfo.zoomState.value
        if (zoomState != null) {
            minZoomRatio = zoomState.minZoomRatio
            maxZoomRatio = zoomState.maxZoomRatio
            currentZoomRatio = zoomState.zoomRatio

            btnZoom06.visibility = if (minZoomRatio < 0.95f) {
                btnZoom06.text = String.format(Locale.US, "%.1fx", minZoomRatio)
                View.VISIBLE
            } else View.GONE

            btnZoom2.visibility = if (maxZoomRatio >= 2.0f) View.VISIBLE else View.GONE
            btnZoom5.visibility = if (maxZoomRatio >= 5.0f) View.VISIBLE else View.GONE
            updateZoomUI(currentZoomRatio)
        }

        val expState = cam.cameraInfo.exposureState
        if (expState.isExposureCompensationSupported) {
            val range = expState.exposureCompensationRange
            seekExposure.max = range.upper - range.lower
            seekExposure.progress = expState.exposureCompensationIndex - range.lower
            seekExposure.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) cam.cameraControl.setExposureCompensationIndex(progress + range.lower)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
    }

    private fun setZoom(targetRatio: Float) {
        val clamped = targetRatio.coerceIn(minZoomRatio, maxZoomRatio)
        camera?.cameraControl?.setZoomRatio(clamped)
        currentZoomRatio = clamped
        updateZoomUI(clamped)
    }

    private fun updateZoomUI(ratio: Float) {
        tvZoomLevel.text = String.format(Locale.US, "%.1fx", ratio)
        val defaultColor = ColorStateList.valueOf(0xFF334155.toInt())
        val activeColor = ColorStateList.valueOf(0xFFEAB308.toInt())

        btnZoom06.backgroundTintList = defaultColor; btnZoom06.setTextColor(0xFFFFFFFF.toInt())
        btnZoom1.backgroundTintList = defaultColor; btnZoom1.setTextColor(0xFFFFFFFF.toInt())
        btnZoom2.backgroundTintList = defaultColor; btnZoom2.setTextColor(0xFFFFFFFF.toInt())
        btnZoom5.backgroundTintList = defaultColor; btnZoom5.setTextColor(0xFFFFFFFF.toInt())

        when {
            ratio < 0.95f -> { btnZoom06.backgroundTintList = activeColor; btnZoom06.setTextColor(0xFF000000.toInt()) }
            ratio in 0.95f..1.5f -> { btnZoom1.backgroundTintList = activeColor; btnZoom1.setTextColor(0xFF000000.toInt()) }
            ratio in 1.51f..3.5f -> { btnZoom2.backgroundTintList = activeColor; btnZoom2.setTextColor(0xFF000000.toInt()) }
            ratio > 3.5f -> { btnZoom5.backgroundTintList = activeColor; btnZoom5.setTextColor(0xFF000000.toInt()) }
        }
    }

    private fun setupTouchGestures() {
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                setZoom((currentZoomRatio * detector.scaleFactor).coerceIn(minZoomRatio, maxZoomRatio))
                return true
            }
        })

        val tapDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                focusAtPoint(e.x, e.y)
                return true
            }
        })

        viewFinder.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (!scaleDetector.isInProgress) tapDetector.onTouchEvent(event)
            true
        }
    }

    private fun focusAtPoint(x: Float, y: Float) {
        val cam = camera ?: return
        val point = viewFinder.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)

        focusIndicator.x = x - focusIndicator.width / 2f
        focusIndicator.y = y - focusIndicator.height / 2f
        focusIndicator.visibility = View.VISIBLE
        focusIndicator.postDelayed({ focusIndicator.visibility = View.GONE }, 1000)

        if (cam.cameraInfo.exposureState.isExposureCompensationSupported) {
            exposureLayout.visibility = View.VISIBLE
            exposureLayout.removeCallbacks(hideExposureRunnable)
            exposureLayout.postDelayed(hideExposureRunnable, 3500)
        }
    }

    private val hideExposureRunnable = Runnable { exposureLayout.visibility = View.GONE }

    private fun cycleFlashMode() {
        flashMode = when (flashMode) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
            ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
            else -> ImageCapture.FLASH_MODE_OFF
        }
        imageCapture?.flashMode = flashMode
        btnFlash.text = when (flashMode) {
            ImageCapture.FLASH_MODE_ON -> "⚡ Bật"
            ImageCapture.FLASH_MODE_AUTO -> "⚡ Tự động"
            else -> "⚡ Tắt"
        }
    }

    // --- CHỤP LIÊN TỤC & ĐÁNH SỐ TỰ ĐỘNG ---
    private fun getSafeProjectName(): String {
        return getCurrentProjectName().replace(Regex("[^a-zA-Z0-9À-ỹ_\\-]"), "_")
    }

    private fun generateFileName(safeProject: String): String {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val formatType = prefs.getInt(KEY_NAME_FORMAT, 0)

        val seqKey = "seq_$safeProject"
        val currentSeq = prefs.getInt(seqKey, 1)
        val seqStr = String.format(Locale.US, "%03d", currentSeq)

        val dateTimeStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val dateStr = SimpleDateFormat("yyyyMMdd", Locale.US).format(System.currentTimeMillis())

        if (formatType == 0 || formatType == 2) {
            prefs.edit().putInt(seqKey, currentSeq + 1).apply()
        }

        return when (formatType) {
            1 -> "${safeProject}_${dateTimeStr}"
            2 -> "${safeProject}_${dateStr}_${seqStr}"
            else -> "${safeProject}_${seqStr}"
        }
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return

        viewFinder.alpha = 0.35f
        viewFinder.postDelayed({ viewFinder.alpha = 1.0f }, 75)

        val currentProjName = getCurrentProjectName()
        val safeProject = getSafeProjectName()
        val fileName = generateFileName(safeProject)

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

        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exc: ImageCaptureException) {
                    Toast.makeText(baseContext, "Lỗi lưu ảnh: ${exc.message}", Toast.LENGTH_SHORT).show()
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    output.savedUri?.let { uri ->
                        SyncManager.addNewPhoto(
                            this@MainActivity,
                            uri,
                            fileName,
                            currentProjName,
                            safeProject
                        )
                        refreshAllStatusUI()
                    }
                }
            }
        )
    }

    private fun updateThumbnail(uri: Uri) {
        try {
            val options = BitmapFactory.Options().apply { inSampleSize = 8 }
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)?.let { ivLastPhoto.setImageBitmap(it) }
            }
        } catch (e: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
