package com.example.camerakhaosat

import android.content.Context
import android.graphics.*
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object WatermarkHelper {

    const val KEY_STAMP_ENABLED = "wm_enabled"
    const val KEY_STAMP_STYLE = "wm_style"       // 0: Timemark Pro, 1: Hộp tối mờ, 2: Chữ viền bóng
    const val KEY_STAMP_POSITION = "wm_position" // 0: Dưới trái, 1: Dưới phải, 2: Trên trái, 3: Trên phải
    const val KEY_STAMP_SIZE = "wm_size"         // 0: Nhỏ, 1: Vừa, 2: Lớn
    const val KEY_STAMP_TIME = "wm_show_time"
    const val KEY_STAMP_PROJECT = "wm_show_project"
    const val KEY_STAMP_FILENAME = "wm_show_filename"
    const val KEY_STAMP_GPS = "wm_show_gps"
    const val KEY_QUICK_NOTE = "wm_quick_note"

    fun processAndSaveImage(
        context: Context,
        sourceFile: File,
        outputStream: OutputStream,
        projectName: String,
        fileName: String,
        gpsText: String
    ) {
        val prefs = context.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_STAMP_ENABLED, true)

        val rotationDegrees = getExifRotationDegrees(sourceFile.absolutePath)

        if (!enabled && rotationDegrees == 0) {
            sourceFile.inputStream().use { it.copyTo(outputStream) }
            return
        }

        val originalBitmap = BitmapFactory.decodeFile(sourceFile.absolutePath)
            ?: throw IllegalStateException("Không đọc được dữ liệu ảnh tạm")

        val uprightBitmap = if (rotationDegrees != 0) {
            val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
            val rotated = Bitmap.createBitmap(
                originalBitmap, 0, 0, originalBitmap.width, originalBitmap.height, matrix, true
            )
            if (rotated != originalBitmap) originalBitmap.recycle()
            rotated
        } else {
            originalBitmap
        }

        val mutableBitmap = if (uprightBitmap.isMutable) {
            uprightBitmap
        } else {
            val copy = uprightBitmap.copy(Bitmap.Config.ARGB_8888, true)
            uprightBitmap.recycle()
            copy
        }

        if (enabled) {
            drawStampOnBitmap(context, mutableBitmap, projectName, fileName, gpsText)
        }

        mutableBitmap.compress(Bitmap.CompressFormat.JPEG, 95, outputStream)
        mutableBitmap.recycle()
    }

    private fun getExifRotationDegrees(path: String): Int {
        return try {
            val exif = ExifInterface(path)
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (e: Exception) {
            0
        }
    }

    private fun drawStampOnBitmap(
        context: Context,
        bitmap: Bitmap,
        projectName: String,
        fileName: String,
        gpsText: String
    ) {
        val prefs = context.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val style = prefs.getInt(KEY_STAMP_STYLE, 0)
        val position = prefs.getInt(KEY_STAMP_POSITION, 0)
        val sizeMode = prefs.getInt(KEY_STAMP_SIZE, 1)

        val showTime = prefs.getBoolean(KEY_STAMP_TIME, true)
        val showProject = prefs.getBoolean(KEY_STAMP_PROJECT, true)
        val showFileName = prefs.getBoolean(KEY_STAMP_FILENAME, true)
        val showGps = prefs.getBoolean(KEY_STAMP_GPS, false)
        val quickNote = prefs.getString(KEY_QUICK_NOTE, "")?.trim() ?: ""

        val now = Date()
        val timeMain = SimpleDateFormat("HH:mm", Locale.US).format(now)
        val dayOfWeek = SimpleDateFormat("EEEE", Locale("vi", "VN")).format(now)
            .replaceFirstChar { it.uppercase() }
        val dateFull = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(now)

        val subLines = mutableListOf<String>()
        if (showTime && style != 0) {
            subLines.add("$timeMain • $dayOfWeek, $dateFull")
        }
        if (showProject && projectName.isNotEmpty()) {
            subLines.add("Dự án: $projectName")
        }
        if (quickNote.isNotEmpty()) {
            subLines.add("Ghi chú: $quickNote")
        }
        if (showFileName && fileName.isNotEmpty()) {
            subLines.add("Mã ảnh: $fileName")
        }
        if (showGps && gpsText.isNotEmpty()) {
            subLines.add("Tọa độ: $gpsText")
        }

        if (!showTime && subLines.isEmpty()) return

        val canvas = Canvas(bitmap)
        val minDim = minOf(bitmap.width, bitmap.height).toFloat()
        val sizeFactor = when (sizeMode) {
            0 -> 0.80f
            2 -> 1.25f
            else -> 1.0f
        }

        val bigTextSize = (minDim * 0.056f * sizeFactor).coerceAtLeast(28f)
        val dateTextSize = (minDim * 0.023f * sizeFactor).coerceAtLeast(15f)
        val subTextSize = (minDim * 0.024f * sizeFactor).coerceAtLeast(16f)
        val margin = minDim * 0.032f
        val padding = minDim * 0.022f

        val bigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = bigTextSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(4f, 2f, 2f, Color.argb(200, 0, 0, 0))
        }

        val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dateTextSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(3f, 1.5f, 1.5f, Color.argb(200, 0, 0, 0))
        }

        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (style == 2) Color.rgb(254, 240, 138) else Color.WHITE
            textSize = subTextSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(3f, 1.5f, 1.5f, Color.argb(210, 0, 0, 0))
        }

        val accentBarW = if (style == 0) (minDim * 0.008f).coerceAtLeast(6f) else 0f
        val accentGap = if (style == 0) padding * 0.7f else 0f

        var contentW = 0f
        var contentH = 0f

        val timeBlockH = if (style == 0 && showTime) bigTextSize * 1.05f else 0f
        if (style == 0 && showTime) {
            val timeW = bigPaint.measureText(timeMain)
            val dateW = maxOf(datePaint.measureText(dateFull), datePaint.measureText(dayOfWeek))
            contentW = maxOf(contentW, timeW + padding * 0.8f + dateW)
            contentH += timeBlockH + padding * 0.35f
        }

        val lineSpacing = subTextSize * 1.32f
        subLines.forEach { line ->
            contentW = maxOf(contentW, subPaint.measureText(line))
            contentH += lineSpacing
        }

        val boxW = contentW + accentBarW + accentGap + padding * 2f
        val boxH = contentH + padding * 1.6f

        val isRight = (position == 1 || position == 3)
        val isTop = (position == 2 || position == 3)

        val left = if (isRight) (bitmap.width - margin - boxW).coerceAtLeast(margin) else margin
        val top = if (isTop) margin else (bitmap.height - margin - boxH).coerceAtLeast(margin)
        val right = (left + boxW).coerceAtMost(bitmap.width - margin / 2f)
        val bottom = (top + boxH).coerceAtMost(bitmap.height - margin / 2f)

        if (style == 0 || style == 1) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (style == 1) Color.argb(165, 15, 23, 42) else Color.argb(85, 0, 0, 0)
            }
            val rect = RectF(left, top, right, bottom)
            canvas.drawRoundRect(rect, padding * 0.6f, padding * 0.6f, bgPaint)
        }

        if (style == 0) {
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(245, 158, 11)
            }
            val barRect = RectF(
                left + padding * 0.8f,
                top + padding * 0.8f,
                left + padding * 0.8f + accentBarW,
                bottom - padding * 0.8f
            )
            canvas.drawRoundRect(barRect, accentBarW / 2f, accentBarW / 2f, barPaint)
        }

        val textStartX = left + padding * 0.8f + accentBarW + accentGap
        var cursorY = top + padding * 0.8f

        if (style == 0 && showTime) {
            val baseline = cursorY + bigTextSize * 0.88f
            canvas.drawText(timeMain, textStartX, baseline, bigPaint)

            val timeW = bigPaint.measureText(timeMain)
            val dividerX = textStartX + timeW + padding * 0.35f
            val divPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(245, 158, 11)
                strokeWidth = (accentBarW * 0.45f).coerceAtLeast(3f)
            }
            canvas.drawLine(dividerX, cursorY + bigTextSize * 0.12f, dividerX, baseline, divPaint)

            val dateX = dividerX + padding * 0.35f
            canvas.drawText(dateFull, dateX, cursorY + dateTextSize * 1.05f, datePaint)
            canvas.drawText(dayOfWeek, dateX, cursorY + dateTextSize * 2.25f, datePaint)

            cursorY += timeBlockH + padding * 0.35f
        }

        subLines.forEach { line ->
            cursorY += lineSpacing
            canvas.drawText(line, textStartX, cursorY - subTextSize * 0.2f, subPaint)
        }
    }
}
