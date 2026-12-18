package com.orangemedia

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    object Home : Screen
    object Settings : Screen
    object Privacy : Screen
    object Gate : Screen
    object Vault : Screen
    data class Play(val src: PlaySource) : Screen
}

private fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

// ============================================================ ROOT / NAVIGATION
@Composable
fun AppRoot(vm: MainViewModel) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as App
    val unlocked by app.store.unlocked.collectAsState()
    var stack by remember { mutableStateOf<List<Screen>>(listOf(Screen.Home)) }

    BackHandler(stack.size > 1) {
        // Leaving the vault locks it, so a password is needed every time.
        if (stack.last() == Screen.Vault || (stack.last() as? Screen.Play)?.src is PlaySource.Vault) {
            if (stack.last() == Screen.Vault) app.store.lock() else stack = stack.dropLast(1)
        } else stack = stack.dropLast(1)
    }

    // When the vault locks (manual / background / inactivity) eject every vault screen.
    LaunchedEffect(unlocked) {
        if (!unlocked) stack = stack.filter { it != Screen.Vault && !((it as? Screen.Play)?.src is PlaySource.Vault) }
    }

    // Inactivity auto-lock (configurable).
    LaunchedEffect(unlocked) {
        if (unlocked) {
            app.session.touch()
            while (true) {
                delay(1000)
                if (stack.last() is Screen.Play || app.session.externalFlow) app.session.touch()
                if (SystemClock.elapsedRealtime() - app.session.lastTouch > app.auth.timeoutSec * 1000L) {
                    app.store.lock()
                    toast(ctx, "Vault locked (inactivity)")
                    break
                }
            }
        }
    }

    // No screenshots / recents thumbnails while vault content or the password gate is visible.
    SideEffect {
        val w = (ctx as Activity).window
        if (unlocked || stack.last() == Screen.Gate) w.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else w.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun push(s: Screen) { stack = stack + s }

    Crossfade(stack.last(), label = "nav") { s ->
        when (s) {
            Screen.Home -> HomeScreen(vm, onSettings = { push(Screen.Settings) }, onPlay = { push(Screen.Play(it)) })
            Screen.Settings -> SettingsScreen(onBack = { stack = stack.dropLast(1) }, onPrivacy = { push(Screen.Privacy) })
            Screen.Privacy -> PrivacyScreen(onBack = { stack = stack.dropLast(1) }, onOpenVault = {
                if (app.store.unlocked.value) push(Screen.Vault) else push(Screen.Gate)
            })
            Screen.Gate -> GateScreen(onBack = { stack = stack.dropLast(1) }, onUnlocked = {
                stack = stack.dropLast(1) + Screen.Vault
            })
            Screen.Vault -> VaultScreen(onLock = { app.store.lock() }, onPlay = { push(Screen.Play(it)) })
            is Screen.Play -> PlayerScreen(s.src, onBack = { stack = stack.dropLast(1) })
        }
    }
}

// ============================================================ SHARED BITS
@Composable
fun TopBar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Text(
            title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (onBack == null) Orange else Color.White,
            modifier = Modifier.weight(1f).padding(start = if (onBack == null) 12.dp else 0.dp),
        )
        actions()
    }
}

@Composable
fun Tabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth()) {
        labels.forEachIndexed { i, t ->
            val on = i == selected
            Column(Modifier.weight(1f).clickable { onSelect(i) }.padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(t, color = if (on) Orange else TextDim, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                Spacer(Modifier.height(6.dp))
                Box(Modifier.height(3.dp).fillMaxWidth(0.5f).background(if (on) Orange else Color.Transparent, RoundedCornerShape(2.dp)))
            }
        }
    }
}

@Composable
private fun SettingsRow(icon: ImageVector, title: String, subtitle: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Orange)
        Column(Modifier.padding(start = 16.dp)) {
            Text(title, fontSize = 16.sp)
            if (subtitle != null) Text(subtitle, color = TextDim, fontSize = 13.sp)
        }
    }
}

private fun requiredPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 33 -> arrayOf(android.Manifest.permission.READ_MEDIA_VIDEO, android.Manifest.permission.READ_MEDIA_AUDIO)
    Build.VERSION.SDK_INT >= 29 -> arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
    else -> arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
}

private fun hasPermissions(ctx: Context, perms: Array<String>) =
    perms.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

