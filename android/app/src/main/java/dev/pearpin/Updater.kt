package dev.pearpin

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

// Updates the app the way Workman's Bible does: on launch and whenever the app
// comes back to the front (at most once an hour) it asks ilyaradchenko.com for
// the latest published release, and when that is newer it downloads the APK
// and installs it over this one. scripts/publish-release.sh puts releases
// there, so GitHub is not involved. Updates install in place only when signed
// with the same key as this app. It never posts a notification: news of an
// update shows as a banner in the app.
object Updater {
  private const val SITE = "https://ilyaradchenko.com/apps/pearpin"
  // The newest published release that isn't a prerelease. Drafts never show.
  private const val LATEST = "$SITE/releases/latest.json"
  // With Beta releases on: every published release, prereleases included.
  private const val RECENT = "$SITE/releases.json"
  private const val CHECK_EVERY = 60 * 60 * 1000L
  private const val PREFS = "updater"
  private const val TAG = "pearpin-update"

  data class Release(val version: String, val apkUrl: String, val size: Long)

  sealed interface State {
    data object Idle : State
    data class Available(val release: Release) : State
    data class Downloading(val release: Release, val progress: Float) : State
    data class Installing(val release: Release) : State
    data class Failed(val release: Release?, val error: String) : State
  }

  val state = MutableStateFlow<State>(State.Idle)
  @Volatile private var lastCheck = 0L
  @Volatile private var busy = false
  @Volatile private var pending: Release? = null

  fun currentVersion(context: Context): String =
    context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"

  fun autoInstall(context: Context) = prefs(context).getBoolean("auto", true)

  fun setAutoInstall(context: Context, on: Boolean) = prefs(context).edit().putBoolean("auto", on).apply()

  // Let published prereleases (0.3.0-beta.1) in too.
  fun beta(context: Context) = prefs(context).getBoolean("beta", false)

  fun setBeta(context: Context, on: Boolean) = prefs(context).edit().putBoolean("beta", on).apply()

  // Rate-limited unless forced. Installs on its own when allowed, else notifies.
  fun check(context: Context, force: Boolean = false) {
    val now = System.currentTimeMillis()
    if (busy || (!force && now - lastCheck < CHECK_EVERY)) return
    lastCheck = now
    val app = context.applicationContext

    thread(name = "update-check") {
      try {
        val release = fetchLatest(beta(app))
        if (release == null || !isNewer(release.version, currentVersion(app))) {
          if (state.value is State.Available || force) state.value = State.Idle
          if (force) toast(app, "pearpin ${currentVersion(app)} is up to date")
          return@thread
        }

        state.value = State.Available(release)
        if (autoInstall(app) && canInstallSilently(app)) install(app, release)
      } catch (e: Exception) {
        Log.w(TAG, "Update check failed", e)
        if (force) state.value = State.Failed(null, e.message ?: "Could not check for updates")
      }
    }
  }

