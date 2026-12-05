package com.example.camerakhaosat

import android.Manifest
import android.annotation.SuppressLint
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
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Geocoder
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.view.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*
import com.google.android.gms.tasks.CancellationTokenSource
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.atan2

class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var viewFinder: PreviewView
    private lateinit var gridOverlay: View
    private lateinit var levelGaugeContainer: View
    private lateinit var levelIndicatorBar: View
    private lateinit var focusIndicator: View
    private lateinit var tvTimerCountdown: TextView
    private lateinit var tvSyncStatus: TextView
    private lateinit var btnTimer: Button
    private lateinit var btnAspectRatio: Button
    private lateinit var btnStampToggle: Button
    private lateinit var btnFlash: Button
    private lateinit var tvZoomLevel: TextView
    private lateinit var btnZoom06: Button
    private lateinit var btnZoom1: Button
    private lateinit var btnZoom2: Button
    private lateinit var btnZoom5: Button
    private lateinit var exposureLayout: LinearLayout
    private lateinit var seekExposure: SeekBar
    private lateinit var liveWatermarkBox: LinearLayout
    private lateinit var tvLiveTime: TextView
    private lateinit var tvLiveDetails: TextView
    private lateinit var layoutProjectBar: LinearLayout
    private lateinit var tvSelectedProject: TextView
    private lateinit var btnQuickNote: Button
    private lateinit var ivLastPhoto: ImageView
    private lateinit var tvCounter: TextView
    private lateinit var btnCapture: Button
    private lateinit var btnSwitchCamera: Button
    private lateinit var tvPendingBadge: TextView

    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var saveExecutor: ExecutorService
    private var sensorManager: SensorManager? = null
    private var accelerometer: Sensor? = null

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private var lastGeocodedLat = 0.0
    private var lastGeocodedLng = 0.0

    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var isWideAspect = false
    private var timerSeconds = 0
    private var isCountingDown = false
    private var currentZoomRatio = 1.0f
    private var minZoomRatio = 1.0f
    private var maxZoomRatio = 5.0f

    private val projects = mutableListOf<String>()
    private var selectedProjectIndex = 0
    private val localSeqCounter = AtomicInteger(0)

    @Volatile private var autoResolvedAddress: String = ""
    @Volatile private var lockedManualAddress: String = ""

    private val clockHandler = Handler(Looper.getMainLooper())
    private val clockRunnable = object : Runnable {
        override fun run() {
            updateLiveWatermarkPreview()
            clockHandler.postDelayed(this, 1000)
        }
    }

    companion object {
        private const val REQUEST_CODE_PERMISSIONS = 10
        private const val REQUEST_LOCATION_CODE = 11
        private const val KEY_SELECTED_INDEX = "selected_project_index"
        private const val KEY_NAME_FORMAT = "file_name_format"
        private const val KEY_GRID = "show_grid"
        private const val KEY_LEVEL = "show_level"
        private const val KEY_MAX_QUALITY = "max_quality"
        private const val KEY_LOCKED_ADDRESS = "locked_manual_address"
    }

    private val syncReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshAllStatusUI()
        }
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            if (lockedManualAddress.isNotEmpty()) return
            val loc = result.lastLocation ?: return
            handleNewLocation(loc)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        styleCustomShapes()
        cameraExecutor = Executors.newSingleThreadExecutor()
        saveExecutor = Executors.newFixedThreadPool(2)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        lockedManualAddress = prefs.getString(KEY_LOCKED_ADDRESS, "") ?: ""

        loadProjects()
        applySavedVisualSettings()
        updatePreviewAspectRatioUI()
        setupTouchGestures()
        refreshAllStatusUI()

        layoutProjectBar.setOnClickListener { showProjectPickerDialog() }
        btnQuickNote.setOnClickListener { showQuickNoteWithTagsDialog() }
        liveWatermarkBox.setOnClickListener { showAddressLockDialog() }

        btnTimer.setOnClickListener {
            timerSeconds = when (timerSeconds) {
                0 -> 3
                3 -> 5
                else -> 0
            }
            btnTimer.text = "⏱ ${timerSeconds}s"
            btnTimer.backgroundTintList = ColorStateList.valueOf(
                if (timerSeconds > 0) 0xFFD97706.toInt() else 0xFF334155.toInt()
            )
        }

        btnAspectRatio.setOnClickListener {
            isWideAspect = !isWideAspect
            btnAspectRatio.text = if (isWideAspect) "16:9" else "4:3"
            updatePreviewAspectRatioUI()
            startCamera()
        }

        btnStampToggle.setOnClickListener {
            val next = !prefs.getBoolean(WatermarkHelper.KEY_STAMP_ENABLED, true)
            prefs.edit().putBoolean(WatermarkHelper.KEY_STAMP_ENABLED, next).apply()
            applySavedVisualSettings()
            Toast.makeText(this, if (next) "Đã BẬT đóng dấu lên ảnh" else "Đã TẮT đóng dấu lên ảnh", Toast.LENGTH_SHORT).show()
        }

        // Nút chuyển Camera Trước / Sau
        btnSwitchCamera.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            btnSwitchCamera.animate().rotationBy(180f).setDuration(220L).start()
            startCamera()
        }

        findViewById<LinearLayout>(R.id.layoutGalleryBtn).setOnClickListener {
            val intent = Intent(this, GalleryActivity::class.java).apply {
                putExtra("FILTER_PROJECT", getCurrentProjectName())
            }
            startActivity(intent)
        }

        findViewById<LinearLayout>(R.id.layoutSyncBtn).setOnClickListener {
            showCloudSyncDialog()
        }

        findViewById<Button>(R.id.btnSettings).setOnClickListener { showCameraSetupDialog() }
        btnCapture.setOnClickListener { handleCaptureClick() }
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
            SyncManager.triggerBackgroundSync(this, forceRestart = true)
        }
    }

    private fun updatePreviewAspectRatioUI() {
        val lp = viewFinder.layoutParams as ConstraintLayout.LayoutParams
        lp.dimensionRatio = if (isWideAspect) "9:16" else "3:4"
        viewFinder.layoutParams = lp
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            handleCaptureClick()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this,
            syncReceiver,
            IntentFilter(SyncManager.ACTION_SYNC_UPDATED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        accelerometer?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        startFastHighAccuracyLocation()
        clockHandler.post(clockRunnable)
        SyncManager.purgeExpiredSyncedPhotos(this)
        refreshAllStatusUI()
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(syncReceiver)
        sensorManager?.unregisterListener(this)
        try { fusedLocationClient.removeLocationUpdates(locationCallback) } catch (_: Exception) {}
        clockHandler.removeCallbacks(clockRunnable)
    }

    @SuppressLint("MissingPermission")
    private fun startFastHighAccuracyLocation() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(WatermarkHelper.KEY_STAMP_GPS, false)) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        try {
            fusedLocationClient.lastLocation.addOnSuccessListener { loc ->
                if (loc != null && lockedManualAddress.isEmpty()) {
                    handleNewLocation(loc)
                }
            }

            val cts = CancellationTokenSource()
            fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
                .addOnSuccessListener { loc ->
                    if (loc != null && lockedManualAddress.isEmpty()) {
                        handleNewLocation(loc)
                    }
                }

            val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2000L)
                .setMinUpdateDistanceMeters(3f)
                .build()
            fusedLocationClient.requestLocationUpdates(req, locationCallback, Looper.getMainLooper())
        } catch (_: Exception) {}
    }

    private fun handleNewLocation(loc: Location) {
        val dist = FloatArray(1)
        Location.distanceBetween(lastGeocodedLat, lastGeocodedLng, loc.latitude, loc.longitude, dist)
        if (autoResolvedAddress.isEmpty() || dist[0] > 5f) {
            lastGeocodedLat = loc.latitude
            lastGeocodedLng = loc.longitude
            resolveGoogleAddressFast(loc.latitude, loc.longitude)
        }
    }

    private fun resolveGoogleAddressFast(lat: Double, lng: Double) {
        val coordFallback = String.format(Locale.US, "%.5f, %.5f", lat, lng)
        saveExecutor.execute {
            try {
                val geocoder = Geocoder(this, Locale("vi", "VN"))
                @Suppress("DEPRECATION")
                val list = geocoder.getFromLocation(lat, lng, 3)
                if (!list.isNullOrEmpty()) {
                    val best = list.maxByOrNull { (it.getAddressLine(0) ?: "").length } ?: list[0]
                    val rawLine = best.getAddressLine(0) ?: ""
                    val cleaned = rawLine
                        .replace(", Việt Nam", "")
                        .replace(", Vietnam", "")
                        .replace(Regex("[,\\s]+\\d{5,6}$"), "")
                        .trim()

                    if (cleaned.isNotEmpty()) {
                        autoResolvedAddress = cleaned
                        runOnUiThread { updateLiveWatermarkPreview() }
                        return@execute
                    }
                }
                if (autoResolvedAddress.isEmpty()) {
                    autoResolvedAddress = coordFallback
                    runOnUiThread { updateLiveWatermarkPreview() }
                }
            } catch (_: Exception) {
                if (autoResolvedAddress.isEmpty()) {
                    autoResolvedAddress = coordFallback
                    runOnUiThread { updateLiveWatermarkPreview() }
                }
            }
        }
    }

    private fun getEffectiveAddress(): String {
        return lockedManualAddress.ifEmpty { autoResolvedAddress }
    }

    private fun showAddressLockDialog() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val currentAddr = getEffectiveAddress()

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 24, 50, 10)
        }
        val tvHint = TextView(this).apply {
            text = "Sửa chính xác số nhà/ngõ hoặc bấm 'Khóa địa chỉ' để giữ cố định tại công trình:"
            textSize = 13f
        }
        val etAddr = EditText(this).apply {
            hint = "VD: Số 15 Lê Hồng Phong, TP Vinh, Nghệ An"
            setText(currentAddr)
        }
        layout.addView(tvHint)
        layout.addView(etAddr)

        AlertDialog.Builder(this)
            .setTitle("Địa chỉ đóng dấu lên ảnh")
            .setView(layout)
            .setPositiveButton("Khóa địa chỉ này") { _, _ ->
                val typed = etAddr.text.toString().trim()
                lockedManualAddress = typed
                prefs.edit()
                    .putString(KEY_LOCKED_ADDRESS, typed)
                    .putBoolean(WatermarkHelper.KEY_STAMP_GPS, true)
                    .apply()
                updateLiveWatermarkPreview()
                Toast.makeText(this, "Đã khóa địa chỉ cố định", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Tự động theo GPS") { _, _ ->
                lockedManualAddress = ""
                lastGeocodedLat = 0.0
                lastGeocodedLng = 0.0
                prefs.edit().remove(KEY_LOCKED_ADDRESS).apply()
                startFastHighAccuracyLocation()
                updateLiveWatermarkPreview()
                Toast.makeText(this, "Đã bật cập nhật địa chỉ tự động", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type != Sensor.TYPE_ACCELEROMETER) return
        val x = event.values[0]
        val y = event.values[1]
        val angleDeg = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
        val normalizedAngle = when {
            angleDeg > 45f -> angleDeg - 90f
            angleDeg < -45f -> angleDeg + 90f
            else -> angleDeg
        }
        levelIndicatorBar.rotation = -normalizedAngle
        if (abs(normalizedAngle) <= 1.2f) {
            levelIndicatorBar.setBackgroundColor(0xFF4ADE80.toInt())
        } else {
            levelIndicatorBar.setBackgroundColor(0xFFFACC15.toInt())
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun bindViews() {
        viewFinder = findViewById(R.id.viewFinder)
        gridOverlay = findViewById(R.id.gridOverlay)
        levelGaugeContainer = findViewById(R.id.levelGaugeContainer)
        levelIndicatorBar = findViewById(R.id.levelIndicatorBar)
        focusIndicator = findViewById(R.id.focusIndicator)
        tvTimerCountdown = findViewById(R.id.tvTimerCountdown)
        tvSyncStatus = findViewById(R.id.tvSyncStatus)
        btnTimer = findViewById(R.id.btnTimer)
        btnAspectRatio = findViewById(R.id.btnAspectRatio)
        btnStampToggle = findViewById(R.id.btnStampToggle)
        btnFlash = findViewById(R.id.btnFlash)
        tvZoomLevel = findViewById(R.id.tvZoomLevel)
        btnZoom06 = findViewById(R.id.btnZoom06)
        btnZoom1 = findViewById(R.id.btnZoom1)
        btnZoom2 = findViewById(R.id.btnZoom2)
        btnZoom5 = findViewById(R.id.btnZoom5)
        exposureLayout = findViewById(R.id.exposureLayout)
        seekExposure = findViewById(R.id.seekExposure)
        liveWatermarkBox = findViewById(R.id.liveWatermarkBox)
        tvLiveTime = findViewById(R.id.tvLiveTime)
        tvLiveDetails = findViewById(R.id.tvLiveDetails)
        layoutProjectBar = findViewById(R.id.layoutProjectBar)
        tvSelectedProject = findViewById(R.id.tvSelectedProject)
        btnQuickNote = findViewById(R.id.btnQuickNote)
        ivLastPhoto = findViewById(R.id.ivLastPhoto)
        tvCounter = findViewById(R.id.tvCounter)
        btnCapture = findViewById(R.id.btnCapture)
        btnSwitchCamera = findViewById(R.id.btnSwitchCamera)
        tvPendingBadge = findViewById(R.id.tvPendingBadge)

        viewFinder.scaleType = PreviewView.ScaleType.FIT_CENTER
        viewFinder.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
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
        btnSwitchCamera.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xCC1E293B.toInt())
            setStroke(2, 0xFF475569.toInt())
        }
        focusIndicator.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(0x00000000)
            setStroke(4, 0xFFFACC15.toInt())
        }
        liveWatermarkBox.background = GradientDrawable().apply {
            setColor(0x77000000)
            cornerRadius = 14f
        }
    }

    private fun requiredPermissions(): Array<String> {
        val list = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            list.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.toTypedArray()
    }

    private fun allPermissionsGranted() = requiredPermissions().all {
        ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                Toast.makeText(this, "Cần cấp quyền Camera để sử dụng!", Toast.LENGTH_LONG).show()
                finish()
            }
        } else if (requestCode == REQUEST_LOCATION_CODE) {
            startFastHighAccuracyLocation()
        }
    }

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

    private fun showQuickNoteWithTagsDialog() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val currentNote = prefs.getString(WatermarkHelper.KEY_QUICK_NOTE, "") ?: ""

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 24, 44, 10)
        }

        val etNote = EditText(this).apply {
            hint = "Nhập ghi chú hoặc chạm nhanh thẻ bên dưới"
            setText(currentNote)
        }
        layout.addView(etNote)

        val quickTags = listOf(
            "Trước thi công",
            "Đang thi công",
            "Nghiệm thu hoàn thành",
            "Lỗi cần khắc phục",
            "Hiện trạng ban đầu"
        )

        val tvTagTitle = TextView(this).apply {
            text = "\nChạm nhanh thẻ công trình:"
            textSize = 13f
            setTextColor(0xFF0369A1.toInt())
        }
        layout.addView(tvTagTitle)

        quickTags.forEach { tag ->
            val btnTag = Button(this).apply {
                text = "+ $tag"
                textSize = 13f
                isAllCaps = false
                backgroundTintList = ColorStateList.valueOf(0xFFE0F2FE.toInt())
                setTextColor(0xFF0F172A.toInt())
                setOnClickListener {
                    etNote.setText(tag)
                    etNote.setSelection(tag.length)
                }
            }
            layout.addView(btnTag)
        }

        AlertDialog.Builder(this)
            .setTitle("Ghi chú đóng dấu lên ảnh")
            .setView(layout)
            .setPositiveButton("Áp dụng") { _, _ ->
                prefs.edit().putString(WatermarkHelper.KEY_QUICK_NOTE, etNote.text.toString().trim()).apply()
                updateLiveWatermarkPreview()
            }
            .setNeutralButton("Xóa ghi chú") { _, _ ->
                prefs.edit().putString(WatermarkHelper.KEY_QUICK_NOTE, "").apply()
                updateLiveWatermarkPreview()
            }
            .setNegativeButton("Hủy", null)
            .show()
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
                gravity = Gravity.CENTER_VERTICAL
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

    // Bảng Cấu hình & Tùy chọn đồng bộ Google Drive (nút ☁ Đồng bộ)
    private fun showCloudSyncDialog() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val pendingCount = SyncManager.getPendingCount(this)
        val savedHours = prefs.getInt(SyncManager.KEY_CLEANUP_HOURS, 24)
        val savedNetworkMode = prefs.getInt(SyncManager.KEY_SYNC_NETWORK_MODE, 0)

        val scrollView = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 24, 50, 20)
        }

        val tvStatusInfo = TextView(this).apply {
            text = if (pendingCount > 0) {
                "Trạng thái: Đang có $pendingCount ảnh chờ đẩy lên Drive"
            } else {
                "Trạng thái: Tất cả ảnh đã được đồng bộ lên Drive"
            }
            textSize = 14f
            setTextColor(if (pendingCount > 0) 0xFFEA580C.toInt() else 0xFF059669.toInt())
        }

        val tvNetMode = TextView(this).apply {
            text = "\n1. Điều kiện mạng khi tự động sao lưu:"
            textSize = 14f
            setTextColor(0xFF0369A1.toInt())
        }
        val rgNetwork = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, 6, 0, 6)
        }
        val rbWifiOnly = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Chỉ dùng Wi-Fi"
            textSize = 15f
        }
        val rbWifiOrMobile = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Wi-Fi hoặc dữ liệu di động"
            textSize = 15f
        }
        rgNetwork.addView(rbWifiOnly)
        rgNetwork.addView(rbWifiOrMobile)
        if (savedNetworkMode == 1) rbWifiOnly.isChecked = true else rbWifiOrMobile.isChecked = true

        val tvGas = TextView(this).apply {
            text = "\n2. Link Google Apps Script (Web App URL đuôi /exec):"
            textSize = 14f
        }
        val etGas = EditText(this).apply {
            hint = "https://script.google.com/macros/s/.../exec"
            setText(prefs.getString(SyncManager.KEY_GAS_URL, ""))
        }

        val tvRoot = TextView(this).apply {
            text = "\n3. Link thư mục Drive gốc (tự tạo thư mục con theo dự án):"
            textSize = 14f
        }
        val etRoot = EditText(this).apply {
            hint = "Dán 1 link thư mục gốc trên Drive"
            setText(prefs.getString(SyncManager.KEY_ROOT_FOLDER_ID, ""))
        }

        val tvUploadQuality = TextView(this).apply {
            text = "\n4. Chất lượng ảnh tải lên Drive (Ảnh trên máy luôn giữ gốc):"
            textSize = 14f
        }
        val spUploadQuality = Spinner(this)
        spUploadQuality.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf(
                "Nhanh (1440px • ~250KB • Siêu tốc)",
                "Cân bằng (1920px • ~450KB • Khuyên dùng)",
                "Gốc 100% (Không nén • Dung lượng đầy đủ)"
            )
        )
        spUploadQuality.setSelection(prefs.getInt(SyncManager.KEY_UPLOAD_QUALITY, 1))

        val tvClean = TextView(this).apply {
            text = "\n5. Thời gian tự xóa ảnh trên máy sau khi đã lên Drive (giờ):\n(Nhập 0 = xóa ngay; 24 = xóa sau 1 ngày; để trống = không tự xóa)"
            textSize = 13f
        }
        val etCleanupHours = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "VD: 24"
            setText(if (savedHours >= 0) savedHours.toString() else "")
        }

        layout.addView(tvStatusInfo)
        layout.addView(tvNetMode); layout.addView(rgNetwork)
        layout.addView(tvGas); layout.addView(etGas)
        layout.addView(tvRoot); layout.addView(etRoot)
        layout.addView(tvUploadQuality); layout.addView(spUploadQuality)
        layout.addView(tvClean); layout.addView(etCleanupHours)
        scrollView.addView(layout)

        AlertDialog.Builder(this)
            .setTitle("Cấu hình & Đồng bộ Google Drive")
            .setView(scrollView)
            .setPositiveButton("Lưu & Đồng bộ ngay") { _, _ ->
                val oldRoot = prefs.getString(SyncManager.KEY_ROOT_FOLDER_ID, "") ?: ""
                val cleanGas = etGas.text.toString().trim()
                val cleanRoot = SyncManager.extractDriveFolderId(etRoot.text.toString())
                val hoursRaw = etCleanupHours.text.toString().trim()
                val cleanupHours = if (hoursRaw.isEmpty()) -1 else (hoursRaw.toIntOrNull() ?: 24)
                val selectedNetMode = if (rbWifiOnly.isChecked) 1 else 0

                if (oldRoot != cleanRoot) {
                    SyncManager.clearFolderCache(this)
                }

                prefs.edit()
                    .putInt(SyncManager.KEY_SYNC_NETWORK_MODE, selectedNetMode)
                    .putString(SyncManager.KEY_GAS_URL, cleanGas)
                    .putString(SyncManager.KEY_ROOT_FOLDER_ID, cleanRoot)
                    .putInt(SyncManager.KEY_UPLOAD_QUALITY, spUploadQuality.selectedItemPosition)
                    .putInt(SyncManager.KEY_CLEANUP_HOURS, cleanupHours)
                    .apply()

                SyncManager.purgeExpiredSyncedPhotos(this)
                refreshAllStatusUI()

                if (cleanGas.isNotEmpty()) {
                    SyncManager.triggerBackgroundSync(this, forceRestart = true)
                    val msg = if (selectedNetMode == 1 && !SyncManager.isConnectedToWifi(this)) {
                        "Đã lưu • Sẽ tự động đẩy khi có Wi-Fi"
                    } else {
                        "Đã lưu cấu hình & đang đẩy đồng bộ..."
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Vui lòng dán link Google Apps Script (/exec)", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun showCameraSetupDialog() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)

        val scrollView = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 24, 50, 20)
        }

        val tvFormat = TextView(this).apply { text = "1. Kiểu đặt tên file ảnh:"; textSize = 14f }
        val spFormat = Spinner(this)
        spFormat.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("TênDựÁn_001 (Số thứ tự tự động)", "TênDựÁn_NgàyGiờ (20261204_223000)", "TênDựÁn_Ngày_001 (20261204_001)")
        )
        spFormat.setSelection(prefs.getInt(KEY_NAME_FORMAT, 0))

        val tvStampHeader = TextView(this).apply {
            text = "\n2. Tùy chọn đóng dấu thông tin lên ảnh:"
            textSize = 15f
            setTextColor(0xFF0369A1.toInt())
        }

        val cbStampEnable = CheckBox(this).apply {
            text = "Bật đóng dấu thông tin lên ảnh chụp"
            isChecked = prefs.getBoolean(WatermarkHelper.KEY_STAMP_ENABLED, true)
        }

        val spStampStyle = Spinner(this)
        spStampStyle.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("Kiểu 1: Vạch cam + Giờ nổi bật", "Kiểu 2: Khung hộp tối nền mờ", "Kiểu 3: Chữ viền bóng gọn gàng")
        )
        spStampStyle.setSelection(prefs.getInt(WatermarkHelper.KEY_STAMP_STYLE, 0))

        val spStampPos = Spinner(this)
        spStampPos.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("Vị trí: Góc dưới bên trái", "Vị trí: Góc dưới bên phải", "Vị trí: Góc trên bên trái", "Vị trí: Góc trên bên phải")
        )
        spStampPos.setSelection(prefs.getInt(WatermarkHelper.KEY_STAMP_POSITION, 0))

        val spStampSize = Spinner(this)
        spStampSize.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("Cỡ chữ dấu: Nhỏ", "Cỡ chữ dấu: Vừa chuẩn", "Cỡ chữ dấu: Lớn rõ")
        )
        spStampSize.setSelection(prefs.getInt(WatermarkHelper.KEY_STAMP_SIZE, 1))

        val cbStampTime = CheckBox(this).apply {
            text = "In Ngày & Giờ chụp"
            isChecked = prefs.getBoolean(WatermarkHelper.KEY_STAMP_TIME, true)
        }
        val cbStampProject = CheckBox(this).apply {
            text = "In Tên Dự Án"
            isChecked = prefs.getBoolean(WatermarkHelper.KEY_STAMP_PROJECT, true)
        }
        val cbStampFileName = CheckBox(this).apply {
            text = "In Mã số / Tên file ảnh"
            isChecked = prefs.getBoolean(WatermarkHelper.KEY_STAMP_FILENAME, true)
        }
        val cbStampGps = CheckBox(this).apply {
            text = "In Địa chỉ vị trí (Số nhà, tên đường, phường, tỉnh)"
            isChecked = prefs.getBoolean(WatermarkHelper.KEY_STAMP_GPS, false)
        }

        val tvCamHeader = TextView(this).apply {
            text = "\n3. Tùy chọn Camera:"
            textSize = 15f
            setTextColor(0xFF0369A1.toInt())
        }
        val cbMaxQuality = CheckBox(this).apply {
            text = "Chụp ưu tiên nét tối đa (Tắt để chụp liên tục siêu nhanh)"
            isChecked = prefs.getBoolean(KEY_MAX_QUALITY, false)
        }
        val cbGrid = CheckBox(this).apply {
            text = "Hiện lưới căn chỉnh 3x3"
            isChecked = prefs.getBoolean(KEY_GRID, false)
        }
        val cbLevel = CheckBox(this).apply {
            text = "Hiện thước thủy cân bằng ngang"
            isChecked = prefs.getBoolean(KEY_LEVEL, true)
        }

        layout.addView(tvFormat); layout.addView(spFormat)
        layout.addView(tvStampHeader); layout.addView(cbStampEnable)
        layout.addView(spStampStyle); layout.addView(spStampPos); layout.addView(spStampSize)
        layout.addView(cbStampTime); layout.addView(cbStampProject); layout.addView(cbStampFileName); layout.addView(cbStampGps)
        layout.addView(tvCamHeader); layout.addView(cbMaxQuality); layout.addView(cbGrid); layout.addView(cbLevel)
        scrollView.addView(layout)

        AlertDialog.Builder(this)
            .setTitle("Cài đặt Camera & Dấu ảnh")
            .setView(scrollView)
            .setPositiveButton("Lưu") { _, _ ->
                val oldQuality = prefs.getBoolean(KEY_MAX_QUALITY, false)
                val newQuality = cbMaxQuality.isChecked

                prefs.edit()
                    .putInt(KEY_NAME_FORMAT, spFormat.selectedItemPosition)
                    .putBoolean(WatermarkHelper.KEY_STAMP_ENABLED, cbStampEnable.isChecked)
                    .putInt(WatermarkHelper.KEY_STAMP_STYLE, spStampStyle.selectedItemPosition)
                    .putInt(WatermarkHelper.KEY_STAMP_POSITION, spStampPos.selectedItemPosition)
                    .putInt(WatermarkHelper.KEY_STAMP_SIZE, spStampSize.selectedItemPosition)
                    .putBoolean(WatermarkHelper.KEY_STAMP_TIME, cbStampTime.isChecked)
                    .putBoolean(WatermarkHelper.KEY_STAMP_PROJECT, cbStampProject.isChecked)
                    .putBoolean(WatermarkHelper.KEY_STAMP_FILENAME, cbStampFileName.isChecked)
                    .putBoolean(WatermarkHelper.KEY_STAMP_GPS, cbStampGps.isChecked)
                    .putBoolean(KEY_MAX_QUALITY, newQuality)
                    .putBoolean(KEY_GRID, cbGrid.isChecked)
                    .putBoolean(KEY_LEVEL, cbLevel.isChecked)
                    .apply()

                if (cbStampGps.isChecked) {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), REQUEST_LOCATION_CODE)
                    } else {
                        startFastHighAccuracyLocation()
                    }
                }

                applySavedVisualSettings()
                refreshAllStatusUI()
                if (oldQuality != newQuality) startCamera()
                Toast.makeText(this, "Đã lưu cài đặt", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun applySavedVisualSettings() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        gridOverlay.visibility = if (prefs.getBoolean(KEY_GRID, false)) View.VISIBLE else View.GONE
        levelGaugeContainer.visibility = if (prefs.getBoolean(KEY_LEVEL, true)) View.VISIBLE else View.GONE

        val stampEnabled = prefs.getBoolean(WatermarkHelper.KEY_STAMP_ENABLED, true)
        liveWatermarkBox.visibility = if (stampEnabled) View.VISIBLE else View.GONE
        btnStampToggle.backgroundTintList = ColorStateList.valueOf(
            if (stampEnabled) 0xFF0D9488.toInt() else 0xFF334155.toInt()
        )
        updateLiveWatermarkPreview()
    }

    private fun updateLiveWatermarkPreview() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(WatermarkHelper.KEY_STAMP_ENABLED, true)) return

        val now = Date()
        val timeMain = SimpleDateFormat("HH:mm:ss", Locale.US).format(now)
        val dateStr = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(now)
        tvLiveTime.text = "$timeMain | $dateStr"

        val note = prefs.getString(WatermarkHelper.KEY_QUICK_NOTE, "")?.trim() ?: ""
        val showLoc = prefs.getBoolean(WatermarkHelper.KEY_STAMP_GPS, false)
        val addrText = getEffectiveAddress()

        val details = StringBuilder("📁 ${getCurrentProjectName()}")
        if (note.isNotEmpty()) details.append(" • 📝 $note")
        if (showLoc) {
            val lockIcon = if (lockedManualAddress.isNotEmpty()) "🔒" else "📍"
            details.append("\n$lockIcon ${addrText.ifEmpty { "Đang lấy địa chỉ..." }}")
        }
        tvLiveDetails.text = details.toString()

        btnQuickNote.text = if (note.isNotEmpty()) "📝 Đang ghi chú" else "📝 Ghi chú"
        btnQuickNote.backgroundTintList = ColorStateList.valueOf(
            if (note.isNotEmpty()) 0xFFD97706.toInt() else 0xFF334155.toInt()
        )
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
        updateLiveWatermarkPreview()

        val latestRecord = records.firstOrNull { it.projectName == currentProjName } ?: records.firstOrNull()
        if (latestRecord != null) {
            updateThumbnailAsync(latestRecord)
        } else {
            ivLastPhoto.setImageResource(android.R.drawable.ic_menu_gallery)
        }

        if (pendingCount > 0) {
            tvPendingBadge.visibility = View.VISIBLE
            tvPendingBadge.text = pendingCount.toString()
        } else {
            tvPendingBadge.visibility = View.GONE
        }

        val activeCount = SyncManager.activeUploads.size
        val errorMsg = SyncManager.lastSyncErrorMessage
        val waitingForWifi = SyncManager.isWifiOnlyMode(this) && !SyncManager.isConnectedToWifi(this)

        if (gasUrl.isEmpty()) {
            tvSyncStatus.text = "⚠ Chưa cấu hình Drive (Bấm ☁)"
            tvSyncStatus.setTextColor(0xFFFACC15.toInt())
        } else if (activeCount > 0) {
            tvSyncStatus.text = "☁ Đang đồng bộ Drive ($pendingCount ảnh)"
            tvSyncStatus.setTextColor(0xFF38BDF8.toInt())
        } else if (waitingForWifi && pendingCount > 0) {
            tvSyncStatus.text = "📶 Chờ Wi-Fi để đồng bộ ($pendingCount ảnh)"
            tvSyncStatus.setTextColor(0xFFFB923C.toInt())
        } else if (errorMsg.isNotEmpty() && pendingCount > 0) {
            tvSyncStatus.text = "$errorMsg ($pendingCount ảnh)"
            tvSyncStatus.setTextColor(0xFFEF4444.toInt())
        } else if (pendingCount > 0) {
            tvSyncStatus.text = "⏳ Chờ đồng bộ ($pendingCount ảnh)"
            tvSyncStatus.setTextColor(0xFFFB923C.toInt())
        } else {
            tvSyncStatus.text = "✅ Đã đồng bộ Drive"
            tvSyncStatus.setTextColor(0xFF4ADE80.toInt())
        }
    }

    private fun startCamera() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val isMaxQuality = prefs.getBoolean(KEY_MAX_QUALITY, false)
        val aspect = if (isWideAspect) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
        val cameraSelector = CameraSelector.Builder().requireLensFacing(lensFacing).build()

        btnFlash.visibility = if (lensFacing == CameraSelector.LENS_FACING_BACK) View.VISIBLE else View.GONE

        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder()
                .setTargetAspectRatio(aspect)
                .build().also {
                    it.setSurfaceProvider(viewFinder.surfaceProvider)
                }

            val captureMode = if (isMaxQuality) {
                ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
            } else {
                ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            }

            val activeFlash = if (lensFacing == CameraSelector.LENS_FACING_BACK) flashMode else ImageCapture.FLASH_MODE_OFF
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(captureMode)
                .setTargetAspectRatio(aspect)
                .setFlashMode(activeFlash)
                .setJpegQuality(90)
                .build()

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageCapture)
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

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchGestures() {
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                setZoom((currentZoomRatio * detector.scaleFactor).coerceIn(minZoomRatio, maxZoomRatio))
                return true
            }
        })

        val tapDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                focusAtPoint(e.x, e.y)
                return true
            }
        })

        viewFinder.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (!scaleDetector.isInProgress) {
                tapDetector.onTouchEvent(event)
            }
            true
        }
    }

    private fun focusAtPoint(x: Float, y: Float) {
        val cam = camera ?: return
        val w = viewFinder.width.toFloat().coerceAtLeast(1f)
        val h = viewFinder.height.toFloat().coerceAtLeast(1f)

        val factory = SurfaceOrientedMeteringPointFactory(w, h)
        val point = factory.createPoint(x, y)

        cam.cameraControl.cancelFocusAndMetering()
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(4, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)

        focusIndicator.animate().cancel()
        focusIndicator.x = viewFinder.x + x - 34f
        focusIndicator.y = viewFinder.y + y - 34f
        focusIndicator.scaleX = 1.25f
        focusIndicator.scaleY = 1.25f
        focusIndicator.alpha = 1f
        focusIndicator.visibility = View.VISIBLE
        focusIndicator.animate().scaleX(1f).scaleY(1f).setDuration(150L).start()

        focusIndicator.removeCallbacks(hideFocusRunnable)
        focusIndicator.postDelayed(hideFocusRunnable, 1400L)

        if (cam.cameraInfo.exposureState.isExposureCompensationSupported) {
            exposureLayout.visibility = View.VISIBLE
            exposureLayout.removeCallbacks(hideExposureRunnable)
            exposureLayout.postDelayed(hideExposureRunnable, 3500L)
        }
    }

    private val hideFocusRunnable = Runnable { focusIndicator.visibility = View.GONE }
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

    private fun getSafeProjectName(): String {
        val raw = getCurrentProjectName().trim()
        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace('đ', 'd')
            .replace('Đ', 'D')
        val clean = normalized.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
        return clean.ifEmpty { "Khao_Sat" }
    }

    private fun generateFileName(safeProject: String): String {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val formatType = prefs.getInt(KEY_NAME_FORMAT, 0)

        val seqKey = "seq_$safeProject"
        val currentSeq = prefs.getInt(seqKey, 1)
        val seqStr = String.format(Locale.US, "%03d", currentSeq)

        val now = System.currentTimeMillis()
        val dateTimeStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)
        val dateStr = SimpleDateFormat("yyyyMMdd", Locale.US).format(now)

        if (formatType == 0 || formatType == 2) {
            prefs.edit().putInt(seqKey, currentSeq + 1).apply()
            return when (formatType) {
                2 -> "${safeProject}_${dateStr}_${seqStr}"
                else -> "${safeProject}_${seqStr}"
            }
        } else {
            val subIdx = (localSeqCounter.incrementAndGet() % 100)
            return "${safeProject}_${dateTimeStr}_${String.format(Locale.US, "%02d", subIdx)}"
        }
    }

    private fun animateCaptureButton() {
        btnCapture.animate().cancel()
        btnCapture.scaleX = 0.85f
        btnCapture.scaleY = 0.85f
        btnCapture.alpha = 0.75f
        btnCapture.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(110L)
            .start()
    }

    private fun handleCaptureClick() {
        if (timerSeconds <= 0) {
            takePhoto()
            return
        }
        if (isCountingDown) return
        isCountingDown = true
        runCountdownStep(timerSeconds)
    }

    private fun runCountdownStep(remaining: Int) {
        if (remaining <= 0) {
            tvTimerCountdown.visibility = View.GONE
            isCountingDown = false
            takePhoto()
            return
        }
        tvTimerCountdown.text = remaining.toString()
        tvTimerCountdown.visibility = View.VISIBLE
        tvTimerCountdown.scaleX = 1.4f
        tvTimerCountdown.scaleY = 1.4f
        tvTimerCountdown.animate().scaleX(1f).scaleY(1f).setDuration(300L).start()
        clockHandler.postDelayed({ runCountdownStep(remaining - 1) }, 1000L)
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return

        animateCaptureButton()

        val currentProjName = getCurrentProjectName()
        val safeProject = getSafeProjectName()
        val fileName = generateFileName(safeProject)
        val addressSnapshot = getEffectiveAddress()
        val captureStamp = System.currentTimeMillis()

        val tempFile = File(cacheDir, "raw_${fileName}_$captureStamp.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()

        capture.takePicture(
            outputOptions,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exc: ImageCaptureException) {
                    tempFile.delete()
                    runOnUiThread {
                        Toast.makeText(baseContext, "Lỗi chụp ảnh: ${exc.message}", Toast.LENGTH_SHORT).show()
                    }
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    saveExecutor.execute {
                        var savedUri: Uri? = null
                        var queueFile: File? = null
                        try {
                            val queueDir = File(filesDir, "sync_queue").apply { mkdirs() }
                            queueFile = File(queueDir, "${fileName}_$captureStamp.jpg")
                            FileOutputStream(queueFile).use { qOut ->
                                WatermarkHelper.processAndSaveImage(
                                    this@MainActivity,
                                    tempFile,
                                    qOut,
                                    currentProjName,
                                    fileName,
                                    addressSnapshot
                                )
                                qOut.flush()
                            }

                            val contentValues = ContentValues().apply {
                                put(MediaStore.MediaColumns.DISPLAY_NAME, "$fileName.jpg")
                                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/KhaoSat/$safeProject")
                                    put(MediaStore.Images.Media.IS_PENDING, 1)
                                }
                            }

                            savedUri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
                            if (savedUri == null) {
                                throw IllegalStateException("Hệ điều hành từ chối tạo file ảnh")
                            }

                            contentResolver.openOutputStream(savedUri)?.use { outStream ->
                                queueFile.inputStream().use { qIn -> qIn.copyTo(outStream) }
                                outStream.flush()
                            } ?: throw IllegalStateException("Không mở được luồng ghi file ảnh")

                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                val doneValues = ContentValues().apply {
                                    put(MediaStore.Images.Media.IS_PENDING, 0)
                                }
                                contentResolver.update(savedUri, doneValues, null, null)
                            }

                            SyncManager.addNewPhoto(
                                this@MainActivity,
                                savedUri,
                                queueFile.absolutePath,
                                fileName,
                                currentProjName,
                                safeProject
                            )
                            runOnUiThread { refreshAllStatusUI() }
                        } catch (e: Exception) {
                            savedUri?.let {
                                try { contentResolver.delete(it, null, null) } catch (_: Exception) {}
                            }
                            queueFile?.delete()
                            runOnUiThread {
                                Toast.makeText(baseContext, "Lỗi lưu file: ${e.message}", Toast.LENGTH_SHORT).show()
                            }
                        } finally {
                            tempFile.delete()
                        }
                    }
                }
            }
        )
    }

    private fun updateThumbnailAsync(record: PhotoRecord) {
        saveExecutor.execute {
            try {
                val options = BitmapFactory.Options().apply { inSampleSize = 8 }
                val bmp = if (record.localPath.isNotEmpty() && File(record.localPath).exists()) {
                    BitmapFactory.decodeFile(record.localPath, options)
                } else {
                    contentResolver.openInputStream(Uri.parse(record.uri))?.use { stream ->
                        BitmapFactory.decodeStream(stream, null, options)
                    }
                }
                if (bmp != null) {
                    runOnUiThread { ivLastPhoto.setImageBitmap(bmp) }
                }
            } catch (_: Exception) {}
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        saveExecutor.shutdown()
    }
}
