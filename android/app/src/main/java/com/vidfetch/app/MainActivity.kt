package com.vidfetch.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.ViewModelProvider
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import coil.decode.VideoFrameDecoder
import coil.request.videoFrameMillis
import com.vidfetch.app.data.storage.DownloadedMedia
import com.vidfetch.app.domain.VideoInfo
import com.vidfetch.app.domain.VideoQuality
import com.vidfetch.app.domain.PlaylistDownload
import com.vidfetch.app.domain.downloads
import com.vidfetch.app.domain.DownloadStatus
import com.vidfetch.app.domain.formatDuration
import com.vidfetch.app.domain.formatBytes
import com.vidfetch.app.domain.qualities
import com.vidfetch.app.service.DownloadProgress
import com.vidfetch.app.service.DownloadItem
import com.vidfetch.app.service.DownloadService
import com.vidfetch.app.service.DownloadState
import java.util.UUID
import java.util.regex.Pattern

open class MainActivity : ComponentActivity() {
    private val model get() = ViewModelProvider(this)[VidFetchViewModel::class.java]
    protected val sharedLink = mutableStateOf("")
    private var downloadsRequest by mutableIntStateOf(0)
    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val pending = model.pendingDownloads
        model.pendingDownloads = null
        if (granted && pending != null) startDownloads(pending)
        else if (!granted) Toast.makeText(this, "Storage access is needed to save downloads on this Android version.", Toast.LENGTH_LONG).show()
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedLink.value = sharedUrl(intent)
        if (intent.action == OPEN_DOWNLOADS) downloadsRequest++
        setContent { Content() }
    }

    @Composable protected open fun Content() { VidFetchApp(sharedLink.value, downloadsRequest, ::beginDownload, ::beginBatch) }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedLink.value = sharedUrl(intent)
        if (intent.action == OPEN_DOWNLOADS) downloadsRequest++
    }

    override fun onResume() {
        super.onResume()
        ViewModelProvider(this)[VidFetchViewModel::class.java].refreshDownloads()
    }

    protected fun beginDownload(video: VideoInfo, quality: VideoQuality) {
        val id = UUID.randomUUID().toString()
        beginDownloads(listOf(downloadItem(id, id, video.webpageUrl, video.title, quality)))
    }

    protected fun beginBatch(videos: List<PlaylistDownload>) {
        val group = UUID.randomUUID().toString()
        beginDownloads(videos.map { video ->
            downloadItem(UUID.randomUUID().toString(), group, video.url, video.title, video.quality)
                .copy(exactHeight = video.exactHeight)
        })
    }

    private fun downloadItem(id: String, group: String, url: String, title: String, quality: VideoQuality) =
        DownloadItem(id, title, quality.label, url = url, height = quality.height, audioOnly = quality.audioOnly, group = group)

    private fun beginDownloads(pending: List<DownloadItem>) {
        if (pending.isEmpty() || model.pendingDownloads != null) return
        if (Build.VERSION.SDK_INT <= 28 && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            model.pendingDownloads = pending
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else startDownloads(pending)
    }

    private fun startDownloads(downloads: List<DownloadItem>) {
        try {
            if (DownloadService.enqueue(this, downloads) == 0) {
                Toast.makeText(this, "Already in Downloads.", Toast.LENGTH_SHORT).show()
                return
            }
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } catch (error: Exception) {
            Toast.makeText(this, error.message ?: "Could not start the download.", Toast.LENGTH_LONG).show()
        }
    }

    private fun sharedUrl(intent: Intent?): String {
        if (intent?.action != Intent.ACTION_SEND) return ""
        val matcher = URL.matcher(intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty())
        return if (matcher.find()) matcher.group() else ""
    }

    companion object {
        const val OPEN_DOWNLOADS = "com.vidfetch.app.OPEN_DOWNLOADS"
        private val URL = Pattern.compile("https?://[^\\s]+")
    }
}

