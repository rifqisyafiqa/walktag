package walktag.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import walktag.core.Lrc

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(vm: AppViewModel, st: EditorState) {
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.setCoverFromUri(uri)
    }
    var confirmLeave by remember { mutableStateOf(false) }
    val t = st.track

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { BackIcon { if (st.dirty) confirmLeave = true else vm.closeEditor() } },
                title = { Text("Edit song", maxLines = 1) },
                actions = {
                    TextButton(onClick = { vm.saveEditor() }, enabled = st.busy == null && t.readError == null) {
                        Text("SAVE", fontWeight = FontWeight.Bold)
                    }
                },
            )
        },
        snackbarHost = { MessageBar(vm) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp)) {
            Text(t.fileName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "${t.qualityLabel} • ${fmtDur(t.durationSec)} • ${"%.1f".format(t.size / 1_048_576.0)} MB",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (t.readError != null) {
                Text(
                    "This file is corrupt / not a valid ${t.ext.uppercase()} file (${t.readError}), so tags can't be written. " +
                        "Copy it again from the original source.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }
            if (t.readError == null && t.playIssue != null) {
                Text(
                    "This file may not play: ${t.playIssue}. Play it to check; if it's damaged, copy it again from the original source.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }
            st.localNote?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(vertical = 4.dp))
            }
            st.busy?.let {
                Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
            Spacer(Modifier.height(8.dp))

            // ---- Cover ----
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    Modifier.size(120.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { pickImage.launch("image/*") },
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = st.coverBitmap
                    if (bmp != null) Image(bmp.asImageBitmap(), "Cover", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Image, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("No cover", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                    Button(onClick = { vm.searchMeta() }, enabled = st.busy == null, modifier = Modifier.fillMaxWidth()) {
                        Text("Search tags & cover online", style = MaterialTheme.typography.labelMedium)
                    }
                    SmallOutlined("Cover from gallery", { pickImage.launch("image/*") }, modifier = Modifier.fillMaxWidth())
                    SmallOutlined("Remove cover", { vm.removeCover() }, enabled = st.coverBitmap != null, modifier = Modifier.fillMaxWidth())
                }
            }
            Spacer(Modifier.height(8.dp))

            // ---- Tag ----
            Field("Title", st.title) { st.title = it; st.dirty = true }
            Field("Artist", st.artist) { st.artist = it; st.dirty = true }
            Field("Album", st.album) { st.album = it; st.dirty = true }
            Field("Album artist", st.albumArtist) { st.albumArtist = it; st.dirty = true }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Year", st.year, Modifier.weight(1f), number = true) { st.year = it; st.dirty = true }
                Field("Track no.", st.trackNo, Modifier.weight(1f), number = true) { st.trackNo = it; st.dirty = true }
            }
            Field("Genre", st.genre) { st.genre = it; st.dirty = true }
            val siblings = remember(t.path) { vm.folderSiblings(t) }
            if (siblings.isNotEmpty()) {
                CheckRow("Apply album to the ${siblings.size} other songs in this folder", st.applyToFolder) { st.applyToFolder = it; st.dirty = true }
                if (st.applyToFolder) {
                    Text(
                        "Album, album artist, year, genre" + (if (st.coverChange is walktag.core.CoverChange.Set) ", cover" else "") +
                            " are made the same. Empty titles & track numbers are filled from the album's track list" +
                            (if (st.pickedMeta != null) " on iTunes." else " (pick an online result first to fill them).") ,
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // ---- Lirik ----
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Lyrics", style = MaterialTheme.typography.titleSmall)
                    Text(
                        when {
                            st.lyrics.isBlank() -> "empty"
                            Lrc.isSynced(st.lyrics) -> "time-synced (scrolls on the Walkman)"
                            else -> "plain text (no timestamps)"
                        },
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SmallOutlined("Search lyrics", { vm.searchLyrics() }, enabled = st.busy == null && st.title.isNotBlank())
                Spacer(Modifier.width(6.dp))
                SmallOutlined("Clear", { st.lyrics = ""; st.dirty = true }, enabled = st.lyrics.isNotBlank())
            }
            OutlinedTextField(
                value = st.lyrics, onValueChange = { st.lyrics = it; st.dirty = true },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                placeholder = { Text("[00:12.30]Lyric line…\nor plain text") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 320.dp).padding(vertical = 6.dp),
            )
            Text(
                "Saved as ${t.baseName}.lrc in the same folder (read by the Walkman)" +
                    if (vm.settings.embedLyrics) " and embedded in the tags." else ".",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    st.metaResults?.let { list ->
        var withCover by remember { mutableStateOf(true) }
        PickDialog(
            title = "Pick the matching result",
            onDismiss = { st.metaResults = null },
            header = { CheckRow("Use its cover too", withCover) { withCover = it } },
            items = list,
        ) { m ->
            Column(Modifier.fillMaxWidth().clickable { vm.applyMeta(m, withCover) }.padding(vertical = 8.dp)) {
                Text(m.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${m.artist} • ${m.album}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${m.year}  •  ${fmtDur(m.durationSec)}  (this song ${fmtDur(t.durationSec)})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    st.lyricResults?.let { list ->
        PickDialog(title = "Pick lyrics", onDismiss = { st.lyricResults = null }, items = list) { r ->
            Column(Modifier.fillMaxWidth().clickable { vm.applyLyrics(r) }.padding(vertical = 8.dp)) {
                Text("${r.trackName} — ${r.artistName}", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    (if (!r.syncedLyrics.isNullOrBlank()) "Time-synced" else "Plain text") + "  •  " + fmtDur(r.duration ?: 0.0) + "  •  " + (r.albumName ?: ""),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
                Text(Lrc.toPlain(r.best).lineSequence().filter { it.isNotBlank() }.take(2).joinToString(" / "), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Discard changes?") },
            text = { Text("Your changes haven't been saved.") },
            confirmButton = { TextButton(onClick = { confirmLeave = false; vm.closeEditor() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmLeave = false; vm.saveEditor() }) { Text("Save") } },
        )
    }
}

@Composable
private fun Field(label: String, value: String, modifier: Modifier = Modifier.fillMaxWidth(), number: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        modifier = modifier.padding(vertical = 2.dp),
    )
}

@Composable
private fun <T> PickDialog(title: String, onDismiss: () -> Unit, items: List<T>, header: @Composable () -> Unit = {}, row: @Composable (T) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                header()
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(items) { row(it); HorizontalDivider() }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

fun fmtDur(sec: Double): String {
    if (sec <= 0) return "-:--"
    val s = sec.toInt()
    return "%d:%02d".format(s / 60, s % 60)
}
