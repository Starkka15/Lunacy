package org.webosarchive.lunacy.card

import org.json.JSONArray
import org.json.JSONObject
import org.webosarchive.lunacy.core.Log
import org.webosarchive.lunacy.core.Platform
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/**
 * palm://org.webosinternals.ipkgservice: Preware's package manager service, so the real
 * Preware runs on Lunacy. On webOS it was a root binary that Preware's postinst installed
 * (webos-internals/preware, source/src/luna_methods.c, API 18); it ran ipkg, curl and the
 * packages' scripts. Here the same methods sit on Lunacy's own package manager ([Packages]),
 * which already installs as Preware did, scripts included, into Lunacy's copy of
 * /media/cryptofs/apps, where Preware's files are too:
 * - feeds are `etc/ipkg/<config>.conf` (`.disabled` when turned off), lines `src[/gz] name url`;
 * - feed lists are downloaded into `usr/lib/ipkg/cache/<name>`, which Preware reads back in
 *   chunks;
 * - the installed packages are ipkg's records in `usr/lib/ipkg/info`. Lunacy keeps no ipkg
 *   status file, so `getStatusFile` builds one from them.
 *
 * Replies follow the C service's: the same stages ("begin", "verify", "download", "identify",
 * "install", "completed", "failed", "status" for progress lines), the same file chunks
 * ("start", "middle", "end"), and the same errors. Preware's own postinst, which installed the
 * binary and wrote the default feeds, runs in Lunacy's webOS root like any package script: its
 * binary steps find nothing to do and its feeds land where this service reads them.
 *
 * Only the parts of Preware's service that can mean something here are real: restarting Luna
 * or Java has nothing to restart (they answer as done), and restartDevice restarts the device
 * through the shell.
 */
class IpkgService(private val root: File, private val shell: Shell) {
    /** What the service needs from the shell. Called on the main thread. */
    interface Shell {
        /** Installs a package file or URL, as the launcher's installs are. */
        fun install(source: String, requester: String, progress: (Int) -> Unit, done: (Packages.Result) -> Unit)
        /** Removes a package by its ipkg name; done gets the error, or null. */
        fun remove(pkg: String, done: (String?) -> Unit)
        /** applicationManager/rescan: the launcher reads the installed apps again. */
        fun rescan()
        /** Restarts the device; false when it can't. */
        fun restartDevice(): Boolean
        /** A webOS path (/media/internal/...) as a file here. */
        fun resolve(webosPath: String): File
        /** The bus, for impersonate and installStatus. */
        val bus: Bus
    }

    private val main = Platform.scheduler
    private val worker = Executors.newCachedThreadPool()
    private val configs get() = File(root, "etc/ipkg")
    private val cache get() = File(root, "usr/lib/ipkg/cache")
    private val info get() = File(root, Packages.INFO)

    /** setAuthParams: sent with https feeds, as the C service did. */
    @Volatile private var deviceId = "webOS"
    @Volatile private var token = "konami"

    fun register(bus: Bus) {
        val methods = mapOf<String, (Bus.Call) -> Unit>(
            "status" to { c -> c.reply(ok()) },
            "version" to { c -> c.reply(JSONObject().put("returnValue", true).put("version", VERSION).put("apiVersion", API_VERSION).toString()) },
            "restart" to { c -> c.reply(ok()) },
            "update" to ::update,
            "rescan" to { c -> shell.rescan(); c.reply(stdOut(emptyList())) },
            "restartLuna" to { c -> shell.rescan(); c.reply(stdOut(emptyList())) },
            "restartJava" to { c -> c.reply(stdOut(emptyList())) },
            "restartDevice" to { c ->
                if (shell.restartDevice()) c.reply(stdOut(emptyList()))
                else c.reply(failure("/sbin/reboot", emptyList()))
            },
            "getMachineName" to { c -> c.reply(stdOut(listOf(MACHINE))) },
            "setAuthParams" to ::setAuthParams,
            "getConfigs" to ::getConfigs,
            "downloadFeed" to ::downloadFeed,
            "getListFile" to { c -> named(c, "feed") { feed -> readFile(c, File(cache, feed)) } },
            "getControlFile" to { c -> named(c, "package") { p -> readFile(c, File(info, "$p.control")) } },
            "getStatusFile" to { c -> work(c) { sendChunks(c, statusFile().toByteArray(), null) } },
            "getAppinfoFile" to { c -> named(c, "package") { p -> readFile(c, File(root, "${Packages.APPS}/$p/appinfo.json")) } },
            "getPackageInfo" to ::getPackageInfo,
            "getDirListing" to ::getDirListing,
            "setConfigState" to ::setConfigState,
            "addConfig" to ::addConfig,
            "deleteConfig" to ::deleteConfig,
            "extractControl" to ::extractControl,
            "install" to ::install, "installSvc" to ::install, "installCli" to ::install,
            "replace" to ::replace, "replaceSvc" to ::replace, "replaceCli" to ::replace,
            "remove" to ::remove,
            "impersonate" to ::impersonate,
            "installStatus" to { c -> relay(c, "palm://com.palm.appInstallService/status", "{}") },
        )
        for ((m, h) in methods) bus.register(SERVICE, m, Bus.CallHandler { c -> h(c) })
        // Preware asks for these without subscribing and reads every chunk (Bus.answersInStages).
        Bus.answersInStages(SERVICE, "getAppinfoFile")
        Bus.answersInStages(SERVICE, "getControlFile")
    }

