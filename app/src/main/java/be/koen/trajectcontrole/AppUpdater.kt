package be.koen.trajectcontrole

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import org.json.JSONObject
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Nieuwe app-versie ophalen uit de GitHub-release "app-laatste" en installeren.
 *
 * Installeren gebeurt via **Shizuku** met `pm install -i com.android.vending`: zo blijft de Play-herkomst behouden
 * die Android Auto eist (net zoals bij UnknownAuto). Een gewone installatie vanuit de app zou die herkomst
 * overschrijven, waarna Android Auto de app weigert. Zonder Shizuku wordt de APK in Downloads gezet om met
 * UnknownAuto te installeren.
 *
 * Veiligheid: de gedownloade APK moet dezelfde pakketnaam, een hogere versionCode én dezelfde ondertekening
 * hebben als de geïnstalleerde app.
 */
object AppUpdater {
    data class Release(val version: String, val url: String, val size: Long, val notes: String)

    private const val API = "https://api.github.com/repos/${SegmentData.REPO}/releases/tags/app-laatste"
    private const val SHIZUKU_CODE = 7311
    private val main = Handler(Looper.getMainLooper())

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("app_update", Context.MODE_PRIVATE)

    fun installedVersion(ctx: Context) = BuildConfigLite.version(ctx)

