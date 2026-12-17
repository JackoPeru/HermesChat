package com.hermes.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hermes.chat.CatalogProvider
import com.hermes.chat.ModelCap
import com.hermes.chat.ModelOptionsResponse
import com.hermes.chat.ModelSel
import com.hermes.chat.modelShortLabel

/**
 * Selettore modello + reasoning effort per-chat (HERMESCHAT_MODEL_PICKER).
 *
 * Il catalogo viene dal gateway (GET /api/model/options) solo all'apertura del
 * picker. La selezione NON tocca il gateway se non nel body dei turni successivi
 * (ModelSel in chatBody): "Predefinito" la rimuove e il turno dopo parla col
 * modello del bot attivo. Contratto verificato sul gateway live 2026-12-13.
 */

/** Vocabolario effort del gateway (_REASONING_EFFORTS); "" = non inviare il campo. */
private val EFFORT_CHOICES = listOf(
    "" to "Default",
    "none" to "Off",
    "minimal" to "Minimo",
    "low" to "Basso",
    "medium" to "Medio",
    "high" to "Alto",
    "xhigh" to "Molto alto",
)

/** Chip nel composer: apre il picker. Colorato solo con una scelta attiva. */
@Composable
fun ModelChip(sel: ModelSel?, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val on = sel != null && !sel.isEmpty
    val stroke = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    val tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .clip(shape)
            .background(if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else androidx.compose.ui.graphics.Color.Transparent)
            .border(1.dp, stroke, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Settings, null, Modifier.size(15.dp), tint = tint)
        Spacer(Modifier.width(6.dp))
        Text(
            if (on) modelShortLabel(sel) else "Modello",
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(Icons.Default.ExpandMore, null, Modifier.size(14.dp), tint = tint)
    }
}

/** Una riga della lista piatta: header di provider (model == null) o modello. */
private class FlatRow(val provider: CatalogProvider, val model: String?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
    current: ModelSel?,
    loadCatalog: suspend () -> ModelOptionsResponse,
    onApply: (ModelSel?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var catalog by remember { mutableStateOf<ModelOptionsResponse?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadTick by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    // Due passi: lista provider/modelli -> scelta effort sul modello scelto.
    var picked by remember { mutableStateOf<Pair<CatalogProvider, String>?>(null) }
    var pickedEffort by remember { mutableStateOf("") }

    LaunchedEffect(reloadTick) {
        loading = true
        error = null
        runCatching { loadCatalog() }
            .onSuccess { catalog = it }
            .onFailure { e -> error = e.message ?: "Catalogo modelli non disponibile" }
        loading = false
    }

    // Solo provider configurabili/autenticati (la lista grezza ha 50+ provider);
    // il provider corrente in testa.
    val flat = remember(catalog, query) {
        val q = query.trim().lowercase()
        catalog?.providers.orEmpty()
            .filter { it.is_current || it.authenticated || it.is_user_defined }
            .sortedWith(compareByDescending<CatalogProvider> { it.is_current }.thenBy { it.name.lowercase() })
            .flatMap { p ->
                val ms = p.models.filter {
                    q.isEmpty() || it.lowercase().contains(q) || p.name.lowercase().contains(q)
                }
                if (ms.isEmpty()) emptyList() else listOf(FlatRow(p, null)) + ms.map { FlatRow(p, it) }
            }
            // Stessa stringa modello sotto due provider (o duplicata): la chiave
            // della lista è provider/model, i duplici fanno crashare la riga.
            .distinctBy { it.provider.slug + "/" + (it.model ?: "#h") }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            Text("Modello di risposta", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(2.dp))
            Text(
                "Vale solo per questa chat, su ogni messaggio. Scegli «Predefinito» per tornare al modello del bot.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))

            val defaultOn = current == null || current.model.isEmpty()
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (defaultOn) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                    .clickable {
                        if (picked != null) picked = null
                        // "Predefinito" = nessuna selezione (anche l'effort resta
                        // solo se l'utente lo riapplica su un modello).
                        onApply(null)
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Predefinito (bot attivo)", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                if (defaultOn) Icon(Icons.Default.Check, "attivo", Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(8.dp))

            val sel = picked
            if (sel == null) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Cerca modello…", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                when {
                    loading -> Text("Carico il catalogo…", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    error != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(error ?: "", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                        TextButton(onClick = { reloadTick++ }) { Text("Riprova") }
                    }
                    flat.isEmpty() -> Text(
                        if (query.isNotBlank()) "Nessun modello corrisponde a «$query»." else "Nessun provider configurato.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(flat, key = { it.provider.slug + "/" + (it.model ?: "#h") }) { row ->
                            if (row.model == null) {
                                Row(Modifier.padding(top = 10.dp, bottom = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        row.provider.name,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (row.provider.is_current) {
                                        Spacer(Modifier.width(6.dp))
                                        Text("· corrente", style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            } else {
                                val chosen = current?.model == row.model && current.provider == row.provider.slug
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            picked = row.provider to row.model
                                            pickedEffort = if (chosen) current?.effort ?: "" else ""
                                        }
                                        .padding(horizontal = 10.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        row.model,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val price = row.provider.pricing[row.model]
                                    if (price != null) {
                                        Text(
                                            if (price.free) "free" else price.input,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (chosen) {
                                        Spacer(Modifier.width(6.dp))
                                        Icon(Icons.Default.Check, "selezionato", Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val (provider, model) = sel
                val cap: ModelCap? = provider.capabilities[model]
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { picked = null }) { Text("Indietro") }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        model,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    "Provider: ${provider.name}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                // Reasoning/effort: mostrati solo se il modello lo supporta; "Off"
                // solo se il gateway dichiara che il reasoning è disattivabile.
                val supports = cap?.reasoning ?: true
                if (!supports) {
                    Text(
                        "Reasoning non supportato da questo modello.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text("Livello di ragionamento", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        EFFORT_CHOICES.forEach { (value, label) ->
                            if (value == "none" && cap?.can_disable_reasoning == false) return@forEach
                            val on = pickedEffort == value
                            val shape = RoundedCornerShape(16.dp)
                            Box(
                                Modifier
                                    .clip(shape)
                                    .background(
                                        if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    )
                                    .border(
                                        1.dp,
                                        if (on) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant,
                                        shape,
                                    )
                                    .clickable { pickedEffort = value }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (on) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                    if (pickedEffort.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Sull'engine locale l'effetto dell'effort dipende dal modello: " +
                                "il valore è sempre inoltrato al gateway.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                TextButton(
                    onClick = {
                        onApply(ModelSel(model = model, provider = provider.slug, effort = pickedEffort))
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                ) {
                    Text(
                        "Usa ${modelShortLabel(ModelSel(model, provider.slug, pickedEffort))}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