// ============================================================ HOME (normal library)
@Composable
fun HomeScreen(vm: MainViewModel, onSettings: () -> Unit, onPlay: (PlaySource) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val perms = remember { requiredPermissions() }
    var granted by remember { mutableStateOf(hasPermissions(ctx, perms)) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasPermissions(ctx, perms)
        if (granted) vm.refresh()
    }
    LaunchedEffect(Unit) { if (granted) vm.refresh() else permLauncher.launch(perms) }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    val videos by vm.videos.collectAsState()
    val music by vm.music.collectAsState()
    val loading by vm.loading.collectAsState()
    val lib = if (tab == 0) videos else music
    val ui = remember(lib) { lib.map { UiItem(it.id.toString(), it.name, it.size, it.durationMs, it.addedMs, it.isVideo) } }
    val byKey = remember(lib) { lib.associateBy { it.id.toString() } }

    var renameT by remember { mutableStateOf<LibItem?>(null) }
    var deleteT by remember { mutableStateOf<List<LibItem>?>(null) }
    var detailsT by remember { mutableStateOf<LibItem?>(null) }
    var shareT by remember { mutableStateOf<List<LibItem>?>(null) }
    var pending by remember { mutableStateOf<(() -> Outcome)?>(null) }
    var outcome by remember { mutableStateOf<Outcome?>(null) }

    fun runOp(op: () -> Outcome) {
        scope.launch {
            outcome = withContext(Dispatchers.IO) { runCatching(op).getOrElse { Outcome.Error(it.message ?: "Operation failed") } }
        }
    }

    val senderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val next = pending
        pending = null
        if (res.resultCode == Activity.RESULT_OK && next != null) runOp(next) else toast(ctx, "Cancelled")
    }

    LaunchedEffect(outcome) {
        when (val o = outcome) {
            null -> {}
            is Outcome.Done -> { toast(ctx, o.message); outcome = null; vm.refresh() }
            is Outcome.Error -> { toast(ctx, o.message); outcome = null }
            is Outcome.NeedsUser -> {
                pending = o.next
                outcome = null
                senderLauncher.launch(IntentSenderRequest.Builder(o.sender).build())
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar("ORANGE MEDIA", null) { IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, "Settings", tint = Orange) } }
        Tabs(listOf("Videos", "Music"), tab) { tab = it }
        if (!granted) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Media access is needed to show your library.", color = TextDim)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { permLauncher.launch(perms) }, colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Color.Black)) {
                    Text("Allow access")
                }
            }
        } else {
            MediaBrowser(
                items = ui, loading = loading,
                emptyText = if (tab == 0) "No videos found" else "No music found",
                thumb = { u -> byKey[u.key]?.let { ThumbUtil.library(ctx, it) } },
                onRefresh = { vm.refresh() },
                onOpen = { u -> byKey[u.key]?.let { onPlay(PlaySource.Device(it.uri, it.name, it.isVideo)) } },
                onRename = { u -> renameT = byKey[u.key] },
                onDetails = { u -> detailsT = byKey[u.key] },
                onDelete = { l -> deleteT = l.mapNotNull { byKey[it.key] } },
                extraActions = listOf(BrowserAction("Share", Icons.Filled.Share) { l -> shareT = l.mapNotNull { byKey[it.key] } }),
            )
        }
    }

    renameT?.let { item ->
        RenameDialog(item.name, onConfirm = { base -> renameT = null; runOp { LibraryRepo.rename(ctx, item, base) } }, onDismiss = { renameT = null })
    }
    deleteT?.let { list ->
        DeleteDialog(list.size, list.sumOf { it.size }, vault = false,
            onConfirm = { deleteT = null; runOp { LibraryRepo.delete(ctx, list) } }, onDismiss = { deleteT = null })
    }
    detailsT?.let { item -> LibraryDetails(item) { detailsT = null } }
    shareT?.let { list ->
        OrangeDialog("Share ${list.size} file(s)?", { shareT = null }, "Share", {
            shareT = null
            val intent = if (list.size == 1) Intent(Intent.ACTION_SEND).apply {
                type = list[0].mime.ifEmpty { "*/*" }
                putExtra(Intent.EXTRA_STREAM, list[0].uri)
                clipData = ClipData.newRawUri(null, list[0].uri)
            } else Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(list.map { it.uri }))
            }
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(intent, "Share"))
        }) { Text("${formatSize(list.sumOf { it.size })} will be sent to the app you choose next.") }
    }
}

