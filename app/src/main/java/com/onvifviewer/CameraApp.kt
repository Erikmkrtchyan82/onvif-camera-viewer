package com.onvifviewer

import android.app.Application
import com.onvifviewer.data.Camera
import com.onvifviewer.data.CameraRepository
import com.onvifviewer.data.SecretStore
import com.onvifviewer.onvif.OnvifClient
import com.onvifviewer.onvif.SubnetScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class CameraApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

/** Tiny manual DI container. */
class AppContainer(val app: Application) {
    private val baseHttp = OkHttpClient.Builder().retryOnConnectionFailure(false).build()

    val secrets = SecretStore(app)
    val repository = CameraRepository(app, secrets)
    val subnetScanner = SubnetScanner(baseHttp)

    /** Outlives screens; used for PTZ Stop so it's never cancelled by navigation. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun onvifClient(camera: Camera, passwordOverride: String? = null): OnvifClient {
        val t = camera.timeoutSeconds.toLong().coerceAtLeast(1)
        val http = baseHttp.newBuilder()
            .connectTimeout(t, TimeUnit.SECONDS)
            .readTimeout(t, TimeUnit.SECONDS)
            .writeTimeout(t, TimeUnit.SECONDS)
            .callTimeout(t * 2, TimeUnit.SECONDS)
            .build()
        return OnvifClient(
            http = http,
            host = camera.host,
            port = camera.port,
            username = camera.username,
            password = passwordOverride ?: repository.password(camera),
        )
    }
}
