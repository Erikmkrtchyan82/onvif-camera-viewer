package com.onvifviewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.onvifviewer.AppContainer
import com.onvifviewer.data.Camera
import com.onvifviewer.onvif.DeviceInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

sealed interface TestState {
    data object Idle : TestState
    data object Testing : TestState
    data class Success(val info: DeviceInfo) : TestState
    data class Failure(val message: String) : TestState
}

/** Values from a network scan to pre-fill a new camera with. */
data class CameraPrefill(val host: String? = null, val port: Int? = null, val name: String? = null)

class EditCameraViewModel(
    private val container: AppContainer,
    private val cameraId: String?,
    prefill: CameraPrefill = CameraPrefill(),
) : ViewModel() {
    private val repo = container.repository

    var name by mutableStateOf("")
    var host by mutableStateOf("")
    var port by mutableStateOf(Camera.DEFAULT_ONVIF_PORT.toString())
    var username by mutableStateOf("admin")
    var password by mutableStateOf("")
    var rtspOverTcp by mutableStateOf(false)
    var timeoutSeconds by mutableStateOf(Camera.DEFAULT_TIMEOUT_SECONDS.toString())
    var test by mutableStateOf<TestState>(TestState.Idle)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    val isEdit = cameraId != null
    private var existing: Camera? = null
    private var testJob: Job? = null

    init {
        prefill.host?.let { host = it }
        prefill.port?.let { port = it.toString() }
        prefill.name?.let { name = it }
        if (cameraId != null) viewModelScope.launch {
            repo.get(cameraId)?.let { c ->
                existing = c
                name = c.name; host = c.host; port = c.port.toString(); username = c.username
                rtspOverTcp = c.rtspOverTcp; timeoutSeconds = c.timeoutSeconds.toString()
            }
        }
    }

    /** Builds a Camera from the form, or sets [error] and returns null. */
    private fun buildCamera(): Camera? {
        val p = port.trim().toIntOrNull()
        val t = timeoutSeconds.trim().toIntOrNull()
        error = when {
            host.isBlank() -> "Enter the camera's IP address"
            host.trim().contains(' ') || host.contains('/') -> "IP address looks invalid"
            p == null || p !in 1..65535 -> "Port must be 1–65535"
            t == null || t !in 1..120 -> "Timeout must be 1–120 seconds"
            username.isBlank() -> "Enter a username"
            !isEdit && password.isEmpty() -> "Enter the password"
            else -> null
        }
        if (error != null) return null
        val id = existing?.id ?: repo.newId()
        return Camera(
            id = id,
            name = name.trim(),
            host = host.trim(),
            port = p!!,
            username = username.trim(),
            passwordAlias = existing?.passwordAlias ?: "cam_$id",
            rtspOverTcp = rtspOverTcp,
            timeoutSeconds = t!!,
        )
    }

    fun testConnection() {
        val cam = buildCamera() ?: return
        testJob?.cancel()
        test = TestState.Testing
        testJob = viewModelScope.launch {
            test = try {
                val pw = password.ifEmpty { null } // edit mode: blank = use stored
                TestState.Success(container.onvifClient(cam, pw).getDeviceInformation())
            } catch (e: Exception) {
                e.rethrowIfCancellation()
                TestState.Failure(e.userMessage())
            }
        }
    }

    fun save(onDone: () -> Unit) {
        val cam = buildCamera() ?: return
        viewModelScope.launch {
            repo.save(cam, password.ifEmpty { null })
            onDone()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddCameraScreen(cameraId: String?, onDone: () -> Unit, prefill: CameraPrefill = CameraPrefill()) {
    val vm = appViewModel(key = "edit-$cameraId-${prefill.host}") { EditCameraViewModel(it, cameraId, prefill) }
    var showPassword by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (vm.isEdit) "Edit camera" else "Add camera") },
                navigationIcon = {
                    IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                vm.name, { vm.name = it }, Modifier.fillMaxWidth(),
                label = { Text("Name (optional)") }, singleLine = true,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    vm.host, { vm.host = it }, Modifier.weight(2f),
                    label = { Text("IP address") }, singleLine = true,
                    placeholder = { Text("192.168.1.10") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(
                    vm.port, { vm.port = it.filter(Char::isDigit) }, Modifier.weight(1f),
                    label = { Text("ONVIF port") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            OutlinedTextField(
                vm.username, { vm.username = it }, Modifier.fillMaxWidth(),
                label = { Text("Username") }, singleLine = true,
            )
            OutlinedTextField(
                vm.password, { vm.password = it }, Modifier.fillMaxWidth(),
                label = { Text("Password") }, singleLine = true,
                placeholder = { if (vm.isEdit) Text("Leave blank to keep current") },
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            if (showPassword) "Hide password" else "Show password",
                        )
                    }
                },
            )
            OutlinedTextField(
                vm.timeoutSeconds, { vm.timeoutSeconds = it.filter(Char::isDigit) }, Modifier.fillMaxWidth(),
                label = { Text("Connection timeout (seconds)") }, singleLine = true,
                supportingText = { Text("Raise this for remote access over mobile data / Tailscale") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Stream over TCP")
                    Text(
                        "Try this if video stutters or won't start remotely",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(vm.rtspOverTcp, { vm.rtspOverTcp = it })
            }

            vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = vm::testConnection,
                    enabled = vm.test != TestState.Testing,
                    modifier = Modifier.weight(1f),
                ) {
                    if (vm.test == TestState.Testing) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("Test connection")
                }
                Button(onClick = { vm.save(onDone) }, modifier = Modifier.weight(1f)) { Text("Save") }
            }

            when (val t = vm.test) {
                is TestState.Success -> ResultCard(ok = true) {
                    Text("Connected", style = MaterialTheme.typography.titleSmall)
                    Text("Manufacturer: ${t.info.manufacturer}")
                    Text("Model: ${t.info.model}")
                    Text("Serial: ${t.info.serialNumber}")
                    if (t.info.firmwareVersion.isNotBlank()) Text("Firmware: ${t.info.firmwareVersion}")
                }
                is TestState.Failure -> ResultCard(ok = false) {
                    Text("Connection failed", style = MaterialTheme.typography.titleSmall)
                    Text(t.message)
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun ResultCard(ok: Boolean, content: @Composable () -> Unit) {
    val colors = if (ok) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    else CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    Card(Modifier.fillMaxWidth(), colors = colors) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
    }
}
