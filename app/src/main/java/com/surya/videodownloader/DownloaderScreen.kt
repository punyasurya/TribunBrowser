package com.surya.videodownloader

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloaderScreen(vm: DownloaderViewModel, onOpenDownloads: () -> Unit, onPlay: (PlayRequest) -> Unit) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val folder = vm.folder
    val selectedCount = vm.rows.count { !it.item.isFolder && it.selected && !it.locked }

    BackHandler(enabled = vm.backDepth > 0 && !vm.busy) { vm.goBack() }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = {
                    Text(
                        text = folder?.title ?: "Video Downloader",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    if (vm.backDepth > 0) {
                        IconButton(onClick = { vm.goBack() }, enabled = !vm.busy) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Kembali")
                        }
                    }
                },
                actions = {
                    if (vm.anyFinished) {
                        IconButton(onClick = onOpenDownloads) {
                            Icon(Icons.Outlined.FolderOpen, contentDescription = "Buka folder Download")
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            AnimatedVisibility(visible = folder != null && selectedCount > 0) {
                ExtendedFloatingActionButton(
                    onClick = { vm.downloadSelected() },
                    icon = { Icon(Icons.Outlined.Download, contentDescription = null) },
                    text = { Text("Download ($selectedCount)") },
                    expanded = !vm.busy,
                )
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 96.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "input") { InputCard(vm) }

            item(key = "status") { StatusCard(vm) }

            vm.single?.let { s ->
                item(key = "single") {
                    SingleCard(
                        s = s,
                        onPlay = { vm.playSingle(onPlay) },
                        onDownload = { vm.downloadSingle() },
                        onOpenDownloads = onOpenDownloads,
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
                    )
                }
                items(vm.rows, key = { it.item.url }) { row ->
                    if (row.item.isFolder) {
                        SubfolderRow(row, enabled = !vm.busy) { vm.openSubfolder(row.item) }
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
    onOpenDownloads: () -> Unit,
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
                    DlState.DONE -> FilledTonalButton(onClick = onOpenDownloads, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Folder")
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
                    Text("Pilih semua", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun SubfolderRow(row: FolderRow, enabled: Boolean, onOpen: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = MaterialTheme.shapes.large,
    ) {
        ListItem(
            modifier = Modifier.clickable(enabled = enabled, onClick = onOpen),
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            leadingContent = { Icon(Icons.Outlined.Folder, contentDescription = null) },
            headlineContent = { Text(row.item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            trailingContent = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Buka") },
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
        DlState.WAITING -> "Menunggu…"
        DlState.RESOLVING -> "Mencari link…"
        DlState.QUEUED -> "Antre download…"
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
