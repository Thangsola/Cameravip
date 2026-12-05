package com.example.camerakhaosat

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class PhotoViewerActivity : AppCompatActivity() {

    private lateinit var viewPager: ViewPager2
    private lateinit var markupContainer: FrameLayout
    private lateinit var viewerTopBar: LinearLayout
    private lateinit var viewerBottomBar: LinearLayout
    private lateinit var markupToolBar: LinearLayout
    private lateinit var tvPhotoTitle: TextView
    private lateinit var tvPhotoProject: TextView
    private lateinit var tvSyncTickBadge: TextView
    private lateinit var btnSyncNowSingle: Button

    private lateinit var btnToolArrow: Button
    private lateinit var btnToolCircle: Button
    private lateinit var btnToolFreehand: Button
    private lateinit var btnToolText: Button

    private var markupCanvasView: PhotoMarkupView? = null

    private val records = mutableListOf<PhotoRecord>()
    private var filterProject: String = "Tất cả dự án"
    private var initialUriStr: String = ""
    private lateinit var pagerAdapter: FullPhotoPagerAdapter

    private val syncReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (markupContainer.visibility != View.VISIBLE) {
                reloadRecords(keepCurrentUri = true)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_photo_viewer)

        initialUriStr = intent.getStringExtra("PHOTO_URI") ?: ""
        filterProject = intent.getStringExtra("FILTER_PROJECT") ?: "Tất cả dự án"

        viewPager = findViewById(R.id.viewPagerPhotos)
        markupContainer = findViewById(R.id.markupContainer)
        viewerTopBar = findViewById(R.id.viewerTopBar)
        viewerBottomBar = findViewById(R.id.viewerBottomBar)
        markupToolBar = findViewById(R.id.markupToolBar)
        tvPhotoTitle = findViewById(R.id.tvViewerTitle)
        tvPhotoProject = findViewById(R.id.tvViewerProject)
        tvSyncTickBadge = findViewById(R.id.tvViewerSyncTick)
        btnSyncNowSingle = findViewById(R.id.btnViewerSyncNow)

        btnToolArrow = findViewById(R.id.btnToolArrow)
        btnToolCircle = findViewById(R.id.btnToolCircle)
        btnToolFreehand = findViewById(R.id.btnToolFreehand)
        btnToolText = findViewById(R.id.btnToolText)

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

        findViewById<Button>(R.id.btnViewerMarkup).setOnClickListener { enterMarkupMode() }
        findViewById<Button>(R.id.btnMarkupCancel).setOnClickListener { exitMarkupMode() }
        findViewById<Button>(R.id.btnMarkupSave).setOnClickListener { shareMarkupDirectly() }

        btnToolArrow.setOnClickListener { selectDrawTool(PhotoMarkupView.TOOL_ARROW) }
        btnToolCircle.setOnClickListener { selectDrawTool(PhotoMarkupView.TOOL_CIRCLE) }
        btnToolFreehand.setOnClickListener { selectDrawTool(PhotoMarkupView.TOOL_FREEHAND) }
        btnToolText.setOnClickListener {
            selectDrawTool(PhotoMarkupView.TOOL_TEXT)
            Toast.makeText(this, "Chạm vào vị trí trên ảnh để nhập chữ", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnToolUndo).setOnClickListener { markupCanvasView?.undoLast() }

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

    private fun selectDrawTool(tool: Int) {
        markupCanvasView?.currentTool = tool
        val activeColor = ColorStateList.valueOf(0xFFDC2626.toInt())
        val normalColor = ColorStateList.valueOf(0xFF334155.toInt())
        btnToolArrow.backgroundTintList = if (tool == PhotoMarkupView.TOOL_ARROW) activeColor else normalColor
        btnToolCircle.backgroundTintList = if (tool == PhotoMarkupView.TOOL_CIRCLE) activeColor else normalColor
        btnToolFreehand.backgroundTintList = if (tool == PhotoMarkupView.TOOL_FREEHAND) activeColor else normalColor
        btnToolText.backgroundTintList = if (tool == PhotoMarkupView.TOOL_TEXT) activeColor else normalColor
    }

    private fun enterMarkupMode() {
        val current = getCurrentRecord() ?: return
        val bmp = loadFullBitmap(current) ?: return

        val drawView = PhotoMarkupView(this, bmp) { tapX, tapY ->
            promptTextInputAt(tapX, tapY)
        }
        markupCanvasView = drawView
        markupContainer.removeAllViews()
        markupContainer.addView(
            drawView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        selectDrawTool(PhotoMarkupView.TOOL_ARROW)
        viewPager.visibility = View.GONE
        viewerTopBar.visibility = View.GONE
        viewerBottomBar.visibility = View.GONE
        markupContainer.visibility = View.VISIBLE
        markupToolBar.visibility = View.VISIBLE
    }

    private fun promptTextInputAt(x: Float, y: Float) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 10)
        }
        val etText = EditText(this).apply {
            hint = "VD: Lỗi nứt tường / Cần xử lý"
            requestFocus()
        }
        layout.addView(etText)

        AlertDialog.Builder(this)
            .setTitle("Chèn chữ chú thích lên ảnh")
            .setView(layout)
            .setPositiveButton("Chèn chữ") { _, _ ->
                val content = etText.text.toString().trim()
                if (content.isNotEmpty()) {
                    markupCanvasView?.addTextLabel(x, y, content)
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun exitMarkupMode() {
        markupContainer.visibility = View.GONE
        markupToolBar.visibility = View.GONE
        markupContainer.removeAllViews()
        markupCanvasView = null
        viewPager.visibility = View.VISIBLE
        viewerTopBar.visibility = View.VISIBLE
        viewerBottomBar.visibility = View.VISIBLE
    }

    private fun shareMarkupDirectly() {
        val current = getCurrentRecord() ?: return
        val drawView = markupCanvasView ?: return
        val annotatedBitmap = drawView.renderFinalBitmap() ?: return

        try {
            val shareDir = File(cacheDir, "shared_markup").apply {
                mkdirs()
                listFiles()?.forEach { it.delete() }
            }
            val baseName = current.fileName.removeSuffix(".jpg")
            val shareFile = File(shareDir, "${baseName}_DanhDau.jpg")
            FileOutputStream(shareFile).use { out ->
                annotatedBitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                out.flush()
            }
            annotatedBitmap.recycle()

            val shareUri = FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                shareFile
            )

            exitMarkupMode()

            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, shareUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(sendIntent, "Gửi ảnh đã đánh dấu"))
        } catch (e: Exception) {
            Toast.makeText(this, "Lỗi gửi ảnh: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadFullBitmap(record: PhotoRecord): Bitmap? {
        return try {
            if (record.localPath.isNotEmpty() && File(record.localPath).exists()) {
                BitmapFactory.decodeFile(record.localPath)
            } else {
                contentResolver.openInputStream(Uri.parse(record.uri))?.use {
                    BitmapFactory.decodeStream(it)
                }
            }
        } catch (_: Exception) {
            null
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
        if (markupContainer.visibility != View.VISIBLE) {
            reloadRecords(keepCurrentUri = true)
        }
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
            val bmp = loadFullBitmap(record)
            if (bmp != null) {
                holder.imageView.setImageBitmap(bmp)
            }
        }
    }
}

class PhotoMarkupView(
    context: Context,
    private val sourceBitmap: Bitmap,
    private val onTapForText: (Float, Float) -> Unit
) : View(context) {

    companion object {
        const val TOOL_ARROW = 0
        const val TOOL_CIRCLE = 1
        const val TOOL_FREEHAND = 2
        const val TOOL_TEXT = 3
    }

    var currentTool = TOOL_ARROW

    private data class ShapeItem(
        val type: Int,
        val startX: Float = 0f,
        val startY: Float = 0f,
        val endX: Float = 0f,
        val endY: Float = 0f,
        val path: Path? = null,
        val text: String = ""
    )

    private val shapes = mutableListOf<ShapeItem>()
    private var activeShape: ShapeItem? = null
    private var activePath: Path? = null
    private var downX = 0f
    private var downY = 0f
    private val imageRect = RectF()

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED
        style = Paint.Style.STROKE
        strokeWidth = 9f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED
        style = Paint.Style.FILL
    }

    private val textFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED
        style = Paint.Style.FILL
        textSize = 48f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val textOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 7f
        textSize = 48f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val vw = w.toFloat()
        val vh = h.toFloat()
        val bw = sourceBitmap.width.toFloat()
        val bh = sourceBitmap.height.toFloat()
        if (vw <= 0f || vh <= 0f || bw <= 0f || bh <= 0f) return

        val scale = minOf(vw / bw, vh / bh)
        val dispW = bw * scale
        val dispH = bh * scale
        val left = (vw - dispW) / 2f
        val top = (vh - dispH) / 2f
        imageRect.set(left, top, left + dispW, top + dispH)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawBitmap(sourceBitmap, null, imageRect, null)
        shapes.forEach { drawShapeItem(canvas, it, strokePaint, fillPaint, textFillPaint, textOutlinePaint) }
        activeShape?.let { drawShapeItem(canvas, it, strokePaint, fillPaint, textFillPaint, textOutlinePaint) }
    }

    private fun drawShapeItem(
        canvas: Canvas,
        item: ShapeItem,
        sPaint: Paint,
        fPaint: Paint,
        tFill: Paint,
        tOutline: Paint
    ) {
        when (item.type) {
            TOOL_ARROW -> {
                canvas.drawLine(item.startX, item.startY, item.endX, item.endY, sPaint)
                val angle = atan2((item.endY - item.startY).toDouble(), (item.endX - item.startX).toDouble())
                val headLen = sPaint.strokeWidth * 4.5f
                val angle1 = angle + Math.toRadians(150.0)
                val angle2 = angle - Math.toRadians(150.0)
                val path = Path().apply {
                    moveTo(item.endX, item.endY)
                    lineTo((item.endX + headLen * cos(angle1)).toFloat(), (item.endY + headLen * sin(angle1)).toFloat())
                    lineTo((item.endX + headLen * cos(angle2)).toFloat(), (item.endY + headLen * sin(angle2)).toFloat())
                    close()
                }
                canvas.drawPath(path, fPaint)
            }
            TOOL_CIRCLE -> {
                val rect = RectF(
                    minOf(item.startX, item.endX),
                    minOf(item.startY, item.endY),
                    maxOf(item.startX, item.endX),
                    maxOf(item.startY, item.endY)
                )
                canvas.drawOval(rect, sPaint)
            }
            TOOL_FREEHAND -> {
                item.path?.let { canvas.drawPath(it, sPaint) }
            }
            TOOL_TEXT -> {
                if (item.text.isNotEmpty()) {
                    canvas.drawText(item.text, item.startX, item.startY, tOutline)
                    canvas.drawText(item.text, item.startX, item.startY, tFill)
                }
            }
        }
    }

    fun addTextLabel(x: Float, y: Float, label: String) {
        shapes.add(ShapeItem(type = TOOL_TEXT, startX = x, startY = y, text = label))
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x.coerceIn(imageRect.left, imageRect.right)
        val y = event.y.coerceIn(imageRect.top, imageRect.bottom)

        if (currentTool == TOOL_TEXT) {
            if (event.action == MotionEvent.ACTION_UP) {
                onTapForText(x, y)
            }
            return true
        }

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                downX = x
                downY = y
                if (currentTool == TOOL_FREEHAND) {
                    activePath = Path().apply { moveTo(x, y) }
                    activeShape = ShapeItem(TOOL_FREEHAND, path = activePath)
                } else {
                    activeShape = ShapeItem(currentTool, downX, downY, x, y)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (currentTool == TOOL_FREEHAND) {
                    activePath?.lineTo(x, y)
                } else {
                    activeShape = ShapeItem(currentTool, downX, downY, x, y)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                activeShape?.let {
                    if (currentTool == TOOL_FREEHAND || hypot((x - downX).toDouble(), (y - downY).toDouble()) > 12.0) {
                        shapes.add(it)
                    }
                }
                activeShape = null
                activePath = null
                invalidate()
            }
        }
        return true
    }

    fun undoLast() {
        if (shapes.isNotEmpty()) {
            shapes.removeAt(shapes.lastIndex)
            invalidate()
        }
    }

    fun renderFinalBitmap(): Bitmap? {
        if (imageRect.width() <= 0f || imageRect.height() <= 0f) return null
        val result = sourceBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)
        val scaleX = result.width.toFloat() / imageRect.width()
        val scaleY = result.height.toFloat() / imageRect.height()

        val scaledStroke = Paint(strokePaint).apply {
            strokeWidth = strokePaint.strokeWidth * scaleX
        }
        val scaledTextFill = Paint(textFillPaint).apply {
            textSize = textFillPaint.textSize * scaleX
        }
        val scaledTextOutline = Paint(textOutlinePaint).apply {
            textSize = textOutlinePaint.textSize * scaleX
            strokeWidth = textOutlinePaint.strokeWidth * scaleX
        }

        shapes.forEach { item ->
            if (item.type == TOOL_FREEHAND && item.path != null) {
                val mappedPath = Path(item.path)
                val m = Matrix().apply {
                    postTranslate(-imageRect.left, -imageRect.top)
                    postScale(scaleX, scaleY)
                }
                mappedPath.transform(m)
                canvas.drawPath(mappedPath, scaledStroke)
            } else {
                val mappedItem = ShapeItem(
                    type = item.type,
                    startX = (item.startX - imageRect.left) * scaleX,
                    startY = (item.startY - imageRect.top) * scaleY,
                    endX = (item.endX - imageRect.left) * scaleX,
                    endY = (item.endY - imageRect.top) * scaleY,
                    text = item.text
                )
                drawShapeItem(canvas, mappedItem, scaledStroke, fillPaint, scaledTextFill, scaledTextOutline)
            }
        }
        return result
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
