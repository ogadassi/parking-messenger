package com.ogadassi.parkingmessenger.park

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ogadassi.parkingmessenger.data.MessageTemplate
import com.ogadassi.parkingmessenger.data.Store
import com.ogadassi.parkingmessenger.net.ServerClient
import com.ogadassi.parkingmessenger.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** MODE_ADDRESS looks up the street address; MODE_SEND sends the WhatsApp once the wait is over. */
class SendWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    companion object {
        const val KEY_ID = "parkingId"
        const val KEY_MODE = "mode"
        const val MODE_ADDRESS = "address"
        const val MODE_SEND = "send"
        /** How long to keep retrying when the phone or the PC is offline, counted from the first try. */
        const val RETRY_WINDOW_MS = 2 * 60 * 60_000L
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val id = inputData.getString(KEY_ID) ?: return@withContext Result.success()
        val parking = Store.parking(Store.read(ctx), id) ?: return@withContext Result.success()

        ensureAddress(ctx, parking)
        if (inputData.getString(KEY_MODE) != MODE_SEND) return@withContext Result.success()
        if (parking.optString("status") !in setOf("waiting", "sending")) return@withContext Result.success()

        val client = ServerClient.from(ctx) ?: return@withContext finish(ctx, id, "failed", "Server not set up (Settings → PC server)")
        val data = Store.read(ctx)
        val people = Store.people(data, parking.optJSONArray("recipientIds") ?: JSONArray())
        if (people.isEmpty()) return@withContext finish(ctx, id, "no_recipients", null)

        setStatus(ctx, id, "sending")
        val p = Store.parking(Store.read(ctx), id) ?: return@withContext Result.success()
        val date = Date(p.optLong("time"))
        var text = MessageTemplate.render(
            Store.settings(data).optString("template", Store.DEFAULT_TEMPLATE),
            p.optString("carName"),
            p.optString("address").ifBlank { null },
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(date),
            SimpleDateFormat("d.M", Locale.getDefault()).format(date),
        )
        val settings = Store.settings(data)
        val format = settings.optString("messageFormat", "separate")
        val hasPin = p.has("lat") && p.has("lng")
        val testTag = if (p.optBoolean("test")) "🧪 הודעת בדיקה מ-Parking Messenger\n" else ""
        text = testTag + text

        // The server sends "text" as a chat message and a pin labelled "place" over "address".
        // Pin only: no text, the pin carries the car's name. One message: the text goes on the pin itself.
        // Without a location there is no pin, so the text is always sent as text.
        var place = p.optString("carName")
        var address = p.optString("address")
        if (hasPin && format == "pin") {
            place = testTag + place
            text = ""
        } else if (hasPin && format == "combined") {
            place = text
            if (settings.optString("template").contains("{address}")) address = "" // already in the text
            text = ""
        }

        val body = JSONObject()
            .put("recipients", JSONArray().apply { people.forEach { put(JSONObject().put("name", it.optString("name")).put("phone", it.optString("phone"))) } })
            .put("text", text)
            .put("lat", p.optDouble("lat"))
            .put("lng", p.optDouble("lng"))
            .put("place", place)
            .put("address", address)

        try {
            val res = client.send(body)
            val results = res.optJSONArray("results") ?: JSONArray()
            val okNames = mutableListOf<String>()
            val errors = mutableListOf<String>()
            for (i in 0 until results.length()) results.getJSONObject(i).let {
                if (it.optBoolean("ok")) okNames += it.optString("name") else errors += "${it.optString("name")}: ${it.optString("error")}"
            }
            val status = when {
                errors.isEmpty() -> "sent"
                okNames.isEmpty() -> "failed"
                else -> "partial"
            }
            Store.update(ctx) { d ->
                Store.parking(d, id)?.put("status", status)?.put("sentAt", System.currentTimeMillis())
                    ?.put("sentTo", JSONArray(okNames))?.put("error", errors.joinToString("; ").ifBlank { null })
            }
            AppLog.i(ctx, "Send $id: $status ${errors.joinToString("; ")}")
            Notifier.showParking(ctx, id)
            Result.success()
        } catch (e: ServerClient.ServerError) {
            finish(ctx, id, "failed", e.message)
        } catch (e: IOException) {
            // Phone or PC offline: WorkManager retries with backoff until the retry window is over, then gives up
            val retryUntil = p.optLong("retryUntil").takeIf { it > 0 } ?: (System.currentTimeMillis() + RETRY_WINDOW_MS)
            if (System.currentTimeMillis() >= retryUntil) {
                return@withContext finish(ctx, id, "failed", "${e.message ?: "No connection"} (gave up after ${RETRY_WINDOW_MS / 3_600_000} h)")
            }
            Store.update(ctx) { d ->
                Store.parking(d, id)?.put("status", "waiting")?.put("error", "Retrying: ${e.message}")?.put("retryUntil", retryUntil)
            }
            Notifier.showParking(ctx, id)
            AppLog.i(ctx, "Send $id: retry #${runAttemptCount + 1} (${e.message})")
            Result.retry()
        }
    }

    private fun ensureAddress(ctx: Context, parking: JSONObject) {
        if (parking.optString("address").isNotBlank() || !parking.has("lat")) return
        val address = ParkingFlow.address(ctx, parking.optDouble("lat"), parking.optDouble("lng")) ?: return
        Store.update(ctx) { d -> Store.parking(d, parking.getString("id"))?.put("address", address) }
        parking.put("address", address)
    }

    private fun setStatus(ctx: Context, id: String, status: String) =
        Store.update(ctx) { d -> Store.parking(d, id)?.put("status", status) }

    private fun finish(ctx: Context, id: String, status: String, error: String?): Result {
        Store.update(ctx) { d -> Store.parking(d, id)?.put("status", status)?.put("error", error) }
        AppLog.i(ctx, "Send $id: $status ${error.orEmpty()}")
        Notifier.showParking(ctx, id)
        return Result.success()
    }
}
