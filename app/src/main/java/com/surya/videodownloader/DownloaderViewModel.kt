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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class DlState { WAITING, RESOLVING, QUEUED, RUNNING, DONE, FAILED }

/** Progress of one download, shared by the single-video card and the folder rows. */
class Transfer {
    var state by mutableStateOf(DlState.WAITING)
    var progress by mutableStateOf<Float?>(null) // null = belum tahu ukurannya
    var detail by mutableStateOf("")
    var downloadId by mutableLongStateOf(-1L)
    var totalBytes by mutableLongStateOf(0L)
    var doneBytes by mutableLongStateOf(0L)
    /** Lokasi file di folder aplikasi (untuk diputar setelah selesai). */
    var file: File? = null

    // Untuk antrean: halaman video, folder tujuan, link yang sudah ditemukan, dan jumlah percobaan ulang.
    internal var item: Resolver.Item? = null
    internal var subDir: String? = null
    internal var video: Resolver.Video? = null
    internal var attempts = 0
}

/** Satu kelompok unduhan (satu folder atau beberapa video pilihan) dengan ringkasan progresnya. */
class Batch(val title: String) {
    val transfers = mutableStateListOf<Transfer>()
    /** true selama isi folder / link video masih dicari. */
    var preparing by mutableStateOf(true)
    var total by mutableIntStateOf(0)
    var foldersRead by mutableIntStateOf(0)

    val done get() = transfers.count { it.state == DlState.DONE }
    val failed get() = transfers.count { it.state == DlState.FAILED }
    val running get() = transfers.count { it.state == DlState.RUNNING || it.state == DlState.QUEUED }
    val finished get() = !preparing && done + failed >= total

    /** 0..1: video selesai dihitung penuh, yang sedang berjalan dihitung sebagian. */
    val fraction: Float
        get() {
            if (total == 0) return 0f
            val partial = transfers.sumOf { t ->
                when (t.state) {
                    DlState.DONE, DlState.FAILED -> 1.0
                    DlState.RUNNING, DlState.QUEUED -> (t.progress ?: 0f).toDouble()
                    else -> 0.0
                }
            }
            return (partial / total).toFloat().coerceIn(0f, 1f)
        }
    val bytesDone get() = transfers.sumOf { if (it.state == DlState.DONE) it.totalBytes else it.doneBytes }
    val bytesTotal get() = transfers.sumOf { it.totalBytes }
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

/**
 * Mesin unduhan + status layar. Sengaja satu objek untuk seluruh proses (bukan ViewModel biasa),
 * supaya antrean tetap jalan walau layar dimatikan, aplikasi ditutup dengan tombol back,
 * atau Activity dibuat ulang. DownloadService menjaga prosesnya tetap hidup selama ada unduhan.
 */
class DownloaderViewModel private constructor(private val app: Application) {

    private val viewModelScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Suppress("UNCHECKED_CAST")
    private fun <T : Application> getApplication(): T = app as T

    /** true selama ada video yang antre, dicari link-nya, atau diunduh. */
    val hasActiveDownloads: Boolean
        get() = active.isNotEmpty() || waiting.isNotEmpty() || batches.any { it.preparing }

    companion object {
        @Volatile private var instance: DownloaderViewModel? = null

        fun get(app: Application): DownloaderViewModel =
            instance ?: synchronized(this) { instance ?: DownloaderViewModel(app).also { instance = it } }

        /** Unduhan bersamaan. Lebih sedikit = HP lebih adem dan link tidak sempat kedaluwarsa saat antre. */
        const val MAX_PARALLEL = 2
        const val MAX_RETRIES = 2
        const val RETRY_DELAY_MS = 10_000L
    }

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
    val batches = mutableStateListOf<Batch>()

    /** Link video dicari satu per satu (satu batch dalam satu waktu) supaya situs tidak dibanjiri permintaan. */
    private val resolveLock = Mutex()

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

    /** Video yang menunggu giliran (link-nya baru dicari saat gilirannya tiba, supaya tidak kedaluwarsa). */
    private val waiting = ArrayDeque<Transfer>()
    /** Video yang sedang dicari link-nya atau sedang diunduh DownloadManager. */
    private val active = ArrayList<Transfer>()

    /** Diatur MainActivity: saat layar mati / aplikasi di latar, progres dicek lebih jarang. */
    var uiVisible = true

