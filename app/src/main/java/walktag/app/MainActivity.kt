package walktag.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { WalkTagTheme { App(vm) } }
    }

    override fun onResume() {
        super.onResume()
        // Opening the app scans for new files only when the last scan is older than the chosen interval.
        if (hasStoragePermission() && vm.rootPath != null) { vm.rescanIfDue(); vm.checkImports() }
    }

    fun hasStoragePermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
}

val Accent = Color(0xFFE8642C)

@Composable
fun WalkTagTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            onPrimary = Color.White,
            secondary = Color(0xFF9CC3FF),
            background = Color(0xFF121212),
            surface = Color(0xFF121212),
            surfaceVariant = Color(0xFF242424),
            surfaceContainer = Color(0xFF1C1C1C),
            surfaceContainerHigh = Color(0xFF242424),
            error = Color(0xFFFF7A6E),
        ),
        content = content,
    )
}

@Composable
fun App(vm: AppViewModel) {
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) { vm.rescanIfDue(); vm.checkImports() } else vm.message = "Storage permission is needed to read your songs"
    }
    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.onFolderPicked(uri)
    }
    LaunchedEffect(Unit) {
        permLauncher.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
    }
    BackHandler(enabled = vm.screen != Screen.HOME) {
        when (vm.screen) { Screen.EDITOR -> vm.closeEditor(); Screen.IMPORT -> vm.closeImport(); else -> vm.screen = Screen.HOME }
    }
    when (vm.screen) {
        Screen.HOME -> HomeScreen(vm, onPickFolder = { folderLauncher.launch(null) })
        Screen.EDITOR -> vm.editor?.let { EditorScreen(vm, it) }
        Screen.DUPLICATES -> DuplicatesScreen(vm)
        Screen.GENRES -> GenresScreen(vm)
        Screen.BROKEN -> BrokenScreen(vm)
        Screen.ORGANIZE -> OrganizeScreen(vm)
        Screen.IMPORT -> ImportScreen(vm)
    }
}