@Composable
private fun LibraryDetails(item: LibItem, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val codecs by produceState<Pair<String, String>?>(null, item) {
        value = withContext(Dispatchers.IO) { MediaInfo.codecs(ctx, item.uri) }
    }
    val rows = buildList {
        add("Filename" to item.name)
        add("Extension" to item.name.substringAfterLast('.', "").ifEmpty { "—" })
        add("Total size" to "${formatSize(item.size)} (${item.size} bytes)")
        add("Duration" to formatDuration(item.durationMs))
        if (item.isVideo) add("Resolution" to if (item.width > 0) "${item.width} × ${item.height}" else "Not available")
        val c = codecs
        if (item.isVideo) add("Video codec" to (c?.let { prettyCodec(it.first) } ?: "Reading…"))
        add("Audio codec" to (c?.let { prettyCodec(it.second) } ?: "Reading…"))
        add("Date added" to formatDate(item.addedMs))
        add("Date modified" to formatDate(item.modifiedMs))
        add("Storage location" to item.path.ifEmpty { "Unknown" })
    }
    DetailsDialog("File details", rows, onDismiss)
}

// ============================================================ SETTINGS → PRIVACY
@Composable
fun SettingsScreen(onBack: () -> Unit, onPrivacy: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopBar("Settings", onBack)
        SettingsRow(Icons.Filled.Security, "Privacy & Security", "Private folder, auto-lock, password", onPrivacy)
    }
}

@Composable
fun PrivacyScreen(onBack: () -> Unit, onOpenVault: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as App
    val unlocked by app.store.unlocked.collectAsState()
    var timeout by remember { mutableIntStateOf(app.auth.timeoutSec) }
    var timeoutDialog by remember { mutableStateOf(false) }
    var pwDialog by remember { mutableStateOf(false) }

    fun label(s: Int) = if (s < 60) "$s seconds" else "${s / 60} minute${if (s >= 120) "s" else ""}"

    Column(Modifier.fillMaxSize()) {
        TopBar("Privacy & Security", onBack)
        SettingsRow(Icons.Filled.Lock, "Private Folder", if (unlocked) "Unlocked — tap to open" else "Password required", onOpenVault)
        SettingsRow(Icons.Filled.Timer, "Auto-lock after inactivity", label(timeout) + " (also locks when app is left)") { timeoutDialog = true }
        if (app.auth.isSet()) SettingsRow(Icons.Filled.Password, "Change vault password", "Requires your current password") { pwDialog = true }
        if (unlocked) SettingsRow(Icons.Filled.LockOpen, "Lock vault now", null) { app.store.lock() }
    }

    if (timeoutDialog) {
        OrangeDialog("Auto-lock", { timeoutDialog = false }) {
            Column {
                listOf(15, 30, 60, 120, 300).forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { app.auth.timeoutSec = s; timeout = s; timeoutDialog = false }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = timeout == s, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = Orange))
                        Text(label(s), Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
    }
    if (pwDialog) ChangePasswordDialog(app, onDismiss = { pwDialog = false })
}

@Composable
private fun ChangePasswordDialog(app: App, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var old by remember { mutableStateOf("") }
    var n1 by remember { mutableStateOf("") }
    var n2 by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    OrangeDialog("Change password", onDismiss, "Change", {
        when {
            n1.length < 8 -> err = "New password must be at least 8 characters"
            n1 != n2 -> err = "New passwords do not match"
            else -> scope.launch {
                busy = true
                val r = withContext(Dispatchers.IO) { app.auth.changePassword(old.toCharArray(), n1.toCharArray()) }
                busy = false
                when (r) {
                    is Verify.Ok -> { toast(ctx, "Password changed"); onDismiss() }
                    is Verify.Wrong -> err = "Current password is incorrect"
                    is Verify.Locked -> err = "Too many attempts. Try again in ${r.ms / 1000}s"
                }
            }
        }
    }, confirmEnabled = !busy && old.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PasswordField(old, { old = it }, "Current password")
            PasswordField(n1, { n1 = it }, "New password (8+ characters)")
            PasswordField(n2, { n2 = it }, "Confirm new password")
            err?.let { Text(it, color = Color(0xFFFF5252), fontSize = 13.sp) }
        }
    }
}

