package com.example.camerakhaosat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.work.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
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
    @Volatile var lastSyncErrorMessage: String = ""

    fun extractDriveFolderId(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ""
        val idxFolder = trimmed.indexOf("/folders/")
        if (idxFolder != -1) {
            val sub = trimmed.substring(idxFolder + 9)
            return sub.split("?", "/", "#")[0].trim()
        }
        val idxId = trimmed.indexOf("id=")
        if (idxId != -1) {
            val sub = trimmed.substring(idxId + 3)
            return sub.split("&", "#")[0].trim()
        }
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
        lastSyncErrorMessage = ""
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
        lastSyncErrorMessage = ""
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
        lastSyncErrorMessage = ""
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

        val workRequest = OneTimeWorkRequestBuilder<DriveSyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "DrivePhotoSyncWork",
            ExistingWorkPolicy.REPLACE,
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
        private const val MAX_UPLOAD_DIMENSION = 2048
    }

    private var lastNotifyTime = 0L

    override fun getForegroundInfo(): ForegroundInfo {
        return createForegroundInfo("Dang chuan bi dong bo anh...", 0, 1)
    }

    private fun createForegroundInfo(title: String, percent: Int, pendingCount: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Dong bo anh Google Drive",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Hien thi tien trinh day anh ngam len Google Drive"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText("Con $pendingCount anh trong hang doi")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, false)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun syncProgressEverywhere(
        uriStr: String,
        fileName: String,
        percent: Int,
        pendingCount: Int,
        forceNotify: Boolean = false
    ) {
        SyncManager.updateUploadProgress(applicationContext, uriStr, fileName, percent)

        val now = SystemClock.elapsedRealtime()
        if (forceNotify || percent >= 95 || (now - lastNotifyTime) >= 700L) {
            lastNotifyTime = now
            try {
                val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val statusPrefix = if (percent >= 90) "Luu Drive $percent%" else "Tai len $percent%"
                val info = createForegroundInfo("$statusPrefix - $fileName", percent, pendingCount)
                nm.notify(NOTIFICATION_ID, info.notification)
            } catch (e: Exception) {}
        }
    }

    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
        val gasUrl = prefs.getString(SyncManager.KEY_GAS_URL, "")?.trim() ?: ""
        val rootFolderId = prefs.getString(SyncManager.KEY_ROOT_FOLDER_ID, "")?.trim() ?: ""

        SyncManager.purgeExpiredSyncedPhotos(applicationContext)

        if (gasUrl.isEmpty()) return Result.success()

        if (!gasUrl.startsWith("https://script.google.com/")) {
            SyncManager.lastSyncErrorMessage = "Sai link GAS (phai bat dau bang https://script.google.com/)"
            SyncManager.notifyUI(applicationContext)
            return Result.failure()
        }

        val initialPending = SyncManager.getPendingCount(applicationContext)
        if (initialPending == 0) return Result.success()

        try {
            setForegroundAsync(createForegroundInfo("Dang dong bo anh len Drive...", 0, initialPending)).get()
        } catch (e: Exception) {}

        while (true) {
            val allRecords = SyncManager.getAllRecords(applicationContext)
            val pendingList = allRecords.filter { it.status == "PENDING" }
            val nextPending = pendingList.lastOrNull() ?: break
            val remaining = pendingList.size

            val cleanupMode = prefs.getInt(SyncManager.KEY_CLEANUP_MODE, 0)
            val deleteImmediately = (cleanupMode == 1)

            try {
                syncProgressEverywhere(nextPending.uri, nextPending.fileName, 5, remaining, forceNotify = true)

                val uri = Uri.parse(nextPending.uri)
                val uploadBytes = readAndOptimizeImage(uri)
                    ?: applicationContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }

                if (uploadBytes == null || uploadBytes.isEmpty()) {
                    SyncManager.lastSyncErrorMessage = "Khong doc duoc tep anh trong bo nho may"
                    SyncManager.clearUploadProgress()
                    SyncManager.notifyUI(applicationContext)
                    return Result.failure()
                }

                syncProgressEverywhere(nextPending.uri, nextPending.fileName, 15, remaining)

                val base64Image = Base64.encodeToString(uploadBytes, Base64.NO_WRAP)
                val payload = JSONObject().apply {
                    put("image", base64Image)
                    put("mimeType", "image/jpeg")
                    put("fileName", nextPending.fileName)
                    put("projectName", nextPending.safeProject)
                    put("rootFolderId", rootFolderId)
                }.toString()

                val uploadResult = uploadToGASVerified(gasUrl, payload, nextPending.uri, nextPending.fileName, remaining)
                if (uploadResult.first) {
                    syncProgressEverywhere(nextPending.uri, nextPending.fileName, 100, remaining, forceNotify = true)
                    SyncManager.markAsSynced(applicationContext, nextPending.uri, deleteImmediately)
                } else {
                    SyncManager.lastSyncErrorMessage = uploadResult.second
                    SyncManager.clearUploadProgress()
                    SyncManager.notifyUI(applicationContext)
                    return Result.retry()
                }
            } catch (e: FileNotFoundException) {
                SyncManager.lastSyncErrorMessage = "Tep anh khong ton tai tren may"
                SyncManager.clearUploadProgress()
                SyncManager.notifyUI(applicationContext)
                return Result.failure()
            } catch (e: Exception) {
                SyncManager.lastSyncErrorMessage = "Loi mang: ${e.message ?: "Mat ket noi"}"
                SyncManager.clearUploadProgress()
                SyncManager.notifyUI(applicationContext)
                return Result.retry()
            }
        }

        SyncManager.clearUploadProgress()
        SyncManager.notifyUI(applicationContext)
        return Result.success()
    }

    private fun readAndOptimizeImage(uri: Uri): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            applicationContext.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            } ?: return null

            val rawW = bounds.outWidth
            val rawH = bounds.outHeight
            if (rawW <= 0 || rawH <= 0) return null

            var sampleSize = 1
            while ((rawW / sampleSize) > MAX_UPLOAD_DIMENSION * 2 || (rawH / sampleSize) > MAX_UPLOAD_DIMENSION * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = applicationContext.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return null

            val maxSide = maxOf(decoded.width, decoded.height)
            val finalBitmap = if (maxSide > MAX_UPLOAD_DIMENSION) {
                val scale = MAX_UPLOAD_DIMENSION.toFloat() / maxSide.toFloat()
                val targetW = (decoded.width * scale).toInt()
                val targetH = (decoded.height * scale).toInt()
                val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
                if (scaled != decoded) decoded.recycle()
                scaled
            } else {
                decoded
            }

            val baos = ByteArrayOutputStream()
            finalBitmap.compress(Bitmap.CompressFormat.JPEG, 85, baos)
            finalBitmap.recycle()
            baos.toByteArray()
        } catch (e: Exception) {
            null
        }
    }

    private fun uploadToGASVerified(
        gasUrl: String,
        jsonPayload: String,
        uriStr: String,
        fileName: String,
        remainingCount: Int
    ): Pair<Boolean, String> {
        val payloadBytes = jsonPayload.toByteArray(Charsets.UTF_8)
        var conn = URL(gasUrl).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.doInput = true
        conn.useCaches = false
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 20000
        conn.readTimeout = 45000
        conn.setFixedLengthStreamingMode(payloadBytes.size)
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")

        conn.outputStream.use { out ->
            val chunkSize = 16384
            var offset = 0
            while (offset < payloadBytes.size) {
                val len = minOf(chunkSize, payloadBytes.size - offset)
                out.write(payloadBytes, offset, len)
                offset += len
                val pct = 15 + ((offset.toLong() * 75L) / payloadBytes.size).toInt().coerceIn(1, 75)
                syncProgressEverywhere(uriStr, fileName, pct, remainingCount)
            }
            out.flush()
        }

        syncProgressEverywhere(uriStr, fileName, 91, remainingCount, forceNotify = true)

        var code = conn.responseCode
        if (code == HttpURLConnection.HTTP_MOVED_TEMP || code == HttpURLConnection.HTTP_MOVED_PERM || code == 307 || code == 308) {
            val redirectUrl = conn.getHeaderField("Location")
            conn.disconnect()
            if (redirectUrl.isNullOrEmpty()) {
                return Pair(false, "Loi chuyen huong may chu Google")
            }
            syncProgressEverywhere(uriStr, fileName, 95, remainingCount, forceNotify = true)
            conn = URL(redirectUrl).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.doInput = true
            conn.connectTimeout = 20000
            conn.readTimeout = 45000
            code = conn.responseCode
        }

        val respText = try {
            if (code in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            }
        } catch (e: Exception) {
            ""
        } finally {
            conn.disconnect()
        }

        if (code !in 200..299) {
            return Pair(false, "Loi HTTP $code tu Google")
        }

        return try {
            val json = JSONObject(respText)
            val status = json.optString("status", "")
            val hasFileId = json.optString("fileId", "").isNotEmpty() || json.optBoolean("duplicate", false)
            if (status == "success" && hasFileId) {
                Pair(true, "")
            } else {
                val errMsg = json.optString("message", "GAS tu choi luu file")
                Pair(false, "GAS: $errMsg")
            }
        } catch (e: Exception) {
            Pair(false, "GAS chua bat quyen Bat ky ai hoac sai link /exec")
        }
    }
}