    /** -1, 0, 1 voor versies als 0.10.0 */
    fun compare(a: String, b: String): Int {
        val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }; val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 }); if (d != 0) return d
        }
        return 0
    }

    /** Release-info ophalen (achtergrondthread). */
    private fun fetch(): Release {
        val c = URL(API).openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json"); c.connectTimeout = 15000; c.readTimeout = 20000
        val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        val assets = j.getJSONArray("assets")
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i); val name = a.getString("name")
            val m = Regex("""trajectcontrole-(.+)\.apk""").matchEntire(name) ?: continue
            val notes = j.optString("body").substringBefore("\n---").trim()
            return Release(m.groupValues[1], a.getString("browser_download_url"), a.optLong("size"), notes)
        }
        error("geen APK in de release")
    }

    private fun unmetered(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    /**
     * Zoeken naar een nieuwere versie. Automatisch: hoogstens 1x per dag, enkel op wifi, en elke versie maar één keer melden.
     * [manual]: altijd, ook op mobiele data, en ook "je hebt de nieuwste" melden.
     */
    fun check(a: Activity, manual: Boolean) {
        val p = prefs(a); val now = System.currentTimeMillis()
        if (!manual && (now - p.getLong("last", 0) < 20 * 3600_000L || !unmetered(a))) return
        p.edit().putLong("last", now).apply()
        Thread {
            val r = try { fetch() } catch (e: Exception) {
                if (manual) main.post { toast(a, "Controle mislukt: ${e.message ?: e.javaClass.simpleName}") }; return@Thread
            }
            main.post {
                if (a.isFinishing) return@post
                val cur = installedVersion(a)
                when {
                    compare(r.version, cur) <= 0 -> if (manual) toast(a, "Je hebt de nieuwste versie ($cur).")
                    !manual && p.getString("shown", "") == r.version -> {}
                    else -> { p.edit().putString("shown", r.version).apply(); offer(a, r, cur) }
                }
            }
        }.start()
    }

    private fun offer(a: Activity, r: Release, cur: String) {
        val driving = StatusBus.state.running
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Nieuwe versie ${r.version}")
            .setMessage("Geïnstalleerd: $cur\n\n${r.notes.replace(Regex("""\*\*APK:\*\*.*\n?"""), "").replace("**", "").trim()}" +
                (if (driving) "\n\n⚠ Het volgen wordt gestopt; de app sluit tijdens de installatie." else "") +
                "\n\n" + if (shizukuReady()) "Installeren via Shizuku (Play-herkomst blijft behouden)."
                else "Shizuku is niet actief: de APK komt in Downloads, installeer ze daarna met UnknownAuto.")
            .setPositiveButton(if (shizukuReady()) "Installeren" else "Downloaden") { _, _ -> download(a, r) }
            .setNegativeButton("Later", null)
            .show()
    }

    // ---------------- downloaden en controleren ----------------

    private fun download(a: Activity, r: Release) {
        toast(a, "Downloaden van ${r.version}…")
        Thread {
            try {
                val f = File(a.cacheDir, "update.apk")
                var url = URL(r.url); var c: HttpURLConnection
                var hops = 0
                while (true) {   // GitHub stuurt door naar een andere host
                    c = url.openConnection() as HttpURLConnection
                    c.instanceFollowRedirects = false; c.connectTimeout = 15000; c.readTimeout = 60000
                    if (c.responseCode in 300..399 && hops++ < 5) { url = URL(url, c.getHeaderField("Location")); continue }
                    break
                }
                if (c.responseCode != 200) error("HTTP ${c.responseCode}")
                c.inputStream.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                verify(a, f)
                main.post { install(a, f, r) }
            } catch (e: Exception) {
                main.post { toast(a, "Update mislukt: ${e.message ?: e.javaClass.simpleName}") }
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun verify(ctx: Context, f: File) {
        val pm = ctx.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val apk = pm.getPackageArchiveInfo(f.path, flags) ?: error("geen geldige APK")
        val me = pm.getPackageInfo(ctx.packageName, flags)
        if (apk.packageName != ctx.packageName) error("verkeerd pakket ${apk.packageName}")
        if (code(apk) <= code(me)) error("geen nieuwere versie (${apk.versionName})")
        if (sigs(apk) != sigs(me) || sigs(me).isEmpty()) error("andere ondertekening: niet geïnstalleerd")
    }

    @Suppress("DEPRECATION")
    private fun code(p: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun sigs(p: PackageInfo): Set<String> =
        (if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners?.toList() else p.signatures?.toList())
            ?.map { it.toCharsString() }?.toSet() ?: emptySet()

    // ---------------- installeren ----------------

    fun shizukuReady(): Boolean = try {
        Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) { false }

    private fun shizukuRunning(): Boolean = try { Shizuku.pingBinder() } catch (_: Throwable) { false }

    private fun install(a: Activity, f: File, r: Release) {
        if (shizukuRunning() && !shizukuReady()) {
            // eenmalig toestemming vragen, daarna opnieuw proberen
            Shizuku.addRequestPermissionResultListener(object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    Shizuku.removeRequestPermissionResultListener(this)
                    if (grantResult == PackageManager.PERMISSION_GRANTED) install(a, f, r) else toDownloads(a, f, r)
                }
            })
            Shizuku.requestPermission(SHIZUKU_CODE); return
        }
        if (!shizukuReady()) { toDownloads(a, f, r); return }
        toast(a, "Installeren van ${r.version}… de app sluit; open ze daarna opnieuw.")
        if (StatusBus.state.running) TrackingService.stop(a)
        Thread {
            val res = try { pmInstall(f) } catch (e: Throwable) { "fout: ${e.message ?: e.javaClass.simpleName}" }
            // bij succes wordt dit proces afgesloten door de installatie; enkel een fout komt hier terug
            main.post { if (!res.startsWith("Success")) { toast(a, "Installeren mislukt ($res). APK staat in Downloads."); toDownloads(a, f, r) } }
        }.start()
    }

    /** `pm install` als shell-gebruiker via Shizuku; de APK gaat via stdin (shell kan de app-map niet lezen). */
    private fun pmInstall(f: File): String {
        val cmd = arrayOf("pm", "install", "-r", "-i", "com.android.vending", "--user", "current", "-S", f.length().toString())
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        val p = m.invoke(null, cmd, null, null) as ShizukuRemoteProcess
        p.outputStream.use { o -> f.inputStream().use { it.copyTo(o) } }
        val out = p.inputStream.bufferedReader().readText() + p.errorStream.bufferedReader().readText()
        p.waitFor()
        return out.trim()
    }

    /** Zonder Shizuku: APK in Downloads zetten, installeren met UnknownAuto. */
    private fun toDownloads(a: Activity, f: File, r: Release) {
        val name = "trajectcontrole-${r.version}.apk"
        val ok = try {
            if (Build.VERSION.SDK_INT >= 29) {
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = a.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error("geen toegang")
                a.contentResolver.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
            } else {
                f.copyTo(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), name), true)
            }
            true
        } catch (_: Exception) { false }
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Versie ${r.version} gedownload")
            .setMessage(if (ok) "Staat in Downloads als $name.\nInstalleer ze met UnknownAuto (zoals altijd), dan blijft Android Auto werken." +
                    "\n\nTip: met Shizuku actief en toestemming voor deze app gebeurt dit voortaan met één tik."
                else "Opslaan in Downloads lukte niet. Download de APK via de release 'app-laatste' op GitHub.")
            .setPositiveButton("OK", null).show()
    }

    private fun toast(ctx: Context, t: String) = android.widget.Toast.makeText(ctx, t, android.widget.Toast.LENGTH_LONG).show()
}