  fun install(context: Context, release: Release) {
    if (busy) return
    busy = true
    pending = release
    val app = context.applicationContext

    thread(name = "update-install") {
      try {
        state.value = State.Downloading(release, 0f)
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
          setAppPackageName(app.packageName)
          if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)

        installer.openSession(id).use { session ->
          val conn = URL(release.apkUrl).openConnection() as HttpURLConnection
          conn.connectTimeout = 15_000
          conn.readTimeout = 30_000
          val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.size

          conn.inputStream.use { input ->
            session.openWrite("pearpin.apk", 0, total).use { out ->
              val buf = ByteArray(64 * 1024)
              var done = 0L
              var lastShown = 0f
              while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                done += n
                val p = if (total > 0) done.toFloat() / total else 0f
                if (p - lastShown >= 0.02f) {
                  lastShown = p
                  state.value = State.Downloading(release, p)
                }
              }
              session.fsync(out)
            }
          }

          state.value = State.Installing(release)
          val intent = Intent(app, UpdateReceiver::class.java).putExtra(EXTRA_VERSION, release.version)
          val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
          session.commit(PendingIntent.getBroadcast(app, id, intent, flags).intentSender)
        }
      } catch (e: Exception) {
        Log.w(TAG, "Update install failed", e)
        fail(release, e.message ?: "Download failed")
      }
    }
  }

  internal fun fail(release: Release?, error: String) {
    busy = false
    state.value = State.Failed(release, error)
  }

  // Android wants a tap to confirm and could not show its prompt (the app was
  // not on screen): offer the update again in the banner.
  internal fun needsUser() {
    busy = false
    state.value = pending?.let { State.Available(it) } ?: State.Idle
  }

  internal fun done() {
    busy = false
    state.value = State.Idle
  }

  // null: nothing published yet (404), or no installable APK.
  private fun fetchLatest(beta: Boolean): Release? {
    val conn = URL(if (beta) RECENT else LATEST).openConnection() as HttpURLConnection
    conn.connectTimeout = 15_000
    conn.readTimeout = 15_000
    conn.useCaches = false
    if (conn.responseCode == 404 && !beta) return null
    if (conn.responseCode != 200) throw IllegalStateException("The update server answered ${conn.responseCode}")

    val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
    if (!beta) return pickRelease(json)
    val list = json.optJSONArray("releases") ?: return null
    var best: Release? = null
    for (i in 0 until list.length()) {
      val r = pickRelease(list.optJSONObject(i) ?: continue) ?: continue
      if (best == null || isNewer(r.version, best.version)) best = r
    }
    return best
  }

  // A release with an installable pearpin-<version>-android.apk.
  private fun pickRelease(json: JSONObject): Release? {
    val version = json.optString("version").removePrefix("v").ifBlank { return null }
    val files = json.optJSONArray("files") ?: return null
    for (i in 0 until files.length()) {
      val f = files.optJSONObject(i) ?: continue
      val url = f.optString("url")
      if (f.optString("name").endsWith("-android.apk") && url.isNotBlank()) return Release(version, url, f.optLong("size"))
    }
    return null
  }

  // Android 12+ skips the prompt when this app installed itself last time.
  private fun canInstallSilently(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 31) return false
    val source = context.packageManager.getInstallSourceInfo(context.packageName)
    return source.installingPackageName == context.packageName
  }

  // Semver order: "0.2.0" > "0.1.9", a release beats a prerelease of the same
  // number ("0.2.0" > "0.2.0-beta.1"), and "0.2.0-beta.2" > "0.2.0-beta.1".
  fun isNewer(candidate: String, current: String) = compare(candidate, current) > 0

  fun compare(a: String, b: String): Int {
    val (aMain, aPre) = split(a)
    val (bMain, bPre) = split(b)
    for (i in 0 until maxOf(aMain.size, bMain.size)) {
      val x = aMain.getOrElse(i) { 0 }
      val y = bMain.getOrElse(i) { 0 }
      if (x != y) return x.compareTo(y)
    }
    if (aPre.isEmpty() && bPre.isEmpty()) return 0
    if (aPre.isEmpty()) return 1
    if (bPre.isEmpty()) return -1
    for (i in 0 until maxOf(aPre.size, bPre.size)) {
      val x = aPre.getOrNull(i) ?: return -1
      val y = bPre.getOrNull(i) ?: return 1
      if (x == y) continue
      val xn = x.toIntOrNull()
      val yn = y.toIntOrNull()
      if (xn != null && yn != null) return xn.compareTo(yn)
      if ((xn == null) != (yn == null)) return if (xn != null) -1 else 1 // numbers sort before words
      return x.compareTo(y)
    }
    return 0
  }

  private fun split(v: String): Pair<List<Int>, List<String>> {
    val dash = v.indexOf('-')
    val main = (if (dash < 0) v else v.substring(0, dash)).split('.').map { it.toIntOrNull() ?: 0 }
    val pre = if (dash < 0) emptyList() else v.substring(dash + 1).substringBefore('+').split('.')
    return main to pre
  }

  private fun toast(context: Context, text: String) {
    Handler(Looper.getMainLooper()).post { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
  }

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  const val EXTRA_VERSION = "version"
}

// Result of an install session.
class UpdateReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val version = intent.getStringExtra(Updater.EXTRA_VERSION) ?: ""
    when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
      PackageInstaller.STATUS_PENDING_USER_ACTION -> {
        @Suppress("DEPRECATION")
        val confirm = (if (Build.VERSION.SDK_INT >= 33) {
          intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
          intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }) ?: return
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Works while the app is open; from the background the banner offers
        // the update again next time the app opens.
        try {
          context.startActivity(confirm)
          Updater.done()
        } catch (e: Exception) {
          Log.w("pearpin-update", "Could not open the install prompt", e)
          Updater.needsUser()
        }
      }
      PackageInstaller.STATUS_SUCCESS -> {
        Updater.done()
      }
      else -> {
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val why = if (status == PackageInstaller.STATUS_FAILURE_CONFLICT || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) {
          "This build is signed with a different key. Uninstall pearpin, then install the new APK by hand."
        } else {
          message ?: "Install failed ($status)"
        }
        Updater.fail(null, why)
      }
    }
  }
}
