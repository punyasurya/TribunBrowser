package com.surya.videodownloader

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class DlState { WAITING, RESOLVING, QUEUED, RUNNING, DONE, FAILED }

/** Progress of one download, shared by the single-video card and the folder rows. */
class Transfer {
    var state by mutableStateOf(DlState.WAITING)
    var progress by mutableStateOf<Float?>(null) // null = belum tahu ukurannya
    var detail by mutableStateOf("")
    var downloadId by mutableLongStateOf(-1L)
}

class SingleVideo(val video: Resolver.Video, val pageUrl: String) {
    val fileName: String get() = video.fileName
    var transfer by mutableStateOf<Transfer?>(null)
}

class FolderRow(val item: Resolver.Item) {
    var selected by mutableStateOf(false)
    var preparing by mutableStateOf(false)
    var transfer by mutableStateOf<Transfer?>(null)
    val locked: Boolean
        get() = transfer?.state.let { it != null && it != DlState.FAILED && it != DlState.DONE }
}

/** Video yang sudah diunduh ke folder khusus aplikasi. */
data class LibraryItem(val file: File, val folder: String?, val size: Long, val modified: Long)

class DownloaderViewModel(app: Application) : AndroidViewModel(app) {

    /**
     * Unduhan disimpan di folder khusus aplikasi (Android/data/<paket>/files/Movies).
     * Galeri dan aplikasi file lain tidak bisa melihatnya; hanya bisa dibuka dari aplikasi ini.
     * Catatan: folder ini ikut terhapus kalau aplikasi di-uninstall.
     */
    val storageDir: File by lazy {
        val dir = app.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(app.filesDir, "Movies")
        dir.mkdirs()
        runCatching { File(dir, ".nomedia").createNewFile() }
        dir
    }

    val library = mutableStateListOf<LibraryItem>()

    var url by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var isError by mutableStateOf(false)
        private set

    var single by mutableStateOf<SingleVideo?>(null)
        private set
    var folder by mutableStateOf<Resolver.Folder?>(null)
        private set
    val rows = mutableStateListOf<FolderRow>()

    private val folderStack = ArrayList<String>()
    var backDepth by mutableIntStateOf(0)
        private set

    private var pollJob: Job? = null
    private val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    private fun info(text: String) {
        message = text; isError = false
    }

    private fun error(text: String) {
        message = text; isError = true
    }

    fun onShared(text: String) {
        val link = Resolver.extractUrl(text) ?: return
        url = link
        start()
    }

    fun paste(text: String?) {
        val link = text?.let { Resolver.extractUrl(it) }
        if (link == null) error("Clipboard tidak berisi link") else url = link
    }

    fun start() {
        if (busy) return
        val link = Resolver.extractUrl(url.trim())
        if (link == null) {
            error("Masukkan link yang valid")
            return
        }
        url = link
        single = null
        folder = null
        rows.clear()
        folderStack.clear()
        backDepth = 0
        busy = true
        info("Membuka link…")
        viewModelScope.launch {
            // Ditentukan dari isi halaman; /f/ di link hanya cadangan.
            val kind = withContext(Dispatchers.IO) {
                runCatching { Resolver.detect(link) }.getOrElse {
                    if (Resolver.isFolderUrl(link)) Resolver.Kind.FOLDER else Resolver.Kind.VIDEO
                }
            }
            busy = false
            if (kind == Resolver.Kind.FOLDER) openFolder(link) else startSingle(link)
        }
    }

    // ------------------------------------------------------------ satu video

