package com.hermes.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.hermes.chat.Blk
import com.hermes.chat.GatewayClient
import com.hermes.chat.SpanStyle as S
import com.hermes.chat.SourceRef
import com.hermes.chat.UiMsg
import com.hermes.chat.parseMarkdown

val LocalGatewayClient = staticCompositionLocalOf<GatewayClient?> { null }

private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "avif", "heic")
private val VIDEO_EXT = setOf("mp4", "m4v", "webm", "mkv", "mov")

/**
 * Degli allegati l'app non vede mai file su disco: restano data URL base64 (ImagePickerCodec
 * li comprime in memoria). Coil conosce http/file/content/resource e il proxy dei media ma NON
 * lo schema `data:`: passato così com'è disegna il canvas vuoto dell'immagine senza errore.
 * Si decodifica qui: Coil accetta ByteArray come modello di prima classe.
 */
fun attachmentImageModel(url: String): Any {
    if (!url.startsWith("data:")) return url
    val comma = url.indexOf(',')
    if (comma < 0) return url
    return try {
        android.util.Base64.decode(url.substring(comma + 1), android.util.Base64.DEFAULT)
    } catch (t: Throwable) {
        // base64 marcio: si lascia provare Coil invece di fingersi che non c'è immagine.
        url
    }
}

