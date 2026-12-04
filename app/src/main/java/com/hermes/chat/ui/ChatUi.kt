@file:OptIn(ExperimentalMaterial3Api::class)

package com.hermes.chat.ui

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
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.hermes.chat.SessionRow
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.launch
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
    val ui by vm.ui.collectAsState()
    var showSettings by remember { mutableStateOf(false) }

    CompositionLocalProvider(LocalGatewayClient provides runtime?.client) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = true,
            drawerContent = {
                DrawerContent(
                    sessions = sessions,
                    currentId = ui.sessionId,
                    onNewChat = { vm.newChat(); scope.launch { drawerState.close() } },
                    onSelect = { id -> vm.openSession(id); scope.launch { drawerState.close() } },
                    onSettings = { showSettings = true },
                    onDelete = { vm.deleteSession(it) },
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
    currentId: String?,
    onNewChat: () -> Unit,
    onSelect: (String) -> Unit,
    onSettings: () -> Unit,
    onDelete: (String) -> Unit,
) {
    val pal = chatPalette()
    var query by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<SessionRow?>(null) }
    val filtered = remember(sessions, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) sessions
        else sessions.filter {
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
                            .combinedClickable(onClick = { onSelect(row.id) }, onLongClick = { pendingDelete = row })
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            row.title ?: row.id,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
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
}

private data class DateGroup(val label: String, val rows: List<SessionRow>)

private fun groupByDate(rows: List<SessionRow>): List<DateGroup> {
    val dayMs = 86_400_000L
    val today = Calendar.getInstance().let { it.set(Calendar.HOUR_OF_DAY, 0); it.set(Calendar.MINUTE, 0); it.set(Calendar.SECOND, 0); it.timeInMillis }
    val buckets = linkedMapOf("Oggi" to mutableListOf<SessionRow>(), "Ieri" to mutableListOf(), "Ultimi 7 giorni" to mutableListOf(), "Ultimi 30 giorni" to mutableListOf(), "Prima" to mutableListOf())
    for (r in rows) {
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
    return buckets.filter { it.value.isNotEmpty() }.map { DateGroup(it.key, it.value) }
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
    val ui by vm.ui.collectAsState()
    // Back da chat aperta: si torna alla home senza chiudere l'app.
    BackHandler(enabled = ui.sessionId != null) { vm.newChat() }
    var input by remember { mutableStateOf("") }
    var bannerVisible by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()
    val glass = rememberLayerBackdrop()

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
                    items(ui.chat.items.asReversed(), key = { it.id }) { msg ->
                        MessageView(msg)
                    }
                }
            }

            // Top bar vetrata fluttuante: contenuto sotto, vetro sopra.
            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().height(54.dp).glassBar(glass, pal),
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
                if (ui.banner != null && bannerVisible) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            ui.banner ?: "",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { bannerVisible = false }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, "chiudi", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            ChatComposer(
                value = input,
                onValueChange = { input = it },
                running = ui.chat.running,
                backdrop = glass,
                modifier = Modifier.align(Alignment.BottomCenter),
                onSend = {
                    if (input.isNotBlank()) { vm.send(input); input = "" }
                },
                onStop = { vm.stop() },
            )
        }
    }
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
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val pal = chatPalette()
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val canSend = value.isNotBlank()

    Row(
        modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .padding(horizontal = 12.dp)
            .imePadding()
            .padding(top = 4.dp, bottom = 10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Row(
            Modifier
                .weight(1f)
                .glassPill(backdrop, pal, corner = 26.dp)
                .padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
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
                                "Chiedi a Hermes…",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        inner()
                    }
                },
            )
            Spacer(Modifier.width(6.dp))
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
    }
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