    private fun startSingle(link: String) {
        busy = true
        info("Mencari link video…")
        viewModelScope.launch {
            try {
                val video = withContext(Dispatchers.IO) { Resolver.resolve(link) }
                single = SingleVideo(video, link)
                info("Video ditemukan. Tonton langsung atau download.")
            } catch (e: Exception) {
                error("Gagal: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                busy = false
            }
        }
    }

    fun downloadSingle() {
        val s = single ?: return
        val current = s.transfer
        if (current != null && current.state != DlState.FAILED) return
        viewModelScope.launch {
            try {
                // Link CDN punya token yang kedaluwarsa; ambil ulang kalau unduhan sebelumnya gagal.
                val video = if (current == null) s.video
                else withContext(Dispatchers.IO) { Resolver.resolve(s.pageUrl, nameHint = s.fileName) }
                val t = Transfer()
                t.downloadId = enqueue(video, null)
                t.state = DlState.QUEUED
                s.transfer = t
                info("Mengunduh ke Koleksi: ${video.fileName}")
                ensurePolling()
            } catch (e: Exception) {
                error("Gagal memulai download: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun playSingle(onReady: (PlayRequest) -> Unit) {
        val s = single ?: return
        localUri(s.transfer)?.let {
            onReady(PlayRequest(it, null, s.fileName))
            return
        }
        onReady(PlayRequest(s.video.url, s.video.referer, s.fileName))
    }

    // ------------------------------------------------------------ pemutar

    fun play(row: FolderRow, onReady: (PlayRequest) -> Unit) {
        localUri(row.transfer)?.let {
            onReady(PlayRequest(it, null, row.item.name))
            return
        }
        if (row.preparing) return
        row.preparing = true
        viewModelScope.launch {
            try {
                val v = withContext(Dispatchers.IO) { Resolver.resolve(row.item.url, nameHint = row.item.name) }
                onReady(PlayRequest(v.url, v.referer, row.item.name))
            } catch (e: Exception) {
                error("Gagal memutar: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                row.preparing = false
            }
        }
    }

    /** Uri file yang sudah selesai diunduh, supaya diputar dari HP tanpa internet. */
    private fun localUri(t: Transfer?): String? {
        if (t == null || t.state != DlState.DONE || t.downloadId < 0) return null
        return runCatching { dm.getUriForDownloadedFile(t.downloadId)?.toString() }.getOrNull()
    }

    // ------------------------------------------------------------ folder

    fun openSubfolder(item: Resolver.Item) {
        if (busy) return
        folder?.let { folderStack.add(it.url) }
        backDepth = folderStack.size
        openFolder(item.url)
    }

    fun goBack() {
        if (busy || folderStack.isEmpty()) return
        val prev = folderStack.removeAt(folderStack.lastIndex)
        backDepth = folderStack.size
        openFolder(prev)
    }

    private fun openFolder(link: String) {
        busy = true
        info("Membaca isi folder…")
        viewModelScope.launch {
            try {
                val f = withContext(Dispatchers.IO) { Resolver.listFolder(link) }
                folder = f
                rows.clear()
                rows.addAll(f.items.sortedBy { !it.isFolder }.map { FolderRow(it) })
                val videos = f.items.count { !it.isFolder }
                val subs = f.items.count { it.isFolder }
                info(buildString {
                    append("$videos video")
                    if (subs > 0) append(" · $subs folder")
                    append(". Pilih yang mau di-download.")
                })
            } catch (e: Exception) {
                error("Gagal membuka folder: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                busy = false
            }
        }
    }

    fun toggle(row: FolderRow) {
        if (!row.item.isFolder && !row.locked) row.selected = !row.selected
    }

    fun selectAll(checked: Boolean) {
        rows.forEach { if (!it.item.isFolder && !it.locked) it.selected = checked }
    }

    fun downloadSelected() {
        val f = folder ?: return
        val chosen = rows.filter { !it.item.isFolder && it.selected && !it.locked }
        if (chosen.isEmpty() || busy) return
        busy = true
        chosen.forEach { it.transfer = Transfer() }
        info("Menyiapkan ${chosen.size} video…")
        val subDir = Resolver.safeName(f.title)
        viewModelScope.launch {
            chosen.forEachIndexed { i, row ->
                val t = row.transfer ?: return@forEachIndexed
                t.state = DlState.RESOLVING
                try {
                    val video = withContext(Dispatchers.IO) { Resolver.resolve(row.item.url, nameHint = row.item.name) }
                    t.downloadId = enqueue(video, subDir)
                    t.state = DlState.QUEUED
                    ensurePolling()
                } catch (e: Exception) {
                    t.state = DlState.FAILED
                    t.detail = e.message ?: e.javaClass.simpleName
                }
                row.selected = false
                info("Link siap ${i + 1}/${chosen.size}. Download berjalan…")
            }
            busy = false
            ensurePolling()
        }
    }

    // ------------------------------------------------------------ DownloadManager

    private fun enqueue(video: Resolver.Video, subDir: String?): Long {
        storageDir.mkdirs() // folder & .nomedia dibuat saat storageDir pertama dipakai
        val path = if (subDir != null) "$subDir/${video.fileName}" else video.fileName
        @Suppress("DEPRECATION")
        val req = DownloadManager.Request(Uri.parse(video.url))
            .setTitle(video.fileName)
            .setDescription("Video Downloader")
            .setMimeType("video/mp4")
            .addRequestHeader("User-Agent", Resolver.USER_AGENT)
            .addRequestHeader("Referer", video.referer)
            // Notifikasi hanya selama mengunduh; tidak ada notifikasi "selesai" yang bisa membuka file.
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setVisibleInDownloadsUi(false)
            .setDestinationInExternalFilesDir(getApplication(), Environment.DIRECTORY_MOVIES, path)
        return dm.enqueue(req)
    }

    private fun ensurePolling() {
        if (pollJob?.isActive == true) return
        pollJob = viewModelScope.launch {
            while (true) {
                var active = 0
                single?.transfer?.let { if (update(it)) active++ }
                rows.forEach { r -> r.transfer?.let { if (update(it)) active++ } }
                if (active == 0 && !busy) {
                    summarize()
                    break
                }
                delay(800)
            }
        }
    }

    /** Refreshes one transfer from DownloadManager. Returns true while it is still running. */
    private fun update(t: Transfer): Boolean {
        if (t.downloadId < 0) return t.state == DlState.RESOLVING || t.state == DlState.WAITING
        if (t.state == DlState.DONE || t.state == DlState.FAILED) return false
        val c = dm.query(DownloadManager.Query().setFilterById(t.downloadId)) ?: return false
        c.use {
            if (!it.moveToFirst()) {
                t.state = DlState.FAILED
                t.detail = "Dibatalkan"
                return false
            }
            val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            return when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    t.state = DlState.DONE
                    t.progress = 1f
                    t.detail = "${mb(total)} MB"
                    false
                }
                DownloadManager.STATUS_FAILED -> {
                    t.state = DlState.FAILED
                    t.detail = "Kode $reason"
                    false
                }
                else -> {
                    t.state = if (status == DownloadManager.STATUS_RUNNING) DlState.RUNNING else DlState.QUEUED
                    t.progress = if (total > 0) done.toFloat() / total else null
                    t.detail = if (total > 0) "${mb(done)} / ${mb(total)} MB" else "${mb(done)} MB"
                    true
                }
            }
        }
    }

    private fun summarize() {
        val all = buildList {
            single?.transfer?.let { add(it) }
            rows.forEach { r -> r.transfer?.let { add(it) } }
        }
        if (all.isEmpty()) return
        val ok = all.count { it.state == DlState.DONE }
        val bad = all.count { it.state == DlState.FAILED }
        if (bad > 0) error("Selesai: $ok berhasil, $bad gagal. Lihat di tab Koleksi.")
        else info("Selesai: $ok berhasil. Lihat di tab Koleksi.")
        refreshLibrary()
    }

    val anyFinished: Boolean
        get() = single?.transfer?.state == DlState.DONE || rows.any { it.transfer?.state == DlState.DONE }

    // ------------------------------------------------------------ Koleksi

    fun refreshLibrary() {
        viewModelScope.launch {
            val items = withContext(Dispatchers.IO) {
                val busyPaths = activeDownloadPaths()
                storageDir.walkTopDown()
                    .filter { it.isFile && !it.name.startsWith(".") && it.length() > 0 }
                    .filter { it.absolutePath !in busyPaths }
                    .map { f ->
                        val parent = f.parentFile
                        LibraryItem(
                            file = f,
                            folder = if (parent == null || parent == storageDir) null else parent.name,
                            size = f.length(),
                            modified = f.lastModified(),
                        )
                    }
                    .sortedWith(compareBy<LibraryItem>({ it.folder ?: "" }, { it.file.name.lowercase() }))
                    .toList()
            }
            library.clear()
            library.addAll(items)
        }
    }

    /** File yang masih diunduh, supaya belum tampil di Koleksi. */
    private fun activeDownloadPaths(): Set<String> {
        val out = HashSet<String>()
        val q = DownloadManager.Query().setFilterByStatus(
            DownloadManager.STATUS_RUNNING or DownloadManager.STATUS_PENDING or DownloadManager.STATUS_PAUSED
        )
        runCatching {
            dm.query(q)?.use { c ->
                val col = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
                while (c.moveToNext()) {
                    if (col >= 0) c.getString(col)?.let { Uri.parse(it).path }?.let { out += it }
                }
            }
        }
        return out
    }

    fun delete(item: LibraryItem) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                item.file.delete()
                val parent = item.file.parentFile
                if (parent != null && parent != storageDir && parent.listFiles()?.isEmpty() == true) parent.delete()
            }
            library.remove(item)
        }
    }

    fun playFile(item: LibraryItem, onReady: (PlayRequest) -> Unit) {
        onReady(PlayRequest(Uri.fromFile(item.file).toString(), null, item.file.nameWithoutExtension))
    }

    private fun mb(bytes: Long) = String.format("%.1f", bytes / 1048576.0)
}
