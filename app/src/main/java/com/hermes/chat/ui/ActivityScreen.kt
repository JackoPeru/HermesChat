package com.hermes.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hermes.chat.ChatViewModel
import kotlinx.coroutines.delay

/**
 * Schermata "Attività": le run in corso seguite DALL'APP (map LiveRun del
 * ChatViewModel, stessa fonte della chat). Mostra sessione, tempo, ultimo tool;
 * stop senza aprire la chat; tap per aprire la sessione.
 *
 * Limite dichiarato (onestà): l'API del gateway non espone una lista di run
 * attive globali (GET /v1/runs/{id} esiste solo per id noto), quindi le run
 * avviate da altri client o dai cron NON compaiono qui — per quelle c'è la
 * Inbox (risultati) e la lista chat.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityScreen(vm: ChatViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val pal = chatPalette()
    val rows by vm.activity.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }

    Column(Modifier.fillMaxSize().background(pal.drawer)) {
        Row(
            Modifier.fillMaxWidth()
                .padding(WindowInsets.systemBars.asPaddingValues())
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Indietro")
            }
            Spacer(Modifier.width(6.dp))
            Text("Attività", style = MaterialTheme.typography.titleLarge)
        }

        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 12.dp, end = 12.dp, bottom = 24.dp)) {
            if (rows.isEmpty()) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text("Nessuna run in corso da questa app.",
                                style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Le run avviate da altri client (desktop, CLI) o dai cron non sono " +
                                    "visibili qui: il gateway non espone una lista globale di run " +
                                    "attive. I loro risultati arrivano nella Inbox.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
            items(rows, key = { "act_" + it.sid }) { r ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        .clickable { vm.openSession(r.sid); onBack() },
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        // Pulsino vivo: la run è seguita dallo stream SSE dell'app.
                        Box(Modifier.size(9.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.title, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                buildString {
                                    append("in esecuzione · ")
                                    append(fmtDur(now - r.startedAt))
                                    r.tool?.let { append(" · ultimo tool: $it") }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp))
                        }
                        if (r.runId != null) {
                            IconButton(onClick = { vm.stopActivity(r.sid) }) {
                                Icon(Icons.Default.Stop, "Ferma",
                                    tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** ms → "12 s" / "3 min 05 s". */
private fun fmtDur(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s < 60) "$s s" else "${s / 60} min ${"%02d".format(s % 60)} s"
}
