package com.hermes.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hermes.chat.GatewayClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private data class CapRow(
    val id: String,
    val title: String,
    val subtitle: String,
    val enabled: Boolean,
)

private fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.objects(key: String): List<JsonObject> =
    (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

private fun JsonObject.bool(key: String, default: Boolean = false): Boolean =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: default

private fun jsonObject(vararg values: Pair<String, Any?>): JsonObject = JsonObject(
    values.mapNotNull { (key, value) ->
        when (value) {
            null -> null
            is JsonPrimitive -> key to value
            is JsonObject -> key to value
            is JsonArray -> key to value
            is Boolean -> key to JsonPrimitive(value)
            is Number -> key to JsonPrimitive(value)
            else -> key to JsonPrimitive(value.toString())
        }
    }.toMap(),
)

@Composable
fun CapabilitiesScreen(client: GatewayClient?, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(0) }
    var rows by remember { mutableStateOf<List<CapRow>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var dialogKind by remember { mutableStateOf<String?>(null) }
    var field1 by remember { mutableStateOf("") }
    var field2 by remember { mutableStateOf("") }
    var field3 by remember { mutableStateOf("") }
    var field4 by remember { mutableStateOf("") }

    fun openDialog(kind: String) {
        dialogKind = kind
        field1 = ""
        field2 = ""
        field3 = ""
        field4 = ""
    }

    fun load() {
        val c = client ?: return
        scope.launch {
            loading = true
            error = null
            runCatching {
                val response = withContext(Dispatchers.IO) {
                    when (tab) {
                        0 -> c.parityGet("/api/parity/skills")
                        1 -> c.parityGet("/v1/toolsets")
                        2 -> c.parityGet("/api/parity/plugins")
                        3 -> c.parityGet("/api/parity/mcp")
                        4 -> c.parityGet("/api/parity/providers")
                        else -> c.parityGet("/api/parity/env")
                    }
                }
                rows = when (tab) {
                    0 -> response.objects("data").mapNotNull { row ->
                        val name = row.text("name") ?: return@mapNotNull null
                        CapRow(name, name, row.text("description").orEmpty(), row.bool("enabled", true))
                    }
                    1 -> response.objects("data").mapNotNull { row ->
                        val name = row.text("name") ?: return@mapNotNull null
                        CapRow(name, row.text("label") ?: name, row.text("description").orEmpty(), row.bool("enabled"))
                    }
                    2 -> response.objects("data").mapNotNull { row ->
                        val name = row.text("key") ?: row.text("name") ?: return@mapNotNull null
                        CapRow(name, row.text("name") ?: name, row.text("description").orEmpty(), row.bool("enabled"))
                    }
                    3 -> response.objects("data").mapNotNull { row ->
                        val name = row.text("name") ?: return@mapNotNull null
                        val config = row["config"] as? JsonObject
                        CapRow(
                            name,
                            name,
                            config?.toString()?.take(140).orEmpty(),
                            config?.bool("enabled", true) ?: true,
                        )
                    }
                    4 -> response.objects("endpoints").mapNotNull { row ->
                        val id = row.text("id") ?: return@mapNotNull null
                        CapRow(
                            id,
                            row.text("name") ?: id,
                            "${row.text("base_url").orEmpty()} · ${row.text("model").orEmpty()}",
                            row.bool("is_current"),
                        )
                    }
                    else -> response.mapNotNull { (key, value) ->
                        val row = value as? JsonObject ?: return@mapNotNull null
                        CapRow(key, key, row.text("description").orEmpty(), row.bool("is_set"))
                    }
                }
            }.onFailure { error = it.message ?: "Capabilities non disponibili" }
            loading = false
        }
    }

    fun mutate(method: String, path: String, body: JsonObject = JsonObject(emptyMap())) {
        val c = client ?: return
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { c.parityMutation(method, path, body.toString()) }
            }.onSuccess { load() }.onFailure { error = it.message ?: "Operazione fallita" }
        }
    }

    fun toggle(row: CapRow) {
        when (tab) {
            0 -> mutate("PUT", "/api/parity/skills/toggle", jsonObject("name" to row.id, "enabled" to !row.enabled))
            1 -> mutate("PUT", "/api/parity/toolsets/${row.id}", jsonObject("enabled" to !row.enabled))
            2 -> mutate("POST", "/api/parity/plugins/${row.id}/${if (row.enabled) "disable" else "enable"}")
            3 -> mutate("POST", "/api/parity/mcp/${row.id}/enabled", jsonObject("enabled" to !row.enabled))
            4 -> mutate("POST", "/api/parity/providers/custom-endpoints/${row.id}/activate")
        }
    }

    fun deleteRow(row: CapRow) {
        when (tab) {
            3 -> mutate("DELETE", "/api/parity/mcp/${row.id}")
            4 -> mutate("DELETE", "/api/parity/providers/custom-endpoints/${row.id}")
            5 -> mutate("DELETE", "/api/parity/env", jsonObject("key" to row.id))
        }
    }

    fun submitDialog() {
        when (dialogKind) {
            "plugin" -> mutate("POST", "/api/parity/plugins/install", jsonObject(
                "identifier" to field1,
                "force" to false,
                "enable" to true,
            ))
            "mcp" -> mutate("POST", "/api/parity/mcp", jsonObject(
                "name" to field1,
                "url" to field2.ifBlank { null },
                "command" to field3.ifBlank { null },
            ))
            "provider" -> mutate("POST", "/api/parity/providers/custom-endpoints", jsonObject(
                "name" to field1,
                "base_url" to field2,
                "model" to field3,
                "api_key" to field4.ifBlank { null },
                "discover_models" to false,
                "make_default" to false,
            ))
            "env" -> mutate("PUT", "/api/parity/env", jsonObject("key" to field1, "value" to field2))
        }
        dialogKind = null
    }

    LaunchedEffect(client, tab) { load() }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.IconButton(onClick = onBack) {
                androidx.compose.material3.Icon(Icons.AutoMirrored.Filled.ArrowBack, "indietro")
            }
            Text("Capabilities", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("Skill", "Toolset", "Plugin", "MCP", "Provider", "Chiavi").forEachIndexed { index, label ->
                TextButton(onClick = { tab = index }) {
                    Text(label, color = if (tab == index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (tab == 2) TextButton(onClick = { openDialog("plugin") }) { Text("Installa plugin") }
            if (tab == 3) TextButton(onClick = { openDialog("mcp") }) { Text("Nuovo MCP") }
            if (tab == 4) TextButton(onClick = { openDialog("provider") }) { Text("Nuovo endpoint") }
            if (tab == 5) TextButton(onClick = { openDialog("env") }) { Text("Nuova chiave") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (loading) Text("Caricamento…", style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(rows, key = { it.id }) { row ->
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(row.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (row.subtitle.isNotBlank()) {
                                Text(row.subtitle, style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (tab != 5) {
                            TextButton(onClick = { toggle(row) }) {
                                Text(if (tab == 4) "Attiva" else if (row.enabled) "Disattiva" else "Attiva")
                            }
                        }
                        if (tab == 3) TextButton(onClick = { mutate("POST", "/api/parity/mcp/${row.id}/test") }) { Text("Test") }
                        if (tab in setOf(3, 4, 5)) {
                            TextButton(onClick = { deleteRow(row) }) { Text("Elimina") }
                        }
                    }
                }
            }
        }
    }

    dialogKind?.let { kind ->
        AlertDialog(
            onDismissRequest = { dialogKind = null },
            title = { Text(when (kind) {
                "plugin" -> "Installa plugin"
                "mcp" -> "Nuovo server MCP"
                "provider" -> "Nuovo provider"
                else -> "Nuova credenziale"
            }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val labels = when (kind) {
                        "plugin" -> listOf("Identifier")
                        "mcp" -> listOf("Nome", "URL", "Command opzionale")
                        "provider" -> listOf("Nome", "Base URL", "Modello", "API key opzionale")
                        else -> listOf("Chiave", "Valore")
                    }
                    val values = listOf(field1, field2, field3, field4)
                    labels.forEachIndexed { index, label ->
                        OutlinedTextField(
                            value = values[index],
                            onValueChange = {
                                when (index) {
                                    0 -> field1 = it
                                    1 -> field2 = it
                                    2 -> field3 = it
                                    else -> field4 = it
                                }
                            },
                            label = { Text(label) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { submitDialog() }) { Text("Salva") } },
            dismissButton = { TextButton(onClick = { dialogKind = null }) { Text("Annulla") } },
        )
    }
}
