package com.surya.videodownloader

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FindReplace
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.TextButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private enum class Tab { DOWNLOAD, LIBRARY, BOOKMARKS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloaderScreen(vm: DownloaderViewModel, onPlay: (PlayRequest) -> Unit) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var tab by rememberSaveable { mutableStateOf(Tab.DOWNLOAD) }
    val folder = vm.folder
    val selectedCount = vm.rows.count { !it.item.isFolder && it.selected && !it.locked }
    val openLibrary = { tab = Tab.LIBRARY }

    LaunchedEffect(tab) { if (tab == Tab.LIBRARY) vm.refreshLibrary() }

    val selecting = tab == Tab.LIBRARY && vm.dupGroups == null && vm.libSelection.isNotEmpty()
    var confirmDelete by remember { mutableStateOf(false) }

    BackHandler(enabled = tab == Tab.BOOKMARKS) { tab = Tab.DOWNLOAD }
    BackHandler(enabled = tab == Tab.LIBRARY) {
        when {
            vm.dupGroups != null -> vm.closeDuplicates()
            vm.libSelection.isNotEmpty() -> vm.libSelection.clear()
            !vm.libUp() -> tab = Tab.DOWNLOAD
        }
    }
    BackHandler(enabled = tab == Tab.DOWNLOAD && vm.backDepth > 0 && !vm.busy) { vm.goBack() }

    if (confirmDelete) {
        val (count, size) = vm.selectionSummary
        val folders = vm.libSelection.count { it.startsWith("f:") }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            icon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
            title = { Text("Hapus ${vm.libSelection.size} item?") },
            text = {
                Text(
                    buildString {
                        append("$count video (${mbText(size)})")
                        if (folders > 0) append(", termasuk $folders folder beserta isinya,")
                        append(" akan dihapus dari HP. Ini tidak bisa dibatalkan.")
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteSelected()
                    confirmDelete = false
                }) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Batal") } },
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = {
                    Text(
                        text = when {
                            tab == Tab.LIBRARY && vm.dupGroups != null -> "Cek duplikat"
                            selecting -> "${vm.libSelection.size} dipilih"
                            tab == Tab.LIBRARY && vm.libPath.isNotEmpty() -> vm.libPath.substringAfterLast('/')
                            tab == Tab.LIBRARY -> "Koleksi"
                            tab == Tab.BOOKMARKS -> "Bookmark"
                            folder != null -> folder.title
                            else -> "Video Downloader"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    if (selecting) {
                        IconButton(onClick = { vm.selectAllInLibFolder() }) {
                            Icon(Icons.Outlined.SelectAll, contentDescription = "Pilih semua")
                        }
                        IconButton(onClick = { confirmDelete = true }) {
                            Icon(Icons.Outlined.Delete, contentDescription = "Hapus yang dipilih")
                        }
                    } else if (tab == Tab.DOWNLOAD && (folder != null || vm.single != null)) {
                        val pageUrl = folder?.url ?: vm.single?.pageUrl
                        val saved = pageUrl != null && vm.isBookmarked(pageUrl)
                        IconButton(onClick = { vm.toggleCurrentBookmark() }) {
                            Icon(
                                if (saved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = if (saved) "Hapus bookmark" else "Bookmark",
                            )
                        }
                    } else if (tab == Tab.LIBRARY && vm.dupGroups == null) {
                        IconButton(
                            onClick = { vm.checkDuplicates() },
                            enabled = !vm.dupScanning && vm.library.size >= 2,
                        ) {
                            Icon(Icons.Outlined.FindReplace, contentDescription = "Cek duplikat")
                        }
                    }
                },
                navigationIcon = {
                    if (selecting) {
                        IconButton(onClick = { vm.libSelection.clear() }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Batal pilih")
                        }
                    } else if (tab == Tab.LIBRARY && vm.dupGroups == null && vm.libPath.isNotEmpty()) {
                        IconButton(onClick = { vm.libUp() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Folder sebelumnya")
                        }
                    }
                    if (tab == Tab.LIBRARY && vm.dupGroups != null) {
                        IconButton(onClick = { vm.closeDuplicates() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Kembali ke Koleksi")
                        }
                    }
                    if (tab == Tab.DOWNLOAD && vm.backDepth > 0) {
                        IconButton(onClick = { vm.goBack() }, enabled = !vm.busy) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Kembali")
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == Tab.DOWNLOAD,
                    onClick = { tab = Tab.DOWNLOAD },
                    icon = { Icon(Icons.Outlined.Download, contentDescription = null) },
                    label = { Text("Unduh") },
                )
                NavigationBarItem(
                    selected = tab == Tab.BOOKMARKS,
                    onClick = { tab = Tab.BOOKMARKS },
                    icon = { Icon(Icons.Outlined.BookmarkBorder, contentDescription = null) },
                    label = { Text("Bookmark") },
                )
                NavigationBarItem(
                    selected = tab == Tab.LIBRARY,
                    onClick = { tab = Tab.LIBRARY },
                    icon = { Icon(Icons.Outlined.VideoLibrary, contentDescription = null) },
                    label = { Text("Koleksi") },
                )
            }
        },
        floatingActionButton = {
            AnimatedVisibility(visible = tab == Tab.DOWNLOAD && folder != null && selectedCount > 0) {
                ExtendedFloatingActionButton(
                    onClick = { vm.downloadSelected() },
                    icon = { Icon(Icons.Outlined.Download, contentDescription = null) },
                    text = { Text("Download ($selectedCount)") },
                    expanded = !vm.busy,
                )
            }
        },
    ) { padding ->
        val contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 96.dp,
        )
        if (tab == Tab.BOOKMARKS) {
            BookmarkList(vm, contentPadding, onOpen = { b ->
                vm.openBookmark(b)
                tab = Tab.DOWNLOAD
            })
        } else if (tab == Tab.LIBRARY) {
            val groups = vm.dupGroups
            if (groups != null) DuplicateList(vm, groups, contentPadding, onPlay)
            else LibraryList(vm, contentPadding, onPlay)
        } else LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "input") { InputCard(vm) }

            item(key = "status") { StatusCard(vm) }

            items(vm.batches, key = { "batch-" + System.identityHashCode(it) }) { b ->
                BatchCard(b, onDismiss = { vm.dismissBatch(b) }, onOpenLibrary = openLibrary)
            }

            vm.single?.let { s ->
                item(key = "single") {
                    SingleCard(
                        s = s,
                        onPlay = { vm.playSingle(onPlay) },
                        onDownload = { vm.downloadSingle() },
                        onOpenLibrary = openLibrary,
                    )
                }
            }

            if (folder != null) {
                val videos = vm.rows.filter { !it.item.isFolder }
                val selectable = videos.filter { !it.locked }
                item(key = "folder-header") {
                    FolderHeader(
                        title = folder.title,
                        videoCount = videos.size,
                        folderCount = vm.rows.size - videos.size,
                        allSelected = selectable.isNotEmpty() && selectable.all { it.selected },
                        canSelect = selectable.isNotEmpty() && !vm.busy,
                        onSelectAll = { vm.selectAll(it) },
                        downloadable = selectable.count { it.transfer?.state != DlState.DONE },
                        onDownloadAll = { vm.downloadAllInFolder() },
                        onDownloadTree = { vm.downloadCurrentTree() },
                    )
                }
                items(vm.rows, key = { it.item.url }) { row ->
                    if (row.item.isFolder) {
                        SubfolderRow(
                            row = row,
                            enabled = !vm.busy,
                            onOpen = { vm.openSubfolder(row.item) },
                            onDownload = { vm.downloadSubfolder(row.item) },
                            bookmarked = vm.isBookmarked(row.item.url),
                            onBookmark = { vm.toggleItemBookmark(row.item) },
                        )
                    } else {
                        VideoRow(
                            row = row,
                            referer = folder.url,
                            onToggle = { vm.toggle(row) },
                            onPlay = { vm.play(row, onPlay) },
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Bookmark

@Composable
private fun BookmarkList(vm: DownloaderViewModel, contentPadding: PaddingValues, onOpen: (Bookmark) -> Unit) {
    if (vm.bookmarks.isEmpty()) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                Icons.Outlined.BookmarkBorder,
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Text("Belum ada bookmark", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Buka folder atau video, lalu ketuk ikon bookmark di kanan atas.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(vm.bookmarks, key = { "bm-" + it.url }) { b ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.clickable { onOpen(b) },
            ) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .width(96.dp)
                            .aspectRatio(16f / 9f)
                            .clip(MaterialTheme.shapes.medium),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (b.thumb != null) Thumbnail(b.thumb, b.url, Modifier.fillMaxSize())
                        else Box(
                            Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                        )
                        Icon(
                            if (b.isFolder) Icons.Outlined.Folder else Icons.Outlined.Movie,
                            contentDescription = null,
                            tint = if (b.thumb != null) androidx.compose.ui.graphics.Color.White
                            else MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(b.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            (if (b.isFolder) "Folder · " else "Video · ") + (android.net.Uri.parse(b.url).host ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    IconButton(onClick = { vm.removeBookmark(b) }) {
                        Icon(Icons.Filled.Bookmark, contentDescription = "Hapus bookmark", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Koleksi

@Composable
private fun LibraryList(vm: DownloaderViewModel, contentPadding: PaddingValues, onPlay: (PlayRequest) -> Unit) {
    val folders = vm.libFolders
    val videos = vm.libVideos
    val selecting = vm.libSelection.isNotEmpty()

    if (vm.library.isEmpty() && !vm.dupScanning) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                Icons.Outlined.VideoLibrary,
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Text("Belum ada video", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Video yang kamu unduh akan muncul di sini. Video ini tidak tampil di Galeri.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (vm.dupScanning) {
            item(key = "dup-scan") {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "Memeriksa duplikat… ${(vm.dupProgress * 100).toInt()}%",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { vm.dupProgress }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        item(key = "lib-info") {
            Text(
                buildString {
                    if (vm.libPath.isEmpty()) {
                        append("${vm.library.size} video · ${mbText(vm.library.sumOf { it.size })}")
                    } else {
                        append("Koleksi / ${vm.libPath.replace("/", " / ")}")
                    }
                    if (!selecting) append(" · tekan lama untuk memilih")
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (folders.isEmpty() && videos.isEmpty()) {
            item(key = "lib-empty") {
                Text(
                    "Folder ini kosong.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            }
        }
        items(folders, key = { "lf-" + it.path }) { f ->
            val key = "f:" + f.path
            LibraryFolderRow(
                folder = f,
                selecting = selecting,
                selected = key in vm.libSelection,
                onClick = { if (selecting) vm.toggleLibSelection(key) else vm.openLibFolder(f.path) },
                onLongClick = { vm.toggleLibSelection(key) },
            )
        }
        items(videos, key = { "lv-" + it.file.absolutePath }) { item ->
            val key = "v:" + item.file.absolutePath
            LibraryRow(
                item = item,
                selecting = selecting,
                selected = key in vm.libSelection,
                onClick = { if (selecting) vm.toggleLibSelection(key) else vm.playFile(item, onPlay) },
                onLongClick = { vm.toggleLibSelection(key) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryFolderRow(
    folder: DownloaderViewModel.LibFolder,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val container = if (selected) MaterialTheme.colorScheme.secondaryContainer
    else MaterialTheme.colorScheme.surfaceContainer
    Card(
        colors = CardDefaults.cardColors(containerColor = container),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(folder.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "${folder.count} video · ${mbText(folder.size)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (selecting) {
                Checkbox(checked = selected, onCheckedChange = { onClick() })
            } else {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryRow(
    item: LibraryItem,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val container = if (selected) MaterialTheme.colorScheme.secondaryContainer
    else MaterialTheme.colorScheme.surfaceContainer
    Card(
        colors = CardDefaults.cardColors(containerColor = container),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(128.dp)
                    .aspectRatio(16f / 9f)
                    .clip(MaterialTheme.shapes.medium),
                contentAlignment = Alignment.Center,
            ) {
                LocalThumbnail(item.file, Modifier.fillMaxSize())
                if (!selecting) PlayBadge(size = 36)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    item.file.nameWithoutExtension,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    mbText(item.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (selecting) {
                Checkbox(checked = selected, onCheckedChange = { onClick() })
            }
        }
    }
}

// ---------------------------------------------------------------- Cek duplikat

@Composable
private fun DuplicateList(
    vm: DownloaderViewModel,
    groups: List<DuplicateChecker.Group>,
    contentPadding: PaddingValues,
    onPlay: (PlayRequest) -> Unit,
) {
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    if (groups.isEmpty()) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                Icons.Outlined.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(16.dp))
            Text("Tidak ada duplikat", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Tidak ditemukan video yang sama atau mirip di Koleksi.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "dup-info") {
            Text(
                "${groups.size} kelompok kemungkinan duplikat · bisa hemat ${mbText(groups.sumOf { it.savable })}. " +
                    "Dicek dari isi file, gambar di 3 titik video, durasi, ukuran, dan nama.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(groups, key = { g -> g.members.joinToString("|") { it.item.file.absolutePath } }) { g ->
            DuplicateGroupCard(
                group = g,
                onPlay = { info -> vm.playFile(info.item, onPlay) },
                onDelete = { info ->
                    confirm = "Hapus \"${info.item.file.name}\"?" to { vm.deleteDuplicate(info) }
                },
                onKeepLargest = {
                    confirm = "Simpan yang terbesar dan hapus ${g.members.size - 1} video lainnya?" to { vm.keepLargest(g) }
                },
            )
        }
    }

    confirm?.let { (question, action) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            icon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
            title = { Text("Hapus duplikat?") },
            text = { Text("$question Ini tidak bisa dibatalkan.") },
            confirmButton = {
                TextButton(onClick = {
                    action()
                    confirm = null
                }) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Batal") } },
        )
    }
}

@Composable
private fun DuplicateGroupCard(
    group: DuplicateChecker.Group,
    onPlay: (DuplicateChecker.Info) -> Unit,
    onDelete: (DuplicateChecker.Info) -> Unit,
    onKeepLargest: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val (chipBg, chipFg) = when (group.reason) {
        DuplicateChecker.Reason.IDENTICAL -> colors.errorContainer to colors.onErrorContainer
        DuplicateChecker.Reason.VISUAL -> colors.tertiaryContainer to colors.onTertiaryContainer
        DuplicateChecker.Reason.NAME -> colors.secondaryContainer to colors.onSecondaryContainer
    }
    ElevatedCard(shape = MaterialTheme.shapes.extraLarge) {
        Column(Modifier.padding(12.dp)) {
            Box(
                Modifier
                    .clip(MaterialTheme.shapes.small)
                    .background(chipBg)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(group.reason.label, style = MaterialTheme.typography.labelMedium, color = chipFg)
            }
            Spacer(Modifier.height(8.dp))
            group.members.forEach { info ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                ) {
                    Box(
                        Modifier
                            .width(112.dp)
                            .aspectRatio(16f / 9f)
                            .clip(MaterialTheme.shapes.medium)
                            .clickable { onPlay(info) },
                        contentAlignment = Alignment.Center,
                    ) {
                        LocalThumbnail(info.item.file, Modifier.fillMaxSize())
                        PlayBadge(size = 32)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            info.item.file.nameWithoutExtension,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            buildString {
                                append(info.item.folder ?: "Video tunggal")
                                append(" · ").append(mbText(info.item.size))
                                if (info.durationMs > 0) append(" · ").append(duration(info.durationMs))
                                if (info.height > 0) append(" · ").append("${info.width}×${info.height}")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { onDelete(info) }) {
                        Icon(Icons.Outlined.Delete, contentDescription = "Hapus")
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            FilledTonalButton(onClick = onKeepLargest, modifier = Modifier.fillMaxWidth()) {
                Text("Simpan yang terbesar, hapus ${group.members.size - 1} lainnya")
            }
        }
    }
}

private fun duration(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val sec = total % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%d:%02d", m, sec)
}

// ---------------------------------------------------------------- Progres unduhan

@Composable
private fun BatchCard(b: Batch, onDismiss: () -> Unit, onOpenLibrary: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val finished = b.finished
    ElevatedCard(shape = MaterialTheme.shapes.extraLarge) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    when {
                        !finished -> Icons.Outlined.Download
                        b.failed > 0 -> Icons.Outlined.ErrorOutline
                        else -> Icons.Outlined.CheckCircle
                    },
                    contentDescription = null,
                    tint = if (finished && b.failed > 0) colors.error else colors.primary,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        b.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        when {
                            b.preparing && b.total == 0 -> "Membaca isi folder… (${b.foldersRead} dibaca)"
                            b.preparing && b.foldersRead > 0 ->
                                "${b.done} / ${b.total} terdownload · masih membaca folder (${b.foldersRead} dibaca)"
                            else -> "${b.done} / ${b.total} terdownload"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                Text(
                    "${(b.fraction * 100).toInt()}%",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primary,
                )
                if (finished) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Outlined.Close, contentDescription = "Tutup")
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (b.preparing && b.total == 0) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { b.fraction }, modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(8.dp))
            Text(
                buildString {
                    val running = b.running
                    val waiting = b.total - b.done - b.failed - running
                    val parts = mutableListOf<String>()
                    if (running > 0) parts += "$running berjalan"
                    if (waiting > 0) parts += "$waiting antre"
                    if (b.failed > 0) parts += "${b.failed} gagal"
                    if (b.bytesTotal > 0) parts += "${mbText(b.bytesDone)} / ${mbText(b.bytesTotal)}"
                    append(parts.joinToString(" · ").ifEmpty { if (finished) "Selesai" else "Menyiapkan…" })
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            if (finished && b.done > 0) {
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(onClick = onOpenLibrary) {
                    Icon(Icons.Outlined.VideoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Lihat di Koleksi")
                }
            }
        }
    }
}

private fun mbText(bytes: Long): String =
    if (bytes >= 1024L * 1024 * 1024) String.format("%.2f GB", bytes / 1073741824.0)
    else String.format("%.1f MB", bytes / 1048576.0)

@Composable
private fun InputCard(vm: DownloaderViewModel) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val go = {
        keyboard?.hide()
        vm.start()
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(Modifier.padding(16.dp)) {
            OutlinedTextField(
                value = vm.url,
                onValueChange = { vm.url = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Link video atau folder") },
                placeholder = { Text("https://…/d/… atau …/f/…") },
                leadingIcon = { Icon(Icons.Outlined.Link, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)?.coerceToText(context)?.toString()
                        vm.paste(text)
                    }) {
                        Icon(Icons.Outlined.ContentPaste, contentDescription = "Tempel dari clipboard")
                    }
                },
                supportingText = { Text("Domain apa pun didukung selama sistemnya sama.") },
                singleLine = true,
                shape = MaterialTheme.shapes.large,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() }),
                enabled = !vm.busy,
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = go,
                enabled = !vm.busy && vm.url.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Buka", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun StatusCard(vm: DownloaderViewModel) {
    val msg = vm.message ?: return
    val colors = MaterialTheme.colorScheme
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (vm.isError) colors.errorContainer else colors.secondaryContainer,
            contentColor = if (vm.isError) colors.onErrorContainer else colors.onSecondaryContainer,
        ),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (vm.isError) Icons.Outlined.ErrorOutline else Icons.Outlined.Info,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text(msg, style = MaterialTheme.typography.bodyMedium)
            }
            if (vm.busy) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun SingleCard(
    s: SingleVideo,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onOpenLibrary: () -> Unit,
) {
    val t = s.transfer
    ElevatedCard(shape = MaterialTheme.shapes.extraLarge) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(MaterialTheme.shapes.extraLarge)
                .clickable(onClick = onPlay),
            contentAlignment = Alignment.Center,
        ) {
            Thumbnail(s.video.thumb, s.pageUrl, Modifier.fillMaxSize())
            PlayBadge(size = 64)
        }
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    s.fileName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (t != null) StateIcon(t.state)
            }
            if (t != null) {
                Spacer(Modifier.height(12.dp))
                TransferProgress(t)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onPlay, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Tonton")
                }
                when (t?.state) {
                    null, DlState.FAILED -> FilledTonalButton(onClick = onDownload, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (t == null) "Download" else "Coba lagi")
                    }
                    DlState.DONE -> FilledTonalButton(onClick = onOpenLibrary, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.VideoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Koleksi")
                    }
                    else -> {}
                }
            }
        }
    }
}

@Composable
private fun PlayBadge(size: Int) {
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.9f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Outlined.PlayArrow,
            contentDescription = "Tonton",
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size((size * 0.6f).dp),
        )
    }
}

@Composable
private fun FolderHeader(
    title: String,
    videoCount: Int,
    folderCount: Int,
    allSelected: Boolean,
    canSelect: Boolean,
    onSelectAll: (Boolean) -> Unit,
    downloadable: Int,
    onDownloadAll: () -> Unit,
    onDownloadTree: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Folder, contentDescription = null)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        buildString {
                            append("$videoCount video")
                            if (folderCount > 0) append(" · $folderCount folder")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (folderCount > 0) {
                Spacer(Modifier.height(12.dp))
                Button(onClick = onDownloadTree, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (videoCount > 0) "Download semua + $folderCount subfolder"
                        else "Download semua $folderCount subfolder",
                    )
                }
            }
            if (videoCount > 0) {
                HorizontalDivider(
                    Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.2f),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = canSelect) { onSelectAll(!allSelected) },
                ) {
                    Checkbox(checked = allSelected, onCheckedChange = { onSelectAll(it) }, enabled = canSelect)
                    Text("Pilih semua", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    FilledTonalButton(onClick = onDownloadAll, enabled = downloadable > 0) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Download semua ($downloadable)")
                    }
                }
            }
        }
    }
}

@Composable
private fun SubfolderRow(
    row: FolderRow,
    enabled: Boolean,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    bookmarked: Boolean,
    onBookmark: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = MaterialTheme.shapes.large,
    ) {
        ListItem(
            modifier = Modifier.clickable(enabled = enabled, onClick = onOpen),
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            leadingContent = { Icon(Icons.Outlined.Folder, contentDescription = null) },
            headlineContent = { Text(row.item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBookmark) {
                        Icon(
                            if (bookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = if (bookmarked) "Hapus bookmark" else "Bookmark folder",
                        )
                    }
                    IconButton(onClick = onDownload) {
                        Icon(Icons.Outlined.Download, contentDescription = "Download seluruh folder")
                    }
                }
            },
        )
    }
}

@Composable
private fun VideoRow(row: FolderRow, referer: String, onToggle: () -> Unit, onPlay: () -> Unit) {
    val t = row.transfer
    val container = if (row.selected) MaterialTheme.colorScheme.secondaryContainer
    else MaterialTheme.colorScheme.surfaceContainer
    Card(
        colors = CardDefaults.cardColors(containerColor = container),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.clickable(enabled = !row.locked, onClick = onToggle),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(128.dp)
                    .aspectRatio(16f / 9f)
                    .clip(MaterialTheme.shapes.medium)
                    .clickable(onClick = onPlay),
                contentAlignment = Alignment.Center,
            ) {
                Thumbnail(row.item.thumb, referer, Modifier.fillMaxSize())
                if (row.preparing) {
                    CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp)
                } else {
                    PlayBadge(size = 36)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    row.item.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (t != null) {
                    Spacer(Modifier.height(6.dp))
                    TransferProgress(t)
                }
            }
            val st = t?.state
            if (st != null && (st == DlState.DONE || st == DlState.FAILED)) {
                Spacer(Modifier.width(8.dp))
                StateIcon(st)
            } else {
                Checkbox(
                    checked = row.selected,
                    onCheckedChange = { onToggle() },
                    enabled = !row.locked,
                )
            }
        }
    }
}

@Composable
private fun TransferProgress(t: Transfer) {
    val label = when (t.state) {
        DlState.WAITING -> t.detail.takeIf { it.isNotEmpty() && it != "Antre" } ?: "Antre…"
        DlState.RESOLVING -> t.detail.ifEmpty { "Mencari link…" }
        DlState.QUEUED -> t.detail.ifEmpty { "Antre download…" }
        DlState.RUNNING -> t.detail.ifEmpty { "Mengunduh…" }
        DlState.DONE -> "Selesai · ${t.detail}"
        DlState.FAILED -> "Gagal: ${t.detail}"
    }
    Column {
        when (t.state) {
            DlState.DONE -> LinearProgressIndicator(progress = { 1f }, modifier = Modifier.fillMaxWidth())
            DlState.FAILED -> {}
            else -> {
                val p = t.progress
                if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = if (t.state == DlState.FAILED) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun StateIcon(state: DlState) {
    when (state) {
        DlState.DONE -> Icon(
            Icons.Outlined.CheckCircle,
            contentDescription = "Selesai",
            tint = MaterialTheme.colorScheme.primary,
        )
        DlState.FAILED -> Icon(
            Icons.Outlined.ErrorOutline,
            contentDescription = "Gagal",
            tint = MaterialTheme.colorScheme.error,
        )
        else -> {}
    }
}
