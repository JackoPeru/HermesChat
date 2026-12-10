package com.hermes.chat.link

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button

/**
 * Patina di sessione: identica a SessionVeil di mcp-android, voluta da Matteo
 * (2026-12-10) perché anche l'uso del telefono via Hermes Link deve essere
 * riconoscibile a schermo. Due overlay window:
 *  -onda celestina full-screen deliberatamente NON touchable: uno strato
 *   touchable ingoierebbe i gesti iniettati dall'agente;
 *  -pill "■ Stop" bottom-center, umana: interrompe la sessione subito.
 *
 * Si accende a ogni azione remota sul telefono (op eseguita, approvazione
 * richiesta, attack run completata) e sfuma [IDLE_MS] dopo l'ultima: l'agente
 * pensa tra un micro-passo e l'altro, la patina deve restare continua per
 * tutta l'attività. richiama [cancel] alla fine della sessione.
 *
 * richiamo fedeltà: senza "Disegna sopra altre app" la sessione funziona
 * esattamente come prima, senza indicatori ([canShow]).
 */
@SuppressLint("StaticFieldLeak") // le View sono singleton d'app, rimossi a ogni hide
object LinkVeil {
    private const val FRAME_MS = 200L
    private const val BASE_TINT = 0x143AA8C8.toInt()
    /** Glow celestini ai bordi, identici a mcp-android. */
    private val GLOW_COLORS = intArrayOf(0x4DB8D8.toInt(), 0x6FE3F0.toInt(), 0x2E7FD8.toInt(), 0x4DB8D8.toInt())
    private val GLOW_X = floatArrayOf(0.08f, 0.95f, 0.02f, 0.90f)
    private val GLOW_Y = floatArrayOf(0.10f, 0.05f, 0.90f, 0.85f)
    private val ORBIT_R = floatArrayOf(0.15f, 0.12f, 0.13f, 0.16f)
    private val ORBIT_T = floatArrayOf(5f, 7f, 10f, 6f)
    private val ORBIT_P0 = floatArrayOf(0f, 1.7f, 3.4f, 5.1f)

    /** Pausa dopo l'ultima azione remata prima dello spegnimento: lunga di
     *  proposito (l'agente pensa tra i passi), accorciabile solo dalla pill. */
    const val IDLE_MS = 90_000L

    /** Azione della pill Stop: la imposta il LinkViewModel (disconnessione). */
    @Volatile
    var onStopPressed: (() -> Unit)? = null

    private var veil: View? = null
    private var stopPill: View? = null
    private var generation = 0L
    private var wakeLock: PowerManager.WakeLock? = null

    /** Mostra ora la patina e programma lo spegnimento a [IDLE_MS] dall'ultima pulse. */
    fun pulse(context: Context) {
        val current: Long
        synchronized(this) { current = ++generation }
        show(context)
        holdScreen(context)
        try {
            Handler(Looper.getMainLooper()).postDelayed({
                synchronized(this) { if (current != generation) return@postDelayed }
                hide()
            }, IDLE_MS)
        } catch (_: RuntimeException) {
        }
    }

    /** Spegne subito (sessione terminata o stop umano). */
    fun cancel() {
        synchronized(this) { generation++ }
        hide()
    }

    fun canShow(context: Context): Boolean = try {
        Settings.canDrawOverlays(context)
    } catch (_: RuntimeException) {
        false
    }

    private fun show(context: Context) {
        // addView richiede il main thread; pulse arriva da thread WS/coroutine.
        val main = Looper.getMainLooper()
        if (Looper.myLooper() != main) {
            Handler(main).post { showNow(context) }
            return
        }
        showNow(context)
    }