    // ---- replies, as luna_methods.c built them ----

    private fun ok() = JSONObject().put("returnValue", true).toString()

    private fun stdOut(lines: List<String>, extra: JSONObject.() -> Unit = {}) =
        JSONObject().put("stdOut", JSONArray(lines)).put("returnValue", true).apply(extra).toString()

    private fun failure(command: String, out: List<String>, stage: String? = null) =
        JSONObject().put("errorText", "Unable to run command: $command").put("stdErr", JSONArray(out))
            .put("returnValue", false).put("errorCode", -1).apply { if (stage != null) put("stage", stage) }.toString()

    private fun invalid(what: String, stage: String? = null) =
        JSONObject().put("returnValue", false).put("errorCode", -1).put("errorText", "Invalid or missing $what")
            .apply { if (stage != null) put("stage", stage) }.toString()

    private fun stage(name: String, ok: Boolean = true) = JSONObject().put("returnValue", ok).put("stage", name).toString()

    private fun status(line: String) = JSONObject().put("returnValue", true).put("stage", "status").put("status", line).toString()

    /** Replies from a worker go out on the main thread, as every bus reply does. */
    private fun Bus.Call.post(json: String) = main.post { reply(json) }

    private fun work(c: Bus.Call, f: () -> Unit) = worker.execute {
        try { f() } catch (e: Exception) {
            Log.w(TAG, "${c.method} failed", e)
            c.post(JSONObject().put("returnValue", false).put("errorCode", -1).put("errorText", e.message ?: e.toString()).put("stage", "failed").toString())
        }
    }

    /** A name parameter in the C service's allowed characters, or its "Invalid or missing" error. */
    private fun named(c: Bus.Call, key: String, f: (String) -> Unit) {
        val v = c.params.optString(key)
        if (!NAME.matches(v)) c.reply(invalid(key)) else f(v)
    }

    // ---- feeds ----

    private fun setAuthParams(c: Bus.Call) {
        val id = c.params.optString("deviceId")
        val t = c.params.optString("token")
        if (!Regex("[A-Za-z0-9.+_:-]+").matches(id)) return c.reply(invalid("deviceId"))
        if (!NAME.matches(t)) return c.reply(invalid("token"))
        deviceId = id; token = t
        c.reply(ok())
    }

    /** Each config file but arch.conf: its name without .disabled, whether it's on, and its lines. */
    private fun getConfigs(c: Bus.Call) {
        val list = JSONArray()
        configs.listFiles().orEmpty().filter { it.isFile && it.name != "arch.conf" }.sortedBy { it.name }.forEach { f ->
            val enabled = !f.name.contains(".disabled")
            val text = runCatching { f.readLines().filter { it.isNotBlank() }.joinToString("<br>") }
            list.put(JSONObject().put("config", f.name.substringBefore(".disabled")).put("enabled", enabled).apply {
                text.onSuccess { put("contents", it) }.onFailure { put("errorText", it.message) }
            })
        }
        c.reply(JSONObject().apply { if (list.length() > 0) put("configs", list) }.put("returnValue", true).toString())
    }

