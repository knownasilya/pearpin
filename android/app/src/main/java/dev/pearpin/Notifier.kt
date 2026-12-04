package dev.pearpin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import dev.pearpin.ui.distanceLabel
import dev.pearpin.ui.metersBetween

// pearpin keeps the notification area clear. Android insists on one
// notification while the service runs; it goes in a minimized channel (no
// status bar icon, folded at the bottom of the shade). The only notification
// that ever asks for attention is a friend's ping.
object Notifier {
  const val SERVICE_ID = 1
  private const val CHANNEL_SERVICE = "quiet"
  private const val CHANNEL_PINGS = "pings"
  // Channels from earlier versions. Android keeps a channel's importance once
  // made, so the quiet one has a new id and the old ones go.
  private val OLD_CHANNELS = listOf("service", "friends")
  private const val ACCENT = 0xFF5B7A14.toInt()

  fun createChannels(context: Context) {
    val nm = context.getSystemService(NotificationManager::class.java)
    for (id in OLD_CHANNELS) nm.deleteNotificationChannel(id)
    nm.createNotificationChannel(
      NotificationChannel(CHANNEL_SERVICE, "Running in the background", NotificationManager.IMPORTANCE_MIN).apply {
        description = "Android requires this while pearpin keeps your friends connected. It stays out of the way."
        setShowBadge(false)
      }
    )
    nm.createNotificationChannel(
      NotificationChannel(CHANNEL_PINGS, "Pings", NotificationManager.IMPORTANCE_HIGH).apply {
        description = "When a friend pings you"
      }
    )
  }

  // Shown for as long as the service runs, folded away. Says who can see you,
  // with Pause, for when someone does expand it.
  fun serviceNotification(context: Context, paused: Boolean, friends: List<Friend>): Notification {
    val with = friends.filter { it.sharing }
    val title = when {
      friends.isEmpty() -> "No friends yet"
      paused -> "Location sharing is paused"
      with.isEmpty() -> "Not sharing your location"
      with.size == 1 -> "Sharing your location with ${with[0].name}"
      with.size == 2 -> "Sharing your location with ${with[0].name} and ${with[1].name}"
      else -> "Sharing your location with ${with.size} friends"
    }

    val builder = Notification.Builder(context, CHANNEL_SERVICE)
      .setSmallIcon(R.drawable.ic_pin)
      .setColor(ACCENT)
      .setContentTitle(title)
      .setOngoing(true)
      .setShowWhen(false)
      .setContentIntent(openApp(context, null))

    if (friends.isNotEmpty() && with.isNotEmpty()) {
      val pause = PendingIntent.getBroadcast(
        context, 1,
        Intent(context, PauseReceiver::class.java).putExtra(PauseReceiver.EXTRA_ON, !paused),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
      builder.addAction(
        Notification.Action.Builder(
          Icon.createWithResource(context, if (paused) R.drawable.ic_play else R.drawable.ic_pause),
          if (paused) "Resume" else "Pause",
          pause,
        ).build()
      )
    }
    return builder.build()
  }

  fun updateService(context: Context, paused: Boolean, friends: List<Friend>) {
    context.getSystemService(NotificationManager::class.java)
      .notify(SERVICE_ID, serviceNotification(context, paused, friends))
  }

  // "Ana pinged you · 860 m away", with Ping back. Tapping opens the map on her.
  fun ping(context: Context, publicKey: String, name: String, friend: Friend?, me: Fix?) {
    val who = name.ifBlank { "A friend" }
    val fix = friend?.location
    val where = if (fix != null && me != null) "${distanceLabel(metersBetween(me, fix))} away" else null

    val back = PendingIntent.getBroadcast(
      context, requestCode(publicKey, 1),
      Intent(context, PingReceiver::class.java).putExtra(PingReceiver.EXTRA_KEY, publicKey),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val n = Notification.Builder(context, CHANNEL_PINGS)
      .setSmallIcon(R.drawable.ic_ping)
      .setColor(ACCENT)
      .setContentTitle("$who pinged you")
      .apply { if (where != null) setContentText(where) }
      .setCategory(Notification.CATEGORY_MESSAGE)
      .setAutoCancel(true)
      .setContentIntent(openApp(context, publicKey))
      .addAction(Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_ping), "Ping back", back).build())
      .build()
    context.getSystemService(NotificationManager::class.java).notify(pingId(publicKey), n)
  }

  fun cancelPing(context: Context, publicKey: String) {
    context.getSystemService(NotificationManager::class.java).cancel(pingId(publicKey))
  }

  private fun openApp(context: Context, focus: String?): PendingIntent = PendingIntent.getActivity(
    context, if (focus == null) 0 else requestCode(focus, 2),
    Intent(context, MainActivity::class.java)
      .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
      .apply { if (focus != null) putExtra(MainActivity.EXTRA_FOCUS, focus) },
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
  )

  // One ping notification per friend: a new ping replaces the last.
  private fun pingId(publicKey: String) = publicKey.hashCode() and 0x7fffffff or 0x100

  private fun requestCode(publicKey: String, slot: Int) = (publicKey.hashCode() and 0x0fffffff) * 4 + slot
}
