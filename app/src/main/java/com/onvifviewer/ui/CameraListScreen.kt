package com.onvifviewer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WifiFind
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.onvifviewer.AppContainer
import com.onvifviewer.data.Camera
import com.onvifviewer.onvif.DeviceInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface CameraStatus {
    data object Checking : CameraStatus
    data class Online(val info: DeviceInfo) : CameraStatus
    data class Offline(val message: String) : CameraStatus
}

class CameraListViewModel(private val container: AppContainer) : ViewModel() {

    /** null until the saved list has loaded, so "No cameras yet" doesn't flash on start. */
    val cameras: StateFlow<List<Camera>?> = container.repository.cameras
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _status = MutableStateFlow<Map<String, CameraStatus>>(emptyMap())
    val status: StateFlow<Map<String, CameraStatus>> = _status.asStateFlow()

    private var checkJob: Job? = null

    init {
        viewModelScope.launch {
            container.repository.cameras.distinctUntilChanged().collect { check(it) }
        }
    }

    fun refresh() {
        viewModelScope.launch { check(container.repository.cameras.first()) }
    }

    fun delete(id: String) {
        viewModelScope.launch { container.repository.delete(id) }
    }

    /** Online/offline = a quick GetDeviceInformation per camera, in parallel. */
    private fun check(list: List<Camera>) {
        checkJob?.cancel()
        _status.value = list.associate { it.id to CameraStatus.Checking }
        checkJob = viewModelScope.launch {
            list.forEach { cam ->
                launch {
                    val s = try {
                        CameraStatus.Online(container.onvifClient(cam).getDeviceInformation())
                    } catch (e: Exception) {
                        e.rethrowIfCancellation()
                        CameraStatus.Offline(e.userMessage())
                    }
                    _status.update { it + (cam.id to s) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraListScreen(
    onAdd: () -> Unit,
    onScan: () -> Unit,
    onEdit: (String) -> Unit,
    onOpen: (String) -> Unit,
) {
    val vm = appViewModel { CameraListViewModel(it) }
    val cameras by vm.cameras.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<Camera?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cameras") },
                actions = {
                    IconButton(onClick = onScan) { Icon(Icons.Filled.WifiFind, "Find cameras on network") }
                    IconButton(onClick = vm::refresh) { Icon(Icons.Filled.Refresh, "Refresh status") }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAdd) { Icon(Icons.Filled.Add, "Add camera") }
        },
    ) { padding ->
        val cameras = cameras ?: return@Scaffold
        if (cameras.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(padding).padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "No cameras yet.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = onScan) {
                    Icon(Icons.Filled.WifiFind, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Find cameras on my network")
                }
                TextButton(onClick = onAdd) { Text("Add by IP address") }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(cameras, key = { it.id }) { cam ->
                    CameraRow(
                        camera = cam,
                        status = status[cam.id] ?: CameraStatus.Checking,
                        onClick = { onOpen(cam.id) },
                        onEdit = { onEdit(cam.id) },
                        onDelete = { pendingDelete = cam },
                    )
                }
            }
        }
    }

    pendingDelete?.let { cam ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete camera?") },
            text = { Text("Remove \"${cam.displayName}\" and its saved password from this phone.") },
            confirmButton = {
                TextButton(onClick = { vm.delete(cam.id); pendingDelete = null }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CameraRow(
    camera: Camera,
    status: CameraStatus,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(width = 80.dp, height = 52.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF1E1E1E)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Videocam, null, tint = Color(0xFF9E9E9E))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(camera.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(
                    "${camera.host}:${camera.port}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val (color, text) = when (status) {
                    CameraStatus.Checking -> Color(0xFF9E9E9E) to "Checking…"
                    is CameraStatus.Online -> Color(0xFF2E7D32) to
                        listOf("Online", status.info.model).filter { it.isNotBlank() }.joinToString(" · ")
                    is CameraStatus.Offline -> Color(0xFFC62828) to "Offline · ${status.message}"
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Edit") },
                        leadingIcon = { Icon(Icons.Filled.Edit, null) },
                        onClick = { menu = false; onEdit() },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete") },
                        leadingIcon = { Icon(Icons.Filled.Delete, null) },
                        onClick = { menu = false; onDelete() },
                    )
                }
            }
        }
    }
}
