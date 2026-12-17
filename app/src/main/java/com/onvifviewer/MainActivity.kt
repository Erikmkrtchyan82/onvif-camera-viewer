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
import com.onvifviewer.ui.AddCameraScreen
import com.onvifviewer.ui.AppTheme
import com.onvifviewer.ui.CameraListScreen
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
                            onEdit = { id -> nav.navigate("edit?cameraId=$id") },
                            onOpen = { id -> nav.navigate("live/$id") },
                        )
                    }
                    composable(
                        "edit?cameraId={cameraId}",
                        arguments = listOf(navArgument("cameraId") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        }),
                    ) { entry ->
                        AddCameraScreen(
                            cameraId = entry.arguments?.getString("cameraId"),
                            onDone = { nav.popBackStack() },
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