@Composable private fun VidFetchApp(
    sharedUrl: String,
    downloadsRequest: Int,
    startDownload: (VideoInfo, VideoQuality) -> Unit,
    startBatch: (List<PlaylistDownload>) -> Unit,
) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("vidfetch_settings", 0) }
    val systemDark = isSystemInDarkTheme()
    var darkTheme by rememberSaveable { mutableStateOf(preferences.getBoolean("dark_theme", systemDark)) }
    val colors = when {
        Build.VERSION.SDK_INT >= 31 && darkTheme -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
        darkTheme -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors) {
        val model: VidFetchViewModel = viewModel()
        val state by model.state.collectAsState()
        val progress by DownloadState.progress.collectAsState()
        var tab by rememberSaveable { mutableIntStateOf(0) }
        val legacyReadPermission = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { model.refreshDownloads() }
        val folderPicker = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            uri?.let(model::connectDownloadsFolder)
        }
        LaunchedEffect(sharedUrl) { model.acceptSharedUrl(sharedUrl) }
        LaunchedEffect(downloadsRequest) { if (downloadsRequest > 0) tab = 1 }
        Scaffold(snackbarHost = { TransferSnackbar(progress) }, bottomBar = {
            NavigationBar {
                listOf(Triple("Home", Icons.Default.Home, 0), Triple("Downloads", Icons.Default.Download, 1), Triple("Settings", Icons.Default.Settings, 2)).forEach { (label, icon, index) ->
                    NavigationBarItem(selected = tab == index, onClick = {
                        tab = index
                        if (index == 1) {
                            if (Build.VERSION.SDK_INT <= 28 && ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                                legacyReadPermission.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                            } else model.refreshDownloads()
                        }
                    }, icon = { Icon(icon, contentDescription = null) }, label = { Text(label) })
                }
            }
        }) { padding ->
            when (tab) {
                0 -> HomeScreen(Modifier.padding(padding), state, progress, model, startDownload, startBatch) { tab = 1 }
                1 -> DownloadsScreen(Modifier.padding(padding), state, progress, model::refreshDownloads, {
                    folderPicker.launch(DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:${Environment.DIRECTORY_DOWNLOADS}/VidFetch"))
                }, model::open, model::share, model::delete, model::rename)
                else -> SettingsScreen(Modifier.padding(padding), darkTheme, { darkTheme = it; preferences.edit().putBoolean("dark_theme", it).apply() }, state, progress, model::updateExtractor, model::importCookies, model::setCookiesEnabled, model::deleteCookies)
            }
        }
    }
}

