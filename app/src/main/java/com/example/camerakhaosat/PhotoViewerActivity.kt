package com.example.camerakhaosat

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PhotoViewerActivity : AppCompatActivity() {

    private lateinit var ivFullPhoto: ImageView
    private lateinit var tvPhotoTitle: TextView
    private lateinit var tvPhotoProject: TextView
    private lateinit var tvSyncTickBadge: TextView
    private lateinit var btnSyncNowSingle: Button

    private var photoUriStr: String = ""

    private val syncReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshPhotoDetails()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_photo_viewer)

        photoUriStr = intent.getStringExtra("PHOTO_URI") ?: ""

        ivFullPhoto = findViewById(R.id.ivFullPhoto)
        tvPhotoTitle = findViewById(R.id.tvViewerTitle)
        tvPhotoProject = findViewById(R.id.tvViewerProject)
        tvSyncTickBadge = findViewById(R.id.tvViewerSyncTick)
        btnSyncNowSingle = findViewById(R.id.btnViewerSyncNow)

        findViewById<Button>(R.id.btnViewerClose).setOnClickListener { finish() }

        btnSyncNowSingle.setOnClickListener {
            SyncManager.lastSyncErrorMessage = ""
            SyncManager.triggerBackgroundSync(this)
            Toast.makeText(this, "Đang đẩy ảnh lên Google Drive...", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnViewerShare).setOnClickListener {
            if (photoUriStr.isNotEmpty()) {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, Uri.parse(photoUriStr))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Gửi ảnh khảo sát"))
            }
        }

        findViewById<Button>(R.id.btnViewerDelete).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Xóa ảnh này khỏi máy?")
                .setMessage("Ảnh sẽ bị xóa khỏi điện thoại.")
                .setPositiveButton("Xóa") { _, _ ->
                    if (photoUriStr.isNotEmpty()) {
                        try { contentResolver.delete(Uri.parse(photoUriStr), null, null) } catch (_: Exception) {}
                        SyncManager.removeRecord(this, photoUriStr)
                    }
                    finish()
                }
                .setNegativeButton("Hủy", null)
                .show()
        }

        refreshPhotoDetails()
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this,
            syncReceiver,
            IntentFilter(SyncManager.ACTION_SYNC_UPDATED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        refreshPhotoDetails()
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(syncReceiver)
    }

    private fun refreshPhotoDetails() {
        val record = SyncManager.getAllRecords(this).firstOrNull { it.uri == photoUriStr }
        if (record == null) {
            if (photoUriStr.isNotEmpty()) {
                ivFullPhoto.setImageURI(Uri.parse(photoUriStr))
            }
            tvPhotoTitle.text = "Ảnh khảo sát"
            tvPhotoProject.text = ""
            tvSyncTickBadge.visibility = View.GONE
            btnSyncNowSingle.visibility = View.GONE
            return
        }

        tvPhotoTitle.text = record.fileName
        val capTime = SimpleDateFormat("HH:mm • dd/MM/yyyy", Locale.US).format(Date(record.capturedAt))
        tvPhotoProject.text = "📁 ${record.projectName}  |  Chụp lúc $capTime"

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

        try {
            if (record.localPath.isNotEmpty() && File(record.localPath).exists()) {
                ivFullPhoto.setImageBitmap(BitmapFactory.decodeFile(record.localPath))
            } else {
                ivFullPhoto.setImageURI(Uri.parse(record.uri))
            }
        } catch (_: Exception) {}
    }
}
