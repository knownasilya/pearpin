package dev.pearpin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

// "Pause" / "Resume" on the service notification.
class PauseReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    PinService.start(context)
    Hub.pause(intent.getBooleanExtra(EXTRA_ON, true))
  }

  companion object {
    const val EXTRA_ON = "on"
  }
}

class BootReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    PinService.start(context)
  }
}

// "Ping back" on a ping notification.
class PingReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val key = intent.getStringExtra(EXTRA_KEY) ?: return
    PinService.start(context)
    Hub.ping(key)
    Notifier.cancelPing(context, key)
  }

  companion object {
    const val EXTRA_KEY = "publicKey"
  }
}
