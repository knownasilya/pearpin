package dev.pearpin

import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

// A location fix: this phone's, or the last one a friend sent.
data class Fix(
  val lat: Double,
  val lon: Double,
  val acc: Double,
  val at: Long,
  val speed: Double? = null,
  val bearing: Double? = null,
  val battery: Int? = null,
) {
  fun toJson(): JSONObject = JSONObject()
    .put("lat", lat).put("lon", lon).put("acc", acc).put("at", at)
    .apply {
      speed?.let { put("speed", it) }
      bearing?.let { put("bearing", it) }
      battery?.let { put("battery", it) }
    }
}

// sharing: this phone shows its location to them. theirSharing: they show
// theirs here; when they stop, their last location is forgotten (null).
data class Friend(
  val publicKey: String,
  val name: String,
  val pairedAt: Long,
  val sharing: Boolean,
  val theirSharing: Boolean,
  val location: Fix?,
  val seenAt: Long?,
  val connected: Boolean,
  // A ping to them that has not reached their phone yet.
  val pinging: Boolean = false,
)

// A short message over the map: "Ana pinged you", "Ben got your ping".
data class Notice(val text: String, val friend: String? = null, val at: Long = System.currentTimeMillis())

sealed interface Pairing {
  data object Idle : Pairing
  data object Busy : Pairing
  data class Done(val name: String) : Pairing
  data class Failed(val error: String) : Pairing
}

// App-wide state, fed by the worklet through PinService and read by the UI.
// Commands to the worklet queue here while the service is not running.
object Hub {
  val online = MutableStateFlow(false)
  val me = MutableStateFlow<Fix?>(null)
  val paused = MutableStateFlow(false)
  val friends = MutableStateFlow<List<Friend>>(emptyList())
  val invite = MutableStateFlow<String?>(null)
  val pairing = MutableStateFlow<Pairing>(Pairing.Idle)
  val lastError = MutableStateFlow<String?>(null)
  // The app is on screen: track faster so the map feels live.
  val visible = MutableStateFlow(false)
  // Bumped when location permission may have changed, so the service rechecks.
  val permissions = MutableStateFlow(0)
  val notice = MutableStateFlow<Notice?>(null)
  // A friend to show on the map, set when a ping notification is tapped.
  val focus = MutableStateFlow<String?>(null)

  private val main = Handler(Looper.getMainLooper())
  private val queue = ArrayDeque<JSONObject>()
  private var sink: ((JSONObject) -> Unit)? = null

  fun attach(send: (JSONObject) -> Unit) {
    main.post {
      sink = send
      while (queue.isNotEmpty()) send(queue.removeFirst())
    }
  }

  fun detach() {
    main.post {
      sink = null
      online.value = false
    }
  }

  fun command(type: String, vararg fields: Pair<String, Any?>) {
    val cmd = JSONObject().put("type", type)
    for ((k, v) in fields) cmd.put(k, v)
    main.post { sink?.invoke(cmd) ?: queue.addLast(cmd) }
  }

  // Show a one-time code that a friend scans.
  fun startInvite() {
    pairing.value = Pairing.Idle
    command("invite")
  }

  fun cancelInvite() = command("cancel-invite")

  // Scan a friend's code.
  fun pair(code: String, phoneName: String) {
    pairing.value = Pairing.Busy
    command("rename", "name" to phoneName)
    command("pair", "code" to code.trim(), "name" to phoneName)
  }

  fun rename(context: Context, name: String) {
    PhoneName.set(context, name)
    command("rename", "name" to PhoneName.clean(name))
  }

  fun location(fix: Fix) {
    me.value = fix
    command("location", "fix" to fix.toJson())
  }

  fun share(publicKey: String, on: Boolean) {
    friends.value = friends.value.map { if (it.publicKey == publicKey) it.copy(sharing = on) else it }
    command("share", "publicKey" to publicKey, "on" to on)
  }

  fun pause(on: Boolean) {
    paused.value = on
    command("pause", "on" to on)
  }

  fun locate(publicKey: String) = command("locate", "publicKey" to publicKey)

  fun ping(publicKey: String) {
    friends.value = friends.value.map { if (it.publicKey == publicKey) it.copy(pinging = true) else it }
    command("ping", "publicKey" to publicKey)
  }

  fun unpair(publicKey: String) = command("unpair", "publicKey" to publicKey)

  // Whether the phone needs to track itself at all.
  fun sharingWithAnyone() = !paused.value && friends.value.any { it.sharing }

  fun applyState(event: JSONObject) {
    paused.value = event.optBoolean("paused")
    me.value = event.optJSONObject("me")?.let(::parseFix) ?: me.value
    invite.value = if (event.isNull("invite")) null else event.optString("invite").ifBlank { null }
    event.optJSONArray("friends")?.let { arr ->
      friends.value = (0 until arr.length()).map { parseFriend(arr.getJSONObject(it)) }
    }
  }

  fun parseFriend(o: JSONObject) = Friend(
    publicKey = o.getString("publicKey"),
    name = o.optString("name").ifBlank { "friend" },
    pairedAt = o.optLong("pairedAt"),
    sharing = o.optBoolean("sharing", true),
    theirSharing = o.optBoolean("theirSharing", true),
    location = o.optJSONObject("location")?.let(::parseFix),
    seenAt = if (o.isNull("seenAt") || !o.has("seenAt")) null else o.optLong("seenAt"),
    connected = o.optBoolean("connected"),
    pinging = o.optBoolean("pinging"),
  )

  fun parseFix(o: JSONObject) = Fix(
    lat = o.getDouble("lat"),
    lon = o.getDouble("lon"),
    acc = o.optDouble("acc", 0.0),
    at = o.optLong("at"),
    speed = if (o.has("speed")) o.optDouble("speed") else null,
    bearing = if (o.has("bearing")) o.optDouble("bearing") else null,
    battery = if (o.has("battery")) o.optInt("battery") else null,
  )
}
