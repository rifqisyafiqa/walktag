package walktag.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import walktag.core.Missing
import walktag.core.Track

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: AppViewModel, onPickFolder: () -> Unit) {
    var showSettings by remember { mutableStateOf(false) }
    var showAuto by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("WalkTag", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { searching = !searching; if (!searching) vm.query = "" }) { Icon(Icons.Default.Search, "Search") }
                    IconButton(onClick = { vm.rescan() }, enabled = vm.rootPath != null && !vm.scanning) { Icon(Icons.Default.Refresh, "Scan now") }
                    IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, "Settings") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("Import downloads") }, leadingIcon = { Icon(Icons.Default.Download, null) },
                                onClick = { menu = false; vm.openImport() },
                            )
                            DropdownMenuItem(
                                text = { Text("Organize folders") }, leadingIcon = { Icon(Icons.Default.AccountTree, null) },
                                enabled = vm.tracks.isNotEmpty(), onClick = { menu = false; vm.openOrganize() },
                            )
                            DropdownMenuItem(
                                text = { Text("Duplicate songs") }, leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                                enabled = vm.tracks.isNotEmpty(), onClick = { menu = false; vm.openDuplicates() },
                            )
                            DropdownMenuItem(
                                text = { Text("Tidy genres") }, leadingIcon = { Icon(Icons.Default.Category, null) },
                                enabled = vm.tracks.isNotEmpty(), onClick = { menu = false; vm.screen = Screen.GENRES },
                            )
                            DropdownMenuItem(
                                text = { Text("Fix covers for all players") }, leadingIcon = { Icon(Icons.Default.Image, null) },
                                enabled = vm.tracks.isNotEmpty() && vm.batch == null, onClick = { menu = false; vm.fixCoversNow() },
                            )
                            DropdownMenuItem(
                                text = { Text("Corrupt files") }, leadingIcon = { Icon(Icons.Default.Warning, null) },
                                enabled = vm.tracks.isNotEmpty(), onClick = { menu = false; vm.screen = Screen.BROKEN },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { MessageBar(vm) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            val root = vm.rootPath
            if (root == null) {
                EmptyFolder(onPickFolder)
                return@Column
            }
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onPickFolder).padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Folder, null, tint = Accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(prettyPath(root), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (vm.lastScan > 0) Text(
                        "Scanned ${ago(vm.lastScan)}",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("Change", color = Accent, style = MaterialTheme.typography.labelMedium)
            }
            if (vm.scanning) {
                val (d, t) = vm.progress
                LinearProgressIndicator(progress = { if (t == 0) 0f else d / t.toFloat() }, modifier = Modifier.fillMaxWidth())
                Text("Scanning $d/$t", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 16.dp))
            }
            val broken = vm.tracks.filter { it.readError != null }
            val suspect = vm.tracks.count { it.readError == null && it.playIssue != null }
            if ((broken.isNotEmpty() || suspect > 0) && !vm.scanning) {
                Row(
                    Modifier.fillMaxWidth().clickable { vm.screen = Screen.BROKEN }
                        .background(Color(0xFF3A1F1C)).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        listOfNotNull(
                            if (broken.isNotEmpty()) "${broken.size} corrupt (${fmtMb(broken.sumOf { it.size })})" else null,
                            if (suspect > 0) "$suspect may not play" else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                    )
                    Text("Review", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                }
            }
            if (vm.importWaiting > 0 && !vm.scanning && vm.batch == null) {
                Row(
                    Modifier.fillMaxWidth().clickable { vm.openImport() }
                        .background(Color(0xFF1C2E3A)).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Download, null, tint = Accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${vm.importWaiting} new download${if (vm.importWaiting == 1) "" else "s"} to import",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                    )
                    Text("Review", color = Accent, style = MaterialTheme.typography.labelMedium)
                }
            }
            vm.batch?.let { b ->
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(b, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 2)
                    TextButton(onClick = { vm.cancelBatch() }) { Text("Stop") }
                }
            }
            if (searching) {
                OutlinedTextField(
                    value = vm.query, onValueChange = { vm.query = it }, singleLine = true,
                    placeholder = { Text("Title, artist, album, file name") },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            val counts = Filter.entries.associateWith { f ->
                when (f) {
                    Filter.INCOMPLETE -> vm.tracks.count { vm.isIncomplete(it) }
                    Filter.NEW -> vm.tracks.count { it.path in vm.fresh }
                    Filter.ALL -> vm.tracks.size
                }
            }
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(Filter.entries) { f ->
                    FilterChip(selected = vm.filter == f, onClick = { vm.filter = f }, label = { Text("${f.label} (${counts[f]})") })
                }
            }
            val list = vm.visibleTracks()
            if (vm.filter != Filter.ALL && list.isNotEmpty()) {
                @Suppress("UNUSED_VARIABLE") val v = vm.checkedVersion // recount when the history changes
                val plan = vm.planAuto(list)
                Button(
                    onClick = { showAuto = true }, enabled = vm.batch == null,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Default.AutoFixHigh, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text(if (plan.pending.isEmpty()) "All searched already (${list.size})" else "Auto-complete (${plan.pending.size})")
                }
            }
            if (list.isEmpty() && !vm.scanning) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        when {
                            vm.tracks.isEmpty() -> "No songs yet. Tap ⟳ to scan."
                            vm.filter == Filter.INCOMPLETE -> "Every song is complete 🎉"
                            else -> "Nothing in this list."
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(list, key = { it.path }) { t ->
                    @Suppress("UNUSED_VARIABLE") val v = vm.checkedVersion
                    TrackRow(t, isNew = t.path in vm.fresh, requireLyrics = vm.requireLyrics, checked = vm.isChecked(t)) { vm.openEditor(t) }
                    HorizontalDivider(color = Color(0xFF2A2A2A))
                }
            }
        }
    }

    if (showSettings) SettingsDialog(vm) { showSettings = false }
    if (showAuto) AutoDialog(vm, vm.visibleTracks()) { showAuto = false }
    vm.onlineOffer?.let { o ->
        AlertDialog(
            onDismissRequest = { vm.onlineOffer = null },
            title = { Text("Search the internet?") },
            text = {
                Text(
                    (if (o.localDone > 0) "${o.localDone} song(s) completed from covers/lyrics in their folders. " else "No usable cover/lyrics found in the folders. ") +
                        "${o.targets.size} song(s) in ${o.targets.map { walktag.core.Library.folderOf(it.path) }.distinct().size} folder(s) are still missing something. " +
                        "Search iTunes & LRCLIB for them? (needs Wi-Fi)",
                )
            },
            confirmButton = { TextButton(onClick = { vm.startOnline(o) }) { Text("Search online") } },
            dismissButton = { TextButton(onClick = { vm.onlineOffer = null }) { Text("Later") } },
        )
    }
}

