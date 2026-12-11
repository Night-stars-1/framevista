package io.github.framevista.module

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent

internal data class WorkSnapshot(
    val id: String,
    val caption: String,
    val city: String,
    val video: List<String>,
    val images: List<String>,
)

private val mediaDomains = listOf(
    "douyinvod.com", "douyinpic.com", "douyin.com", "byteimg.com", "bytecdn.cn",
    "pstatp.com", "amemv.com", "iesdouyin.com", "snssdk.com",
)

internal fun validMediaUrl(url: String): Boolean {
    if (url.length > 4096) return false
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    val host = uri.host?.lowercase(Locale.ROOT) ?: return false
    return uri.scheme == "https" && uri.userInfo == null && (uri.port == -1 || uri.port == 443) &&
        mediaDomains.any { host == it || host.endsWith(".$it") }
}

@Composable
internal fun WorkToolsScreen(work: WorkSnapshot?, compact: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<DownloadKind?>(null) }
    var city by remember(work?.city) { mutableStateOf(work?.city.orEmpty()) }
    LaunchedEffect(work?.city) {
        city = withContext(Dispatchers.IO) { resolveCity(context, work?.city.orEmpty()) }
    }

    fun download(kind: DownloadKind) {
        val item = work ?: return
        busy = true
        status = "正在保存…"
        scope.launch {
            try {
                val count = withContext(Dispatchers.IO) { saveWork(context.applicationContext, item, kind) }
                val quantity = if (kind == DownloadKind.Images) "$count/${item.images.size}" else count.toString()
                status = "已保存 $quantity 个文件到下载目录的 FrameVista 文件夹"
            } catch (error: IOException) {
                status = error.message ?: "保存失败"
            } catch (error: IllegalArgumentException) {
                status = "当前作品的媒体格式无法保存"
            } catch (error: IllegalStateException) {
                status = "无法处理当前作品的媒体"
            } catch (error: SecurityException) {
                status = "无法写入下载目录"
            } finally {
                busy = false
            }
        }
    }

    val permission = if (Build.VERSION.SDK_INT == 28 && LocalActivityResultRegistryOwner.current != null) {
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val kind = pending
            pending = null
            if (granted && kind != null) download(kind) else status = "需要存储权限才能保存文件"
        }
    } else null

    fun requestDownload(kind: DownloadKind) {
        if (Build.VERSION.SDK_INT == 28 &&
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            if (permission == null) {
                status = "请先在系统设置中授权抖音访问存储"
            } else {
                pending = kind
                permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        } else download(kind)
    }

    SettingsList("作品工具", onBack, compact) {
        if (work == null) {
            item { StatusText("在抖音作品上长按打开设置，即可读取当前作品。") }
        } else {
            item {
                SettingsSectionCard("作品信息") {
                    BasicComponent(title = "发布城市", summary = city.ifBlank { "作品未提供发布城市" })
                    BasicComponent(title = "复制文案", enabled = work.caption.isNotEmpty(), onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("抖音作品文案", work.caption))
                        status = "文案已复制"
                    })
                }
            }
            item {
                SettingsSectionCard("下载") {
                    BasicComponent(title = "下载视频", enabled = work.video.isNotEmpty() && !busy, onClick = { requestDownload(DownloadKind.Video) })
                    BasicComponent(title = "下载图集", enabled = work.images.isNotEmpty() && !busy, onClick = { requestDownload(DownloadKind.Images) })
                    BasicComponent(title = "下载音频", enabled = work.video.isNotEmpty() && !busy, onClick = { requestDownload(DownloadKind.Audio) })
                }
            }
        }
        status?.let { message -> item { StatusText(message) } }
    }
}

private enum class DownloadKind { Video, Images, Audio }

private fun resolveCity(context: Context, value: String): String {
    if (!value.matches(Regex("[0-9]{6}"))) return value
    val candidates = listOf(value.take(2) + "0000", value.take(4) + "00", value).distinct()
    val assets = context.assets
    val source = try {
        assets.open("cities.tsv")
    } catch (_: IOException) {
        return value
    }
    val names = source.bufferedReader().useLines { rows ->
        rows.mapNotNull { row ->
            val code = row.substringBefore('\t')
            if (code in candidates) code to row.substringAfter('\t') else null
        }.toMap()
    }
    return candidates.mapNotNull(names::get).distinct().joinToString(" · ").ifEmpty { value }
}