    // ------------------------------------------------------------ bookmark

    private val bookmarkStore = BookmarkStore(app)
    val bookmarks = mutableStateListOf<Bookmark>().apply { addAll(bookmarkStore.load()) }

    fun isBookmarked(url: String) = bookmarks.any { it.url == url }

    private fun toggleBookmark(b: Bookmark) {
        val existing = bookmarks.firstOrNull { it.url == b.url }
        if (existing != null) {
            bookmarks.remove(existing)
            info("Bookmark dihapus")
        } else {
            bookmarks.add(0, b)
            info("Disimpan ke Bookmark")
        }
        bookmarkStore.save(bookmarks)
    }

    /** Bookmark untuk folder atau video yang sedang dibuka. */
    fun toggleCurrentBookmark() {
        folder?.let { f ->
            toggleBookmark(Bookmark(f.url, f.title, true, f.items.firstOrNull { it.thumb != null }?.thumb))
            return
        }
        single?.let { s -> toggleBookmark(Bookmark(s.pageUrl, s.video.fileName.substringBeforeLast('.'), false, s.video.thumb)) }
    }

    fun toggleItemBookmark(item: Resolver.Item) {
        toggleBookmark(Bookmark(item.url, item.name, item.isFolder, item.thumb))
    }

    fun removeBookmark(b: Bookmark) {
        bookmarks.remove(b)
        bookmarkStore.save(bookmarks)
    }

    fun openBookmark(b: Bookmark) {
        if (busy) return
        url = b.url
        start()
    }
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
        val t = Transfer()
        val item = Resolver.Item(s.fileName.substringBeforeLast('.'), s.pageUrl, false, s.video.thumb)
        // Link CDN punya token yang kedaluwarsa; kalau unduhan sebelumnya gagal, link dicari ulang.
        queueTransfer(t, item, null, video = if (current == null) s.video else null, first = true)
        s.transfer = t
        info("Mengunduh ke Koleksi: ${s.fileName}")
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
        if (t == null || t.state != DlState.DONE) return null
        t.file?.takeIf { it.exists() }?.let { return Uri.fromFile(it).toString() }
        if (t.downloadId < 0) return null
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
        if (chosen.isEmpty()) return
        val batch = Batch(f.title)
        batch.total = chosen.size
        chosen.forEach { row ->
            val t = Transfer()
            row.transfer = t
            row.selected = false
            batch.transfers.add(t)
        }
        batches.add(0, batch)
        info("Menyiapkan ${chosen.size} video dari ${f.title}…")
        val subDir = Resolver.safeName(f.title)
        chosen.forEachIndexed { i, row -> queueTransfer(batch.transfers[i], row.item, subDir) }
        batch.preparing = false
        ensurePolling()
    }

    /** Download semua video di folder yang sedang dibuka. */
    fun downloadAllInFolder() {
        rows.forEach { if (!it.item.isFolder && !it.locked && it.transfer?.state != DlState.DONE) it.selected = true }
        downloadSelected()
    }

    /** Download subfolder [item] penuh tanpa membukanya, disimpan di Koleksi/<folder ini>/<subfolder>/… */
    fun downloadSubfolder(item: Resolver.Item) {
        val parent = folder?.title?.let { Resolver.safeName(it) }
        downloadTree(item.url, item.name, parent)
    }

    /** Download folder yang sedang dibuka beserta SEMUA subfolder di dalamnya. */
    fun downloadCurrentTree() {
        val f = folder ?: return
        downloadTree(f.url, f.title, null)
    }

