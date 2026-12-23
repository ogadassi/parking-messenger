package com.ogadassi.parkingmessenger.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet

/** Everything the app keeps, as one JSON document in SharedPreferences. Small data, so simple wins. */
object Store {
    private const val PREFS = "parking_messenger"
    private const val KEY = "data"
    const val MAX_PARKINGS = 50
    const val DEFAULT_TEMPLATE = "🚗 חניתי את {car} ב{address}\n🕒 {time}"

    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val lock = Any()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun read(ctx: Context): JSONObject = synchronized(lock) {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        val data = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        withDefaults(data)
    }

    /** Read-modify-write under one lock, then tell the UI. */
    fun update(ctx: Context, change: (JSONObject) -> Unit): JSONObject {
        val result = synchronized(lock) {
            val data = read(ctx)
            change(data)
            trimParkings(data)
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, data.toString()).apply()
            data
        }
        listeners.forEach { runCatching { it() } }
        return result
    }

    private fun withDefaults(d: JSONObject): JSONObject {
        val s = d.optJSONObject("settings") ?: JSONObject().also { d.put("settings", it) }
        if (!s.has("serverUrl")) s.put("serverUrl", "")
        if (!s.has("apiKey")) s.put("apiKey", "")
        if (!s.has("paused")) s.put("paused", false)
        if (!s.has("waitMinutes")) s.put("waitMinutes", 3)
        if (!s.has("template")) s.put("template", DEFAULT_TEMPLATE)
        // separate = text then pin · pin = pin only · combined = one pin with the text on it
        if (!s.has("messageFormat")) s.put("messageFormat", "separate")
        if (!s.has("countryCode")) s.put("countryCode", "972")
        if (!s.has("useSystemColors")) s.put("useSystemColors", true)
        if (!s.has("myPhone")) s.put("myPhone", "")
        if (!d.has("cars")) d.put("cars", JSONArray())
        if (!d.has("people")) d.put("people", JSONArray())
        if (!d.has("parkings")) d.put("parkings", JSONArray())
        return d
    }

    private fun trimParkings(d: JSONObject) {
        val p = d.getJSONArray("parkings")
        while (p.length() > MAX_PARKINGS) p.remove(p.length() - 1) // newest first
    }

    fun newId(): String = UUID.randomUUID().toString().substring(0, 8)

    // ---- lookups ----
    fun settings(d: JSONObject): JSONObject = d.getJSONObject("settings")

    fun find(arr: JSONArray, id: String): JSONObject? {
        for (i in 0 until arr.length()) arr.getJSONObject(i).let { if (it.optString("id") == id) return it }
        return null
    }

    fun indexOf(arr: JSONArray, id: String): Int {
        for (i in 0 until arr.length()) if (arr.getJSONObject(i).optString("id") == id) return i
        return -1
    }

    fun carByAddress(d: JSONObject, address: String): JSONObject? {
        val cars = d.getJSONArray("cars")
        for (i in 0 until cars.length()) cars.getJSONObject(i).let { if (it.optString("btAddress").equals(address, true)) return it }
        return null
    }

    fun parking(d: JSONObject, id: String): JSONObject? = find(d.getJSONArray("parkings"), id)

    fun people(d: JSONObject, ids: JSONArray): List<JSONObject> {
        val people = d.getJSONArray("people")
        return (0 until ids.length()).mapNotNull { find(people, ids.getString(it)) }
    }

    fun parkingsOfCar(d: JSONObject, carId: String): List<JSONObject> {
        val p = d.getJSONArray("parkings")
        return (0 until p.length()).map { p.getJSONObject(it) }.filter { it.optString("carId") == carId }
    }
}
