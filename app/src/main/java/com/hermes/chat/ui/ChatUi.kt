@file:OptIn(ExperimentalMaterial3Api::class)

package com.hermes.chat.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.material3.DrawerValue
import com.hermes.chat.ChatViewModel
import com.hermes.chat.DEFAULT_BASE_URL
import com.hermes.chat.HermesChatApp
import com.hermes.chat.Project
import com.hermes.chat.SessionRow
import com.hermes.chat.UiMsg
import com.hermes.chat.WavRecorder
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/**
 * Layout "da prodotto": home con compositore centrale, chat con messaggi
 * full-bleed e composer a pill sempre visibile, drawer diviso per date.
 */
@Composable
fun MainScaffold(app: HermesChatApp) {
    val vm: ChatViewModel = viewModel()
    // Auto-invio di prima (solo test/diagnostica).
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val runtime by app.runtime.collectAsState()
    val pending = app.pendingFirstMessage
    if (pending != null && runtime != null) {
        app.pendingFirstMessage = null
        LaunchedEffect(pending) { vm.send(pending) }
    }
    val sessions by vm.sessions.collectAsState()
    val projects by vm.projects.collectAsState()
    val projMap by vm.projMap.collectAsState()
    val projectFilter by vm.projectFilter.collectAsState()
    val ui by vm.ui.collectAsState()
    var showSettings by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<SessionRow?>(null) }
    var rowMenu by remember { mutableStateOf<SessionRow?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current

    // Deep link: hermeschat://new e hermeschat://session/<id> (widget + adb).
    val deepLink by app.pendingDeepLink.collectAsState()
    LaunchedEffect(deepLink) {
        val link = deepLink ?: return@LaunchedEffect
        when {
            link == "new" -> vm.newChat()
            link.startsWith("/session/") -> vm.openSession(link.removePrefix("/session/"))
        }
        app.consumeDeepLink()
    }

    RenameDialog(target = renameTarget, onDismiss = { renameTarget = null }) { title ->
        renameTarget?.let { vm.updateSession(it.id, title = title) }
        renameTarget = null
    }
    SessionActionMenu(
        row = rowMenu,
        onDismiss = { rowMenu = null },
        onRename = { val r = rowMenu; rowMenu = null; renameTarget = r },
        onPin = { rowMenu?.let { vm.updateSession(it.id, pinned = !it.pinned) }; rowMenu = null },
        onExport = {
            val r = rowMenu
            rowMenu = null
            if (r != null) scope.launch {
                vm.exportText(r.id)?.let { shareText(ctx, r.title ?: r.id, it) }
            }
        },
        onDelete = { rowMenu?.let { vm.deleteSession(it.id) }; rowMenu = null },
    )

    CompositionLocalProvider(LocalGatewayClient provides runtime?.client) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = true,
            drawerContent = {
                DrawerContent(
                    sessions = sessions,
                    projects = projects,
                    projMap = projMap,
                    projectFilter = projectFilter,
                    onNewProject = { vm.createProject(it) },
                    onSetProjectFilter = { vm.setProjectFilter(it) },
                    onDeleteProject = { vm.deleteProject(it) },
                    onAssign = { id, pid -> vm.assignProject(id, pid) },
                    currentId = ui.sessionId,
                    onNewChat = { vm.newChat(); scope.launch { drawerState.close() } },
                    onSelect = { id -> vm.openSession(id); scope.launch { drawerState.close() } },
                    onSettings = { showSettings = true },
                    onDelete = { vm.deleteSession(it) },
                    onRename = { id -> renameTarget = sessions.firstOrNull { it.id == id } },
                    onPin = { id -> sessions.firstOrNull { it.id == id }?.let { vm.updateSession(it.id, pinned = !it.pinned) } },
                    onExport = { id ->
                        val r = sessions.firstOrNull { it.id == id } ?: return@DrawerContent
                        scope.launch { vm.exportText(id)?.let { shareText(ctx, r.title ?: id, it) } }
                    },
                )
            },
        ) {
            ChatScreen(
                vm = vm,
                onMenu = { scope.launch { drawerState.open(); vm.refreshSessions() } },
                onNewChat = { vm.newChat() },
            )
        }
    }

    if (showSettings) {
        SettingsSheet(app, onDismiss = { showSettings = false })
    }
}

