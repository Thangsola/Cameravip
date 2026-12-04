package com.example.camerakhaosat

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.PointF
import android.net.Uri
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.abs

class PhotoViewerActivity : AppCompatActivity() {

    private lateinit var ivFullPhoto: ImageView
    private lateinit var topViewerBar: View
    private lateinit var bottomViewerBar: View
    private lateinit var tvViewerFileName: TextView
    private lateinit var tvViewerMeta: TextView
    private lateinit var btnPrevPhoto: Button
    private lateinit var btnNextPhoto: Button
    private lateinit var btnViewerResetZoom: Button

    private var photoList = mutableListOf<PhotoRecord>()
    private var currentIndex = 0
    private var currentBitmap: Bitmap? = null
    private var hudVisible = true

    private val imageMatrix = Matrix()
    private val savedMatrix = Matrix()
    private var currentScale = 1f
    private var baseScale = 1f
    private val minScaleMultiplier = 1f
    private val maxScaleMultiplier = 6f

    private var mode = NONE
    private val startPoint = PointF()

    companion object {
        private const val NONE = 0
        private const val DRAG = 1
        private const val ZOOM = 2
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_photo_viewer)

        ivFullPhoto = findViewById(R.id.ivFullPhoto)
        topViewerBar = findViewById(R.id.topViewerBar)
        bottomViewerBar = findViewById(R.id.bottomViewerBar)
        tvViewerFileName = findViewById(R.id.tvViewerFileName)
        tvViewerMeta = findViewById(R.id.tvViewerMeta)
        btnPrevPhoto = findViewById(R.id.btnPrevPhoto)
        btnNextPhoto = findViewById(R.id.btnNextPhoto)
        btnViewerResetZoom = findViewById(R.id.btnViewerResetZoom)

        val filterProject = intent.getStringExtra("FILTER_PROJECT") ?: "Tất cả dự án"
        val startUri = intent.getStringExtra("START_URI") ?: ""

        val all = SyncManager.getAllRecords(this)
        photoList = if (filterProject == "Tất cả dự án") {
            all
        } else {
            all.filter { it.projectName == filterProject }.toMutableList()
        }

        if (photoList.isEmpty()) {
            Toast.makeText(this, "Không có ảnh để hiển thị", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        currentIndex = photoList.indexOfFirst { it.uri == startUri }.coerceAtLeast(0)

        findViewById<Button>(R.id.btnViewerBack).setOnClickListener { finish() }
        btnPrevPhoto.setOnClickListener { showPhotoAt(currentIndex - 1) }
        btnNextPhoto.setOnClickListener { showPhotoAt(currentIndex + 1) }
        btnViewerResetZoom.setOnClickListener { fitImageToScreen() }

        findViewById<Button>(R.id.btnViewerShare).setOnClickListener {
            val item = photoList.getOrNull(currentIndex) ?: return@setOnClickListener
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, Uri.parse(item.uri))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Gửi ảnh qua Zalo / Ứng dụng khác"))
        }

        findViewById<Button>(R.id.btnViewerDelete).setOnClickListener {
            val item = photoList.getOrNull(currentIndex) ?: return@setOnClickListener
            AlertDialog.Builder(this)
                .setTitle("Xóa ảnh")
                .setMessage("Xóa ảnh ${item.fileName} khỏi điện thoại?")
                .setPositiveButton("Xóa") { _, _ ->
                    try {
                        contentResolver.delete(Uri.parse(item.uri), null, null)
                    } catch (e: Exception) {}
                    SyncManager.removeRecord(this, item.uri)
                    photoList.removeAt(currentIndex)
                    if (photoList.isEmpty()) {
                        finish()
                    } else {
                        showPhotoAt(currentIndex.coerceAtMost(photoList.lastIndex))
                    }
                }
                .setNegativeButton("Hủy", null)
                .show()
        }

        setupZoomAndPanTouch()
        ivFullPhoto.post { showPhotoAt(currentIndex) }
    }