// ============================================================ PASSWORD GATE
@Composable
fun GateScreen(onBack: () -> Unit, onUnlocked: () -> Unit) {
    val app = LocalContext.current.applicationContext as App
    val scope = rememberCoroutineScope()
    var isSet by remember { mutableStateOf(app.auth.isSet()) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var lockMs by remember { mutableLongStateOf(app.auth.lockRemainingMs()) }
    LaunchedEffect(lockMs > 0) { while (lockMs > 0) { delay(1000); lockMs = app.auth.lockRemainingMs() } }

    fun submit() {
        scope.launch {
            busy = true
            error = null
            var ok = false
            if (!isSet) {
                when {
                    pw.length < 8 -> error = "Use at least 8 characters"
                    pw != pw2 -> error = "Passwords do not match"
                    else -> { withContext(Dispatchers.IO) { app.auth.setPassword(pw.toCharArray()) }; isSet = true; ok = true }
                }
            } else {
                when (val r = withContext(Dispatchers.IO) { app.auth.verify(pw.toCharArray()) }) {
                    is Verify.Ok -> ok = true
                    is Verify.Wrong -> { error = "Wrong password"; lockMs = app.auth.lockRemainingMs() }
                    is Verify.Locked -> lockMs = r.ms
                }
            }
            if (ok) {
                try {
                    withContext(Dispatchers.IO) { app.store.unlock() }
                    app.session.touch()
                    pw = ""; pw2 = ""
                    onUnlocked()
                } catch (e: Exception) {
                    error = "Vault could not be opened: ${e.message}"
                }
            }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(if (isSet) "Verify password" else "Create vault password", onBack)
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Filled.Lock, null, tint = Orange, modifier = Modifier.size(56.dp))
            PasswordField(pw, { pw = it }, if (isSet) "Password" else "New password (8+ characters)")
            if (!isSet) PasswordField(pw2, { pw2 = it }, "Confirm password")
            if (lockMs > 0) Text("Too many attempts. Try again in ${lockMs / 1000 + 1}s", color = Color(0xFFFF5252))
            error?.let { Text(it, color = Color(0xFFFF5252)) }
            Button(
                onClick = { submit() }, enabled = !busy && lockMs <= 0 && pw.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Color.Black),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (isSet) "Unlock" else "Create & open vault") }
            if (!isSet) Text("There is no password recovery. If you forget it, vault files cannot be opened.", color = TextDim, fontSize = 12.sp)
        }
    }
}

// ============================================================ VAULT
private class Progress(val title: String, val done: Int, val total: Int, val detail: String = "")

