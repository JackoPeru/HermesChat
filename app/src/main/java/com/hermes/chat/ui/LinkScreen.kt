package com.hermes.chat.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hermes.chat.link.ATTACK_MAX_LINES
import com.hermes.chat.link.ATTACK_MAX_RUNS
import com.hermes.chat.link.LinkApproval
import com.hermes.chat.link.LinkAttackResult
import com.hermes.chat.link.LinkKeyguardService
import com.hermes.chat.link.LinkUiState
import com.hermes.chat.link.LinkSessionState
import com.hermes.chat.link.LinkTimelineKind
import com.hermes.chat.link.LinkViewModel
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Schermata "Link": sessione HLK verso il gateway Link, approvazioni, emergency
 * stop. Stessi mattoncini di SettingsScreen (sezione su Surface scura, righe
 * info): nessuna lib di navigazione, si apre con un flag in MainScaffold come
 * le Impostazioni.
 *
 * Onestà prima di tutto: la card dispositivo mostra SOLO dati arrivati davvero
 * dal gateway (GET /v1/link/status|capabilities); finché non arrivano c'è
 * scritto NOT VERIFIED, mai finti valori. La Live View è un placeholder
 * dichiarato: l'implementazione (media plane HLK §4) è la fase successiva.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val vm: LinkViewModel = viewModel()
    val ctx = LocalContext.current
    val state by vm.ui.collectAsState()
    var urlDraft by remember { mutableStateOf(state.gatewayUrl) }
    // La configurazione automatica arriva DOPO la prima composizione (il
    // provisioning parte con la ViewModel): senza questo sync il campo resta
    // vuoto e un tap su Salva cancellerebbe l'URL appena provisionato.
    LaunchedEffect(state.gatewayUrl) {
        if (urlDraft.isBlank()) urlDraft = state.gatewayUrl
    }
    // La chiave salvata non viene mai rimessa nel campo: si inserisce solo.
    var keyDraft by remember { mutableStateOf("") }
    var targetDraft by remember { mutableStateOf(vm.targetDeviceId) }
    var urlSaved by remember { mutableStateOf<String?>(null) }
    var showConnectionSettings by remember { mutableStateOf(false) }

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
                Text("Link", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 6.dp))
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { vm.refresh() }) { Icon(Icons.Default.Refresh, "aggiorna stato") }
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .widthIn(max = 640.dp)
                    .padding(horizontal = 16.dp),
            ) {
                state.lastError?.let {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f).padding(start = 6.dp, top = 8.dp),
                        )
                        IconButton(
                            onClick = { vm.dismissBanner() },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Icons.Default.Close, "Chiudi", modifier = Modifier.size(16.dp))
                        }
                    }
                }

                // ------------------------------------------ connessione --
                LinkSection("Connessione") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Button(
                            onClick = {
                                when {
                                    state.provisioning -> Unit
                                    state.linkConfigured -> vm.connect()
                                    else -> showConnectionSettings = true
                                }
                            },
                            enabled = !state.provisioning && (state.canConnect || !state.linkConfigured),
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                        ) {
                            Text(
                                when {
                                    state.provisioning -> "Configurazione automatica…"
                                    !state.linkConfigured -> "Configura Hermes Link"
                                    state.session == LinkSessionState.ACTIVE -> "Connesso — comando da chat"
                                    state.session == LinkSessionState.PAIRING -> "Connessione in corso…"
                                    state.session == LinkSessionState.REVOKED -> "Sessione revocata"
                                    state.session == LinkSessionState.ERROR -> "Riprova connessione"
                                    else -> "Connetti Hermes Link"
                                },
                            )
                        }
                        Text(
                            when {
                                state.provisioning -> "Recupero in automatico la configurazione dal hub…"
                                state.linkConfigured -> "Un tap avvia il tethering USB e concede tutte le capability della sessione."
                                else -> "URL o chiave mancanti: aprili una volta dalle Impostazioni."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        if (state.linkConfigured) {
                            OutlinedButton(
                                onClick = {
                                    // Senza WRITE_SETTINGS il sistema rifiuta startTethering
                                    // da un'app normale: prima il permesso, poi il pannello.
                                    val intent = if (Settings.System.canWrite(ctx)) {
                                        Intent("android.settings.TETHER_SETTINGS")
                                    } else {
                                        Intent(
                                            Settings.ACTION_MANAGE_WRITE_SETTINGS,
                                            ("package:" + ctx.packageName).toUri(),
                                        )
                                    }
                                    runCatching { ctx.startActivity(intent) }
                                },
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            ) { Text("Tethering USB (impostazioni)") }
                        }
                        OutlinedButton(
                            onClick = { showConnectionSettings = !showConnectionSettings },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        ) {
                            Text(if (showConnectionSettings) "Nascondi impostazioni" else "Impostazioni connessione")
                        }
                        if (showConnectionSettings) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "L'endpoint WS (/v1/link/ws) e le route HTTP (/v1/link/*) sono sullo " +
                                    "stesso gateway Link. La chiave qui è dedicata al Link, non il token dell'app.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = urlDraft, onValueChange = { urlDraft = it },
                                label = { Text("URL gateway Link") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = keyDraft, onValueChange = { keyDraft = it },
                                label = { Text("Chiave gateway Link") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                ),
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = targetDraft, onValueChange = { targetDraft = it },
                                label = { Text("Dispositivo target (vuoto = Device attaccato)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            urlSaved?.let {
                                Spacer(Modifier.height(6.dp))
                                Text(it, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    // keyDraft vuoto non cancella la chiave già salvata.
                                    if (keyDraft.isNotBlank()) {
                                        vm.saveKey(keyDraft)
                                        keyDraft = "" // la chiave non resta nel campo dopo il salvataggio
                                    }
                                    val urlOk = vm.saveUrl(urlDraft)
                                    val targetOk = vm.saveTargetDeviceId(targetDraft)
                                    urlSaved = if (targetOk && urlOk) "Salvato." else null
                                }) { Text("Salva") }
                                if (state.canDisconnect) {
                                    OutlinedButton(onClick = { vm.disconnect() }) { Text("Disconnetti") }
                                }
                            }
                        } else if (state.canDisconnect) {
                            OutlinedButton(
                                onClick = { vm.disconnect() },
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            ) { Text("Disconnetti") }
                        }
                    }
                }

                // ------------------------------------------ sessione --
                LinkSection("Sessione") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(10.dp).clip(CircleShape)
                                .background(sessionColor(state.session)),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(sessionLabel(state.session), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                when (state.session) {
                                    LinkSessionState.REVOKED ->
                                        "revocata: per ripartire serve una nuova sessione/pairing"
                                    LinkSessionState.ERROR ->
                                        "errore: riconnessione possibile solo su richiesta (pulsante Connetti)"
                                    LinkSessionState.IDLE -> "nessuna sessione verso il gateway Link"
                                    else -> state.sessionId
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    LinkInfoRow("Session id", state.sessionId.ifBlank { "—" })
                    LinkInfoRow("Conversation id", state.conversationId.ifBlank { "—" })
                    LinkInfoRow("Device id", state.deviceId)
                    LinkInfoRow("Target id", state.displayTarget)
                }

                // ----------------------------------- controllo remoto --
                RemoteAccessSection(state, vm)

                // ------------------------------------------ attacco --
                AttackSection(state, vm)

                // ---------------------------------------- dispositivo --
                LinkSection("Dispositivo") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        val status = state.status
                        if (status == null) {
                            Text(
                                "NOT VERIFIED — card dispositivo non ancora popolata: nessun " +
                                    "status arrivato dal gateway (riprova: pulsante aggiorna in alto).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            Text("Ultimo status grezzo ricevuto:", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                status.toString().take(2000),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        val caps = state.capabilities
                        Spacer(Modifier.height(8.dp))
                        Text(
                            caps?.toString()?.take(1000)
                                ?: "NOT VERIFIED — capacità non ancora ricevute dal gateway.",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (caps == null) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // --------------------------------------- approvazioni --
                LinkSection("Approvazioni") {
                    if (state.approvals.isEmpty()) {
                        Text(
                            "Nessuna approvazione in attesa.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    } else {
                        state.approvals.forEach { ap -> ApprovalRow(ap, vm) }
                    }
                }

                // ------------------------------------------ live view --
                LinkSection("Live View") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Usb, null, Modifier.size(22.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "NOT VERIFIED — implementazione prevista fase successiva",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                // ------------------------------------------- timeline --
                LinkSection("Timeline operazioni") {
                    if (state.timeline.isEmpty()) {
                        Text(
                            "Nessuna operazione in questa sessione.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    } else {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp).heightIn(max = 320.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            state.timeline.asReversed().forEach { ev ->
                                Row(Modifier.padding(vertical = 3.dp)) {
                                    Text(
                                        TIME_FMT.format(Date(ev.tsMs)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        ev.text,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (ev.kind == LinkTimelineKind.ERROR ||
                                            ev.kind == LinkTimelineKind.STOP
                                        ) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            // Emergency Stop SEMPRE visibile (fuori dallo scroll), anche con
            // sessione già revocata: il pulsante resta, l'azione è idempotente.
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Button(
                    onClick = { vm.emergencyStop() },
                    enabled = state.canEmergencyStop,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = Color.Black,
                    ),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("EMERGENCY STOP", style = MaterialTheme.typography.titleSmall) }
            }
        }
    }
}

// ------------------------------------------------------------- attacco --

/**
 * Modalità Attacco: UN solo consenso (scope e TTL mostrati nel dialogo), poi
 * zero dialoghi per op finché il profilo del gateway è attivo. Il conto alla
 * rovescia è calcolato sull'unica fonte di verità disponibile lato telefono
 * (expires_in_s assolutizzato alla risposta); la revoca vera la conferma il
 * gateway.
 *
 * Sotto il consenso c'è la modalità controller: una command bar (target + kind +
 * args) e la sottosezione "Risultati attacco", una card per run dalla più
 * recente. I dati delle card sono SOLO ciò che il gateway ha mandato: una run
 * fallita o interrotta si vede come tale, non sparisce.
 */
@Composable
private fun AttackSection(state: LinkUiState, vm: LinkViewModel) {
    LinkSection("Attacco") {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            // Configurabile SEMPRE, non solo a sessione attiva: si imposta di
            // giorno e lavora di notte.
            AutoGrantBlock(state, vm)

            if (state.consentRequired) {
                // 428: i rinnovi sono finiti. Nessun retry automatico finché
                // l'utente non concede di nuovo (è il pulsante qui sotto).
                Text(
                    "Serve un nuovo consenso: il gateway ha esaurito i rinnovi del profilo " +
                        "(428 approval_required). I grant automatici restano fermi finché non " +
                        "concedi di nuovo il profilo attacco.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(8.dp))
            }

            var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
            if (state.session != LinkSessionState.ACTIVE) {
                Text(
                    "Richiede una sessione Link attiva: il profilo pre-autorizzato " +
                        "vive solo dentro una sessione eseguibile.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val live = state.liveAttackProfiles(nowMs)
                if (live.isNotEmpty()) {
                    // ticker 1s SOLO mentre c'è un profilo attivo: nessun lavoro inutile
                    LaunchedEffect(live.size) {
                        while (true) {
                            delay(1000)
                            nowMs = System.currentTimeMillis()
                        }
                    }
                    live.forEach { p ->
                        val remainS = ((p.expiresAtMs - nowMs) / 1000).coerceAtLeast(0)
                        val renewalsLeft = p.renewalsRemaining()
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Profilo attivo: ${p.scopes.joinToString(", ")}",
                                    style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "TTL residuo %02d:%02d · ${p.id}".format(remainS / 60, remainS % 60),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                // Dato del gateway (list_profiles.renewals): il
                                // limite è lì, non una nostra invenzione.
                                Text(
                                    "rinnovi residui: " + (renewalsLeft?.toString()
                                        ?: "non dichiarati dal gateway"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (renewalsLeft == 0) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(
                                onClick = { vm.renewAttack(p.id) },
                                // Rinnovare oltre il limite è un 428 certo: il
                                // pulsante lo dice prima del tap.
                                enabled = remainS > 0 && (renewalsLeft == null || renewalsLeft > 0),
                            ) {
                                Text(if (renewalsLeft != null) "Rinnova ($renewalsLeft)" else "Rinnova")
                            }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = { vm.revokeAttack(p.id) },
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error),
                            ) { Text("Revoca") }
                        }
                    }
                } else {
                    Text(
                        "Un solo dialogo di conferma, poi ops eseguite senza approvazioni " +
                            "per ${LinkViewModel.ATTACK_TTL_S / 60} minuti (rinnovabile " +
                            "esplicitamente). Scope concessi: " +
                            "${LinkViewModel.ATTACK_SCOPES.joinToString(", ")}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    var confirm by remember { mutableStateOf(false) }
                    Button(onClick = { confirm = true }) { Text("Avvia sessione attacco") }
                    if (confirm) {
                        AlertDialog(
                            onDismissRequest = { confirm = false },
                            title = { Text("Profilo attacco") },
                            text = {
                                Column {
                                    Text("Concedi all'agente, per " +
                                        "${LinkViewModel.ATTACK_TTL_S / 60} minuti e SOLO " +
                                        "su questa sessione:")
                                    Spacer(Modifier.height(8.dp))
                                    LinkViewModel.ATTACK_SCOPES.forEach {
                                        Text("• $it", style = MaterialTheme.typography.bodyMedium)
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        "Nessun accesso a file e credenziali; revocabile " +
                                            "sempre da qui.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            confirmButton = {
                                Button(onClick = {
                                    confirm = false
                                    vm.startAttack()
                                }) { Text("Concedi") }
                            },
                            dismissButton = {
                                OutlinedButton(onClick = { confirm = false }) { Text("Annulla") }
                            },
                        )
                    }
                }
                AttackCommandBar(state, vm, canRun = state.canRunAttacks(nowMs))
            }
            // I risultati restano visibili anche a sessione chiusa: sono il
            // lavoro fatto, non lo stato della connessione.
            AttackResultsSection(state)
        }
    }
}

/**
 * Command bar dell'attacco: target, kind (chip), args del caso. Il pulsante è
 * abilitato solo con sessione ACTIVE e profilo live — è l'unica condizione in
 * cui il gateway eseguirebbe la run.
 */
@Composable
private fun AttackCommandBar(state: LinkUiState, vm: LinkViewModel, canRun: Boolean) {
    var target by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("scan_ports") }
    var ports by remember { mutableStateOf("") }
    var fmt by remember { mutableStateOf("") }

    Spacer(Modifier.height(14.dp))
    Text("Esegui un attacco", style = MaterialTheme.typography.bodyMedium)
    Text(
        "La run gira sul gateway: il telefono è solo controller. Più target " +
            "separati da virgola partono in parallelo (3 alla volta), uno per card.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AttackKind.entries.forEach { k ->
            WindowChip(k.label, kind == k.wire) { kind = k.wire }
        }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = target, onValueChange = { target = it },
        label = { Text(if (kind == "decode") "Valore da decodificare" else "Target") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    if (kind == "scan_ports") {
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = ports, onValueChange = { ports = it },
            label = { Text("Porte (vuoto = tutte, es. 22-80,443)") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (kind == "decode") {
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = fmt, onValueChange = { fmt = it },
            label = { Text("Formato (vuoto = auto; jwt, base64, hex, rot13)") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            onClick = {
                val targets = target.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                val args = when (kind) {
                    "scan_ports" -> mapOf("ports" to ports.ifBlank { "-" })
                    "decode" -> mapOf("fmt" to fmt.ifBlank { "auto" })
                    else -> emptyMap()
                }
                if (targets.size > 1) vm.launchAttacks(kind, targets, args)
                else targets.firstOrNull()?.let { vm.launchAttack(kind, it, args) }
            },
            // Solo con sessione eseguibile E profilo live: è la stessa regola
            // verificata nel ViewModel, non un ornamento.
            enabled = canRun && target.isNotBlank(),
        ) { Text("Esegui") }
        if (!canRun) {
            Text("richiede sessione attiva e profilo attacco concesso",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (state.runningRunIds.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        state.attackResults
            .filter { it.runId in state.runningRunIds }
            .forEach { run ->
                Text(
                    "in esecuzione… ${run.kind} ${run.target.ifBlank { "—" }} (${run.runId})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
    }
}

/**
 * Sottosezione risultati: una card per run, dalla più recente. Stato vuoto
 * onesto: niente run = lo diciamo, non mostriamo una tabella finta.
 */
@Composable
private fun AttackResultsSection(state: LinkUiState) {
    Spacer(Modifier.height(16.dp))
    Text("Risultati attacco", style = MaterialTheme.typography.bodyMedium)
    if (state.attackNotes.isNotEmpty()) {
        Column(Modifier.padding(top = 4.dp)) {
            state.attackNotes.asReversed().forEach { note ->
                Text(
                    "${TIME_FMT.format(Date(note.tsMs))} · ${note.text}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (state.attackResults.isEmpty()) {
        Text(
            "Nessuna run eseguita da questo telefono. Qui compaiono i risultati " +
                "delle run eseguite (ultimi $ATTACK_MAX_RUNS conservati su questo " +
                "dispositivo: non è un backup, è il lavoro della sessione).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        return
    }
    state.attackResults.asReversed().forEach { run -> AttackResultCard(run) }
}

@Composable
private fun AttackResultCard(run: LinkAttackResult) {
    var expanded by remember(run.runId) { mutableStateOf(false) }
    Surface(
        // Surface(onClick=…), non Modifier.clickable: il node deve restare
        // raggiungibile ai tap remoti degli agenti (vedi WindowChip).
        onClick = { expanded = !expanded },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(run.kind, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.width(8.dp))
                Spacer(Modifier.weight(1f))
                Text(
                    runBadge(run),
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        run.error != null || run.interrupted -> MaterialTheme.colorScheme.error
                        run.isRunning -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Text(
                buildString {
                    append(TIME_FMT.format(Date(run.startTs)))
                    append(" · ")
                    append(run.target.ifBlank { "—" })
                    append(" · ${run.lines.size} righe")
                    run.durationMs?.let { append(" · $it ms") }
                    append(" · run ${run.runId}")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            run.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp))
            }
            if (expanded) {
                if (run.lines.isEmpty()) {
                    Text(
                        "Nessuna riga restituita dal gateway.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                } else {
                    Column(
                        Modifier.padding(top = 6.dp).heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        run.lines.forEach { line ->
                            Text(attackLineText(run.kind, line),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface)
                        }
                        if (run.truncated) {
                            Text(
                                "elenco troncato a $ATTACK_MAX_LINES righe dal gateway",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun runBadge(run: LinkAttackResult): String = when {
    run.isRunning -> "in esecuzione…"
    run.interrupted -> "interrotta (stop locale)"
    run.error != null -> "errore"
    run.truncated -> "troncata"
    else -> "completata"
}

/**
 * Rendering per kind delle righe del gateway: porte aperte per lo scan,
 * status+header per la probe, testo per i decoder. Una riga che non ha la forma
 * attesa viene mostrata COME È (JSON compatto), non scartata né "interpretata".
 */
private fun attackLineText(kind: String, line: JsonElement): String {
    val o = line as? JsonObject ?: return line.toString().take(500)
    fun str(key: String): String? = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    fun num(key: String): String? = (o[key] as? JsonPrimitive)?.content
    return when (kind) {
        "scan_ports" -> {
            val port = num("port") ?: "?"
            val proto = num("proto") ?: "tcp"
            val state = num("state") ?: "?"
            val service = str("service")
            "$port/$proto $state" + (if (service.isNullOrEmpty()) "" else "  $service")
        }
        "http_probe" -> {
            val headers = (o["headers"] as? JsonObject)
                ?.entries?.joinToString(" · ") { "${it.key}: ${(it.value as? JsonPrimitive)?.content ?: it.value}" }
            "HTTP ${num("status") ?: "?"} ${str("url") ?: "—"}" +
                (if (headers.isNullOrEmpty()) "" else "  ·  $headers") +
                (num("bytes_read")?.let { "  ·  ${it} bytes" } ?: "")
        }
        "decode" -> "${str("fmt") ?: "fmt?"}: ${str("text") ?: o.toString().take(500)}"
        else -> o.toString().take(500)
    }
}

/** Kind come li chiama il gateway + etichetta corta per la UI. */
private enum class AttackKind(val wire: String, val label: String) {
    SCAN("scan_ports", "scan porte"),
    PROBE("http_probe", "http probe"),
    DECODE("decode", "decode"),
}

// ---------------------------------------------------- grant automatici --

/**
 * Grant automatici: sposta il consenso della modalità attacco da "tap a mano
 * quando serve" a "lo decide il telefono nelle fasce scelte". La logica è in
 * LinkAutoGrant (pura, testata); qui c'è solo l'interruttore, tre scorciatoie
 * e il ritocco d'orario. Revoca manuale = silenzio per 30 minuti (suppressUntil).
 */
@Composable
private fun AutoGrantBlock(state: LinkUiState, vm: LinkViewModel) {
    val cfg = state.autoGrant
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Grant automatici", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Nelle fasce orarie scelte il telefono concede e rinnova da sé il " +
                        "profilo attacco: notti di lavoro senza toccare nulla. " +
                        "Si disattiva qui o con EMERGENCY STOP.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.lastAutoGrantMs > 0L) {
                    val stamp = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                        .format(java.util.Date(state.lastAutoGrantMs))
                    Text("Ultimo grant automatico: $stamp",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Switch(checked = cfg.enabled,
                onCheckedChange = { vm.setAutoGrant(cfg.copy(enabled = it)) })
        }
        if (cfg.enabled) {
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WindowChip("Notturno 00–07", cfg.startHour == 0 && cfg.endHour == 7) {
                    vm.setAutoGrant(cfg.copy(startHour = 0, endHour = 7))
                }
                WindowChip("Sera 22–06", cfg.startHour == 22 && cfg.endHour == 6) {
                    vm.setAutoGrant(cfg.copy(startHour = 22, endHour = 6))
                }
                WindowChip("Sempre", cfg.endHour >= 24) {
                    vm.setAutoGrant(cfg.copy(endHour = 24))
                }
            }
            if (cfg.endHour < 24) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Stepper("Inizio ${"%02d".format(cfg.startHour)}",
                        onMinus = { vm.setAutoGrant(cfg.copy(startHour = (cfg.startHour + 23) % 24)) },
                        onPlus = { vm.setAutoGrant(cfg.copy(startHour = (cfg.startHour + 1) % 24)) })
                    Stepper("Fine ${"%02d".format(cfg.endHour)}",
                        onMinus = { vm.setAutoGrant(cfg.copy(endHour = ((cfg.endHour + 22) % 24) + 1)) },
                        onPlus = { vm.setAutoGrant(cfg.copy(endHour = (cfg.endHour % 24) + 1)) })
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun WindowChip(label: String, active: Boolean, onClick: () -> Unit) {
    // Surface(onClick=...) e non Modifier.clickable: con il modifier il node
    // clickable non finisce nell'albero di accessibilità e i tap remoti degli
    // agenti (selector) non lo raggiungono — verificato sul dispositivo.
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (active) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, if (active) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(label, Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun Stepper(label: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = onMinus) { Text("−") }
        Text(label, style = MaterialTheme.typography.labelMedium)
        OutlinedButton(onClick = onPlus) { Text("+") }
    }
}

// ---------------------------------------------------- controllo remoto --

/**
 * Patina e sblocco remoto: due capacità che Matteo ha chiesto identiche a
 * mcp-android. Tutto il gate vive sul telefono: overlay opt-in di sistema,
 * servizio di accessibilità opt-in, PIN in Keystore + interruttore esplicito.
 * Il PIN non viene mai rimesso nel campo dopo il salvataggio (solo inserzione).
 */
@Composable
private fun RemoteAccessSection(state: LinkUiState, vm: LinkViewModel) {
    val context = LocalContext.current
    LinkSection("Controllo remoto") {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                "Quando un agente usa il telefono da remoto, una patina celestina " +
                    "non toccabile appare a schermo (con pill Stop per fermarlo " +
                    "subito). Richiede l'accesso \"Disegna sopra altre app\".",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            val overlayOk = remember { mutableStateOf(false) }
            val a11yOk = remember { mutableStateOf(false) }
            // Riletti a ogni composizione della sezione: sono stati di sistema,
            // mai memorizzati localmente.
            LaunchedEffect(Unit) {
                overlayOk.value = Settings.canDrawOverlays(context)
                a11yOk.value = LinkKeyguardService.isEnabled(context)
            }
            val pickActivity = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult(),
            ) {
                overlayOk.value = Settings.canDrawOverlays(context)
                a11yOk.value = LinkKeyguardService.isEnabled(context)
            }
            LinkInfoRow(
                "Patina (disegna sopra altre app)",
                if (overlayOk.value) "consentita" else "NEGATA — necessaria per l'indicatore",
            )
            LinkInfoRow(
                "Servizio sblocco (accessibilità)",
                if (a11yOk.value) "attivo" else "NON attivo — richiesto per lo sblocco",
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    pickActivity.launch(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                            .setData("package:${context.packageName}".toUri()),
                    )
                }) { Text("Chiedi overlay") }
                OutlinedButton(onClick = {
                    pickActivity.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }) { Text("Apri Accessibilità") }
            }
            Spacer(Modifier.height(12.dp))
            var pinDraft by remember { mutableStateOf("") }
            OutlinedTextField(
                value = pinDraft, onValueChange = { pinDraft = it.take(16) },
                label = { Text("PIN del dispositivo (4-16 cifre)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = { vm.savePin(pinDraft); pinDraft = "" }) { Text("Salva PIN") }
                OutlinedButton(
                    onClick = { vm.clearPin() },
                    enabled = state.pinStored,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Rimuovi") }
                Spacer(Modifier.weight(1f))
                Switch(
                    checked = state.unlockAllowed,
                    onCheckedChange = { vm.setUnlockAllowed(it) },
                    enabled = state.pinStored,
                )
            }
            Text(
                "Sblocco remoto: ${if (state.unlockAllowed) "ABILITATO" else "disabilitato"}" +
                    " · PIN ${if (state.pinStored) "presente (cifrato, mai esportato)" else "assente"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = { vm.testUnlock() },
                enabled = state.pinStored && state.unlockAllowed,
            ) { Text("Prova sblocco adesso") }
        }
    }
}

// ------------------------------------------------------------- mattoncini --

@Composable
private fun LinkSection(title: String, content: @Composable () -> Unit) {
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
private fun LinkInfoRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 12.dp).weight(1f, fill = false),
        )
    }
}

@Composable
private fun ApprovalRow(ap: LinkApproval, vm: LinkViewModel) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
            .padding(14.dp),
    ) {
        Text(ap.op, style = MaterialTheme.typography.bodyLarge)
        Text(
            "id ${ap.id} · hash ${ap.argsHash.ifBlank { "—" }} · " +
                if (ap.expiresAtEpochSec != null) "scade ${TIME_FMT.format(Date(ap.expiresAtEpochSec.toLong() * 1000))}"
                else "senza scadenza dichiarata",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.approve(ap.id) }) { Text("Approve") }
            OutlinedButton(
                onClick = { vm.deny(ap.id) },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Deny") }
        }
    }
}

private fun sessionColor(state: LinkSessionState): Color = when (state) {
    LinkSessionState.ACTIVE -> Color(0xFF4CC38A)
    LinkSessionState.PAIRING -> Color(0xFFE0B341)
    LinkSessionState.REVOKED -> Color(0xFFFF8A80)
    LinkSessionState.ERROR -> Color(0xFFFF8A80)
    LinkSessionState.IDLE -> Color(0xFF6B6B70)
}

private fun sessionLabel(state: LinkSessionState): String = when (state) {
    LinkSessionState.IDLE -> "Idle"
    LinkSessionState.PAIRING -> "Pairing…"
    LinkSessionState.ACTIVE -> "Attiva"
    LinkSessionState.REVOKED -> "Revocata"
    LinkSessionState.ERROR -> "Errore"
}

private val TIME_FMT = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
