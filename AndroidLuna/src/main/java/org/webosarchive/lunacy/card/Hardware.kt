package org.webosarchive.lunacy.card

import android.content.Context
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Lunacy's side of WebDroid x86's hardware helper, the ROM's root process `webdroid-hwd`
 * (webdroid-x86, hwd/webdroid-hwd.c). Lunacy is an app and can't load drivers or read raw
 * buttons; the helper can. Lunacy leaves requests in its device-protected storage ([inbox])
 * and sets `sys.webdroid.hwd`, and init runs the helper, which answers in the same folder and
 * sets the property back to "idle".
 *
 * - **Drivers.** A driver package (from the WebDroid x86 drivers feed, through Preware) puts a
 *   signed bundle in /media/cryptofs/apps/usr/lib/webdroid/drivers. After every install or
 *   removal ([Packages.changed]) the bundles there are copied to the inbox and the helper
 *   installs the ones signed with the WebDroid drivers key and removes the rest.
 * - **Buttons.** The Buttons app captures any button (the helper holds every key device for
 *   one press and says what it sent) and assigns it something to do: an Android key, which the
 *   helper writes into the device's key layout, or one of webOS's own actions, which come to
 *   Lunacy as a macro key ([ButtonActions]).
 *
 * Only on WebDroid x86, which ships the helper: elsewhere the service answers that this device
 * has no hardware helper, and Lunacy runs as it always did.
 *
 * palm://org.webosarchive.lunacy/hardware/ - status, drivers, captureButton, listButtons,
 * assignButton, removeButton, actions. Lunacy's own apps only.
 */
class Hardware(private val context: Context, private val packagesRoot: File) {
    val available get() = File(HELPER).exists() && File(PUBKEY).exists()
    // Device-protected storage, which the helper can read before the owner unlocks (Android 7+;
    // the helper is only in WebDroid x86's Android 15 ROM, so older Androids never get this far).
    private val inbox = File(
        (if (android.os.Build.VERSION.SDK_INT >= 24) context.createDeviceProtectedStorageContext() else context).filesDir,
        "webdroid")
    private val buttonsFile get() = File(inbox, "buttons.json")
    /** One request at a time: the helper is one property and one folder. */
    private val queue = Executors.newSingleThreadExecutor()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun register(bus: Bus, ownApp: (String) -> Boolean) {
        fun own(method: String, h: (Bus.Call) -> Unit) = bus.register(SERVICE, "hardware/$method", Bus.CallHandler { c ->
            if (!ownApp(c.appId)) c.reply(Bus.error("Only WebDroid x86's own apps can use the hardware helper (asked by ${c.appId})"))
            else if (!available) c.reply(Bus.error("This device has no WebDroid x86 hardware helper", -2))
            else h(c)
        })
        bus.register(SERVICE, "hardware/status") { _, _, reply ->
            reply(JSONObject().put("returnValue", true).put("available", available).toString())
        }
        own("drivers") { c -> later(c) { JSONObject().put("returnValue", true).put("drivers", readStatus()) } }
        own("captureButton") { c -> later(c) { capture() } }
        own("listButtons") { c -> c.reply(JSONObject().put("returnValue", true).put("buttons", buttons()).toString()) }
        own("assignButton") { c -> later(c) { assign(c.params) } }
        own("removeButton") { c -> later(c) { remove(c.params) } }
        own("actions") { c -> c.reply(JSONObject().put("returnValue", true).put("actions", actions()).toString()) }
    }

    private fun later(c: Bus.Call, f: () -> JSONObject) = queue.execute {
        val r = try { f() } catch (e: Exception) {
            Log.w(TAG, "hardware/${c.method}", e); JSONObject(Bus.error(e.message ?: e.toString()))
        }
        main.post { c.reply(r.toString()) }
    }

    // ---- talking to the helper ----

    private fun getprop(name: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String
    }.getOrElse {
        runCatching { ProcessBuilder("/system/bin/getprop", name).start().inputStream.bufferedReader().readText().trim() }.getOrDefault("")
    }