    private fun showNow(context: Context) {
        synchronized(this) {
            if (veil != null && stopPill != null) return
            if (!canShow(context)) return
            try {
                val app = context.applicationContext
                val manager = app.getSystemService(WindowManager::class.java) ?: return
                if (veil == null) {
                    val params = WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                        PixelFormat.TRANSLUCENT,
                    )
                    val waves = SeaGlowView(app)
                    manager.addView(waves, params)
                    veil = waves
                }
                if (stopPill == null) {
                    val stop = Button(app)
                    stop.text = "■ Stop"
                    stop.contentDescription = "Interrompi subito l'agente"
                    stop.setTextColor(0xFFFFFFFF.toInt())
                    stop.textSize = 15f
                    stop.isAllCaps = false
                    val pill = GradientDrawable()
                    pill.setShape(GradientDrawable.RECTANGLE)
                    pill.cornerRadius = dp(app, 28f)
                    pill.setColor(0xDD101528.toInt())
                    pill.setStroke(dp(app, 2f).toInt(), 0xFF64DFC4.toInt())
                    stop.background = pill
                    val padH = dp(app, 28f).toInt()
                    val padV = dp(app, 12f).toInt()
                    stop.setPadding(padH, padV, padH, padV)
                    stop.setOnClickListener { onStopPressed?.invoke() }
                    val params = WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT,
                    )
                    params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    params.y = dp(app, 72f).toInt()
                    manager.addView(stop, params)
                    stopPill = stop
                }
            } catch (_: RuntimeException) {
                hide()
            }
            if (veil != null) holdScreen(context)
        }
    }

    private fun hide() {
        val pair: Array<View?>
        synchronized(this) {
            pair = arrayOf(veil, stopPill)
            veil = null
            stopPill = null
        }
        releaseScreen()
        val remove = Runnable {
            for (view in pair) {
                view ?: continue
                try {
                    val manager = view.context.getSystemService(WindowManager::class.java)
                    manager?.removeView(view)
                } catch (_: RuntimeException) {
                }
            }
        }
        val main = Looper.getMainLooper()
        if (Looper.myLooper() != main) {
            Handler(main).post(remove)
            return
        }
        remove.run()
    }

    /** Wake lock tenuto solo mentre gli indicatori sono a schermo (come
     *  mcp-android: il solo KEEP_SCREEN_ON non tiene la doze su ogni OEM). */
    private fun holdScreen(context: Context) {
        releaseScreen()
        synchronized(this) {
            if (veil == null) return
            try {
                val power = context.applicationContext.getSystemService(PowerManager::class.java)
                    ?: return
                wakeLock = power.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "hlk:veil",
                ).also { it.acquire(IDLE_MS + 60_000) }
            } catch (_: RuntimeException) {
                wakeLock = null
            }
        }
    }

    private fun releaseScreen() {
        synchronized(this) {
            wakeLock ?: return
            try {
                if (wakeLock!!.isHeld) wakeLock!!.release()
            } catch (_: RuntimeException) {
            } finally {
                wakeLock = null
            }
        }
    }

    private fun dp(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    /** Onda celestina: wash di base + glow radiali in orbita lenta ai bordi.
     *  Bitmap pre-renderizzati, ogni frame li muove e ne respira l'alpha. */
    private class SeaGlowView(context: Context) : View(context) {
        private val base = Paint().apply { color = BASE_TINT }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glows = Array(GLOW_COLORS.size) { glowBitmap(GLOW_COLORS[it]) }
        private val dst = RectF()
        private val frames = Handler(Looper.getMainLooper())
        private var time = 0f
        private val tick = object : Runnable {
            override fun run() {
                time += FRAME_MS / 1000f
                invalidate()
                frames.postDelayed(this, FRAME_MS)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            for (i in glows.indices) {
                if (glows[i] == null || glows[i].isRecycled) glows[i] = glowBitmap(GLOW_COLORS[i])
            }
            frames.post(tick)
        }

        override fun onDetachedFromWindow() {
            frames.removeCallbacks(tick)
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val width = width
            val height = height
            if (width <= 0 || height <= 0) return
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), base)
            val radius = minOf(width, height) * 0.62f
            val orbitBase = minOf(width, height).toFloat()
            for (i in glows.indices) {
                if (glows[i] == null || glows[i].isRecycled) continue
                val angle = ORBIT_P0[i] + time * (2 * Math.PI).toFloat() / ORBIT_T[i]
                val orbit = ORBIT_R[i] * orbitBase
                val cx = GLOW_X[i] * width + orbit * Math.cos(angle.toDouble()).toFloat()
                val cy = GLOW_Y[i] * height + orbit * Math.sin(angle.toDouble()).toFloat()
                val alpha = 0x50 + Math.round(0x1A * Math.sin((0.5 + 0.13 * i) * time + i).toFloat())
                glowPaint.alpha = alpha.coerceIn(0x28, 0x8C)
                dst.set(cx - radius, cy - radius, cx + radius, cy + radius)
                canvas.drawBitmap(glows[i], null, dst, glowPaint)
            }
        }

        private fun glowBitmap(color: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(GLOW_PX, GLOW_PX, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val red = color shr 16 and 0xFF
            val green = color shr 8 and 0xFF
            val blue = color and 0xFF
            paint.shader = RadialGradient(
                GLOW_PX / 2f, GLOW_PX / 2f, GLOW_PX / 2f,
                intArrayOf(
                    Color.argb(255, red, green, blue),
                    Color.argb(110, red, green, blue),
                    Color.argb(0, red, green, blue),
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, GLOW_PX.toFloat(), GLOW_PX.toFloat(), paint)
            return bitmap
        }

        companion object {
            private const val GLOW_PX = 256
        }
    }
}
