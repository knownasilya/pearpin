package dev.pearpin.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.pearpin.Fix
import dev.pearpin.Friend
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.TilesOverlay

// Where the map should look. A new value (by id) moves the camera once.
data class Focus(val id: Long, val points: List<Fix>, val zoom: Double? = null)

// OpenStreetMap through osmdroid, with a marker for each friend that shares
// and a dot for this phone.
@Composable
fun FriendsMap(
  me: Fix?,
  friends: List<Friend>,
  now: Long,
  focus: Focus?,
  onTapFriend: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val dark = isSystemInDarkTheme()
  val palette = LocalExtra.current.avatars
  val meColor = androidx.compose.material3.MaterialTheme.colorScheme.primary
  var map by remember { mutableStateOf<MapView?>(null) }

  // osmdroid's tile servers ask every app to identify itself.
  remember {
    Configuration.getInstance().apply {
      userAgentValue = context.packageName
      osmdroidBasePath = context.cacheDir
      osmdroidTileCache = context.cacheDir.resolve("tiles")
    }
  }

  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(lifecycle, map) {
    val view = map
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME -> view?.onResume()
        Lifecycle.Event.ON_PAUSE -> view?.onPause()
        else -> {}
      }
    }
    lifecycle.addObserver(observer)
    onDispose { lifecycle.removeObserver(observer) }
  }

  AndroidView(
    modifier = modifier,
    factory = { ctx ->
      MapView(ctx).apply {
        setTileSource(TileSourceFactory.MAPNIK)
        setMultiTouchControls(true)
        zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        isTilesScaledToDpi = true
        minZoomLevel = 3.0
        controller.setZoom(4.0)
        controller.setCenter(GeoPoint(48.0, 10.0))
        if (dark) overlayManager.tilesOverlay.setColorFilter(TilesOverlay.INVERT_COLORS)
        map = this
      }
    },
    // Detach only when Compose is done with the view; a detached MapView has
    // no repository, and overlays made after that crash.
    onRelease = { view ->
      if (map === view) map = null
      view.onDetach()
    },
    update = { view ->
      if (view.repository == null) return@AndroidView
      view.overlays.clear()

      if (me != null) {
        // Accuracy circle, then the dot.
        val circle = Polygon(view).apply {
          points = Polygon.pointsAsCircle(GeoPoint(me.lat, me.lon), me.acc.coerceAtLeast(5.0))
          fillPaint.color = meColor.copy(alpha = 0.15f).toArgb()
          outlinePaint.color = meColor.copy(alpha = 0.4f).toArgb()
          outlinePaint.strokeWidth = 2f
          setOnClickListener { _, _, _ -> false }
        }
        view.overlays.add(circle)
        view.overlays.add(Marker(view).apply {
          position = GeoPoint(me.lat, me.lon)
          setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
          icon = dot(context, meColor.toArgb())
          title = "You"
          setOnMarkerClickListener { _, _ -> true }
        })
      }

      for (f in friends) {
        val fix = f.location ?: continue
        val color = palette[(f.name.hashCode() and 0x7fffffff) % palette.size]
        view.overlays.add(Marker(view).apply {
          position = GeoPoint(fix.lat, fix.lon)
          setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
          icon = pin(context, initials(f.name), color, dark)
          alpha = if (isStale(fix, now)) 0.55f else 1f
          setOnMarkerClickListener { _, _ ->
            onTapFriend(f.publicKey)
            true
          }
        })
      }
      view.invalidate()
    },
  )

  LaunchedEffect(map, focus?.id) {
    val view = map ?: return@LaunchedEffect
    val f = focus ?: return@LaunchedEffect
    val pts = f.points
    when {
      pts.isEmpty() -> {}
      pts.size == 1 -> view.controller.animateTo(GeoPoint(pts[0].lat, pts[0].lon), f.zoom ?: 16.0, 600L)
      else -> view.post {
        val box = BoundingBox.fromGeoPoints(pts.map { GeoPoint(it.lat, it.lon) })
        view.zoomToBoundingBox(box.increaseByScale(1.4f), true, 80)
      }
    }
  }
}

private fun dot(context: Context, color: Int): BitmapDrawable {
  val d = context.resources.displayMetrics.density
  val size = (22 * d).toInt()
  val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
  val c = Canvas(bmp)
  val p = Paint(Paint.ANTI_ALIAS_FLAG)
  p.color = android.graphics.Color.WHITE
  c.drawCircle(size / 2f, size / 2f, size / 2f, p)
  p.color = color
  c.drawCircle(size / 2f, size / 2f, size / 2f - 3 * d, p)
  return BitmapDrawable(context.resources, bmp)
}

// A round badge with initials and a small point at the bottom.
private fun pin(context: Context, letters: String, fill: Color, dark: Boolean): BitmapDrawable {
  val d = context.resources.displayMetrics.density
  val r = 20 * d
  val w = (2 * r + 4 * d).toInt()
  val h = (2 * r + 12 * d).toInt()
  val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
  val c = Canvas(bmp)
  val cx = w / 2f
  val cy = r + 2 * d
  val p = Paint(Paint.ANTI_ALIAS_FLAG)

  // Point.
  p.color = android.graphics.Color.WHITE
  val tip = android.graphics.Path().apply {
    moveTo(cx - 7 * d, cy + r - 4 * d)
    lineTo(cx + 7 * d, cy + r - 4 * d)
    lineTo(cx, h.toFloat())
    close()
  }
  c.drawPath(tip, p)

  // Ring and fill.
  c.drawCircle(cx, cy, r, p)
  p.color = fill.toArgb()
  c.drawCircle(cx, cy, r - 3 * d, p)

  // Letters.
  p.color = if (dark) android.graphics.Color.WHITE else 0xFF1A1C16.toInt()
  p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
  p.textSize = if (letters.length > 1) 14 * d else 17 * d
  p.textAlign = Paint.Align.CENTER
  val y = cy - (p.descent() + p.ascent()) / 2
  c.drawText(letters, cx, y, p)

  return BitmapDrawable(context.resources, bmp)
}
