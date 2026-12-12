package dev.mitorrent

import com.frostwire.jlibtorrent.*
import com.frostwire.jlibtorrent.alerts.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import kotlin.concurrent.thread

data class TorrentItem(
    val hash: String, val name: String, val progress: Float,
    val down: Int, val up: Int, val peers: Int, val state: String, val paused: Boolean
)

/** Envuelve libtorrent (jlibtorrent). Una sola sesión para toda la app. */
object TorrentEngine {
    private val sm = SessionManager()
    private val _items = MutableStateFlow<List<TorrentItem>>(emptyList())
    val items: StateFlow<List<TorrentItem>> = _items
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private val paused = mutableSetOf<String>()
    lateinit var saveDir: File

    private val listener = object : AlertListener {
        override fun types() = intArrayOf(AlertType.STATE_UPDATE.swig(), AlertType.TORRENT_REMOVED.swig())
        override fun alert(a: Alert<*>) {
            if (a is StateUpdateAlert) {
                _items.value = a.status().map { s ->
                    val h = s.infoHash().toHex()
                    TorrentItem(h, s.name(), s.progress(), s.downloadRate(), s.uploadRate(),
                        s.numPeers(), s.state().name, h in paused)
                }.sortedBy { it.name }
            } else if (a is TorrentRemovedAlert) {
                val h = a.infoHash().toHex()
                _items.value = _items.value.filterNot { it.hash == h }
            }
        }
    }

    fun start(dir: File) {
        if (sm.isRunning) return
        saveDir = dir.also { it.mkdirs() }
        sm.addListener(listener)
        sm.start()
        // Pide actualizaciones de estado cada segundo
        thread(isDaemon = true) { while (true) { if (sm.isRunning) sm.postTorrentUpdates(); Thread.sleep(1000) } }
    }

    fun addMagnet(uri: String) = thread {
        val data = sm.fetchMagnet(uri, 30, saveDir)   // descarga metadatos vía DHT/trackers
        if (data == null) { _error.value = "No se obtuvieron metadatos (¿sin peers?)"; return@thread }
        sm.download(TorrentInfo.bdecode(data), saveDir)
    }

    fun addFile(torrent: File) = thread {
        try { sm.download(TorrentInfo(torrent), saveDir) } catch (e: Exception) { _error.value = e.message }
    }

    private fun handle(hash: String) = sm.find(Sha1Hash(hash))

    fun pause(hash: String) { handle(hash)?.pause(); paused += hash }
    fun resume(hash: String) { handle(hash)?.resume(); paused -= hash }
    fun remove(hash: String, deleteFiles: Boolean) {
        handle(hash)?.let { sm.remove(it, if (deleteFiles) SessionHandle.DELETE_FILES else SessionHandle.Options.empty()) }
        paused -= hash
    }
    fun setDownLimit(bytesPerSec: Int) { sm.downloadRateLimit(bytesPerSec) }
    fun setUpLimit(bytesPerSec: Int) { sm.uploadRateLimit(bytesPerSec) }
    fun clearError() { _error.value = null }
}
