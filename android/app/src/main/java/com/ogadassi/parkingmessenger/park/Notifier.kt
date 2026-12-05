package com.ogadassi.parkingmessenger.park

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.ogadassi.parkingmessenger.MainActivity
import com.ogadassi.parkingmessenger.R
import com.ogadassi.parkingmessenger.data.Store
import org.json.JSONArray

object Notifier {
    private const val CHANNEL = "parking"
    private const val COLOR = 0xFF4CD964.toInt()

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Parking", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "When you park, and whether the WhatsApp went out"
                }
            )
        }
    }

    private fun notifId(parkingId: String) = parkingId.hashCode()

    fun cancel(ctx: Context, parkingId: String) = NotificationManagerCompat.from(ctx).cancel(notifId(parkingId))

    fun showParking(ctx: Context, parkingId: String) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        ensureChannel(ctx)
        val data = Store.read(ctx)
        val p = Store.parking(data, parkingId) ?: return
        val names = Store.people(data, p.optJSONArray("recipientIds") ?: JSONArray()).joinToString(", ") { it.optString("name") }
        val car = p.optString("carName")
        val where = p.optString("address").ifBlank { null }
        val minutesLeft = ((p.optLong("sendAt") - System.currentTimeMillis()) / 60_000.0).let { Math.ceil(it).toInt() }.coerceAtLeast(0)

        val b = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_car)
            .setColor(COLOR)
            .setContentIntent(openApp(ctx))
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)

        when (p.optString("status")) {
            "waiting" -> {
                val title = if (p.optBoolean("test")) "Sending test message" else "Parked · $car"
                val text = if (p.has("error")) "${retryReason(p.optString("error"))} · keeps trying to send to $names" else
                    if (minutesLeft <= 0) "Sending to $names…" else "Sending to $names in $minutesLeft min"
                b.setContentTitle(title).setContentText(text)
                    .setOngoing(false)
                    .addAction(0, "Send now", action(ctx, ParkingActionReceiver.SEND_NOW, parkingId))
                    .addAction(0, "Don't send", action(ctx, ParkingActionReceiver.DONT_SEND, parkingId))
            }
            "sending" -> b.setContentTitle("Parked · $car").setContentText("Sending to $names…")
            "sent" -> b.setContentTitle("Sent to $names ✓").setContentText(where ?: car)
                .setPriority(NotificationCompat.PRIORITY_LOW).setSilent(true)
            "partial", "failed" -> b.setContentTitle(if (p.optString("status") == "partial") "Sent to some people only" else "Couldn't send to $names")
                .setContentText(p.optString("error"))
                .setStyle(NotificationCompat.BigTextStyle().bigText(p.optString("error")))
                .addAction(0, "Retry", action(ctx, ParkingActionReceiver.SEND_NOW, parkingId))
            "paused" -> b.setContentTitle("Parked · $car").setContentText("Auto-send is paused · spot saved")
                .setPriority(NotificationCompat.PRIORITY_LOW).setSilent(true)
                .addAction(0, "Send anyway", action(ctx, ParkingActionReceiver.SEND_NOW, parkingId))
            "no_recipients" -> b.setContentTitle("Parked · $car").setContentText("Spot saved · nobody is set to get this car's messages")
                .setPriority(NotificationCompat.PRIORITY_LOW).setSilent(true)
            "no_location" -> b.setContentTitle("Parked · $car").setContentText("Couldn't get the location. Check location permission (Allow all the time).")
            else -> { cancel(ctx, parkingId); return }
        }
        runCatching { NotificationManagerCompat.from(ctx).notify(notifId(parkingId), b.build()) }
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun action(ctx: Context, what: String, parkingId: String) = PendingIntent.getBroadcast(
        ctx, (what + parkingId).hashCode(),
        Intent(ctx, ParkingActionReceiver::class.java).setAction(what).putExtra(ParkingActionReceiver.EXTRA_ID, parkingId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Short reason for a retrying send, matching the app's chip: the PC is the usual culprit, not the phone. */
    fun retryReason(error: String): String = when {
        error.contains("offline", ignoreCase = true) -> "PC is offline"
        else -> "No connection"
    }
}
