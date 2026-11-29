package io.github.acrylicus.bettersuspend.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import io.github.acrylicus.bettersuspend.data.Store
import io.github.acrylicus.bettersuspend.root.ShizukuBackend
import io.github.acrylicus.bettersuspend.service.SuspendService
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {
    private val model: Model by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent { BetterSuspendTheme { App(model, ::requestShizuku) } }
    }

    override fun onResume() {
        super.onResume()
        // The service may have been stopped (force-stopped by a cleaner, killed); opening the app
        // brings it back while BetterSuspend is switched on.
        if (Store.of(this).config.value.enabled) SuspendService.start(this)
    }

    private fun requestShizuku() {
        if (ShizukuBackend.running() && !ShizukuBackend.granted()) Shizuku.requestPermission(2)
    }
}
