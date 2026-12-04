package com.hermes.chat

import android.app.Application
import com.hermes.chat.update.AppUpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class AppRuntime(val client: GatewayClient, val config: AppConfig)

class HermesChatApp : Application(), AppUpdateManager.UpdateManagerProvider {

    lateinit var configStore: ConfigStore
        private set

    // Messaggio da inviare al primo avvio (test end-to-end: --es first_message).
    var pendingFirstMessage: String? = null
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
        updateManager = AppUpdateManager(this)
        updateManager.ensureBackgroundChecksConfigured()
        appScope.launch { refreshRuntime() }
    }

    suspend fun refreshRuntime() {
        val cfg = configStore.load()
        _runtime.value = if (cfg.configured) AppRuntime(GatewayClient(cfg), cfg) else null
    }

    suspend fun saveConfig(base: String, token: String) {
        configStore.save(base, token)
        refreshRuntime()
    }

    override fun appUpdateManager(): AppUpdateManager = updateManager
}