    /**
     * Membaca folder dan subfolder-subfoldernya (maks. 6 tingkat) satu per satu.
     * Video dari tiap folder langsung masuk antrean begitu folder itu selesai dibaca,
     * jadi unduhan sudah berjalan sementara folder lain masih dibaca.
     * Struktur folder ikut disimpan: Koleksi/Induk/Subfolder/video.mp4
     */
    private fun downloadTree(url: String, name: String, basePath: String?) {
        val batch = Batch(name)
        batches.add(0, batch)
        info("Membaca isi folder $name…")
        ensurePolling()
        viewModelScope.launch {
            resolveLock.withLock {
                val seen = HashSet<String>()
                var errors = 0

                suspend fun walk(folderUrl: String, path: String?, depth: Int) {
                    if (depth > 6 || !seen.add(folderUrl)) return
                    val f = try {
                        withContext(Dispatchers.IO) { Resolver.listFolder(folderUrl) }
                    } catch (e: Exception) {
                        errors++
                        return
                    }
                    batch.foldersRead++
                    val here = listOfNotNull(path, Resolver.safeName(f.title)).joinToString("/")
                    val videos = f.items.filter { !it.isFolder }
                    val transfers = videos.map { Transfer().also { t -> batch.transfers.add(t) } }
                    batch.total += videos.size
                    videos.forEachIndexed { i, v -> queueTransfer(transfers[i], v, here) }
                    f.items.filter { it.isFolder }.forEach { walk(it.url, here, depth + 1) }
                }

                walk(url, basePath, 0)
                batch.preparing = false
                when {
                    batch.total == 0 && errors > 0 -> error("Gagal membaca folder $name.")
                    batch.total == 0 -> info("Folder $name tidak berisi video.")
                    errors > 0 -> error("$name: ${batch.total} video masuk antrean, $errors folder gagal dibaca.")
                    else -> info("$name: ${batch.total} video dari ${batch.foldersRead} folder masuk antrean.")
                }
            }
            ensurePolling()
        }
    }

    /** Masukkan video ke antrean. Yang sudah ada di Koleksi langsung ditandai selesai. */
    private fun queueTransfer(
        t: Transfer,
        item: Resolver.Item,
        subDir: String?,
        video: Resolver.Video? = null,
        first: Boolean = false,
    ) {
        existing(Resolver.fileNameFor(item.name), subDir)?.let {
            markExisting(t, it)
            return
        }
        t.item = item
        t.subDir = subDir
        t.video = video
        t.state = DlState.WAITING
        t.detail = "Antre"
        if (first) waiting.addFirst(t) else waiting.addLast(t)
        ensurePolling()
    }

    /** Cari link video (dengan coba ulang) lalu serahkan ke DownloadManager. */
    private suspend fun startOne(t: Transfer) {
        val item = t.item ?: run { active.remove(t); return }
        t.state = DlState.RESOLVING
        t.detail = "Mencari link video…"
        var video = t.video
        t.video = null
        var tries = 0
        while (video == null) {
            try {
                video = withContext(Dispatchers.IO) { Resolver.resolve(item.url, nameHint = item.name) }
            } catch (e: Exception) {
                tries++
                if (tries > MAX_RETRIES) {
                    t.state = DlState.FAILED
                    t.detail = e.message ?: e.javaClass.simpleName
                    active.remove(t)
                    return
                }
                t.detail = "Gagal mencari link, coba lagi ($tries/$MAX_RETRIES)…"
                delay(RETRY_DELAY_MS * tries)
            }
        }
        val found: Resolver.Video = video ?: return
        existing(found.fileName, t.subDir)?.let {
            markExisting(t, it)
            active.remove(t)
            return
        }
        try {
            t.downloadId = enqueue(found, t.subDir)
        } catch (e: Exception) {
            t.state = DlState.FAILED
            t.detail = "Gagal memulai: ${e.message ?: e.javaClass.simpleName}"
            active.remove(t)
            return
        }
        val dir = t.subDir
        t.file = if (dir != null) File(File(storageDir, dir), found.fileName) else File(storageDir, found.fileName)
        t.state = DlState.QUEUED
        t.detail = "Menunggu giliran…"
        knownActivePaths += t.file!!.absolutePath
    }

    fun dismissBatch(batch: Batch) {
        batches.remove(batch)
    }

    // ------------------------------------------------------------ DownloadManager

    private fun existing(fileName: String, subDir: String?): File? {
        val f = if (subDir != null) File(File(storageDir, subDir), fileName) else File(storageDir, fileName)
        if (!f.isFile || f.length() <= 0) return null
        return f.takeIf { it.absolutePath !in knownActivePaths && it.absolutePath !in cachedDmPaths() }
    }

    /** File yang sedang diunduh oleh antrean ini (supaya tidak dianggap "sudah ada"). */
    private val knownActivePaths = HashSet<String>()
    private var dmPathsCache: Set<String> = emptySet()
    private var dmPathsAt = 0L

    /** activeDownloadPaths() menanyai DownloadManager; hasilnya disimpan sebentar supaya tidak dipanggil ratusan kali. */
    private fun cachedDmPaths(): Set<String> {
        val now = System.currentTimeMillis()
        if (now - dmPathsAt > 5_000) {
            dmPathsCache = activeDownloadPaths()
            dmPathsAt = now
        }
        return dmPathsCache
    }

