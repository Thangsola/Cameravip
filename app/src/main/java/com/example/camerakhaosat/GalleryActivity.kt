package com.example.camerakhaosat

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

class GalleryActivity : AppCompatActivity() {

    private lateinit var tvGalleryTitle: TextView
    private lateinit var spFilterProject: Spinner
    private lateinit var rvPhotos: RecyclerView
    private lateinit var btnShareZalo: Button
    private lateinit var btnDeleteSelected: Button

    private var allRecords = mutableListOf<PhotoRecord>()
    private var filteredRecords = mutableListOf<PhotoRecord>()
    private val selectedUris = mutableSetOf<String>()
    private var filterOptions = listOf("Tất cả dự án")
    private lateinit var adapter: PhotoGridAdapter

    private val syncReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            reloadData()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_gallery)

        tvGalleryTitle = findViewById(R.id.tvGalleryTitle)
        spFilterProject = findViewById(R.id.spFilterProject)
        rvPhotos = findViewById(R.id.rvPhotos)
        btnShareZalo = findViewById(R.id.btnShareZalo)
        btnDeleteSelected = findViewById(R.id.btnDeleteSelected)

        rvPhotos.layoutManager = GridLayoutManager(this, 3)
        adapter = PhotoGridAdapter()
        rvPhotos.adapter = adapter

        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }

        findViewById<Button>(R.id.btnCleanSynced).setOnClickListener {
            val count = SyncManager.purgeAllSyncedNow(this)
            Toast.makeText(this, "Đã dọn $count ảnh đã lên Drive khỏi máy", Toast.LENGTH_SHORT).show()
            reloadData()
        }

        findViewById<Button>(R.id.btnSelectAll).setOnClickListener {
            if (selectedUris.size == filteredRecords.size && filteredRecords.isNotEmpty()) {
                selectedUris.clear()
            } else {
                selectedUris.clear()
                filteredRecords.forEach { selectedUris.add(it.uri) }
            }
            adapter.notifyDataSetChanged()
            updateActionButtons()
        }

        btnShareZalo.setOnClickListener { shareSelectedPhotos() }
        btnDeleteSelected.setOnClickListener { deleteSelectedPhotos() }

        setupFilterSpinner(intent.getStringExtra("FILTER_PROJECT"))
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this,
            syncReceiver,
            IntentFilter(SyncManager.ACTION_SYNC_UPDATED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        reloadData()
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(syncReceiver)
    }

    private fun setupFilterSpinner(initialProject: String?) {
        allRecords = SyncManager.getAllRecords(this)
        val projectNames = allRecords.map { it.projectName }.distinct().toMutableList()
        if (!initialProject.isNullOrEmpty() && !projectNames.contains(initialProject)) {
            projectNames.add(0, initialProject)
        }
        filterOptions = listOf("Tất cả dự án") + projectNames

        val spAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, filterOptions)
        spAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spFilterProject.adapter = spAdapter

        val idx = if (!initialProject.isNullOrEmpty()) filterOptions.indexOf(initialProject) else 0
        if (idx >= 0) spFilterProject.setSelection(idx)

        spFilterProject.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedUris.clear()
                applyFilter()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun reloadData() {
        allRecords = SyncManager.getAllRecords(this)
        selectedUris.retainAll(allRecords.map { it.uri }.toSet())
        applyFilter()
    }

    private fun getCurrentSelectedFilter(): String {
        val pos = spFilterProject.selectedItemPosition
        return if (pos in filterOptions.indices) filterOptions[pos] else "Tất cả dự án"
    }

    private fun applyFilter() {
        val selectedFilter = getCurrentSelectedFilter()
        filteredRecords = if (selectedFilter == "Tất cả dự án") {
            allRecords.toMutableList()
        } else {
            allRecords.filter { it.projectName == selectedFilter }.toMutableList()
        }

        val syncedCount = filteredRecords.count { it.status == "SYNCED" }
        tvGalleryTitle.text = "Thư viện (${filteredRecords.size} • ✅$syncedCount)"
        adapter.notifyDataSetChanged()
        updateActionButtons()
    }

    private fun updateActionButtons() {
        val count = selectedUris.size
        btnShareZalo.text = if (count > 0) "Gửi Zalo / Chia sẻ ($count)" else "Chọn ảnh để gửi Zalo"
        btnShareZalo.isEnabled = count > 0
        btnDeleteSelected.text = if (count > 0) "Xóa ($count)" else "Xóa"
        btnDeleteSelected.isEnabled = count > 0
    }

    private fun shareSelectedPhotos() {
        if (selectedUris.isEmpty()) return
        val uris = ArrayList(selectedUris.map { Uri.parse(it) })
        try {
            val intent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, uris[0])
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "image/jpeg"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            startActivity(Intent.createChooser(intent, "Gửi ảnh qua Zalo / Ứng dụng khác"))
        } catch (e: Exception) {
            Toast.makeText(this, "Không mở được menu chia sẻ", Toast.LENGTH_SHORT).show()
        }
    }

    private fun deleteSelectedPhotos() {
        if (selectedUris.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Xóa ảnh trên máy")
            .setMessage("Xóa ${selectedUris.size} ảnh đã chọn khỏi điện thoại?")
            .setPositiveButton("Xóa") { _, _ ->
                selectedUris.toList().forEach { uriStr ->
                    try {
                        contentResolver.delete(Uri.parse(uriStr), null, null)
                    } catch (e: Exception) {}
                    SyncManager.removeRecord(this, uriStr)
                }
                selectedUris.clear()
                reloadData()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    inner class PhotoGridAdapter : RecyclerView.Adapter<PhotoGridAdapter.PhotoVH>() {

        inner class PhotoVH(view: View) : RecyclerView.ViewHolder(view) {
            val ivThumb: ImageView = view.findViewById(R.id.ivThumb)
            val tvSyncBadge: TextView = view.findViewById(R.id.tvSyncBadge)
            val tvCheckBox: TextView = view.findViewById(R.id.tvCheckBox)
            val pbItemUpload: ProgressBar = view.findViewById(R.id.pbItemUpload)
            val tvFileName: TextView = view.findViewById(R.id.tvFileName)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PhotoVH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_photo, parent, false)
            return PhotoVH(v)
        }

        override fun getItemCount(): Int = filteredRecords.size

        override fun onBindViewHolder(holder: PhotoVH, position: Int) {
            val item = filteredRecords[position]
            val isSelected = selectedUris.contains(item.uri)

            holder.tvFileName.text = item.fileName
            if (item.status == "SYNCED") {
                holder.tvSyncBadge.text = "✅ Drive"
                holder.tvSyncBadge.setTextColor(0xFF4ADE80.toInt())
                holder.pbItemUpload.visibility = View.GONE
            } else if (SyncManager.currentUploadingUri == item.uri) {
                val pct = SyncManager.currentUploadPercent
                holder.tvSyncBadge.text = "⬆ $pct%"
                holder.tvSyncBadge.setTextColor(0xFF38BDF8.toInt())
                holder.pbItemUpload.visibility = View.VISIBLE
                holder.pbItemUpload.progress = pct
            } else {
                holder.tvSyncBadge.text = "⏳ Chờ"
                holder.tvSyncBadge.setTextColor(0xFFFACC15.toInt())
                holder.pbItemUpload.visibility = View.GONE
            }

            if (isSelected) {
                holder.tvCheckBox.text = "✔"
                holder.tvCheckBox.setBackgroundColor(0xFF0068FF.toInt())
                holder.ivThumb.alpha = 0.7f
            } else {
                holder.tvCheckBox.text = ""
                holder.tvCheckBox.setBackgroundColor(0x88000000.toInt())
                holder.ivThumb.alpha = 1.0f
            }

            try {
                val opts = BitmapFactory.Options().apply { inSampleSize = 6 }
                contentResolver.openInputStream(Uri.parse(item.uri))?.use { stream ->
                    holder.ivThumb.setImageBitmap(BitmapFactory.decodeStream(stream, null, opts))
                }
            } catch (e: Exception) {
                holder.ivThumb.setImageResource(android.R.drawable.ic_menu_gallery)
            }

            holder.ivThumb.setOnClickListener {
                if (selectedUris.isNotEmpty()) {
                    toggleSelect(item.uri)
                } else {
                    val viewerIntent = Intent(this@GalleryActivity, PhotoViewerActivity::class.java).apply {
                        putExtra("FILTER_PROJECT", getCurrentSelectedFilter())
                        putExtra("START_URI", item.uri)
                    }
                    startActivity(viewerIntent)
                }
            }

            holder.ivThumb.setOnLongClickListener {
                toggleSelect(item.uri)
                true
            }

            holder.tvCheckBox.setOnClickListener {
                toggleSelect(item.uri)
            }
        }

        private fun toggleSelect(uri: String) {
            if (selectedUris.contains(uri)) selectedUris.remove(uri) else selectedUris.add(uri)
            notifyDataSetChanged()
            updateActionButtons()
        }
    }
}
