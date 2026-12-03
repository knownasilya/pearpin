package dev.pearpin

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

// This phone's own location, from Android's LocationManager (no Google Play
// services). Uses the fused provider where Android has one (12+), else GPS
// and network together.
class Tracker(private val context: Context, private val onFix: (Fix) -> Unit) {
  enum class Mode { OFF, BACKGROUND, LIVE }

  private val lm = context.getSystemService(LocationManager::class.java)
  private val main = Handler(Looper.getMainLooper())
  private var mode = Mode.OFF
  private val listener = Listener { deliver(it) }

  fun set(next: Mode) {
    if (next == mode) return
    stop()
    if (next == Mode.OFF || !Permissions.location(context)) return
    mode = next
    request(next)
  }

  fun stop() {
    if (mode == Mode.OFF) return
    lm.removeUpdates(listener)
    mode = Mode.OFF
  }

  // A friend asked where we are: one fresh, accurate fix.
  @SuppressLint("MissingPermission")
  fun once() {
    if (!Permissions.location(context)) return
    val provider = bestProvider(precise = true) ?: return
    try {
      if (Build.VERSION.SDK_INT >= 30) {
        lm.getCurrentLocation(provider, null, context.mainExecutor) { loc -> loc?.let(::deliver) }
      } else {
        lateinit var one: Listener
        one = Listener { loc ->
          lm.removeUpdates(one)
          deliver(loc)
        }
        lm.requestLocationUpdates(provider, 0L, 0f, one, Looper.getMainLooper())
        main.postDelayed({ lm.removeUpdates(one) }, 60_000)
      }
    } catch (e: Exception) {
      Log.w(TAG, "One-shot fix failed", e)
    }
  }

  @SuppressLint("MissingPermission")
  private fun request(mode: Mode) {
    val live = mode == Mode.LIVE
    // Live: every 5 s while the map is open. Background: about once a minute,
    // and the fused provider batches to save battery.
    val interval = if (live) 5_000L else 60_000L
    try {
      lastKnown()?.let(::deliver)
      if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)) {
        val request = LocationRequest.Builder(interval)
          .setQuality(if (live) LocationRequest.QUALITY_HIGH_ACCURACY else LocationRequest.QUALITY_BALANCED_POWER_ACCURACY)
          .setMinUpdateIntervalMillis(interval / 2)
          .build()
        lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER, request, context.mainExecutor, listener)
      } else {
        for (p in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) {
          if (!lm.isProviderEnabled(p)) continue
          if (p == LocationManager.GPS_PROVIDER && !live && !Permissions.precise(context)) continue
          lm.requestLocationUpdates(p, interval, 0f, listener, Looper.getMainLooper())
        }
      }
    } catch (e: Exception) {
      Log.w(TAG, "Could not start location updates", e)
      this.mode = Mode.OFF
    }
  }

  @SuppressLint("MissingPermission")
  private fun lastKnown(): Location? = lm.getProviders(true)
    .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
    .maxByOrNull { it.time }

  private fun bestProvider(precise: Boolean): String? {
    if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)) return LocationManager.FUSED_PROVIDER
    if (precise && Permissions.precise(context) && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) return LocationManager.GPS_PROVIDER
    if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) return LocationManager.NETWORK_PROVIDER
    return null
  }

  private fun deliver(loc: Location) {
    onFix(
      Fix(
        lat = loc.latitude,
        lon = loc.longitude,
        acc = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 0.0,
        at = if (loc.time > 0) loc.time else System.currentTimeMillis(),
        speed = if (loc.hasSpeed()) loc.speed.toDouble() else null,
        bearing = if (loc.hasBearing()) loc.bearing.toDouble() else null,
        battery = battery(),
      )
    )
  }

  private fun battery(): Int? {
    val level = context.getSystemService(BatteryManager::class.java)
      .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    return if (level in 0..100) level else null
  }

  companion object {
    private const val TAG = "pearpin"
  }
}

// Android 10 calls every LocationListener method, and only 11+ has defaults
// for the provider ones, so spell them all out.
private class Listener(private val onFix: (Location) -> Unit) : LocationListener {
  override fun onLocationChanged(location: Location) = onFix(location)
  override fun onProviderEnabled(provider: String) {}
  override fun onProviderDisabled(provider: String) {}
  @Deprecated("Deprecated in Android")
  override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
}

object Permissions {
  fun location(context: Context) =
    granted(context, Manifest.permission.ACCESS_FINE_LOCATION) || granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)

  fun precise(context: Context) = granted(context, Manifest.permission.ACCESS_FINE_LOCATION)

  // "Allow all the time": lets sharing start again after a reboot without
  // opening the app.
  fun background(context: Context) = granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

  private fun granted(context: Context, permission: String) =
    context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
