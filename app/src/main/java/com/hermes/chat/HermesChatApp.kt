package com.hermes.chat

import android.app.Application
import coil.Coil
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.hermes.chat.update.AppUpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

data class AppRuntime(val client: GatewayClient, val config: AppConfig)

class HermesChatApp : Application(), AppUpdateManager.UpdateManagerProvider {

    lateinit var configStore: ConfigStore
        private set

    // Preferenze utente (invio con Enter, TTS auto, scala testo...): flow live.
    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()
    suspend fun saveSettings(s: AppSettings) {
        configStore.saveSettings(s)
        _settings.value = s
    }

    /**
     * Write-atomico: copia dal valore CORRENTE (non da uno snapshot vecchio).
     * Due toggle rapidi non si cancellano a vicenda.
     */
    /**
     * Lettura+scrittura serializzate da un Mutex: due update concorrenti (toggle autoTts +
     * switch bot, entrambi dalla UI) si sovrascriverebbero a vicenda su disco.
     * Il flow si aggiorna prima della persistenza: l'UI è subito coerente.
     */
    private val settingsMutex = Mutex()

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) = settingsMutex.withLock {
        val updated = _settings.value.let(transform)
        _settings.value = updated
        configStore.saveSettings(updated)
    }

    // Messaggio da inviare al primo avvio (test end-to-end: --es first_message).
    // StateFlow come i deep link: funziona anche su app già in foreground (onNewIntent).
    private val _pendingFirstMessage = MutableStateFlow<String?>(null)
    val pendingFirstMessage: StateFlow<String?> = _pendingFirstMessage.asStateFlow()
    fun submitFirstMessage(m: String?) { _pendingFirstMessage.value = m?.takeIf { it.isNotBlank() } }
    fun consumeFirstMessage() { _pendingFirstMessage.value = null }

    private val _pendingShare = MutableStateFlow<SharedContent?>(null)
    val pendingShare: StateFlow<SharedContent?> = _pendingShare.asStateFlow()
    fun submitShare(content: SharedContent) { _pendingShare.value = content }
    fun consumeShare() { _pendingShare.value = null }

    // Deep link pending: "new" oppure "session/<id>" (deep link hermeschat://).
    private val _pendingDeepLink = MutableStateFlow<String?>(null)
    val pendingDeepLink: StateFlow<String?> = _pendingDeepLink.asStateFlow()
    fun submitDeepLink(path: String?) { _pendingDeepLink.value = path?.takeIf { it.isNotBlank() } }
    fun consumeDeepLink() { _pendingDeepLink.value = null }

    lateinit var cacheStore: CacheStore
        private set
    private lateinit var updateManager: AppUpdateManager

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _runtime = MutableStateFlow<AppRuntime?>(null)
    val runtime: StateFlow<AppRuntime?> = _runtime.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        configStore = ConfigStore(this)
        cacheStore = CacheStore(filesDir)
        installAuthedImageLoader()
        updateManager = AppUpdateManager(this)
        updateManager.ensureBackgroundChecksConfigured()
        appScope.launch { _settings.value = configStore.loadSettings() }
        appScope.launch { refreshRuntime() }
    }

    suspend fun refreshRuntime() {
        val cfg = configStore.load()
        mediaToken = if (cfg.configured) cfg.token else null
        _runtime.value = if (cfg.configured) AppRuntime(GatewayClient(cfg), cfg) else null
    }

    // Immagini allegate nella history: il gateway le serve dal media proxy (/v1/media/...), che
    // risponde 401 senza Bearer. Il client Coil globale condivide il token già usato da GatewayClient.
    @Volatile private var mediaToken: String? = null

    private fun installAuthedImageLoader() {
        Coil.setImageLoader(object : ImageLoaderFactory {
            override fun newImageLoader(): ImageLoader =
                ImageLoader.Builder(this@HermesChatApp)
                    .okHttpClient {
                        OkHttpClient.Builder()
                            .addInterceptor { chain ->
                                val token = mediaToken
                                val request = chain.request()
                                if (token != null && request.url.encodedPath.contains("/v1/media/")) {
                                    chain.proceed(request.newBuilder()
                                        .header("Authorization", "Bearer $token").build())
                                } else {
                                    chain.proceed(request)
                                }
                            }
                            .build()
                    }
                    .components {
                        // Decodificatore animato nativo (ImageDecoder): GIF, WebP
                        // animati e APNG si muovono nel MediaCard e nel viewer a
                        // tutto schermo. Era il buco per cui un GIF era il primo
                        // frame fermo e l'unica via "animata" era il player video.
                        add(coil.decode.ImageDecoderDecoder.Factory())
                    }
                    .build()
        })
    }

    suspend fun saveConfig(base: String, token: String) {
        val oldBase = configStore.load().baseUrl
        try {
            configStore.save(base, token)
        } catch (e: IllegalArgumentException) {
            // URL malformato: la cache del gateway attuale NON si tocca.
            throw e
        } catch (e: Exception) {
            // DataStore può lanciare IOException: per la UI è un errore di salvataggio, non un crash.
            throw IllegalArgumentException("Salvataggio configurazione fallito: ${e.message}")
        }
        // La cache messaggi appartiene al gateway vecchio: cambiato host, è spazzatura.
        // Dopo il save riuscito (un URL con typo non deve distruggere la cache buona)
        // e su IO: clearAll fa deleteRecursively su centinaia di file, sulla Main era jank.
        if (oldBase.trimEnd('/') != base.trim().trimEnd('/')) {
            withContext(kotlinx.coroutines.Dispatchers.IO) { cacheStore.clearAll() }
        }
        refreshRuntime()
    }

    /** Cambia il bot attivo ("" = Hermes standard): ricostruisce il client /p/<profile>. */
    suspend fun saveBot(profile: String) {
        configStore.saveBot(profile)
        refreshRuntime()
    }

    override fun appUpdateManager(): AppUpdateManager = updateManager
}
