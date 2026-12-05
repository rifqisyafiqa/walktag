package walktag.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.material3.Switch
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import walktag.core.Library
import walktag.core.Organizer
import walktag.core.Track

// ---------------- Tidy genres ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GenresScreen(vm: AppViewModel) {
    var group by remember { mutableStateOf(true) }
    val plan = remember(vm.tracks, group) { vm.genrePlan(group) }
    // Unticked variants are left as they are.
    var off by remember(plan) { mutableStateOf(emptySet<String>()) }
    val chosen = plan.filter { it.from !in off }
    val songs = chosen.sumOf { it.count }
    val before = remember(vm.tracks) { vm.tracks.map { it.genre.trim() }.filter { it.isNotEmpty() }.toSet() }
    val after = before.map { g -> chosen.firstOrNull { it.from == g }?.to ?: g }.toSet()
    var confirm by remember { mutableStateOf(false) }

    Scaffold(
        topBar = { TopAppBar(navigationIcon = { BackIcon { vm.screen = Screen.HOME } }, title = { Text("Tidy genres") }) },
        snackbarHost = { MessageBar(vm) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Column(Modifier.padding(horizontal = 14.dp)) {
                Text(
                    "${before.size} genres → ${after.size} genres. Different spellings/languages of the same genre are merged " +
                        "(e.g. \"Hip Hop\", \"Rap/Hip-Hop\", \"ヒップホップ\" → Hip-Hop/Rap).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SwitchRow("Merge subgenres into their parent (Post-Rock → Rock)", group) { group = it }
                Button(
                    onClick = { confirm = true }, enabled = songs > 0 && vm.batch == null,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                ) { Text("Apply to $songs songs") }
            }
            if (plan.isEmpty()) {
                Text("Genres are already tidy 🎉", modifier = Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyColumn(Modifier.fillMaxSize()) {
                val byTarget = plan.groupBy { it.to }
                byTarget.forEach { (target, changes) ->
                    item(key = "h:$target") {
                        Text(
                            target, fontWeight = FontWeight.Bold, color = Accent,
                            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 2.dp),
                        )
                    }
                    items(changes, key = { "c:${it.from}" }) { c ->
                        Row(
                            Modifier.fillMaxWidth().clickable { off = if (c.from in off) off - c.from else off + c.from }.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = c.from !in off, onCheckedChange = { off = if (it) off - c.from else off + c.from })
                            Column(Modifier.weight(1f)) {
                                Text(c.from, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${c.count} songs" + if (c.subgenre) " · subgenre" else "",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Change the genre of $songs songs?") },
            text = { Text("The genre tag in each song file is rewritten. It runs in the background and can be stopped; songs already changed stay changed.") },
            confirmButton = { TextButton(onClick = { confirm = false; vm.applyGenres(chosen.associate { it.from to it.to }) }) { Text("Apply") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

// ---------------- Corrupt files ----------------

private sealed interface DeleteAsk {
    class Files(val files: List<Track>, val label: String) : DeleteAsk
    class Folders(val folders: List<BrokenFolder>) : DeleteAsk
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrokenScreen(vm: AppViewModel) {
    val folders = remember(vm.tracks) { vm.brokenFolders() }
    val suspects = remember(vm.tracks) { vm.suspectTracks() }
    val suspectFolders = remember(vm.tracks) { vm.suspectFolders() }
    var ask by remember { mutableStateOf<DeleteAsk?>(null) }
    val allBroken = folders.flatMap { it.broken }
    val idle = vm.batch == null

    Scaffold(
        topBar = { TopAppBar(navigationIcon = { BackIcon { vm.screen = Screen.HOME } }, title = { Text("Corrupt files") }) },
        snackbarHost = { MessageBar(vm) },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            vm.batch?.let { b -> item { Text(b, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp)) } }
            if (folders.isEmpty() && suspects.isEmpty()) {
                item { Text("No corrupt files 🎉", modifier = Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (folders.isNotEmpty()) {
                item {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                        Header("Can't be opened (${allBroken.size})")
                        Text(
                            "${allBroken.size} files can't be opened as audio (corrupt / empty / incomplete copy), " +
                                "${fmtMb(allBroken.sumOf { it.size })} in total. The Walkman can't play them either; deleting them frees space on the card.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = { ask = DeleteAsk.Files(allBroken, "all ${allBroken.size} corrupt files") }, enabled = idle,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        ) { Text("Delete only the corrupt files (${fmtMb(allBroken.sumOf { it.size })})") }
                        OutlinedButton(
                            onClick = { ask = DeleteAsk.Folders(folders) }, enabled = idle,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Delete all ${folders.size} folders that hold them", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                items(folders, key = { "f:" + it.folder }) { f ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(prettyPath(f.folder), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${f.broken.size} of ${f.audioCount} songs corrupt · ${fmtMb(f.brokenBytes)}" +
                                if (f.suggestFolder) " · deleting the folder is suggested" else " · ${f.goodCount} still play fine",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (f.suggestFolder) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        f.broken.take(6).forEach {
                            Text("• ${it.fileName} (${fmtMb(it.size)})", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (f.broken.size > 6) Text("• …and ${f.broken.size - 6} more", style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(4.dp))
                        Row {
                            SmallOutlined("Delete corrupt (${f.broken.size})", { ask = DeleteAsk.Files(f.broken, "${f.broken.size} corrupt files in ${f.folder.substringAfterLast('/')}") }, enabled = idle)
                            Spacer(Modifier.width(8.dp))
                            SmallOutlined("Delete folder", { ask = DeleteAsk.Folders(listOf(f)) }, enabled = idle)
                        }
                    }
                    HorizontalDivider()
                }
            }
            if (suspects.isNotEmpty()) {
                item {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                        Header("May not play (${suspects.size})")
                        Text(
                            "These open fine, but the audio looks damaged: cut short (an incomplete copy), empty, or in a format " +
                                "most players can't play. Play one to check. Nothing here is deleted unless you choose to.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = { ask = DeleteAsk.Files(suspects, "all ${suspects.size} files that may not play") }, enabled = idle,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        ) { Text("Delete only these files (${fmtMb(suspects.sumOf { it.size })})") }
                        OutlinedButton(
                            onClick = { ask = DeleteAsk.Folders(suspectFolders) }, enabled = idle,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Delete all ${suspectFolders.size} folders that hold them", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                items(suspectFolders, key = { "sf:" + it.folder }) { f ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(prettyPath(f.folder), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${f.broken.size} of ${f.audioCount} songs may not play" +
                                if (f.goodCount > 0) " · ${f.goodCount} play fine" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (f.suggestFolder) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        f.broken.take(6).forEach { t ->
                            Text("• ${t.fileName} (${fmtDur(t.durationSec)}, ${fmtMb(t.size)})", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("   ${t.playIssue}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (f.broken.size > 6) Text("• …and ${f.broken.size - 6} more", style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(4.dp))
                        Row {
                            SmallOutlined(
                                if (f.broken.size == 1) "Delete this file" else "Delete these (${f.broken.size})",
                                { ask = DeleteAsk.Files(f.broken, if (f.broken.size == 1) f.broken.single().fileName else "${f.broken.size} files in ${f.folder.substringAfterLast('/')}") },
                                enabled = idle,
                            )
                            Spacer(Modifier.width(8.dp))
                            SmallOutlined("Delete folder", { ask = DeleteAsk.Folders(listOf(f)) }, enabled = idle)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }

    when (val a = ask) {
        is DeleteAsk.Files -> AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text("Delete permanently?") },
            text = { Text("Deletes ${a.label} (${fmtMb(a.files.sumOf { it.size })}) and their .lrc/.txt files from the memory card. Each file is checked again first; files that turn out fine are kept. This can't be undone.") },
            confirmButton = { TextButton(onClick = { ask = null; vm.deleteBadFiles(a.files) }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
        )
        is DeleteAsk.Folders -> DeleteFoldersDialog(a.folders, onDismiss = { ask = null }) { ask = null; vm.deleteFolders(a.folders.map { it.folder }) }
        null -> {}
    }
}

@Composable
private fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = Accent, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
}

/** Strong confirmation: shows how many good songs go too, and asks to acknowledge that. */
@Composable
private fun DeleteFoldersDialog(folders: List<BrokenFolder>, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val good = folders.sumOf { it.goodCount }
    var understood by remember { mutableStateOf(good == 0) }
    val one = folders.size == 1
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (one) "Delete this whole folder?" else "Delete ${folders.size} whole folders?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Everything in ${if (one) "it" else "them"} is deleted permanently: ${folders.sumOf { it.audioCount }} songs " +
                        "(${folders.sumOf { it.broken.size }} damaged, $good that still play fine), plus lyrics, covers and any other files. This can't be undone.",
                )
                Spacer(Modifier.height(8.dp))
                folders.take(30).forEach { f ->
                    Text(
                        "• ${f.folder.substringAfterLast('/')} — ${f.broken.size} damaged" + if (f.goodCount > 0) ", ${f.goodCount} good" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (f.goodCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (folders.size > 30) Text("• …and ${folders.size - 30} more", style = MaterialTheme.typography.bodySmall)
                if (good > 0) {
                    Spacer(Modifier.height(6.dp))
                    CheckRow("I understand $good good songs will be deleted too", understood) { understood = it }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = understood) {
                Text(if (one) "Delete folder" else "Delete ${folders.size} folders", color = if (understood) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------- Organize folders ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrganizeScreen(vm: AppViewModel) {
    val plan = vm.organizePlan
    var off by remember(plan) { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf(false) }
    val chosen = plan?.groups.orEmpty().filter { it.key !in off }
    val songs = chosen.sumOf { it.tracks.size }

    Scaffold(
        topBar = { TopAppBar(navigationIcon = { BackIcon { vm.screen = Screen.HOME } }, title = { Text("Organize folders") }) },
        snackbarHost = { MessageBar(vm) },
        bottomBar = {
            if (plan != null && plan.groups.isNotEmpty()) {
                Button(
                    onClick = { confirm = true }, enabled = songs > 0 && vm.batch == null,
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                ) { Text("Organize $songs songs…") }
            }
        },
    ) { pad ->
        if (plan == null) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text("Building preview…")
                }
            }
            return@Scaffold
        }
        val root = plan.root
        fun rel(p: String) = p.removePrefix(root).trimStart('/').ifEmpty { "(music folder)" }
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    Text(
                        "Songs go into  Artist › Album › song,  using each song's tags (album artist first). " +
                            "This is only a preview: nothing is moved until you tap Organize.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "${plan.moveCount} songs from ${plan.groups.map { it.source }.distinct().size} folders will move · " +
                            "${plan.inPlace} already in place · ${plan.skipped.size} skipped",
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (plan.groups.isNotEmpty()) {
                        Header("Example")
                        ExampleTree(plan)
                    }
                }
            }
            if (plan.groups.isNotEmpty()) {
                item { Column(Modifier.padding(horizontal = 14.dp)) { Header("Will move (${plan.groups.size} folders) — untick to leave one as it is") } }
            }
            items(plan.groups, key = { "g:" + it.key }) { g ->
                Row(
                    Modifier.fillMaxWidth().clickable { off = if (g.key in off) off - g.key else off + g.key }.padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Checkbox(checked = g.key !in off, onCheckedChange = { off = if (it) off - g.key else off + g.key })
                    Column(Modifier.weight(1f).padding(top = 4.dp)) {
                        Text(rel(g.target), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("from  ${rel(g.source)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${g.tracks.size} songs" +
                                (if (g.extras.isNotEmpty()) " + ${g.extras.size} other files (lyrics, cover…)" else "") +
                                if (g.wholeFolder) " · whole folder" else "",
                            style = MaterialTheme.typography.labelSmall, color = Accent,
                        )
                        g.tracks.take(3).forEach { Text("♪ ${it.fileName}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        if (g.tracks.size > 3) Text("…and ${g.tracks.size - 3} more", style = MaterialTheme.typography.labelSmall)
                    }
                }
                HorizontalDivider()
            }
            if (plan.skipped.isNotEmpty()) {
                item {
                    Column(Modifier.padding(horizontal = 14.dp)) {
                        Header("Skipped (${plan.skipped.size}) — fix their tags first")
                        plan.skipped.groupBy { it.reason.substringBefore(" in ") }.forEach { (reason, list) ->
                            Text("$reason: ${list.size}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                            list.take(5).forEach { s ->
                                Text("• ${rel(s.track.path)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (list.size > 5) Text("• …and ${list.size - 5} more", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Move $songs songs?") },
            text = {
                Text(
                    "Songs from ${chosen.size} folders are moved into Artist / Album folders, together with their lyrics and covers. " +
                        "Files are moved, never overwritten or deleted; folders left empty are removed.\n\n" +
                        "Playlists in your music player that contain moved songs may lose them, because the songs get a new location. " +
                        "Keep the Walkman on while it runs.",
                )
            },
            confirmButton = { TextButton(onClick = { confirm = false; vm.organize(chosen) }) { Text("Organize") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

/** Before → after for the first few albums, drawn as a small folder tree. */
@Composable
private fun ExampleTree(plan: Organizer.Plan) {
    val root = plan.root
    val sample = plan.groups.sortedByDescending { it.wholeFolder }.take(3)
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp)
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(8.dp)).padding(10.dp)
            .heightIn(max = 420.dp),
    ) {
        Text("Now", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        sample.forEach { g ->
            Text("📁 " + g.source.removePrefix(root).trimStart('/').ifEmpty { root.substringAfterLast('/') }, style = mono, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("    ♪ " + g.tracks.first().fileName, style = mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(8.dp))
        Text("After", style = MaterialTheme.typography.labelMedium, color = Accent)
        Text("📁 " + root.substringAfterLast('/'), style = mono)
        sample.groupBy { it.target.removePrefix("$root/").substringBefore('/') }.forEach { (artist, gs) ->
            Text("  └ 📁 $artist", style = mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
            gs.forEach { g ->
                val albumPath = g.target.removePrefix("$root/$artist/")
                Text("      └ 📁 $albumPath", style = mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                g.tracks.take(2).forEach { Text("          ♪ ${it.fileName}", style = mono, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (g.tracks.size > 2) Text("          … ${g.tracks.size - 2} more", style = mono)
            }
        }
    }
}

fun fmtMb(bytes: Long): String = if (bytes < 1_048_576) "%.0f KB".format(bytes / 1024.0) else "%.0f MB".format(bytes / 1_048_576.0)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(vm: AppViewModel) {
    val prep = vm.importPrep
    val plan = prep?.plan
    var off by remember(prep) { mutableStateOf(emptySet<String>()) }
    var deleteOriginals by remember { mutableStateOf(vm.settings.importDelete) }
    var confirm by remember { mutableStateOf(false) }
    val chosen = plan?.groups.orEmpty().filter { it.key !in off }
    val songs = chosen.sumOf { it.tracks.size }
    val bytes = chosen.sumOf { it.bytes }

    Scaffold(
        topBar = { TopAppBar(navigationIcon = { BackIcon { vm.closeImport() } }, title = { Text("Import downloads") }) },
        snackbarHost = { MessageBar(vm) },
        bottomBar = {
            if (plan != null && plan.groups.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth().clickable { deleteOriginals = !deleteOriginals }, verticalAlignment = Alignment.CenterVertically) {
                        Text("Delete the downloaded copies after import", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Switch(checked = deleteOriginals, onCheckedChange = { deleteOriginals = it })
                    }
                    if (deleteOriginals && (prep?.cantDelete ?: 0) > 0) Text(
                        "${prep?.cantDelete} downloads are on the microSD, outside the music folder: Android won't let WalkTag delete those, so they stay.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = { confirm = true }, enabled = songs > 0 && vm.batch == null, modifier = Modifier.fillMaxWidth()) {
                        Text("Import $songs songs (${fmtMb(bytes)})…")
                    }
                }
            }
        },
    ) { pad ->
        if (prep == null || plan == null) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(20.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp))
                    Text(vm.importStatus ?: "Building preview…")
                }
            }
            return@Scaffold
        }
        val root = plan.root
        fun rel(p: String) = p.removePrefix(root).trimStart('/').ifEmpty { "(music folder)" }
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    Text(
                        "New songs in ${prep.importDirs.joinToString(" and ") { prettyPath(it) }} are copied into  Artist › Album › song  in your music folder. " +
                            "Zip files are unpacked first. Covers and lyrics are completed afterwards, and your music player is told about them. " +
                            "This is only a preview: nothing is copied until you tap Import.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "${plan.moveCount} songs ready · ${plan.skipped.size} skipped" +
                            if (prep.downloading > 0) " · ${prep.downloading} still downloading (ignored)" else "",
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (prep.edits.isNotEmpty()) {
                        Text("${prep.edits.size} songs had missing tags; they were found online and are written to the imported copy.", style = MaterialTheme.typography.labelSmall, color = Accent)
                    }
                    prep.notes.forEach { Text("⚠ $it", style = MaterialTheme.typography.labelSmall, color = Color(0xFFFFB74D)) }
                    if (plan.groups.isEmpty() && plan.skipped.isEmpty()) {
                        Spacer(Modifier.height(16.dp)); Text("Nothing new to import.")
                    }
                    if (plan.groups.isNotEmpty()) {
                        Header("Example")
                        ImportExample(prep)
                    }
                }
            }
            if (plan.groups.isNotEmpty()) {
                item { Column(Modifier.padding(horizontal = 14.dp)) { Header("Will import (${plan.groups.size} albums) — untick to leave one in Download") } }
            }
            items(plan.groups, key = { "i:" + it.key }) { g ->
                Row(
                    Modifier.fillMaxWidth().clickable { off = if (g.key in off) off - g.key else off + g.key }.padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Checkbox(checked = g.key !in off, onCheckedChange = { off = if (it) off - g.key else off + g.key })
                    Column(Modifier.weight(1f).padding(top = 4.dp)) {
                        Text(rel(g.target), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("from  ${prep.label(g.source)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val looked = g.tracks.count { it.path in prep.edits }
                        Text(
                            "${g.tracks.size} songs · ${fmtMb(g.bytes)}" +
                                (if (g.extras.isNotEmpty()) " + ${g.extras.size} other files (lyrics, cover…)" else "") +
                                if (looked > 0) " · tags found online for $looked" else "",
                            style = MaterialTheme.typography.labelSmall, color = Accent,
                        )
                        g.tracks.take(3).forEach { Text("♪ ${it.fileName}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        if (g.tracks.size > 3) Text("…and ${g.tracks.size - 3} more", style = MaterialTheme.typography.labelSmall)
                    }
                }
                HorizontalDivider()
            }
            if (plan.skipped.isNotEmpty()) {
                item {
                    Column(Modifier.padding(horizontal = 14.dp)) {
                        Header("Skipped (${plan.skipped.size}) — left where they are")
                        plan.skipped.groupBy { it.reason.substringBefore(" (") }.forEach { (reason, list) ->
                            Text("$reason: ${list.size}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                            list.take(5).forEach { s ->
                                Text("• ${prep.label(s.track.path)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (list.size > 5) Text("• …and ${list.size - 5} more", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }
        }
    }

    if (confirm && prep != null) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Import $songs songs?") },
            text = {
                Text(
                    "Songs from ${chosen.size} albums are copied into Artist / Album folders (${fmtMb(bytes)}), with their lyrics and covers. " +
                        "Nothing in your music folder is overwritten.\n\n" +
                        (if (deleteOriginals) "After each song is copied and checked, its downloaded copy (and the zip, once fully imported) is deleted from ${prep.importDirs.joinToString(" and ") { prettyPath(it) }}."
                        else "The downloaded copies stay in ${prep.importDirs.joinToString(" and ") { prettyPath(it) }}.") +
                        "\n\nKeep the Walkman on while it runs.",
                )
            },
            confirmButton = { TextButton(onClick = { confirm = false; vm.runImport(prep!!, chosen, deleteOriginals) }) { Text("Import") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ImportExample(prep: AppViewModel.ImportPrep) {
    val plan = prep.plan
    val root = plan.root
    val sample = plan.groups.take(3)
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp)
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(8.dp)).padding(10.dp)) {
        Text("In Download", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        sample.forEach { g ->
            Text(prep.label(g.source).let { if (it.startsWith("📦")) it else "📁 $it" }, style = mono, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("    ♪ " + g.tracks.first().fileName, style = mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(8.dp))
        Text("After import", style = MaterialTheme.typography.labelMedium, color = Accent)
        Text("📁 " + root.substringAfterLast('/'), style = mono)
        sample.groupBy { it.target.removePrefix("$root/").substringBefore('/') }.forEach { (artist, gs) ->
            Text("  └ 📁 $artist", style = mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
            gs.forEach { g ->
                Text("      └ 📁 " + g.target.removePrefix("$root/$artist/"), style = mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                g.tracks.take(2).forEach { Text("          ♪ ${it.fileName}", style = mono, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (g.tracks.size > 2) Text("          … ${g.tracks.size - 2} more", style = mono)
            }
        }
    }
}
