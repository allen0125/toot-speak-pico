package com.allen0125.tootspeak.spatial

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

class StudioApplication : Application() {
    internal val studio by lazy { Studio(this) }
    override fun onCreate() {
        super.onCreate()
        launch(::mainRoom)
    }

    private fun mainRoom(scope: SpatialAppScope) = with(scope) {
        DefaultWindowContainer { StudioWindow(studio) }
    }
}

class StudioActivity : SpatialLaunchActivity()

@Composable
private fun StudioWindow(studio: Studio) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { studio.import(it) }
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pending
        pending = null
        if (granted) action?.invoke()
        else studio.notice = "麦克风权限已关闭，可在系统设置中为 Toot Speak 开启。"
    }
    DisposableEffect(studio, owner) {
        studio.pick = { picker.launch(arrayOf("*/*")) }
        studio.withMic = { action ->
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) action()
            else {
                pending = action
                mic.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) studio.stop()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            studio.pick = null
            studio.withMic = null
            studio.stop()
        }
    }
    StudioRoom(studio)
}