@Composable
fun MessageView(msg: UiMsg, ttsActive: String? = null, onSpeak: (UiMsg) -> Unit = {}, onMenu: (UiMsg) -> Unit = {}, onImage: (String) -> Unit = {}, onFollowup: (String) -> Unit = {}, onSend: (String) -> Unit = {}) {
    val pal = chatPalette()
    val gateway = LocalGatewayClient.current
    // Parsing memoizzato per (id, text): senza key ogni recomposition causata da
    // scroll/tts/tema fa tokenizzare di nuovo tutto il markdown del bubble.
    val blocks = remember(msg.id, msg.text) { parseMarkdown(msg.text) }
    when (msg.role) {
        "user" -> Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
            Column(
                Modifier
                    .widthIn(max = 520.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(pal.userBubble)
                    .combinedClickable(
                        enabled = msg.text.isBlank(),
                        onClick = {},
                        onLongClick = { onMenu(msg) },
                    )
                    .padding(horizontal = if (msg.attachments.isEmpty()) 16.dp else 8.dp, vertical = 11.dp),
            ) {
                // Le immagini allegate restano visibili nel bubble inviato.
                if (msg.attachments.isNotEmpty()) {
                    Column(Modifier.padding(bottom = if (msg.text.isNotBlank()) 8.dp else 0.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        msg.attachments.forEachIndexed { i, url ->
                            coil.compose.AsyncImage(
                                model = coil.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                                    // mediaUrl ri-àncora alla base attuale l'host congelato nelle
                                    // JSON di history; attachmentImageModel decodifica i data URL locali.
                                    .data(attachmentImageModel(gateway?.mediaUrl(url) ?: url))
                                    .apply {
                                        gateway?.let {
                                            headers(okhttp3.Headers.headersOf("Authorization", it.authHeaderValue()))
                                        }
                                    }
                                    .build(),
                                contentDescription = "immagine ${i + 1}",
                                modifier = Modifier
                                    .size(width = 230.dp, height = 170.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0x22FFFFFF))
                                    .clickable { onImage(url) },
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            )
                        }
                    }
                }
                if (msg.text.isNotBlank()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f, fill = false)) {
                            SelectionContainer {
                                Text(
                                    msg.text,
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                )
                            }
                        }
                        Icon(
                            Icons.Default.MoreVert,
                            "azioni",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp).clickable { onMenu(msg) },
                        )
                    }
                }
            }
        }

        "commentary" -> Text(
            msg.text,
            style = MaterialTheme.typography.bodySmall,
            fontStyle = FontStyle.Italic,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        )

        "tool" -> ToolChip(msg, onImage)

        // Notice compatta per le righe bot-initiated della chat continua del bot
        // (recap dei cron: "[Cronjob \"...\"]" + testo, marcate da historyItems):
        // titolo = rigo header, corpo sotto in tono attenuato. MAI una bubble user:
        // non è un turno dell'utente.
        "notice" -> Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Text(
                        msg.title,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (msg.text.isNotBlank()) {
                        Text(
                            msg.text,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }

        else -> { // assistant: testo pieno, senza bolla (stile ChatGPT)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                if (msg.text.isBlank() && msg.state == "failed") {
                    Text(
                        "⚠︎ Risposta non ricevuta: il gateway non ha risposto (rete, token o server).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                // Il ragionamento arriva token per token nel campo `reasoning` (evento
                // assistant.reasoning) mentre il modello sta ancora generating: è la
                // unica cosa visibile durante la fase di prefill. Resta d'appoggio,
                // quindi collassabile: aperto di default SOLO mentre il run è in
                // corso (l'utente lo vuole leggere mentre cresce), in storico chiuso.
                if (msg.reasoning.isNotBlank()) {
                    val exp = remember(msg.id) { mutableStateOf(msg.state == "streaming") }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                            .clickable { exp.value = !exp.value }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.ExpandMore, if (exp.value) "comprimi" else "espandi",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                if (msg.state == "streaming" && msg.text.isBlank()) "Ragionamento in corso…" else "Ragionamento",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (exp.value) {
                            SelectionContainer {
                                Text(
                                    msg.reasoning,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontStyle = FontStyle.Italic,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                        }
                    }
                }
                MessageBlocks(blocks, onImage, onSend)
                if (msg.state == "streaming") {
                    Text("▍", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyLarge)
                }
                if (msg.state == "failed") {
                    Text(
                        "risposta interrotta",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (msg.state == "done" && msg.text.isNotBlank()) {
                    Row(
                        Modifier.padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        val clipboard = LocalClipboardManager.current
                        Icon(
                            Icons.Default.ContentCopy, "copia",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp).clickable { clipboard.setText(AnnotatedString(msg.text)) },
                        )
                        // Leggi ad alta voce (TTS sul gateway): tocca di nuovo per fermare.
                        // Nota: deve chiamare onSpeak, non onMenu: l'icona altoparlante
                        // non deve aprire lo sheet delle azioni.
                        Icon(
                            if (ttsActive == msg.id) Icons.Default.Stop else Icons.Default.VolumeUp,
                            "legg",
                            tint = if (ttsActive == msg.id) MaterialTheme.colorScheme.primary
                                   else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp).clickable { onSpeak(msg) },
                        )
                        Icon(
                            Icons.Default.MoreVert, "azioni",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp).clickable { onMenu(msg) },
                        )
                        // Contatori reali del motore per questa risposta (zero stime).
                        msg.gen?.let { g ->
                            val acc = g.hitRate?.let {
                                String.format(java.util.Locale.US, " · acc %.0f%% (%d/%d)", it * 100, g.accepted, g.offered)
                            }.orEmpty()
                            Text(
                                String.format(java.util.Locale.US, "%.1f tok/s", g.tokS) + acc,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                // Report della ricerca profonda (evento SSE research.deliverable):
                // una card IN AGGIUNTA al testo, che resta la risposta normale.
                if (msg.docs.isNotEmpty()) {
                    msg.docs.forEach { DocCard(it) }
                }
                // Fonti del turno (allegate dal gateway a run.completed) e chip
                // follow-up: compaiono solo sulla risposta appena finita, come in ChatGPT.
                if (msg.sources.isNotEmpty()) {
                    SourcesBlock(msg.sources)
                }
                if (msg.followups.isNotEmpty()) {
                    FollowupChips(msg.followups, onFollowup)
                }

            }
        }
    }
}

/**
 * Fonti web del turno in stile ChatGPT: pillole numerate, tap = apri la fonte.
 * Lo scroll orizzontale regge anche 8 fonti senza comprimere il testo.
 */
@Composable
private fun SourcesBlock(sources: List<SourceRef>) {
    val uriHandler = LocalUriHandler.current
    Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("FONTI", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            sources.forEachIndexed { i, s ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.clickable {
                        runCatching { uriHandler.openUri(s.url) }
                    },
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("${i + 1}", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary)
                        Text(s.title.take(42), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

/**
 * Chip follow-up suggeriti dal gateway (GET /v1/runs/{id}/followups): tap = invia
 * quel prompt come turno normale. Nessuna inventiva locale: se il server non li
 * genera, la sezione non esiste.
 */
@Composable
private fun FollowupChips(items: List<String>, onPick: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { text ->
            Surface(
                shape = RoundedCornerShape(18.dp),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp, MaterialTheme.colorScheme.outlineVariant),
                color = Color.Transparent,
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .clickable { onPick(text) },
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("→", color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium)
                    Text(text, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

/**
 * Tool call in stile ChatGPT: card compatta con stato (spinner mentre gira,
 * icona + nome fermo a fine), tap per espandere l'output completo.
 */
@Composable
private fun ToolChip(msg: UiMsg, onImage: (String) -> Unit = {}) {
    val failed = msg.state == "failed"
    val running = msg.state == "streaming"
    val expanded = remember(msg.id) { mutableStateOf(false) }
    val gateway = LocalGatewayClient.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 3.dp)
            .clickable { expanded.value = !expanded.value },
    ) {
        Column {
            // Espansa: l'immagine che il tool sta guardando va SOPRA, col prompt sotto
            // (la riga di testo che c'è già). Chiusa resta la strip di miniature.
            if (msg.attachments.isNotEmpty() && expanded.value) {
                Column(
                    Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    msg.attachments.forEachIndexed { i, url ->
                        ToolImage(
                            url = url,
                            description = "immagine in analisi ${i + 1}",
                            onClick = { onImage(url) },
                            modifier = Modifier.fillMaxWidth().height(200.dp),
                        )
                    }
                }
            }
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (running) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp), strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Icon(
                        Icons.AutoMirrored.Filled.List, null,
                        modifier = Modifier.size(14.dp),
                        tint = if (failed) MaterialTheme.colorScheme.error
                               else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    msg.text,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (failed) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded.value) 8 else 1,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    Icons.Default.ExpandMore, if (expanded.value) "comprimi" else "espandi",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // L'immagine che il tool ha sotto gli occhi (evento gateway "images"): si vede
            // SENZA espandere la card — è la risposta a "cosa sta guardando l'agente ora".
            // Tap → FullImageViewer stesso canale dei bubble (onImage → viewerImage).
            if (msg.attachments.isNotEmpty() && !expanded.value) {
                Row(
                    Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    msg.attachments.forEachIndexed { i, url ->
                        ToolImage(
                            url = url,
                            description = "immagine in analisi ${i + 1}",
                            onClick = { onImage(url) },
                            modifier = Modifier.size(width = 120.dp, height = 90.dp),
                            crop = true,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Immagine di un tool (evento gateway "images": vision_analyze, I2I, delegate).
 * Stesso canale dei bubble: tap → FullImageViewer.
 */
@Composable
private fun ToolImage(
    url: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    crop: Boolean = false,
) {
    val gateway = LocalGatewayClient.current
    coil.compose.AsyncImage(
        model = coil.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
            // mediaUrl ri-àncora l'host del /v1/media/ alla base attuale
            // (rete LAN/Tailscale cambiano); data:/http passano.
            .data(attachmentImageModel(gateway?.mediaUrl(url) ?: url))
            .apply {
                gateway?.let {
                    headers(okhttp3.Headers.headersOf("Authorization", it.authHeaderValue()))
                }
            }
            .build(),
        contentDescription = description,
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0x22FFFFFF))
            .clickable { onClick() },
        contentScale = if (crop) androidx.compose.ui.layout.ContentScale.Crop
                      else androidx.compose.ui.layout.ContentScale.Fit,
    )
}

// SelectionContainer va intorno a un singolo blocco di testo: avvolto l'intero
// MessageBlocks, la versione Compose in uso disegna una seconda copia del testo.
@Composable
private fun MessageBlocks(blocks: List<Blk>, onImage: (String) -> Unit = {}, onSend: (String) -> Unit = {}) {
    val client = LocalGatewayClient.current
    val uriHandler = LocalUriHandler.current
    for (block in blocks) when (block) {
        is Blk.Heading -> SelectionContainer {
            Text(
                spansToAnnotated(block.spans),
                style = when (block.level) {
                    1 -> MaterialTheme.typography.titleLarge
                    2 -> MaterialTheme.typography.titleMedium
                    else -> MaterialTheme.typography.titleSmall
                },
                modifier = Modifier.padding(top = 12.dp, bottom = 2.dp),
            )
        }

        is Blk.Paragraph -> SelectionContainer {
            Text(
                spansToAnnotated(block.spans),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }

        is Blk.Bullet -> Row(Modifier.padding(start = (8 + block.depth * 16).dp).padding(vertical = 2.dp)) {
            Text("• ", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer {
                Text(spansToAnnotated(block.spans), style = MaterialTheme.typography.bodyLarge)
            }
        }
        is Blk.OrderedBullet -> Row(Modifier.padding(start = (8 + block.depth * 16).dp).padding(vertical = 2.dp)) {
            Text("${block.number}. ", style = MaterialTheme.typography.bodyLarge)
            SelectionContainer {
                Text(spansToAnnotated(block.spans), style = MaterialTheme.typography.bodyLarge)
            }
        }
        is Blk.Quote -> SelectionContainer {
            Text(
                spansToAnnotated(block.spans),
                style = MaterialTheme.typography.bodyLarge.copy(fontStyle = FontStyle.Italic),
                modifier = Modifier.padding(start = 12.dp).padding(vertical = 4.dp),
            )
        }

        is Blk.CodeBlock -> when {
            // Generative UI: il fence chiuso diventa widget/diagramma interattivo;
            // durante lo streaming (closed=false) solo un segnaposto, niente
            // WebView che si ricrea a ogni token.
            block.lang == "ui" && block.closed -> UiWidgetView(block.body, onSend)
            block.lang == "mermaid" && block.closed -> MermaidView(block.body)
            block.lang == "ui" -> PendingRenderLabel("Interfaccia interattiva in preparazione…")
            block.lang == "mermaid" -> PendingRenderLabel("Diagramma in preparazione…")
            else -> CodeBlockView(block)
        }

        is Blk.Image -> AsyncImage(
            model = ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                // Anche il markdown può portare /v1/media/ relativi o host congelati: stessa
                // ri-ancoraggio degli allegati.
                .data(client?.mediaUrl(block.url) ?: block.url)
                .apply { client?.let { headers(okhttp3.Headers.headersOf("Authorization", it.authHeaderValue())) } }
                .build(),
            contentDescription = block.alt.ifBlank { "immagine" },
            modifier = Modifier
                .padding(vertical = 6.dp)
                .widthIn(max = 320.dp)
                .heightIn(max = 320.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable { onImage(block.url) },
        )

        is Blk.MediaRef -> MediaCard(
            rawPath = block.path,
            filename = block.filename,
            mimeType = block.mimeType,
            sizeBytes = block.sizeBytes,
            caption = block.caption,
            onImage = onImage,
        )

        is Blk.Table -> TableView(block)
    }
}

/**
 * Tabelle GFM. Su schermi stretti le tabelle con più di due colonne diventano
 * schede per riga: ogni metrica mantiene etichetta e valore sulla stessa riga,
 * senza comprimere le intestazioni. Su schermi larghi resta una griglia con
 * colonne a larghezza stabile e scorrimento orizzontale se serve.
 */
private const val TABLE_CARD_MAX_WIDTH_DP = 520

internal fun tableUsesCards(columnCount: Int, availableWidthDp: Int): Boolean =
    columnCount > 2 && availableWidthDp < TABLE_CARD_MAX_WIDTH_DP

@Composable
private fun TableView(block: Blk.Table) {
    val cols = maxOf(block.header.size, block.rows.maxOfOrNull { it.size } ?: 0)
    if (cols == 0) return
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        if (block.rows.isNotEmpty() && tableUsesCards(cols, maxWidth.value.toInt())) {
            TableCardsView(block)
        } else {
            TableGridView(block, cols)
        }
    }
}

private fun tableCellText(cell: List<com.hermes.chat.Span>?): String =
    cell?.joinToString("") { it.text } ?: ""

private fun tableAlignOf(block: Blk.Table, index: Int) =
    when (block.align.getOrElse(index) { com.hermes.chat.Align.LEFT }) {
        com.hermes.chat.Align.CENTER -> androidx.compose.ui.text.style.TextAlign.Center
        com.hermes.chat.Align.RIGHT -> androidx.compose.ui.text.style.TextAlign.End
        com.hermes.chat.Align.LEFT -> androidx.compose.ui.text.style.TextAlign.Start
    }

@Composable
private fun TableCardsView(block: Blk.Table) {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        block.rows.forEach { row ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    if (row.isNotEmpty()) {
                        Text(
                            tableCellText(row[0]),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (row.size > 1) {
                            HorizontalDivider(
                                Modifier.padding(vertical = 8.dp),
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }
                    }
                    for (i in 1 until row.size) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                tableCellText(block.header.getOrNull(i)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f).padding(end = 12.dp),
                            )
                            Text(
                                tableCellText(row.getOrNull(i)),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TableGridView(block: Blk.Table, cols: Int) {
    val scrollState = rememberScrollState()
    // Larghezze minime stabili: le celle non si "spostano" quando una riga va a capo.
    val columnWidths = List(cols) { i ->
        val maxChars = maxOf(
            tableCellText(block.header.getOrNull(i)).length,
            block.rows.maxOfOrNull { r -> tableCellText(r.getOrNull(i)).length } ?: 0,
        )
        (maxChars * 7 + 28).coerceIn(96, 224).dp
    }
    val contentWidth = columnWidths.fold(0.dp) { total, width -> total + width }
    val tableWidth = contentWidth + 24.dp

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Box(Modifier.fillMaxWidth().horizontalScroll(scrollState)) {
            Column(Modifier.width(tableWidth)) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    repeat(cols) { i ->
                        Text(
                            spansToAnnotated(block.header.getOrElse(i) { emptyList() }),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = tableAlignOf(block, i),
                            modifier = Modifier.width(columnWidths[i]),
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                block.rows.forEachIndexed { rIdx, row ->
                    if (rIdx > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        repeat(cols) { i ->
                            Text(
                                spansToAnnotated(row.getOrElse(i) { emptyList() }),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = tableAlignOf(block, i),
                                modifier = Modifier.width(columnWidths[i]),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CodeBlockView(block: Blk.CodeBlock) {
    val clipboard = LocalClipboardManager.current
    val pal = chatPalette()
    val lines = block.body.lines()
    // Come ChatGPT: i blocchi lunghi (oltre 25 righe) partono compressi e il
    // codice scorre in orizzontale invece di spingere la larghezza della chat.
    // remember SENZA key: la body cambia a ogni token durante lo streaming, e
    // rifare la key riazzererebbe la scelta dell'utente. LaCollapse iniziale si
    // decide alla prima composizione di questo blocco.
    val collapsed = remember { mutableStateOf(lines.size > 25) }
    val scrollState = rememberScrollState()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(pal.codeBlockBg),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                block.lang ?: "code",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (lines.size > 25) {
                Text(
                    if (collapsed.value) "Mostra tutto (+${lines.size - 12})" else "Comprimi",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { collapsed.value = !collapsed.value }.padding(end = 10.dp),
                )
            }
            Icon(
                Icons.Default.ContentCopy, "copia",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp).clickable { clipboard.setText(AnnotatedString(block.body)) },
            )
        }
        if (collapsed.value) {
            SelectionContainer {
                Text(
                    lines.take(12).joinToString("\n"),
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp),
                    modifier = Modifier.padding(horizontal = 14.dp).padding(bottom = 12.dp),
                )
            }
        } else {
            Box(Modifier.horizontalScroll(scrollState)) {
                SelectionContainer {
                    Text(
                        block.body,
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp),
                        modifier = Modifier.padding(horizontal = 14.dp).padding(bottom = 12.dp),
                    )
                }
            }
        }
    }
}

/**
 * Card di un documento prodotto dalla run — oggi il report della ricerca profonda,
 * l'evento SSE `research.deliverable`. Il testo del report è GIÀ il contenuto del
 * messaggio: questa card aggiunge l'accesso al file, non lo sostituisce.
 * L'URL è il /v1/media/ relativo del gateway, risolto dal client come ogni altro
 * media; nome e dimensione arrivano dal payload — se il gateway non dichiara la
 * dimensione lo dice, non la inventa.
 */
@Composable
private fun DocCard(doc: com.hermes.chat.DocRef) {
    val client = LocalGatewayClient.current ?: return
    val pal = chatPalette()
    val uriHandler = LocalUriHandler.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val url = runCatching { client.mediaUrlWithToken(doc.mediaUrl) }.getOrElse { doc.mediaUrl }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(pal.userBubble)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Description, null, modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(doc.filename, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    if (doc.size > 0) "report · ${fmtSize(doc.size)}"
                    else "report · dimensione non dichiarata",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "scarica",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable { downloadMedia(ctx, uriHandler, url, doc.filename) }
                    .padding(8.dp),
            )
            Text(
                "apri",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { runCatching { uriHandler.openUri(url) } }.padding(8.dp),
            )
            Text(
                "condividi",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable {
                        val i = android.content.Intent(android.content.Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(android.content.Intent.EXTRA_TEXT, url)
                        runCatching { ctx.startActivity(android.content.Intent.createChooser(i, "Condividi report")) }
                    }
                    .padding(8.dp),
            )
        }
    }
}

private fun fmtSize(n: Long): String = when {
    n >= 1_048_576 -> String.format(java.util.Locale.US, "%.1f MB", n / 1_048_576.0)
    n >= 1024 -> String.format(java.util.Locale.US, "%.0f kB", n / 1024.0)
    else -> "$n B"
}

/** Download nativo verso Downloads; se il vecchio Android richiede un permesso
 *  che non abbiamo richiesto, fallback all'apertura nel browser invece di un tap muto. */
private fun downloadMedia(
    ctx: android.content.Context,
    uriHandler: androidx.compose.ui.platform.UriHandler,
    url: String,
    filename: String,
) {
    val name = filename.substringAfterLast('/')
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
        .ifBlank { "file" }
    val result = runCatching {
        val request = android.app.DownloadManager.Request(android.net.Uri.parse(url))
            .setTitle(name)
            .setDescription("Download da HermesChat")
            .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, name)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
        ctx.getSystemService(android.app.DownloadManager::class.java).enqueue(request)
    }
    if (result.isSuccess) {
        android.widget.Toast.makeText(ctx, "Download avviato: $name", android.widget.Toast.LENGTH_SHORT).show()
    } else {
        runCatching { uriHandler.openUri(url) }
    }
}

@Composable
private fun MediaCard(
    rawPath: String,
    filename: String = "",
    mimeType: String = "",
    sizeBytes: Long = 0L,
    caption: String = "",
    onImage: (String) -> Unit = {},
) {
    val client = LocalGatewayClient.current ?: return
    val pal = chatPalette()
    val uriHandler = LocalUriHandler.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val url = client.mediaUrl(rawPath)
    val name = filename.ifBlank { rawPath.substringAfterLast('/') }
    val ext = name.substringAfterLast('.', "").lowercase()
    if (ext in VIDEO_EXT) {
        VideoCard(rawPath, client)
    } else if (ext in IMAGE_EXT) {
        // SubcomposeAsyncImage: se il media non si decodifica (404, formato
        // esotico, file marcio) la card NON resta un riquadro muto — diventa la
        // riga file con "apri" (URL col token), come i non-immagine.
        coil.compose.SubcomposeAsyncImage(
            model = ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                .data(url)
                .headers(okhttp3.Headers.headersOf("Authorization", client.authHeaderValue()))
                .crossfade(true)
                .build(),
            contentDescription = name,
            loading = { Box(Modifier.fillMaxSize().background(Color(0x22FFFFFF))) },
            error = {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.AutoMirrored.Filled.List, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        name,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "apri",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable { runCatching { uriHandler.openUri(client.mediaUrlWithToken(rawPath)) } }
                            .padding(8.dp),
                    )
                }
            },
            modifier = Modifier
                .padding(vertical = 6.dp)
                .widthIn(max = 360.dp)
                .heightIn(max = 480.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable { onImage(rawPath) },
        )
    } else {
        val openUrl = runCatching { client.mediaUrlWithToken(rawPath) }.getOrElse { rawPath }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(pal.userBubble)
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Description, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (caption.isNotBlank()) {
                        Text(
                            caption,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                    val details = buildList {
                        if (sizeBytes > 0) add(fmtSize(sizeBytes))
                        if (mimeType.isNotBlank()) add(mimeType)
                    }
                    if (details.isNotEmpty()) {
                        Text(
                            details.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                }
            }
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "scarica",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable {
                        downloadMedia(ctx, uriHandler, openUrl, name)
                    }.padding(8.dp),
                )
                Text(
                    "apri",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    // Token in query: il browser non ha il Bearer header.
                    modifier = Modifier.clickable { runCatching { uriHandler.openUri(openUrl) } }.padding(8.dp),
                )
            }
        }
    }
}

/**
 * Video in chat, riprodotto INLINE: non una riga file con "apri". Il player è
 * `VideoView` del framework (nessuna dipendenza nuova) perché l'auth del media proxy
 * passa ANCHE in query (`?token=`, verificato live) e il player di sistema non sa
 * mandare header custom. Il proxy risponde 206 Range: seek e streaming funzionano.
 * Quando la card esce dalla composizione (scroll, cambio chat) il video si ferma —
 * nessun audio che continua fuori schermo. Il primo frame fa da poster: la card non
 * resta mai nera e muta.
 */
@Composable
private fun VideoCard(rawPath: String, client: GatewayClient) {
    val name = rawPath.substringAfterLast('/')
    val url = remember(rawPath) {
        runCatching { client.mediaUrlWithToken(rawPath) }.getOrElse { rawPath }
    }
    var playing by remember(rawPath) { mutableStateOf(false) }
    var ratio by remember(rawPath) { mutableFloatStateOf(9f / 16f) }
    var player by remember(rawPath) { mutableStateOf<android.widget.VideoView?>(null) }
    DisposableEffect(rawPath) {
        onDispose {
            runCatching { player?.stopPlayback() }
            player = null
            playing = false
        }
    }
    Box(
        Modifier
            .padding(vertical = 6.dp)
            .width(280.dp)
            .aspectRatio(ratio)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black)
    ) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                android.widget.VideoView(ctx).apply {
                    setVideoURI(android.net.Uri.parse(url))
                    setOnPreparedListener { mp ->
                        mp.isLooping = true
                        if (mp.videoHeight > 0) ratio = mp.videoWidth.toFloat() / mp.videoHeight
                        seekTo(1) // poster: primo frame visibile senza far partire l'audio
                    }
                    setOnCompletionListener { playing = false }
                }.also { player = it }
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (!playing) {
            Box(
                Modifier
                    .matchParentSize()
                    .background(Color(0x59000000))
                    .clickable {
                        player?.let { v ->
                            runCatching { if (v.isPlaying) v.pause() else v.start() }
                            playing = true
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = "Riproduci $name",
                    tint = Color.White,
                    modifier = Modifier.size(56.dp),
                )
            }
        } else {
            Box(
                Modifier.matchParentSize().clickable {
                    player?.let { v -> runCatching { v.pause() }; playing = false }
                },
            )
        }
    }
}

private fun spansToAnnotated(spans: List<com.hermes.chat.Span>): AnnotatedString = buildAnnotatedString {
    for (span in spans) {
        val code = S.CODE in span.styles
        if (code) {
            withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = Color(0x22888888))) {
                append(span.text)
            }
            continue
        }
        if (span.link != null) {
            withLink(LinkAnnotation.Url(span.link)) { append(span.text) }
            continue
        }
        var style = SpanStyle()
        if (S.BOLD in span.styles) style = style.copy(fontWeight = FontWeight.Bold)
        if (S.ITALIC in span.styles) style = style.copy(fontStyle = FontStyle.Italic)
        if (S.STRIKETHROUGH in span.styles) style = style.copy(
            textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough,
        )
        if (style != SpanStyle()) withStyle(style) { append(span.text) } else append(span.text)
    }
}

/**
 * Lettore d'immagine a tutto schermo: tap su qualsiasi immagine in chat.
 * Pinch per zoomare (1x..8x), pan quando zoomata, tap/Indietro per chiudere.
 * Il modello è ricostruito da attachmentImageModel + mediaUrl: l'unico stato
 * che viaggia è la stringa raw dell'immagine (data URL o /v1/media/ relativo).
 *
 * Hardening "mai canva nero muto" (2026-12-13):
 * - allowHardware(false): bitmap software, nessun limite di texture GPU —
 *   immagini molto grandi (oltre i 4096 px dei bitmap hardware) renderizzano.
 * - Spinner mentre decodifica: un'immagine lenta non è un riquadro nero.
 * - Stato d'errore esplicito con "Riprova" e "Apri nel browser" (URL col
 *   token in query, il gateway lo accetta): qualunque cosa succeda al media,
 *   l'utente ha sempre un'azione visibile, mai uno schermo nero interattivo
 *   e incomprensibile.
 */
@Composable
fun FullImageViewer(rawUrl: String, onDismiss: () -> Unit) {
    val gateway = LocalGatewayClient.current
    val uriHandler = LocalUriHandler.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        var scale by remember { mutableStateOf(1f) }
        var transX by remember { mutableStateOf(0f) }
        var transY by remember { mutableStateOf(0f) }
        // Nonce del "Riprova": entra nella memory cache key del request, così
        // un tentativo fallito non resta appiccicato e il reload parte davvero.
        var attempt by remember(rawUrl) { mutableStateOf(0) }
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xF5000000))
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val next = (scale * zoom).coerceIn(1f, 8f)
                        if (next > 1f) { transX += pan.x; transY += pan.y } else { transX = 0f; transY = 0f }
                        scale = next
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        // Il testo dice "tap/Indietro per chiudere": senza onTap
                        // l'unica via era la ✕.
                        onTap = { onDismiss() },
                        onDoubleTap = { off ->
                            if (scale > 1f) { scale = 1f; transX = 0f; transY = 0f }
                            else {
                                scale = 2.5f
                                // graphicsLayer scala con pivot al centro: per tenere
                                // fermo il punto toccato il termine di riferimento è
                                // il centro, non (0,0).
                                transX = (off.x - size.width / 2f) * (1f - 2.5f)
                                transY = (off.y - size.height / 2f) * (1f - 2.5f)
                            }
                        },
                    )
                },
        ) {
            coil.compose.SubcomposeAsyncImage(
                model = ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                    .data(attachmentImageModel(gateway?.mediaUrl(rawUrl) ?: rawUrl))
                    .apply {
                        gateway?.let { headers(okhttp3.Headers.headersOf("Authorization", it.authHeaderValue())) }
                        allowHardware(false)
                        setParameter("attempt", attempt)
                    }
                    .build(),
                contentDescription = "immagine a schermo intero",
                alignment = Alignment.Center,
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                loading = {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Color.White.copy(alpha = 0.65f), strokeWidth = 2.dp)
                    }
                },
                error = {
                    Column(
                        Modifier.fillMaxSize().padding(horizontal = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            "Immagine non caricabile",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                        )
                        val fname = rawUrl.substringAfterLast('/').substringBefore('?')
                        if (fname.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                fname,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.6f),
                            )
                        }
                        Spacer(Modifier.height(22.dp))
                        Row {
                            Text(
                                "Riprova",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { attempt++ }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "Apri nel browser",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        runCatching { uriHandler.openUri(gateway?.mediaUrlWithToken(rawUrl) ?: rawUrl) }
                                    }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(alpha = 1f, scaleX = scale, scaleY = scale, translationX = transX, translationY = transY),
            )
            Text(
                "✕",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 44.dp, end = 20.dp)
                    .semantics { contentDescription = "Chiudi immagine" }
                    .clickable { onDismiss() },
            )
        }
    }
}
