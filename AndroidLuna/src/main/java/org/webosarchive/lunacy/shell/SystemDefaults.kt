package org.webosarchive.lunacy.shell

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import org.webosarchive.lunacy.card.AppServer

/**
 * What WebDroid x86 sets up once, on its first start, because Lunacy is the system there: the
 * owner of a TouchPad never chose a keyboard, the webOS one simply was the keyboard.
 *
 * - LunaKeyboard, the webOS keyboard (org.webosarchive.keyboard), enabled and made the
 *   default. Android enables a system keyboard by itself only when it declares languages
 *   (subtypes), and LunaKeyboard has none on purpose (its method.xml); Android's own keyboard
 *   stays enabled beside it, one switch away.
 *
 * Only in the ROM (Lunacy holds STATUS_BAR_SERVICE, and with the platform signature
 * WRITE_SECURE_SETTINGS), and only once: what the owner changes afterwards stays changed.
 */
object SystemDefaults {
    private const val KEYBOARD = "org.webosarchive.keyboard/.KeyboardService"
    private const val PREFS = "system-defaults"

    fun apply(context: Context) {
        val granted = { p: String -> context.checkCallingOrSelfPermission(p) == PackageManager.PERMISSION_GRANTED }
        if (!granted("android.permission.STATUS_BAR_SERVICE") || !granted("android.permission.WRITE_SECURE_SETTINGS")) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("keyboard", false) && keyboard(context)) prefs.edit().putBoolean("keyboard", true).apply()
    }

    /**
     * webOS's locale preference ({languageCode, countryCode}) made Android's language too, as a
     * TouchPad's language was the whole device's. Only in the ROM (CHANGE_CONFIGURATION, which
     * Android's own language settings use through LocalePicker); as an app it stays webOS's.
     */
    fun applyLanguage(context: Context, locale: org.json.JSONObject?) {
        val lang = locale?.optString("languageCode").orEmpty()
        // LocaleList is Android 7+; the permission is only held in WebDroid x86's Android 15 ROM.
        if (android.os.Build.VERSION.SDK_INT < 24) return
        if (lang.isEmpty() || context.checkCallingOrSelfPermission("android.permission.CHANGE_CONFIGURATION") != PackageManager.PERMISSION_GRANTED) return
        val country = locale?.optString("countryCode").orEmpty().uppercase()
        val wanted = java.util.Locale(lang, country)
        if (context.resources.configuration.locales[0] == wanted) return
        runCatching {
            Class.forName("com.android.internal.app.LocalePicker")
                .getMethod("updateLocales", android.os.LocaleList::class.java)
                .invoke(null, android.os.LocaleList(wanted))
            Log.i(AppServer.TAG, "system defaults: Android's language is now $wanted")
        }.onFailure { Log.w(AppServer.TAG, "system defaults: couldn't set Android's language to $wanted: $it") }
    }

    /** LunaKeyboard on and chosen; false while it isn't installed (or Android hasn't listed it yet), to try again next start. */
    private fun keyboard(context: Context): Boolean {
        val r = context.contentResolver
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        if (imm.inputMethodList.none { it.id == KEYBOARD }) return false
        return runCatching {
            val id = KEYBOARD  // InputMethodInfo.getId: the component's short name
            val enabled = Settings.Secure.getString(r, Settings.Secure.ENABLED_INPUT_METHODS).orEmpty()
            if (enabled.split(':').none { it.substringBefore(';') == id })
                Settings.Secure.putString(r, Settings.Secure.ENABLED_INPUT_METHODS, if (enabled.isEmpty()) id else "$enabled:$id")
            Settings.Secure.putString(r, Settings.Secure.DEFAULT_INPUT_METHOD, id)
            Log.i(AppServer.TAG, "system defaults: LunaKeyboard is the keyboard")
            true
        }.onFailure { Log.w(AppServer.TAG, "system defaults: couldn't set the keyboard: $it") }.getOrDefault(false)
    }
}
