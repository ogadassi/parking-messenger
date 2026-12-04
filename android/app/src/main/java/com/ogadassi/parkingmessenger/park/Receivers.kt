package com.ogadassi.parkingmessenger.park

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.ogadassi.parkingmessenger.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Bluetooth link to a phone/car went up or down. ACL broadcasts are exempt from Android's implicit-broadcast
 * ban, so this fires even when the app isn't running (needs the Nearby devices permission on Android 12+).
 */
class CarBluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val device: BluetoothDevice = (if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)) ?: return
        val address = device.address ?: return
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        ParkingFlow.onCarDisconnected(context.applicationContext, address)
                    } catch (e: Exception) {
                        AppLog.e(context, "Parking flow failed", e)
                    } finally {
                        pending.finish()
                    }
                }
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> ParkingFlow.onCarConnected(context.applicationContext, address)
        }
    }
}

/** "Send now" / "Don't send" / "Retry" buttons on the notification. */
class ParkingActionReceiver : BroadcastReceiver() {
    companion object {
        const val SEND_NOW = "com.ogadassi.parkingmessenger.SEND_NOW"
        const val DONT_SEND = "com.ogadassi.parkingmessenger.DONT_SEND"
        const val EXTRA_ID = "parkingId"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        when (intent.action) {
            SEND_NOW -> ParkingFlow.sendNow(context.applicationContext, id)
            DONT_SEND -> ParkingFlow.dontSend(context.applicationContext, id)
        }
    }
}
