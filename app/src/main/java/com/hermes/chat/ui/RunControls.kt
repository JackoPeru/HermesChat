package com.hermes.chat.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hermes.chat.ApprovalRequest

private fun approvalLabel(choice: String): String = when (choice) {
    "once" -> "Una volta"
    "session" -> "Sessione"
    "always" -> "Sempre"
    "deny" -> "Nega"
    else -> choice
}

@Composable
fun RunApprovalCard(
    approval: ApprovalRequest?,
    onChoice: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (approval == null) return
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Approvazione richiesta", style = androidx.compose.material3.MaterialTheme.typography.titleSmall)
            val command = approval.command.ifBlank { approval.description }
            if (command.isNotBlank()) {
                Text(command, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
            }
            if (approval.description.isNotBlank() && approval.description != approval.command) {
                Text(approval.description, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                approval.choices.forEach { choice ->
                    Button(onClick = { onChoice(choice) }) {
                        Text(approvalLabel(choice))
                    }
                }
            }
        }
    }
}

@Composable
fun RunSendDialog(
    open: Boolean,
    steerEnabled: Boolean = true,
    onDismiss: () -> Unit,
    onSteer: () -> Unit,
    onQueue: () -> Unit,
) {
    if (!open) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Invia durante il run") },
        text = {
            Text(
                if (steerEnabled) "Scegli se inviare il prompt come steer o metterlo in coda."
                else "Con allegati il prompt viene messo in coda."
            )
        },
        confirmButton = {
            TextButton(onClick = onQueue) { Text("In coda") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text("Annulla") }
                TextButton(onClick = onSteer, enabled = steerEnabled) { Text("Steer") }
            }
        },
    )
}
