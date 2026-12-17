package com.hermes.chat.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hermes.chat.ProjectDto
import com.hermes.chat.ProjectFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Progetti del gateway (HERMES_HUB_WORKSPACES_V1).
 *
 * Un progetto è un titolo + istruzioni + colore + file di contesto: il gateway
 * inietta istruzioni e file testuali nel turno di ogni chat che gli appartiene.
 * L'app non inventa nulla: i campi sono quelli del contratto
 * (`{title, instructions, color?}`), il colore è facoltativo.
 */

/** Stessa regola del gateway (title ≤200): non mandare una richiesta che fallirebbe. */
private const val MAX_TITLE = 200
private const val MAX_INSTRUCTIONS = 20_000

/** Limite del gateway sui file di progetto (_MAX_FILE_BYTES). */
private const val MAX_FILE_BYTES = 10L * 1024 * 1024

/**
 * Tipi accettati dal picker: gli stessi per cui il gateway conserva il testo come
 * contesto. Un PDF o un'immagine non avrebbero senso come "file di progetto" qui.
 */
private val PROJECT_MIME = arrayOf(
    "text/markdown", "text/plain", "text/csv", "application/json",
)

private val PROJECT_COLORS = listOf(
    "#e05d5d", "#e08a3c", "#d7b13c", "#4c9a57", "#3f8f9c", "#4a72c4", "#8a5cc4",
)

@Composable
fun ProjectEditorDialog(
    existing: ProjectDto?,
    onDismiss: () -> Unit,
    onSubmit: (title: String, instructions: String, color: String?) -> Unit,
) {
    var title by remember { mutableStateOf(existing?.title ?: "") }
    var instructions by remember { mutableStateOf(existing?.instructions ?: "") }
    var color by remember { mutableStateOf<String?>(existing?.color?.takeIf { it.isNotBlank() }) }

    HermesDialog(
        onDismiss = onDismiss,
        title = if (existing == null) "Nuovo progetto" else "Modifica progetto",
        confirmLabel = if (existing == null) "Crea" else "Salva",
        onConfirm = {
            if (title.isNotBlank()) {
                onSubmit(title.trim().take(MAX_TITLE), instructions.trim(), color)
            }
        },
        content = {
            Column(
                Modifier.fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(MAX_TITLE) },
                    singleLine = true,
                    label = { Text("Titolo") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = instructions,
                    onValueChange = { instructions = it.take(MAX_INSTRUCTIONS) },
                    minLines = 3,
                    maxLines = 8,
                    label = { Text("Istruzioni del progetto") },
                    supportingText = {
                        Text(
                            "Il gateway le aggiunge a ogni messaggio delle chat di questo progetto.",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Text("Colore", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    // Nessun colore è un'opzione, non un difetto: il primo disco è "nessuno".
                    ColorDot(null, selected = color == null, onClick = { color = null })
                    PROJECT_COLORS.forEach { c ->
                        ColorDot(c, selected = color == c, onClick = { color = c })
                    }
                }
            }
        },
    )
}

@Composable
private fun ColorDot(hex: String?, selected: Boolean, onClick: () -> Unit) {
    val shape = CircleShape
    Box(
        Modifier.size(26.dp)
            .clip(shape)
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                else MaterialTheme.colorScheme.surfaceContainerHigh,
            )
            .clickable(onClick = onClick)
            .padding(5.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (hex == null) {
            Text("–", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Box(
                Modifier.size(16.dp)
                    .clip(shape)
                    .background(parseHex(hex)),
            )
        }
    }
}

/** #rrggbb → colore; un colore sconosciuto non fa esplodere la UI. */
internal fun parseHex(hex: String) =
    androidx.compose.ui.graphics.Color(
        try {
            android.graphics.Color.parseColor(hex)
        } catch (_: Exception) {
            android.graphics.Color.parseColor("#888888")
        },
    )

/**
 * File di progetto: upload da SAF (solo testo), elenco, eliminazione.
 * Il corpo viaggia come `data_url` base64 — è ciò che il gateway si aspetta, e la
 * stessa codifica già usata per gli allegati della chat.
 */
@Composable
fun ProjectFilesDialog(
    project: ProjectDto,
    onDismiss: () -> Unit,
    onUpload: (filename: String, mime: String, bytes: ByteArray) -> Unit,
    onDeleteFile: (String) -> Unit,
) {
    val ctx = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Uri?>(null) }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) pending = uri
    }

    // Lettura del contenuto e codifica base64: IO, fuori dalla composizione.
    LaunchedEffect(pending) {
        val uri = pending ?: return@LaunchedEffect
        pending = null
        busy = true
        error = null
        val bytes = withContext(Dispatchers.IO) { readAllBytes(ctx, uri) }
        busy = false
        when {
            bytes == null -> error = "Non riesco a leggere il file scelto."
            bytes.size > MAX_FILE_BYTES -> error = "File troppo grande: il gateway accetta fino a 10 MB."
            else -> onUpload(displayName(ctx, uri) ?: "progetto.txt", mimeFor(displayName(ctx, uri) ?: ""), bytes)
        }
    }

    HermesDialog(
        onDismiss = onDismiss,
        title = "File di ${project.title}",
        confirmLabel = "Fine",
        onConfirm = onDismiss,
        content = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "Markdown, testo, CSV o JSON: il loro contenuto viene aggiunto " +
                        "al contesto delle chat di questo progetto.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                if (project.files.isEmpty()) {
                    Text("Nessun file.", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    project.files.forEach { f ->
                        FileRow(f, onDelete = { onDeleteFile(f.id) })
                    }
                }
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButtonRow(
                        label = if (busy) "Caricamento…" else "Carica file",
                        icon = Icons.Default.UploadFile,
                        enabled = !busy,
                        onClick = { picker.launch(PROJECT_MIME) },
                    )
                    if (busy) {
                        Spacer(Modifier.width(10.dp))
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    }
                }
            }
        },
    )
}