@Composable internal fun HomeScreen(
    modifier: Modifier,
    state: VidFetchUiState,
    progress: DownloadProgress,
    model: VidFetchViewModel,
    download: (VideoInfo, VideoQuality) -> Unit,
    downloadBatch: (List<PlaylistDownload>) -> Unit,
    openDownloads: () -> Unit,
) {
    val context = LocalContext.current
    var choosingBatch by rememberSaveable(state.url) { mutableStateOf(false) }
    var audioBatch by rememberSaveable(state.url) { mutableStateOf(false) }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column {
            Text("VidFetch", style = MaterialTheme.typography.headlineLarge)
            Text("Save videos and audio to your device", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedTextField(
            value = state.url,
            onValueChange = model::setUrl,
            label = { Text("Video or playlist link") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            trailingIcon = { if (state.url.isNotEmpty()) IconButton(onClick = { model.setUrl("") }) { Icon(Icons.Default.Clear, contentDescription = "Clear link") } },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = {
                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                model.setUrl(clip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty())
            }) { Text("Paste") }
            Button(onClick = model::analyze, enabled = !state.analyzing && !state.updating && !state.importingCookies) { Text("Analyze") }
        }
        if (state.analyzing) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Checking available formats…") }
        state.message?.let { MessageCard(it) }
        state.playlist?.let { playlist ->
            Text(playlist.title, style = MaterialTheme.typography.titleLarge)
            if (playlist.incomplete) {
                MessageCard("The playlist stopped loading. The list may be incomplete.")
                TextButton(onClick = model::analyze) { Text("Retry") }
            }
            Text("${state.playlistSelection.size} selected")
            Row {
                TextButton(onClick = { model.selectPlaylistAll(true) }) { Text("Select all") }
                TextButton(onClick = { model.selectPlaylistAll(false) }) { Text("Clear selection") }
            }
            LazyColumn(Modifier.fillMaxWidth().height(320.dp)) {
                items(playlist.entries, key = { it.index }) { entry ->
                    val checked = entry.index in state.playlistSelection
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).selectable(checked, enabled = entry.url != null,
                            role = androidx.compose.ui.semantics.Role.Checkbox, onClick = { model.togglePlaylistEntry(entry.index) }),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Checkbox(checked = checked, onCheckedChange = null, enabled = entry.url != null)
                            Box(
                                Modifier.size(64.dp, 40.dp).clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center,
                            ) {
                                AsyncImage(model = entry.thumbnailUrl, contentDescription = null, contentScale = ContentScale.Crop,
                                    fallback = androidx.compose.ui.graphics.vector.rememberVectorPainter(Icons.Default.Videocam),
                                    error = androidx.compose.ui.graphics.vector.rememberVectorPainter(Icons.Default.Videocam),
                                    modifier = Modifier.fillMaxSize())
                            }
                            Text(entry.title, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (entry.url != null) {
                            val override = state.playlistOverrides[entry.index]
                            val label = when {
                                override == null -> "Quality"
                                override.audioOnly -> "Audio"
                                override.height != null -> "${override.height}p"
                                else -> "Best"
                            }
                            TextButton(onClick = { model.openPlaylistQuality(entry) },
                                modifier = Modifier.semantics { contentDescription = "Quality for ${entry.title}, $label" }) {
                                Text(label)
                            }
                        } else {
                            Text("Unavailable", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
            Button(onClick = { audioBatch = false; choosingBatch = true }, enabled = state.playlistSelection.isNotEmpty()) {
                Text("Download selected")
            }
            if (choosingBatch) AlertDialog(
                onDismissRequest = { choosingBatch = false },
                title = { Text("Batch quality") },
                text = {
                    Column {
                        listOf(false to "Best available video", true to "Audio only").forEach { (audio, label) ->
                            Row(Modifier.fillMaxWidth().selectable(audioBatch == audio,
                                role = androidx.compose.ui.semantics.Role.RadioButton, onClick = { audioBatch = audio }),
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = audioBatch == audio, onClick = null)
                                Text(label, Modifier.padding(12.dp))
                            }
                        }
                        if (state.playlistOverrides.keys.any { it in state.playlistSelection }) {
                            Text("Individual choices override this setting.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (choosingBatch) {
                            choosingBatch = false
                            val quality = if (audioBatch) VideoQuality(null, "Audio only", null, true)
                                else VideoQuality(null, "Best available video", null)
                            downloadBatch(playlist.downloads(state.playlistSelection, state.playlistOverrides, quality))
                        }
                    }) { Text("Download") }
                },
                dismissButton = { TextButton(onClick = { choosingBatch = false }) { Text("Cancel") } },
            )
        }
        state.playlistQualityPicker?.let { picker ->
            PlaylistQualityDialog(picker, state.playlistOverrides[picker.entry.index], model)
        }
        val transfers = progress.downloads.filter { it.unfinished }
        if (transfers.isNotEmpty()) {
            Column {
                transfers.filter { it.active && it.status != DownloadStatus.QUEUED }
                    .distinctBy { it.sourceKey }.take(2).forEach { DownloadRow(it) }
                val queued = transfers.count { it.status == DownloadStatus.QUEUED }
                TextButton(onClick = openDownloads) { Text(if (queued > 0) "View downloads · $queued queued" else "View downloads") }
            }
        }
        state.info?.let { video ->
            Card(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AsyncImage(model = video.thumbnailUrl, contentDescription = "Preview for ${video.title}", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(190.dp))
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(video.title, style = MaterialTheme.typography.titleLarge)
                        Text(listOfNotNull(video.uploader, formatDuration(video.durationSeconds)).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("Quality", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
                    qualities(video.formats).forEach { quality ->
                        Row(Modifier.fillMaxWidth().selectable(selected = state.selected == quality, onClick = { model.setSelected(quality) }).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = state.selected == quality, onClick = null)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(quality.label)
                                if (quality.estimatedBytes != null) Text(formatBytes(quality.estimatedBytes), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    Button(onClick = { state.selected?.let { download(video, it) } }, enabled = state.selected != null && !state.analyzing && !state.updating && !state.importingCookies, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        Icon(Icons.Default.Download, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text(if (state.selected?.audioOnly == true) "Download audio" else "Download video")
                    }
                }
            }
        }
    }
}

@Composable private fun PlaylistQualityDialog(picker: PlaylistQualityPicker, current: VideoQuality?, model: VidFetchViewModel) {
    AlertDialog(
        onDismissRequest = model::closePlaylistQuality,
        title = { Text("Video quality") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(picker.entry.title, style = MaterialTheme.typography.bodyMedium)
                QualityOption("Use batch quality", current == null) { model.setPlaylistQuality(null) }
                picker.choices.orEmpty().forEach { quality ->
                    QualityOption(quality.label, current == quality) { model.setPlaylistQuality(quality) }
                }
                picker.error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { model.openPlaylistQuality(picker.entry) }) { Text("Retry") }
                }
                if (picker.choices == null && picker.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = model::closePlaylistQuality) { Text("Close") } },
    )
}

@Composable private fun QualityOption(title: String, selected: Boolean, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, role = androidx.compose.ui.semantics.Role.RadioButton, onClick = choose)
        .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Text(title, Modifier.padding(start = 12.dp))
    }
}

@Composable internal fun TransferSnackbar(progress: DownloadProgress) {
    val host = remember { SnackbarHostState() }
    val failure = progress.failure
    LaunchedEffect(failure?.id) {
        if (failure != null) {
            host.showSnackbar("${failure.title}\n${failure.message}", withDismissAction = true, duration = SnackbarDuration.Long)
            DownloadState.dismissFailure(failure.id)
        }
    }
    SnackbarHost(host)
}

@Composable private fun DownloadRow(item: DownloadItem) {
    val context = LocalContext.current
    fun command(action: String) {
        try {
            DownloadService.command(context, item.id, action)
        } catch (error: Exception) {
            Toast.makeText(context, error.message ?: "Could not update this download.", Toast.LENGTH_LONG).show()
        }
    }
    val label = when (item.status) {
        DownloadStatus.QUEUED -> "Queued"
        DownloadStatus.DOWNLOADING -> item.percent?.let { "Downloading · $it%" } ?: "Downloading"
        DownloadStatus.MERGING -> "Preparing…"
        DownloadStatus.SAVING -> "Saving…"
        DownloadStatus.PAUSING -> "Pausing…"
        DownloadStatus.PAUSED -> item.percent?.let { "Paused at $it%" } ?: "Paused"
        DownloadStatus.RESTART_REQUIRED -> "Restart required"
        DownloadStatus.CANCELLING -> "Cancelling…"
        DownloadStatus.COMPLETED -> "Completed · 100%"
        DownloadStatus.CANCELLED -> "Cancelled"
        else -> "Failed"
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${item.quality} · $label", style = MaterialTheme.typography.bodySmall)
                if (item.status == DownloadStatus.DOWNLOADING) {
                    val reading = item.transferDetails()
                    if (reading.isNotBlank()) Text(reading, style = MaterialTheme.typography.bodySmall)
                }
                item.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            if (item.canCancel) {
                if (item.canPause) IconButton(onClick = { command(DownloadService.PAUSE) }) {
                    Icon(painterResource(R.drawable.ic_pause), "Pause download")
                }
                if (item.status == DownloadStatus.PAUSED) IconButton(onClick = { command(DownloadService.RESUME) }) {
                    Icon(Icons.Default.PlayArrow, "Resume download")
                }
                if (item.status == DownloadStatus.RESTART_REQUIRED) TextButton(onClick = { command(DownloadService.RESTART) }) {
                    Text("Restart")
                }
                IconButton(onClick = { command(DownloadService.CANCEL) }) {
                    Icon(painterResource(R.drawable.ic_cancel), "Cancel download")
                }
            }
        }
        val percent = item.percent
        if (percent != null && item.status in setOf(DownloadStatus.DOWNLOADING, DownloadStatus.PAUSED)) {
            LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
        } else if (item.active && item.status != DownloadStatus.QUEUED) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable private fun DownloadsScreen(
    modifier: Modifier,
    state: VidFetchUiState,
    progress: DownloadProgress,
    refresh: () -> Unit,
    connectFolder: () -> Unit,
    open: (DownloadedMedia) -> Unit,
    share: (DownloadedMedia) -> Unit,
    delete: (DownloadedMedia) -> Unit,
    rename: (DownloadedMedia, String) -> Unit,
) {
    var menuId by remember { mutableStateOf<String?>(null) }
    var renameItem by remember { mutableStateOf<DownloadedMedia?>(null) }
    var deleteItem by remember { mutableStateOf<DownloadedMedia?>(null) }
    var renameText by remember { mutableStateOf("") }
    var showWaiting by rememberSaveable { mutableStateOf(false) }
    val transfers = progress.downloads.filter { it.unfinished }
    val (running, waiting) = transfers.partition { it.active && it.status != DownloadStatus.QUEUED }
    LazyColumn(modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Downloads", style = MaterialTheme.typography.headlineLarge)
                    Text("Saved in Downloads/VidFetch", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = refresh, enabled = !state.downloadsLoading) { Text("Refresh") }
            }
        }
        if (state.downloadsLoading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        state.downloadsMessage?.let { message -> item { MessageCard(message) } }
        if (Build.VERSION.SDK_INT >= 29 && !state.downloadsFolderConnected) item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Show all media in this folder", style = MaterialTheme.typography.titleMedium)
                    Text("Allow access to Downloads/VidFetch to include videos and audio moved into the folder.")
                    OutlinedButton(onClick = connectFolder) { Text("Allow folder access") }
                }
            }
        }
        if (transfers.isNotEmpty()) {
            item { Text("Transfers", style = MaterialTheme.typography.titleMedium) }
            items(running, key = { "transfer-${it.id}" }) { DownloadRow(it) }
            if (waiting.size > 3) {
                item {
                    TextButton(onClick = { showWaiting = !showWaiting }) {
                        Text(if (showWaiting) "Hide waiting downloads" else "Show ${waiting.size} waiting downloads")
                    }
                }
            }
            if (showWaiting || waiting.size <= 3) {
                items(waiting, key = { "transfer-${it.id}" }) { DownloadRow(it) }
            }
            item { Text("Saved files", style = MaterialTheme.typography.titleMedium) }
        }
        if (!state.downloadsLoading && state.downloads.isEmpty() && transfers.isEmpty()) item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Videocam, contentDescription = null, modifier = Modifier.size(40.dp))
                    Text("No downloads yet", style = MaterialTheme.typography.titleMedium)
                    Text("Your saved videos and audio will appear here.")
                }
            }
        }
        items(state.downloads, key = { it.id }) { item ->
            Card(Modifier.fillMaxWidth().clickable { open(item) }) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (item.isAudio) {
                        Box(Modifier.size(width = 112.dp, height = 68.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.MusicNote, contentDescription = "Audio file")
                        }
                    } else VideoThumbnail(item)
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(item.size, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Box {
                        IconButton(onClick = { menuId = item.id }) { Icon(Icons.Default.MoreVert, contentDescription = "Actions for ${item.title}") }
                        DropdownMenu(expanded = menuId == item.id, onDismissRequest = { menuId = null }) {
                            DropdownMenuItem(text = { Text("Open") }, onClick = { menuId = null; open(item) })
                            DropdownMenuItem(text = { Text("Rename") }, onClick = { menuId = null; renameText = item.title.substringBeforeLast('.'); renameItem = item })
                            DropdownMenuItem(text = { Text("Share") }, onClick = { menuId = null; share(item) })
                            DropdownMenuItem(text = { Text("Delete") }, onClick = { menuId = null; deleteItem = item })
                        }
                    }
                }
            }
        }
    }
    renameItem?.let { item ->
        AlertDialog(onDismissRequest = { renameItem = null }, title = { Text("Rename file") }, text = {
            OutlinedTextField(value = renameText, onValueChange = { renameText = it }, label = { Text("File name") }, singleLine = true)
        }, confirmButton = { TextButton(onClick = { rename(item, renameText); renameItem = null }, enabled = renameText.isNotBlank()) { Text("Save") } }, dismissButton = { TextButton(onClick = { renameItem = null }) { Text("Cancel") } })
    }
    deleteItem?.let { item ->
        AlertDialog(onDismissRequest = { deleteItem = null }, title = { Text("Delete file?") }, text = { Text(item.title) }, confirmButton = {
            TextButton(onClick = { delete(item); deleteItem = null }) { Text("Delete") }
        }, dismissButton = { TextButton(onClick = { deleteItem = null }) { Text("Cancel") } })
    }
}