    private fun showPhotoAt(index: Int) {
        if (index !in photoList.indices) return
        currentIndex = index
        val item = photoList[index]

        tvViewerFileName.text = item.fileName
        val statusText = when {
            item.status == "SYNCED" -> "✅ Đã lên Google Drive"
            SyncManager.currentUploadingUri == item.uri -> "⬆ Đang tải: ${SyncManager.currentUploadPercent}%"
            else -> "⏳ Chờ đồng bộ Drive"
        }
        tvViewerMeta.text = "${index + 1} / ${photoList.size} • ${item.projectName} • $statusText"

        btnPrevPhoto.visibility = if (index > 0) View.VISIBLE else View.GONE
        btnNextPhoto.visibility = if (index < photoList.lastIndex) View.VISIBLE else View.GONE

        currentBitmap?.recycle()
        currentBitmap = null

        try {
            contentResolver.openInputStream(Uri.parse(item.uri))?.use { stream ->
                val opts = BitmapFactory.Options().apply { inSampleSize = 1 }
                currentBitmap = BitmapFactory.decodeStream(stream, null, opts)
            }
        } catch (e: OutOfMemoryError) {
            contentResolver.openInputStream(Uri.parse(item.uri))?.use { stream ->
                val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                currentBitmap = BitmapFactory.decodeStream(stream, null, opts)
            }
        } catch (e: Exception) {}

        if (currentBitmap != null) {
            ivFullPhoto.setImageBitmap(currentBitmap)
            fitImageToScreen()
        } else {
            Toast.makeText(this, "Không mở được tệp ảnh", Toast.LENGTH_SHORT).show()
        }
    }

    private fun fitImageToScreen() {
        val bmp = currentBitmap ?: return
        val viewW = ivFullPhoto.width.toFloat()
        val viewH = ivFullPhoto.height.toFloat()
        if (viewW <= 0f || viewH <= 0f) return

        val scaleX = viewW / bmp.width.toFloat()
        val scaleY = viewH / bmp.height.toFloat()
        baseScale = minOf(scaleX, scaleY)
        currentScale = baseScale

        val dx = (viewW - bmp.width * baseScale) / 2f
        val dy = (viewH - bmp.height * baseScale) / 2f

        imageMatrix.reset()
        imageMatrix.postScale(baseScale, baseScale)
        imageMatrix.postTranslate(dx, dy)
        ivFullPhoto.imageMatrix = imageMatrix
        btnViewerResetZoom.text = "100%"
    }

    private fun setupZoomAndPanTouch() {
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                mode = ZOOM
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val targetScale = (currentScale * detector.scaleFactor)
                    .coerceIn(baseScale * minScaleMultiplier, baseScale * maxScaleMultiplier)
                val factor = targetScale / currentScale
                currentScale = targetScale
                imageMatrix.postScale(factor, factor, detector.focusX, detector.focusY)
                ivFullPhoto.imageMatrix = imageMatrix
                val pct = ((currentScale / baseScale) * 100).toInt()
                btnViewerResetZoom.text = "$pct%"
                return true
            }
        })

        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                hudVisible = !hudVisible
                val vis = if (hudVisible) View.VISIBLE else View.GONE
                topViewerBar.visibility = vis
                bottomViewerBar.visibility = vis
                btnPrevPhoto.visibility = if (hudVisible && currentIndex > 0) View.VISIBLE else View.GONE
                btnNextPhoto.visibility = if (hudVisible && currentIndex < photoList.lastIndex) View.VISIBLE else View.GONE
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (currentScale > baseScale * 1.2f) {
                    fitImageToScreen()
                } else {
                    val target = baseScale * 2.8f
                    val factor = target / currentScale
                    currentScale = target
                    imageMatrix.postScale(factor, factor, e.x, e.y)
                    ivFullPhoto.imageMatrix = imageMatrix
                    btnViewerResetZoom.text = "280%"
                }
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 != null && currentScale <= baseScale * 1.05f) {
                    val diffX = e2.x - e1.x
                    if (abs(diffX) > 120 && abs(velocityX) > 200) {
                        if (diffX > 0 && currentIndex > 0) {
                            showPhotoAt(currentIndex - 1)
                            return true
                        } else if (diffX < 0 && currentIndex < photoList.lastIndex) {
                            showPhotoAt(currentIndex + 1)
                            return true
                        }
                    }
                }
                return false
            }
        })

        ivFullPhoto.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    savedMatrix.set(imageMatrix)
                    startPoint.set(event.x, event.y)
                    mode = DRAG
                }
                MotionEvent.ACTION_MOVE -> {
                    if (mode == DRAG && !scaleDetector.isInProgress && currentScale > baseScale * 1.02f) {
                        imageMatrix.set(savedMatrix)
                        imageMatrix.postTranslate(event.x - startPoint.x, event.y - startPoint.y)
                        ivFullPhoto.imageMatrix = imageMatrix
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    mode = NONE
                }
            }
            true
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        currentBitmap?.recycle()
    }
}
