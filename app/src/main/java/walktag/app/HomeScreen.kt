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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("WalkTag", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { searching = !searching; if (!searching) vm.query = "" }) { Icon(Icons.Default.Search, "Cari") }
                    IconButton(onClick = { vm.rescan() }, enabled = vm.rootPath != null && !vm.scanning) { Icon(Icons.Default.Refresh, "Pindai ulang") }
                    IconButton(onClick = { vm.openDuplicates() }, enabled = vm.tracks.isNotEmpty()) { Icon(Icons.Default.ContentCopy, "Duplikat") }
                    IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, "Pengaturan") }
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
                Text(prettyPath(root), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("Ganti", color = Accent, style = MaterialTheme.typography.labelMedium)
            }
            if (vm.scanning) {
                val (d, t) = vm.progress
                LinearProgressIndicator(progress = { if (t == 0) 0f else d / t.toFloat() }, modifier = Modifier.fillMaxWidth())
                Text("Memindai $d/$t", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 16.dp))
            }
            vm.batch?.let { b ->
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(b, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 2)
                    TextButton(onClick = { vm.cancelBatch() }) { Text("Batal") }
                }
            }
            if (searching) {
                OutlinedTextField(
                    value = vm.query, onValueChange = { vm.query = it }, singleLine = true,
                    placeholder = { Text("Judul, artis, album, nama file") },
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
                Button(
                    onClick = { showAuto = true }, enabled = vm.batch == null,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Default.AutoFixHigh, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text("Lengkapi otomatis (${list.size})")
                }
            }
            if (list.isEmpty() && !vm.scanning) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        when {
                            vm.tracks.isEmpty() -> "Belum ada lagu. Tekan ⟳ untuk memindai."
                            vm.filter == Filter.INCOMPLETE -> "Semua lagu sudah lengkap 🎉"
                            else -> "Tidak ada lagu di daftar ini."
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(list, key = { it.path }) { t ->
                    TrackRow(t, isNew = t.path in vm.fresh, requireLyrics = vm.requireLyrics) { vm.openEditor(t) }
                    HorizontalDivider(color = Color(0xFF2A2A2A))
                }
            }
        }
    }

    if (showSettings) SettingsDialog(vm) { showSettings = false }
    if (showAuto) AutoDialog(vm, vm.visibleTracks()) { showAuto = false }
}

@Composable
private fun EmptyFolder(onPickFolder: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.MusicNote, null, tint = Accent, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(12.dp))
        Text("Pilih folder musik", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "Misalnya folder MUSIC di memori internal atau kartu microSD. " +
                "WalkTag akan menandai lagu yang belum punya judul, artis, album, cover, atau lirik, " +
                "dan lagu baru setiap kali aplikasi dibuka.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onPickFolder) { Text("Pilih folder") }
    }
}

@Composable
fun TrackRow(t: Track, isNew: Boolean, requireLyrics: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (isNew) {
                Text("BARU", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.background(Color(0xFF9CC3FF), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
                Spacer(Modifier.width(6.dp))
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
        if (miss.isNotEmpty() || t.readError != null) {
            Text(
                if (t.readError != null) "Tidak bisa dibaca: ${t.readError}" else "Kosong: " + miss.joinToString(", ") { it.label },
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pengaturan") },
        text = {
            Column {
                SwitchRow("Buat file .lrc (dibaca Walkman)", writeLrc) { writeLrc = it }
                SwitchRow("Sematkan lirik di tag lagu", embed) { embed = it }
                SwitchRow("Lagu tanpa lirik = belum lengkap", requireLyrics) { requireLyrics = it }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = country, onValueChange = { country = it.uppercase().take(2) }, singleLine = true,
                    label = { Text("Toko iTunes (ID, US, JP, KR…)") },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                s.country = country.ifBlank { "ID" }; s.writeLrc = writeLrc; s.embedLyrics = embed; s.requireLyrics = requireLyrics
                vm.requireLyrics = requireLyrics
                onDismiss()
            }) { Text("Simpan") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } },
    )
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Lengkapi otomatis") },
        text = {
            Column {
                Text(
                    "Mencari di internet untuk ${targets.size} lagu. Hanya bagian yang kosong yang diisi, " +
                        "dan hanya bila hasilnya cocok (judul, artis, durasi). Butuh WiFi.",
                    style = MaterialTheme.typography.bodySmall,
                )
                CheckRow("Judul, artis, album, tahun", tags) { tags = it }
                CheckRow("Cover album", cover) { cover = it }
                CheckRow("Lirik (LRCLIB)", lyrics) { lyrics = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.autoComplete(targets, tags, cover, lyrics); onDismiss() }, enabled = tags || cover || lyrics) { Text("Mulai") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } },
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
    IconButton(onClick = onClick) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Kembali") }
}

@Composable
fun SmallOutlined(text: String, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier) {
    OutlinedButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp), modifier = modifier) {
        Text(text, style = MaterialTheme.typography.labelMedium)
    }
}
