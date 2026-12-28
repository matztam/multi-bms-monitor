package io.github.matztam.multibmsmonitor

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private var permitted by mutableStateOf(false)

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val ok = checkPermission()
        // After repeated denials Android shows no dialog any more; only the system page helps then.
        if (!ok && PERMISSIONS.none(::shouldShowRequestPermissionRationale)) startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
        )
        if (ok) vm.onVisible(true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        checkPermission()
        setContent {
            AppTheme {
                App(
                    vm = vm,
                    permitted = permitted,
                    onAskPermission = { askPermission.launch(PERMISSIONS) },
                    openOriginal = { type ->
                        type.originalApp?.let(packageManager::getLaunchIntentForPackage)?.let { i -> { startActivity(i) } }
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Up to Android 11 only scanning needs the permission, saved batteries connect without it.
        if (checkPermission() || Build.VERSION.SDK_INT < 31) vm.onVisible(true)
    }

    /** Screen off, app switched or closed: free the BMS right away. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) vm.onVisible(false)
    }

    private fun checkPermission(): Boolean {
        permitted = PERMISSIONS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        return permitted
    }

    private companion object {
        // Up to Android 11 there is no Bluetooth permission to ask for; scanning needs location instead.
        val PERMISSIONS =
            if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}
