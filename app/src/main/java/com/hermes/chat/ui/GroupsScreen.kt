package com.hermes.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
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
import com.hermes.chat.BotInfo
import com.hermes.chat.GatewayClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private data class GroupMember(
    val connectionId: String,
    val profile: String,
    val displayName: String,
    val handle: String,
)

private data class BotGroup(
    val name: String,
    val members: List<GroupMember>,
)

private fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.objects(key: String): List<JsonObject> =
    (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

private fun groupMemberJson(member: GroupMember): JsonObject = JsonObject(mapOf(
    "connection_id" to JsonPrimitive(member.connectionId),
    "profile" to JsonPrimitive(member.profile),
    "display_name" to JsonPrimitive(member.displayName),
    "handle" to JsonPrimitive(member.handle),
))

@Composable
fun GroupsScreen(client: GatewayClient?, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    var groups by remember { mutableStateOf<List<BotGroup>>(emptyList()) }
    var bots by remember { mutableStateOf<List<BotInfo>>(emptyList()) }
    var selectedGroup by remember { mutableStateOf<BotGroup?>(null) }
    var editorOpen by remember { mutableStateOf(false) }
    var groupName by rememberSaveable { mutableStateOf("") }
    var selectedProfiles by remember { mutableStateOf<Set<String>>(emptySet()) }
    var message by rememberSaveable { mutableStateOf("") }
    var turnResult by remember { mutableStateOf<JsonObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun loadGroups() {
        val c = client ?: return
        scope.launch {
            runCatching {
                val response = withContext(Dispatchers.IO) { c.parityGet("/v1/hub/bot-groups", root = true) }
                groups = response.objects("items").mapNotNull { row ->
                    val name = row.text("name") ?: return@mapNotNull null
                    val members = row.objects("members").mapNotNull { member ->
                        GroupMember(
                            connectionId = member.text("connection_id") ?: "primary",
                            profile = member.text("profile") ?: return@mapNotNull null,
                            displayName = member.text("display_name") ?: member.text("profile").orEmpty(),
                            handle = member.text("handle") ?: member.text("profile").orEmpty(),
                        )
                    }
                    BotGroup(name, members)
                }
            }.onFailure { error = it.message ?: "Gruppi non disponibili" }
        }
    }

    fun loadBots() {
        val c = client ?: return
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { c.hubBots() } }
                .onSuccess { bots = it.filter { bot -> !bot.hidden } }
                .onFailure { error = it.message ?: "Bot non disponibili" }
        }
    }

    LaunchedEffect(client) {
        loadGroups()
        loadBots()
    }

    fun openEditor() {
        groupName = ""
        selectedProfiles = bots.take(2).map { it.profile }.toSet()
        editorOpen = true
    }

    fun saveGroup() {
        val c = client ?: return
        val members = bots.filter { it.profile in selectedProfiles }.map { bot ->
            GroupMember("primary", bot.profile, bot.displayName, bot.displayName)
        }
        if (groupName.isBlank() || members.size < 2) {
            error = "Servono un nome e almeno 2 membri."
            return
        }
        val body = JsonObject(mapOf(
            "name" to JsonPrimitive(groupName.trim()),
            "members" to JsonArray(members.map { groupMemberJson(it) }),
        )).toString()
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { c.parityMutation("POST", "/v1/hub/bot-groups", body, root = true) }
            }.onSuccess {
                editorOpen = false
                loadGroups()
            }.onFailure { error = it.message ?: "Creazione gruppo fallita" }
        }
    }

    fun sendTurn() {
        val c = client ?: return
        val group = selectedGroup ?: return
        if (message.isBlank()) return
        val body = JsonObject(mapOf(
            "group_name" to JsonPrimitive(group.name),
            "members" to JsonArray(group.members.map { groupMemberJson(it) }),
            "user_message" to JsonPrimitive(message),
            "original_user_message" to JsonPrimitive(message),
            "max_rounds" to JsonPrimitive(3),
            "max_messages" to JsonPrimitive(10),
            "local_connection_id" to JsonPrimitive("primary"),
        )).toString()
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { c.parityMutation("POST", "/v1/hub/bots/group-turn", body, root = true) }
            }.onSuccess { turnResult = it }
                .onFailure { error = it.message ?: "Turno gruppo fallito" }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.IconButton(onClick = {
                if (selectedGroup != null) selectedGroup = null else onBack()
            }) {
                androidx.compose.material3.Icon(Icons.AutoMirrored.Filled.ArrowBack, "indietro")
            }
            Text(
                selectedGroup?.name ?: "Group chat",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            if (selectedGroup == null) {
                TextButton(onClick = { openEditor() }) { Text("Nuovo") }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        val group = selectedGroup
        if (group == null) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(groups, key = { it.name }) { item ->
                    Row(
                        Modifier.fillMaxWidth().clickable { selectedGroup = item; turnResult = null }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(item.name, style = MaterialTheme.typography.bodyLarge)
                            Text("${item.members.size} membri", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                Text("Membri: ${group.members.joinToString { it.handle }}", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it },
                    label = { Text("Messaggio per il gruppo") },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    maxLines = 5,
                )
                Row {
                    TextButton(onClick = { sendTurn() }) { Text("Invia gruppo") }
                    TextButton(onClick = {
                        val c = client ?: return@TextButton
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    c.parityMutation("DELETE", "/v1/hub/bot-groups/${group.name}", root = true)
                                }
                            }.onSuccess {
                                selectedGroup = null
                                loadGroups()
                            }.onFailure { error = it.message }
                        }
                    }) { Text("Elimina gruppo") }
                }
                turnResult?.let { result ->
                    Text("Esito: ${result.text("outcome").orEmpty()}", style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 12.dp))
                    result.objects("member_results").forEach { member ->
                        Text(
                            "@${member.text("handle").orEmpty()}: ${member.text("reply").orEmpty()}",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    result.objects("member_failures").forEach { failure ->
                        Text("Errore: ${failure.text("message").orEmpty()}",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    if (editorOpen) {
        AlertDialog(
            onDismissRequest = { editorOpen = false },
            title = { Text("Nuovo gruppo") },
            text = {
                Column(Modifier.height(420.dp).verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = groupName,
                        onValueChange = { groupName = it },
                        label = { Text("Nome gruppo") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Membri (minimo 2)", style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 12.dp))
                    bots.forEach { bot ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = bot.profile in selectedProfiles,
                                onCheckedChange = { checked ->
                                    selectedProfiles = if (checked) selectedProfiles + bot.profile else selectedProfiles - bot.profile
                                },
                            )
                            Text(bot.displayName, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { saveGroup() }) { Text("Crea") } },
            dismissButton = { TextButton(onClick = { editorOpen = false }) { Text("Annulla") } },
        )
    }
}