    private fun setConfigState(c: Bus.Call) {
        val config = c.params.optString("config")
        if (!NAME.matches(config)) return c.reply(invalid("config parameter"))
        if (!c.params.has("enabled") || c.params.opt("enabled") !is Boolean) return c.reply(invalid("enabled parameter"))
        val on = File(configs, config); val off = File(configs, "$config.disabled")
        val (from, to) = if (c.params.getBoolean("enabled")) off to on else on to off
        if (from.renameTo(to)) c.reply(stdOut(emptyList()))
        else c.reply(failure("mv ${from.path} ${to.path}", listOf("mv: can't rename '${from.name}'")))
    }

    private fun addConfig(c: Bus.Call) {
        val config = c.params.optString("config"); val name = c.params.optString("name"); val url = c.params.optString("url")
        if (!NAME.matches(config)) return c.reply(invalid("config parameter"))
        if (!NAME.matches(name)) return c.reply(invalid("name parameter"))
        if (url.isEmpty() || url.length > 1024 || url.any { it == '\n' || it == '"' }) return c.reply(invalid("url parameter"))
        if (c.params.opt("gzip") !is Boolean) return c.reply(invalid("gzip parameter"))
        configs.mkdirs()
        File(configs, config).writeText("${if (c.params.getBoolean("gzip")) "src/gz" else "src"} $name $url\n")
        c.reply(stdOut(emptyList()) { put("stage", "completed") })
    }

    private fun deleteConfig(c: Bus.Call) {
        val config = c.params.optString("config")
        if (!NAME.matches(config)) return c.reply(invalid("config parameter"))
        if (!NAME.matches(c.params.optString("name"))) return c.reply(invalid("name parameter"))
        File(configs, config).delete(); File(configs, "$config.disabled").delete()
        c.reply(stdOut(emptyList()) { put("stage", "completed") })
    }