private fun saveWork(context: Context, item: WorkSnapshot, kind: DownloadKind): Int {
    if (kind == DownloadKind.Images) {
        var saved = 0
        for ((index, url) in item.images.withIndex()) {
            try {
                withDownloadedFile(context, listOf(url)) { file, contentType ->
                    val mime = contentType.takeIf { it.startsWith("image/") } ?: "image/jpeg"
                    val ext = when (mime) {
                        "image/webp" -> "webp"
                        "image/png" -> "png"
                        "image/gif" -> "gif"
                        "image/avif" -> "avif"
                        else -> "jpg"
                    }
                    exportFile(context, file, "${item.id}_${index + 1}.$ext", mime)
                }
                saved++
            } catch (error: IOException) {
                if (saved == 0 && index == item.images.lastIndex) throw error
            }
        }
        return saved
    }

    withDownloadedFile(context, item.video) { source, _ ->
        if (kind == DownloadKind.Video) {
            exportFile(context, source, "${item.id}.mp4", "video/mp4")
        } else {
            val audio = File.createTempFile("framevista-audio-", ".m4a", context.cacheDir)
            try {
                extractAudio(source, audio)
                exportFile(context, audio, "${item.id}.m4a", "audio/mp4")
            } finally {
                audio.delete()
            }
        }
    }
    return 1
}

private fun withDownloadedFile(context: Context, urls: List<String>, block: (File, String) -> Unit) {
    val temp = File.createTempFile("framevista-media-", ".tmp", context.cacheDir)
    try {
        var mime: String? = null
        for (url in urls) {
            try {
                mime = fetchMedia(url, temp)
                break
            } catch (_: IOException) {
                // Try the next address supplied by the current work.
            }
        }
        block(temp, mime ?: throw IOException("无法下载当前作品的媒体"))
    } finally {
        temp.delete()
    }
}

private fun fetchMedia(initialUrl: String, destination: File): String {
    var url = initialUrl
    repeat(5) {
        if (!validMediaUrl(url)) throw IOException("媒体地址不可用")
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 12000
            connection.readTimeout = 20000
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location") ?: throw IOException("媒体地址不可用")
                url = URI(url).resolve(location).toString()
            } else {
                if (code != 200) throw IOException("媒体下载失败")
                val mime = connection.contentType?.substringBefore(';').orEmpty()
                if (mime.startsWith("text/") || mime.contains("json")) throw IOException("媒体地址不可用")
                connection.inputStream.use { input -> destination.outputStream().use { input.copyTo(it) } }
                if (destination.length() == 0L) throw IOException("媒体文件为空")
                return mime
            }
        } finally {
            connection.disconnect()
        }
    }
    throw IOException("媒体地址重定向过多")
}

@Suppress("DEPRECATION")
private fun exportFile(context: Context, source: File, name: String, mime: String) {
    if (Build.VERSION.SDK_INT < 29) {
        val directory = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FrameVista")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("无法创建下载目录")
        val (stem, extension) = name.substringBeforeLast('.') to name.substringAfterLast('.')
        var output = File(directory, name)
        var suffix = 1
        while (!output.createNewFile()) output = File(directory, "${stem}_${suffix++}.$extension")
        try {
            source.copyTo(output, overwrite = true)
        } catch (error: IOException) {
            output.delete()
            throw error
        }
        MediaScannerConnection.scanFile(context, arrayOf(output.path), arrayOf(mime), null)
        return
    }

    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/FrameVista")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }) ?: throw IOException("无法创建下载文件")
    try {
        val stream = resolver.openOutputStream(uri) ?: throw IOException("无法写入下载文件")
        stream.use { output -> source.inputStream().use { it.copyTo(output) } }
        if (resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 0) {
            throw IOException("无法完成下载文件")
        }
    } catch (error: Exception) {
        resolver.delete(uri, null, null)
        throw error
    }
}

private fun extractAudio(source: File, output: File) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(source.path)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
        } ?: throw IOException("当前视频没有可导出的 AAC 音轨")
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val outputTrack = muxer.addTrack(format)
            val buffer = ByteBuffer.allocateDirect(1024 * 1024)
            val info = MediaCodec.BufferInfo()
            val startTime = extractor.sampleTime.coerceAtLeast(0)
            muxer.start()
            while (true) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.set(0, size, extractor.sampleTime - startTime, 0)
                muxer.writeSampleData(outputTrack, buffer, info)
                if (!extractor.advance()) break
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
    } finally {
        extractor.release()
    }
}
