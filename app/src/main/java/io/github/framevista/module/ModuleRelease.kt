package io.github.framevista.module

import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import org.json.JSONException
import org.json.JSONObject

private const val RELEASES_URL = "https://github.com/Night-stars-1/framevista/releases"
private const val LATEST_RELEASE_API = "https://api.github.com/repos/Night-stars-1/framevista/releases/latest"
private const val APK_NAME = "app-release.apk"
private const val ZIP_NAME = "FrameVista-Zygisk.zip"
private val stableVersion = Regex("v?([0-9]{1,9})\\.([0-9]{1,9})\\.([0-9]{1,9})")
private val downloadSection = Regex("##\\s+下载\\s*#*\\s*")

internal data class UpdateAsset(
    val url: String,
    val version: String,
    val zygisk: Boolean,
    val size: Long = 0,
    val sha256: String? = null,
) {
    val fileName = if (zygisk) "FrameVista-Zygisk-v$version.zip" else "FrameVista-v$version.apk"
}

internal data class ModuleRelease(
    val version: String,
    val newer: Boolean,
    val notes: String,
    val pageUrl: String,
    val apk: UpdateAsset? = null,
    val zip: UpdateAsset? = null,
) {
    fun asset(zygisk: Boolean) = if (zygisk) zip else apk
}

private inline fun <T> request(url: String, read: (HttpURLConnection) -> T): T {
    val connection = URI(url).toURL().openConnection() as HttpURLConnection
    return try {
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("User-Agent", "FrameVista/${BuildConfig.VERSION_NAME}")
        read(connection)
    } catch (e: SocketTimeoutException) {
        throw IOException("连接 GitHub 超时，请稍后重试", e)
    } catch (e: IOException) {
        throw IOException("无法连接 GitHub，请检查网络后重试", e)
    } catch (e: SecurityException) {
        throw IOException("系统限制了网络访问", e)
    } finally {
        connection.disconnect()
    }
}

internal fun fetchModuleRelease(useZygiskPackage: Boolean): ModuleRelease {
    val json = request(LATEST_RELEASE_API) { connection ->
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        if (connection.responseCode == HttpURLConnection.HTTP_OK) {
            connection.inputStream.bufferedReader().use { it.readText() }
        } else null
    }
    if (json != null) return parseModuleRelease(json, BuildConfig.VERSION_NAME)

    // GitHub's public latest-release redirect still identifies the version when API quota is exhausted.
    val location = request("$RELEASES_URL/latest") { connection ->
        connection.requestMethod = "HEAD"
        if (connection.responseCode == HttpURLConnection.HTTP_MOVED_TEMP) connection.getHeaderField("Location") else null
    }
    val prefix = "$RELEASES_URL/tag/"
    if (location == null || !location.startsWith(prefix)) throw IOException("无法获取 GitHub 发布信息，请稍后重试")
    val tag = location.removePrefix(prefix)
    val release = releaseForTag(tag, BuildConfig.VERSION_NAME)
    if (!release.newer) return release

    // Without asset metadata, only offer a direct download after GitHub confirms the matching file.
    val name = if (useZygiskPackage) ZIP_NAME else APK_NAME
    val url = "$RELEASES_URL/download/$tag/$name"
    val available = try {
        request(url) { connection ->
            connection.requestMethod = "HEAD"
            connection.responseCode == HttpURLConnection.HTTP_MOVED_TEMP || connection.responseCode == HttpURLConnection.HTTP_OK
        }
    } catch (_: IOException) {
        false
    }
    if (!available) return release
    val asset = UpdateAsset(url, release.version, useZygiskPackage)
    return if (useZygiskPackage) release.copy(zip = asset) else release.copy(apk = asset)
}

internal fun parseModuleRelease(json: String, currentVersion: String): ModuleRelease {
    try {
        val release = JSONObject(json)
        val tag = release.getString("tag_name")
        val result = releaseForTag(tag, currentVersion)
        val assets = release.getJSONArray("assets")
        var apk: UpdateAsset? = null
        var zip: UpdateAsset? = null
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            if (asset.getString("state") != "uploaded") continue
            val name = asset.getString("name")
            if (name != APK_NAME && name != ZIP_NAME) continue
            val hash = asset.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
            val file = UpdateAsset("$RELEASES_URL/download/$tag/$name", result.version, name == ZIP_NAME, asset.optLong("size"), hash)
            if (name == APK_NAME) apk = file else zip = file
        }
        val notes = (if (release.isNull("body")) "" else release.getString("body")).lineSequence()
            .takeWhile { !downloadSection.matches(it.trim()) }
            .joinToString("\n")
            .trim()
        return result.copy(notes = notes, apk = apk, zip = zip)
    } catch (e: JSONException) {
        throw IOException("GitHub 返回的发布信息格式无效", e)
    }
}

private fun releaseForTag(tag: String, currentVersion: String): ModuleRelease {
    val latest = stableVersion.matchEntire(tag) ?: throw IOException("发布版本格式无效")
    val current = stableVersion.matchEntire(currentVersion) ?: throw IOException("当前版本格式无效")
    val newer = (1..3).firstNotNullOfOrNull { index ->
        val remote = latest.groupValues[index].toInt()
        val local = current.groupValues[index].toInt()
        if (remote == local) null else remote > local
    } ?: false
    return ModuleRelease(tag.removePrefix("v"), newer, notes = "", pageUrl = "$RELEASES_URL/tag/$tag")
}