    /** The enabled feeds: name, url, gzipped, from their `src` lines. */
    private fun enabledFeeds(): List<Triple<String, String, Boolean>> =
        configs.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".conf") && it.name != "arch.conf" }.flatMap { f ->
            f.readLines().mapNotNull { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 3 && (parts[0] == "src" || parts[0] == "src/gz")) Triple(parts[1], parts[2], parts[0] == "src/gz") else null
            }
        }

    /** ipkg update: every enabled feed into the cache. */
    private fun update(c: Bus.Call) {
        c.reply(stage("update"))
        work(c) {
            cache.mkdirs()
            var failed = false
            val out = ArrayList<String>()
            for ((name, url, gz) in enabledFeeds()) {
                val line = "Downloading $url/${if (gz) "Packages.gz" else "Packages"}"
                out += line; c.post(status(line))
                try { fetchFeed(name, url, gz) {} ; out += "Updated list of available packages in ${File(cache, name).path}" }
                catch (e: Exception) { failed = true; out += "$name: ${e.message}"; c.post(failure("ipkg update", out)) }
            }
            c.post(stage(if (failed) "failed" else "completed", !failed))
        }
    }

    private fun downloadFeed(c: Bus.Call) {
        c.reply(stage("begin"))
        val p = c.params
        if (p.opt("gzipped") !is Boolean) return c.reply(invalid("gzipped parameter", "failed"))
        val feed = p.optString("feed")
        if (!NAME.matches(feed)) return c.reply(invalid("feed parameter", "failed"))
        val url = p.optString("url")
        if (url.isEmpty()) return c.reply(invalid("url parameter", "failed"))
        val gz = p.getBoolean("gzipped")
        work(c) {
            val file = "$url/${if (gz) "Packages.gz" else "Packages"}"
            val code = try { head(file) } catch (e: Exception) { -1 }
            if (code !in 200..299) {
                c.post(failure("/usr/bin/curl -s -I --location --fail --show-error $file",
                    listOf(if (code < 0) "curl: (6) Couldn't reach $file" else "curl: (22) The requested URL returned error: $code"), "failed"))
                return@work
            }
            c.post(stdOut(listOf("HTTP/1.1 $code")) { put("stage", "verify") })
            try {
                fetchFeed(feed, url, gz) { msg -> c.post(status(msg)) }
            } catch (e: Exception) {
                c.post(failure("/usr/bin/curl --location --fail --show-error $file", listOf(e.message ?: e.toString()), "failed"))
                return@work
            }
            c.post(stdOut(emptyList()) { put("stage", "download") })
            c.post(stage("completed"))
        }
    }

    private fun headers(url: String): List<Pair<String, String>> {
        val h = arrayListOf("User-Agent" to "Preware")
        if (url.startsWith("https://")) { h += "Device-Id" to deviceId; h += "Auth-Token" to token }
        return h
    }

    private fun head(url: String): Int {
        val conn = Http.connect(Http.Request("HEAD", url, headers(url), readTimeoutMs = 30_000))
        try { return conn.responseCode } finally { conn.disconnect() }
    }

    /** Downloads one feed's list into the cache (unpacked), reporting "Transferred" lines as curl's were. */
    private fun fetchFeed(name: String, url: String, gz: Boolean, progress: (String) -> Unit) {
        val target = File(cache, name)
        val tmp = File(cache, ".$name.part")
        cache.mkdirs()
        val src = "$url/${if (gz) "Packages.gz" else "Packages"}"
        val conn = Http.connect(Http.Request("GET", src, headers(src), readTimeoutMs = 120_000))
        try {
            if (conn.responseCode !in 200..299) throw IOException("curl: (22) The requested URL returned error: ${conn.responseCode}")
            val total = conn.contentLength.toLong()
            var got = 0L; var lastReport = 0L
            val counting = object : java.io.FilterInputStream(conn.inputStream) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = super.read(b, off, len)
                    if (n > 0) {
                        got += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 500) { lastReport = now; progress("Transferred: ${kb(got)} / ${if (total > 0) kb(total) else "?"}") }
                    }
                    return n
                }
            }
            (if (gz) GZIPInputStream(counting) else counting).use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
        } finally { conn.disconnect() }
        if (!tmp.renameTo(target)) { target.delete(); if (!tmp.renameTo(target)) throw IOException("can't write ${target.path}") }
    }

    private fun kb(n: Long) = if (n >= 1024) "${n / 1024}k" else "$n"

    // ---- reading files, in the C service's chunks ----

    private fun readFile(c: Bus.Call, f: File) = work(c) {
        if (!f.isFile) c.post(JSONObject().put("returnValue", false).put("errorCode", -1).put("errorText", "Cannot open ${webosPath(f)}").toString())
        else sendChunks(c, f.readBytes(), null)
        // A call that didn't subscribe is only kept open for the chunks (Bus.answersInStages).
        if (!c.params.optBoolean("subscribe")) main.post { c.cancel() }
    }

    private fun sendChunks(c: Bus.Call, data: ByteArray, feed: String?) {
        val text = String(data, Charsets.ISO_8859_1)
        c.post(JSONObject().put("returnValue", true).apply { if (feed != null) put("feed", feed) }
            .put("filesize", data.size).put("chunksize", CHUNKSIZE).put("stage", "start").toString())
        var off = 0
        while (off < text.length) {
            val end = minOf(text.length, off + CHUNKSIZE)
            val chunk = String(text.substring(off, end).toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
            c.post(JSONObject().put("returnValue", true).put("size", end - off).put("contents", chunk).put("stage", "middle").toString())
            off = end
        }
        c.post(JSONObject().put("returnValue", true).put("datasize", data.size).put("stage", "end").toString())
    }

    private fun webosPath(f: File) = "/media/cryptofs/apps/" + f.relativeTo(root).path.replace('\\', '/')

    /**
     * ipkg's status file, from Lunacy's records of what it installed: each package's control
     * fields with its status and install time, as ipkg wrote them.
     */
    private fun statusFile(): String {
        val sb = StringBuilder()
        info.listFiles { f -> f.name.endsWith(".control") }.orEmpty().sortedBy { it.name }.forEach { f ->
            val control = runCatching { f.readText() }.getOrNull() ?: return@forEach
            val fields = control.trimEnd().lines().filterNot { it.startsWith("Status:") || it.startsWith("Installed-Time:") }
            sb.append(fields.joinToString("\n")).append('\n')
            sb.append("Status: install user installed\n")
            sb.append("Installed-Time: ${f.lastModified() / 1000}\n\n")
        }
        return sb.toString()
    }

    /** One package's entry from whichever downloaded feed lists it. */
    private fun getPackageInfo(c: Bus.Call) {
        val pkg = c.params.optString("package")
        if (!NAME.matches(pkg)) return c.reply(invalid("package"))
        work(c) {
            for (f in cache.listFiles().orEmpty().filter { it.isFile && !it.name.startsWith(".") }) {
                val entry = f.readText().split(Regex("\n(?=Package: )")).firstOrNull {
                    it.removePrefix("\n").startsWith("Package: $pkg\n")
                } ?: continue
                sendChunks(c, entry.trim('\n').plus("\n").toByteArray(), f.name)
                return@work
            }
            c.post(JSONObject().put("returnValue", true).put("size", 0).put("contents", "").toString())
        }
    }

    private fun getDirListing(c: Bus.Call) {
        val dir = c.params.optString("directory")
        if (!Regex("[A-Za-z0-9.+_/-]+").matches(dir)) return c.reply(invalid("directory"))
        val f = shell.resolve(dir)
        val entries = f.listFiles() ?: return c.reply(JSONObject().put("returnValue", false).put("errorCode", -1).put("errorText", "Unable to open directory").toString())
        val list = JSONArray()
        for (e in listOf(".", "..").map { File(f, it) } + entries.sortedBy { it.name }) {
            // No java.nio.file before Android 8: a link is a file whose real path isn't its own.
            val link = e.name != "." && e.name != ".." &&
                runCatching { e.canonicalFile != File(e.parentFile!!.canonicalFile, e.name) }.getOrDefault(false)
            val type = when { link -> "symlink"; e.isDirectory -> "directory"; e.isFile -> "file"; else -> "other" }
            list.put(JSONObject().put("name", e.name).put("type", type))
        }
        c.reply(JSONObject().put("contents", list).put("returnValue", true).toString())
    }

    // ---- installs and removals ----

    /** file:///media/internal/... names a file on the device; anything else is fetched. */
    private fun source(url: String): String =
        if (url.startsWith("file://")) shell.resolve(url.removePrefix("file://")).path else url

    private fun install(c: Bus.Call) {
        c.reply(stage("begin"))
        val filename = c.params.optString("filename"); val url = c.params.optString("url")
        if (!NAME.matches(filename)) return c.reply(invalid("filename parameter", "failed"))
        if (url.isEmpty()) return c.reply(invalid("url parameter", "failed"))
        doInstall(c, url) { }
    }

    private fun doInstall(c: Bus.Call, url: String, after: (Boolean) -> Unit) {
        var downloaded = false
        var last = -1
        if (url.startsWith("http")) c.post(stdOut(listOf("HTTP/1.1 200 OK")) { put("stage", "verify") })
        shell.install(source(url), c.appId, progress = { p ->
            if (!downloaded && p < 90 && p / 10 != last) { last = p / 10; c.reply(status("Transferred: $p%")) }
            if (!downloaded && p >= 90) { downloaded = true; c.reply(stdOut(emptyList()) { put("stage", "download") }) }
        }) { r ->
            if (r.error != null) {
                c.reply(failure("ipkg -o /media/cryptofs/apps -force-overwrite install ${url.substringAfterLast('/')}", listOf(r.error), "failed"))
                c.reply(stage("failed", false))
                after(false)
                return@install
            }
            if (!downloaded) c.reply(stdOut(emptyList()) { put("stage", "download") })
            c.reply(JSONObject().put("stdOut", JSONArray(listOf(r.packageId))).put("returnValue", true).put("stage", "identify").toString())
            c.reply(stdOut(listOf("Installing ${r.packageId} on root", "Configuring ${r.packageId}", "Done.")) { put("stage", "install") })
            c.reply(stage("completed"))
            after(true)
        }
    }

    private fun replace(c: Bus.Call) {
        c.reply(stage("begin"))
        val pkg = c.params.optString("package"); val filename = c.params.optString("filename"); val url = c.params.optString("url")
        if (!NAME.matches(pkg)) return c.reply(invalid("package parameter", "failed"))
        if (!NAME.matches(filename)) return c.reply(invalid("filename parameter", "failed"))
        if (url.isEmpty()) return c.reply(invalid("url parameter", "failed"))
        // An install replaces the package's files whole; the old one's scripts ran when it went in.
        c.reply(stage("removed"))
        doInstall(c, url) { }
    }

    private fun remove(c: Bus.Call) {
        c.reply(stage("begin"))
        val pkg = c.params.optString("package")
        if (!NAME.matches(pkg)) return c.reply(invalid("package parameter", "failed"))
        shell.remove(pkg) { error ->
            if (error != null) {
                c.reply(failure("ipkg -o /media/cryptofs/apps remove $pkg", listOf(error), "failed"))
                return@remove
            }
            c.reply(stdOut(listOf("Removing package $pkg from root...")) { put("stage", "remove") })
            c.reply(stage("completed"))
        }
    }

    /** The control fields of a package file or URL, for Preware's install from a file. */
    private fun extractControl(c: Bus.Call) {
        val filename = c.params.optString("filename"); val url = c.params.optString("url")
        if (!NAME.matches(filename)) return c.reply(invalid("filename parameter", "failed"))
        if (url.isEmpty()) return c.reply(invalid("url parameter", "failed"))
        work(c) {
            val local = if (url.startsWith("file://")) shell.resolve(url.removePrefix("file://")) else {
                c.post(stdOut(listOf("HTTP/1.1 200 OK")) { put("stage", "verify") })
                val f = File(cache.parentFile, "downloads/$filename").apply { parentFile?.mkdirs() }
                val conn = Http.connect(Http.Request("GET", url, headers(url)))
                try {
                    if (conn.responseCode !in 200..299) throw IOException("curl: (22) The requested URL returned error: ${conn.responseCode}")
                    conn.inputStream.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                } finally { conn.disconnect() }
                c.post(stdOut(emptyList()) { put("stage", "download") })
                f
            }
            val control = Ipk.control(local)["control"]?.toString(Charsets.UTF_8)
                ?: throw IOException("no control file in ${local.name}")
            c.post(JSONObject().put("filename", local.path).put("info", JSONArray(control.lines().filter { it.isNotEmpty() }))
                .put("returnValue", true).put("stage", "completed").toString())
        }
    }

    // ---- calls made for Preware ----

    /** impersonate: a call as another app, which webOS's root service could make. */
    private fun impersonate(c: Bus.Call) {
        val p = c.params
        val id = p.optString("id"); val service = p.optString("service"); val method = p.optString("method")
        if (id.isEmpty()) return c.reply(invalid("id"))
        if (service.isEmpty()) return c.reply(invalid("service"))
        if (method.isEmpty()) return c.reply(invalid("method"))
        val params = p.optJSONObject("params") ?: return c.reply(invalid("params"))
        relay(c, "palm://$service/$method", params.toString(), asApp = id)
    }

    private fun relay(c: Bus.Call, url: String, params: String, asApp: String = c.appId) {
        val inner = shell.bus.call(asApp, url, params, privateBus = true) { r -> c.reply(r) }
        c.onCancel { inner.cancel() }
    }

    companion object {
        /**
         * WebDroid x86 has feeds of its own (`webdroid-*.conf`), and the feeds Preware sets up
         * for original webOS (its kernels and patches, which are for a given webOS build, and
         * the apps and tools built for TouchPads and Pres) are turned off there, as the user
         * decided (2026-11-29). Each is turned off once, the way Preware's Manage Feeds does
         * (renamed to `.disabled`, which Preware's own postinst keeps on an update); one the
         * person turns back on in Manage Feeds stays on. Run after every package change, so a
         * feed a new Preware adds is turned off too.
         */
        fun turnOffWebosFeeds(root: File) {
            val dir = File(root, "etc/ipkg")
            val done = File(dir, ".webdroid-feeds-off")
            val already = if (done.isFile) done.readLines().toMutableSet() else mutableSetOf()
            var changed = false
            for (f in dir.listFiles { f -> f.name.endsWith(".conf") }.orEmpty()) {
                if (f.name.startsWith("webdroid-") || f.name == "arch.conf" || f.name in already) continue
                val off = File(dir, f.name + ".disabled")
                if (off.exists()) off.delete()
                if (f.renameTo(off)) { already += f.name; changed = true; Log.i(TAG, "Preware: turned off the webOS feed ${f.name}") }
            }
            if (changed) done.writeText(already.sorted().joinToString("\n", postfix = "\n"))
        }

        const val SERVICE = "org.webosinternals.ipkgservice"
        const val TAG = "Lunacy.ipkg"
        /** The C service this stands in for (Preware 1.9.18's) and its API. */
        const val VERSION = "1.9.18"
        const val API_VERSION = "18"
        const val CHUNKSIZE = 16384
        /** getMachineName: webOS's machine name; Preware only looks for "roadrunner" (the Pre 2). */
        const val MACHINE = "topaz"
        /** luna_methods.c's ALLOWED_CHARS. */
        private val NAME = Regex("[A-Za-z0-9.+_-]+")
    }
}