    private fun setprop(name: String, value: String) {
        val ok = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("set", String::class.java, String::class.java).invoke(null, name, value); true
        }.getOrDefault(false)
        if (!ok) ProcessBuilder("/system/bin/setprop", name, value).start().waitFor()
    }

    /** Asks the helper for [command] and waits for it to finish. On the queue thread. */
    private fun request(command: String, timeoutMs: Long): Boolean {
        inbox.mkdirs()
        // One already running (from boot_completed, or an earlier call that timed out) finishes first.
        waitIdle(timeoutMs)
        setprop(PROP, command)
        Thread.sleep(150)
        return waitIdle(timeoutMs)
    }

    private fun waitIdle(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val v = getprop(PROP)
            if (v.isEmpty() || v == "idle") return true
            Thread.sleep(100)
        }
        Log.w(TAG, "the hardware helper didn't finish in ${timeoutMs / 1000} s")
        return false
    }

    // ---- drivers ----

    /**
     * Copies the driver bundles that installed packages carry into the inbox, drops the ones
     * no package carries any more, and has the helper bring the installed drivers in line.
     * Called on the package thread after each install or removal; quick when nothing changed.
     */
    fun syncDrivers() {
        if (!available) return
        val from = File(packagesRoot, DRIVERS)
        val to = File(inbox, "drivers").apply { mkdirs() }
        val wanted = from.listFiles { f -> f.name.endsWith(".wdd") || f.name.endsWith(".wdd.sig") }.orEmpty().associateBy { it.name }
        // What each driver is for, kept after it is removed so the list can still name it.
        val info = File(inbox, "info").apply { mkdirs() }
        for (f in from.listFiles { f -> f.name.endsWith(".info") }.orEmpty()) runCatching { f.copyTo(File(info, f.name), overwrite = true) }
        var changed = false
        for (f in to.listFiles().orEmpty()) if (f.name !in wanted) { f.delete(); changed = true }
        for ((name, f) in wanted) {
            val dest = File(to, name)
            if (dest.isFile && dest.length() == f.length() && dest.readBytes().contentEquals(f.readBytes())) continue
            f.copyTo(dest, overwrite = true)
            changed = true
        }
        if (!changed) return
        queue.execute {
            request("apply", 120_000)
            val s = readStatus()
            Log.i(TAG, "drivers: $s")
            val restart = (0 until s.length()).any { s.getJSONObject(it).optString("state") in setOf("restart", "removed") }
            val refused = (0 until s.length()).map { s.getJSONObject(it) }.filter { it.optString("state") in setOf("refused", "failed") }
            main.post {
                for (r in refused) org.webosarchive.lunacy.shell.ShellActivity.banner("", "${r.optString("name")}: ${r.optString("message")}")
                if (restart) org.webosarchive.lunacy.shell.ShellActivity.banner("", "Restart the device to finish the driver change")
            }
        }
    }

    /**
     * The helper's report on the last apply: id, version, state (installed, restart, removed,
     * refused, failed), message, and from the driver's package what it is: name, category (the
     * make and model, or Generic), hardware and devices.
     */
    private fun readStatus(): JSONArray {
        val list = JSONArray()
        val f = File(inbox, "status")
        if (!f.isFile) return list
        for (line in f.readLines()) {
            val p = line.split('\t')
            if (p.size < 3) continue
            val id = p[0].removeSuffix(".wdd")
            val about = driverInfo(id)
            list.put(JSONObject().put("id", id).put("version", p[1]).put("state", p[2]).put("message", p.getOrElse(3) { "" })
                .put("name", about["name"] ?: id).put("category", about["category"] ?: "")
                .put("hardware", about["hardware"] ?: "").put("devices", about["devices"] ?: ""))
        }
        return list
    }

    private fun driverInfo(id: String): Map<String, String> {
        if (id.contains('/') || id.startsWith(".")) return emptyMap()
        val f = File(File(inbox, "info"), "$id.info")
        if (!f.isFile) return emptyMap()
        return runCatching {
            f.readLines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
        }.getOrDefault(emptyMap())
    }

    // ---- buttons ----

    /** Waits for one button press on any key device; the helper says what it sent. */
    private fun capture(): JSONObject {
        val f = File(inbox, "capture")
        f.delete()
        request("capture", 30_000)
        val line = f.takeIf { it.isFile }?.readText()?.trim().orEmpty()
        val p = line.split('\t')
        if (p.firstOrNull() != "ok" || p.size < 9) return JSONObject(Bus.error("No button was pressed", -3))
        val b = JSONObject().put("vendor", p[1]).put("product", p[2]).put("version", p[3]).put("bus", p[4])
            .put("scancode", p[5]).put("code", p[6].toIntOrNull() ?: 0).put("device", p[8])
        b.put("keyName", keyName(b.getInt("code")))
        // Already assigned? Then the Buttons app can show what it does now.
        buttonsList().firstOrNull { same(it, b) }?.let { b.put("action", it.optString("action")).put("label", it.optString("label")) }
        return JSONObject().put("returnValue", true).put("button", b)
    }

    private fun buttonsList(): List<JSONObject> = runCatching {
        val a = JSONArray(buttonsFile.readText()); (0 until a.length()).map { a.getJSONObject(it) }
    }.getOrDefault(emptyList())

    private fun buttons(): JSONArray {
        val names = actions().let { a -> (0 until a.length()).associate { a.getJSONObject(it).let { o -> o.getString("id") to o.getString("label") } } }
        return JSONArray(buttonsList().map { JSONObject(it.toString()).put("actionLabel", names[it.optString("action")] ?: it.optString("action")) })
    }

    private fun same(a: JSONObject, b: JSONObject) =
        listOf("vendor", "product", "version", "bus", "scancode").all { a.optString(it) == b.optString(it) } &&
            (a.optString("scancode") != "-" || a.optInt("code") == b.optInt("code"))

    private fun assign(p: JSONObject): JSONObject {
        val b = p.optJSONObject("button") ?: return JSONObject(Bus.error("assignButton: no button"))
        val action = p.optString("action")
        if (actions().let { a -> (0 until a.length()).none { a.getJSONObject(it).getString("id") == action } })
            return JSONObject(Bus.error("assignButton: unknown action $action"))
        for (k in listOf("vendor", "product", "version", "bus")) if (!Regex("[0-9a-f]{4}").matches(b.optString(k))) return JSONObject(Bus.error("assignButton: bad $k"))
        if (!Regex("-|[0-9a-f]{1,8}").matches(b.optString("scancode"))) return JSONObject(Bus.error("assignButton: bad scancode"))
        val entry = JSONObject().put("vendor", b.getString("vendor")).put("product", b.getString("product"))
            .put("version", b.getString("version")).put("bus", b.getString("bus")).put("scancode", b.getString("scancode"))
            .put("code", b.optInt("code")).put("device", b.optString("device")).put("keyName", b.optString("keyName"))
            .put("label", p.optString("label").ifEmpty { b.optString("keyName") }).put("action", action)
        val list = buttonsList().filterNot { same(it, entry) } + entry
        save(list)
        if (action.startsWith("MACRO_")) ButtonActions.enable(context)
        return JSONObject().put("returnValue", true).put("buttons", buttons())
    }

    private fun remove(p: JSONObject): JSONObject {
        val b = p.optJSONObject("button") ?: return JSONObject(Bus.error("removeButton: no button"))
        save(buttonsList().filterNot { same(it, b) })
        return JSONObject().put("returnValue", true).put("buttons", buttons())
    }

    /** Saves the assignments and gives the helper its map (see webdroid-hwd.c, "The button map"). */
    private fun save(list: List<JSONObject>) {
        inbox.mkdirs()
        buttonsFile.writeText(JSONArray(list).toString(1))
        File(inbox, "keymap").writeText(list.joinToString("") { b ->
            "key ${b.getString("vendor")} ${b.getString("product")} ${b.getString("version")} ${b.getString("bus")} " +
                "${b.getString("scancode")} ${b.optInt("code")} ${b.getString("action")}\n"
        })
        request("keys", 30_000)
    }

    /** What a button can do: Android keys, then webOS's actions, which Lunacy carries out. */
    private fun actions(): JSONArray = JSONArray(ACTIONS.map { (id, label, group) ->
        JSONObject().put("id", id).put("label", label).put("group", group)
    })

    companion object {
        const val TAG = "Lunacy.hardware"
        const val SERVICE = LunacyService.SERVICE
        const val HELPER = "/system/bin/webdroid-hwd"
        const val PUBKEY = "/system/etc/webdroid/drivers.pub"
        const val PROP = "sys.webdroid.hwd"
        /** Where driver packages put their bundles, under /media/cryptofs/apps. */
        const val DRIVERS = "usr/lib/webdroid/drivers"
        /** The WebDroid x86 drivers feed, set up for Preware on a WebDroid x86 device. */
        const val FEED = "src/gz webdroid-drivers https://raw.githubusercontent.com/Starkka15/webdroid-x86-drivers/main/feed"

        /** id (Android's key label, as key layouts name it), what the Buttons app shows, group. */
        val ACTIONS = listOf(
            Triple("HOME", "Home", "Android"),
            Triple("BACK", "Back", "Android"),
            Triple("MENU", "Menu", "Android"),
            Triple("SEARCH", "Search", "Android"),
            Triple("VOLUME_UP", "Volume up", "Android"),
            Triple("VOLUME_DOWN", "Volume down", "Android"),
            Triple("VOLUME_MUTE", "Mute", "Android"),
            Triple("POWER", "Power", "Android"),
            Triple("SLEEP", "Sleep", "Android"),
            Triple("CAMERA", "Camera", "Android"),
            Triple("SYSRQ", "Screenshot", "Android"),
            Triple("BRIGHTNESS_UP", "Brightness up", "Android"),
            Triple("BRIGHTNESS_DOWN", "Brightness down", "Android"),
            Triple("MEDIA_PLAY_PAUSE", "Play/pause", "Android"),
            Triple("MEDIA_NEXT", "Next track", "Android"),
            Triple("MEDIA_PREVIOUS", "Previous track", "Android"),
            Triple("MACRO_1", "Rotation lock", "webOS"),
            Triple("UNKNOWN", "Nothing", "Other"),
        )

        /** A Linux key code as the person knows the button. */
        fun keyName(code: Int): String = when (code) {
            0 -> "Unnamed button"
            1 -> "Escape"; 28 -> "Enter"; 57 -> "Space"; 14 -> "Backspace"; 15 -> "Tab"
            113 -> "Mute"; 114 -> "Volume down"; 115 -> "Volume up"; 116 -> "Power"
            125 -> "Windows key"; 126 -> "Right Windows key"; 127 -> "Compose"
            139 -> "Menu"; 142 -> "Sleep"; 143 -> "Wake"; 158 -> "Back"; 172 -> "Home"
            152 -> "Screen lock"; 212 -> "Camera"; 217 -> "Search"; 224 -> "Brightness down"; 225 -> "Brightness up"
            227 -> "Display switch"; 240 -> "Unknown key"; 247 -> "Rotate"
            0x231 -> "Rotation lock"; 0x232 -> "Rotation lock toggle"
            in 59..68 -> "F${code - 58}"; 87 -> "F11"; 88 -> "F12"; in 183..194 -> "F${code - 170}"
            else -> "Key $code"
        }
    }
}

