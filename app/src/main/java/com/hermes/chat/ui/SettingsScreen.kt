package com.hermes.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hermes.chat.AppSettings
import com.hermes.chat.ChatViewModel
import com.hermes.chat.DEFAULT_BASE_URL
import com.hermes.chat.HermesChatApp
import com.hermes.chat.HubNotifier
import com.hermes.chat.PushRegistrar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Impostazioni a schermo intero, struttura a sezioni come ChatGPT:
 * connessione, comportamento chat, aspetto, dati, aggiornamenti, informazioni.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: HermesChatApp, vm: ChatViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    // Se l'utente accende "Notifica a risposta pronta" ma non ha il permesso
    // POST_NOTIFICATIONS (Android 13+), la notifica non uscirebbe mai: chiediamolo qui,
    // che è il punto in cui ha appena espresso l'intenzione.
    val notifPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { /* esito non bloccante: il toggle resta, la notifica dipende dal permesso */ }
    val settings by app.settings.collectAsState()
    val engine by vm.engine.collectAsState()
    val runtime by app.runtime.collectAsState()
    val updater = app.appUpdateManager()
    val updateState by updater.state.collectAsState()

    var base by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf<String?>(null) }
    var confirmDeleteAll by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val cfg = app.configStore.load()
        base = cfg.baseUrl.ifBlank { DEFAULT_BASE_URL }
        token = cfg.token
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(WindowInsets.systemBars.asPaddingValues()),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "indietro") }
                Text("Impostazioni", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 6.dp))
            }

            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .widthIn(max = 640.dp)
                    .padding(horizontal = 16.dp),
            ) {
                // ------------------------------------------------ profilo --
                SettingsSection("Account") {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(42.dp).clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Wordmark(Modifier.size(26.dp), color = MaterialTheme.colorScheme.onSurface)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Hermes", style = MaterialTheme.typography.titleSmall)
                            Text(
                                runtime?.config?.baseUrl?.removePrefix("http://")?.removePrefix("https://")
                                    ?.trimEnd('/') ?: "nessun gateway",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        // Indicatore di connessione onesto: verde solo se il motore risponde.
                        val online = engine != null
                        Box(
                            Modifier.size(8.dp).clip(CircleShape)
                                .background(if (online) Color(0xFF4CC38A) else Color(0xFF6B6B70)),
                        )
                    }
                }

                // ------------------------------------------------- chat --
                SettingsSection("Chat") {
                    SwitchRow(
                        "Invia con Invio",
                        "Se disattivi, Invio va a capo e invii dal pulsante.",
                        settings.sendOnEnter,
                    ) { scope.launch { app.updateSettings { st -> st.copy(sendOnEnter = it) } } }
                    SwitchRow(
                        "Suggerimenti in home",
                        "Mostra le proposte sulla schermata iniziale vuota.",
                        settings.suggestions,
                    ) { scope.launch { app.updateSettings { st -> st.copy(suggestions = it) } } }
                    SwitchRow(
                        "Leggi le risposte automaticamente",
                        "A risposta completata, Hermes la legge ad alta voce.",
                        settings.autoSpeak,
                    ) { scope.launch { app.updateSettings { st -> st.copy(autoSpeak = it) } } }
                    SwitchRow(
                        "Notifica a risposta pronta",
                        "Avviso quando una risposta finisce in background.",
                        settings.notifyDone,
                    ) { on ->
                        scope.launch { app.updateSettings { st -> st.copy(notifyDone = on) } }
                        if (on && android.os.Build.VERSION.SDK_INT >= 33 &&
                            androidx.core.content.ContextCompat.checkSelfPermission(
                                context, android.Manifest.permission.POST_NOTIFICATIONS,
                            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        ) {
                            // Da API 34, dopo due rifiuti il sistema riapre il dialog in
                            // silenzio: dopo, l'unico posto utile sono le impostazioni app.
                            val act = context as? android.app.Activity
                            val askAgain = android.os.Build.VERSION.SDK_INT < 34 ||
                                (act != null && androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(
                                    act, android.Manifest.permission.POST_NOTIFICATIONS))
                            if (askAgain) {
                                notifPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                runCatching {
                                    context.startActivity(
                                        android.content.Intent(
                                            android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                                        ).putExtra(
                                            android.provider.Settings.EXTRA_APP_PACKAGE,
                                            context.packageName,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                    SwitchRow(
                        "Notifica approvazioni",
                        "Avviso quando Hermes attende una tua scelta.",
                        settings.notifyApprovals,
                    ) { on -> scope.launch { app.updateSettings { st -> st.copy(notifyApprovals = on) } } }
                    SwitchRow(
                        "Notifiche automazioni",
                        "Avvisi dei job pianificati e delle automazioni.",
                        settings.notifyAutomations,
                    ) { on -> scope.launch { app.updateSettings { st -> st.copy(notifyAutomations = on) } } }
                    SwitchRow(
                        "Avvisi dei bot (cron)",
                        "Notifiche dei job pianificati e degli specialisti, anche a app chiusa.",
                        settings.hubNotices,
                    ) { on ->
                        scope.launch {
                            app.updateSettings { st -> st.copy(hubNotices = on) }
                            // K: il toggle deve accendere/spegnere DAVVERO le due vie
                            // (push FCM + worker a app chiusa), non solo il flag:
                            // prima, spegnendo, il worker continuava a notificare.
                            if (on) {
                                HubNotifier.schedule(context)
                                app.runtime.value?.config?.let { cfg ->
                                    runCatching { PushRegistrar.ensureRegistered(app, cfg) }
                                }
                            } else {
                                HubNotifier.cancel(context)
                            }
                        }
                    }
                }

                // ----------------------------------------------- aspetto --
                SettingsSection("Aspetto") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text("Dimensione testo", style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SegmentOption("Piccolo", settings.fontScale < 0.95f) {
                                scope.launch { app.updateSettings { st -> st.copy(fontScale = 0.9f) } }
                            }
                            SegmentOption("Medio", settings.fontScale in 0.95f..1.05f) {
                                scope.launch { app.updateSettings { st -> st.copy(fontScale = 1.0f) } }
                            }
                            SegmentOption("Grande", settings.fontScale > 1.05f) {
                                scope.launch { app.updateSettings { st -> st.copy(fontScale = 1.15f) } }
                            }
                        }
                    }
                }

                // ------------------------------------------------- dati --
                SettingsSection("Dati") {
                    ActionRow(
                        "Elimina tutte le chat",
                        "Tutte le conversazioni del bot attivo sul gateway.",
                        danger = true,
                        onClick = { confirmDeleteAll = true },
                    )
                    var cacheMsg by remember { mutableStateOf<String?>(null) }
                    ActionRow(
                        "Svuota cache locale",
                        cacheMsg ?: "Rimuove la copia offline di chat e messaggi (mai quelle sul server).",
                        onClick = {
                            // M: deleteRecursively su centinaia di file sulla Main è
                            // un scatto visibile; il clear va su IO e il messaggio
                            // arriva quando ha finito.
                            cacheMsg = "Svuotamento…"
                            scope.launch {
                                withContext(Dispatchers.IO) { app.cacheStore.clearAll() }
                                cacheMsg = "Cache locale svuotata."
                            }
                        },
                    )
                }

                // ---------------------------------------- aggiornamenti --
                SettingsSection("Aggiornamenti") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(
                            "v${updateState.currentVersionName} (${updateState.currentVersionCode})",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        updateState.statusMessage?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (updateState.isDownloading) {
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(progress = { updateState.downloadProgress },
                                Modifier.fillMaxWidth())
                            updateState.downloadLabel.takeIf { it.isNotBlank() }?.let {
                                Spacer(Modifier.height(4.dp))
                                Text(it, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { scope.launch { updater.checkForUpdates(force = true) } },
                                enabled = !updateState.isChecking,
                            ) { Text(if (updateState.isChecking) "Controllo…" else "Controlla ora") }
                            if (updateState.availableRelease != null && updateState.downloadedApkPath == null) {
                                androidx.compose.material3.Button(
                                    onClick = { scope.launch { updater.downloadAvailableUpdate() } },
                                    enabled = !updateState.isDownloading,
                                ) { Text("Scarica") }
                            }
                            if (updateState.downloadedApkPath != null) {
                                androidx.compose.material3.Button(onClick = { updater.installDownloadedUpdate() }) {
                                    Text("Installa")
                                }
                            }
                        }
                    }
                }

                // ------------------------------------------------ server --
                SettingsSection("Connessione al gateway") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        OutlinedTextField(
                            value = base, onValueChange = { base = it },
                            label = { Text("Base URL") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = token, onValueChange = { token = it },
                            label = { Text("Chiave API") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        saved?.let {
                            Spacer(Modifier.height(6.dp))
                            Text(it, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            androidx.compose.material3.Button(onClick = {
                                scope.launch {
                                    runCatching { app.saveConfig(base, token) }
                                        .onSuccess { saved = "Salvato. " }
                                        .onFailure { saved = it.message ?: "Errore" }
                                }
                            }) { Text("Salva") }
                            TextButton(onClick = {
                                scope.launch {
                                    runCatching { app.saveConfig(base, "") } // token vuoto → torna al setup
                                        .onSuccess { saved = "Disconnesso." }
                                        .onFailure { saved = it.message ?: "Errore" }
                                }
                            }) { Text("Disconnetti") }
                        }
                    }
                }

                // ------------------------------------------------- info --
                SettingsSection("Informazioni") {
                    InfoRow("Modello attivo", engine?.model ?: "sconosciuto (gateway non raggiungibile?)")
                    InfoRow("Bot attivo", vm.bot.collectAsState().value.takeIf { it.isNotBlank() }
                        ?.replace("-", " ") ?: "Hermes (standard)")
                    InfoRow("Pacchetto", "com.hermes.chat")
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }

    if (confirmDeleteAll) {
        HermesDialog(
            onDismiss = { confirmDeleteAll = false },
            title = "Eliminare tutte le chat?",
            message = "Le conversazioni del bot attivo verranno rimosse dal gateway. Operazione irreversibile.",
            confirmLabel = "Elimina tutto",
            danger = true,
            onConfirm = {
                vm.deleteAllSessions()
                confirmDeleteAll = false
            },
        )
    }
}

// ------------------------------------------------------------- mattoncini --

@Composable
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 6.dp, top = 18.dp, bottom = 6.dp),
    )
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column { content() }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ActionRow(title: String, subtitle: String, danger: Boolean = false, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyLarge,
            color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        Text(subtitle, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SegmentOption(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Text(
        label,
        style = MaterialTheme.typography.bodyMedium,
        color = if (selected) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 12.dp).weight(1f, fill = false),
        )
    }
}