@Composable
private fun FileRow(file: ProjectFile, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Description, null, Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(file.name, style = MaterialTheme.typography.bodyMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                buildString {
                    append(fmtBytes(file.size))
                    // dice se il gateway ha davvero tenuto il testo come contesto
                    append(if (file.has_text) " · in contesto" else " · solo allegato")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Default.Delete, "Elimina", tint = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun TextButtonRow(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
                          enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

private fun fmtBytes(n: Long): String = when {
    n >= 1_048_576 -> String.format(Locale.US, "%.1f MB", n / 1_048_576.0)
    n >= 1024 -> String.format(Locale.US, "%.0f kB", n / 1024.0)
    else -> "$n B"
}

/** Nome reale del documento scelto (SAF), non l'URI opaco. */
private fun displayName(ctx: android.content.Context, uri: Uri): String? {
    return try {
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c ->
                if (c.moveToFirst() && c.columnCount > 0) c.getString(0) else null
            } ?: uri.lastPathSegment
    } catch (_: Exception) {
        uri.lastPathSegment
    }
}

/**
 * MIME da nome file. Il picker ha già filtrato per questi tipi: qui si mappings
 * solo per mandare al gateway il mime vero del file, non un fallback generico.
 */
private fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
    "md", "markdown" -> "text/markdown"
    "csv" -> "text/csv"
    "json" -> "application/json"
    else -> "text/plain"
}

private suspend fun readAllBytes(ctx: android.content.Context, uri: Uri): ByteArray? =
    try {
        // LETTURA LIMITATA: readBytes() su un file da 200 MB porta il processo
        // fuori heap prima ancora del controllo dimensione (che è solo base64).
        // Ci fermiamo poco sopra il limite del gateway; il check a monte segnala.
        ctx.contentResolver.openInputStream(uri)?.use { ins ->
            val out = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            var total = 0L
            while (total <= MAX_FILE_BYTES) {
                val n = ins.read(chunk)
                if (n < 0) break
                out.write(chunk, 0, n)
                total += n
            }
            out.toByteArray()
        }
    } catch (_: Exception) {
        null
    }
