package org.opentreadecg.app.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect

enum class BluetoothStatus { PERMISSION_NEEDED, BLOCKED_IN_SETTINGS, TURNED_OFF, READY }

/** [resolve] asks for whatever is missing. */
class BluetoothAccess(val status: BluetoothStatus, val resolve: () -> Unit)

private val bluetoothPermissions = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

private fun Context.hasBluetoothPermissions() = bluetoothPermissions.all {
    ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
}

private fun Context.isBluetoothOn() = getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

@Composable
fun rememberBluetoothAccess(): BluetoothAccess {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var granted by remember { mutableStateOf(context.hasBluetoothPermissions()) }
    var enabled by remember { mutableStateOf(context.isBluetoothOn()) }
    var blocked by rememberSaveable { mutableStateOf(false) }

    LifecycleStartEffect(context) {
        granted = context.hasBluetoothPermissions()
        enabled = context.isBluetoothOn()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                enabled = context.isBluetoothOn()
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onStopOrDispose { context.unregisterReceiver(receiver) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        // The notification answer is ignored on purpose: recording works without it.
        granted = context.hasBluetoothPermissions()
        blocked = !granted && bluetoothPermissions.none { activity?.shouldShowRequestPermissionRationale(it) == true }
    }
    val enableLauncher = rememberLauncherForActivityResult(StartActivityForResult()) {
        enabled = context.isBluetoothOn()
    }
    val status = when {
        !granted && blocked -> BluetoothStatus.BLOCKED_IN_SETTINGS
        !granted -> BluetoothStatus.PERMISSION_NEEDED
        !enabled -> BluetoothStatus.TURNED_OFF
        else -> BluetoothStatus.READY
    }
    return BluetoothAccess(status) {
        when (status) {
            BluetoothStatus.PERMISSION_NEEDED ->
                permissionLauncher.launch((bluetoothPermissions + Manifest.permission.POST_NOTIFICATIONS).toTypedArray())
            BluetoothStatus.BLOCKED_IN_SETTINGS -> context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
            )
            BluetoothStatus.TURNED_OFF -> enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            BluetoothStatus.READY -> Unit
        }
    }
}