@Composable
fun VaultScreen(onLock: () -> Unit, onPlay: (PlaySource) -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as App
    val store = app.store
    val session = app.session
    val scope = rememberCoroutineScope()
    val entries by store.entries.collectAsState()
    val folders by store.folders.collectAsState()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var folder by rememberSaveable { mutableStateOf<String?>(null) }

    var renameT by remember { mutableStateOf<VaultEntry?>(null) }
    var deleteT by remember { mutableStateOf<List<VaultEntry>?>(null) }
    var detailsT by remember { mutableStateOf<VaultEntry?>(null) }
    var exportT by remember { mutableStateOf<List<VaultEntry>?>(null) }
    var exportIds by remember { mutableStateOf<List<String>?>(null) }
    var moveT by remember { mutableStateOf<List<VaultEntry>?>(null) }
    var newFolder by remember { mutableStateOf(false) }
    var importUris by remember { mutableStateOf<List<android.net.Uri>?>(null) }
    var progress by remember { mutableStateOf<Progress?>(null) }
    var report by remember { mutableStateOf<Pair<String, String>?>(null) }

    val byId = remember(entries) { entries.associateBy { it.id } }
    val shownEntries = remember(entries, tab, folder) {
        entries.filter { it.isVideo == (tab == 0) && (folder == null || it.folder == folder) }
    }
    val ui = remember(shownEntries) { shownEntries.map { UiItem(it.id, it.name, it.size, it.durationMs, it.addedMs, it.isVideo, it.folder) } }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        session.externalFlow = false
        session.touch()
        if (uris.isNotEmpty()) importUris = uris
    }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        session.externalFlow = false
        session.touch()
        val ids = exportIds
        exportIds = null
        if (tree != null && ids != null) {
            scope.launch {
                progress = Progress("Exporting", 0, ids.size)
                val r = try {
                    store.exportTo(tree, ids) { i -> progress = Progress("Exporting", i, ids.size) }
                } catch (e: Exception) { BatchReport(0, listOf(e.message ?: "Export failed")) }
                progress = null
                report = "Export finished" to "Exported ${r.ok} of ${ids.size} file(s)." +
                    if (r.failed.isEmpty()) "" else "\n\nFailed:\n" + r.failed.joinToString("\n")
            }
        }
    }

    fun displayName(u: android.net.Uri) = u.lastPathSegment ?: "file"

    fun doImport(uris: List<android.net.Uri>, deleteOriginals: Boolean) {
        scope.launch {
            var ok = 0
            var notDeleted = 0
            val errors = mutableListOf<String>()
            uris.forEachIndexed { i, u ->
                progress = Progress("Encrypting", i, uris.size, displayName(u))
                try {
                    store.importUri(u, folder ?: "")
                    ok++
                    if (deleteOriginals) {
                        val gone = withContext(Dispatchers.IO) {
                            runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, u) }.getOrDefault(false)
                        }
                        if (!gone) notDeleted++
                    }
                } catch (e: Exception) {
                    errors += "${displayName(u)}: ${e.message}"
                }
            }
            progress = null
            val sb = StringBuilder("Encrypted $ok of ${uris.size} file(s) into the vault.")
            if (notDeleted > 0) sb.append("\n\n$notDeleted original(s) could NOT be deleted automatically. They are still unencrypted in their old location — delete them manually.")
            if (errors.isNotEmpty()) sb.append("\n\nFailed:\n").append(errors.joinToString("\n"))
            report = "Import finished" to sb.toString()
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar("Private Vault", onBack = onLock) {
            IconButton(onClick = { session.externalFlow = true; importPicker.launch(arrayOf("video/*", "audio/*")) }) {
                Icon(Icons.Filled.Add, "Add files", tint = Orange)
            }
            IconButton(onClick = onLock) { Icon(Icons.Filled.Lock, "Lock now", tint = Orange) }
        }
        Tabs(listOf("Videos", "Music"), tab) { tab = it }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val chipColors = FilterChipDefaults.filterChipColors(selectedContainerColor = Orange, selectedLabelColor = Color.Black)
            FilterChip(selected = folder == null, onClick = { folder = null }, label = { Text("All") }, colors = chipColors)
            FilterChip(selected = folder == "", onClick = { folder = "" }, label = { Text("No folder") }, colors = chipColors)
            folders.forEach { f -> FilterChip(selected = folder == f, onClick = { folder = f }, label = { Text(f) }, colors = chipColors) }
            AssistChip(onClick = { newFolder = true }, label = { Text("New folder") }, leadingIcon = { Icon(Icons.Filled.CreateNewFolder, null, tint = Orange) })
        }
        MediaBrowser(
            items = ui, loading = false,
            emptyText = "Nothing here. Tap + to encrypt files into the vault.",
            thumb = { u -> byId[u.key]?.let { store.thumbnail(it) } },
            onRefresh = { /* index is in memory; nothing external to rescan */ },
            onOpen = { u -> onPlay(PlaySource.Vault(u.key, u.name, u.isVideo)) },
            onRename = { u -> renameT = byId[u.key] },
            onDetails = { u -> detailsT = byId[u.key] },
            onDelete = { l -> deleteT = l.mapNotNull { byId[it.key] } },
            extraActions = listOf(
                BrowserAction("Move", Icons.Filled.Folder) { l -> moveT = l.mapNotNull { byId[it.key] } },
                BrowserAction("Export", Icons.Filled.Share) { l -> exportT = l.mapNotNull { byId[it.key] } },
            ),
        )
    }

    renameT?.let { e ->
        RenameDialog(e.name, onConfirm = { base ->
            renameT = null
            try { store.rename(e.id, base) } catch (ex: Exception) { toast(ctx, ex.message ?: "Rename failed") }
        }, onDismiss = { renameT = null })
    }
    deleteT?.let { list ->
        DeleteDialog(list.size, list.sumOf { it.size }, vault = true, onConfirm = {
            deleteT = null
            scope.launch {
                val r = withContext(Dispatchers.IO) { try { store.delete(list.map { it.id }.toSet()) } catch (e: Exception) { BatchReport(0, listOf(e.message ?: "failed")) } }
                if (r.failed.isEmpty()) toast(ctx, "Deleted ${r.ok} file(s)")
                else report = "Partial failure" to "Deleted ${r.ok} of ${list.size}.\n\nCould not delete:\n" + r.failed.joinToString("\n")
            }
        }, onDismiss = { deleteT = null })
    }
    detailsT?.let { e ->
        val rows = buildList {
            add("Filename" to e.name)
            add("Extension" to e.name.substringAfterLast('.', "").ifEmpty { "—" })
            add("Total size" to "${formatSize(e.size)} (${e.size} bytes)")
            add("Duration" to formatDuration(e.durationMs))
            if (e.isVideo) add("Resolution" to if (e.width > 0) "${e.width} × ${e.height}" else "Not available")
            if (e.isVideo) add("Video codec" to prettyCodec(e.videoCodec))
            add("Audio codec" to prettyCodec(e.audioCodec))
            add("Date added" to formatDate(e.addedMs))
            add("Date modified" to "Not tracked inside the vault")
            add("Vault storage" to "Private encrypted vault · AES-256-GCM, 64 KB authenticated chunks, key wrapped by Android Keystore")
            add("Encrypted size on disk" to formatSize(store.encryptedSizeOnDisk(e.id)))
            add("Vault folder" to e.folder.ifEmpty { "No folder" })
        }
        DetailsDialog("File details", rows) { detailsT = null }
    }
    exportT?.let { list ->
        OrangeDialog("Export ${list.size} file(s)?", { exportT = null }, "Choose folder", {
            exportIds = list.map { it.id }
            exportT = null
            session.externalFlow = true
            treePicker.launch(null)
        }) {
            Text("This creates UNENCRYPTED copies (${formatSize(list.sumOf { it.size })}) in the folder you pick. Other apps may be able to read them. The vault copies stay encrypted.")
        }
    }
    moveT?.let { list ->
        var target by remember { mutableStateOf("") }
        OrangeDialog("Move ${list.size} file(s) to…", { moveT = null }, "Move", {
            moveT = null
            try { store.move(list.map { it.id }.toSet(), target) } catch (e: Exception) { toast(ctx, e.message ?: "Move failed") }
        }) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                (listOf("") + folders).forEach { f ->
                    Row(Modifier.fillMaxWidth().clickable { target = f }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = target == f, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = Orange))
                        Text(f.ifEmpty { "No folder" }, Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
    }
    if (newFolder) {
        var name by remember { mutableStateOf("") }
        OrangeDialog("New folder", { newFolder = false }, "Create", {
            try { store.createFolder(name); newFolder = false } catch (e: Exception) { toast(ctx, e.message ?: "Failed") }
        }, confirmEnabled = sanitizeBaseName(name) != null) {
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Folder name") })
        }
    }
    importUris?.let { uris ->
        var del by remember { mutableStateOf(false) }
        OrangeDialog("Add ${uris.size} file(s) to vault?", { importUris = null }, "Encrypt", {
            importUris = null
            doImport(uris, del)
        }) {
            Column {
                Text("Files are encrypted into app-private storage.")
                Row(Modifier.fillMaxWidth().clickable { del = !del }.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = del, onCheckedChange = { del = it }, colors = CheckboxDefaults.colors(checkedColor = Orange, checkmarkColor = Color.Black))
                    Text("Delete originals after encrypting (only if the source allows it)", fontSize = 13.sp)
                }
            }
        }
    }
    progress?.let { ProgressDialog(it.title, it.done, it.total, it.detail) }
    report?.let { (t, b) -> InfoDialog(t, b) { report = null } }
}

