package com.ogadassi.parkingmessenger

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.ogadassi.parkingmessenger.data.Phone
import com.ogadassi.parkingmessenger.data.Store
import com.ogadassi.parkingmessenger.park.Notifier
import com.ogadassi.parkingmessenger.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject

/** Native shell around the HTML UI (same pattern as the AC app): WebView + AndroidBridge. */
class MainActivity : ComponentActivity() {

    lateinit var web: WebView
    val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val storeListener: () -> Unit = { runOnUiThread { pushState() } }
    private var lastPermissionAsked: String? = null

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // Denied twice → Android stops asking: send the user to the app's settings page instead
        if (result.values.any { !it } && result.keys.none { shouldShowRequestPermissionRationale(it) }) openAppSettings()
        pushState()
    }

    private val contactLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data ?: return@registerForActivityResult emit("contactPicked", JSONObject().put("cancelled", true))
        contentResolver.query(
            uri, arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null,
        )?.use { c ->
            if (c.moveToFirst()) {
                val name = c.getString(0).orEmpty()
                val cc = Store.settings(Store.read(this)).optString("countryCode", "972")
                val phone = Phone.normalize(c.getString(1).orEmpty(), cc)
                val person = WebBridge.upsertPerson(this, name, phone)
                emit("contactPicked", JSONObject().put("person", person))
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        Notifier.ensureChannel(this)

        web = WebView(this).apply {
            setBackgroundColor(0xFF050B14.toInt())
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            addJavascriptInterface(WebBridge(this@MainActivity), "AndroidBridge")
            // Page warnings and errors go to the event log (Settings → log), so problems in the UI can be traced
            webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                    if (m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR ||
                        m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.WARNING
                    ) AppLog.i(this@MainActivity, "Page: ${m.message()} (line ${m.lineNumber()})")
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) = pushState()
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.url.scheme == "file") return false
                    startActivity(Intent(Intent.ACTION_VIEW, request.url))
                    return true
                }
            }
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
    }

    override fun onResume() {
        super.onResume()
        Store.addListener(storeListener)
        pushState()
    }

    override fun onPause() {
        Store.removeListener(storeListener)
        super.onPause()
    }

    override fun onDestroy() {
        io.cancel()
        super.onDestroy()
    }

    fun pushState() {
        if (!::web.isInitialized) return
        web.evaluateJavascript("window.updateState && window.updateState(${WebBridge.state(this)})", null)
    }

    fun emit(event: String, data: JSONObject) = runOnUiThread {
        web.evaluateJavascript("window.onNative && window.onNative(${JSONObject.quote(event)}, $data)", null)
    }

    // ---------- permissions ----------
    fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    fun permissions(): JSONObject = JSONObject()
        .put("location", granted(Manifest.permission.ACCESS_FINE_LOCATION))
        .put("background", granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
        .put("bluetooth", Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT))
        .put("notifications", Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS))
        .put("battery", getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))

    fun requestPermission(type: String): Unit = runOnUiThread {
        lastPermissionAsked = type
        when (type) {
            "location" -> permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            // Android only offers "Allow all the time" after the foreground permission is granted
            "background" -> if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) requestPermission("location")
                else permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
            "bluetooth" -> if (Build.VERSION.SDK_INT >= 31) permissionLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
            "notifications" -> if (Build.VERSION.SDK_INT >= 33) permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            "battery" -> runCatching {
                @SuppressLint("BatteryLife")
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                startActivity(i)
            }.onFailure { openAppSettings() }
        }
    }

    private fun openAppSettings() =
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))

    fun pickContact() = runOnUiThread {
        contactLauncher.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
    }
}
