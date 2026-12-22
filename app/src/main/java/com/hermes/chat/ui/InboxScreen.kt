package com.hermes.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hermes.chat.ChatViewModel
import com.hermes.chat.GatewayClient
import com.hermes.chat.JobRow
import com.hermes.chat.NoticeRow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Schermata "Inbox": i cron del bot attivo (GET /api/jobs) con stato, prossimo
 * run e azioni (esegui ora / pausa / riprendi), più lo storico dei risultati
 * hub (GET /v1/hub/notifications, anche già letti — la lettura è shared col
 * desktop). Tap su un risultato con sessione → apre la chat del bot giusto.
 * Route e shape verificate sul gateway v1.0.0 live (2026-12-09).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxScreen(client: GatewayClient?, vm: ChatViewModel, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val pal = chatPalette()
    val bot by vm.bot.collectAsState()
    val scope = rememberCoroutineScope()
    var jobs by remember { mutableStateOf<List<JobRow>>(emptyList()) }
    var notices by remember { mutableStateOf<List<NoticeRow>>(emptyList()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var editorOpen by remember { mutableStateOf(false) }
    var editorJob by remember { mutableStateOf<JobRow?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    val refresh = {
        scope.launch {
            val c = client ?: run {
                // Se non c'è client (token/vuoto) lo spinner non deve girare in eterno.
                if (jobs.isEmpty() && notices.isEmpty()) {
                    loading = false
                    error = "Nessun gateway configurato per questo bot."
                }
                return@launch
            }
            loading = true
            val jobsR = runCatching { c.listJobs(includeDisabled = true) }
            val noticesR = runCatching { c.hubNoticeHistory() }
            jobs = jobsR.getOrDefault(jobs)
            notices = noticesR.getOrDefault(notices)
            error = when {
                jobsR.isFailure && noticesR.isFailure -> "Inbox non raggiungibile: ${jobsR.exceptionOrNull()?.message}"
                jobsR.isFailure -> "Job non disponibili per questo bot."
                else -> null
            }
            loading = false
        }
    }
    LaunchedEffect(client) { refresh() }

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
            Text("Inbox", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { refresh() }) { Icon(Icons.Default.Refresh, "Aggiorna") }
        }
        error?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }

        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 12.dp, end = 12.dp, bottom = 24.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionHeader("Attività programmate", "cron del bot ${bot.ifBlank { "default" }}")
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = {
                        editorJob = null
                        editorOpen = true
                    }) { Text("Nuova routine") }
                }
            }
            if (loading && jobs.isEmpty()) {
                item { HintRow("Caricamento…") }
            } else if (jobs.isEmpty()) {
                item { HintRow("Nessun cron per questo bot.") }
            }
            items(jobs, key = { "job_" + it.id }) { job ->
                JobCard(
                    job = job,
                    busy = busy == job.id,
                    onEdit = {
                        editorJob = job
                        editorOpen = true
                    },
                    onAction = { action ->
                        val c = client ?: return@JobCard
                        scope.launch {
                            busy = job.id
                            val r = runCatching { c.jobAction(job.id, action) }
                            busy = null
                            if (r.isFailure) error = "Azione fallita (${job.name}): ${r.exceptionOrNull()?.message}"
                            runCatching { c.listJobs(includeDisabled = true) }.onSuccess { jobs = it }
                        }
                    },
                )
            }
            item { Spacer(Modifier.height(10.dp)) }
            item {
                SectionHeader("Risultati", "avvisi e report dei cron — il tap apre la sessione")
            }
            if (notices.isEmpty() && loading) {
                item { HintRow("Caricamento…") }
            }
            if (notices.isEmpty() && !loading) {
                item { HintRow("Nessun risultato. I job con recap hub pubblicano qui i loro avvisi.") }
            }
            itemsIndexed(notices, key = { i, n -> "not_" + n.id.ifBlank { "k$i" } }) { _, n ->
                val sid = n.payload?.session_id
                NoticeCard(
                    notice = n,
                    onClick = sid?.takeIf { it.isNotBlank() }?.let { s ->
                        {
                            vm.openSession(s, n.payload?.profile?.takeIf { it.isNotBlank() })
                            onBack()
                        }
                    },
                )
            }
        }
        if (editorOpen) {
            JobEditorDialog(
                job = editorJob,
                onSave = { data ->
                    val c = client ?: run {
                        error = "Nessun gateway configurato."
                        return@JobEditorDialog
                    }
                    scope.launch {
                        val current = editorJob
                        val result = runCatching {
                            if (current == null) {
                                c.createJob(
                                    name = data.name,
                                    schedule = data.schedule,
                                    prompt = data.prompt,
                                    deliver = data.deliver,
                                    skills = data.skills,
                                )
                            } else {
                                c.updateJob(
                                    id = current.id,
                                    name = data.name,
                                    schedule = data.schedule,
                                    prompt = data.prompt,
                                    deliver = data.deliver,
                                    skills = data.skills,
                                )
                            }
                        }
                        result.onSuccess {
                            editorOpen = false
                            refresh()
                        }.onFailure {
                            error = "Salvataggio routine fallito: ${it.message}"
                        }
                    }
                },
                onDelete = {
                    val current = editorJob ?: return@JobEditorDialog
                    val c = client ?: return@JobEditorDialog
                    scope.launch {
                        runCatching { c.deleteJob(current.id) }
                            .onSuccess {
                                editorOpen = false
                                refresh()
                            }
                            .onFailure { error = "Eliminazione routine fallita: ${it.message}" }
                    }
                },
                onDismiss = { editorOpen = false },
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String, caption: String) {
    Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(caption, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun HintRow(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp))
}

/** Chip di stato compatto: attivo/errore/in pausa. */
private fun jobStatus(j: JobRow): Pair<String, Boolean> {
    val err = j.last_status == "error" || j.failure_streak > 0
    val label = when {
        !j.enabled || j.state == "paused" -> "in pausa"
        err -> "errore" + if (j.failure_streak > 1) " x${j.failure_streak}" else ""
        else -> "attivo"
    }
    return Pair(label, err)
}

@Composable
private fun JobCard(job: JobRow, busy: Boolean, onEdit: () -> Unit, onAction: (String) -> Unit) {
    val (label, err) = jobStatus(job)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(job.name.ifBlank { job.id }, style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (err) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            if (err) MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
                            else MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            val sched = job.schedule_display ?: job.state
            val detail = buildString {
                if (!sched.isNullOrBlank()) append(sched)
                val next = fmtIso(job.next_run_at)
                if (next != null) { if (isNotEmpty()) append("  ·  "); append("prossimo: $next") }
            }
            if (detail.isNotBlank()) {
                Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp))
            }
            if (err && !job.last_error.isNullOrBlank()) {
                Text(job.last_error!!.take(200), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error, maxLines = 3,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!busy) {
                    TinyAction("Modifica", Icons.Default.Edit, onEdit)
                    TinyAction("Esegui ora", Icons.Default.PlayArrow) { onAction("run") }
                    if (job.enabled && job.state != "paused") {
                        TinyAction("Pausa", Icons.Default.Pause) { onAction("pause") }
                    } else if (!job.enabled || job.state == "paused") {
                        TinyAction("Riprendi", Icons.Default.PlayArrow) { onAction("resume") }
                    }
                } else {
                    Text("…", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun TinyAction(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(enabled = !label.startsWith("…"), onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(14.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun NoticeCard(notice: NoticeRow, onClick: (() -> Unit)?) {
    val sev = notice.severity?.lowercase()
    val dot = when (sev) {
        "error", "critical", "warning" -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot).padding(top = 5.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(notice.title ?: "Avviso", style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (notice.read != true && notice.read_at == null) {
                        Box(Modifier.size(7.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary))
                    }
                }
                val body = notice.body ?: notice.message ?: ""
                if (body.isNotBlank()) {
                    Text(body, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp))
                }
                notice.created_at?.let {
                    Text(relTime(it), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

/** Epoch seconds → "adesso / 12 min fa / 3 h fa / 09/12". */
private fun relTime(epochSeconds: Double): String {
    val delta = System.currentTimeMillis() / 1000.0 - epochSeconds
    return when {
        delta < 60 -> "adesso"
        delta < 3600 -> "${(delta / 60).toInt()} min fa"
        delta < 86400 -> "${(delta / 3600).toInt()} h fa"
        else -> SimpleDateFormat("dd/MM", Locale.ROOT).format(Date((epochSeconds * 1000).toLong()))
    }
}

/** ISO del gateway ("2026-12-09T04:00:00+01:00" e varianti) → "dd/MM HH:mm"; null se imprevedibile. */
private fun fmtIso(s: String?): String? {
    if (s.isNullOrBlank()) return null
    return try {
        // OffsetDateTime, non il troncamento a "yyyy-MM-ddTHH:mm": il troncamento
        // butta via l'offset e l'ora appare spostata di ore per i recap dei cron
        // (timestamp generati con offset != locale).
        val o = java.time.OffsetDateTime.parse(s)
        java.time.format.DateTimeFormatter.ofPattern("dd/MM HH:mm", Locale.ROOT).format(o)
    } catch (_: Exception) {
        try {
            // Formatto naive (senza offset): il locale lo tratta come ora locale.
            val t = java.time.LocalDateTime.parse(s)
            java.time.format.DateTimeFormatter.ofPattern("dd/MM HH:mm", Locale.ROOT).format(t)
        } catch (_: Exception) {
            null
        }
    }
}
