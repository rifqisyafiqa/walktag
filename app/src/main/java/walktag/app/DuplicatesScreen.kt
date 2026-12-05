package walktag.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import walktag.core.Track

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DuplicatesScreen(vm: AppViewModel) {
    var confirm by remember { mutableStateOf(false) }
    val selected = vm.duplicates.flatMap { it.remove }.filter { it.path in vm.dupSelected }
    val bytes = selected.sumOf { it.size }

    Scaffold(
        topBar = { TopAppBar(navigationIcon = { BackIcon { vm.screen = Screen.HOME } }, title = { Text("Duplicate songs") }) },
        snackbarHost = { MessageBar(vm) },
        bottomBar = {
            if (vm.duplicates.isNotEmpty()) {
                Button(
                    onClick = { confirm = true }, enabled = selected.isNotEmpty() && vm.batch == null,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                ) { Text(vm.batch ?: "Delete ${selected.size} files (${"%.1f".format(bytes / 1_048_576.0)} MB)") }
            }
        },
    ) { pad ->
        if (vm.duplicates.isEmpty()) {
            Box(Modifier.padding(pad).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text("No duplicate songs 👍", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item {
                Text(
                    "Songs count as the same when title & artist match and the length is nearly the same. " +
                        "The best-quality version (lossless > bit depth > sample rate > bitrate) is kept; the others are ticked for deletion.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            items(vm.duplicates, key = { it.keep.path }) { g ->
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(10.dp)).padding(8.dp)
                ) {
                    Text(
                        listOf(g.keep.artist, g.keep.displayTitle).filter { it.isNotBlank() }.joinToString(" — "),
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    DupRow(g.keep, keep = true, checked = false) {}
                    g.remove.forEach { t -> DupRow(t, keep = false, checked = t.path in vm.dupSelected) { vm.toggleDup(t.path) } }
                }
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete ${selected.size} files?") },
            text = { Text("The files are deleted permanently from the Walkman's storage. Their .lrc is moved to the kept version when needed.") },
            confirmButton = { TextButton(onClick = { confirm = false; vm.deleteSelectedDuplicates() }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun DupRow(t: Track, keep: Boolean, checked: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !keep, onClick = onToggle).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (keep) {
            Text("KEEP", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.Black,
                modifier = Modifier.padding(horizontal = 6.dp).background(Color(0xFF7BD88F), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
        } else {
            Checkbox(checked = checked, onCheckedChange = { onToggle() })
        }
        Column(Modifier.weight(1f)) {
            Text(t.fileName, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${t.qualityLabel} • ${fmtDur(t.durationSec)} • ${"%.1f".format(t.size / 1_048_576.0)} MB • ${prettyPath(t.path.substringBeforeLast('/'))}",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
    }
}
