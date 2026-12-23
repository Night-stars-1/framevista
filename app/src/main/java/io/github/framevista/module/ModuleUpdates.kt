package io.github.framevista.module

import android.app.Application
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ModuleUpdates(private val app: Application) : AndroidViewModel(app) {
    var checking by mutableStateOf(false)
        private set
    var available by mutableStateOf<ModuleRelease?>(null)
        private set
    var download by mutableStateOf<UpdateDownload>(UpdateDownload.LookingUp)
        private set
    private var observer: Job? = null

    fun check(zygisk: Boolean) {
        if (checking || available != null) return
        checking = true
        viewModelScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { fetchModuleRelease(zygisk) }
                if (release.newer) available = release
                else Toast.makeText(app, "当前已是最新版本", Toast.LENGTH_SHORT).show()
            } catch (error: IOException) {
                Toast.makeText(app, error.message ?: "检查更新失败，请稍后重试", Toast.LENGTH_SHORT).show()
            } finally {
                checking = false
            }
        }
    }

    fun dismiss() {
        observer?.cancel()
        available = null
        download = UpdateDownload.LookingUp
    }

    fun observe(asset: UpdateAsset?, start: Boolean = false) {
        observer?.cancel()
        if (asset == null) {
            download = UpdateDownload.Available
            return
        }
        download = if (start) UpdateDownload.Progress(total = asset.size) else UpdateDownload.LookingUp
        observer = viewModelScope.launch {
            try {
                // A tap on “稍后” must not interrupt handing the request to DownloadManager.
                val dispatcher = if (start) Dispatchers.IO + NonCancellable else Dispatchers.IO
                val id = withContext(dispatcher) { UpdateDownloads.findOrEnqueue(app, asset, start) }
                if (id == null) {
                    download = UpdateDownload.Available
                    return@launch
                }
                while (true) {
                    val state = withContext(Dispatchers.IO) { UpdateDownloads.read(app, id, asset) }
                    download = state
                    if (state !is UpdateDownload.Progress) break
                    delay(400)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: IOException) {
                download = UpdateDownload.Failed
            } catch (_: RuntimeException) {
                // The system downloads provider may be disabled or inaccessible.
                download = UpdateDownload.Failed
            }
        }
    }
}
