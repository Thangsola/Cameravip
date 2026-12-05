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
                updateHeaderForPosition(position)
            }
        })

        findViewById<Button>(R.id.btnViewerClose).setOnClickListener { finish() }

        btnSyncNowSingle.setOnClickListener {
            SyncManager.lastSyncErrorMessage = ""
            SyncManager.triggerBackgroundSync(this)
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

        inner class PageVH(val imageView: ImageView) : RecyclerView.ViewHolder(imageView)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageVH {
            val iv = ImageView(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            return PageVH(iv)
        }

        override fun getItemCount(): Int = records.size

        override fun onBindViewHolder(holder: PageVH, position: Int) {
            val record = records[position]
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
