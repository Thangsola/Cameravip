package com.example.camerakhaosat

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PhotoViewerActivity : AppCompatActivity() {

    private lateinit var viewPager: ViewPager2
    private lateinit var tvPhotoTitle: TextView
    private lateinit var tvPhotoProject: TextView
    private lateinit var tvSyncTickBadge: TextView
    private lateinit var btnSyncNowSingle: Button

    private val records = mutableListOf<PhotoRecord>()
    private var filterProject: String = "Tất cả dự án"
    private var initialUriStr: String = ""
    private lateinit var pagerAdapter: FullPhotoPagerAdapter

    private val syncReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            reloadRecords(keepCurrentUri = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_photo_viewer)

        initialUriStr = intent.getStringExtra("PHOTO_URI") ?: ""
        filterProject = intent.getStringExtra("FILTER_PROJECT") ?: "Tất cả dự án"

        viewPager = findViewById(R.id.viewPagerPhotos)
        tvPhotoTitle = findViewById(R.id.tvViewerTitle)
        tvPhotoProject = findViewById(R.id.tvViewerProject)
        tvSyncTickBadge = findViewById(R.id.tvViewerSyncTick)
        btnSyncNowSingle = findViewById(R.id.btnViewerSyncNow)

        pagerAdapter = FullPhotoPagerAdapter()
        viewPager.adapter = pagerAdapter
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                viewPager.isUserInputEnabled = true
                updateHeaderForPosition(position)
            }
        })

        findViewById<Button>(R.id.btnViewerClose).setOnClickListener { finish() }

        btnSyncNowSingle.setOnClickListener {
            SyncManager.triggerBackgroundSync(this, forceRestart = true)
            Toast.makeText(this, "Đang đẩy ảnh lên Google Drive...", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnViewerShare).setOnClickListener {
            val current = getCurrentRecord() ?: return@setOnClickListener
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, Uri.parse(current.uri))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Gửi ảnh khảo sát"))
        }

        findViewById<Button>(R.id.btnViewerDelete).setOnClickListener {
            val current = getCurrentRecord() ?: return@setOnClickListener
            AlertDialog.Builder(this)
                .setTitle("Xóa ảnh này khỏi máy?")
                .setMessage("Ảnh sẽ bị xóa khỏi điện thoại.")
                .setPositiveButton("Xóa") { _, _ ->
                    try { contentResolver.delete(Uri.parse(current.uri), null, null) } catch (_: Exception) {}
                    SyncManager.removeRecord(this, current.uri)
                    reloadRecords(keepCurrentUri = false)
                }
                .setNegativeButton("Hủy", null)
                .show()
        }

        reloadRecords(keepCurrentUri = false)
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this,
            syncReceiver,
            IntentFilter(SyncManager.ACTION_SYNC_UPDATED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        reloadRecords(keepCurrentUri = true)
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(syncReceiver)
    }

    private fun getCurrentRecord(): PhotoRecord? {
        val pos = viewPager.currentItem
        return if (pos in records.indices) records[pos] else null
    }

    private fun reloadRecords(keepCurrentUri: Boolean) {
        val targetUri = if (keepCurrentUri) getCurrentRecord()?.uri ?: initialUriStr else initialUriStr
        val all = SyncManager.getAllRecords(this)

        records.clear()
        if (filterProject == "Tất cả dự án" || filterProject.isEmpty()) {
            records.addAll(all)
        } else {
            records.addAll(all.filter { it.projectName == filterProject })
        }

        if (records.isEmpty()) {
            finish()
            return
        }

        pagerAdapter.notifyDataSetChanged()
        val idx = records.indexOfFirst { it.uri == targetUri }.coerceAtLeast(0)
        viewPager.setCurrentItem(idx, false)
        updateHeaderForPosition(idx)
    }

    private fun updateHeaderForPosition(position: Int) {
        if (position !in records.indices) return
        val record = records[position]

        tvPhotoTitle.text = record.fileName
        val capTime = SimpleDateFormat("HH:mm • dd/MM/yyyy", Locale.US).format(Date(record.capturedAt))
        tvPhotoProject.text = "📁 ${record.projectName}  (${position + 1}/${records.size})  |  $capTime"

        val isSynced = record.status == "SYNCED"
        tvSyncTickBadge.visibility = View.VISIBLE
        if (isSynced) {
            val syncTimeStr = if (record.syncedAt > 0L) {
                SimpleDateFormat("HH:mm dd/MM", Locale.US).format(Date(record.syncedAt))
            } else ""
            tvSyncTickBadge.text = if (syncTimeStr.isNotEmpty()) {
                "✔ Đã đồng bộ Google Drive ($syncTimeStr)"
            } else {
                "✔ Đã đồng bộ Google Drive"
            }
            tvSyncTickBadge.background = GradientDrawable().apply {
                setColor(0xFF059669.toInt())
                cornerRadius = 16f
            }
            btnSyncNowSingle.visibility = View.GONE
        } else {
            tvSyncTickBadge.text = "⏳ Chưa đồng bộ lên Drive"
            tvSyncTickBadge.background = GradientDrawable().apply {
                setColor(0xFFD97706.toInt())
                cornerRadius = 16f
            }
            btnSyncNowSingle.visibility = View.VISIBLE
        }
    }

    inner class FullPhotoPagerAdapter : RecyclerView.Adapter<FullPhotoPagerAdapter.PageVH>() {

        inner class PageVH(val imageView: ZoomableImageView) : RecyclerView.ViewHolder(imageView)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageVH {
            val iv = ZoomableImageView(parent.context) { isZoomed ->
                viewPager.isUserInputEnabled = !isZoomed
            }.apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            return PageVH(iv)
        }

        override fun getItemCount(): Int = records.size

        override fun onBindViewHolder(holder: PageVH, position: Int) {
            val record = records[position]
            holder.imageView.resetZoom()
            try {
                if (record.localPath.isNotEmpty() && File(record.localPath).exists()) {
                    holder.imageView.setImageBitmap(BitmapFactory.decodeFile(record.localPath))
                } else {
                    holder.imageView.setImageURI(Uri.parse(record.uri))
                }
            } catch (_: Exception) {}
        }
    }
}

