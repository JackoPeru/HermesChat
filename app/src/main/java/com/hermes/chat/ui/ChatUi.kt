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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.DisposableEffect
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.material3.DrawerValue
import com.hermes.chat.ChatViewModel
import com.hermes.chat.ChatAttachment
import com.hermes.chat.chatAttachmentDisplayName
import com.hermes.chat.mimeTypeFromDataUrl
import com.hermes.chat.readChatAttachment
import com.hermes.chat.animatedImageToDataUrl
import com.hermes.chat.AssistantUnread
import com.hermes.chat.DEFAULT_BASE_URL
import com.hermes.chat.listKey
import com.hermes.chat.HermesChatApp
import com.hermes.chat.ModelSel
import com.hermes.chat.ProjectDto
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
    val pending by app.pendingFirstMessage.collectAsState()
    LaunchedEffect(pending) {
        val msg = pending
        if (msg != null && runtime != null) {
            vm.send(msg)
            app.consumeFirstMessage()
        }
    }
    val sessions by vm.sessions.collectAsState()
    val projects by vm.projects.collectAsState()
    val projMap by vm.projMap.collectAsState()
    val projectFilter by vm.projectFilter.collectAsState()
    val ui by vm.ui.collectAsState()
    // Back da chat aperta: si torna alla home senza chiudere l'app. STA qui perché
    // serve drawerState: con il drawer aperto back chiude PRIMA il drawer (pattern
    // standard), non la chat.
    BackHandler(enabled = ui.sessionId != null && !drawerState.isOpen) { vm.newChat() }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showLink by rememberSaveable { mutableStateOf(false) }
    var showInbox by rememberSaveable { mutableStateOf(false) }
    var showActivity by rememberSaveable { mutableStateOf(false) }
    var showWorkspace by rememberSaveable { mutableStateOf(false) }
    var showCapabilities by rememberSaveable { mutableStateOf(false) }
    var showGroups by rememberSaveable { mutableStateOf(false) }
    val jobAlerts by vm.jobAlerts.collectAsState()
    // Voce "Assistente" del drawer: esiste solo se la discovery del thread continuo
    // del bot ha risposto (null → nessuna riga, nessun errore) + i suoi non-letti.
    val assistantId by vm.botChatId.collectAsState()
    val assistantUnread by vm.assistantUnread.collectAsState()
    val bots by vm.bots.collectAsState()
    // Nome presentabile del bot per il chip nelle chat degli specialisti
    // (lista unificata: ogni riga mostra DOVE vive, non solo cosa dice).
    val botNames = remember(bots) {
        bots.filter { it.profile.isNotBlank() && !it.hidden }.associate { it.profile to it.displayName }
    }
    var renameTarget by remember { mutableStateOf<SessionRow?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current

    // Deep link: hermeschat://new, hermeschat://session/<id> e hermeschat://assistant
    // (widget + adb + tap notifiche).
    val deepLink by app.pendingDeepLink.collectAsState()
    LaunchedEffect(deepLink) {
        val link = deepLink ?: return@LaunchedEffect
        when {
            link == "new" -> vm.newChat()
            link == "assistant" || link.startsWith("assistant/") -> {
                // "assistant[/<sessionId>[@<profile>]]": l'id del thread si risolve
                // nel VM; la sessione (se c'è) è il fallback se la discovery non è viva.
                val rest = if (link == "assistant") "" else link.removePrefix("assistant/")
                vm.openAssistant(
                    rest.substringBefore('@').takeIf { it.isNotEmpty() },
                    rest.substringAfter('@', "").takeIf { it.isNotEmpty() },
                )
            }
            link.startsWith("session/") -> {
                // "session/<id>[@<profile>]": il profilo arriva dalle notifiche dei
                // cron di altri bot; apre la chat del bot giusto senza bug di stato.
                val rest = link.removePrefix("session/")
                vm.openSession(rest.substringBefore('@'), rest.substringAfter('@', "").takeIf { it.isNotEmpty() })
            }
        }
        app.consumeDeepLink()
    }

    RenameDialog(target = renameTarget, onDismiss = { renameTarget = null }) { title ->
        renameTarget?.let { vm.updateSession(it.id, title = title) }
        renameTarget = null
    }
    CompositionLocalProvider(LocalGatewayClient provides runtime?.client) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = true,
            drawerContent = {
                DrawerContent(
                    sessions = sessions,
                    botNames = botNames,
                    projects = projects,
                    projMap = projMap,
                    projectFilter = projectFilter,
                    onNewProject = { title, instructions, color ->
                        vm.createProject(title, instructions, color)
                    },
                    onUpdateProject = { id, title, instructions, color ->
                        vm.updateProject(id, title, instructions, color)
                    },
                    onUploadProjectFile = { id, filename, mime, bytes ->
                        vm.uploadProjectFile(id, filename, mime, bytes)
                    },
                    onProjectDeleteFile = { id, fileId -> vm.deleteProjectFile(id, fileId) },
                    onSetProjectFilter = { vm.setProjectFilter(it) },
                    onDeleteProject = { vm.deleteProject(it) },
                    onAssign = { id, pid -> vm.assignProject(id, pid) },
                    currentId = ui.sessionId,
                    onNewChat = { vm.newChat(); scope.launch { drawerState.close() } },
                    onSearch = { filter -> vm.refreshSessions(filter) },
                    onSelect = { id, profile -> vm.openSession(id, profile); scope.launch { drawerState.close() } },
                    onSettings = { showSettings = true },
                    onLink = { showLink = true; scope.launch { drawerState.close() } },
                    onInbox = { showInbox = true; scope.launch { drawerState.close() } },
                    onActivity = { showActivity = true; scope.launch { drawerState.close() } },
                    onWorkspace = { showWorkspace = true; scope.launch { drawerState.close() } },
                    onCapabilities = { showCapabilities = true; scope.launch { drawerState.close() } },
                    onGroups = { showGroups = true; scope.launch { drawerState.close() } },
                    jobAlerts = jobAlerts,
                    assistantId = assistantId,
                    assistantUnread = assistantUnread,
                    onAssistant = { vm.openAssistant(); scope.launch { drawerState.close() } },
                    onDelete = { vm.deleteSession(it) },
                    onRename = { id -> renameTarget = sessions.firstOrNull { it.id == id } },
                    onPin = { id -> sessions.firstOrNull { it.id == id }?.let { vm.updateSession(it.id, pinned = !it.pinned) } },
                    onExport = { id ->
                        val r = sessions.firstOrNull { it.id == id } ?: return@DrawerContent
                        scope.launch {
                            val t = vm.exportText(id)
                            if (t == null) vm.banner("Esportazione fallita: sessione non raggiungibile.")
                            else shareText(ctx, r.title ?: id, t)
                        }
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
        SettingsScreen(app = app, vm = vm, onBack = { showSettings = false })
    }
    if (showLink) {
        LinkScreen(onBack = { showLink = false })
    }
    if (showInbox) {
        InboxScreen(client = runtime?.client, vm = vm, onBack = { showInbox = false })
    }
    if (showActivity) {
        ActivityScreen(vm = vm, onBack = { showActivity = false })
    }
    if (showWorkspace) {
        WorkspaceScreen(client = runtime?.client, onBack = { showWorkspace = false })
    }
    if (showCapabilities) {
        CapabilitiesScreen(client = runtime?.client, onBack = { showCapabilities = false })
    }
    if (showGroups) {
        GroupsScreen(client = runtime?.client, onBack = { showGroups = false })
    }
}

// ---------------------------------------------------------------- drawer --

@Composable
private fun DrawerContent(
    sessions: List<SessionRow>,
    botNames: Map<String, String>,
    projects: List<ProjectDto>,
    projMap: Map<String, String>,
    projectFilter: String?,
    onNewProject: (title: String, instructions: String, color: String?) -> Unit,
    onUpdateProject: (id: String, title: String, instructions: String, color: String?) -> Unit,
    onUploadProjectFile: (id: String, filename: String, mime: String, bytes: ByteArray) -> Unit,
    onProjectDeleteFile: (String, String) -> Unit,
    onSetProjectFilter: (String?) -> Unit,
    onDeleteProject: (String) -> Unit,
    onAssign: (String, String?) -> Unit,
    currentId: String?,
    onNewChat: () -> Unit,
    onSearch: (String?) -> Unit,
    onSelect: (id: String, botProfile: String) -> Unit,
    onSettings: () -> Unit,
    onLink: () -> Unit,
    onInbox: () -> Unit,
    onActivity: () -> Unit,
    onWorkspace: () -> Unit,
    onCapabilities: () -> Unit,
    onGroups: () -> Unit,
    jobAlerts: Int,
    assistantId: String?,
    assistantUnread: Int,
    onAssistant: () -> Unit,
    onDelete: (String) -> Unit,
    onRename: (String) -> Unit,
    onPin: (String) -> Unit,
    onExport: (String) -> Unit,
) {
    val pal = chatPalette()
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(query) {
        val filter = query.trim()
        delay(350)
        onSearch(filter.ifBlank { null })
    }
    var pendingDelete by remember { mutableStateOf<SessionRow?>(null) }
    var menuRow by remember { mutableStateOf<SessionRow?>(null) }
    var moveRow by remember { mutableStateOf<SessionRow?>(null) }
    var projectMenu by remember { mutableStateOf<ProjectDto?>(null) }
    var editProject by remember { mutableStateOf<ProjectDto?>(null) }
    var filesProject by remember { mutableStateOf<ProjectDto?>(null) }
    var newProjectDlg by remember { mutableStateOf(false) }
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
            // ── Voce "Assistente" ───────────────────────────────────────────────
            // Ispira la voce "Dot" di ChatGPT: NON è una chat della lista e non sta
            // nel gruppo "Fissate" — è una sezione sua, ancorata in alto sotto "Nuova
            // chat" e separata da un filetto. Compare solo se la discovery
            // GET /v1/hub/bot_chat ha risposto (assistantId == null → 404/401: la riga
            // non esiste e non c'è alcun errore in UI). Il badge sono i messaggi del
            // bot sopra il watermark letto (AssistantUnread), cappello "99+".
            if (assistantId != null) {
                HorizontalDivider(color = pal.divider)
                Spacer(Modifier.height(10.dp))
                AssistantDrawerEntry(
                    unread = assistantUnread,
                    active = currentId == assistantId,
                    onClick = onAssistant,
                )
                Spacer(Modifier.height(10.dp))
            }
            // Navigazione in ALTO del drawer: lista verticale stile sidebar ChatGPT.
            // Righe piene su fondo trasparente: nessuna tile riempita, nessuna
            // cornice. L'aria la dà la riga (44dp), non un contenitore.
            // Sezioni (Inbox/Attività/Workspace/Capabilities/Gruppi/Link) chiuse
            // dietro un toggle: da aperte mangiano 6 righe e spingono giù le chat.
            // Stato in rememberSaveable, così resta com'è tra un avvio e l'altro.
            var navOpen by rememberSaveable { mutableStateOf(false) }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { navOpen = !navOpen }
                    .padding(horizontal = 10.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Menu, null, Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text("Sezioni", style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                if (!navOpen && jobAlerts > 0) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier.clip(CircleShape)
                            .background(MaterialTheme.colorScheme.error)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("$jobAlerts", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onError)
                    }
                }
                Spacer(Modifier.weight(1f))
                Icon(
                    if (navOpen) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (navOpen) "Chiudi sezioni" else "Apri sezioni",
                    Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (navOpen) {
                Spacer(Modifier.height(2.dp))
                NavRow(Icons.Default.Notifications, "Inbox", jobAlerts, onInbox)
                Spacer(Modifier.height(2.dp))
                NavRow(Icons.Default.History, "Attività", 0, onActivity)
                Spacer(Modifier.height(2.dp))
                NavRow(Icons.Default.FolderOpen, "Workspace", 0, onWorkspace)
                Spacer(Modifier.height(2.dp))
                NavRow(Icons.Default.Settings, "Capabilities", 0, onCapabilities)
                Spacer(Modifier.height(2.dp))
                NavRow(Icons.Default.Group, "Gruppi", 0, onGroups)
                Spacer(Modifier.height(2.dp))
                NavRow(Icons.Default.Usb, "Link", 0, onLink)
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
        // La lista condivide lo spazio residuo con la pill "Nuova" fluttuante: il Box
        // ancora la pill in basso a destra SOPRA la lista (e quindi sopra la riga
        // Impostazioni, che sta sotto). contentPadding fa scrollare l'ultima riga fuori
        // da sotto la pill, così non resta mai coperta a fine lista.
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomEnd) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 56.dp),
            ) {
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
                            Text(projects.firstOrNull { it.id == projectFilter }?.title ?: "Progetto",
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
                                // Il colore è una scelta dell'utente sul gateway: se c'è,
                                // è l'etichetta visiva del progetto; altrimenti tono neutro.
                                Icon(Icons.Default.Folder, null, Modifier.size(16.dp),
                                    tint = pr.color?.takeIf { it.isNotBlank() }
                                        ?.let { parseHex(it) }
                                        ?: MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.width(10.dp))
                                Text(pr.title, style = MaterialTheme.typography.bodyMedium,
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
                    if (filtered.isNotEmpty()) {
                        item {
                            Text("Chat", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                        }
                    }
                }
                if (filtered.isEmpty() && query.isNotBlank()) {
                    item {
                        Text(
                            "Nessun risultato per \"$query\"",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
                        )
                    }
                }
                groups.forEach { (label, rows) ->
                    item(key = "hdr-${rows.first().listKey()}") {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    items(rows, key = { it.listKey() }) { row ->
                        val active = row.id == currentId
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) pal.drawerHover else Color.Transparent)
                                .combinedClickable(onClick = { onSelect(row.id, row.botProfile) }, onLongClick = { menuRow = row })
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
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 2.dp),
                            ) {
                                Text(
                                    relativeTime(maxOf(row.last_active ?: row.started_at, row.started_at)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                // Lista unificata: la riga dice anche DI QUALE bot è.
                                // Il chip c'è solo per gli specialisti (il standard tace).
                                if (row.botProfile.isNotBlank()) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "·",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        botNames[row.botProfile] ?: row.botProfile.replace('-', ' '),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            NewChatFab(onNewChat)
        }
        // Impostazioni in fondo al drawer (come ChatGPT): la riga profilo apre le impostazioni.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(6.dp)
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onSettings)
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(34.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Wordmark(Modifier.size(20.dp), color = MaterialTheme.colorScheme.onSurface)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Impostazioni", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Gateway, chat, aggiornamenti",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.Default.Settings, null, Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (pendingDelete != null) {
        val row = pendingDelete!!
        HermesDialog(
            onDismiss = { pendingDelete = null },
            title = "Eliminare la chat?",
            message = row.title ?: row.id,
            confirmLabel = "Elimina",
            danger = true,
            onConfirm = { onDelete(row.id); pendingDelete = null },
        )
    }

    // Menu lungo-press sulla riga: fissa, rinomina, esporta, progetto, elimina.
    if (menuRow != null) {
        val row = menuRow!!
        ActionSheet(
            title = row.title ?: "Chat",
            subtitle = row.preview?.take(90)?.replace('\n', ' '),
            rows = listOf(
                SheetRow("pin", if (row.pinned) "Rimuovi fissaggio" else "Fissa in cima", Icons.Default.PushPin),
                SheetRow("rename", "Rinomina", Icons.Default.Edit),
                SheetRow("export", "Esporta / condividi", Icons.Default.IosShare),
                SheetRow("move", "Sposta in progetto…", Icons.Default.FolderOpen),
                SheetRow("delete", "Elimina", Icons.Default.Delete, danger = true),
            ),
            onAction = { id ->
                when (id) {
                    "pin" -> onPin(row.id)
                    "rename" -> onRename(row.id)
                    "export" -> onExport(row.id)
                    "move" -> { moveRow = row }
                    "delete" -> { pendingDelete = row }
                }
                menuRow = null
            },
            onDismiss = { menuRow = null },
        )
    }

    // Sposta una sessione in un progetto (o fuori).
    if (moveRow != null) {
        val row = moveRow!!
        ActionSheet(
            title = "Sposta in progetto",
            subtitle = if (projects.isEmpty()) "Nessun progetto: creane uno dal drawer." else null,
            rows = buildList {
                if (projMap.containsKey(row.id)) {
                    add(SheetRow("", "Rimuovi dal progetto", Icons.Default.Close))
                }
                projects.forEach { add(SheetRow(it.id, it.title, Icons.Default.Folder)) }
            },
            onAction = { id -> onAssign(row.id, id.ifBlank { null }); moveRow = null },
            onDismiss = { moveRow = null },
        )
    }

    // Menu lungo-press su un progetto: modifica, file, eliminazione.
    if (projectMenu != null) {
        val pr = projectMenu!!
        ActionSheet(
            title = pr.title,
            rows = listOf(
                SheetRow("edit", "Modifica", Icons.Default.Edit),
                SheetRow("files", "File del progetto", Icons.Default.Description),
                SheetRow("delete", "Elimina progetto", Icons.Default.Delete),
            ),
            onAction = { id ->
                when (id) {
                    "edit" -> editProject = pr
                    "files" -> filesProject = pr
                    "delete" -> onDeleteProject(pr.id)
                }
                projectMenu = null
            },
            onDismiss = { projectMenu = null },
        )
    }

    if (editProject != null) {
        val pr = editProject!!
        ProjectEditorDialog(
            existing = pr,
            onDismiss = { editProject = null },
            onSubmit = { title, instructions, color ->
                onUpdateProject(pr.id, title, instructions, color)
                editProject = null
            },
        )
    }

    if (filesProject != null) {
        val pr = filesProject!!
        // `projects` è la lista aggiornata dal gateway: dopo un upload/elimina la
        // riga del file cambia qui, senza stati locali duplicati.
        ProjectFilesDialog(
            project = projects.firstOrNull { it.id == pr.id } ?: pr,
            onDismiss = { filesProject = null },
            onUpload = { name, mime, bytes -> onUploadProjectFile(pr.id, name, mime, bytes) },
            onDeleteFile = { fileId -> onProjectDeleteFile(pr.id, fileId) },
        )
    }

    if (newProjectDlg) {
        ProjectEditorDialog(
            existing = null,
            onDismiss = { newProjectDlg = false },
            onSubmit = { title, instructions, color ->
                onNewProject(title, instructions, color)
                newProjectDlg = false
            },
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
    val genJobs by vm.genJobs.collectAsState()
    val settings by vm.settings.collectAsState()
    val research by vm.research.collectAsState()
    val modelSels by vm.modelSels.collectAsState()
    val modelSel = modelSels[ui.sessionId ?: ChatViewModel.NEW_CHAT_KEY]
    var modelSheet by remember { mutableStateOf(false) }
    var sendChoiceOpen by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var bannerVisible by remember { mutableStateOf(true) }
    var lastBannerText by remember { mutableStateOf<String?>(null) }
    // La X nasconde IL banner mostrato, non tutti i successivi: senza reset,
    // un errore chiudeva la striscia per tutta la sessione (molti errori live
    // sono solo il banner, non passano dal pannello).
    LaunchedEffect(ui.banner) {
        val b = ui.banner
        if (b != null && b != lastBannerText) { bannerVisible = true; lastBannerText = b }
    }
    var msgMenu by remember { mutableStateOf<UiMsg?>(null) }
    var viewerImage by remember { mutableStateOf<String?>(null) }
    val attachments = remember { mutableStateListOf<ChatAttachment>() }
    // Invio fallito prima della partenza: il VM rimanda indietro la bozza.
    // Solo se il composer è ancora vuoto: non calpestiamo testo appena scritto.
    LaunchedEffect(Unit) {
        vm.restoreDraft.collect { (t, a) ->
            if (input.isEmpty() && attachments.isEmpty() && (t.isNotEmpty() || a.isNotEmpty())) {
                input = t
                attachments.addAll(a)
            }
        }
    }
    val pendingShare by vm.pendingShare.collectAsState()
    LaunchedEffect(pendingShare) {
        val share = pendingShare ?: return@LaunchedEffect
        share.text?.takeIf { it.isNotBlank() }?.let { shared ->
            input = if (input.isBlank()) shared else "$input\n$shared"
        }
        share.attachment?.let { attachment ->
            if (attachments.size < 4) attachments.add(attachment)
        }
        vm.consumePendingShare()
    }
    var recording by remember { mutableStateOf(false) }
    val recorder = remember { WavRecorder() }
    // Microfono avviato e composer distrutto (navigazione/rotazione): non lasciare
    // l'AudioRecord attivo.
    // cancel(): stop+release senza costruire il WAV (che verrebbe scartato) e
    // senza join(500) sulla Main durante lo smontaggio della composizione.
    DisposableEffect(Unit) { onDispose { if (recording) runCatching { recorder.cancel() }; recording = false } }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val density = androidx.compose.ui.platform.LocalDensity.current
    // Altezza reale del composer: la lista deve restare sopra chip, allegati e pill,
    // non dietro un padding fisso che si disallinea quando il composer cresce.
    var composerHeight by remember { mutableStateOf(132.dp) }
    // Delta tastiera per gli elementi ancora sotto la tastiera (lista, menu "/")
    // e il FAB: la finestra edge-to-edge non si ridimensiona, e la navbar è già
    // scontata dal padding systemBars — si paga la differenza, una volta sola.
    val imeExtra = (
        androidx.compose.foundation.layout.WindowInsets.ime
            .getBottom(density) -
        androidx.compose.foundation.layout.WindowInsets.systemBars
            .getBottom(density)
    ).coerceAtLeast(0).dp
    val composerBottom = composerHeight + 8.dp + imeExtra
    val glass = rememberLayerBackdrop()

    // "Modifica" da un messaggio e dettatura: arrivano al composer qui.
    LaunchedEffect(Unit) {
        vm.prefill.collect { t -> t?.let { input = it; vm.consumePrefill() } }
    }
    LaunchedEffect(Unit) {
        vm.dictation.collect { t -> input = if (input.isBlank()) t else "$input $t" }
    }
    // Menu comandi "/": catalogo dell'hub (skill + controlli), filtrato in locale.
    LaunchedEffect(Unit) { vm.refreshCommands() }

    // Mic: permission-gated, registra WAV e lo manda allo STT del gateway.
    val micPermission = remember {
        mutableStateOf(
            androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED,
        )
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        micPermission.value = ok
        if (ok && !recording) {
            vm.stopTts() // Hermes non deve trascrivere da solo la propria lettura
            if (runCatching { recorder.start() }.getOrDefault(false)) recording = true
            else android.widget.Toast.makeText(ctx, "Microfono non disponibile.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            // Tetto PRIMA di decodificare: il 5° allegato non paga lavoro buttato,
            // e un'immagine illeggibile non resta muta.
            if (attachments.size >= 4) {
                android.widget.Toast.makeText(ctx, "Massimo 4 allegati per messaggio.", android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            // Le immagini ANIMATE (GIF/WebP animato/APNG) passano byte-per-byte:
            // ritagliarle in JPEG le uccide (primo frame) e l'unico modo di
            // "vederle muovere" diventerebbe il player video. Cap 12 MB dichiarato.
            val anim = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openInputStream(uri)?.use { ins ->
                        val buf = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(64 * 1024)
                        var total = 0L
                        while (total <= 12L * 1024 * 1024) {
                            val n = ins.read(chunk)
                            if (n < 0) break
                            buf.write(chunk, 0, n)
                            total += n
                        }
                        if (total > 12L * 1024 * 1024) null
                        else animatedImageToDataUrl(buf.toByteArray())
                    }
                }.getOrNull()
            }
            if (anim != null) {
                attachments.add(ChatAttachment(
                    url = anim,
                    filename = chatAttachmentDisplayName(ctx, uri),
                    mimeType = mimeTypeFromDataUrl(anim),
                ))
            } else {
                val img = compressImageToDataUrl(ctx, uri)
                if (img != null) attachments.add(ChatAttachment(
                    url = img,
                    filename = chatAttachmentDisplayName(ctx, uri),
                    mimeType = mimeTypeFromDataUrl(img),
                ))
                else android.widget.Toast.makeText(ctx, "Non riesco a leggere quell'immagine (o supera i 12 MB).", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            if (attachments.size >= 4) {
                android.widget.Toast.makeText(ctx, "Massimo 4 allegati per messaggio.", android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            val file = withContext(Dispatchers.IO) { readChatAttachment(ctx, uri) }
            if (file != null) attachments.add(file)
            else android.widget.Toast.makeText(ctx, "File non leggibile o oltre 12 MB.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // Recapiti media e messaggi da altri device arrivano SENZA un run: la chat aperta
    // si riallinea da sola (polling leggero, solo con app in foreground e nessun run),
    // così il file recapitato compare appena il server lo deposita.
    LaunchedEffect(ui.sessionId) {
        if (ui.sessionId == null) return@LaunchedEffect
        while (true) {
            delay(3_000)
            vm.syncOpenSession()
        }
    }

    // reverseLayout: l'indice 0 è il messaggio più recente in basso.
    LaunchedEffect(ui.chat.items.size, ui.chat.items.lastOrNull()?.text?.length) {
        if (listState.firstVisibleItemIndex == 0) listState.scrollToItem(0)
    }

    // "Sono arrivato in fondo" lo sa solo la UI: il ViewModel non può misurarlo. Con
    // reverseLayout l'indice 0 È il fondo (offset 0 = ultimo messaggio attaccato al
    // composer), quindi è il segnale reale che l'utente ha letto tutto: diventa il
    // watermark del thread Assistente, e scrollando in alto i messaggi nuovi tornano
    // non-letti. Altre chat: il ViewModel ignora il segnale.
    LaunchedEffect(ui.sessionId) {
        snapshotFlow {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        }.collect { vm.setOpenChatAtBottom(it) }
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
            // scorre SOTTO la top bar e si ferma SOPRA il composer.
            // Anche la welcome screen deve essere sorgente: senza layerBackdrop
            // il vetro su chat vuota non avrebbe nulla da rifrangere.
            if (isEmptyChat) {
                WelcomePane(
                    onPick = { text -> input = text },
                    showSuggestions = settings.suggestions,
                    modifier = Modifier.fillMaxSize().layerBackdrop(glass),
                )
            } else {
                LazyColumn(
                    state = listState,
                    reverseLayout = true,
                    // Il viewport si ferma sopra il composer: anche scrollando, nessun
                    // messaggio o stato può essere disegnato dietro i due chip.
                    modifier = Modifier.fillMaxSize().layerBackdrop(glass).padding(bottom = composerBottom),
                    // composerBottom include composer e delta tastiera: il viewport
                    // si ferma sopra entrambi; contentPadding lascia solo il margine finale.
                    contentPadding = PaddingValues(top = 62.dp, bottom = 8.dp),
                ) {
                    // Il canvas media vive anche DOPO la fine del turno: il job gira sul
                    // GPU manager e il file arriva in chat da solo (nessun LLM da
                    // aspettare). Sparire a fine turno era il bug.
                    val genActive = genJobs.any { it.status in com.hermes.chat.GEN_ACTIVE_STATUSES }
                    if (ui.chat.running || genActive || genJobs.isNotEmpty()) {
                        item(key = "run-status") {
                            RunStatusLine(ui.chat, liveGen, genActive)
                        }
                        // Generazione media in corso sul GPU manager → canvas con % reale
                        // (sopra la riga di stato: è l'output che sta nascendo).
                        item(key = "gen-canvas") { GenerationCanvas(genJobs) }
                    }
                    // Pannello deleghe: item a SÉ, fuori dal gate "run in corso". Con i
                    // figli di delegate_task ancora in coda/in esecuzione la sezione resta
                    // anche dopo run.completed del run padre (il task in background è vivo,
                    // e il desktop lo mostra allo stesso modo). Sotto la riga di stato: in
                    // reverseLayout il secondo item è visivamente più in alto. Mai una riga
                    // inventata: esiste solo con i frame subagent.* / la tabella del run.
                    item(key = "subagents") { SubagentPanel(ui.chat.subagents) }
                    items(ui.chat.items.asReversed(), key = { it.id }) { msg ->
                        MessageView(msg, ttsActive = ttsActive, onSpeak = { vm.speak(it.id, it.text) }, onMenu = { msgMenu = msg }, onImage = { viewerImage = it }, onFollowup = { if (!ui.chat.running) vm.send(it) }, onSend = { if (!ui.chat.running) vm.send(it) })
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
                        // Se la lista bot non è ancora arrivata, almeno non mentire:
                        // mostra il profilo attivo, non il nome del default.
                        val botLabel = bots.firstOrNull { it.profile == botProfile }?.displayName
                            ?: botProfile.replace("-", " ").ifBlank { "Hermes" }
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

            // Menu slash-command: come nelle app ufficiali. Con "/" + prefisso in corso di
            // digitazione si elencano i comandi dell'hub; il tap inserisce "/nome " e il
            // testo si può completare (skill) o inviare subito (controlli, p.es. /model).
            val slashAll by vm.slashCommands.collectAsState()
            val slashQuery = remember(input) {
                Regex("^/([\\p{L}\\p{N}_-]*)$").find(input)?.groupValues?.get(1)?.lowercase()
            }
            val slashHits = remember(slashQuery, slashAll) {
                if (slashQuery == null) emptyList()
                else slashAll.filter { it.name.lowercase().startsWith(slashQuery) }.take(8)
            }
            if (slashHits.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = composerBottom)
                        .heightIn(max = 280.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xF2101014),
                ) {
                    LazyColumn(Modifier.fillMaxWidth()) {
                        items(slashHits, key = { it.name }) { cmd ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { input = "/${cmd.name} " }
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "/" + cmd.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (cmd.description.isNotBlank()) {
                                    Text(
                                        "  " + cmd.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(start = 8.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Pulsante "scendi all'ultima risposta": appare appena la lista non è più
            // ancorata in fondo (reverseLayout: fondo = indice 0). Tap = salto istantaneo.
            if (slashHits.isEmpty() && !isEmptyChat &&
                (listState.firstVisibleItemIndex > 0 || listState.canScrollBackward)
            ) {
                Surface(
                    onClick = { scope.launch { listState.scrollToItem(0) } },
                    shape = CircleShape,
                    color = Color(0xF2101014),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = composerBottom)
                        .size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.KeyboardArrowDown,
                            "scendi all'ultima",
                            tint = Color(0xFFEDEDEF),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            RunApprovalCard(
                approval = ui.chat.approval,
                onChoice = { choice ->
                    ui.chat.approval?.let { vm.resolveApproval(it, choice) }
                },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = composerBottom),
            )

            ChatComposer(
                value = input,
                onValueChange = { input = it },
                running = ui.chat.running,
                backdrop = glass,
                modifier = Modifier.align(Alignment.BottomCenter),
                onHeightChange = { heightPx -> composerHeight = Dp(heightPx.toFloat() / density.density) },
                sendOnEnter = settings.sendOnEnter,
                attachments = attachments,
                onRemoveAttachment = { i -> attachments.removeAt(i) },
                recording = recording,
                onMic = {
                    if (!micPermission.value) {
                        askMic.launch(android.Manifest.permission.RECORD_AUDIO)
                    } else if (!recording) {
                        vm.stopTts() // Hermes non deve trascrivere da solo la propria lettura
                        if (runCatching { recorder.start() }.getOrDefault(false)) recording = true
                        else android.widget.Toast.makeText(ctx, "Microfono non disponibile.", android.widget.Toast.LENGTH_SHORT).show()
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
                onPickFile = { pickFile.launch(arrayOf("*/*")) },
                research = research,
                onToggleResearch = { vm.toggleResearch() },
                modelSel = modelSel,
                onPickModel = { modelSheet = true },
                onSend = {
                    if (input.isNotBlank() || attachments.isNotEmpty()) {
                        if (ui.chat.running) {
                            sendChoiceOpen = true
                        } else {
                            vm.send(input, attachments.toList())
                            input = ""
                            attachments.clear()
                        }
                    }
                },
                onStop = { vm.stop() },
            )

            // Selettore modello+effort per questa chat (ModelPicker.kt).
            if (modelSheet) {
                ModelPickerSheet(
                    current = modelSel,
                    loadCatalog = { vm.loadModelCatalog() },
                    onApply = { sel ->
                        vm.setModelSel(ui.sessionId, sel)
                        modelSheet = false
                    },
                    onDismiss = { modelSheet = false },
                )
            }
        }
    }

    // Visore immagini a tutto schermo: il tap su un'immagine arriva da MessageView.
    viewerImage?.let { url -> FullImageViewer(url) { viewerImage = null } }
    RunSendDialog(
        open = sendChoiceOpen,
        steerEnabled = attachments.isEmpty() && input.isNotBlank(),
        onDismiss = { sendChoiceOpen = false },
        onSteer = {
            sendChoiceOpen = false
            vm.steer(input)
            input = ""
        },
        onQueue = {
            sendChoiceOpen = false
            vm.send(input, attachments.toList())
            input = ""
            attachments.clear()
        },
    )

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
    showSuggestions: Boolean = true,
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
        if (showSuggestions) {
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
}

@Composable
private fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    running: Boolean,
    backdrop: LayerBackdrop,
    modifier: Modifier = Modifier,
    onHeightChange: (Int) -> Unit = {},
    sendOnEnter: Boolean = true,
    attachments: List<ChatAttachment> = emptyList(),
    onRemoveAttachment: (Int) -> Unit = {},
    recording: Boolean = false,
    onMic: () -> Unit = {},
    onPickImage: () -> Unit = {},
    onPickFile: () -> Unit = {},
    research: Boolean = false,
    onToggleResearch: () -> Unit = {},
    modelSel: ModelSel? = null,
    onPickModel: () -> Unit = {},
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val pal = chatPalette()
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val canSend = value.isNotBlank() || attachments.isNotEmpty()
    // Un solo raggio per textbox e azione: il cerchio è inscritto nell'angolo.
    val composerCorner = 26.dp
    val actionSize = composerCorner * 2f

    Column(
        modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .padding(horizontal = 12.dp)
            .imePadding()
            // Misura il contenuto SENZA il padding IME: la lista paga separatamente
            // imeExtra, così tastiera e composer non vengono contati due volte.
            .onGloballyPositioned { onHeightChange(it.size.height) },
    ) {
        // Allegati: striscia di thumbnail sopra la pill (max 4, già compressi).
        if (attachments.isNotEmpty()) {
            Row(
                Modifier.padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                attachments.forEachIndexed { i, attachment ->
                    Box(
                        Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0x1FFFFFFF)),
                    ) {
                        if (attachment.isImage) {
                            coil.compose.AsyncImage(
                                // Anteprima: l'allegato è un data URL, Coil non conosce lo schema.
                                attachmentImageModel(attachment.url),
                                contentDescription = "allegato",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            )
                        } else {
                            Text(
                                text = attachment.filename.ifBlank { "File ${i + 1}" },
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                maxLines = 2,
                                modifier = Modifier.padding(6.dp),
                            )
                        }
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

        // Ricerca profonda: toggle del SINGOLO turno (default spento). Accesa, il
        // body di chat/stream porta "research": true e il gateway riporta un report
        // con l'allegato markdown; spenta, il campo non compare nel body.
        // ModelChip: selettore modello+effort PER questa chat (apre ModelPickerSheet).
        Row(
            Modifier.padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModelChip(sel = modelSel, onClick = onPickModel)
            ResearchChip(on = research, onClick = onToggleResearch)
        }

        Row(
            Modifier
                .fillMaxWidth()
                // Minimo pari al diametro del bottone: la pill non può diventare
                // più bassa del raggio richiesto sul display del telefono.
                .heightIn(min = actionSize)
                .glassPill(backdrop, pal, corner = composerCorner)
                .padding(start = 10.dp, end = 0.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Immagine: allegato nativo multimodale del gateway.
            IconButton(onClick = onPickImage, modifier = Modifier.size(38.dp)) {
                Icon(Icons.Default.Add, "allega immagine",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(21.dp))
            }
            // File generico: upload media + riferimento server leggibile dal tool file.
            IconButton(onClick = onPickFile, modifier = Modifier.size(38.dp)) {
                Icon(Icons.Default.Description, "allega file",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(21.dp))
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                maxLines = 6,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(
                    imeAction = if (sendOnEnter) ImeAction.Send else ImeAction.Default,
                ),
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
            // Il diametro è il doppio del raggio condiviso con la textbox.
            val actionShape = CircleShape
            if (running && !canSend) {
                IconButton(onClick = onStop, modifier = Modifier.size(actionSize)) {
                    Surface(
                        shape = actionShape,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(actionSize),
                    ) {
                        Icon(Icons.Default.Stop, "stop", tint = MaterialTheme.colorScheme.surface, modifier = Modifier.size(20.dp))
                    }
                }
            } else {
                IconButton(
                    onClick = { onSend() },
                    enabled = canSend,
                    modifier = Modifier.size(actionSize),
                ) {
                    Surface(
                        shape = actionShape,
                        color = if (canSend) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f),
                        modifier = Modifier.size(actionSize),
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
    ActionSheet(
        title = if (role == "user") "Il tuo messaggio" else "Risposta di Hermes",
        subtitle = msg.text.take(100).replace('\n', ' '),
        rows = buildList {
            add(SheetRow("copy", "Copia", Icons.Default.ContentCopy))
            if (role == "assistant") {
                add(SheetRow("speak", if (ttsOn) "Ferma lettura" else "Leggi ad alta voce",
                    if (ttsOn) Icons.Default.Stop else Icons.Default.VolumeUp))
            }
            add(SheetRow("share", "Condividi", Icons.Default.IosShare))
            if (role == "user") add(SheetRow("edit", "Modifica e invia di nuovo", Icons.Default.Edit))
            if (canRegenerate) add(SheetRow("regen", "Rigenera risposta", Icons.Default.Refresh))
        },
        onAction = onAction,
        onDismiss = onDismiss,
    )
}

/** Dialog per rinominare una sessione. */
@Composable
private fun RenameDialog(target: SessionRow?, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    if (target == null) return
    var text by remember(target.id) { mutableStateOf(target.title ?: "") }
    HermesDialog(
        onDismiss = onDismiss,
        title = "Rinomina chat",
        confirmLabel = "Salva",
        onConfirm = { if (text.isNotBlank()) onConfirm(text.trim()) },
        content = {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                label = { Text("Titolo") }, modifier = Modifier.fillMaxWidth(),
            )
        },
    )
}

// ------------------------------------------------------------- helpers ---

/** Condivisione/testo (chat intera o singolo messaggio) via intent nativo. */
private fun shareText(ctx: Context, title: String, text: String) {
    // EXTRA_TEXT viaggia nel Binder (transazione ~512 KB): un transcript lungo
    // fa TransactionTooLargeException. Si taglia a ~100k caratteri dichiarandolo.
    val capped = if (text.length > 100_000)
        text.take(100_000) + "\n\n\u26a0 Testo interrotto a 100.000 caratteri (limite di Android per la condivisione)."
    else text
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, capped)
    }
    runCatching { ctx.startActivity(Intent.createChooser(intent, "Condividi")) }
        .onFailure {
            android.widget.Toast.makeText(ctx, "Nessuna app in grado di condividere il testo.",
                android.widget.Toast.LENGTH_SHORT).show()
        }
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
            // EXIF: la fotocamera tiene dritta la foto con un tag, non ruotando i
            // pixel; senza qui, il gateway e ogni altro client la vedono storta.
            val upright = applyExifOrientation(ctx, uri, bmp)
            val out = java.io.ByteArrayOutputStream()
            upright.compress(Bitmap.CompressFormat.JPEG, 82, out)
            "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

private fun applyExifOrientation(ctx: Context, uri: Uri, bmp: android.graphics.Bitmap): android.graphics.Bitmap {
        val orient = runCatching {
            ctx.contentResolver.openInputStream(uri).use {
                android.media.ExifInterface(it!!).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL,
                )
            }
        }.getOrDefault(android.media.ExifInterface.ORIENTATION_NORMAL)
        if (orient == android.media.ExifInterface.ORIENTATION_NORMAL ||
            orient == android.media.ExifInterface.ORIENTATION_UNDEFINED) return bmp
        val m = android.graphics.Matrix()
        when (orient) {
            android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.preScale(-1f, 1f)
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.preScale(1f, -1f)
            android.media.ExifInterface.ORIENTATION_TRANSPOSE -> { m.preScale(-1f, 1f); m.postRotate(270f) }
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            android.media.ExifInterface.ORIENTATION_TRANSVERSE -> { m.preScale(-1f, 1f); m.postRotate(90f) }
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            else -> return bmp
        }
        val rotated = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (rotated !== bmp) bmp.recycle()
        return rotated
    }

/** Chip del toggle "Ricerca profonda": spenta è un contorno, accesa si riempie. */
@Composable
private fun ResearchChip(on: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val stroke = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    val tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .clip(shape)
            .background(if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent)
            .border(1.dp, stroke, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.TravelExplore, null, Modifier.size(15.dp), tint = tint)
        Spacer(Modifier.width(6.dp))
        Text(
            if (on) "Ricerca profonda attiva" else "Ricerca profonda",
            style = MaterialTheme.typography.labelMedium,
            color = tint,
        )
    }
}

/**
 * Riga di navigazione del drawer, stile sidebar ChatGPT: riga piena su fondo
 * trasparente (nessun "canvas" disegnato), icona 20dp ben leggibile, label come
 * "Nuova chat". Il feedback è solo il ripple alla pressione. Il badge è la pillola
 * errore già usata da "Assistente", non un secondo contenitore.
 */
@Composable
private fun NavRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    badge: Int,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(label, style = MaterialTheme.typography.titleSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (badge > 0) {
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier.clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text("$badge", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onError)
            }
        }
    }
}

/**
 * Voce "Assistente" del drawer: sezione autonoma in alto, stile "Dot" di ChatGPT.
 * Il "dot" è disegnato (l'icon set core non ha un circle) nell'avatar tondo già
 * usato dalla riga Impostazioni: coerenza col tema dell'app, nessuna icona nuova.
 * Una riga sola (come il riferimento): label + badge non-letti a destra, mai oltre
 * "99+" (AssistantUnread.badgeText). Il badge a 0 non si disegna.
 */
@Composable
private fun AssistantDrawerEntry(unread: Int, active: Boolean, onClick: () -> Unit) {
    val pal = chatPalette()
    val badge = AssistantUnread.badgeText(unread)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) pal.drawerHover else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(30.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            // Il punto: colore primario del tema = l'identità del bot che lavora.
            Box(Modifier.size(11.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
        }
        Spacer(Modifier.width(10.dp))
        Text(
            "Assistente",
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (badge.isNotEmpty()) {
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier.clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(badge, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onError)
            }
        }
    }
}

/**
 * Pill "Nuova" fluttuante in fondo al drawer (Matteo, 2026-12-17): sempre visibile
 * in basso a destra, sopra la lista e sopra la riga Impostazioni. Compatta per
 * richiesta esplicita: wrap-content ben sotto metà larghezza del drawer, solo penna
 * + "Nuova". Colore primario del tema con testo chiaro: è l'unica superficie piena
 * del drawer, e resta tale — non è una card, non ha bordi. Azione identica alla
 * riga "Nuova chat" in testa (che quindi resta: lui ha chiesto un ALTRO bottone).
 */
@Composable
private fun NewChatFab(onClick: () -> Unit) {
    Box(
        Modifier
            .padding(end = 14.dp, bottom = 14.dp)
            .shadow(8.dp, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.primary)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Edit, null, Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(7.dp))
            Text("Nuova", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimary)
        }
    }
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
 * Riga di stato mentre un run è in corso: macchina a stati costruita sugli eventi
 * del run (run.started, run.phase, assistant.reasoning, tool.started) — il silenzio
 * non inventa più la fase. "Connessione al gateway…" è la sola connessione reale:
 * prima del primo frame. Le metriche engine (LiveGen) restano un PLUS: aggiungono
 * tok/s reali alla fase prefill dichiarata, non la decidono loro.
 */
@Composable
private fun RunStatusLine(
    chat: com.hermes.chat.ChatUiState,
    live: com.hermes.chat.LiveGen?,
    genActive: Boolean = false,
) {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); tick++ } }
    // `tick >= 0` legge lo stato: senza lettura la composizione non si iscrive e
    // l'unico trigger di recomposition restano i token in arrivo (stallo invisibile).
    val now = System.currentTimeMillis()
    val idleSec = if (chat.lastActivityTs > 0 && tick >= 0) (now - chat.lastActivityTs) / 1000 else 0L
    // Il prefill è SILENZIOSO per progetto: durante il prompt l'SSE non emette byte
    // (un caso reale: 66k token = 16 s senza un carattere). "Nessun segnale" è vero
    // solo se anche le metriche engine dicono che il motore non sta lavorando.
    val engineBusy = live != null && (live.phase != null || (live.promptRead ?: 0) > 0)
    // "Nessun segnale" solo quando la fase NON è dichiarata: un tool lungo o un prefill
    // dichiarato (run.phase) sono silenzio per natura — l'etichetta della fase ha già il
    // suo cronometro, e gridare "guasto" mentre il run è in una fase nota è falso.
    // Una generazione media in coda NON è silenzio: il server sta lavorando, e mentre
    // la UI del job è a schermo non si deve gridare "nessun segnale" né chiudere nulla.
    val stuck = idleSec > 20 && !engineBusy && !genActive &&
        chat.activeTool == null && chat.phase == null
    // Velocità reale dal motore: in prefill il numero vivo è live.prefill_tok_s_mean
    // (live.tok_s è null PER PROGETTO mentre legge — probe sul motore reale del
    // 2026-12-10), in decodifica live.tok_s. Il motore non lo espone → nessun numero.
    val speed = live?.let { l ->
        (if (l.phase == "prefill") l.prefillTokS else l.tokS)?.takeIf { it > 0 }?.let {
            String.format(java.util.Locale.US, " · %.0f tok/s", it)
        }
    }.orEmpty()
    // Dettagli della lettura dai contatori reali del motore: prompt_tokens è il conteggio
    // reale del prompt corrente (presente dal primo campione), read/total compaiono a
    // pipeline avviata (prefill a 2 stage), reused è la fetta già in cache KV — è ciò che
    // rende un contesto da 60k una lettura di pochi secondi, e il numero lo spiega.
    val prefillDetail = live?.takeIf { it.phase == "prefill" }?.let { l ->
        val read = if ((l.promptTotal ?: 0) > 0 && (l.promptRead ?: 0) > 0) " · ${l.promptRead}/${l.promptTotal} letti" else ""
        val reused = (l.reused ?: 0).takeIf { it > 0 }?.let { " · $it in cache" } ?: ""
        read + reused
    }.orEmpty()
    val label = when {
        // Turno chiuso, job media ancora vivo sul server: si aspetta il FILE, non l'LLM.
        genActive && !chat.running ->
            "Generazione media in corso sul server — l'immagine/video arriva qui appena è pronto"
        stuck -> "Nessun segnale dal gateway da ${idleSec}s: verifica rete/Tailscale"
        // Nessun frame del run: sola connessione HTTP davvero in corso.
        !chat.runEventSeen -> "Connessione al gateway…"
        // Fase dichiarata da un evento: più specifica del generico "sta ragionando".
        chat.activeTool != null -> "Tool in esecuzione: ${chat.activeTool}"
        // Prefill: l'evento run.phase del run (per-run, affidabile) vince sempre. La
        // clausola engine è un fallback: il blocco live del motore è GLOBALE (parallel=3),
        // quindi un prefill di ALTRO (rigenerazione titolo, secondo turno) non deve
        // riscrivere l'etichetta mentre QUESTO run sta producendo. Via libera solo se
        // il run non ha ancora token recenti (idle > 2s o nessun token visto).
        chat.phase == "prefill"
            || (live?.phase == "prefill" && chat.phase == null
                && (!chat.firstToken || idleSec > 2)) -> {
            val phaseSec = when {
                (live?.phaseElapsedS ?: 0.0) > 0 -> live!!.phaseElapsedS!!.toLong()
                chat.phaseTs > 0 -> (now - chat.phaseTs) / 1000
                else -> 0L
            }
            val tokens = live?.promptTokens?.takeIf { it > 0 }?.let { "$it token" }
                ?: chat.promptTokensApprox?.let { "~$it token (stima)" }
                ?: "il contesto"
            "Lettura del contesto ($tokens$prefillDetail) — ${phaseSec}s$speed"
        }
        chat.reasoningSeen && !chat.firstToken -> "Ragionamento in corso…$speed"
        // Silenzio dopo run.started senza fase nota: NON è una connessione (il flusso
        // ha già consegnato eventi del run): etichetta d'attesa, gli stessi contatori
        // che prima finivano sotto "Connessione al gateway…".
        !chat.firstToken && idleSec > 5 -> "In attesa del primo token…$speed"
        !chat.firstToken -> "Avvio del turno…"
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

/**
 * Sezione deleghe (figli di delegate_task), come lo stack del desktop: chip
 * "N Subagent" + banner "Riprenderò quando il task in background sarà finito" +
 * pannello collassabile con una riga per figlio (goal + stato reale dal run
 * stream). "in coda" viene da subagent.spawn_requested (gateway ≥
 * subagent-spawn-forward), il cronometro live dalla nascita del subagent.start, la
 * durata finale dal duration_seconds dichiarato. Nessun numero inventato: senza
 * frame nessun pannello.
 *
 * La sezione NON è legata al run padre: con un figlio queued/running resta visibile
 * anche dopo run.completed (è il task in background che continua a vivere sul
 * gateway); quando tutti i figli sono terminali e non c'è un active_run il
 * ViewModel svuota la lista e qui non si disegna più nulla.
 */
@Composable
private fun SubagentPanel(rows: List<com.hermes.chat.SubagentRow>) {
    if (rows.isEmpty()) return
    var tick by remember { mutableIntStateOf(0) }
    // Tick solo se c'è qualcosa che avanza: una riga conclusa non si rianima.
    if (rows.any { com.hermes.chat.Reducer.isPendingSubagent(it) }) {
        LaunchedEffect(Unit) { while (true) { delay(1_000); tick++ } }
    }
    var expanded by remember { mutableStateOf(true) }
    val now = System.currentTimeMillis()
    // I figli NON terminali (queued/running) sono la regola unica in Reducer: sono
    // loro che tengono in vita chip + banner, anche dopo run.completed del padre.
    val pending = rows.filter { com.hermes.chat.Reducer.isPendingSubagent(it) }
    val running = rows.count { it.status == "running" }
    val queued = rows.count { it.status == "queued" }
    val finished = rows.count { it.status == "done" || it.status == "failed" || it.status == "interrupted" }
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), shape),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Chip "N Subagent" (la sezione collassabile è quella che l'utente vede
            // anche sul desktop): N = i figli della sezione. Accanto, i conteggi per
            // stato misurati dai frame: nessuna stima, nessun stato inventato.
            Text(
                "${rows.size} Subagent",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
            val detail = listOfNotNull(
                if (running > 0) "$running in esecuzione" else null,
                if (queued > 0) "$queued in coda" else null,
                if (finished > 0) "$finished concluse" else null,
            ).joinToString(" · ")
            if (detail.isNotEmpty()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            Icon(
                if (expanded) Icons.Default.KeyboardArrowDown else androidx.compose.material.icons.Icons.Default.KeyboardArrowUp,
                if (expanded) "comprimi" else "espandi",
                Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Banner: la stessa promessa del desktop ("Will resume when the background
        // task finishes"). Una riga per task ancora in coda/in esecuzione (le prime
        // tre, poi il conteggio): gli stati restano quelli dichiarati dal gateway.
        if (pending.isNotEmpty()) {
            Column(Modifier.padding(horizontal = 14.dp).padding(bottom = 6.dp)) {
                if (pending.size == 1) {
                    Text(
                        "Riprenderò quando il task in background sarà finito",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                } else {
                    pending.take(3).forEach { row ->
                        Text(
                            "Riprenderò quando «${row.goal.ifBlank { "task in background" }}» sarà finito",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (pending.size > 3) {
                        Text(
                            "+${pending.size - 3} altri task in background",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (expanded) {
            rows.forEach { row ->
                val dot = when (row.status) {
                    "running" -> MaterialTheme.colorScheme.primary
                    "queued" -> MaterialTheme.colorScheme.outline
                    "failed" -> MaterialTheme.colorScheme.error
                    "interrupted" -> MaterialTheme.colorScheme.tertiary
                    else -> Color(0xFF3FB950)
                }
                val tail = when (row.status) {
                    "queued" -> "in coda…"
                    "running" -> if (row.startedTs > 0 && tick >= 0)
                        "· " + com.hermes.chat.Reducer.formatDuration((now - row.startedTs) / 1000) else "· in esecuzione"
                    "done" -> "fatta" + (row.durationS?.let { " · " + com.hermes.chat.Reducer.formatDuration(it.toLong()) } ?: "")
                    "failed" -> "fallita"
                    "interrupted" -> "interrotta"
                    else -> row.status
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(dot))
                    Text(
                        (if (row.taskCount > 1) "#${row.taskIndex + 1}/${row.taskCount} " else "") +
                            row.goal.ifBlank { "subagent" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        tail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

/**
 * Canvas di generazione stile ChatGPT: mentre un job media gira sul GPU manager mostro
 * progresso reale (campo progress del job store: progress_state per nodo completato /
 * nodi totali — mai una stima). Se non c'è un job attivo non si disegna nulla: la
 * percentuale esiste solo se il sampler la sta davvero producendo.
 */
@Composable
private fun GenerationCanvas(jobs: List<com.hermes.chat.GenJob>) {
    val job = jobs.firstOrNull { it.status == "running" } ?: jobs.firstOrNull() ?: return
    val shape = RoundedCornerShape(18.dp)
    // Il manager riporta salti per nodo (~5-8%): interpolo per una scansione continua.
    val frac by androidx.compose.animation.core.animateFloatAsState(
        targetValue = job.progress.toFloat(),
        animationSpec = androidx.compose.animation.core.tween(durationMillis = 600),
        label = "genProgress",
    )
    // Sfondo "che respira": gradient che deriva lentamente = segnale visibile che la GPU lavora.
    // Stesso pattern di tick della riga di stato: niente API infinite-transition (non sul classpath).
    var driftTick by remember { mutableIntStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(Unit) { while (true) { delay(80); driftTick++ } }
    val phase = ((driftTick % 150) / 150f)  // ciclo 12 s
    val drift = if (phase < 0.5f) phase * 2f else (1f - phase) * 2f // ping-pong 0→1→0
    val c1 = androidx.compose.ui.graphics.Color.hsl(258f - drift * 40f, 0.55f, 0.30f)
    val c2 = androidx.compose.ui.graphics.Color.hsl(200f + drift * 40f, 0.55f, 0.20f)
    val kindLabel = if (job.kind == "video") "Generazione video" else "Generazione immagine"
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
    ) {
        androidx.compose.foundation.layout.BoxWithConstraints(
            Modifier.fillMaxWidth().height(190.dp).clip(shape)
                .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(c1, c2)))
                .border(1.dp, androidx.compose.ui.graphics.Color.White.copy(alpha = 0.12f), shape),
        ) {
            val wPx = with(androidx.compose.ui.platform.LocalDensity.current) { maxWidth.toPx() }
            // Banda di luce che attraversa il canvas (shimmer): cuore del "canva animato".
            val band = androidx.compose.ui.graphics.Brush.horizontalGradient(
                colors = listOf(
                    androidx.compose.ui.graphics.Color.Transparent,
                    androidx.compose.ui.graphics.Color.White.copy(alpha = 0.10f),
                    androidx.compose.ui.graphics.Color.Transparent,
                ),
                startX = drift * wPx * 2f - wPx, endX = drift * wPx * 2f - wPx + wPx * 0.6f,
            )
            Box(Modifier.fillMaxSize().background(band))
            Column(
                Modifier.fillMaxSize().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    kindLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.75f),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (job.status == "running") "${(frac * 100).toInt()}%" else "In coda…",
                    style = MaterialTheme.typography.headlineMedium,
                    color = androidx.compose.ui.graphics.Color.White,
                )
                Spacer(Modifier.height(10.dp))
                // Barra disegnata a mano: nessuna dipendenza da overload di API material3.
                Box(
                    Modifier.width(160.dp).height(4.dp)
                        .background(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.18f), CircleShape),
                ) {
                    Box(
                        Modifier.width(160.dp * frac).fillMaxHeight()
                            .background(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.9f), CircleShape),
                    )
                }
            }
        }
    }
}
