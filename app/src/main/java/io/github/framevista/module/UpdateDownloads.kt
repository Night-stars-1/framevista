package io.github.framevista.module

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile

internal sealed interface UpdateDownload {
    data object LookingUp : UpdateDownload
    data object Available : UpdateDownload
    data class Progress(val bytes: Long = 0, val total: Long = 0, val paused: Boolean = false) : UpdateDownload
    data class Ready(val id: Long, val bytes: Long) : UpdateDownload
    data object Failed : UpdateDownload
}

// DownloadManager owns the transfer. Only observe it while the dialog is visible.
internal object UpdateDownloads {
    private fun manager(context: Context) = checkNotNull(context.getSystemService(DownloadManager::class.java))

    @Synchronized
    fun findOrEnqueue(context: Context, asset: UpdateAsset, start: Boolean): Long? {
        val downloads = manager(context)
        checkNotNull(downloads.query(DownloadManager.Query())).use { cursor ->
            val url = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
            val id = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val status = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            while (cursor.moveToNext()) {
                if (cursor.getString(url) != asset.url) continue
                val existing = cursor.getLong(id)
                when (cursor.getInt(status)) {
                    DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED -> return existing
                    DownloadManager.STATUS_SUCCESSFUL -> Unit
                    else -> continue
                }
                try {
                    downloads.openDownloadedFile(existing)?.use { return existing }
                } catch (_: FileNotFoundException) {
                    // The user removed the downloaded file but the system still lists the task.
                }
            }
        }
        if (!start) return null

        val destination = "FrameVista/${asset.fileName}"
        val request = DownloadManager.Request(Uri.parse(asset.url))
            .setTitle(asset.fileName)
            .setMimeType(if (asset.zygisk) "application/zip" else "application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        if (Build.VERSION.SDK_INT >= 29) {
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, destination)
        } else {
            request.setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, destination)
        }
        return downloads.enqueue(request).also { check(it > 0) }
    }

    fun read(context: Context, id: Long, asset: UpdateAsset): UpdateDownload {
        val downloads = manager(context)
        val query = DownloadManager.Query().setFilterById(id)
        val size = downloads.query(query)?.use { cursor ->
            if (!cursor.moveToFirst()) return UpdateDownload.Failed
            val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val bytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)).coerceAtLeast(0)
            val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                .takeIf { it > 0 } ?: asset.size
            when (status) {
                DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED ->
                    return UpdateDownload.Progress(bytes, total, status == DownloadManager.STATUS_PAUSED)
                DownloadManager.STATUS_SUCCESSFUL -> bytes.takeIf { it > 0 } ?: total
                else -> return UpdateDownload.Failed
            }
        } ?: return UpdateDownload.Failed
        if (!verify(context, downloads, id, asset)) {
            // Do not rediscover the same corrupt task when the user retries.
            downloads.remove(id)
            return UpdateDownload.Failed
        }
        return UpdateDownload.Ready(id, size)
    }

    private fun verify(context: Context, downloads: DownloadManager, id: Long, asset: UpdateAsset): Boolean {
        try {
            val descriptor = downloads.openDownloadedFile(id) ?: return false
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                val size = descriptor.statSize
                if (asset.size > 0 && size >= 0 && size != asset.size) return false
                if (asset.sha256 != null) {
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                    return digest.digest().toHexString().equals(asset.sha256, ignoreCase = true)
                }
                // GitHub's latest-release redirect does not include the asset digest.
                val path = "/proc/self/fd/${descriptor.fd}"
                if (!asset.zygisk) {
                    val info = context.packageManager.getPackageArchiveInfo(path, 0)
                    return info?.packageName == BuildConfig.APPLICATION_ID && info.versionName == asset.version
                }
                ZipFile(path).use { zip ->
                    val entry = zip.getEntry("module.prop") ?: return false
                    if (entry.size !in 1..65536L) return false
                    val props = zip.getInputStream(entry).use { Properties().apply { load(it) } }
                    return props.getProperty("id") == "framevista" && props.getProperty("version")?.removePrefix("v") == asset.version
                }
            }
        } catch (_: FileNotFoundException) {
            return false
        } catch (_: java.util.zip.ZipException) {
            return false
        }
    }
}