// ============================================================ PLAYER
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(src: PlaySource, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as App
    val exo = remember(src) {
        ExoPlayer.Builder(ctx).build().apply {
            when (src) {
                is PlaySource.Device -> setMediaItem(MediaItem.fromUri(src.uri))
                is PlaySource.Vault -> {
                    val mime = app.store.entry(src.id)?.mime.orEmpty()
                    val item = MediaItem.Builder().setUri("vault://${src.id}").apply { if (mime.isNotEmpty()) setMimeType(mime) }.build()
                    val factory = DataSource.Factory { VaultDataSource(app.store) }
                    setMediaSource(ProgressiveMediaSource.Factory(factory).createMediaSource(item))
                }
            }
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(exo) {
        val l = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { toast(ctx, "Playback error: ${error.errorCodeName}") }
        }
        exo.addListener(l)
        onDispose { exo.removeListener(l); exo.release() }
    }
    val isVideo = when (src) { is PlaySource.Device -> src.isVideo; is PlaySource.Vault -> src.isVideo }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { c -> PlayerView(c).apply { player = exo; useController = true } }, modifier = Modifier.fillMaxSize())
        if (!isVideo) {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.MusicNote, null, tint = Orange, modifier = Modifier.size(72.dp))
                Text(src.title, fontSize = 16.sp)
            }
        }
        IconButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).padding(4.dp).background(Color(0x66000000), androidx.compose.foundation.shape.CircleShape)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
        }
    }
}
