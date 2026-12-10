package com.hermes.chat

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Tempi del feed attività (GET /api/activity). Il gateway emette ISO-8601 CON
 * offset esplicito e a volte frazioni di secondo (verificato sul feed live del
 * 2026-12-11: "+01:00" sui cron attivi, "+00:00" su uno paused, microsecondi su
 * last_run_at). Ignorare l'offset significa etichette "tra N h" sballate di
 * esattamente la differenza di fuso: l'offset si legge. Un timestamp SENZA
 * offset si interpreta locale, come faceva il codice precedente; una forma
 * imprevedibile diventa null (nessuna etichetta inventata).
 */

/** ISO del gateway → epoch ms; null se il formato non è prevedibile. */
internal fun isoToMillis(s: String?): Long? {
    val t = s?.takeIf { it.length >= 16 && it[10] == 'T' } ?: return null
    return try {
        val rest = t.substring(16) // ":SS[.frac][offset]" oppure vuoto (timestamp naive)
        var i = 0
        if (rest.startsWith(":") && rest.length >= 3 && rest[1].isDigit() && rest[2].isDigit()) i = 3
        if (i < rest.length && rest[i] == '.') {
            i++
            while (i < rest.length && rest[i].isDigit()) i++
        }
        val off = rest.substring(i)
        val tz = when {
            off.isEmpty() -> null // senza offset: orario locale del dispositivo
            off == "Z" -> TimeZone.getTimeZone("UTC")
            Regex("[+-]\\d{2}:?\\d{2}").matches(off) ->
                // GMT accetta "+HH:MM"; normalizziamo il "+HHMM" compatto.
                TimeZone.getTimeZone("GMT" + if (off.length == 5) off.take(3) + ":" + off.takeLast(2) else off)
            else -> return null
        }
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.ROOT)
        if (tz != null) fmt.timeZone = tz
        fmt.parse(t.substring(0, 16))?.time
    } catch (_: Exception) {
        null
    }
}

/** "tra 2 h" / "tra 5 min" per un momento futuro; null se passato o imprevedibile. */
internal fun relFuture(iso: String?, now: Long): String? {
    val ms = isoToMillis(iso) ?: return null
    val delta = ms - now
    if (delta <= 0) return null
    val min = delta / 60_000
    return when {
        min < 1 -> "tra poco"
        min < 60 -> "tra $min min"
        min < 2880 -> "tra ${min / 60} h"
        else -> "tra ${min / 1440} g"
    }
}

/** "12 min fa" per un momento passato; null se futuro o imprevedibile. */
internal fun relPast(iso: String?, now: Long): String? {
    val ms = isoToMillis(iso) ?: return null
    val delta = now - ms
    if (delta < 0) return null
    val min = delta / 60_000
    return when {
        min < 1 -> "adesso"
        min < 60 -> "$min min fa"
        min < 1440 -> "${min / 60} h fa"
        else -> "${min / 1440} g fa"
    }
}