// ---------------------------------------------------------------- drawer --

@Composable
private fun DrawerContent(
    sessions: List<SessionRow>,
    projects: List<Project>,
    projMap: Map<String, String>,
    projectFilter: String?,
    onNewProject: (String) -> Unit,
    onSetProjectFilter: (String?) -> Unit,
    onDeleteProject: (String) -> Unit,
    onAssign: (String, String?) -> Unit,
    currentId: String?,
    onNewChat: () -> Unit,
    onSelect: (String) -> Unit,
    onSettings: () -> Unit,
    onDelete: (String) -> Unit,
    onRename: (String) -> Unit,
    onPin: (String) -> Unit,
    onExport: (String) -> Unit,
) {
    val pal = chatPalette()
    var query by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<SessionRow?>(null) }
    var menuRow by remember { mutableStateOf<SessionRow?>(null) }
    var moveRow by remember { mutableStateOf<SessionRow?>(null) }
    var projectMenu by remember { mutableStateOf<Project?>(null) }
    var newProjectDlg by remember { mutableStateOf(false) }
    var newProjectName by remember { mutableStateOf("") }
    // Vista: progetto aperto → solo le sue chat; altrimenti le chat non assegnate.
    val scoped = remember(sessions, projMap, projectFilter) {
        if (projectFilter == null) sessions.filter { it.id !in projMap }
        else sessions.filter { projMap[it.id] == projectFilter }
    }
    val filtered = remember(scoped, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) scoped
        else scoped.filter {
            (it.title ?: "").lowercase().contains(q) || (it.preview ?: "").lowercase().contains(q)
        }
    }
    val groups = remember(filtered) { groupByDate(filtered) }

    ModalDrawerSheet(
        Modifier.width(330.dp),
        drawerContainerColor = pal.drawer,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 14.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onNewChat)
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Add, null, Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text("Nuova chat", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(pal.drawerHover)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Search, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        Box {
                            if (query.isEmpty()) {
                                Text("Cerca", style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            inner()
                        }
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        LazyColumn(Modifier.fillMaxSize().weight(1f)) {
            if (projectFilter != null) {
                // Vista progetto: testata per tornare alla lista.
                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSetProjectFilter(null) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(projects.firstOrNull { it.id == projectFilter }?.name ?: "Progetto",
                            style = MaterialTheme.typography.titleSmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
            } else {
                // Progetti sopra le chat (come ChatGPT / Hermes desktop).
                if (projects.isNotEmpty()) {
                    item {
                        Text("Progetti", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    }
                    items(projects, key = { "proj_" + it.id }) { pr ->
                        val count = projMap.values.count { it == pr.id }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .combinedClickable(
                                    onClick = { onSetProjectFilter(pr.id) },
                                    onLongClick = { projectMenu = pr },
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.Folder, null, Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(10.dp))
                            Text(pr.name, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false))
                            if (count > 0) {
                                Spacer(Modifier.width(8.dp))
                                Text("$count", style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { newProjectDlg = true }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(10.dp))
                        Text("Nuovo progetto", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (scoped.isNotEmpty()) {
                    item {
                        Text("Chat", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    }
                }
            }
            groups.forEach { (label, rows) ->
                item {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                items(rows, key = { it.id }) { row ->
                    val active = row.id == currentId
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (active) pal.drawerHover else Color.Transparent)
                            .combinedClickable(onClick = { onSelect(row.id) }, onLongClick = { menuRow = row })
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (row.pinned) {
                                Icon(Icons.Default.PushPin, null, Modifier.size(11.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.width(5.dp))
                            }
                            Text(
                                row.title ?: row.id,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                        Text(
                            relativeTime(maxOf(row.last_active ?: row.started_at, row.started_at)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        }
        TextButton(
            onClick = onSettings,
            modifier = Modifier.fillMaxWidth().padding(8.dp),
        ) {
            Icon(Icons.Default.Settings, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Impostazioni")
        }
    }

    pendingDelete?.let { row ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Eliminare la chat?") },
            text = { Text(row.title ?: row.id, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(onClick = { onDelete(row.id); pendingDelete = null }) {
                    Text("Elimina", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Annulla") } },
        )
    }

    // Menu lungo-press sulla riga: fissa, rinomina, esporta, elimina.
    menuRow?.let { row ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { menuRow = null },
            title = { Text(row.title ?: row.id, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium) },
            text = {
                Column {
                    TextButton(modifier = Modifier.fillMaxWidth(),
                        onClick = { onPin(row.id); menuRow = null }) {
                        Text(if (row.pinned) "Sblocca da fissati" else "Fissa in cima")
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Default.PushPin, null, Modifier.size(15.dp))
                    }
                    TextButton(modifier = Modifier.fillMaxWidth(),
                        onClick = { onRename(row.id); menuRow = null }) { Text("Rinomina") }
                    TextButton(modifier = Modifier.fillMaxWidth(),
                        onClick = { onExport(row.id); menuRow = null }) { Text("Esporta / condividi") }
                    TextButton(modifier = Modifier.fillMaxWidth(),
                        onClick = { menuRow = null; moveRow = row }) { Text("Sposta in progetto…") }
                    TextButton(modifier = Modifier.fillMaxWidth(),
                        onClick = { menuRow = null; pendingDelete = row }) {
                        Text("Elimina", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { menuRow = null }) { Text("Chiudi") } },
        )
    }

    // Sposta una sessione in un progetto (o fuori).
    moveRow?.let { row ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { moveRow = null },
            title = { Text("Sposta in progetto") },
            text = {
                Column {
                    if (projects.isEmpty()) {
                        Text("Nessun progetto: crea prima un progetto dal drawer.",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    projects.forEach { pr ->
                        TextButton(modifier = Modifier.fillMaxWidth(),
                            onClick = { onAssign(row.id, pr.id); moveRow = null }) {
                            Text(if (projMap[row.id] == pr.id) "→ ${pr.name} (attuale)" else pr.name)
                        }
                    }
                    if (projMap.containsKey(row.id)) {
                        TextButton(modifier = Modifier.fillMaxWidth(),
                            onClick = { onAssign(row.id, null); moveRow = null }) {
                            Text("Rimuovi dal progetto")
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { moveRow = null }) { Text("Chiudi") } },
        )
    }

    // Menu lungo-press su un progetto: eliminazione (le chat restano, non assegnate).
    projectMenu?.let { pr ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { projectMenu = null },
            title = { Text(pr.name) },
            text = { Text("Elimina il progetto? Le chat restano nella lista, senza progetto.") },
            confirmButton = {
                TextButton(onClick = { onDeleteProject(pr.id); projectMenu = null }) {
                    Text("Elimina", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { projectMenu = null }) { Text("Annulla") } },
        )
    }

    if (newProjectDlg) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { newProjectDlg = false },
            title = { Text("Nuovo progetto") },
            text = {
                OutlinedTextField(
                    value = newProjectName,
                    onValueChange = { newProjectName = it },
                    singleLine = true,
                    label = { Text("Nome progetto") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (newProjectName.isNotBlank()) {
                        onNewProject(newProjectName)
                        newProjectName = ""
                        newProjectDlg = false
                    }
                }) { Text("Crea") }
            },
            dismissButton = { TextButton(onClick = { newProjectDlg = false }) { Text("Annulla") } },
        )
    }
}

private data class DateGroup(val label: String, val rows: List<SessionRow>)

private fun groupByDate(rows: List<SessionRow>): List<DateGroup> {
    val dayMs = 86_400_000L
    val today = Calendar.getInstance().let { it.set(Calendar.HOUR_OF_DAY, 0); it.set(Calendar.MINUTE, 0); it.set(Calendar.SECOND, 0); it.timeInMillis }
    val pinned = rows.filter { it.pinned }
    val buckets = linkedMapOf("Oggi" to mutableListOf<SessionRow>(), "Ieri" to mutableListOf(), "Ultimi 7 giorni" to mutableListOf(), "Ultimi 30 giorni" to mutableListOf(), "Prima" to mutableListOf())
    for (r in rows) {
        if (r.pinned) continue
        val t = maxOf(r.last_active ?: r.started_at, r.started_at) * 1000
        val days = ((today - t.toLong()) / dayMs).coerceAtLeast(0)
        when {
            t.toLong() >= today -> buckets.getValue("Oggi").add(r)
            days < 1 -> buckets.getValue("Ieri").add(r)
            days < 7 -> buckets.getValue("Ultimi 7 giorni").add(r)
            days < 30 -> buckets.getValue("Ultimi 30 giorni").add(r)
            else -> buckets.getValue("Prima").add(r)
        }
    }
    val out = if (pinned.isNotEmpty()) listOf(DateGroup("Fissate", pinned)) else emptyList()
    return out + buckets.filter { it.value.isNotEmpty() }.map { DateGroup(it.key, it.value) }
}

// ------------------------------------------------------------------ chat --

private val SUGGESTIONS = listOf(
    "Riassumi gli appunti di oggi",
    "Pianifica la mia settimana",
    "Spiegami un concetto",
)

@Composable
private fun ChatScreen(vm: ChatViewModel, onMenu: () -> Unit, onNewChat: () -> Unit) {
    val pal = chatPalette()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val ui by vm.ui.collectAsState()
    val ttsActive by vm.ttsPlaying.collectAsState()
    val liveGen by vm.liveGen.collectAsState()
    // Back da chat aperta: si torna alla home senza chiudere l'app.
    BackHandler(enabled = ui.sessionId != null) { vm.newChat() }
    var input by remember { mutableStateOf("") }
    var bannerVisible by remember { mutableStateOf(true) }
    var msgMenu by remember { mutableStateOf<UiMsg?>(null) }
    val attachments = remember { mutableStateListOf<String>() }
    var recording by remember { mutableStateOf(false) }
    val recorder = remember { WavRecorder() }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val glass = rememberLayerBackdrop()

    // "Modifica" da un messaggio e dettatura: arrivano al composer qui.
    LaunchedEffect(Unit) {
        vm.prefill.collect { t -> t?.let { input = it; vm.consumePrefill() } }
    }
    LaunchedEffect(Unit) {
        vm.dictation.collect { t -> input = if (input.isBlank()) t else "$input $t" }
    }

    // Mic: permission-gated, registra WAV e lo manda allo STT del gateway.
    val micPermission = remember {
        mutableStateOf(
            androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED,
        )
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        micPermission.value = ok
        if (ok && !recording) runCatching { recorder.start(); recording = true }
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            compressImageToDataUrl(ctx, uri)?.let { if (attachments.size < 4) attachments.add(it) }
        }
    }

    // reverseLayout: l'indice 0 è il messaggio più recente in basso.
    LaunchedEffect(ui.chat.items.size, ui.chat.items.lastOrNull()?.text?.length) {
        if (listState.firstVisibleItemIndex == 0) listState.scrollToItem(0)
    }

    val isEmptyChat = ui.chat.items.isEmpty() && !ui.loading

    // Gli id del gateway (16 hex) come titolo sono brutti: se il titolo è un
    // id, usa la prima riga non vuota del primo messaggio utente.
    val hexId = remember { Regex("^[0-9a-f]{8,}$", RegexOption.IGNORE_CASE) }
    val headerTitle = remember(ui.sessionTitle, ui.chat.items, isEmptyChat) {
        fun decent(s: String?) = !s.isNullOrBlank() && !hexId.matches(s.trim())
        when {
            isEmptyChat -> "Hermes"
            decent(ui.sessionTitle) -> ui.sessionTitle!!
            else -> ui.chat.items.firstOrNull { it.role == "user" }?.text
                ?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(48)
                ?: ui.sessionTitle ?: "Hermes"
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { _ ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(WindowInsets.systemBars.asPaddingValues()),
        ) {
            // Il contenuto scrollabile è la sorgente che il vetro refratta:
            // scorre SOTTO la top bar e sotto il composer (contentPadding).
            if (isEmptyChat) {
                WelcomePane(
                    onPick = { text -> input = text },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                LazyColumn(
                    state = listState,
                    reverseLayout = true,
                    modifier = Modifier.fillMaxSize().layerBackdrop(glass),
                    contentPadding = PaddingValues(top = 62.dp, bottom = 98.dp),
                ) {
                    // run in corso → riga di stato in coda (fondo): mai tagliato fuori.
                    if (ui.chat.running) {
                        item(key = "run-status") {
                            RunStatusLine(ui.chat.lastActivityTs, ui.chat.firstToken, liveGen)
                        }
                    }
                    items(ui.chat.items.asReversed(), key = { it.id }) { msg ->
                        MessageView(msg, ttsActive = ttsActive, onMenu = { msgMenu = msg })
                    }
                }
            }

            // Header pulito, stile Apple: nessun bordo, nessuna barra. Solo una
            // dissolvenza del nero sul contenuto che scorre sotto.
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(110.dp)
                    .background(Brush.verticalGradient(
                        0f to Color(0xF2000000), 0.55f to Color(0x99000000), 1f to Color.Transparent,
                    )),
            )
            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().height(54.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onMenu) { Icon(Icons.Default.Menu, "menu") }
                    Text(
                        headerTitle,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    )
                    IconButton(onClick = onNewChat) { Icon(Icons.Default.Add, "nuova chat") }
                }
                // Selettore modello: capsula minuscola sotto il titolo, niente righe.
                if (!isEmptyChat) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        var botMenu by remember { mutableStateOf(false) }
                        val engine by vm.engine.collectAsState()
                        val bots by vm.bots.collectAsState()
                        val botProfile by vm.bot.collectAsState()
                        val botLabel = bots.firstOrNull { it.profile == botProfile }
                            ?.displayName ?: "Hermes"
                        Box {
                            Row(
                                Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0x14FFFFFF))
                                    .clickable {
                                        vm.loadBots(); botMenu = true
                                    }
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    // Bot attivo: standard = "Hermes", altrimenti il display_name dell'hub.
                                    botLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Icon(Icons.Default.ExpandMore, null, Modifier.size(13.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            androidx.compose.material3.DropdownMenu(
                                expanded = botMenu, onDismissRequest = { botMenu = false },
                            ) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text("Hermes (standard)") },
                                    onClick = { vm.setBot(""); botMenu = false },
                                )
                                bots.filter { !it.hidden && !it.isDefault }.forEach { b ->
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = { Text(b.displayName) },
                                        onClick = { vm.setBot(b.profile); botMenu = false },
                                    )
                                }
                                // Motore reale sotto il picker: informazione, non selezione.
                                engine?.model?.let { m ->
                                    androidx.compose.material3.DropdownMenuItem(
                                        enabled = false,
                                        text = {
                                            Text("motore: $m", style = MaterialTheme.typography.labelSmall)
                                        },
                                        onClick = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Banner errori: capsula fluttuante, non barra.
            if (ui.banner != null && bannerVisible) {
                Row(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 88.dp, start = 16.dp, end = 16.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xE6201010))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        ui.banner ?: "",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { bannerVisible = false }, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Default.Close, "chiudi", modifier = Modifier.size(15.dp))
                    }
                }
            }

            ChatComposer(
                value = input,
                onValueChange = { input = it },
                running = ui.chat.running,
                backdrop = glass,
                modifier = Modifier.align(Alignment.BottomCenter),
                attachments = attachments,
                onRemoveAttachment = { i -> attachments.removeAt(i) },
                recording = recording,
                onMic = {
                    if (!micPermission.value) {
                        askMic.launch(android.Manifest.permission.RECORD_AUDIO)
                    } else if (!recording) {
                        runCatching { recorder.start(); recording = true }
                    } else {
                        recording = false
                        val wav = runCatching { recorder.stop() }.getOrNull()
                        if (wav != null) vm.transcribe(wav)
                    }
                },
                onPickImage = {
                    pickImage.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
                onSend = {
                    if (input.isNotBlank() || attachments.isNotEmpty()) {
                        vm.send(input, attachments.toList())
                        input = ""
                        attachments.clear()
                    }
                },
                onStop = { vm.stop() },
            )
        }
    }

    // Menu azioni su un messaggio: copia, condivida, leggi, modifica, rigenera.
    val isLastAssistant = msgMenu != null && msgMenu!!.id ==
        ui.chat.items.lastOrNull { it.role == "assistant" }?.id
    MessageActionSheet(
        msg = msgMenu,
        role = msgMenu?.role,
        ttsOn = msgMenu != null && ttsActive == msgMenu!!.id,
        canRegenerate = isLastAssistant && !ui.chat.running,
        onDismiss = { msgMenu = null },
        onAction = { action ->
            val m = msgMenu
            msgMenu = null
            if (m == null) return@MessageActionSheet
            when (action) {
                "copy" -> {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("hermes", m.text))
                }
                "share" -> shareText(ctx, ui.sessionTitle ?: "Chat Hermes", m.text)
                "speak" -> vm.speak(m.id, m.text)
                "edit" -> vm.editMessage(m.text)
                "regen" -> vm.regenerate()
            }
        },
    )
}

@Composable
private fun WelcomePane(
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pal = chatPalette()
    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Wordmark(Modifier.size(56.dp), color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(16.dp))
        Text(
            "Cosa facciamo?",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(24.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            SUGGESTIONS.forEach { s ->
                Text(
                    s,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .glassPill(emptyBackdrop(), pal, corner = 18.dp)
                        .clickable { onPick(s) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    running: Boolean,
    backdrop: LayerBackdrop,
    modifier: Modifier = Modifier,
    attachments: List<String> = emptyList(),
    onRemoveAttachment: (Int) -> Unit = {},
    recording: Boolean = false,
    onMic: () -> Unit = {},
    onPickImage: () -> Unit = {},
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val pal = chatPalette()
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val canSend = value.isNotBlank() || attachments.isNotEmpty()

    Column(
        modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .padding(horizontal = 12.dp)
            .imePadding(),
    ) {
        // Allegati: striscia di thumbnail sopra la pill (max 4, già compressi).
        if (attachments.isNotEmpty()) {
            Row(
                Modifier.padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                attachments.forEachIndexed { i, dataUrl ->
                    Box(
                        Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0x1FFFFFFF)),
                    ) {
                        coil.compose.AsyncImage(
                            dataUrl,
                            contentDescription = "allegato",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        )
                        IconButton(
                            onClick = { onRemoveAttachment(i) },
                            modifier = Modifier.align(Alignment.TopEnd).size(20.dp),
                        ) {
                            Surface(shape = CircleShape, color = Color(0xB3000000), modifier = Modifier.size(18.dp)) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Close, "rimuovi", tint = Color.White, modifier = Modifier.size(12.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .glassPill(backdrop, pal, corner = 26.dp)
                .padding(start = 10.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            // Immagine: allegato nativo multimodale del gateway.
            IconButton(onClick = onPickImage, modifier = Modifier.size(38.dp)) {
                Icon(Icons.Default.Add, "allega immagine",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(21.dp))
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                maxLines = 6,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (canSend) { onSend(); focus.clearFocus() } }),
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp)
                    .testTag("composer_input"),
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty()) {
                            Text(
                                if (recording) "Dettatura in corso…" else "Chiedi a Hermes…",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        inner()
                    }
                },
            )
            // Mic: tocca per avviare, tocca di nuovo per inviare allo STT.
            IconButton(
                onClick = onMic,
                modifier = Modifier.size(38.dp).testTag("composer_mic"),
            ) {
                Icon(
                    Icons.Default.Mic, "dettatura",
                    tint = if (recording) MaterialTheme.colorScheme.error
                           else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(21.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
            if (running) {
                IconButton(onClick = onStop, modifier = Modifier.size(40.dp)) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.Stop, "stop", tint = MaterialTheme.colorScheme.surface, modifier = Modifier.size(20.dp))
                    }
                }
            } else {
                IconButton(
                    onClick = { onSend() },
                    enabled = canSend,
                    modifier = Modifier.size(40.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (canSend) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f),
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(Icons.AutoMirrored.Filled.Send, "invia",
                                tint = if (canSend) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                                modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

// ----------------------------------------------------------- action sheets --

/** Menu su un messaggio: copia / condividi / leggi / modifica / rigenera. */
@Composable
private fun MessageActionSheet(
    msg: UiMsg?,
    role: String?,
    ttsOn: Boolean,
    canRegenerate: Boolean,
    onDismiss: () -> Unit,
    onAction: (String) -> Unit,
) {
    if (msg == null) return
    val preview = msg.text.take(80).replace('\n', ' ')
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(preview, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall) },
        text = {
            Column {
                SheetAction("Copia") { onAction("copy") }
                SheetAction("Condividi") { onAction("share") }
                if (role == "assistant") SheetAction(if (ttsOn) "Ferma lettura" else "Leggi ad alta voce") { onAction("speak") }
                if (role == "user") SheetAction("Modifica e invia di nuovo") { onAction("edit") }
                if (canRegenerate) SheetAction("Rigenera risposta") { onAction("regen") }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Chiudi") } },
    )
}

@Composable
private fun SheetAction(label: String, onClick: () -> Unit) {
    TextButton(modifier = Modifier.fillMaxWidth(), onClick = onClick) { Text(label) }
}

/** Dialog per rinominare una sessione. */
@Composable
private fun RenameDialog(target: SessionRow?, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    if (target == null) return
    var text by remember(target.id) { mutableStateOf(target.title ?: "") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rinomina chat") },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                label = { Text("Titolo") }, modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { if (text.isNotBlank()) onConfirm(text.trim()) }) { Text("Salva") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla") } },
    )
}

/** (Usato solo dal ramo MainScaffold non-drawer: il drawer ha il suo menu.) */
@Composable
private fun SessionActionMenu(
    row: SessionRow?,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onPin: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    if (row == null) return
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(row.title ?: row.id, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium) },
        text = {
            Column {
                SheetAction(if (row.pinned) "Sblocca da fissati" else "Fissa in cima") { onPin(); onDismiss() }
                SheetAction("Rinomina") { onRename(); onDismiss() }
                SheetAction("Esporta / condividi") { onExport(); onDismiss() }
                SheetAction("Elimina") { onDelete(); onDismiss() }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Chiudi") } },
    )
}

// ------------------------------------------------------------ settings ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(app: HermesChatApp, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var base by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val cfg = app.configStore.load()
        base = cfg.baseUrl.ifBlank { DEFAULT_BASE_URL }
        token = cfg.token
    }
    val updater = app.appUpdateManager()
    val updateState by updater.state.collectAsState()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text("Connessione", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = base, onValueChange = { base = it }, label = { Text("Base URL") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = token, onValueChange = { token = it }, label = { Text("Chiave API") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.Button(onClick = {
                    scope.launch {
                        runCatching { app.saveConfig(base, token) }
                            .onSuccess { saved = "Salvato." }
                            .onFailure { saved = it.message ?: "Errore" }
                    }
                }) { Text("Salva") }
                TextButton(onClick = {
                    scope.launch { app.saveConfig(base, "") } // token vuoto → torna al setup
                }) { Text("Disconnetti") }
            }
            saved?.let { Spacer(Modifier.height(4.dp)); Text(it, style = MaterialTheme.typography.bodySmall) }

            Spacer(Modifier.height(20.dp))
            Text("Aggiornamenti", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "v${updateState.currentVersionName} (${updateState.currentVersionCode}) — " + (updateState.statusMessage ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (updateState.isDownloading) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(progress = { updateState.downloadProgress }, Modifier.fillMaxWidth())
                updateState.downloadLabel.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { scope.launch { updater.checkForUpdates(force = true) } }, enabled = !updateState.isChecking) {
                    Text(if (updateState.isChecking) "Controllo…" else "Controlla ora")
                }
                if (updateState.availableRelease != null && updateState.downloadedApkPath == null) {
                    androidx.compose.material3.Button(onClick = { scope.launch { updater.downloadAvailableUpdate() } }, enabled = !updateState.isDownloading) {
                        Text("Scarica")
                    }
                }
                if (updateState.downloadedApkPath != null) {
                    androidx.compose.material3.Button(onClick = { updater.installDownloadedUpdate() }) { Text("Installa") }
                }
            }
        }
    }
}

// ------------------------------------------------------------- helpers ---

/** Condivisione/testo (chat intera o singolo messaggio) via intent nativo. */
private fun shareText(ctx: Context, title: String, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    ctx.startActivity(Intent.createChooser(intent, "Condividi"))
}

/**
 * Immagine -> JPEG data URL per gli allegati nativi del gateway: decodifica
 * campionata a ~1280px (i telefoni scattano a 4000px e scoppiano in memoria),
 * poi qualità 82 (~100-300 KB).
 */
private suspend fun compressImageToDataUrl(ctx: Context, uri: Uri): String? =
    withContext(Dispatchers.IO) {
        runCatching {
            val bmp = ctx.contentResolver.openInputStream(uri)?.use { input ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(input, null, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, opts) }
            } ?: return@runCatching null
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
            "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

private fun relativeTime(epochSeconds: Double): String {
    if (epochSeconds <= 0) return ""
    val ms = (epochSeconds * 1000).toLong()
    val now = System.currentTimeMillis()
    val diff = now - ms
    return when {
        diff < 60_000 -> "adesso"
        diff < 3_600_000 -> "${diff / 60_000} min fa"
        diff < 86_400_000 -> "${diff / 3_600_000} h fa"
        diff < 7 * 86_400_000 -> "${diff / 86_400_000} g fa"
        else -> DateFormat.getDateInstance(DateFormat.SHORT).format(Date(ms))
    }
}


/**
 * Riga di stato mentre un run è in corso: dice COSA sta succedendo e da quanto
 * tempo non si vedono segnali (distingue ragionamento da problemi di connessione).
 */
@Composable
private fun RunStatusLine(lastActivityTs: Long, firstToken: Boolean, live: com.hermes.chat.LiveGen?) {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); tick++ } }
    val idleSec = if (lastActivityTs > 0) (System.currentTimeMillis() - lastActivityTs) / 1000 else 0L
    val stuck = idleSec > 20
    // Velocità reale dal motore (live.tok_s): se il motore non la espone, nessun numero.
    val speed = live?.tokS?.takeIf { it > 0 && live.phase != null }?.let {
        String.format(java.util.Locale.US, " · %.0f tok/s", it) +
            (if (live.phase == "prompt") " (prefill)" else "")
    }.orEmpty()
    val label = when {
        stuck -> "Nessun segnale dal gateway da ${idleSec}s: verifica rete/Tailscale"
        !firstToken && idleSec > 5 -> "Connessione al gateway…$speed"
        !firstToken -> "In attesa della risposta di Hermes…$speed"
        else -> "Hermes sta ragionando…$speed"
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.CircularProgressIndicator(
            Modifier.size(14.dp),
            color = MaterialTheme.colorScheme.primary,
            strokeWidth = 2.dp,
        )
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = if (stuck) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
