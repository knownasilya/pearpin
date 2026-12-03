package dev.pearpin.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.location.Location
import android.net.Uri
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import dev.pearpin.Fix
import kotlinx.coroutines.delay

fun copy(context: Context, text: String) {
  context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("pearpin", text))
  Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
}

// The current time, ticking every 15 s, so "4m ago" labels stay true.
val LocalNow = compositionLocalOf { System.currentTimeMillis() }

@Composable
fun ProvideNow(content: @Composable () -> Unit) {
  val now by produceState(System.currentTimeMillis()) {
    while (true) {
      delay(15_000)
      value = System.currentTimeMillis()
    }
  }
  CompositionLocalProvider(LocalNow provides now, content = content)
}

// "just now", "4 min ago", "2 h ago", then the clock time or the date.
fun ago(context: Context, at: Long, now: Long): String {
  val d = (now - at).coerceAtLeast(0)
  return when {
    d < DateUtils.MINUTE_IN_MILLIS -> "just now"
    d < DateUtils.HOUR_IN_MILLIS -> "${d / DateUtils.MINUTE_IN_MILLIS} min ago"
    d < 6 * DateUtils.HOUR_IN_MILLIS -> "${d / DateUtils.HOUR_IN_MILLIS} h ago"
    DateUtils.isToday(at) -> "at " + DateFormat.getTimeFormat(context).format(at)
    else -> DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL)
  }
}

// A fix older than this shows faded on the map.
const val STALE_AFTER = 15 * DateUtils.MINUTE_IN_MILLIS

fun isStale(fix: Fix, now: Long) = now - fix.at > STALE_AFTER

fun metersBetween(a: Fix, b: Fix): Float {
  val out = FloatArray(1)
  Location.distanceBetween(a.lat, a.lon, b.lat, b.lon, out)
  return out[0]
}

// "350 m", "2.4 km", "18 km".
fun distanceLabel(meters: Float): String = when {
  meters < 1000 -> "${(meters / 10).toInt() * 10} m"
  meters < 10_000 -> "%.1f km".format(meters / 1000)
  else -> "${(meters / 1000).toInt()} km"
}

// Hand the location to a maps or navigation app.
fun openInMaps(context: Context, fix: Fix, label: String) {
  val uri = Uri.parse("geo:${fix.lat},${fix.lon}?q=${fix.lat},${fix.lon}(${Uri.encode(label)})")
  try {
    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
  } catch (e: Exception) {
    Toast.makeText(context, "No maps app installed", Toast.LENGTH_SHORT).show()
  }
}