/** "just now", "5 min ago", "3 h ago", "2 days ago". */
fun ago(t: Long): String {
    val m = (System.currentTimeMillis() - t) / 60_000
    return when {
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 48 * 60 -> "${m / 60} h ago"
        else -> "${m / 1440} days ago"
    }
}

@Composable
private fun EmptyFolder(onPickFolder: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.MusicNote, null, tint = Accent, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(12.dp))
        Text("Pick your music folder", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "For example the MUSIC folder on internal storage or the microSD card. " +
                "WalkTag marks songs without a title, artist, album, cover or lyrics, and new songs it finds.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onPickFolder) { Text("Pick folder") }
    }
}

@Composable
fun TrackRow(t: Track, isNew: Boolean, requireLyrics: Boolean, checked: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (isNew) {
                Text("NEW", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.background(Color(0xFF9CC3FF), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
                Spacer(Modifier.width(6.dp))
            }
            if (t.readError != null || t.playIssue != null) {
                Icon(Icons.Default.Warning, "May not play", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(t.displayTitle, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            Text(t.qualityLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            listOf(t.artist, t.album).filter { it.isNotBlank() }.joinToString(" • ").ifBlank { t.fileName },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        val miss = t.missing().filter { it != Missing.LYRICS || requireLyrics }
        val line = when {
            t.readError != null -> "Can't be opened: ${t.readError}"
            t.playIssue != null -> "May not play: ${t.playIssue}"
            miss.isNotEmpty() -> "Missing: " + miss.joinToString(", ") { it.label } + if (checked) " · searched" else ""
            else -> null
        }
        if (line != null) {
            Text(line, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun MessageBar(vm: AppViewModel) {
    val msg = vm.message ?: return
    LaunchedEffect(msg) { delay(3500); if (vm.message == msg) vm.message = null }
    Snackbar(modifier = Modifier.padding(12.dp), action = { TextButton(onClick = { vm.message = null }) { Text("OK") } }) { Text(msg) }
}

@Composable
private fun SettingsDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val s = vm.settings
    var country by remember { mutableStateOf(s.country) }
    var writeLrc by remember { mutableStateOf(s.writeLrc) }
    var embed by remember { mutableStateOf(s.embedLyrics) }
    var requireLyrics by remember { mutableStateOf(s.requireLyrics) }
    var scanDays by remember { mutableStateOf(s.scanEveryDays) }
    var cleanEmpty by remember { mutableStateOf(s.cleanEmptyFolders) }
    var fixCovers by remember { mutableStateOf(s.fixCovers) }
    var player by remember { mutableStateOf(vm.player) }
    val players = remember { vm.availablePlayers() }
    var importDir by remember { mutableStateOf(vm.importDirs().joinToString("\n")) }
    val dirList = importDir.lines().map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() }
    val importDirBad = if (dirList.isEmpty()) "Enter at least one folder"
    else dirList.mapNotNull { d -> vm.importDirProblem(d)?.let { "${prettyPath(d)}: $it" } }.joinToString("\n").ifEmpty { null }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Section("Music player you use")
                players.forEach { p -> RadioRow(p.label, player == p) { player = p } }
                Text(player.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                Section("Scan for new songs")
                SCAN_CHOICES.forEach { (d, label) -> RadioRow(label, scanDays == d) { scanDays = d } }
                SwitchRow("Delete empty folders after each scan", cleanEmpty) { cleanEmpty = it }
                SwitchRow("Fix album covers every player can show, after each scan", fixCovers) { fixCovers = it }

                Section("Import downloads")
                OutlinedTextField(
                    value = importDir, onValueChange = { importDir = it }, minLines = 2,
                    label = { Text("Folders to watch for new songs and zips (one per line)") },
                    isError = importDirBad != null,
                    supportingText = { Text(importDirBad ?: "DRM-free downloads only (e.g. Bandcamp, Qobuz purchases).") },
                )

                Section("Lyrics")
                SwitchRow("Write .lrc files (read by Walkman)", writeLrc) { writeLrc = it }
                SwitchRow("Embed lyrics in the song's tags", embed) { embed = it }
                SwitchRow("Songs without lyrics are incomplete", requireLyrics) { requireLyrics = it }

                Section("Online search")
                OutlinedTextField(
                    value = country, onValueChange = { country = it.uppercase().take(2) }, singleLine = true,
                    label = { Text("iTunes store (ID, US, JP, KR…)") },
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Songs already searched online are skipped by \"Auto-complete\" as long as the file hasn't changed.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SmallOutlined("Forget search history (search all again)", onClick = { vm.forgetChecked(); onDismiss() }, enabled = vm.batch == null)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                s.country = country.ifBlank { "ID" }; s.writeLrc = writeLrc; s.embedLyrics = embed; s.requireLyrics = requireLyrics
                s.scanEveryDays = scanDays; s.cleanEmptyFolders = cleanEmpty; s.fixCovers = fixCovers
                if (importDirBad == null && dirList != vm.importDirs()) {
                    s.importDirs = if (dirList == vm.defaultImportDirs()) null else dirList.joinToString("\n")
                    vm.checkImports()
                }
                vm.requireLyrics = requireLyrics
                vm.choosePlayer(player)
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = Accent, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp))
}

@Composable
fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun AutoDialog(vm: AppViewModel, targets: List<Track>, onDismiss: () -> Unit) {
    var tags by remember { mutableStateOf(true) }
    var cover by remember { mutableStateOf(true) }
    var lyrics by remember { mutableStateOf(true) }
    var recheck by remember { mutableStateOf(false) }
    val plan = vm.planAuto(targets, recheck)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Auto-complete") },
        text = {
            Column {
                Text(
                    "For ${targets.size} songs: covers & lyrics are looked for in each song's folder first (cover.jpg/front.jpg, " +
                        ".txt/.lrc files with the same name). Whatever is still missing can then be searched online " +
                        "(${plan.pending.size} songs in ${plan.pendingFolders} folders). Only empty fields are filled.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!recheck && plan.skipped.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "${plan.skipped.size} songs skipped because they were searched before" +
                            (if (plan.doneFolders > 0) " (${plan.doneFolders} folders done)" else "") +
                            ". New or changed songs are still searched.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                CheckRow("Title, artist, album, year, genre", tags) { tags = it }
                CheckRow("Album cover", cover) { cover = it }
                CheckRow("Lyrics (LRCLIB)", lyrics) { lyrics = it }
                CheckRow("Search again songs already searched", recheck) { recheck = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { vm.autoComplete(targets, tags, cover, lyrics, recheck); onDismiss() },
                enabled = (tags || cover || lyrics) && targets.isNotEmpty(),
            ) { Text("Start") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

fun prettyPath(p: String): String = p
    .replace("/storage/emulated/0", "Internal")
    .replace(Regex("^/storage/[0-9A-F]{4}-[0-9A-F]{4}"), "microSD")

@Composable
fun BackIcon(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
}

@Composable
fun SmallOutlined(text: String, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier) {
    OutlinedButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp), modifier = modifier) {
        Text(text, style = MaterialTheme.typography.labelMedium)
    }
}
