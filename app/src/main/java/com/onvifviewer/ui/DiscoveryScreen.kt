package com.onvifviewer.ui

import android.content.Context
import android.net.wifi.WifiManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.onvifviewer.AppContainer
import com.onvifviewer.onvif.DiscoveredCamera
import com.onvifviewer.onvif.LocalNetwork
import com.onvifviewer.onvif.WsDiscovery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DiscoveryUi(
    val scanning: Boolean = false,
    val networks: List<String> = emptyList(),
    val scanned: Int = 0,
    val total: Int = 0,
    val found: List<DiscoveredCamera> = emptyList(),
    val error: String? = null,
)

class DiscoveryViewModel(private val container: AppContainer) : ViewModel() {

    private val _ui = MutableStateFlow(DiscoveryUi())
    val ui: StateFlow<DiscoveryUi> = _ui.asStateFlow()

    /** Hosts already saved, so results can be marked "Added". */
    val savedHosts: StateFlow<Set<String>> = container.repository.cameras
        .map { list -> list.map { it.host.trim() }.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    private var job: Job? = null

    init {
        scan()
    }

    fun scan() {
        job?.cancel()
        job = viewModelScope.launch {
            val networks = withContext(Dispatchers.IO) { runCatching { LocalNetwork.current() }.getOrDefault(emptyList()) }
            if (networks.isEmpty()) {
                _ui.value = DiscoveryUi(error = "Not connected to a local network. Join the cameras' Wi-Fi and scan again.")
                return@launch
            }
            val hosts = networks.flatMap { it.scanHosts() }.distinct()
            _ui.value = DiscoveryUi(
                scanning = true,
                networks = networks.map { "${it.cidr} (${it.interfaceName})" }.distinct(),
                total = hosts.size,
            )

            val lock = acquireMulticastLock()
            try {
                coroutineScope {
                    // WS-Discovery and the subnet scan run side by side; results merge by host.
                    launch {
                        networks.forEach { net ->
                            try {
                                WsDiscovery.probe(net).forEach(::add)
                            } catch (e: Exception) {
                                e.rethrowIfCancellation()
                            }
                        }
                    }
                    container.subnetScanner.scan(hosts, onProgress = { done, _ ->
                        _ui.update { it.copy(scanned = maxOf(it.scanned, done)) }
                    }).collect(::add)
                }
            } finally {
                runCatching { lock?.release() }
            }
        }
        val thisJob = job
        thisJob?.invokeOnCompletion { if (job === thisJob) _ui.update { it.copy(scanning = false) } }
    }

    private fun add(cam: DiscoveredCamera) = _ui.update { s ->
        val existing = s.found.firstOrNull { it.host == cam.host }
        val merged = existing?.mergedWith(cam) ?: cam
        val list = (s.found.filterNot { it.host == cam.host } + merged).sortedBy { ipSortKey(it.host) }
        s.copy(found = list)
    }

    private fun acquireMulticastLock(): WifiManager.MulticastLock? = runCatching {
        val wifi = container.app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifi.createMulticastLock("onvif-discovery").apply { setReferenceCounted(false); acquire() }
    }.getOrNull()

    private fun ipSortKey(ip: String): Long =
        ip.split('.').mapNotNull { it.toIntOrNull() }.fold(0L) { acc, p -> acc * 256 + p }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoveryScreen(onBack: () -> Unit, onPick: (DiscoveredCamera) -> Unit) {
    val vm = appViewModel { DiscoveryViewModel(it) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val saved by vm.savedHosts.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Find cameras") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    IconButton(onClick = vm::scan, enabled = !ui.scanning) { Icon(Icons.Filled.Refresh, "Scan again") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when {
                    ui.error != null -> Text(ui.error!!, color = MaterialTheme.colorScheme.error)
                    ui.scanning -> {
                        Text("Scanning ${ui.networks.joinToString()} · ${ui.scanned}/${ui.total} addresses")
                        LinearProgressIndicator(
                            progress = { if (ui.total == 0) 0f else ui.scanned.toFloat() / ui.total },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    else -> Text(
                        "Scanned ${ui.networks.joinToString()} · found ${ui.found.size} " +
                            if (ui.found.size == 1) "camera" else "cameras",
                    )
                }
                Text(
                    "Uses ONVIF discovery plus a check of ports ${com.onvifviewer.onvif.SubnetScanner.DEFAULT_PORTS.joinToString()} on every address.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!ui.scanning && ui.error == null && ui.found.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "No ONVIF cameras found.\nCheck the phone is on the same Wi-Fi as the cameras, " +
                            "or add one manually by IP.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(ui.found, key = { it.host }) { cam ->
                    val added = cam.host in saved
                    FoundRow(cam, added, onClick = { if (!added) onPick(cam) })
                }
            }
        }
    }
}

@Composable
private fun FoundRow(cam: DiscoveredCamera, added: Boolean, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(enabled = !added, onClick = onClick)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(width = 56.dp, height = 40.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1E1E1E)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Videocam, null, tint = Color(0xFF9E9E9E)) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    listOfNotNull(cam.name, cam.hardware).distinct().joinToString(" · ").ifBlank { "ONVIF camera" },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text("${cam.host}:${cam.port}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    listOfNotNull(
                        "ONVIF discovery".takeIf { cam.viaWsDiscovery },
                        "port scan".takeIf { cam.viaPortScan },
                    ).joinToString(" + "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (added) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null, tint = Color(0xFF2E7D32), modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Added", style = MaterialTheme.typography.labelMedium)
                }
            } else {
                Text("Add", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