class ZoomableImageView(
    context: Context,
    private val onZoomStateChanged: (Boolean) -> Unit
) : androidx.appcompat.widget.AppCompatImageView(context) {

    private val matrix = Matrix()
    private val matrixValues = FloatArray(9)
    private var currentScale = 1f
    private val minScale = 1f
    private val maxScale = 5f

    private var baseWidth = 0f
    private var baseHeight = 0f
    private val lastTouch = PointF()
    private var isDragging = false

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val targetScale = (currentScale * detector.scaleFactor).coerceIn(minScale, maxScale)
            val factor = targetScale / currentScale
            currentScale = targetScale
            matrix.postScale(factor, factor, detector.focusX, detector.focusY)
            fixTranslation()
            imageMatrix = matrix
            onZoomStateChanged(currentScale > 1.02f)
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (currentScale > 1.05f) {
                resetZoom()
            } else {
                val target = 2.5f
                val factor = target / currentScale
                currentScale = target
                matrix.postScale(factor, factor, e.x, e.y)
                fixTranslation()
                imageMatrix = matrix
                onZoomStateChanged(true)
            }
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
    }

    fun resetZoom() {
        currentScale = 1f
        fitImageToCenter()
        onZoomStateChanged(false)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (currentScale == 1f) {
            fitImageToCenter()
        }
    }

    override fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) {
        super.setImageDrawable(drawable)
        currentScale = 1f
        fitImageToCenter()
    }

    private fun fitImageToCenter() {
        val d = drawable ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (vw <= 0f || vh <= 0f || dw <= 0f || dh <= 0f) return

        val scale = minOf(vw / dw, vh / dh)
        baseWidth = dw * scale
        baseHeight = dh * scale
        val dx = (vw - baseWidth) / 2f
        val dy = (vh - baseHeight) / 2f

        matrix.reset()
        matrix.postScale(scale, scale)
        matrix.postTranslate(dx, dy)
        imageMatrix = matrix
    }

    private fun fixTranslation() {
        matrix.getValues(matrixValues)
        val transX = matrixValues[Matrix.MTRANS_X]
        val transY = matrixValues[Matrix.MTRANS_Y]
        val scaledW = baseWidth * currentScale
        val scaledH = baseHeight * currentScale
        val vw = width.toFloat()
        val vh = height.toFloat()

        val fixX = when {
            scaledW <= vw -> (vw - scaledW) / 2f - transX
            transX > 0f -> -transX
            transX + scaledW < vw -> vw - (transX + scaledW)
            else -> 0f
        }
        val fixY = when {
            scaledH <= vh -> (vh - scaledH) / 2f - transY
            transY > 0f -> -transY
            transY + scaledH < vh -> vh - (transY + scaledH)
            else -> 0f
        }
        matrix.postTranslate(fixX, fixY)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouch.set(event.x, event.y)
                isDragging = true
                if (currentScale > 1.02f) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging && currentScale > 1.02f && !scaleDetector.isInProgress) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    val dx = event.x - lastTouch.x
                    val dy = event.y - lastTouch.y
                    matrix.postTranslate(dx, dy)
                    fixTranslation()
                    imageMatrix = matrix
                    lastTouch.set(event.x, event.y)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
            }
        }
        return true
    }
}
