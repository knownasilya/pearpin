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
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.util.Log

// This phone's own location, from Android's LocationManager (no Google Play
// services), with the battery in mind: no tracking, ever. fresh() takes one
// reading when the app opens, when a friend asks, or when you tap the locate
// button. It is skipped when the last reading is under a minute old, uses a
// recent reading another app made when there is one, and asks for balanced
// accuracy (Wi-Fi and cell, tens of meters), then one GPS try only when that
// finds nothing; each try gives up after 30 s.
class Tracker(private val context: Context, private val onFix: (Fix) -> Unit) {
  private val lm = context.getSystemService(LocationManager::class.java)
  private val main = Handler(Looper.getMainLooper())
  private var last = 0L
  private var asking: CancellationSignal? = null

  // One reading, unless a recent one will do.
  @SuppressLint("MissingPermission")
  fun fresh() {
    if (!Permissions.location(context)) return
    if (System.currentTimeMillis() - last < FRESH_ENOUGH || asking != null) return

    // A recent reading another app made is as good as a new one.
    lastKnown()?.takeIf { System.currentTimeMillis() - it.time < FRESH_ENOUGH }?.let { return deliver(it) }

    request(provider() ?: return, precise = false)
  }

  // Balanced first; when that finds nothing (Wi-Fi location off, no cell
  // fix), one precise try with GPS, still capped at 30 s.
  @SuppressLint("MissingPermission")
  private fun request(provider: String, precise: Boolean) {
    val signal = CancellationSignal()
    asking = signal
    // Give up rather than keep the radio on.
    main.postDelayed({ if (asking === signal) { signal.cancel(); asking = null } }, GIVE_UP_AFTER)
    val got = { loc: Location? -> done(signal, loc, precise) }

    try {
      if (Build.VERSION.SDK_INT >= 31) {
        val request = LocationRequest.Builder(0L)
          .setQuality(if (precise) LocationRequest.QUALITY_HIGH_ACCURACY else LocationRequest.QUALITY_BALANCED_POWER_ACCURACY)
          .setDurationMillis(GIVE_UP_AFTER)
          .build()
        lm.getCurrentLocation(provider, request, signal, context.mainExecutor) { got(it) }
      } else if (Build.VERSION.SDK_INT >= 30) {
        lm.getCurrentLocation(provider, signal, context.mainExecutor) { got(it) }
      } else {
        lateinit var one: Listener
        one = Listener { loc ->
          lm.removeUpdates(one)
          got(loc)
        }
        signal.setOnCancelListener { lm.removeUpdates(one) }
        lm.requestLocationUpdates(provider, 0L, 0f, one, Looper.getMainLooper())
      }
    } catch (e: Exception) {
      Log.w(TAG, "No location reading", e)
      asking = null
    }
  }

  fun stop() {
    asking?.cancel()
    asking = null
  }

  private fun done(signal: CancellationSignal, loc: Location?, precise: Boolean) {
    if (asking !== signal) return
    asking = null
    if (loc != null) return deliver(loc)
    if (!precise) preciseProvider()?.let { request(it, precise = true) }
  }

  // GPS: fused at high accuracy on Android 12+, else the GPS provider.
  private fun preciseProvider(): String? {
    if (!Permissions.precise(context)) return null
    if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)) return LocationManager.FUSED_PROVIDER
    return LocationManager.GPS_PROVIDER.takeIf { lm.isProviderEnabled(it) }
  }

  // Fused (Android 12+) balances by itself; before that, network first.
  private fun provider(): String? {
    if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)) return LocationManager.FUSED_PROVIDER
    if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) return LocationManager.NETWORK_PROVIDER
    if (Permissions.precise(context) && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) return LocationManager.GPS_PROVIDER
    return null
  }

  @SuppressLint("MissingPermission")
  private fun lastKnown(): Location? = lm.getProviders(true)
    .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
    .maxByOrNull { it.time }

  private fun deliver(loc: Location) {
    val at = if (loc.time > 0) loc.time else System.currentTimeMillis()
    if (at <= last) return
    last = at
    onFix(
      Fix(
        lat = loc.latitude,
        lon = loc.longitude,
        acc = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 0.0,
        at = at,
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
    // A reading this recent is shared as is instead of taking a new one.
    private const val FRESH_ENOUGH = 60_000L
    private const val GIVE_UP_AFTER = 30_000L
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

  // "Allow all the time": lets a friend's request get an answer while the
  // app is closed, and after a reboot.
  fun background(context: Context) = granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

  private fun granted(context: Context, permission: String) =
    context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
