package com.hermes.chat

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.hermes.chat.ui.MainScaffold
import com.hermes.chat.ui.Wordmark
import com.hermes.chat.ui.rememberHermesTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val requestNotifPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { /* POST_NOTIFICATIONS opzionale per la notifica di run completato */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as HermesChatApp
        // Extra accettati solo da build debuggabili: il componente è exported e
        // un prompt qualsiasi lo userebbe per far eseguire tool a chi legge con
        // i tuoi strumenti. (I deep link hermeschat:// aprono solo UI: restano.)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            app.submitFirstMessage(intent.getStringExtra("first_message"))
        }
        handleDeepLink(app, intent)
        handleShare(app, intent)
        // Inbox hub (cron/bot → notifica): il worker copre l'app chiusa; il loop
        // in-app del ViewModel copre l'app aperta. Rispetta il toggle: una schedule
        // incondizionata riaccende (KEEP) un poll che l'utente aveva spento.
        lifecycleScope.launch {
            if (app.configStore.loadSettings().hubNotices) HubNotifier.schedule(this@MainActivity)
            else HubNotifier.cancel(this@MainActivity)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED &&
            // Chiedi una volta sola: dopo il diniego ripetuto il sistema risponde in
            // silenzio a ogni cold start, che diventa rumore senza beneficio.
            // (Le notifiche si riabilitano dal toggle in Impostazioni → richiesta lì.)
            !getSharedPreferences("boot", MODE_PRIVATE).getBoolean("notif_asked", false)
        ) {
            getSharedPreferences("boot", MODE_PRIVATE).edit().putBoolean("notif_asked", true).apply()
            requestNotifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        // Supporto test automatico: `am start --es base_url ... --es token ...`
        // precompila la connessione SOLO se mai configurata (setup zero-click per adb).
        lifecycleScope.launch {
            app.configStore.prefillIfEmpty(
                intent.getStringExtra("base_url"),
                intent.getStringExtra("token"),
            )
            app.refreshRuntime()
            // Push FCM opaco: registrazione device + upload token, una volta che la
            // config è sicura caricata. Solo se gli avvisi hub sono attivi (stesso
            // toggle del poll inbox). Idempotente: register risponde 409 se esiste.
            runCatching {
                val cfg = app.configStore.load()
                if (cfg.configured && app.configStore.loadSettings().hubNotices) {
                    PushRegistrar.ensureRegistered(this@MainActivity, cfg)
                }
            }
        }
        setContent {
            val settings by app.settings.collectAsState()
            rememberHermesTheme(fontScale = settings.fontScale) {
                Root(app)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val app = application as HermesChatApp
        // Extra accettati solo da build debuggabili: il componente è exported e
        // un prompt qualsiasi lo userebbe per far eseguire tool a chi legge con
        // i tuoi strumenti. (I deep link hermeschat:// aprono solo UI: restano.)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            app.submitFirstMessage(intent.getStringExtra("first_message"))
        }
        handleDeepLink(app, intent)
        handleShare(app, intent)
    }

    private fun handleShare(app: HermesChatApp, intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        @Suppress("DEPRECATION")
        val stream = intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
        if (text.isNullOrBlank() && stream == null) return
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val attachment = stream?.let { readChatAttachment(this@MainActivity, it) }
            if (text.isNullOrBlank() && attachment == null) return@launch
            app.submitShare(SharedContent(text = text, attachment = attachment))
        }
    }

    private fun handleDeepLink(app: HermesChatApp, intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "hermeschat") return
        // Forma normalizzata capita dalla UI: "new" oppure "session/<id>".
        // (data.host + data.path dariva "newnull" per hermeschat://new: path è null.)
        when (data.host) {
            "new" -> app.submitDeepLink("new")
            "assistant" -> {
                // Tap di una notifica di attività del bot: apre il thread
                // Assistente (l'id si risolve all'apertura via /v1/hub/bot_chat).
                // ?s= porta la sessione del run come fallback se la discovery
                // non è viva; ?p= seleziona prima il bot giusto.
                val s = data.getQueryParameter("s").orEmpty()
                val p = data.getQueryParameter("p").orEmpty()
                app.submitDeepLink(
                    if (s.isNotBlank()) "assistant/$s${if (p.isNotBlank()) "@$p" else ""}" else "assistant",
                )
            }
            "session" -> data.pathSegments.firstOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let {
                    // ?p=<profile>: la notifica di un cron di un altro bot apre la
                    // chat di QUEL bot (il VM seleziona il runtime prima di leggere).
                    val prof = data.getQueryParameter("p").orEmpty()
                    app.submitDeepLink(if (prof.isNotBlank()) "session/$it@$prof" else "session/$it")
                }
        }
    }
}


