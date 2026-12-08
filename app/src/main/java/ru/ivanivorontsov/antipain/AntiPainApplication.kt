package ru.ivanivorontsov.antipain

import android.app.Application
import android.content.Context
import android.os.Build
import org.lsposed.hiddenapibypass.HiddenApiBypass
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.configuration.ClientConfiguration

/**
 * Starts the embedded BlackBox virtual Android runtime.
 *
 * The engine runs inside Anti-Pain: no Android secondary user, ADB, Shizuku
 * or wireless debugging is needed.
 */
class AntiPainApplication : Application() {
    override fun attachBaseContext(base: Context) {
        // This runs in the main process and every BlackBox child process.
        // Exemptions must be installed before BlackBox performs hidden reflection.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                if (HiddenApiBypass.setHiddenApiExemptions("")) {
                    Log.i(TAG, "Hidden API bypass initialized before virtual-engine hooks")
                } else {
                    Log.e(TAG, "HiddenApiBypass.setHiddenApiExemptions returned false")
                }
            } catch (error: Throwable) {
                Log.e(TAG, "Hidden API bootstrap failed before virtual-engine hooks", error)
            }
        }
        super.attachBaseContext(base)
        runCatching {
            BlackBoxCore.get().doAttachBaseContext(
                base,
                object : ClientConfiguration() {
                    override fun getHostPackageName(): String = base.packageName
                },
            )
        }.onFailure {
            EngineRuntime.initializationError = it.message ?: it.javaClass.simpleName
            Log.e(TAG, "Virtual runtime attach failed", it)
        }
    }

    override fun onCreate() {
        super.onCreate()
        runCatching {
            BlackBoxCore.get().doCreate()
            EngineRuntime.initialized = true
            EngineRuntime.initializationError = null
        }.onFailure {
            EngineRuntime.initializationError = it.message ?: it.javaClass.simpleName
            Log.e(TAG, "Virtual runtime initialization failed", it)
        }
    }

    private companion object {
        const val TAG = "AntiPainRuntime"
    }
}

internal object EngineRuntime {
    @Volatile
    var initialized: Boolean = false

    @Volatile
    var initializationError: String? = null
}
