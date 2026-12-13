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
) {
    val completed: Boolean get() = progress >= 0.9999f
}

/** Envuelve libtorrent (jlibtorrent). Una sola sesión para toda la app. */
object TorrentEngine {
    private val sm = SessionManager()
    private val lock = Any()
    // Estado propio: libtorrent solo avisa de torrents que cambian, así que
    // acumulamos por hash en vez de reemplazar la lista (así los pausados no desaparecen).
    private val byHash = LinkedHashMap<String, TorrentItem>()
    private val paused = mutableSetOf<String>()

    private val _items = MutableStateFlow<List<TorrentItem>>(emptyList())
    val items: StateFlow<List<TorrentItem>> = _items
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** Si es true: se limita la subida a ~0 y al llegar al 100% el torrent se pausa (deja de compartir). */
    @Volatile var noShare: Boolean = true
    @Volatile var saveDir: File = File("/")
    private lateinit var tmpDir: File

    private fun publish() { _items.value = byHash.values.sortedBy { it.name.lowercase() } }

    private val listener = object : AlertListener {
        override fun types() = intArrayOf(AlertType.STATE_UPDATE.swig(), AlertType.TORRENT_REMOVED.swig())
        override fun alert(a: Alert<*>) {
            synchronized(lock) {
                if (a is StateUpdateAlert) {
                    for (s in a.status()) {
                        val h = s.infoHash().toHex()
                        var isPaused = h in paused
                        if (noShare && !isPaused && s.progress() >= 0.9999f) {
                            handle(h)?.pause(); paused += h; isPaused = true   // terminó: no seguir compartiendo
                        }
                        byHash[h] = TorrentItem(
                            h, s.name(), s.progress(),
                            if (isPaused) 0 else s.downloadRate(), if (isPaused) 0 else s.uploadRate(),
                            s.numPeers(), s.state().name, isPaused
                        )
                    }
                    publish()
                } else if (a is TorrentRemovedAlert) {
                    val h = a.infoHash().toHex()
                    byHash.remove(h); paused.remove(h); publish()
                }
            }
        }
    }

    fun start(dir: File, tmp: File) {
        if (sm.isRunning) return
        saveDir = dir.also { it.mkdirs() }
        tmpDir = tmp
        sm.addListener(listener)
        sm.start()
        thread(isDaemon = true) { while (true) { if (sm.isRunning) sm.postTorrentUpdates(); Thread.sleep(1000) } }
    }

    /** Carpeta con el nombre de la descarga. Si el torrent tiene varios archivos,
     *  libtorrent ya crea <nombre>/ por sí mismo; si es un solo archivo, la creamos nosotros. */
    private fun startDownload(ti: TorrentInfo) {
        val target = if (ti.numFiles() > 1) saveDir
        else File(saveDir, folderName(ti.name())).also { it.mkdirs() }
        sm.download(ti, target)
    }

    private fun folderName(n: String): String =
        n.substringBeforeLast('.', n).replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "descarga" }

    fun addMagnet(uri: String) = thread {
        val data = sm.fetchMagnet(uri, 30, tmpDir)   // metadatos vía DHT/trackers
        if (data == null) { _error.value = "No se obtuvieron metadatos (¿sin peers?)"; return@thread }
        try { startDownload(TorrentInfo.bdecode(data)) } catch (e: Exception) { _error.value = e.message }
    }

    fun addFile(torrent: File) = thread {
        try { startDownload(TorrentInfo(torrent)) } catch (e: Exception) { _error.value = e.message }
    }

    private fun handle(hash: String) = sm.find(Sha1Hash(hash))

    fun pause(hash: String) {
        handle(hash)?.pause()
        synchronized(lock) {
            paused += hash
            byHash[hash]?.let { byHash[hash] = it.copy(paused = true, down = 0, up = 0) }
            publish()
        }
    }

    fun resume(hash: String) {
        handle(hash)?.resume()
        synchronized(lock) {
            paused -= hash
            byHash[hash]?.let { byHash[hash] = it.copy(paused = false) }
            publish()
        }
    }

    fun remove(hash: String, deleteFiles: Boolean) {
        handle(hash)?.let { if (deleteFiles) sm.remove(it, SessionHandle.DELETE_FILES) else sm.remove(it) }
        synchronized(lock) { byHash.remove(hash); paused.remove(hash); publish() }
    }

    fun setNoShare(v: Boolean) {
        noShare = v
        sm.uploadRateLimit(if (v) 1 else 0)   // 1 B/s ≈ nada; 0 = sin límite
    }

    fun setDownLimit(bytesPerSec: Int) { sm.downloadRateLimit(bytesPerSec) }
    fun setUpLimit(bytesPerSec: Int) { sm.uploadRateLimit(bytesPerSec) }
    fun clearError() { _error.value = null }
}
