package com.hermes.chat.ui

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Blocchi "generative UI": il modello emette HTML/mermaid self-contained e
 * l'app lo monta in una WebView confinata (niente rete, niente navigazione,
 * niente storage). Il canale di ritorno è unico: hermesBridge.postMessage →
 * o un ridimensionamento ("__h:<px>") o un nuovo turno di chat (hermes.send /
 * submit di un form). Stessa architettura degli artifacts ChatGPT: l'host è
 * sicuro, l'UI è contenuto.
 */

private const val MIN_H = 60
private const val MAX_H = 1600

@Composable
fun UiWidgetView(html: String, onSend: (String) -> Unit) {
    val dark = true // il tema dell'app è nero assoluto e NON segue il sistema (Theme.kt):
    // le superfici web (mermaid/widget) devono seguire l'app, non la modalità di sistema.
    val fg = MaterialTheme.colorScheme.onSurface
    SandboxWebView(widgetPage(html, fg, dark), onSend, rawFallback = html,
        rememberKey = "ui:" + html.hashCode())
}

@Composable
fun MermaidView(source: String) {
    val dark = true // il tema dell'app è nero assoluto e NON segue il sistema (Theme.kt):
    // le superfici web (mermaid/widget) devono seguire l'app, non la modalità di sistema.
    SandboxWebView(mermaidPage(source, dark), { /* nessun invio per i diagrammi */ },
        rawFallback = source, rememberKey = "mmd:" + source.hashCode())
}

/**
 * Il provider WebView è un pacchetto di sistema: su dispositivi senza Google
 * (es. Meta Quest) può mancare o essere disabilitato, e WebView(ctx) lancerebbe
 * nell'factory di AndroidView facendo crashare la lista chat. Null = assente.
 */
private fun webViewPackageAvailable(): Boolean = runCatching {
    WebView.getCurrentWebViewPackage() != null
}.getOrDefault(false)

@Composable
private fun NoWebViewBlock(raw: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                "WebView non disponibile su questo dispositivo: contenuto testuale.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(8.dp))
            Text(
                raw,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .heightIn(max = 240.dp)
                    .verticalScroll(rememberScrollState()),
            )
        }
    }
}

@Composable
private fun SandboxWebView(pageHtml: String, onSend: (String) -> Unit, rawFallback: String,
    rememberKey: String) {
    // Su device senza provider WebView (Quest senza pacchetto, WebView
    // disabilitata) l'factory_andrebbe a crashare: fallback testuale esplicito.
    val webUsable = remember(rememberKey) { webViewPackageAvailable() }
    if (!webUsable) {
        NoWebViewBlock(rawFallback)
        return
    }
    // Altezza pilotata dalla pagina: ResizeObserver -> "__h:<px>". Senza misure
    // la WebView resta a un'altezza di attesa (i blocchi compaiono durante lo
    // streaming e crescerebbero in modo instabile).
    var hPx by remember(rememberKey) { mutableIntStateOf(0) }
    // La WebView vive quanto il blocco: senza destroy() restano native window e
    // renderer GPU per ogni widget renderizzato nella sessione. Il bridge JS può
    // arrivare in ritardo (post già in coda): la guardia lo blocca dopo il release.
    // NON chiave rememberKey: la factory gira una volta per istanza WebView e il
    // contenuto può cambiarle sopra in-place; la flag deve vivere con la vista.
    val released = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val target = if (hPx > 0) hPx.coerceIn(MIN_H, MAX_H) else MIN_H
    AndroidView(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .heightIn(min = target.dp, max = MAX_H.dp),
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(0)
                settings.javaScriptEnabled = true
                // mermaid.min.js arriva da assets: serve allowFileAccess, ma solo
                // per lo script (la pagina è caricata via loadData).
                settings.allowFileAccess = true
                settings.allowContentAccess = false
                settings.domStorageEnabled = false
                runCatching { settings.blockNetworkLoads = true } // widget offline-safe
                webViewClient = object : WebViewClient() {
                    // Il widget non naviga: qualsiasi link resta confinato.
                    override fun shouldOverrideUrlLoading(view: WebView, req: android.webkit.WebResourceRequest) = true
                }
                addJavascriptInterface(object {
                    @android.webkit.JavascriptInterface
                    fun postMessage(p: String) {
                        if (released.get()) return
                        if (p.startsWith("__h:")) {
                            val h = p.substring(4).toIntOrNull()
                            // Il callback JS arriva sulla UI thread della WebView:
                            // lo postiamo per aggiornare lo state Compose in sicurezza.
                            if (h != null && kotlin.math.abs(h - hPx) > 6) post { hPx = h }
                        } else if (p.isNotBlank()) {
                            post { onSend(p) }
                        }
                    }
                }, "hermesBridge")
            }
        },
        update = { wv ->
            if (wv.tag != pageHtml) {
                wv.tag = pageHtml
                wv.loadDataWithBaseURL(null, pageHtml, "text/html", "utf-8", null)
            }
        },
        onRelease = { wv ->
            released.set(true)
            runCatching { wv.destroy() }
        },
    )
}

