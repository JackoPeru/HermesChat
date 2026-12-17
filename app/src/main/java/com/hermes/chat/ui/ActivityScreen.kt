package com.hermes.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hermes.chat.ActivityCron
import com.hermes.chat.ActivityEngine
import com.hermes.chat.ActivityGenJob
import com.hermes.chat.ActivityRun
import com.hermes.chat.ChatViewModel
import com.hermes.chat.EngineMetrics
import com.hermes.chat.cronRows
import com.hermes.chat.engineSection
import com.hermes.chat.genJobRows
import com.hermes.chat.isoToMillis
import com.hermes.chat.relFuture
import com.hermes.chat.relPast
import com.hermes.chat.runRows
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Schermata "Attività": ciò che il gateway sta facendo ORA, dal feed globale
 * GET /api/activity (run vive, cron, gen-job del GPU manager, fase del motore).
 * È la risposta al limite che questa schermata aveva prima: l'app vedeva solo le
 * run avviate da sé, mentre quelle di altri client e dei cron erano invisibili.
 *
 * Onestà del feed (stessa regola del blocco engine-live in chat): ogni sezione è
 * best-effort. Se la fonte non c'è il gateway risponde [] + runs_code/crons_code/
 * gen_jobs_code/engine_code = "<sezione>_unavailable", e la sezione NON si disegna:
 * niente zeri, niente etichette inventate.
 *
 * Il polling (5 s) vive qui, dentro la composizione: quando la schermata non è più
 * in primo piano la composizione esce e il ciclo muore con lei.
 */
