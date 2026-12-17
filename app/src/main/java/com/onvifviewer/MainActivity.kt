package com.onvifviewer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import android.net.Uri
import com.onvifviewer.ui.AddCameraScreen
import com.onvifviewer.ui.AppTheme
import com.onvifviewer.ui.CameraListScreen
import com.onvifviewer.ui.CameraPrefill
import com.onvifviewer.ui.DiscoveryScreen
import com.onvifviewer.ui.LiveViewScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                val nav = rememberNavController()
                NavHost(navController = nav, startDestination = "list") {
                    composable("list") {
                        CameraListScreen(
                            onAdd = { nav.navigate("edit") },
                            onScan = { nav.navigate("discover") },
                            onEdit = { id -> nav.navigate("edit?cameraId=$id") },
                            onOpen = { id -> nav.navigate("live/$id") },
                        )
                    }
                    composable("discover") {
                        DiscoveryScreen(
                            onBack = { nav.popBackStack() },
                            onPick = { cam ->
                                val name = Uri.encode(cam.name ?: cam.hardware ?: "")
                                nav.navigate("edit?host=${Uri.encode(cam.host)}&port=${cam.port}&name=$name")
                            },
                        )
                    }
                    composable(
                        "edit?cameraId={cameraId}&host={host}&port={port}&name={name}",
                        arguments = listOf("cameraId", "host", "port", "name").map { arg ->
                            navArgument(arg) {
                                type = NavType.StringType
                                nullable = true
                                defaultValue = null
                            }
                        },
                    ) { entry ->
                        val args = entry.arguments
                        AddCameraScreen(
                            cameraId = args?.getString("cameraId"),
                            prefill = CameraPrefill(
                                host = args?.getString("host"),
                                port = args?.getString("port")?.toIntOrNull(),
                                name = args?.getString("name")?.takeIf { it.isNotBlank() },
                            ),
                            // After adding a discovered camera, go straight back to the list.
                            onDone = { if (!nav.popBackStack("list", inclusive = false)) nav.popBackStack() },
                        )
                    }
                    composable(
                        "live/{cameraId}",
                        arguments = listOf(navArgument("cameraId") { type = NavType.StringType }),
                    ) { entry ->
                        LiveViewScreen(
                            cameraId = entry.arguments?.getString("cameraId").orEmpty(),
                            onBack = { nav.popBackStack() },
                        )
                    }
                }
            }
        }
    }
}
