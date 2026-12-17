package com.onvifviewer.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.onvifviewer.AppContainer
import com.onvifviewer.CameraApp
import com.onvifviewer.onvif.OnvifException
import kotlin.coroutines.cancellation.CancellationException

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
inline fun <reified VM : ViewModel> appViewModel(
    key: String? = null,
    crossinline create: (AppContainer) -> VM,
): VM {
    val container = (LocalContext.current.applicationContext as CameraApp).container
    return viewModel(key = key, factory = viewModelFactory { initializer { create(container) } })
}

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Rethrows cancellation so coroutines stay cancellable when we catch broadly. */
fun Throwable.rethrowIfCancellation() {
    if (this is CancellationException) throw this
}

/** Human-readable error text that distinguishes network trouble from credential trouble. */
fun Throwable.userMessage(): String = when (this) {
    is OnvifException.Unreachable -> message ?: "Camera unreachable"
    is OnvifException.AuthFailed -> "Wrong username or password (camera said: $reason)"
    is OnvifException.SoapFault ->
        "Camera rejected the request: $reason — usually wrong credentials or an unsupported command"
    is OnvifException.HttpError -> message ?: "HTTP error $code"
    is OnvifException.Malformed -> "Unexpected camera response: $message"
    is IllegalArgumentException -> "Invalid address: ${message ?: "check IP and port"}"
    else -> message ?: javaClass.simpleName
}
