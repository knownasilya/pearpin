package dev.pearpin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon

object Notifier {
  const val SERVICE_ID = 1
  private const val CHANNEL_SERVICE = "service"
  private const val CHANNEL_FRIENDS = "friends"
  private const val ACCENT = 0xFF5B7A14.toInt()

  fun createChannels(context: Context) {
    val nm = context.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(
      NotificationChannel(CHANNEL_SERVICE, "Location sharing", NotificationManager.IMPORTANCE_LOW).apply {
        description = "Shows while pearpin shares your location or listens for friends"
        setShowBadge(false)
      }
    )
    nm.createNotificationChannel(
      NotificationChannel(CHANNEL_FRIENDS, "Friends", NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = "When a friend removes you"
      }
    )
  }

  // Android shows this one for as long as the service runs. It always says
  // who sees your location, and pauses sharing in one tap.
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
    val up = friends.count { it.connected }
    val text = when {
      friends.isEmpty() -> "Add a friend to start"
      up == 0 -> "Waiting for your friends' phones"
      else -> "$up of ${friends.size} friends online"
    }

    val builder = Notification.Builder(context, CHANNEL_SERVICE)
      .setSmallIcon(R.drawable.ic_pin)
      .setColor(ACCENT)
      .setContentTitle(title)
      .setContentText(text)
      .setOngoing(true)
      .setShowWhen(false)
      .setContentIntent(openApp(context))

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

  fun removed(context: Context, name: String) {
    val n = Notification.Builder(context, CHANNEL_FRIENDS)
      .setSmallIcon(R.drawable.ic_pin)
      .setColor(ACCENT)
      .setContentTitle("${name.ifBlank { "A friend" }} removed you")
      .setContentText("You no longer see each other's location.")
      .setAutoCancel(true)
      .setContentIntent(openApp(context))
      .build()
    context.getSystemService(NotificationManager::class.java).notify(name.hashCode(), n)
  }

  private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
    context, 0,
    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
  )
}
