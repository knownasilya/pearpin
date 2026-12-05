package dev.pearpin

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.json.JSONObject
import to.holepunch.bare.kit.IPC
import to.holepunch.bare.kit.Worklet

// Keeps the Bare worklet (and so the DHT server and the links to friends)
// alive in the background, and gives it this phone's location when the app
// opens or a friend asks (no tracking; see Tracker). Android needs a
// foreground service for both; its type is "location" once the user allowed
// location access, else "remoteMessaging" so friends' updates still come in.
class PinService : Service() {
  private var worklet: Worklet? = null
  private var ipc: IPC? = null
  private val inbox = ByteArrayOutputStream()
  private val outbox = ArrayDeque<ByteBuffer>()
  private var writing = false
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private lateinit var tracker: Tracker
  private val ticker = android.os.Handler(android.os.Looper.getMainLooper())
  private val checkUpdates = object : Runnable {
    override fun run() {
      Updater.check(this@PinService)
      ticker.postDelayed(this, 60 * 60 * 1000L)
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    Notifier.createChannels(this)
    goForeground()

    tracker = Tracker(this) { Hub.location(it) }
    startWorklet()
    ticker.post(checkUpdates)

    // No tracking: one reading when the app comes on screen, and every
    // friend is asked for theirs (at most once a minute; see locateAll).
    scope.launch {
      Hub.visible.collectLatest { visible ->
        if (!visible) return@collectLatest
        tracker.fresh()
        Hub.command("locate-all")
      }
    }

    // The locate button on the map.
    scope.launch {
      Hub.wantFix.collectLatest { if (it > 0) tracker.fresh() }
    }

    // Location access granted (or taken away) while we run.
    scope.launch {
      Hub.permissions.collectLatest {
        goForeground()
        if (Hub.visible.value) tracker.fresh()
      }
    }

    // Keep the notification true.
    scope.launch {
      combine(Hub.paused, Hub.friends) { paused, friends -> paused to friends }.collectLatest { (paused, friends) ->
        Notifier.updateService(this@PinService, paused, friends)
      }
    }
  }

  // Android wants startForeground() after every startForegroundService().
  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    goForeground()
    return START_STICKY
  }

  private fun goForeground() {
    val notification = Notifier.serviceNotification(this, Hub.paused.value, Hub.friends.value)
    val messaging = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
    val withLocation = if (Permissions.location(this)) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or messaging else messaging
    try {
      startForeground(Notifier.SERVICE_ID, notification, withLocation)
    } catch (e: SecurityException) {
      // Started from the background (after a reboot, say) without "Allow all
      // the time": Android refuses location here, so only listen for friends.
      Log.w(TAG, "No location in the background", e)
      startForeground(Notifier.SERVICE_ID, notification, messaging)
    }
  }

  override fun onDestroy() {
    ticker.removeCallbacks(checkUpdates)
    scope.cancel()
    tracker.stop()
    Hub.detach()
    ipc?.close()
    worklet?.terminate()
    ipc = null
    worklet = null
    super.onDestroy()
  }

  private fun startWorklet() {
    val w = Worklet(Worklet.Options())
    w.start("/app.bundle", assets.open("app.bundle"), null)

    // The IPC only gets a working pipe once the worklet runs.
    val channel = IPC(w)
    worklet = w
    ipc = channel
    channel.readable { drain() }

    write(JSONObject().put("type", "init").put("dir", filesDir.absolutePath).put("name", PhoneName.get(this)))
    Hub.attach { write(it) }
  }

  // Read whatever the worklet wrote and split it into JSON lines.
  private fun drain() {
    val channel = ipc ?: return
    while (true) {
      val data = channel.read() ?: break
      if (data.limit() == 0) {
        Log.w(TAG, "Worklet closed its IPC")
        Hub.online.value = false
        channel.readable(null)
        break
      }
      val bytes = ByteArray(data.remaining())
      data.get(bytes)
      inbox.write(bytes)
    }

    val buf = inbox.toByteArray()
    var start = 0
    for (i in buf.indices) {
      if (buf[i] != '\n'.code.toByte()) continue
      val line = String(buf, start, i - start, Charsets.UTF_8)
      start = i + 1
      if (line.isNotBlank()) {
        try {
          onEvent(JSONObject(line))
        } catch (e: Exception) {
          Log.e(TAG, "Bad event from worklet: $line", e)
        }
      }
    }
    inbox.reset()
    inbox.write(buf, start, buf.size - start)
  }

  private fun write(obj: JSONObject) {
    val bytes = (obj.toString() + "\n").toByteArray(Charsets.UTF_8)
    val buf = ByteBuffer.allocateDirect(bytes.size)
    buf.put(bytes)
    buf.flip()
    outbox.addLast(buf)
    pump()
  }

  // IPC.write(data, callback) in Bare Kit 2.5.5 crashes when the pipe is not
  // ready (write returns -2), so drive the plain write ourselves: -1 means
  // closed, other negatives mean "wait for writable".
  private fun pump() {
    val channel = ipc ?: return
    while (outbox.isNotEmpty()) {
      val next = outbox.first()
      val n = channel.write(next.slice())
      if (n == -1) {
        Log.e(TAG, "IPC closed, dropping ${outbox.size} commands")
        outbox.clear()
        break
      }
      if (n < 0) break
      next.position(next.position() + n)
      if (next.hasRemaining()) break
      outbox.removeFirst()
    }

    val waiting = outbox.isNotEmpty()
    if (waiting != writing) {
      writing = waiting
      channel.writable(if (waiting) IPC.PollCallback { pump() } else null)
    }
  }

  private fun onEvent(event: JSONObject) {
    when (event.optString("type")) {
      "ready" -> {
        Hub.applyState(event)
        Hub.online.value = true
      }
      "state" -> Hub.applyState(event)
      "invite" -> Hub.invite.value = event.optString("code")
      "paired" -> Hub.pairing.value = Pairing.Done(event.getJSONObject("friend").optString("name"))
      "pair-error" -> Hub.pairing.value = Pairing.Failed(event.optString("error"))
      // A friend asked where we are.
      "locate" -> tracker.fresh()
      // A friend pinged us: the one thing that may show a notification.
      "ping" -> {
        val key = event.optString("publicKey")
        val name = event.optString("name")
        if (Hub.visible.value) Hub.notice.value = Notice("$name pinged you", key)
        else Notifier.ping(this, key, name, Hub.friends.value.find { it.publicKey == key }, Hub.me.value)
      }
      "pinged" -> if (Hub.visible.value) Hub.notice.value = Notice("${event.optString("name")} got your ping", event.optString("publicKey"))
      "removed" -> if (Hub.visible.value) Hub.notice.value = Notice("${event.optString("name")} removed you")
      "error" -> {
        Log.e(TAG, event.optString("error"))
        Hub.lastError.value = event.optString("error")
      }
    }
  }

  companion object {
    private const val TAG = "pearpin"

    fun start(context: Context) {
      context.startForegroundService(Intent(context, PinService::class.java))
    }
  }
}
