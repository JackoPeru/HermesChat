@file:OptIn(ExperimentalMaterial3Api::class)

package com.hermes.chat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.material3.DrawerValue
import com.hermes.chat.ChatViewModel
import com.hermes.chat.DEFAULT_BASE_URL
import com.hermes.chat.HermesChatApp
import com.hermes.chat.SessionRow
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun MainScaffold(app: HermesChatApp) {
    val vm: ChatViewModel = viewModel()
    // Auto-invio di prima (solo test/diagnostica).
    val pending = app.pendingFirstMessage
    if (pending != null) {
        app.pendingFirstMessage = null
        LaunchedEffect(pending) { vm.send(pending) }
    }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val runtime by app.runtime.collectAsState()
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
                )
            },
        ) {
            ChatScreen(
                vm = vm,
                onMenu = { scope.launch { drawerState.open() } },
                onNewChat = { vm.newChat() },
            )
        }
    }

    if (showSettings) {
        SettingsSheet(app, onDismiss = { showSettings = false })
    }
}

@Composable
private fun DrawerContent(
    sessions: List<SessionRow>,
    currentId: String?,
    onNewChat: () -> Unit,
    onSelect: (String) -> Unit,
    onSettings: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(sessions, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) sessions
        else sessions.filter {
            (it.title ?: "").lowercase().contains(q) || (it.preview ?: "").lowercase().contains(q)
        }
    }
    ModalDrawerSheet(Modifier.width(340.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text("HermesChat", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(onClick = onNewChat, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Nuova chat")
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                placeholder = { Text("Cerca nelle chat") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(filtered, key = { it.id }) { row ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(row.id) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(
                        row.title ?: row.id,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (row.id == currentId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    val preview = row.preview ?: ""
                    if (preview.isNotBlank()) {
                        Text(
                            preview.replace('\n', ' '),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        "${relativeTime(maxOf(row.last_active ?: row.started_at, row.started_at))} · ${row.message_count} msg",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        TextButton(onClick = onSettings, modifier = Modifier.fillMaxWidth().padding(8.dp)) {
            Icon(Icons.Default.Settings, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Impostazioni")
        }
    }
}

@Composable
private fun ChatScreen(vm: ChatViewModel, onMenu: () -> Unit, onNewChat: () -> Unit) {
    val ui by vm.ui.collectAsState()
    var input by remember(ui.sessionId) { mutableStateOf("") }
    var bannerVisible by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // reverseLayout: l'indice 0 è il messaggio più recente in basso.
    LaunchedEffect(ui.chat.items.size, ui.chat.items.lastOrNull()?.text?.length) {
        if (listState.firstVisibleItemIndex == 0) listState.scrollToItem(0)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onMenu) { Icon(Icons.Default.Menu, "menu") } },
                title = {
                    Text(
                        ui.sessionTitle ?: "Nuova chat",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                actions = {
                    IconButton(onClick = onNewChat) { Icon(Icons.Default.Add, "nuova chat") }
                },
            )
        },
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).padding(horizontal = 12.dp)) {
            if (ui.banner != null && bannerVisible) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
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
            if (ui.chat.items.isEmpty() && !ui.loading) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Text("Cosa facciamo?", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Text("Scrivi per iniziare: la chat parla col tuo Hermes.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    state = listState,
                    reverseLayout = true,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
                ) {
                    items(ui.chat.items.asReversed(), key = { it.id }) { msg ->
                        MessageView(msg)
                    }
                }
            }
            Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("Messaggio…") },
                    modifier = Modifier.weight(1f),
                    maxLines = 6,
                )
                Spacer(Modifier.width(8.dp))
                if (ui.chat.running) {
                    IconButton(onClick = { vm.stop() }) { Icon(Icons.Default.Stop, "stop", tint = MaterialTheme.colorScheme.error) }
                } else {
                    IconButton(
                        onClick = { vm.send(input); input = "" },
                        enabled = input.isNotBlank(),
                    ) { Icon(Icons.AutoMirrored.Filled.Send, "invia") }
                }
            }
        }
    }
}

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
                Button(onClick = {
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
                    Button(onClick = { scope.launch { updater.downloadAvailableUpdate() } }, enabled = !updateState.isDownloading) {
                        Text("Scarica")
                    }
                }
                if (updateState.downloadedApkPath != null) {
                    Button(onClick = { updater.installDownloadedUpdate() }) { Text("Installa") }
                }
            }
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
