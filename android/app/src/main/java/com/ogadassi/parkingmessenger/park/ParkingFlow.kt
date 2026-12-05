package com.ogadassi.parkingmessenger.park

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.Location
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.ogadassi.parkingmessenger.data.Store
import com.ogadassi.parkingmessenger.util.AppLog
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * The parking story: the car's Bluetooth drops → grab the spot → wait N minutes (cancelled if the car
 * reconnects) → send the WhatsApp through the PC service.
 *
 * Parking statuses: waiting · sending · sent · partial · failed · skipped · cancelled · paused · no_recipients · no_location
 */
object ParkingFlow {

    /** Called from the Bluetooth receiver when a saved car disconnects (engine off). */
    suspend fun onCarDisconnected(ctx: Context, btAddress: String) {
        val data = Store.read(ctx)
        val car = Store.carByAddress(data, btAddress) ?: return
        val carId = car.getString("id")
        // Some cars drop and re-drop the link: one parking per minute is plenty
        val recent = Store.parkingsOfCar(data, carId).firstOrNull()
        if (recent != null && System.currentTimeMillis() - recent.optLong("time") < 60_000) return

        val settings = Store.settings(data)
        val location = currentLocation(ctx)
        val recipients = car.optJSONArray("recipientIds") ?: JSONArray()
        val waitMin = settings.optInt("waitMinutes", 3).coerceIn(0, 30)
        val now = System.currentTimeMillis()
        val status = when {
            location == null -> "no_location"
            settings.optBoolean("paused") -> "paused"
            recipients.length() == 0 -> "no_recipients"
            else -> "waiting"
        }
        val parking = JSONObject()
            .put("id", Store.newId())
            .put("carId", carId)
            .put("carName", car.optString("name"))
            .put("time", now)
            .put("status", status)
            .put("recipientIds", JSONArray(recipients.toString()))
            .put("sendAt", now + waitMin * 60_000L)
        if (location != null) {
            parking.put("lat", location.latitude).put("lng", location.longitude).put("accuracy", location.accuracy.toDouble())
        }
        Store.update(ctx) { insertFirst(it, parking) }
        AppLog.i(ctx, "Parked ${car.optString("name")}: $status")

        val id = parking.getString("id")
        if (location != null) enqueue(ctx, id, SendWorker.MODE_ADDRESS, 0)
        if (status == "waiting") enqueue(ctx, id, SendWorker.MODE_SEND, waitMin * 60L)
        Notifier.showParking(ctx, id)
    }

    /** The car came back on: a short stop, not a parking. Cancel what is still waiting. */
    fun onCarConnected(ctx: Context, btAddress: String) {
        val data = Store.read(ctx)
        val car = Store.carByAddress(data, btAddress) ?: return
        val waiting = Store.parkingsOfCar(data, car.getString("id")).filter { it.optString("status") == "waiting" }
        if (waiting.isEmpty()) return
        waiting.forEach {
            WorkManager.getInstance(ctx).cancelUniqueWork(workName(it.getString("id"), SendWorker.MODE_SEND))
            Notifier.cancel(ctx, it.getString("id"))
        }
        Store.update(ctx) { d ->
            waiting.forEach { w -> Store.parking(d, w.getString("id"))?.put("status", "cancelled")?.put("note", "drove again") }
        }
        AppLog.i(ctx, "Car ${car.optString("name")} reconnected: cancelled ${waiting.size} waiting message(s)")
    }

    fun sendNow(ctx: Context, parkingId: String) {
        val updated = Store.update(ctx) { d ->
            Store.parking(d, parkingId)?.let { p ->
                if (p.optString("status") in RESENDABLE) {
                    p.put("status", "waiting").put("sendAt", System.currentTimeMillis())
                    p.remove("error"); p.remove("retryUntil")   // a manual send starts a fresh retry window
                }
            }
        }
        if (Store.parking(updated, parkingId)?.optString("status") == "waiting") {
            enqueue(ctx, parkingId, SendWorker.MODE_SEND, 0, ExistingWorkPolicy.REPLACE)
            Notifier.showParking(ctx, parkingId)
        }
    }

