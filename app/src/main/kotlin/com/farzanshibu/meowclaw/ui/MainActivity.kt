package com.farzanshibu.meowclaw.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.farzanshibu.meowclaw.data.ThemeMode
import com.farzanshibu.meowclaw.graph
import com.farzanshibu.meowclaw.service.AgentService

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        graph.localModels.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val g = graph
        AgentService.sync(this)
        setContent {
            val settings by g.settings.settings.collectAsStateWithLifecycle()
            val dark = when (settings.theme) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }
            MeowClawTheme(dark) {
                val nav = rememberNavController()
                val start = remember { if (g.settings.current.onboardingCompleted) "home" else "onboarding" }
                NavHost(nav, startDestination = start) {
                    composable("onboarding") {
                        OnboardingScreen(onFinished = {
                            nav.navigate("home") { popUpTo("onboarding") { inclusive = true } }
                        })
                    }
                    composable("home") {
                        HomeScreen(
                            onOpenSettings = { nav.navigate("settings") },
                            onOpenHistory = { nav.navigate("history") },
                            onOpenLlamaModels = { nav.navigate("llama") },
                        )
                    }
                    composable("settings") {
                        SettingsScreen(
                            onBack = { nav.popBackStack() },
                            onOpenHistory = { nav.navigate("history") },
                            onOpenLlamaModels = { nav.navigate("llama") },
                        )
                    }
                    composable("history") { TaskHistoryScreen(onBack = { nav.popBackStack() }) }
                    composable("llama") { LlamaModelsScreen(onBack = { nav.popBackStack() }) }
                }
                SafetyGateDialog()
            }
        }
    }
}

@Composable
private fun SafetyGateDialog() {
    val context = LocalContext.current
    val g = context.graph
    val c = Brutal.colors
    val pending by g.safetyGate.pending.collectAsStateWithLifecycle()
    pending?.let { p ->
        AlertDialog(
            onDismissRequest = { /* do not dismiss without a choice */ },
            containerColor = c.paper,
            title = { Text(p.title, fontWeight = FontWeight.Black) },
            text = { Text(p.description, color = c.ink) },
            confirmButton = {
                TextButton(onClick = { g.safetyGate.approve() }) {
                    Text("CONFIRM", color = c.green, fontWeight = FontWeight.Black)
                }
            },
            dismissButton = {
                TextButton(onClick = { g.safetyGate.reject() }) {
                    Text("CANCEL", color = c.red, fontWeight = FontWeight.Black)
                }
            },
        )
    }
}
