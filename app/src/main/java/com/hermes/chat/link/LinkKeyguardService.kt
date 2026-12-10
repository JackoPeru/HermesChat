package com.hermes.chat.link

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Point
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Servizio di accessibilità usato solo dal flusso di sblocco: swipe sul
 * keyguard e tap delle cifre del PIN sui loro bounds (gli OEM non rendono le
 * cifre clickabili, ma rispondono a un tap reale alle coordinate). Stesso
 * approccio validato sul GM1900 da mcp-android.
 *
 * L'utente (o l'impianto via adb) deve abilitarlo in Impostazioni →
 * Accessibilità; finché non è attivo [INSTANCE] è null e lo sblocco risponde
 * con un esito chiuso onesto, mai un tentativo silenzioso.
 */
class LinkKeyguardService : AccessibilityService() {

    companion object {
        /** Istanza attiva, null finché il servizio non è connesso. */
        val INSTANCE = AtomicReference<LinkKeyguardService?>(null)

        fun isEnabled(context: android.content.Context): Boolean {
            val enabled = android.provider.Settings.Secure.getString(
                context.contentResolver, "enabled_accessibility_services",
            ) ?: return false
            return enabled.split(':').any { it.endsWith("com.hermes.chat.link.LinkKeyguardService") }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        INSTANCE.set(this)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        INSTANCE.compareAndSet(this, null)
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    fun screenSize(): Point {
        val manager = getSystemService(WINDOW_SERVICE) as? android.view.WindowManager
        val metrics = android.util.DisplayMetrics()
        if (manager != null) {
            @Suppress("DEPRECATION")
            manager.defaultDisplay.getRealMetrics(metrics)
        } else {
            metrics.widthPixels = resources.displayMetrics.widthPixels
            metrics.heightPixels = resources.displayMetrics.heightPixels
        }
        return Point(maxOf(1, metrics.widthPixels), maxOf(1, metrics.heightPixels))
    }

    /** Swipe sul keyguard (AOD → lockscreen → tastierino): il percorso normale
     *  di dispatch rifiuta gli schermi bloccati, questo no. */
    fun swipeOnKeyguard(x1: Long, y1: Long, x2: Long, y2: Long, durationMs: Long): Boolean =
        gesture(stroke(x1, y1, x2, y2, durationMs))

    /** Tap della cifra del PIN sui suoi bounds a schermo, prima nel pacchetto
     *  systemui, poi ovunque. Mai loggare la cifra. */
    fun tapKeyguardDigit(digit: String): Boolean {
        val center = onMainKeyguard {
            val root = rootInActiveWindow ?: return@onMainKeyguard null
            try {
                var target = findDigit(root, digit, scoped = true)
                if (target == null) target = findDigit(root, digit, scoped = false)
                if (target == null) return@onMainKeyguard null
                try {
                    val bounds = android.graphics.Rect()
                    target.getBoundsInScreen(bounds)
                    if (bounds.centerX() < 0 || bounds.centerY() < 0 ||
                        bounds.width() <= 0 || bounds.height() <= 0
                    ) {
                        return@onMainKeyguard null
                    }
                    intArrayOf(bounds.centerX(), bounds.centerY())
                } finally {
                    target.recycle()
                }
            } finally {
                root.recycle()
            }
        } ?: return false
        return gesture(stroke(center[0].toLong(), center[1].toLong(), center[0].toLong(), center[1].toLong(), 80))
    }

    private fun findDigit(
        node: AccessibilityNodeInfo?,
        digit: String,
        scoped: Boolean,
    ): AccessibilityNodeInfo? {
        node ?: return null
        val textMatches = node.text?.toString() == digit
        val scopeMatches = !scoped || node.packageName?.toString() == "com.android.systemui"
        if (textMatches && scopeMatches) return AccessibilityNodeInfo.obtain(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            try {
                findDigit(child, digit, scoped)?.let { return it }
            } finally {
                child?.recycle()
            }
        }
        return null
    }

    private fun stroke(x1: Long, y1: Long, x2: Long, y2: Long, durationMs: Long): GestureDescription {
        val path = Path()
        path.moveTo(x1.toFloat(), y1.toFloat())
        path.lineTo(x2.toFloat(), y2.toFloat())
        return GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
    }

    /** dispatchGesture è asincrono e va atteso: il chiamante lavora su un
     *  worker, quindi il latch qui è sicuro (mai dal main thread). */
    private fun gesture(description: GestureDescription): Boolean {
        check(Looper.myLooper() != Looper.getMainLooper()) { "gesture() non dal main thread" }
        val done = AtomicBoolean(false)
        val accepted = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        runCatching {
            dispatchGesture(description, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    done.set(true)
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    latch.countDown()
                }
            }, Handler(Looper.getMainLooper()))
        }.onSuccess { accepted.set(it) }.onFailure { return false }
        if (!accepted.get()) return false
        latch.await(3, TimeUnit.SECONDS)
        return done.get()
    }

    private fun <T> onMainKeyguard(block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val ref = AtomicReference<T>()
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                ref.set(block())
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        return ref.get()
    }
}
