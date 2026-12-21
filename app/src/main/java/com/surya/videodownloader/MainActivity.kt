package com.surya.videodownloader

import android.Manifest
import android.app.Activity
import android.app.DownloadManager
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private val accent = Color.parseColor("#FE6081")

    private lateinit var urlInput: EditText
    private lateinit var fetchButton: Button
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var openButton: Button

    // Folder mode views
    private lateinit var folderPanel: LinearLayout
    private lateinit var folderTitle: TextView
    private lateinit var backButton: Button
    private lateinit var selectAll: CheckBox
    private lateinit var itemList: LinearLayout
    private lateinit var downloadSelected: Button

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var pendingAfterPermission: (() -> Unit)? = null

    /** One row per video in the current folder. */
    private class Row(val item: Resolver.Item, val check: CheckBox?, val status: TextView?) {
        var downloadId = -1L
    }

    private val rows = mutableListOf<Row>()
    private val folderStack = ArrayList<String>()
    private var currentFolder: Resolver.Folder? = null
    private var singleDownloadId = -1L
    private var polling = false
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        handleIncoming(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncoming(intent)
    }

    private fun handleIncoming(intent: Intent?) {
        val text = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        } ?: return
        val url = Resolver.extractUrl(text) ?: return
        urlInput.setText(url)
        start()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(32), dp(20), dp(20))
        }
        root.addView(TextView(this).apply {
            text = "Video Downloader"
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(accent)
        })
        root.addView(TextView(this).apply {
            text = "Tempel link video (…/d/…) atau link folder (…/f/…), lalu tekan Buka."
            textSize = 14f
            setPadding(0, dp(6), 0, dp(16))
        })
        urlInput = EditText(this).apply {
            hint = "https://<domain>/d/xxxx  atau  /f/xxxx"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        root.addView(urlInput, LinearLayout.LayoutParams(-1, -2))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val pasteButton = Button(this).apply {
            text = "Tempel"
            setOnClickListener { pasteFromClipboard() }
        }
        fetchButton = Button(this).apply {
            text = "Buka"
            setTextColor(Color.WHITE)
            setBackgroundColor(accent)
            setOnClickListener { start() }
        }
        row.addView(pasteButton, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        row.addView(fetchButton, LinearLayout.LayoutParams(0, -2, 2f))
        root.addView(row)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        root.addView(progressBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        statusText = TextView(this).apply {
            textSize = 14f
            setPadding(0, dp(8), 0, 0)
            setTextIsSelectable(true)
        }
        root.addView(statusText)

        // ----- folder panel -----
        folderPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(12), 0, 0)
        }
        backButton = Button(this).apply {
            text = "← Kembali ke folder sebelumnya"
            visibility = View.GONE
            setOnClickListener { goBack() }
        }
        folderPanel.addView(backButton, LinearLayout.LayoutParams(-1, -2))
        folderTitle = TextView(this).apply {
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(4))
        }
        folderPanel.addView(folderTitle)
        selectAll = CheckBox(this).apply {
            text = "Pilih semua"
            setOnCheckedChangeListener { _, checked ->
                rows.forEach { r -> r.check?.takeIf { it.isEnabled }?.isChecked = checked }
                updateSelectedCount()
            }
        }
        folderPanel.addView(selectAll)
        downloadSelected = Button(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(accent)
            setOnClickListener { downloadSelectedItems() }
        }
        folderPanel.addView(downloadSelected, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        itemList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        folderPanel.addView(itemList)
        root.addView(folderPanel, LinearLayout.LayoutParams(-1, -2))

        openButton = Button(this).apply {
            text = "Buka folder Download"
            visibility = View.GONE
            setOnClickListener {
                try {
                    startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
                } catch (e: Exception) {
                    toast("Tidak bisa membuka folder Download")
                }
            }
        }
        root.addView(openButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        return ScrollView(this).apply { addView(root) }
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        val url = text?.let { Resolver.extractUrl(it) }
        if (url == null) toast("Clipboard tidak berisi link") else urlInput.setText(url)
    }

    private fun start() {
        if (busy) {
            toast("Tunggu proses sebelumnya selesai")
            return
        }
        val url = Resolver.extractUrl(urlInput.text.toString().trim())
        if (url == null) {
            toast("Masukkan link yang valid")
            return
        }
        urlInput.setText(url)
        setBusy(true)
        openButton.visibility = View.GONE
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        statusText.text = "Membuka link…"
        executor.execute {
            // Decide by page structure; /f/ in the link is only a fallback hint.
            val kind = try {
                Resolver.detect(url)
            } catch (e: Exception) {
                if (Resolver.isFolderUrl(url)) Resolver.Kind.FOLDER else Resolver.Kind.VIDEO
            }
            main.post {
                setBusy(false)
                if (kind == Resolver.Kind.FOLDER) {
                    folderStack.clear()
                    openFolder(url)
                } else {
                    startSingle(url)
                }
            }
        }
    }

    // ---------------------------------------------------------------- single video

    private fun startSingle(url: String) {
        folderPanel.visibility = View.GONE
        setBusy(true)
        openButton.visibility = View.GONE
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        statusText.text = "Mencari link video…"
        executor.execute {
            try {
                val video = Resolver.resolve(url)
                main.post {
                    statusText.text = "Ditemukan: ${video.fileName}\nMemulai download…"
                    withStoragePermission({ failSingle("Izin penyimpanan ditolak.") }) {
                        try {
                            singleDownloadId = enqueue(video, null)
                            progressBar.isIndeterminate = false
                            progressBar.progress = 0
                            pollSingle(video.fileName)
                        } catch (e: Exception) {
                            failSingle("Gagal memulai download: ${e.message}")
                        }
                    }
                }
            } catch (e: Exception) {
                main.post { failSingle("Gagal: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private fun failSingle(msg: String) {
        setBusy(false)
        progressBar.visibility = View.GONE
        statusText.text = msg
    }

    private fun pollSingle(name: String) {
        val id = singleDownloadId
        if (id < 0) return
        val info = queryDownload(id)
        if (info == null) {
            failSingle("Download dibatalkan.")
            return
        }
        when (info.status) {
            DownloadManager.STATUS_SUCCESSFUL -> {
                setBusy(false)
                progressBar.progress = 100
                statusText.text = "Selesai ✓\nTersimpan di Download/$name"
                openButton.visibility = View.VISIBLE
                return
            }
            DownloadManager.STATUS_FAILED -> {
                failSingle("Download gagal (kode ${info.reason}).")
                return
            }
            else -> {
                if (info.total > 0) {
                    progressBar.progress = (info.done * 100 / info.total).toInt()
                    statusText.text = "Mengunduh $name\n${mb(info.done)} / ${mb(info.total)} MB"
                } else {
                    statusText.text = "Mengunduh $name\n${mb(info.done)} MB"
                }
            }
        }
        main.postDelayed({ pollSingle(name) }, 700)
    }

    // ---------------------------------------------------------------- folder mode

    private fun openFolder(url: String) {
        setBusy(true)
        openButton.visibility = View.GONE
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        statusText.text = "Membaca isi folder…"
        executor.execute {
            try {
                val folder = Resolver.listFolder(url)
                main.post {
                    setBusy(false)
                    progressBar.visibility = View.GONE
                    showFolder(folder)
                }
            } catch (e: Exception) {
                main.post {
                    setBusy(false)
                    progressBar.visibility = View.GONE
                    statusText.text = "Gagal membuka folder: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }
    }

    private fun goBack() {
        if (busy || folderStack.isEmpty()) return
        val prev = folderStack.removeAt(folderStack.size - 1)
        currentFolder = null
        openFolder(prev)
    }

    private fun showFolder(folder: Resolver.Folder) {
        currentFolder = folder
        rows.clear()
        itemList.removeAllViews()
        folderPanel.visibility = View.VISIBLE
        backButton.visibility = if (folderStack.isEmpty()) View.GONE else View.VISIBLE
        val videos = folder.items.count { !it.isFolder }
        val subs = folder.items.count { it.isFolder }
        folderTitle.text = "📂 ${folder.title}"
        statusText.text = buildString {
            append("$videos video")
            if (subs > 0) append(", $subs folder")
            append(". Centang yang mau di-download.")
        }
        selectAll.setOnCheckedChangeListener(null)
        selectAll.isChecked = false
        selectAll.setOnCheckedChangeListener { _, checked ->
            rows.forEach { r -> r.check?.takeIf { it.isEnabled }?.isChecked = checked }
            updateSelectedCount()
        }
        selectAll.visibility = if (videos > 0) View.VISIBLE else View.GONE

        for (item in folder.items.sortedBy { !it.isFolder }) {
            if (item.isFolder) {
                val b = Button(this).apply {
                    text = "📁 ${item.name}"
                    isAllCaps = false
                    setOnClickListener {
                        if (busy) return@setOnClickListener
                        folderStack.add(folder.url)
                        openFolder(item.url)
                    }
                }
                itemList.addView(b, LinearLayout.LayoutParams(-1, -2))
                rows += Row(item, null, null)
            } else {
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(2), 0, dp(6))
                }
                val cb = CheckBox(this).apply {
                    text = item.name
                    setOnCheckedChangeListener { _, _ -> updateSelectedCount() }
                }
                val st = TextView(this).apply {
                    textSize = 12f
                    setPadding(dp(32), 0, 0, 0)
                    visibility = View.GONE
                }
                box.addView(cb)
                box.addView(st)
                itemList.addView(box, LinearLayout.LayoutParams(-1, -2))
                rows += Row(item, cb, st)
            }
        }
        updateSelectedCount()
    }

    private fun updateSelectedCount() {
        val n = rows.count { it.check?.isChecked == true && it.check.isEnabled }
        downloadSelected.text = "Download yang dipilih ($n)"
        downloadSelected.isEnabled = n > 0 && !busy
    }

    private fun downloadSelectedItems() {
        val folder = currentFolder ?: return
        val chosen = rows.filter { it.check?.isChecked == true && it.check.isEnabled }
        if (chosen.isEmpty()) return
        withStoragePermission({ statusText.text = "Izin penyimpanan ditolak." }) {
            setBusy(true)
            chosen.forEach {
                it.check?.isEnabled = false
                it.status?.visibility = View.VISIBLE
                it.status?.text = "Menunggu…"
            }
            updateSelectedCount()
            statusText.text = "Menyiapkan ${chosen.size} video…"
            val subDir = Resolver.safeName(folder.title)
            executor.execute {
                for ((i, r) in chosen.withIndex()) {
                    main.post { r.status?.text = "Mencari link…" }
                    try {
                        val video = Resolver.resolve(r.item.url, nameHint = r.item.name)
                        main.post {
                            try {
                                r.downloadId = enqueue(video, subDir)
                                r.status?.text = "Antre download…"
                                ensurePolling()
                            } catch (e: Exception) {
                                r.status?.text = "Gagal: ${e.message}"
                                r.check?.isEnabled = true
                            }
                        }
                    } catch (e: Exception) {
                        main.post {
                            r.status?.text = "Gagal: ${e.message ?: e.javaClass.simpleName}"
                            r.check?.isEnabled = true
                        }
                    }
                    main.post { statusText.text = "Link siap: ${i + 1}/${chosen.size}. Download berjalan…" }
                }
                main.post {
                    setBusy(false)
                    updateSelectedCount()
                    ensurePolling()
                }
            }
        }
    }

    private fun ensurePolling() {
        if (polling) return
        polling = true
        main.post(::pollFolder)
    }

    private fun pollFolder() {
        var active = 0
        var finished = 0
        var failed = 0
        for (r in rows) {
            if (r.downloadId < 0) continue
            val info = queryDownload(r.downloadId)
            when {
                info == null -> {
                    r.status?.text = "Dibatalkan"; r.downloadId = -1; r.check?.isEnabled = true
                }
                info.status == DownloadManager.STATUS_SUCCESSFUL -> {
                    r.status?.text = "Selesai ✓ (${mb(info.total)} MB)"; finished++
                }
                info.status == DownloadManager.STATUS_FAILED -> {
                    r.status?.text = "Download gagal (kode ${info.reason})"; failed++
                    r.check?.isEnabled = true
                }
                else -> {
                    active++
                    r.status?.text = if (info.total > 0)
                        "Mengunduh ${info.done * 100 / info.total}% · ${mb(info.done)} / ${mb(info.total)} MB"
                    else "Mengunduh ${mb(info.done)} MB"
                }
            }
        }
        if (!busy) {
            statusText.text = if (active > 0) "Mengunduh: $active berjalan, $finished selesai" +
                    (if (failed > 0) ", $failed gagal" else "")
            else "Selesai: $finished berhasil" + (if (failed > 0) ", $failed gagal" else "") +
                    ". Tersimpan di Download/${currentFolder?.let { Resolver.safeName(it.title) } ?: ""}"
        }
        if (finished > 0) openButton.visibility = View.VISIBLE
        if (active > 0 || busy) {
            main.postDelayed(::pollFolder, 1000)
        } else {
            polling = false
        }
    }

    // ---------------------------------------------------------------- shared helpers

    private class DlInfo(val status: Int, val done: Long, val total: Long, val reason: Int)

    private fun queryDownload(id: Long): DlInfo? {
        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (!c.moveToFirst()) return null
            return DlInfo(
                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
            )
        }
        return null
    }

    private fun enqueue(video: Resolver.Video, subDir: String?): Long {
        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val path = if (subDir != null) "$subDir/${video.fileName}" else video.fileName
        val req = DownloadManager.Request(Uri.parse(video.url))
            .setTitle(video.fileName)
            .setDescription("Video Downloader")
            .setMimeType("video/mp4")
            .addRequestHeader("User-Agent", Resolver.USER_AGENT)
            .addRequestHeader("Referer", video.referer)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, path)
        return dm.enqueue(req)
    }

    private fun withStoragePermission(onDenied: () -> Unit, action: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingAfterPermission = action
            deniedAction = onDenied
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        } else {
            action()
        }
    }

    private var deniedAction: (() -> Unit)? = null

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val action = pendingAfterPermission
        val denied = deniedAction
        pendingAfterPermission = null
        deniedAction = null
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) action?.invoke() else denied?.invoke()
    }

    private fun setBusy(b: Boolean) {
        busy = b
        fetchButton.isEnabled = !b
        if (::downloadSelected.isInitialized) updateSelectedCount()
    }

    private fun mb(bytes: Long) = String.format("%.1f", bytes / 1048576.0)

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        singleDownloadId = -1L
        main.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        super.onDestroy()
    }
}