@Composable
private fun Root(app: HermesChatApp) {
    val runtime by app.runtime.collectAsState()
    if (runtime == null) {
        SetupScreen(app)
    } else {
        MainScaffold(app)
    }
}

@Composable
fun SetupScreen(app: HermesChatApp) {
    // "Disconnetti" non deve far perdere l'host configurato: il campo si apre
    // con l'URL già salvato, non con il default.
    var base by remember { mutableStateOf(DEFAULT_BASE_URL) }
    LaunchedEffect(Unit) {
        runCatching { app.configStore.load() }.getOrNull()?.let { cfg ->
            if (cfg.baseUrl.isNotBlank()) base = cfg.baseUrl
        }
    }
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Box(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 460.dp)) {
            Spacer(Modifier.height(48.dp))
            Wordmark(Modifier.size(64.dp), color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(16.dp))
            Text("HermesChat", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "Collegati al tuo gateway Hermes. Base URL: il nome Tailscale del server " +
                    "(es. http://hermes.tail85940c.ts.net:8642) e la chiave API (Bearer).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            OutlinedTextField(
                value = base, onValueChange = { base = it },
                label = { Text("Base URL gateway") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = token, onValueChange = { token = it },
                label = { Text("Chiave API (Bearer)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Button(
                enabled = !busy && token.isNotBlank(),
                onClick = {
                    busy = true; status = null
                    scope.launch {
                        status = try {
                            val normBase = if (base.trim().endsWith("/")) base.trim() else base.trim() + "/"
                            val client = GatewayClient(AppConfig(normBase, token.trim()))
                            if (!client.health()) {
                                "Gateway non raggiungibile: controlla URL e Tailscale."
                            } else {
                                // Una riga basta a validare il token: maxTotal=1 non
                                // segue i cursori (listSessions paginerebbe fino a 500).
                                // fold, non onFailure+getOrNull: il messaggio costruito
                                // nella onFailure veniva SCARTATO e l'utente non vedeva nulla.
                                runCatching { client.listSessions(limit = 1, maxTotal = 1) }
                                    .fold(onSuccess = { "OK" }, onFailure = { e -> "Connessione OK ma token rifiutato: ${errorText(e)}" })
                            }
                        } catch (e: IllegalArgumentException) {
                            e.message ?: "URL non valido"
                        } catch (e: Exception) {
                            errorText(e)
                        }
                        if (status == "OK") {
                            // saveConfig rilancia IllegalArgumentException su URL malformato:
                            // anche qui, fuori dal try sopra,would far morire il processo.
                            try {
                                app.saveConfig(base, token) // salva e passa alla chat
                            } catch (e: IllegalArgumentException) {
                                status = e.message ?: "Salvataggio configurazione fallito."
                            }
                        }
                        busy = false
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (busy) "Verifica in corso..." else "Connetti e verifica") }
            status?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, color = if (it == "OK") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = { scope.launch {
                // saveConfig ri-throwa l'IllegalArgumentException di ConfigStore su
                // URL malformato: senza catch la coroutine di rememberCoroutineScope
                // non ha un handler e il processo muore.
                runCatching { app.saveConfig(base, token) }
                    .onFailure { e -> status = e.message ?: "salvataggio fallito" }
            } }, modifier = Modifier.fillMaxWidth()) {
                Text("Salva senza verificare")
            }
        }
    }
}
