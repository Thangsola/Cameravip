package com.example.camerakhaosat

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

class GalleryActivity : AppCompatActivity() {

    private lateinit var spinnerFilter: Spinner
    private lateinit var tvSummary: TextView
    private lateinit var recyclerPhotos: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var btnSelectAll: Button
    private lateinit var btnShareSelected: Button
    private lateinit var btnDeleteSelected: Button

    private val allRecords = mutableListOf<PhotoRecord>()
    private val filteredRecords = mutableListOf<PhotoRecord>()
    private val selectedUris = mutableSetOf<String>()
    private lateinit var adapter: PhotoAdapter
    private val thumbExecutor = Executors.newFixedThreadPool(4)

    private var initialFilterProject = ""

    private val syncReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            loadDataAndRefresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_gallery)

        initialFilterProject = intent.getStringExtra("FILTER_PROJECT") ?: ""

        spinnerFilter = findViewById(R.id.spinnerProjectFilter)
        tvSummary = findViewById(R.id.tvGallerySummary)
        recyclerPhotos = findViewById(R.id.recyclerPhotos)
        tvEmpty = findViewById(R.id.tvEmptyGallery)
        btnSelectAll = findViewById(R.id.btnSelectAll)
        btnShareSelected = findViewById(R.id.btnShareSelected)
        btnDeleteSelected = findViewById(R.id.btnDeleteSelected)

        findViewById<Button>(R.id.btnBackCamera).setOnClickListener { finish() }

        adapter = PhotoAdapter()
        recyclerPhotos.layoutManager = GridLayoutManager(this, 3)
        recyclerPhotos.adapter = adapter

        setupProjectSpinner()
        loadDataAndRefresh()

        btnSelectAll.setOnClickListener {
            if (selectedUris.size == filteredRecords.size && filteredRecords.isNotEmpty()) {
                selectedUris.clear()
            } else {
                selectedUris.clear()
                filteredRecords.forEach { selectedUris.add(it.uri) }
            }
            adapter.notifyDataSetChanged()
            updateActionButtons()
        }

        btnShareSelected.setOnClickListener { shareSelectedPhotos() }
        btnDeleteSelected.setOnClickListener { confirmDeleteSelected() }
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this,
            syncReceiver,
            IntentFilter(SyncManager.ACTION_SYNC_UPDATED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        loadDataAndRefresh()
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(syncReceiver)
    }

    private fun setupProjectSpinner() {
        val prefs = getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val projectOptions = mutableListOf("Tất cả dự án")
        try {
            val raw = prefs.getString(SyncManager.KEY_PROJECTS_LIST, "[]") ?: "[]"
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val p = arr.getString(i)
                if (p.isNotBlank() && !projectOptions.contains(p)) projectOptions.add(p)
            }
        } catch (_: Exception) {}

        SyncManager.getAllRecords(this).forEach { r ->
            if (r.projectName.isNotBlank() && !projectOptions.contains(r.projectName)) {
                projectOptions.add(r.projectName)
            }
        }

        spinnerFilter.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            projectOptions
        )

        val targetIdx = projectOptions.indexOf(initialFilterProject)
        if (targetIdx >= 0) spinnerFilter.setSelection(targetIdx)

        spinnerFilter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedUris.clear()
                applyFilter()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun loadDataAndRefresh() {
        allRecords.clear()
        allRecords.addAll(SyncManager.getAllRecords(this))
        applyFilter()
    }

    private fun applyFilter() {
        val selectedFilter = spinnerFilter.selectedItem?.toString() ?: "Tất cả dự án"
        filteredRecords.clear()
        if (selectedFilter == "Tất cả dự án") {
            filteredRecords.addAll(allRecords)
        } else {
            filteredRecords.addAll(allRecords.filter { it.projectName == selectedFilter })
        }

        selectedUris.retainAll(filteredRecords.map { it.uri }.toSet())

        val syncedCount = filteredRecords.count { it.status == "SYNCED" }
        val pendingCount = filteredRecords.count { it.status == "PENDING" }
        tvSummary.text = "${filteredRecords.size} ảnh • ✔ $syncedCount đã lên Drive • ⏳ $pendingCount chờ"

        tvEmpty.visibility = if (filteredRecords.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
        updateActionButtons()
    }

    private fun updateActionButtons() {
        val count = selectedUris.size
        btnSelectAll.text = if (count > 0 && count == filteredRecords.size) "Bỏ chọn" else "Chọn tất cả"
        btnShareSelected.isEnabled = count > 0
        btnDeleteSelected.isEnabled = count > 0
        btnShareSelected.text = if (count > 0) "Gửi Zalo / Chia sẻ ($count)" else "Gửi Zalo / Chia sẻ"
        btnDeleteSelected.text = if (count > 0) "Xóa ($count)" else "Xóa"
    }

    private fun shareSelectedPhotos() {
        if (selectedUris.isEmpty()) return
        val shareUris = ArrayList<Uri>()
        selectedUris.forEach { uriStr ->
            try {
                shareUris.add(Uri.parse(uriStr))
            } catch (_: Exception) {}
        }
        if (shareUris.isEmpty()) return

        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/jpeg"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, shareUris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Gửi ${shareUris.size} ảnh khảo sát"))
    }

    private fun confirmDeleteSelected() {
        val count = selectedUris.size
        if (count == 0) return
        AlertDialog.Builder(this)
            .setTitle("Xóa $count ảnh đã chọn?")
            .setMessage("Ảnh sẽ bị xóa khỏi bộ nhớ điện thoại. Những ảnh đã hiện ✔ Đã lên Drive vẫn được lưu an toàn trên Google Drive.")
            .setPositiveButton("Xóa") { _, _ ->
                selectedUris.toList().forEach { uriStr ->
                    try { contentResolver.delete(Uri.parse(uriStr), null, null) } catch (_: Exception) {}
                    SyncManager.removeRecord(this, uriStr)
                }
                selectedUris.clear()
                loadDataAndRefresh()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    inner class PhotoAdapter : RecyclerView.Adapter<PhotoAdapter.PhotoVH>() {

        inner class PhotoVH(view: View) : RecyclerView.ViewHolder(view) {
            val ivThumb: ImageView = view.findViewById(R.id.ivPhotoThumb)
            val tvStatusBadge: TextView = view.findViewById(R.id.tvPhotoSyncBadge)
            val tvFileName: TextView = view.findViewById(R.id.tvPhotoName)
            val cbSelect: CheckBox = view.findViewById(R.id.cbPhotoSelect)
            val viewSelectOverlay: View = view.findViewById(R.id.viewSelectedOverlay)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PhotoVH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_photo, parent, false)
            return PhotoVH(v)
        }

        override fun getItemCount(): Int = filteredRecords.size

        override fun onBindViewHolder(holder: PhotoVH, position: Int) {
            val record = filteredRecords[position]
            val isSelected = selectedUris.contains(record.uri)
            val isSynced = record.status == "SYNCED"

            holder.tvFileName.text = record.fileName
            holder.cbSelect.isChecked = isSelected
            holder.viewSelectOverlay.visibility = if (isSelected) View.VISIBLE else View.GONE

            // Huy hiệu dấu tick trạng thái đồng bộ
            holder.tvStatusBadge.text = if (isSynced) "✔ Drive" else "⏳ Chờ"
            holder.tvStatusBadge.background = GradientDrawable().apply {
                setColor(if (isSynced) 0xE6059669.toInt() else 0xE6D97706.toInt())
                cornerRadius = 10f
            }

            holder.ivThumb.tag = record.uri
            holder.ivThumb.setImageResource(android.R.drawable.ic_menu_gallery)
            thumbExecutor.execute {
                val bmp = decodeThumb(record)
                if (bmp != null) {
                    holder.ivThumb.post {
                        if (holder.ivThumb.tag == record.uri) {
                            holder.ivThumb.setImageBitmap(bmp)
                        }
                    }
                }
            }

            // Bấm vào ảnh -> Mở màn hình xem ảnh chi tiết kèm dấu tick đồng bộ
            holder.itemView.setOnClickListener {
                if (selectedUris.isNotEmpty()) {
                    toggleSelection(record.uri)
                } else {
                    val intent = Intent(this@GalleryActivity, PhotoViewerActivity::class.java).apply {
                        putExtra("PHOTO_URI", record.uri)
                    }
                    startActivity(intent)
                }
            }

            holder.itemView.setOnLongClickListener {
                toggleSelection(record.uri)
                true
            }

            holder.cbSelect.setOnClickListener {
                toggleSelection(record.uri)
            }
        }

        private fun toggleSelection(uriStr: String) {
            if (selectedUris.contains(uriStr)) selectedUris.remove(uriStr) else selectedUris.add(uriStr)
            notifyDataSetChanged()
            updateActionButtons()
        }

        private fun decodeThumb(record: PhotoRecord): Bitmap? {
            return try {
                val opts = BitmapFactory.Options().apply { inSampleSize = 6 }
                if (record.localPath.isNotEmpty() && File(record.localPath).exists()) {
                    BitmapFactory.decodeFile(record.localPath, opts)
                } else {
                    contentResolver.openInputStream(Uri.parse(record.uri))?.use {
                        BitmapFactory.decodeStream(it, null, opts)
                    }
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        thumbExecutor.shutdown()
    }
}
