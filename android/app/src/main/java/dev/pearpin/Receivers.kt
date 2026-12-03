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