    private fun markExisting(t: Transfer, f: File) {
        t.file = f
        t.totalBytes = f.length()
        t.doneBytes = f.length()
        t.progress = 1f
        t.state = DlState.DONE
        t.detail = "Sudah ada di Koleksi"
    }

    private fun enqueue(video: Resolver.Video, subDir: String?): Long {
        storageDir.mkdirs() // folder & .nomedia dibuat saat storageDir pertama dipakai
        if (subDir != null) File(storageDir, subDir).mkdirs() // DownloadManager tidak selalu membuat folder bertingkat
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

    /**
     * Satu putaran pengecekan untuk semua unduhan: perbarui progres (satu query untuk semua),
     * isi slot kosong dari antrean (maks. [MAX_PARALLEL] bersamaan), dan perbarui notifikasi.
     * Selama ada yang berjalan, DownloadService menjaga aplikasi tetap hidup walau layar mati.
     */
    private fun ensurePolling() {
        if (pollJob?.isActive == true) return
        val app = getApplication<Application>()
        DownloadService.start(app)
        pollJob = viewModelScope.launch {
            var lastNote: Pair<String, String>? = null
            while (true) {
                refreshActive()
                while (active.size < MAX_PARALLEL && waiting.isNotEmpty()) {
                    val t = waiting.removeFirst()
                    active.add(t)
                    viewModelScope.launch { startOne(t) }
                }
                val preparing = batches.any { it.preparing }
                if (active.isEmpty() && waiting.isEmpty() && !preparing) {
                    knownActivePaths.clear()
                    summarize()
                    DownloadService.finish(app, message ?: "Download selesai")
                    break
                }
                val note = notificationText()
                if (note != lastNote) {
                    DownloadService.update(app, note.first, note.second)
                    lastNote = note
                }
                delay(if (uiVisible) 1_500 else 4_000)
            }
        }
    }

    private fun notificationText(): Pair<String, String> {
        val all = buildList {
            single?.transfer?.let { add(it) }
            batches.forEach { addAll(it.transfers) }
        }
        val done = all.count { it.state == DlState.DONE }
        val failed = all.count { it.state == DlState.FAILED }
        val running = all.filter { it.state == DlState.RUNNING }
        val title = "$done / ${all.size} terdownload" + if (failed > 0) " · $failed gagal" else ""
        val text = when {
            running.isNotEmpty() -> running.joinToString(" · ") { (it.item?.name ?: "Video") + " " + it.detail }
            waiting.isNotEmpty() -> "${waiting.size} video antre"
            else -> "Menyiapkan…"
        }
        return title to text
    }

    /** Progres semua unduhan yang sedang di DownloadManager, dengan satu query. */
    private fun refreshActive() {
        val inDm = active.filter { it.downloadId >= 0 }
        if (inDm.isEmpty()) return
        val byId = inDm.associateBy { it.downloadId }
        val seen = HashSet<Long>()
        runCatching {
            dm.query(DownloadManager.Query().setFilterById(*byId.keys.toLongArray()))?.use { c ->
                val cId = c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                val cStatus = c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                val cDone = c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val cTotal = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val cReason = c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
                val cUri = c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
                while (c.moveToNext()) {
                    val id = c.getLong(cId)
                    val t = byId[id] ?: continue
                    seen += id
                    val done = c.getLong(cDone)
                    val total = c.getLong(cTotal)
                    if (total > 0) t.totalBytes = total
                    t.doneBytes = done
                    c.getString(cUri)?.let { u -> Uri.parse(u).path }?.let { p -> t.file = File(p) }
                    when (c.getInt(cStatus)) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            t.state = DlState.DONE
                            t.progress = 1f
                            t.detail = "${mb(t.totalBytes)} MB"
                            active.remove(t)
                        }
                        DownloadManager.STATUS_FAILED -> handleFailure(t, c.getInt(cReason))
                        DownloadManager.STATUS_PAUSED -> {
                            t.state = DlState.QUEUED
                            t.progress = if (total > 0) done.toFloat() / total else null
                            t.detail = when (c.getInt(cReason)) {
                                DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "Menunggu jaringan…"
                                DownloadManager.PAUSED_WAITING_TO_RETRY -> "Koneksi putus, mencoba lagi…"
                                DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "Menunggu WiFi…"
                                else -> "Dijeda"
                            }
                        }
                        else -> {
                            val running = c.getInt(cStatus) == DownloadManager.STATUS_RUNNING
                            t.state = if (running) DlState.RUNNING else DlState.QUEUED
                            t.progress = if (total > 0) done.toFloat() / total else null
                            t.detail = if (total > 0) "${mb(done)} / ${mb(total)} MB" else "${mb(done)} MB"
                        }
                    }
                }
            }
        }.onFailure { return }
        // Dihapus dari DownloadManager (mis. dibatalkan lewat notifikasi).
        inDm.filter { it.downloadId !in seen && it in active }.forEach {
            it.state = DlState.FAILED
            it.detail = "Dibatalkan"
            active.remove(it)
        }
    }

    /** Unduhan gagal: coba lagi dengan link baru (link CDN bisa kedaluwarsa), kecuali penyebabnya memori penuh. */
    private fun handleFailure(t: Transfer, reason: Int) {
        runCatching { dm.remove(t.downloadId) }
        t.file?.let { knownActivePaths -= it.absolutePath }
        active.remove(t)
        val text = failureText(reason)
        val retryable = t.item != null &&
            reason != DownloadManager.ERROR_INSUFFICIENT_SPACE &&
            reason != DownloadManager.ERROR_DEVICE_NOT_FOUND
        if (retryable && t.attempts < MAX_RETRIES) {
            t.attempts++
            t.downloadId = -1
            t.progress = null
            t.state = DlState.WAITING
            t.detail = "Gagal ($text), coba lagi ${t.attempts}/$MAX_RETRIES…"
            waiting.addFirst(t)
        } else {
            t.state = DlState.FAILED
            t.detail = text
        }
    }

    private fun failureText(reason: Int): String = when (reason) {
        in 400..599 -> "server menolak, kode $reason"
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "memori HP penuh"
        DownloadManager.ERROR_HTTP_DATA_ERROR -> "koneksi terputus"
        DownloadManager.ERROR_CANNOT_RESUME -> "tidak bisa dilanjutkan"
        DownloadManager.ERROR_FILE_ERROR -> "gagal menyimpan file"
        DownloadManager.ERROR_DEVICE_NOT_FOUND -> "penyimpanan tidak ditemukan"
        else -> "kode $reason"
    }

    private fun summarize() {
        val all = buildList {
            single?.transfer?.let { add(it) }
            batches.forEach { addAll(it.transfers) }
        }
        if (all.isEmpty()) return
        val ok = all.count { it.state == DlState.DONE }
        val bad = all.count { it.state == DlState.FAILED }
        if (bad > 0) error("Selesai: $ok berhasil, $bad gagal. Lihat di tab Koleksi.")
        else info("Selesai: $ok berhasil. Lihat di tab Koleksi.")
        refreshLibrary()
    }

    val anyFinished: Boolean
        get() = single?.transfer?.state == DlState.DONE || batches.any { it.done > 0 }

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
                            folder = if (parent == null || parent == storageDir) null
                            else parent.relativeTo(storageDir).path,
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

    // ------------------------------------------------------------ Koleksi per folder

    /** Folder Koleksi yang sedang dibuka ("" = paling atas), relatif ke storageDir. */
    var libPath by mutableStateOf("")
        private set

    /** Item terpilih: "v:<path file>" untuk video, "f:<path folder relatif>" untuk folder. */
    val libSelection = mutableStateListOf<String>()

    data class LibFolder(val path: String, val name: String, val count: Int, val size: Long)

    /** Subfolder langsung di [libPath], dengan jumlah & ukuran semua video di dalamnya. */
    val libFolders: List<LibFolder>
        get() {
            val prefix = if (libPath.isEmpty()) "" else "$libPath/"
            val map = LinkedHashMap<String, MutableList<LibraryItem>>()
            library.forEach { item ->
                val f = item.folder ?: return@forEach
                if (!f.startsWith(prefix) || f == libPath) return@forEach
                val name = f.removePrefix(prefix).substringBefore('/')
                map.getOrPut(name) { mutableListOf() }.add(item)
            }
            return map.entries
                .map { (name, items) -> LibFolder(prefix + name, name, items.size, items.sumOf { it.size }) }
                .sortedBy { it.name.lowercase() }
        }

    /** Video yang langsung berada di [libPath]. */
    val libVideos: List<LibraryItem>
        get() = library.filter { (it.folder ?: "") == libPath }

    fun openLibFolder(path: String) {
        libSelection.clear()
        libPath = path
    }

    /** Naik satu folder. Mengembalikan false kalau sudah di paling atas. */
    fun libUp(): Boolean {
        if (libPath.isEmpty()) return false
        libSelection.clear()
        libPath = libPath.substringBeforeLast('/', "")
        return true
    }

    fun toggleLibSelection(key: String) {
        if (key in libSelection) libSelection.remove(key) else libSelection.add(key)
    }

    fun selectAllInLibFolder() {
        val keys = libFolders.map { "f:" + it.path } + libVideos.map { "v:" + it.file.absolutePath }
        if (keys.all { it in libSelection }) libSelection.clear()
        else keys.forEach { if (it !in libSelection) libSelection.add(it) }
    }

    /** Ringkasan pilihan untuk dialog konfirmasi: (jumlah video, total ukuran). */
    val selectionSummary: Pair<Int, Long>
        get() {
            val files = selectedFiles()
            return files.size to files.sumOf { it.size }
        }

    private fun selectedFiles(): List<LibraryItem> {
        val folders = libSelection.filter { it.startsWith("f:") }.map { it.removePrefix("f:") }
        val videos = libSelection.filter { it.startsWith("v:") }.map { it.removePrefix("v:") }.toSet()
        return library.filter { item ->
            item.file.absolutePath in videos ||
                folders.any { f -> item.folder == f || item.folder?.startsWith("$f/") == true }
        }
    }

    fun deleteSelected() {
        val folders = libSelection.filter { it.startsWith("f:") }.map { File(storageDir, it.removePrefix("f:")) }
        val files = selectedFiles()
        libSelection.clear()
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                files.forEach { it.file.delete() }
                folders.forEach { it.deleteRecursively() }
                // Bersihkan folder yang jadi kosong.
                storageDir.walkBottomUp()
                    .filter { it.isDirectory && it != storageDir && it.listFiles()?.isEmpty() == true }
                    .forEach { it.delete() }
            }
            library.removeAll(files.toSet())
            // Kalau folder yang sedang dibuka sudah kosong, naik ke folder yang masih ada isinya.
            while (libPath.isNotEmpty() &&
                library.none { it.folder == libPath || it.folder?.startsWith("$libPath/") == true }
            ) {
                libPath = libPath.substringBeforeLast('/', "")
            }
        }
    }

    // ------------------------------------------------------------ Cek duplikat

    var dupScanning by mutableStateOf(false)
        private set
    var dupProgress by mutableStateOf(0f)
        private set
    /** null = belum/ tidak sedang menampilkan hasil cek duplikat. */
    var dupGroups by mutableStateOf<List<DuplicateChecker.Group>?>(null)
        private set

    fun checkDuplicates() {
        if (dupScanning) return
        val items = library.toList()
        if (items.size < 2) {
            dupGroups = emptyList()
            return
        }
        dupScanning = true
        dupProgress = 0f
        viewModelScope.launch {
            val groups = withContext(Dispatchers.Default) {
                DuplicateChecker.scan(items) { done, total -> dupProgress = done.toFloat() / total }
            }
            dupGroups = groups
            dupScanning = false
        }
    }

    fun closeDuplicates() {
        dupGroups = null
    }

    fun deleteDuplicate(info: DuplicateChecker.Info) {
        delete(info.item)
        dupGroups = dupGroups
            ?.map { g -> g.copy(members = g.members.filter { it !== info }) }
            ?.filter { it.members.size > 1 }
    }

    /** Simpan satu (yang terbesar = biasanya kualitas terbaik), hapus sisanya. */
    fun keepLargest(group: DuplicateChecker.Group) {
        group.members.sortedByDescending { it.item.size }.drop(1).forEach { delete(it.item) }
        dupGroups = dupGroups?.filter { it !== group }
    }

    fun playFile(item: LibraryItem, onReady: (PlayRequest) -> Unit) {
        onReady(PlayRequest(Uri.fromFile(item.file).toString(), null, item.file.nameWithoutExtension))
    }

    private fun mb(bytes: Long) = String.format("%.1f", bytes / 1048576.0)
}
