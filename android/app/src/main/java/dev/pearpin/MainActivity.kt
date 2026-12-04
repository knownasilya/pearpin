package dev.pearpin

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pearpin.ui.AddFriendScreen
import dev.pearpin.ui.HomeScreen
import dev.pearpin.ui.OnboardScreen
import dev.pearpin.ui.PearpinTheme
import dev.pearpin.ui.ProvideNow

class MainActivity : ComponentActivity() {
  companion object {
    const val EXTRA_FOCUS = "focus"
  }

  // From a ping notification: show that friend.
  private fun handleFocus(intent: Intent?) {
    intent?.getStringExtra(EXTRA_FOCUS)?.let {
      Hub.focus.value = it
      Notifier.cancelPing(this, it)
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    handleFocus(intent)
  }

  override fun onStart() {
    super.onStart()
    Hub.visible.value = true
  }

  override fun onStop() {
    super.onStop()
    Hub.visible.value = false
  }

  // Back from the system settings, or from a permission dialog.
  override fun onResume() {
    super.onResume()
    Hub.permissions.value++
    Updater.check(this)
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    Hub.permissions.value++
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    PinService.start(this)
    handleFocus(intent)

    setContent {
      PearpinTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          ProvideNow { App(::askLocation, ::askBackground) }
        }
      }
    }
  }

  // Location while the app is in use, and notifications for the service.
  private fun askLocation() {
    val wanted = mutableListOf<String>()
    if (!Permissions.location(this)) {
      // After two refusals Android stops showing the dialog: go to settings.
      if (asked() && !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) return openAppSettings()
      wanted += listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
    if (wanted.isEmpty()) return
    markAsked()
    requestPermissions(wanted.toTypedArray(), 1)
  }

  // "Allow all the time". Android 11+ only offers it in the settings.
  private fun askBackground() {
    if (!Permissions.location(this)) return askLocation()
    if (Build.VERSION.SDK_INT >= 30) openAppSettings()
    else requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
  }

  private fun openAppSettings() {
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
  }

  private fun asked() = getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("askedLocation", false)

  private fun markAsked() = getSharedPreferences("app", Context.MODE_PRIVATE).edit().putBoolean("askedLocation", true).apply()
}

object Onboarding {
  fun done(context: Context) = context.getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("onboarded", false)

  fun finish(context: Context) = context.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putBoolean("onboarded", true).apply()
}

private val order = listOf("splash", "onboard", "home", "add")

@Composable
private fun App(askLocation: () -> Unit, askBackground: () -> Unit) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val online by Hub.online.collectAsStateWithLifecycle()
  val me by Hub.me.collectAsStateWithLifecycle()
  val paused by Hub.paused.collectAsStateWithLifecycle()
  val friends by Hub.friends.collectAsStateWithLifecycle()
  var screen by rememberSaveable { mutableStateOf(if (Onboarding.done(context)) "home" else "onboard") }

  val target = if (!online && screen != "onboard") "splash" else screen

  BackHandler(enabled = target == "add") { screen = "home" }

  AnimatedContent(
    targetState = target,
    transitionSpec = {
      val dir = if (order.indexOf(targetState) > order.indexOf(initialState)) 1 else -1
      (slideInHorizontally { it / 6 * dir } + fadeIn()) togetherWith (slideOutHorizontally { -it / 6 * dir } + fadeOut())
    },
    label = "screen",
  ) { s ->
    when (s) {
      "splash" -> Splash()
      "onboard" -> OnboardScreen(onAskLocation = askLocation, onDone = {
        Onboarding.finish(context)
        screen = "home"
      })
      "add" -> AddFriendScreen(onBack = { screen = "home" }, onDone = { screen = "home" })
      else -> HomeScreen(
        me = me,
        paused = paused,
        friends = friends,
        onAddFriend = { screen = "add" },
        onAskLocation = askLocation,
        onAskBackground = askBackground,
      )
    }
  }
}

@Composable
private fun Splash() {
  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    Box(
      Modifier.size(72.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(22.dp)),
      contentAlignment = Alignment.Center,
    ) {
      Icon(painterResource(R.drawable.ic_pin), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(36.dp))
    }
  }
}