@Composable private fun VideoThumbnail(item: DownloadedMedia) {
    val context = LocalContext.current
    val request = remember(item.id, item.modifiedAt, item.sizeBytes) {
        ImageRequest.Builder(context)
            .data(item.uri)
            .memoryCacheKey("${item.id}:${item.modifiedAt}:${item.sizeBytes}")
            .videoFrameMillis(1000)
            .decoderFactory { result, options, _ -> VideoFrameDecoder(result.source, options) }
            .build()
    }
    SubcomposeAsyncImage(
        model = request,
        contentDescription = "Thumbnail for ${item.title}",
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(width = 112.dp, height = 68.dp).clip(RoundedCornerShape(10.dp)),
        loading = { ThumbnailFallback(true) },
        error = { ThumbnailFallback(false) },
    )
}

@Composable private fun ThumbnailFallback(loading: Boolean) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else Icon(Icons.Default.PlayArrow, contentDescription = null)
    }
}

@Composable private fun SettingsScreen(
    modifier: Modifier,
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit,
    state: VidFetchUiState,
    progress: DownloadProgress,
    update: () -> Unit,
    importCookies: (String, Uri) -> Unit,
    setCookiesEnabled: (String, Boolean) -> Unit,
    deleteCookies: (String) -> Unit,
) {
    val context = LocalContext.current
    var cookieDomain by rememberSaveable { mutableStateOf("") }
    var pendingCookieDomain by rememberSaveable { mutableStateOf("") }
    val cookiePicker = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importCookies(pendingCookieDomain, uri)
    }
    val cookiesEditable = !state.importingCookies && !state.analyzing && !state.updating && !progress.active
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineLarge)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Dark theme", style = MaterialTheme.typography.titleMedium); Text("Use a dark appearance", style = MaterialTheme.typography.bodySmall) }
            Switch(checked = darkTheme, onCheckedChange = onDarkThemeChange)
        }
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Extractor", style = MaterialTheme.typography.titleMedium)
            Text(state.runtimeVersions, style = MaterialTheme.typography.bodySmall)
            Text("Update site compatibility when a video stops working.")
            OutlinedButton(onClick = update, enabled = !state.updating && !state.analyzing && !progress.active) { Text(if (state.updating) "Updating…" else "Update extractor") }
            if (state.updating) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.message?.let { MessageCard(it) }
        }
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Site cookies (optional)", style = MaterialTheme.typography.titleMedium)
            Text("Add a Netscape cookies.txt export for sites that need your session. For Reddit, try a fresh export from Chrome while signed in. Enabled cookies can still be rejected by the website.")
            OutlinedTextField(
                value = cookieDomain, onValueChange = { cookieDomain = it },
                label = { Text("Website domain") }, placeholder = { Text("youtube.com") },
                modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = cookiesEditable,
            )
            OutlinedButton(onClick = {
                pendingCookieDomain = cookieDomain.trim()
                cookiePicker.launch(arrayOf("*/*"))
            }, enabled = cookiesEditable && cookieDomain.isNotBlank()) { Text(if (state.importingCookies) "Importing…" else "Import / replace cookies.txt") }
            state.cookieSites.forEach { site ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(site.host, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Switch(checked = site.enabled, onCheckedChange = { setCookiesEnabled(site.host, it) }, enabled = cookiesEditable)
                        }
                        Text(site.status, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { deleteCookies(site.host) }, enabled = cookiesEditable) { Text("Delete cookies") }
                    }
                }
            }
            state.cookieMessage?.let { MessageCard(it) }
            Text("Cookies stay in private storage on this phone and are excluded from backup. Only cookies belonging to the chosen site are imported.", style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Storage", style = MaterialTheme.typography.titleMedium)
            Text("Completed videos and audio are saved in Downloads/VidFetch. Downloads in progress use temporary app storage.")
        }
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("About", style = MaterialTheme.typography.titleMedium)
            Text("VidFetch ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
            Surface(
                onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/HannanSeyfi"))) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    SubcomposeAsyncImage(
                        model = "https://github.com/HannanSeyfi.png?size=128",
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(40.dp).clip(CircleShape),
                        loading = { GitHubAvatarFallback() },
                        error = { GitHubAvatarFallback() },
                    )
                    Spacer(Modifier.size(12.dp))
                    Text("Powered by Hannan", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
            }
            Text("Download content only when you have permission and in accordance with the website's terms and local law.", style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider()
        Surface(
            onClick = { openTelegramContact(context) },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF229ED9),
            contentColor = Color.White,
        ) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_telegram), contentDescription = null, modifier = Modifier.size(40.dp))
                Spacer(Modifier.size(12.dp))
                Text("Contact me", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable private fun GitHubAvatarFallback() {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Person, contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun openTelegramContact(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?domain=Hannanlive&profile")))
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/Hannanlive?profile")))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Telegram is unavailable on this device.", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable private fun MessageCard(message: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Text(message, modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}