/**
 * webOS's actions for buttons: a button assigned one sends a macro key (MACRO_1...), which no
 * app knows; this accessibility service sees every key before apps do and carries the action
 * out wherever the person is. Lunacy turns it on itself (it holds WRITE_SECURE_SETTINGS on
 * WebDroid x86) when a button is first given such an action.
 */
class ButtonActions : android.accessibilityservice.AccessibilityService() {
    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode != android.view.KeyEvent.KEYCODE_MACRO_1) return false
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) toggleRotationLock()
        return true
    }

    /** As the system menu's toggle does (SystemControls): locking holds the screen as it is turned now. */
    private fun toggleRotationLock() {
        val r = contentResolver
        val locked = Settings.System.getInt(r, Settings.System.ACCELEROMETER_ROTATION, 1) == 0
        runCatching {
            if (locked) Settings.System.putInt(r, Settings.System.ACCELEROMETER_ROTATION, 1)
            else {
                @Suppress("DEPRECATION")
                val rotation = (getSystemService(WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.rotation
                Settings.System.putInt(r, Settings.System.USER_ROTATION, rotation)
                Settings.System.putInt(r, Settings.System.ACCELEROMETER_ROTATION, 0)
            }
            org.webosarchive.lunacy.shell.ShellActivity.banner("", if (locked) "Rotation unlocked" else "Rotation locked")
        }.onFailure { Log.w(Hardware.TAG, "rotation lock", it) }
    }

    companion object {
        /** Turns the service on, once, alongside any other accessibility services. */
        fun enable(context: Context) {
            val me = android.content.ComponentName(context, ButtonActions::class.java).flattenToString()
            val r = context.contentResolver
            runCatching {
                val now = Settings.Secure.getString(r, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                if (now.split(':').none { it.equals(me, true) }) {
                    Settings.Secure.putString(r, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, if (now.isEmpty()) me else "$now:$me")
                }
                Settings.Secure.putInt(r, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            }.onFailure { Log.w(Hardware.TAG, "can't turn on button actions", it) }
        }
    }
}
