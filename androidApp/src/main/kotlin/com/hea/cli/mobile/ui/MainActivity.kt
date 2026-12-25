package com.hea.cli.mobile.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import androidx.window.layout.FoldingFeature
import com.hea.cli.mobile.interaction.AndroidActivityGateway

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()
    private lateinit var gateway: AndroidActivityGateway
    private var showingIntro by mutableStateOf(false)
    private var manualIntro = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        gateway = AndroidActivityGateway(this)
        model.attach(gateway)
        model.receiveConnection(intent)
        model.openTaskNotice(intent)
        if(intent?.action == com.hea.cli.mobile.task.AndroidTaskNotifications.OPEN_TASK) intent.action = null
        if (isFlashNas && savedInstanceState == null && intent?.action == android.content.Intent.ACTION_MAIN && intent?.data == null) {
            val preferences = getSharedPreferences("installation", MODE_PRIVATE)
            if (!preferences.getBoolean("brandIntroShown", false)) {
                preferences.edit().putBoolean("brandIntroShown", true).apply()
                showingIntro = android.animation.ValueAnimator.areAnimatorsEnabled()
            }
        }
        val windowInfo = WindowInfoTracker.getOrCreate(this).windowLayoutInfo(this)
        setContent {
            val layout by windowInfo.collectAsStateWithLifecycle<WindowLayoutInfo?>(initialValue = null)
            val folds = layout?.displayFeatures.orEmpty().filterIsInstance<FoldingFeature>()
            AppLanguageProvider(model) {
                Box(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalReplayOpening provides { manualIntro = true; showingIntro = true }) {
                        Box(if (showingIntro) Modifier.clearAndSetSemantics {} else Modifier) {
                            App(model, folds, gateway, showingIntro,
                                windowReported = layout != null, recreated = savedInstanceState != null)
                        }
                    }
                    if (showingIntro) FirstOpenMark(manualIntro, folds) {
                        showingIntro = false
                    }
                }
            }
        }
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        showingIntro = false
        setIntent(intent)
        model.receiveConnection(intent)
        model.openTaskNotice(intent)
        if(intent?.action == com.hea.cli.mobile.task.AndroidTaskNotifications.OPEN_TASK) intent.action = null
    }
    override fun onStart() { super.onStart(); model.foreground(true) }
    override fun onStop() { showingIntro = false; model.foreground(false); super.onStop() }
    override fun onDestroy() {
        model.detach(gateway)
        super.onDestroy()
    }
}
