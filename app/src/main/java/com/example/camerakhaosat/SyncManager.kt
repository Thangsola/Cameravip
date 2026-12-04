package com.example.camerakhaosat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.work.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

data class PhotoRecord(
    val uri: String,
    val fileName: String,
    val projectName: String,
    val safeProject: String,
    val capturedAt: Long,
    val status: String,
    val syncedAt: Long
)

object SyncManager {
    const val PREFS_NAME = "CameraKhaoSatPrefs"
    const val KEY_PROJECTS_LIST = "projects_list_v6"
    const val KEY_GAS_URL = "gas_url"
    const val KEY_ROOT_FOLDER_ID = "root_folder_id"
    const val KEY_CLEANUP_MODE = "cleanup_mode"
    const val KEY_PHOTO_RECORDS = "photo_records_v6"
    const val ACTION_SYNC_UPDATED = "com.example.camerakhaosat.SYNC_UPDATED"

    private const val DAY_IN_MILLIS = 24L * 60L * 60L * 1000L
    val lock = Any()

    @Volatile var currentUploadingUri: String = ""
    @Volatile var currentUploadingName: String = ""
    @Volatile var currentUploadPercent: Int = 0

    fun extractDriveFolderId(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ""
        Regex("/folders/([a-zA-Z0-9_-]+)").find(trimmed)?.let { return it.groupValues[1] }
        Regex("[?&]id=([a-zA-Z0-9_-]+)").find(trimmed)?.let { return it.groupValues[1] }
        return trimmed
    }

    fun getAllRecords(context: Context): MutableList<PhotoRecord> {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_PHOTO_RECORDS, "[]") ?: "[]"
            val list = mutableListOf<PhotoRecord>()
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    list.add(
                        PhotoRecord(
                            uri = o.getString("uri"),
                            fileName = o.getString("fileName"),
                            projectName = o.optString("projectName", "Khao_Sat"),
                            safeProject = o.optString("safeProject", "Khao_Sat"),
                            capturedAt = o.optLong("capturedAt", 0L),
                            status = o.optString("status", "PENDING"),
                            syncedAt = o.optLong("syncedAt", 0L)
                        )
                    )
                }
            } catch (e: Exception) {}
            return list
        }
    }

    private fun saveAllRecords(context: Context, list: List<PhotoRecord>) {
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(JSONObject().apply {
                put("uri", r.uri)
                put("fileName", r.fileName)
                put("projectName", r.projectName)
                put("safeProject", r.safeProject)
                put("capturedAt", r.capturedAt)
                put("status", r.status)
                put("syncedAt", r.syncedAt)
            })
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PHOTO_RECORDS, arr.toString()).apply()
    }

    fun getPendingCount(context: Context): Int {
        return getAllRecords(context).count { it.status == "PENDING" }
    }

    fun updateUploadProgress(context: Context, uriStr: String, fileName: String, percent: Int) {
        currentUploadingUri = uriStr
        currentUploadingName = fileName
        currentUploadPercent = percent
        notifyUI(context)
    }

    fun clearUploadProgress() {
        currentUploadingUri = ""
        currentUploadingName = ""
        currentUploadPercent = 0
    }

    fun addNewPhoto(
        context: Context,
        uri: Uri,
        fileName: String,
        projectName: String,
        safeProject: String
    ) {
        synchronized(lock) {
            val list = getAllRecords(context)
            list.add(
                0,
                PhotoRecord(
                    uri = uri.toString(),
                    fileName = "$fileName.jpg",
                    projectName = projectName,
                    safeProject = safeProject,
                    capturedAt = System.currentTimeMillis(),
                    status = "PENDING",
                    syncedAt = 0L
                )
            )
            saveAllRecords(context, list)
        }
        triggerBackgroundSync(context)
    }

    fun markAsSynced(context: Context, uriStr: String, deleteNow: Boolean) {
        synchronized(lock) {
            val list = getAllRecords(context)
            if (deleteNow) {
                try {
                    context.contentResolver.delete(Uri.parse(uriStr), null, null)
                } catch (e: Exception) {}
                list.removeAll { it.uri == uriStr }
            } else {
                val idx = list.indexOfFirst { it.uri == uriStr }
                if (idx >= 0) {
                    list[idx] = list[idx].copy(status = "SYNCED", syncedAt = System.currentTimeMillis())
                }
            }
            saveAllRecords(context, list)
        }
        clearUploadProgress()
        notifyUI(context)
    }

    fun removeRecord(context: Context, uriStr: String) {
        synchronized(lock) {
            val list = getAllRecords(context)
            list.removeAll { it.uri == uriStr }
            saveAllRecords(context, list)
        }
        if (currentUploadingUri == uriStr) clearUploadProgress()
        notifyUI(context)
    }

    fun purgeExpiredSyncedPhotos(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cleanupMode = prefs.getInt(KEY_CLEANUP_MODE, 0)
        val now = System.currentTimeMillis()
        var changed = false

        synchronized(lock) {
            val list = getAllRecords(context)
            val iterator = list.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                if (item.status == "SYNCED") {
                    val isExpired = (cleanupMode == 1) || (item.syncedAt > 0L && (now - item.syncedAt) >= DAY_IN_MILLIS)
                    if (isExpired) {
                        try {
                            context.contentResolver.delete(Uri.parse(item.uri), null, null)
                        } catch (e: Exception) {}
                        iterator.remove()
                        changed = true
                    }
                }
            }
            if (changed) saveAllRecords(context, list)
        }
        if (changed) notifyUI(context)
    }

    fun purgeAllSyncedNow(context: Context): Int {
        var deletedCount = 0
        synchronized(lock) {
            val list = getAllRecords(context)
            val iterator = list.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                if (item.status == "SYNCED") {
                    try {
                        context.contentResolver.delete(Uri.parse(item.uri), null, null)
                    } catch (e: Exception) {}
                    iterator.remove()
                    deletedCount++
                }
            }
            if (deletedCount > 0) saveAllRecords(context, list)
        }
        if (deletedCount > 0) notifyUI(context)
        return deletedCount
    }

    fun triggerBackgroundSync(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        // Dùng KEEP để không khởi tạo chồng chéo khi tiến trình đồng bộ ngầm đang chạy
        val workRequest = OneTimeWorkRequestBuilder<DriveSyncWorker>()
            .setConstraints(constraints)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "DrivePhotoSyncWork",
            ExistingWorkPolicy.KEEP,
            workRequest
        )
    }

    fun notifyUI(context: Context) {
        val intent = Intent(ACTION_SYNC_UPDATED).apply {
            setPackage(context.packageName)
        }
        context.sendBroadcast(intent)
    }
}

class DriveSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    companion object {
        private const val CHANNEL_ID = "drive_sync_channel"
        private const val NOTIFICATION_ID = 1001
    }

    override fun getForegroundInfo(): ForegroundInfo {
        return createForegroundInfo("Đang chuẩn bị đồng bộ ảnh...", 0, 1)
    }

    private fun createForegroundInfo(title: String, percent: Int, pendingCount: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Đồng bộ ảnh Google Drive",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Hiển thị tiến trình đẩy ảnh ngầm lên Google Drive"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText("Còn $pendingCount ảnh trong hàng đợi • Tự tắt khi hoàn tất")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, percent <= 0)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun updateSystemNotification(fileName: String, percent: Int, pendingCount: Int) {
        try {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val info = createForegroundInfo("⬆ $percent% • $fileName", percent, pendingCount)
            nm.notify(NOTIFICATION_ID, info.notification)
        } catch (e: Exception) {}
    }

    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val gasUrl = prefs.getString(SyncManager.KEY_GAS_URL, "")?.trim() ?: ""
        val rootFolderId = prefs.getString(SyncManager.KEY_ROOT_FOLDER_ID, "")?.trim() ?: ""

        SyncManager.purgeExpiredSyncedPhotos(applicationContext)

        if (gasUrl.isEmpty()) return Result.success()

        val initialPending = SyncManager.getPendingCount(applicationContext)
        if (initialPending == 0) return Result.success()

        // Kích hoạt chế độ Foreground Service: giữ tiến trình sống kể cả khi người dùng vuốt thoát app
        try {
            setForegroundAsync(createForegroundInfo("Đang đồng bộ ảnh lên Drive...", 0, initialPending)).get()
        } catch (e: Exception) {}

        while (true) {
            val allRecords = SyncManager.getAllRecords(applicationContext)
            val pendingList = allRecords.filter { it.status == "PENDING" }
            val nextPending = pendingList.lastOrNull() ?: break
            val remaining = pendingList.size

            val cleanupMode = prefs.getInt(SyncManager.KEY_CLEANUP_MODE, 0)
            val deleteImmediately = (cleanupMode == 1)

            try {
                SyncManager.updateUploadProgress(applicationContext, nextPending.uri, nextPending.fileName, 2)
                updateSystemNotification(nextPending.fileName, 2, remaining)

                val uri = Uri.parse(nextPending.uri)
                val bytes = applicationContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }

                if (bytes == null || bytes.isEmpty()) {
                    SyncManager.removeRecord(applicationContext, nextPending.uri)
                    continue
                }

                val base64Image = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val payload = JSONObject().apply {
                    put("image", base64Image)
                    put("mimeType", "image/jpeg")
                    put("fileName", nextPending.fileName)
                    put("projectName", nextPending.safeProject)
                    put("rootFolderId", rootFolderId)
                }.toString()

                if (uploadToGASWithProgress(gasUrl, payload, nextPending.uri, nextPending.fileName, remaining)) {
                    SyncManager.updateUploadProgress(applicationContext, nextPending.uri, nextPending.fileName, 100)
                    SyncManager.markAsSynced(applicationContext, nextPending.uri, deleteImmediately)
                } else {
                    SyncManager.clearUploadProgress()
                    SyncManager.notifyUI(applicationContext)
                    return Result.retry()
                }
            } catch (e: FileNotFoundException) {
                SyncManager.removeRecord(applicationContext, nextPending.uri)
            } catch (e: Exception) {
                SyncManager.clearUploadProgress()
                SyncManager.notifyUI(applicationContext)
                return Result.retry()
            }
        }

        // Hết ảnh chờ -> Dừng Foreground Service hoàn toàn để không tốn pin
        SyncManager.clearUploadProgress()
        SyncManager.notifyUI(applicationContext)
        return Result.success()
    }

    private fun uploadToGASWithProgress(
        gasUrl: String,
        jsonPayload: String,
        uriStr: String,
        fileName: String,
        remainingCount: Int
    ): Boolean {
        val payloadBytes = jsonPayload.toByteArray(Charsets.UTF_8)
        var conn = URL(gasUrl).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 30000
        conn.readTimeout = 60000
        conn.setFixedLengthStreamingMode(payloadBytes.size)
        conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")

        conn.outputStream.use { out ->
            val chunkSize = 8192
            var offset = 0
            var lastReported = -1
            while (offset < payloadBytes.size) {
                val len = minOf(chunkSize, payloadBytes.size - offset)
                out.write(payloadBytes, offset, len)
                offset += len
                val pct = ((offset.toLong() * 88L) / payloadBytes.size).toInt().coerceIn(5, 88)
                if (pct - lastReported >= 4 || offset == payloadBytes.size) {
                    lastReported = pct
                    SyncManager.updateUploadProgress(applicationContext, uriStr, fileName, pct)
                    updateSystemNotification(fileName, pct, remainingCount)
                }
            }
            out.flush()
        }

        SyncManager.updateUploadProgress(applicationContext, uriStr, fileName, 92)
        updateSystemNotification(fileName, 92, remainingCount)

        var code = conn.responseCode
        if (code == HttpURLConnection.HTTP_MOVED_TEMP || code == HttpURLConnection.HTTP_MOVED_PERM || code == 307 || code == 308) {
            val redirectUrl = conn.getHeaderField("Location") ?: return false
            conn.disconnect()
            conn = URL(redirectUrl).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 30000
            conn.readTimeout = 60000
            code = conn.responseCode
        }

        if (code in 200..299) {
            val respText = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            return try {
                JSONObject(respText).optString("status") == "success"
            } catch (e: Exception) {
                false
            }
        }
        conn.disconnect()
        return false
    }
}