/** Placeholder mentre il fence è ancora in streaming (block closed=false). */
@Composable
fun PendingRenderLabel(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text("  $text", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun hex(c: Color): String = String.format("#%06X", 0xFFFFFF and c.toArgb())

private val BRIDGE_SCRIPT = """
(function(){
  var bridge = window.hermesBridge;
  window.hermes = { send: function(t){ bridge.postMessage(String(t)); } };
  var last = 0;
  function report(){ var h = Math.ceil(document.documentElement.scrollHeight);
    if (Math.abs(h - last) > 6){ last = h; bridge.postMessage('__h:' + h); } }
  try { new ResizeObserver(report).observe(document.documentElement); } catch(e){}
  window.addEventListener('load', report); report();
  // I form senza JS esplicito diventano prompt: <form data-prompt="..."> o
  // default "Invia modulo: campo=valore,...".
  document.addEventListener('submit', function(e){
    e.preventDefault();
    var f = e.target, parts = [];
    new FormData(f).forEach(function(v,k){ parts.push(k + '=' + v); });
    bridge.postMessage((f.getAttribute('data-prompt') || 'Invia modulo') + ': ' + parts.join(', '));
  });
})();
"""

private fun widgetPage(body: String, fg: Color, dark: Boolean): String = buildString {
    append("<!doctype html><html><head><meta charset=\"utf-8\">")
    append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
    append("<style>:root{color-scheme:").append(if (dark) "dark" else "light").append("}")
    append("html,body{margin:0;padding:10px;background:transparent;color:")
    append(hex(fg)).append(";font:15px/1.45 system-ui,sans-serif}")
    append("button,input,select,textarea{font:inherit}")
    append("button{border-radius:8px;border:1px solid currentColor;background:transparent;padding:6px 12px;cursor:pointer}")
    append("</style></head><body>")
    append(body)
    append("<script>").append(BRIDGE_SCRIPT).append("</script></body></html>")
}

private fun htmlEscape(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private fun mermaidPage(source: String, dark: Boolean): String = buildString {
    append("<!doctype html><html><head><meta charset=\"utf-8\">")
    append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
    append("<style>html,body{margin:0;padding:8px;background:transparent}")
    append(".mermaid svg{max-width:100%;height:auto}</style>")
    append("<script src=\"file:///android_asset/mermaid/mermaid.min.js\"></script>")
    append("</head><body><div class=\"mermaid\">")
    append(htmlEscape(source))
    append("</div><script>mermaid.initialize({startOnLoad:true,theme:'")
    append(if (dark) "dark" else "neutral")
    append("',security:'strict'});")
    append("var last=0;function report(){var h=Math.ceil(document.documentElement.scrollHeight);")
    append("if(Math.abs(h-last)>6){last=h;window.hermesBridge.postMessage('__h:'+h);}}")
    append("try{new ResizeObserver(report).observe(document.documentElement);}catch(e){}")
    append("window.addEventListener('load',report);setTimeout(report,300);report();")
    append("</script></body></html>")
}