    fun dontSend(ctx: Context, parkingId: String) {
        WorkManager.getInstance(ctx).cancelUniqueWork(workName(parkingId, SendWorker.MODE_SEND))
        Store.update(ctx) { d ->
            Store.parking(d, parkingId)?.let { if (it.optString("status") == "waiting") it.put("status", "skipped") }
        }
        Notifier.cancel(ctx, parkingId)
    }

    /** Settings → "Send test message": the whole chain with your current spot, to one person, right now. */
    suspend fun sendTest(ctx: Context, personId: String): String? {
        val location = currentLocation(ctx) ?: return "Couldn't get your location"
        val parking = JSONObject()
            .put("id", Store.newId())
            .put("carId", "")
            .put("carName", "בדיקה")
            .put("test", true)
            .put("time", System.currentTimeMillis())
            .put("status", "waiting")
            .put("recipientIds", JSONArray().put(personId))
            .put("sendAt", System.currentTimeMillis())
            .put("lat", location.latitude).put("lng", location.longitude).put("accuracy", location.accuracy.toDouble())
        Store.update(ctx) { insertFirst(it, parking) }
        enqueue(ctx, parking.getString("id"), SendWorker.MODE_SEND, 0)
        return null
    }

    fun deleteParking(ctx: Context, parkingId: String) {
        WorkManager.getInstance(ctx).cancelUniqueWork(workName(parkingId, SendWorker.MODE_SEND))
        Notifier.cancel(ctx, parkingId)
        Store.update(ctx) { d ->
            val arr = d.getJSONArray("parkings")
            Store.indexOf(arr, parkingId).takeIf { it >= 0 }?.let { arr.remove(it) }
        }
    }

    private val RESENDABLE = setOf("waiting", "failed", "partial", "skipped", "cancelled", "paused", "no_recipients")

    private fun insertFirst(d: JSONObject, parking: JSONObject) {
        val old = d.getJSONArray("parkings")
        val fresh = JSONArray().put(parking)
        for (i in 0 until old.length()) if (old.getJSONObject(i).optString("id") != parking.optString("id")) fresh.put(old.get(i))
        d.put("parkings", fresh)
    }

    fun workName(parkingId: String, mode: String) = "$mode-$parkingId"

    private fun enqueue(ctx: Context, parkingId: String, mode: String, delaySec: Long, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        val req = OneTimeWorkRequestBuilder<SendWorker>()
            .setInputData(workDataOf(SendWorker.KEY_ID to parkingId, SendWorker.KEY_MODE to mode))
            .setInitialDelay(delaySec, TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            // Linear: retries 1, 2, 3… min apart, so a PC that comes back is caught within minutes, not an hour
            .setBackoffCriteria(BackoffPolicy.LINEAR, 60, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(workName(parkingId, mode), policy, req)
    }

    // ---------- location & address ----------

    /** A fresh fix if one comes within 8 s (the receiver has ~10 s), else the last known one. */
    @SuppressLint("MissingPermission")
    suspend fun currentLocation(ctx: Context): Location? {
        val client = LocationServices.getFusedLocationProviderClient(ctx)
        return try {
            val fresh = withTimeoutOrNull(8_000) {
                suspendCancellableCoroutine<Location?> { cont ->
                    val cts = CancellationTokenSource()
                    client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
                        .addOnSuccessListener { cont.resume(it) }
                        .addOnFailureListener { cont.resume(null) }
                    cont.invokeOnCancellation { cts.cancel() }
                }
            }
            fresh ?: suspendCancellableCoroutine { cont ->
                client.lastLocation.addOnSuccessListener { cont.resume(it) }.addOnFailureListener { cont.resume(null) }
            }
        } catch (e: SecurityException) {
            AppLog.e(ctx, "No location permission", e)
            null
        }
    }

    /** Hebrew street address, e.g. "הרצל 12, רמת גן". */
    @Suppress("DEPRECATION")
    fun address(ctx: Context, lat: Double, lng: Double): String? {
        if (!Geocoder.isPresent()) return null
        return runCatching {
            val a = Geocoder(ctx, Locale.forLanguageTag("he-IL")).getFromLocation(lat, lng, 1)?.firstOrNull() ?: return null
            val street = listOfNotNull(a.thoroughfare, a.subThoroughfare).joinToString(" ").ifBlank { null }
            val city = a.locality ?: a.subAdminArea
            listOfNotNull(street, city).joinToString(", ").ifBlank { a.getAddressLine(0) }
        }.getOrNull()
    }
}
