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
    const val KEY_STAMP_ENABLED = "stamp_enabled"
    const val KEY_STAMP_STYLE = "stamp_style"
    const val KEY_STAMP_POSITION = "stamp_position"
    const val KEY_STAMP_SIZE = "stamp_size"
    const val KEY_STAMP_TIME = "stamp_time"
    const val KEY_STAMP_PROJECT = "stamp_project"
    const val KEY_STAMP_FILENAME = "stamp_filename"
    const val KEY_STAMP_GPS = "stamp_gps"
    const val KEY_QUICK_NOTE = "quick_note_text"

    fun processAndSaveImage(
        context: Context,
        sourceFile: File,
        outStream: OutputStream,
        projectName: String,
        fileName: String,
        locationAddress: String
    ) {
        val prefs = context.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val stampEnabled = prefs.getBoolean(KEY_STAMP_ENABLED, true)

        val rawBitmap = BitmapFactory.decodeFile(sourceFile.absolutePath)
            ?: throw IllegalStateException("Không giải mã được ảnh gốc")

        val rotatedBitmap = applyExifRotation(sourceFile.absolutePath, rawBitmap)
        if (rotatedBitmap != rawBitmap) {
            rawBitmap.recycle()
        }

        if (!stampEnabled) {
            rotatedBitmap.compress(Bitmap.CompressFormat.JPEG, 92, outStream)
            rotatedBitmap.recycle()
            return
        }

        val mutableBitmap = if (rotatedBitmap.isMutable) {
            rotatedBitmap
        } else {
            val copy = rotatedBitmap.copy(Bitmap.Config.ARGB_8888, true)
            rotatedBitmap.recycle()
            copy
        }

        drawWatermark(context, mutableBitmap, projectName, fileName, locationAddress)
        mutableBitmap.compress(Bitmap.CompressFormat.JPEG, 92, outStream)
        mutableBitmap.recycle()
    }

    private fun applyExifRotation(filePath: String, bitmap: Bitmap): Bitmap {
        return try {
            val exif = ExifInterface(filePath)
            val orientation = exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
            val degrees = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (degrees == 0f) return bitmap
            val matrix = Matrix().apply { postRotate(degrees) }
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (_: Exception) {
            bitmap
        }
    }

    private fun drawWatermark(
        context: Context,
        bitmap: Bitmap,
        projectName: String,
        fileName: String,
        locationAddress: String
    ) {
        val prefs = context.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val style = prefs.getInt(KEY_STAMP_STYLE, 0)
        val position = prefs.getInt(KEY_STAMP_POSITION, 0)
        val sizeMode = prefs.getInt(KEY_STAMP_SIZE, 1)
        val showTime = prefs.getBoolean(KEY_STAMP_TIME, true)
        val showProject = prefs.getBoolean(KEY_STAMP_PROJECT, true)
        val showFile = prefs.getBoolean(KEY_STAMP_FILENAME, true)
        val showLoc = prefs.getBoolean(KEY_STAMP_GPS, false)
        val note = prefs.getString(KEY_QUICK_NOTE, "")?.trim() ?: ""

        val lines = mutableListOf<String>()
        if (showTime) {
            val timeStr = SimpleDateFormat("HH:mm:ss  |  dd/MM/yyyy", Locale.US).format(Date())
            lines.add(timeStr)
        }
        if (showProject && projectName.isNotEmpty()) {
            lines.add("Dự án: $projectName")
        }
        if (showFile && fileName.isNotEmpty()) {
            lines.add("Mã ảnh: $fileName")
        }
        if (note.isNotEmpty()) {
            lines.add("Ghi chú: $note")
        }
        if (showLoc && locationAddress.isNotEmpty()) {
            lines.add("Vị trí: $locationAddress")
        }

        if (lines.isEmpty()) return

        val canvas = Canvas(bitmap)
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        val minDim = minOf(w, h)

        val sizeMultiplier = when (sizeMode) {
            0 -> 0.022f
            2 -> 0.036f
            else -> 0.028f
        }
        val baseTextSize = (minDim * sizeMultiplier).coerceAtLeast(24f)
        val margin = minDim * 0.032f
        val padding = baseTextSize * 0.55f
        val lineSpacing = baseTextSize * 1.32f

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = baseTextSize * 1.15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(4f, 2f, 2f, Color.BLACK)
        }

        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = baseTextSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            setShadowLayer(4f, 2f, 2f, Color.BLACK)
        }

        var maxLineWidth = 0f
        lines.forEachIndexed { idx, text ->
            val p = if (idx == 0 && showTime) titlePaint else bodyPaint
            val lw = p.measureText(text)
            if (lw > maxLineWidth) maxLineWidth = lw
        }

        val accentWidth = if (style == 0) baseTextSize * 0.28f else 0f
        val accentGap = if (style == 0) baseTextSize * 0.45f else 0f

        val boxWidth = maxLineWidth + padding * 2 + accentWidth + accentGap
        val boxHeight = lines.size * lineSpacing + padding * 1.6f

        val left = when (position) {
            1, 3 -> (w - margin - boxWidth).coerceAtLeast(margin)
            else -> margin
        }
        val top = when (position) {
            2, 3 -> margin
            else -> (h - margin - boxHeight).coerceAtLeast(margin)
        }

        if (style == 0 || style == 1) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (style == 0) Color.argb(145, 0, 0, 0) else Color.argb(185, 15, 23, 42)
            }
            val rect = RectF(left, top, left + boxWidth, top + boxHeight)
            canvas.drawRoundRect(rect, baseTextSize * 0.4f, baseTextSize * 0.4f, bgPaint)
        }

        if (style == 0) {
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(245, 158, 11)
            }
            val barRect = RectF(
                left + padding,
                top + padding * 0.8f,
                left + padding + accentWidth,
                top + boxHeight - padding * 0.8f
            )
            canvas.drawRoundRect(barRect, accentWidth / 2f, accentWidth / 2f, barPaint)
        }

        val textX = left + padding + accentWidth + accentGap
        var currentY = top + padding * 0.8f + baseTextSize

        lines.forEachIndexed { idx, text ->
            val p = if (idx == 0 && showTime) titlePaint else bodyPaint
            canvas.drawText(text, textX, currentY, p)
            currentY += lineSpacing
        }
    }
}
