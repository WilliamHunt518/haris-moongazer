package org.haris.dji

import android.app.Application
import android.content.Context
import android.util.Log
import dji.v5.common.error.IDJIError
import dji.v5.common.register.DJISDKInitEvent
import dji.v5.common.register.InitSettings
import dji.v5.common.register.SDKLinKMode
import dji.v5.manager.SDKManager
import dji.v5.manager.interfaces.SDKManagerCallback

/** Starts the DJI SDK and registers the app key, as DJI's own sample does (MSDKManagerVM). */
class HarisDjiApp : Application() {

    companion object {
        @Volatile var registered = false
        @Volatile var sdkStatus = "Starting DJI SDK"
        @Volatile var productConnected = false
    }

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        // Required by MSDK v5 before anything else
        com.cySdkyc.clx.Helper.install(this)
    }

    override fun onCreate() {
        super.onCreate()
        SDKManager.getInstance().init(this, InitSettings(SDKLinKMode.LOCAL), object : SDKManagerCallback {
            override fun onRegisterSuccess() { registered = true; sdkStatus = "DJI app key accepted" }
            override fun onRegisterFailure(error: IDJIError) { sdkStatus = "DJI registration failed: $error" }
            override fun onProductDisconnect(productId: Int) { productConnected = false }
            override fun onProductConnect(productId: Int) { productConnected = true }
            override fun onProductChanged(productId: Int) {}
            override fun onInitProcess(event: DJISDKInitEvent, totalProcess: Int) {
                if (event == DJISDKInitEvent.INITIALIZE_COMPLETE) {
                    sdkStatus = "Registering DJI app key (needs internet once)"
                    SDKManager.getInstance().registerApp()
                }
            }
            @Deprecated("Deprecated in DJI's interface")
            override fun onDatabaseDownloadProgress(current: Long, total: Long) {}
        })
        Log.i("HARIS", "DJI SDK init requested")
    }
}