private const val ACTIVITY_POLL_MS = 5_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityScreen(vm: ChatViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val pal = chatPalette()
    val snapshot by vm.activitySnapshot.collectAsState()
    val feedError by vm.activityError.collectAsState()
    val ownRuns by vm.activity.collectAsState()
    // Cronometro condiviso: i "da quanto dura / tra quanto" si ricalcolano qui, il
    // payload porta solo epoch.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var stale by remember { mutableStateOf(false) }

    // "Polling solo mentre la schermata è in primo piano" vale davvero: il ciclo
    // gira solo col lifecycle RESUMED. Uscire dalla composizione (back) o mandare
    // l'app in background (home) lo ferma; al ritorno riparte con un giro subito.
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE -> resumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(resumed) {
        if (!resumed) return@LaunchedEffect
        while (true) {
            now = System.currentTimeMillis()
            // Un giro per volta: il ciclo muore con la composizione o alla pausa.
            stale = vm.refreshActivity() != null
            delay(ACTIVITY_POLL_MS)
        }
    }

    val runs = snapshot?.runRows().orEmpty()
    val crons = snapshot?.cronRows().orEmpty()
    val jobs = snapshot?.genJobRows().orEmpty()
    // Il blocco engine è lo STESSO `live` del /metrics: si legge con lo stesso
    // parser della telemetria chat (EngineMetrics), non riscritto qui.
    val engine = EngineMetrics.activityEngine(snapshot?.engineSection())
    // Le run seguite DALL'APP hanno uno stato locale più ricco (tool in corso,
    // tempo reale): restano visibili, ma solo se il feed non le ha già nome.
    val seen = runs.mapNotNull { it.session_id.takeIf { s -> s.isNotBlank() } }.toSet()
    val extras = ownRuns.filter { it.sid !in seen }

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
            Text("Attività", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (stale) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        }
        if (stale) {
            Text(
                feedError ?: "Il gateway non risponde al feed attività.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp),
        ) {
            if (runs.isNotEmpty() || extras.isNotEmpty()) {
                item { SectionTitle("Run in corso", "apri una riga per agganciarti al suo flusso") }
                itemsIndexed(
                    runs,
                    key = { i, r ->
                        // run_id → sessione+timestamp: chiavi STABILI tra un refresh e
                        // l'altro (l'indice posizionale ricreava le righe a ogni poll).
                        "srv_" + r.run_id.ifBlank {
                            if (r.session_id.isNotBlank() || r.created_at > 0.0)
                                "${r.session_id}@${r.created_at}"
                            else "i$i"
                        }
                    },
                ) { _, r ->
                    RunRow(
                        row = r,
                        now = now,
                        onOpen = {
                            if (r.session_id.isNotBlank()) {
                                // openSession fa l'aggancio reale: legge il dettaglio
                                // sessione e si attacca al run con replay (attach/riplay).
                                vm.openSession(r.session_id)
                                onBack()
                            }
                        },
                        onStop = { if (r.run_id.isNotBlank()) vm.stopRunById(r.run_id) },
                    )
                }
                items(extras, key = { "own_" + it.sid }) { r ->
                    OwnRunRow(r, now,
                        onOpen = { vm.openSession(r.sid); onBack() },
                        onStop = { r.runId?.let { vm.stopActivity(r.sid) } })
                }
            }
            if (engine != null) {
                item { EngineChip(engine) }
            }
            if (jobs.isNotEmpty()) {
                item { SectionTitle("Generazioni", "job media in coda o in corso sul GPU manager") }
                itemsIndexed(jobs, key = { i, j -> "gen_" + j.job_id.ifBlank { "k-${j.kind}-$i" } }) { _, j -> GenJobRow(j) }
            }
            if (crons.isNotEmpty()) {
                item { SectionTitle("Cronicità", "i cron dell'hub, col prossimo run in tempo relativo") }
                items(crons, key = { "cron_" + it.id }) { c -> CronRow(c, now) }
            }
            if (runs.isEmpty() && extras.isEmpty() && crons.isEmpty() && jobs.isEmpty() && engine == null) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(
                                if (snapshot == null) "In ascolto del gateway…" else "Nessuna attività in corso sul gateway.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                "Il feed legge run vive, cron, job di generazione e fase del " +
                                    "motore: una sezione la cui fonte non è disponibile non " +
                                    "compare affatto.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String, caption: String) {
    Column(Modifier.padding(horizontal = 4.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(caption, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Run dichiarata dal feed: stato + sessione. Il tap apre la chat e si aggancia al flusso. */
@Composable
private fun RunRow(row: ActivityRun, now: Long, onOpen: () -> Unit, onStop: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .clickable(enabled = row.session_id.isNotBlank(), onClick = onOpen),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(statusColor(row.status)))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    row.session_id.ifBlank { "senza sessione" },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    buildString {
                        append(row.status.ifBlank { "in esecuzione" })
                        if (row.updated_at > 0.0) { append(" · da "); append(fmtDur(now - (row.updated_at * 1000).toLong())) }
                        row.last_event?.takeIf { it.isNotBlank() }?.let { append(" · ultimo evento: $it") }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (row.run_id.isNotBlank()) {
                IconButton(onClick = onStop) {
                    Icon(Icons.Default.Stop, "Ferma", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/** Riga delle run che QUESTA app sta seguendo (stessa fonte della chat). */
@Composable
private fun OwnRunRow(r: com.hermes.chat.ActivityRow, now: Long, onOpen: () -> Unit, onStop: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable(onClick = onOpen),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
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
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (r.runId != null) {
                IconButton(onClick = onStop) {
                    Icon(Icons.Default.Stop, "Ferma", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/**
 * Chip sul motore: gli UNICI valori che il motore dichiara (fase, parallel, prefill
 * tok/s). Ogni campo compare solo se esiste: un `engine` vuoto non produce la sezione.
 */
@Composable
private fun EngineChip(engine: ActivityEngine) {
    val phase = when (engine.phase) {
        "prefill" -> "lettura del contesto"
        "generating" -> "in generazione"
        null -> null
        else -> engine.phase
    }
    val parts = buildList {
        phase?.let { add(it) }
        engine.parallel?.takeIf { it > 1 }?.let { add("parallel $it") }
        engine.running?.takeIf { it > 0 }?.let { add("$it richieste attive") }
        (engine.prefillTokS ?: 0.0).takeIf { it > 0.0 }?.let {
            add(String.format(Locale.US, "prefill %.0f tok/s", it))
        }
        (engine.tokS ?: 0.0).takeIf { it > 0.0 }?.let {
            add(String.format(Locale.US, "%.0f tok/s", it))
        }
        if ((engine.promptTotal ?: 0) > 0 && (engine.promptRead ?: 0) > 0) {
            add("${engine.promptRead}/${engine.promptTotal} letti")
        }
    }
    if (parts.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        parts.forEach { p ->
            Text(
                p,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

/** Gen-job del GPU manager: kind + progress bar reale (campo progress del job store). */
@Composable
private fun GenJobRow(job: ActivityGenJob) {
    val frac = animateFloatAsState(
        targetValue = ((job.progress ?: 0.0).coerceIn(0.0, 1.0)).toFloat(),
        animationSpec = tween(durationMillis = 600),
        label = "activityGenProgress",
    ).value
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (job.kind) {
                        "video" -> "Generazione video"
                        else -> "Generazione immagine"
                    },
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                )
                Text(
                    if (job.status == "running") "${(frac * 100).toInt()}%" else "in coda",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (job.preset.isNotBlank()) {
                Text(job.preset, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp))
            }
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier.fillMaxWidth().height(4.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
            ) {
                Box(
                    Modifier.fillMaxWidth(frac.coerceAtLeast(0.002f)).fillMaxHeight()
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            }
        }
    }
}

/** Cron dell'hub: nome, schedule, prossimo run in tempo relativo, ultimo esito. */
@Composable
private fun CronRow(cron: ActivityCron, now: Long) {
    val err = cron.last_status == "error" || cron.last_status == "failed"
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    cron.name.ifBlank { cron.id },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val label = when {
                    cron.running -> "in esecuzione"
                    cron.state == "paused" -> "in pausa"
                    err -> "ultimo esito: errore"
                    else -> "attivo"
                }
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (err || cron.running) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            if (err || cron.running) MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            val detail = buildString {
                cron.schedule?.takeIf { it.isNotBlank() }?.let { append(it) }
                relFuture(cron.next_run_at, now)?.let {
                    if (isNotEmpty()) append("  ·  ")
                    append("prossimo $it")
                }
                relPast(cron.last_run_at, now)?.let {
                    if (isNotEmpty()) append("  ·  ")
                    append("ultimo run $it")
                }
            }
            if (detail.isNotBlank()) {
                Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun statusColor(status: String) = when (status) {
    "failed", "error", "cancelled", "interrupted" -> MaterialTheme.colorScheme.error
    "queued", "waiting_for_approval", "stopping" -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.primary
}

/** ms → "12 s" / "3 min 05 s". */
private fun fmtDur(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s < 60) "$s s" else "${s / 60} min ${"%02d".format(s % 60)} s"
}
