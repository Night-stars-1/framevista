package io.github.framevista.module

import android.app.DownloadManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val ZIP_MIME = "application/zip"
private const val APK_MIME = "application/vnd.android.package-archive"
private const val KERNEL_SU_PACKAGE = "me.weishu.kernelsu"

internal suspend fun openUpdate(context: Context, id: Long, fileName: String, zygisk: Boolean) {
    try {
        val uris = withContext(Dispatchers.IO) { downloadedUris(context, id, zygisk) }
        val mime = if (zygisk) ZIP_MIME else APK_MIME
        val intents = uris.map { uri ->
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).apply {
                clipData = ClipData.newRawUri(fileName, uri)
                putExtra(Intent.EXTRA_TITLE, fileName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        if (zygisk && intents.any { startActivity(context, Intent(it).setPackage(KERNEL_SU_PACKAGE)) }) return
        if (intents.any { startActivity(context, it) }) return

        if (zygisk) {
            startActivity(context, Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Toast.makeText(context, "请在 Magisk 或 KernelSU 中选择已下载的 ZIP", Toast.LENGTH_LONG).show()
        } else {
            installWithSession(context, id, fileName)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: IOException) {
        Toast.makeText(context, "无法打开安装界面，请在系统下载中打开更新包", Toast.LENGTH_SHORT).show()
    } catch (_: RuntimeException) {
        Toast.makeText(context, "无法打开安装界面，请在系统下载中打开更新包", Toast.LENGTH_SHORT).show()
    }
}

private fun downloadedUris(context: Context, id: Long, zygisk: Boolean): List<Uri> {
    val downloads = checkNotNull(context.getSystemService(DownloadManager::class.java))
    val downloadUri = runCatching { downloads.getUriForDownloadedFile(id) }.getOrNull()
        ?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }
    val mediaUri = runCatching {
        downloads.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            val column = cursor.getColumnIndex(DownloadManager.COLUMN_MEDIAPROVIDER_URI)
            if (column >= 0 && cursor.moveToFirst()) cursor.getString(column)?.let(Uri::parse) else null
        }
    }.getOrNull()?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }
    return (if (zygisk) listOfNotNull(mediaUri, downloadUri) else listOfNotNull(downloadUri, mediaUri)).distinct()
}

private fun startActivity(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

private suspend fun installWithSession(context: Context, id: Long, fileName: String) {
    withContext(Dispatchers.IO) {
        val downloads = checkNotNull(context.getSystemService(DownloadManager::class.java))
        val installer = context.packageManager.packageInstaller
        val file = downloads.openDownloadedFile(id) ?: throw IOException("Downloaded APK unavailable")
        ParcelFileDescriptor.AutoCloseInputStream(file).use { source ->
            val size = file.statSize.takeIf { it > 0 } ?: -1L
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                setAppLabel(context.applicationInfo.loadLabel(context.packageManager))
                if (size > 0) setSize(size)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
            }
            val sessionId = installer.createSession(params)
            try {
                installer.openSession(sessionId).use { session ->
                    val entryName = fileName.substringAfterLast('/').takeIf { it.endsWith(".apk", true) && it.isNotBlank() }
                        ?: "base.apk"
                    session.openWrite(entryName, 0, size).use { destination ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = source.read(buffer)
                            if (count < 0) break
                            destination.write(buffer, 0, count)
                        }
                        session.fsync(destination)
                    }
                    val confirmation = commitForConfirmation(context, session, sessionId)
                    withContext(Dispatchers.Main) {
                        context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            } catch (error: Exception) {
                runCatching { installer.abandonSession(sessionId) }
                throw error
            }
        }
    }
}

private suspend fun commitForConfirmation(
    context: Context,
    session: PackageInstaller.Session,
    sessionId: Int,
): Intent {
    val action = "${context.packageName}.INSTALL_UPDATE.$sessionId"
    val confirmation = CompletableDeferred<Intent>()
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != sessionId) return
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val prompt = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && prompt != null) {
                confirmation.complete(prompt)
            } else {
                confirmation.completeExceptionally(IOException("Installer status $status"))
            }
        }
    }
    val callback = PendingIntent.getBroadcast(
        context,
        sessionId,
        Intent(action).setPackage(context.packageName),
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0,
    )
    try {
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            session.commit(callback.intentSender)
            return withTimeoutOrNull(30_000) { confirmation.await() } ?: throw IOException("Installer did not respond")
        } finally {
            context.unregisterReceiver(receiver)
        }
    } finally {
        callback.cancel()
    }
}
