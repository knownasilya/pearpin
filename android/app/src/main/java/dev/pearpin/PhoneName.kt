package dev.pearpin

import android.content.Context

// Your name, as friends see it. Asked for at first start; never the phone's
// device name ("sdk_gphone64_x86_64", "Pixel 8"), which says nothing about who
// is on the map.
object PhoneName {
  private const val PREFS = "phone"

  fun get(context: Context): String =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("name", null)?.trim().orEmpty()

  fun set(context: Context, name: String) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("name", clean(name)).apply()
  }

  fun clean(name: String) = name.trim().take(64)
}
