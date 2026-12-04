package com.ogadassi.parkingmessenger

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.os.Build
import android.view.HapticFeedbackConstants
import android.webkit.JavascriptInterface
import com.ogadassi.parkingmessenger.data.Store
import com.ogadassi.parkingmessenger.net.ServerClient
import com.ogadassi.parkingmessenger.park.ParkingFlow
import com.ogadassi.parkingmessenger.util.AppLog
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** window.AndroidBridge in index.html. Async answers come back through window.onNative(event, data). */
class WebBridge(private val a: MainActivity) {

    companion object {
        fun state(a: MainActivity): String {
            val data = Store.read(a)
            val s = JSONObject()
                .put("data", data)
                .put("permissions", a.permissions())
                .put("version", BuildConfig.VERSION_NAME)
            if (Store.settings(data).optBoolean("useSystemColors", true) && Build.VERSION.SDK_INT >= 31) s.put("colors", systemColors(a))
            return s.toString()
        }

        /** Material You (dark) tokens, the same ones the AC app passes to its page. */
        private fun systemColors(a: MainActivity): JSONObject {
            fun hex(id: Int) = String.format("#%06X", 0xFFFFFF and a.getColor(id))
            return JSONObject()
                .put("primary", hex(android.R.color.system_accent1_200))
                .put("secondary", hex(android.R.color.system_accent2_200))
                .put("tertiary", hex(android.R.color.system_accent3_200))
                .put("background", hex(android.R.color.system_neutral1_900))
        }

        fun upsertPerson(a: MainActivity, name: String, phone: String): JSONObject {
            var result = JSONObject()
            Store.update(a) { d ->
                val people = d.getJSONArray("people")
                val existing = (0 until people.length()).map { people.getJSONObject(it) }.firstOrNull { it.optString("phone") == phone }
                result = existing?.put("name", name) ?: JSONObject().put("id", Store.newId()).put("name", name).put("phone", phone).also { people.put(it) }
            }
            return result
        }
    }

    @JavascriptInterface fun getState(): String = state(a)

    @JavascriptInterface fun saveSettings(json: String) {
        val patch = JSONObject(json)
        Store.update(a) { d -> val s = Store.settings(d); patch.keys().forEach { s.put(it, patch.get(it)) } }
    }

    @JavascriptInterface fun saveCar(json: String) {
        val car = JSONObject(json)
        if (car.optString("id").isBlank()) car.put("id", Store.newId())
        Store.update(a) { d ->
            val cars = d.getJSONArray("cars")
            val i = Store.indexOf(cars, car.getString("id"))
            if (i >= 0) cars.put(i, car) else cars.put(car)
        }
    }

    @JavascriptInterface fun deleteCar(id: String) = Store.update(a) { d ->
        val cars = d.getJSONArray("cars"); Store.indexOf(cars, id).takeIf { it >= 0 }?.let { cars.remove(it) }
    }.let { }

    @JavascriptInterface fun savePerson(json: String) {
        val p = JSONObject(json)
        Store.update(a) { d -> Store.find(d.getJSONArray("people"), p.optString("id"))?.put("name", p.optString("name")) }
    }

    @JavascriptInterface fun deletePerson(id: String) = Store.update(a) { d ->
        val people = d.getJSONArray("people"); Store.indexOf(people, id).takeIf { it >= 0 }?.let { people.remove(it) }
        val cars = d.getJSONArray("cars")
        for (i in 0 until cars.length()) {
            val c = cars.getJSONObject(i); val ids = c.optJSONArray("recipientIds") ?: continue
            c.put("recipientIds", JSONArray((0 until ids.length()).map { ids.getString(it) }.filter { it != id }))
        }
    }.let { }

    @JavascriptInterface fun pickContact() = a.pickContact()
    @JavascriptInterface fun requestPermission(type: String) = a.requestPermission(type)

    @SuppressLint("MissingPermission")
    @JavascriptInterface fun getBluetoothDevices(): String {
        if (Build.VERSION.SDK_INT >= 31 && !a.granted(android.Manifest.permission.BLUETOOTH_CONNECT)) return JSONObject().put("needsPermission", true).toString()
        val adapter = a.getSystemService(BluetoothManager::class.java)?.adapter
        val list = JSONArray()
        runCatching { adapter?.bondedDevices?.forEach { list.put(JSONObject().put("name", it.name ?: it.address).put("address", it.address)) } }
        return JSONObject().put("devices", list).toString()
    }

    private fun server(): ServerClient? = ServerClient.from(a)

    @JavascriptInterface fun testServer() { a.io.launch {
        val out = runCatching { server()?.status() ?: JSONObject().put("ok", false).put("error", "Enter the server address and secret key") }
            .getOrElse { JSONObject().put("ok", false).put("error", it.message) }
        a.emit("serverStatus", out)
    } }

    @JavascriptInterface fun linkWhatsApp(phone: String) { a.io.launch {
        val out = runCatching { server()?.link(phone) ?: JSONObject().put("ok", false).put("error", "Set up the server first") }
            .getOrElse { JSONObject().put("ok", false).put("error", it.message) }
        a.emit("linkCode", out)
    } }

    @JavascriptInterface fun unlinkWhatsApp() { a.io.launch {
        runCatching { server()?.unlink() }
        testServer()
    } }

    @JavascriptInterface fun sendTest(personId: String) { a.io.launch {
        val err = runCatching { ParkingFlow.sendTest(a, personId) }.getOrElse { it.message }
        a.emit("toast", JSONObject().put("text", err ?: "Test message on its way").put("error", err != null))
    } }

    @JavascriptInterface fun sendNow(id: String) = ParkingFlow.sendNow(a, id)
    @JavascriptInterface fun dontSend(id: String) = ParkingFlow.dontSend(a, id)
    @JavascriptInterface fun deleteParking(id: String) = ParkingFlow.deleteParking(a, id)
    @JavascriptInterface fun getLog(): String = AppLog.tail(a)
    @JavascriptInterface fun getAppVersion(): String = BuildConfig.VERSION_NAME
    @JavascriptInterface fun openExternalUrl(url: String) {
        if (!url.startsWith("https://")) return
        a.runOnUiThread { runCatching { a.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) } }
    }
    @JavascriptInterface fun haptic() { a.runOnUiThread { a.web.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK) } }
}
