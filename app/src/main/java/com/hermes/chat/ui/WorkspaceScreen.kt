package com.hermes.chat.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hermes.chat.GatewayClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

private data class WorkspaceFile(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long,
)

private data class WorkspaceArtifact(
    val title: String,
    val mediaUrl: String,
    val mime: String,
    val size: Long,
)

private fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.objects(key: String): List<JsonObject> =
    (this[key] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
fun WorkspaceScreen(client: GatewayClient?, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var currentPath by rememberSaveable { mutableStateOf("") }
    var files by remember { mutableStateOf<List<WorkspaceFile>>(emptyList()) }
    var previewText by remember { mutableStateOf<String?>(null) }
    var previewImage by remember { mutableStateOf<String?>(null) }
    var editorPath by remember { mutableStateOf<String?>(null) }
    var editorText by remember { mutableStateOf("") }
    var artifacts by remember { mutableStateOf<List<WorkspaceArtifact>>(emptyList()) }
    var artifactQuery by rememberSaveable { mutableStateOf("") }
    var command by rememberSaveable { mutableStateOf("") }
    var terminalOutput by remember { mutableStateOf<String?>(null) }

    fun loadFiles(path: String? = null) {
        val c = client ?: return
        scope.launch {
            loading = true
            error = null
            runCatching {
                val response = withContext(Dispatchers.IO) {
                    c.parityGet("/api/files", if (path == null) emptyMap() else mapOf("path" to path))
                }
                currentPath = response.text("path").orEmpty()
                files = response.objects("entries").mapNotNull { row ->
                    val name = row.text("name") ?: return@mapNotNull null
                    WorkspaceFile(
                        name = name,
                        path = row.text("path") ?: return@mapNotNull null,
                        isDir = row["is_dir"]?.toString()?.toBoolean() == true,
                        size = (row["size"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L,
                    )
                }
            }.onSuccess {
                previewText = null
                previewImage = null
                editorPath = null
            }.onFailure { error = it.message ?: "File browser non disponibile" }
            loading = false
        }
    }

    fun openFile(path: String) {
        val c = client ?: return
        scope.launch {
            error = null
            runCatching {
                val response = withContext(Dispatchers.IO) { c.parityGet("/api/files/read", mapOf("path" to path)) }
                previewText = response.text("text")
                previewImage = response.text("data_url")
                editorPath = if (previewText != null) path else null
                editorText = previewText.orEmpty()
            }.onFailure { error = it.message ?: "Lettura file fallita" }
        }
    }

    fun loadArtifacts() {
        val c = client ?: return
        scope.launch {
            loading = true
            error = null
            runCatching {
                val result = mutableListOf<WorkspaceArtifact>()
                for (kind in listOf("image", "video", "news")) {
                    val response = withContext(Dispatchers.IO) { c.parityGet("/v1/$kind/library", root = true) }
                    response.objects("items").forEach { row ->
                        val url = row.text("media_url") ?: row.text("url") ?: return@forEach
                        result += WorkspaceArtifact(
                            title = row.text("title") ?: row.text("filename") ?: url,
                            mediaUrl = url,
                            mime = row.text("mime_type").orEmpty(),
                            size = (row["size_bytes"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L,
                        )
                    }
                }
                artifacts = result.distinctBy { it.mediaUrl }.sortedByDescending { it.title }
            }.onFailure { error = it.message ?: "Artifact gallery non disponibile" }
            loading = false
        }
    }

    LaunchedEffect(client, tab) {
        when (tab) {
            0 -> loadFiles()
            1 -> loadArtifacts()
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "indietro") }
            Text("Workspace", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = {
                when (tab) {
                    0 -> loadFiles(currentPath.ifBlank { null })
                    1 -> loadArtifacts()
                }
            }) { Icon(Icons.Default.Refresh, "aggiorna") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("File", "Artifacts", "Terminal").forEachIndexed { index, label ->
                TextButton(onClick = { tab = index }) {
                    Text(label, color = if (tab == index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (loading) Text("Caricamento…", style = MaterialTheme.typography.bodySmall)
        when (tab) {
            0 -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(currentPath.ifBlank { "Home" }, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (currentPath.isNotBlank()) {
                        TextButton(onClick = { loadFiles(File(currentPath).parent) }) { Text("Su") }
                    }
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(files, key = { it.path }) { file ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                if (file.isDir) loadFiles(file.path) else openFile(file.path)
                            }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (file.isDir) Icons.Default.Folder else Icons.Default.Description,
                                null,
                                Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(file.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (!file.isDir) Text(formatSize(file.size), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                previewText?.let { text ->
                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                        OutlinedTextField(
                            value = editorText,
                            onValueChange = { editorText = it },
                            modifier = Modifier.fillMaxWidth().height(220.dp),
                            label = { Text("Editor file") },
                            maxLines = 12,
                        )
                        Row {
                            TextButton(onClick = {
                                val c = client ?: return@TextButton
                                val path = editorPath ?: return@TextButton
                                scope.launch {
                                    runCatching {
                                        val body = JsonObject(mapOf(
                                            "path" to kotlinx.serialization.json.JsonPrimitive(path),
                                            "content" to kotlinx.serialization.json.JsonPrimitive(editorText),
                                        )).toString()
                                        withContext(Dispatchers.IO) { c.parityMutation("POST", "/api/files/write", body) }
                                    }.onSuccess { loadFiles(currentPath) }
                                        .onFailure { error = it.message }
                                }
                            }) { Text("Salva") }
                            TextButton(onClick = {
                                val c = client ?: return@TextButton
                                val path = editorPath ?: return@TextButton
                                scope.launch {
                                    runCatching {
                                        val body = JsonObject(mapOf("path" to kotlinx.serialization.json.JsonPrimitive(path))).toString()
                                        withContext(Dispatchers.IO) { c.parityMutation("DELETE", "/api/files", body) }
                                    }.onSuccess {
                                        editorPath = null
                                        previewText = null
                                        loadFiles(currentPath)
                                    }.onFailure { error = it.message }
                                }
                            }) { Text("Elimina") }
                        }
                        Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 20, overflow = TextOverflow.Ellipsis)
                    }
                }
                previewImage?.let { image ->
                    coil.compose.AsyncImage(
                        model = attachmentImageModel(image),
                        contentDescription = "Anteprima file",
                        modifier = Modifier.fillMaxWidth().height(240.dp),
                    )
                }
            }
            1 -> {
                OutlinedTextField(
                    value = artifactQuery,
                    onValueChange = { artifactQuery = it },
                    label = { Text("Cerca artifact") },
                    modifier = Modifier.fillMaxWidth(),
                )
                val filtered = artifacts.filter {
                    artifactQuery.isBlank() || it.title.contains(artifactQuery, true) || it.mediaUrl.contains(artifactQuery, true)
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(filtered, key = { it.mediaUrl }) { artifact ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                val c = client ?: return@clickable
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(c.mediaUrlWithToken(artifact.mediaUrl))))
                                }
                            }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.Description, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(artifact.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("${artifact.mime.ifBlank { "file" }} · ${formatSize(artifact.size)}",
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
            2 -> {
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = command,
                        onValueChange = { command = it },
                        label = { Text("Comando shell") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(onClick = {
                        val c = client ?: return@TextButton
                        if (command.isBlank()) return@TextButton
                        scope.launch {
                            terminalOutput = "Esecuzione…"
                            runCatching {
                                val body = JsonObject(mapOf(
                                    "command" to kotlinx.serialization.json.JsonPrimitive(command),
                                    "cwd" to kotlinx.serialization.json.JsonPrimitive(currentPath),
                                )).toString()
                                withContext(Dispatchers.IO) { c.parityMutation("POST", "/api/terminal/exec", body) }
                            }.onSuccess { response ->
                                val out = response.text("stdout").orEmpty()
                                val err = response.text("stderr").orEmpty()
                                val code = (response["code"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                terminalOutput = "exit=$code\n$out${if (err.isNotBlank()) "\n$err" else ""}"
                            }.onFailure { terminalOutput = it.message }
                        }
                    }) { Text("Esegui") }
                    terminalOutput?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
                    }
                }
            }
        }
    }
}
