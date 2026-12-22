package com.hermes.chat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hermes.chat.JobRow

data class JobEditorData(
    val name: String,
    val schedule: String,
    val prompt: String,
    val deliver: String,
    val skills: List<String>,
)

@Composable
fun JobEditorDialog(
    job: JobRow?,
    onSave: (JobEditorData) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(job) { mutableStateOf(job?.name.orEmpty()) }
    var schedule by remember(job) { mutableStateOf(job?.schedule_display.orEmpty()) }
    var prompt by remember(job) { mutableStateOf(job?.prompt.orEmpty()) }
    var deliver by remember(job) { mutableStateOf(job?.deliver?.ifBlank { "local" } ?: "local") }
    var skills by remember(job) { mutableStateOf(job?.skills?.joinToString(", ") .orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (job == null) "Nuova routine" else "Modifica routine") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Nome") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = schedule, onValueChange = { schedule = it }, label = { Text("Schedule (es. 0 9 * * *)") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = prompt, onValueChange = { prompt = it }, label = { Text("Prompt") }, modifier = Modifier.fillMaxWidth(), maxLines = 8)
                OutlinedTextField(value = deliver, onValueChange = { deliver = it }, label = { Text("Delivery") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = skills, onValueChange = { skills = it }, label = { Text("Skills (separate da virgola)") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(JobEditorData(
                    name = name.trim(),
                    schedule = schedule.trim(),
                    prompt = prompt,
                    deliver = deliver.trim().ifBlank { "local" },
                    skills = skills.split(',').map { it.trim() }.filter { it.isNotBlank() },
                ))
            }) { Text("Salva") }
        },
        dismissButton = {
            if (job != null) {
                TextButton(onClick = onDelete) { Text("Elimina") }
            } else {
                TextButton(onClick = onDismiss) { Text("Annulla") }
            }
        },
    )
}
