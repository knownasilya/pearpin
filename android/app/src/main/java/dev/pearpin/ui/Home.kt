package dev.pearpin.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pearpin.Battery
import dev.pearpin.Fix
import dev.pearpin.Friend
import dev.pearpin.Hub
import dev.pearpin.Permissions
import dev.pearpin.PhoneName
import dev.pearpin.R

@Composable
fun HomeScreen(
  me: Fix?,
  paused: Boolean,
  friends: List<Friend>,
  onAddFriend: () -> Unit,
  onAskLocation: () -> Unit,
  onAskBackground: () -> Unit,
) {
  val context = LocalContext.current
  val now = LocalNow.current
  var selected by rememberSaveable { mutableStateOf<String?>(null) }
  var focusId by remember { mutableLongStateOf(0L) }
  var focus by remember { mutableStateOf<Focus?>(null) }
  fun look(points: List<Fix>, zoom: Double? = null) {
    focus = Focus(++focusId, points, zoom)
  }

  // Frame everyone once, when the first locations are in.
  var framed by rememberSaveable { mutableStateOf(false) }
  val located = friends.mapNotNull { it.location } + listOfNotNull(me)
  LaunchedEffect(located.isNotEmpty()) {
    if (!framed && located.isNotEmpty()) {
      framed = true
      look(located, zoom = 14.0)
    }
  }

  // Opened from a ping notification: show that friend.
  val focusKey by Hub.focus.collectAsStateWithLifecycle()
  LaunchedEffect(focusKey) {
    val key = focusKey ?: return@LaunchedEffect
    selected = key
    friends.find { it.publicKey == key }?.location?.let { look(listOf(it), 16.0) }
    framed = true
    Hub.focus.value = null
  }

  // Permissions can change in the system settings while we are away; the
  // activity bumps Hub.permissions when it comes back.
  Hub.permissions.collectAsStateWithLifecycle().value
  val hasLocation = Permissions.location(context)
  val hasBackground = Permissions.background(context)

  Column(Modifier.fillMaxSize()) {
    Box(Modifier.weight(1f).fillMaxWidth()) {
      FriendsMap(
        me = me,
        friends = friends,
        now = now,
        focus = focus,
        onTapFriend = { key ->
          selected = key
        },
        modifier = Modifier.fillMaxSize(),
      )

      Column(Modifier.align(Alignment.TopCenter)) {
        TopBar(paused, friends, Modifier)
        UpdateBanner()
        NoticeBanner(onShow = { key ->
          selected = key
          friends.find { it.publicKey == key }?.location?.let { look(listOf(it), 16.0) }
        })
      }

      Text(
        "© OpenStreetMap contributors",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
          .align(Alignment.BottomStart)
          .padding(8.dp)
          .clickable { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright"))) },
      )

      if (me != null) {
        SmallFloatingActionButton(
          onClick = {
            Hub.wantFix.value++
            look(listOf(me), 16.0)
          },
          modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
          containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        ) {
          Icon(painterResource(R.drawable.ic_my_location), contentDescription = "Show me", modifier = Modifier.size(20.dp))
        }
      }
    }

    Surface(
      shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
      color = MaterialTheme.colorScheme.surface,
      tonalElevation = 2.dp,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(Modifier.navigationBarsPadding().padding(top = 8.dp)) {
        when {
          !hasLocation -> Banner(
            "Location is off for pearpin",
            "Your friends can't see you until you allow it.",
            "Allow",
            onAskLocation,
          )
          friends.any { it.sharing } && !hasBackground -> Banner(
            "Answer friends while pearpin is closed",
            "Choose \"Allow all the time\" so a friend who opens pearpin can see where you are, even when your app is closed.",
            "Open settings",
            onAskBackground,
          )
          friends.isNotEmpty() && !Battery.exempt(context) && !Battery.bannerHidden(context) -> Banner(
            "Keep sharing in the background",
            "pearpin only reads your location when a friend asks, but Android may stop it in the background. Let it run.",
            "Allow",
            {
              context.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
              )
            },
            onClose = { Battery.setBannerHidden(context, true) },
          )
        }

        if (friends.isEmpty()) {
          Empty(onAddFriend)
        } else {
          LazyColumn(Modifier.heightIn(max = 360.dp)) {
            items(friends, key = { it.publicKey }) { f ->
              FriendRow(
                friend = f,
                me = me,
                now = now,
                open = selected == f.publicKey,
                onClick = {
                  selected = if (selected == f.publicKey) null else f.publicKey
                  f.location?.let { look(listOf(it), 16.0) }
                },
              )
            }
          }
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
          Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalButton(onClick = onAddFriend, modifier = Modifier.weight(1f)) {
              Icon(painterResource(R.drawable.ic_person_add), contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(8.dp))
              Text("Add a friend")
            }
            if (located.size > 1) {
              OutlinedButton(onClick = { look(located) }) { Text("Show all") }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun TopBar(paused: Boolean, friends: List<Friend>, modifier: Modifier) {
  val context = LocalContext.current
  var menu by remember { mutableStateOf(false) }
  var renaming by remember { mutableStateOf(false) }
  var updates by remember { mutableStateOf(false) }
  val with = friends.count { it.sharing }

  Row(
    modifier.fillMaxWidth().statusBarsPadding().padding(12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Surface(
      shape = CircleShape,
      color = if (paused) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
      shadowElevation = 3.dp,
      modifier = Modifier.weight(1f),
    ) {
      // As tall as the ⋮ button beside it, with or without Pause.
      Row(Modifier.height(48.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
          painterResource(R.drawable.ic_pin), contentDescription = null,
          tint = if (paused) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
          when {
            friends.isEmpty() -> "pearpin"
            paused -> "Sharing paused"
            with == 0 -> "Not sharing"
            with == 1 -> "Sharing with 1 friend"
            else -> "Sharing with $with friends"
          },
          style = MaterialTheme.typography.titleSmall,
          modifier = Modifier.weight(1f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (friends.isNotEmpty()) {
          TextButton(onClick = { Hub.pause(!paused) }) { Text(if (paused) "Resume" else "Pause") }
        }
      }
    }
    Spacer(Modifier.width(8.dp))
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerLowest, shadowElevation = 3.dp) {
      Box {
        IconButton(onClick = { menu = true }) {
          Icon(painterResource(R.drawable.ic_more_vert), contentDescription = "More")
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
          DropdownMenuItem(text = { Text("Change your name") }, onClick = { menu = false; renaming = true })
          DropdownMenuItem(text = { Text("Updates") }, onClick = { menu = false; updates = true })
          if (Battery.bannerHidden(context) && !Battery.exempt(context)) {
            DropdownMenuItem(text = { Text("Battery settings") }, onClick = {
              menu = false
              Battery.setBannerHidden(context, false)
            })
          }
        }
      }
    }
  }

  if (renaming) RenameDialog(onDismiss = { renaming = false })
  if (updates) {
    AlertDialog(
      onDismissRequest = { updates = false },
      title = { Text("Updates") },
      text = { UpdateSettings() },
      confirmButton = { TextButton(onClick = { updates = false }) { Text("Done") } },
    )
  }
}

@Composable
private fun RenameDialog(onDismiss: () -> Unit) {
  val context = LocalContext.current
  var name by remember { mutableStateOf(PhoneName.get(context)) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Your name") },
    text = {
      OutlinedTextField(
        value = name,
        onValueChange = { name = it.take(64) },
        singleLine = true,
        placeholder = { Text("Your name") },
        supportingText = { Text("Your friends see this name.") },
      )
    },
    confirmButton = {
      TextButton(enabled = name.isNotBlank(), onClick = {
        Hub.rename(context, name)
        onDismiss()
      }) { Text("Save") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

@Composable
private fun FriendRow(friend: Friend, me: Fix?, now: Long, open: Boolean, onClick: () -> Unit) {
  val context = LocalContext.current
  var removing by remember { mutableStateOf(false) }
  val fix = friend.location

  val status = when {
    !friend.theirSharing -> "Not sharing with you"
    fix == null -> if (friend.connected) "Waiting for a location" else "Not reachable yet"
    else -> buildList {
      if (me != null) add(distanceLabel(metersBetween(me, fix)))
      add(ago(context, fix.at, now))
      fix.battery?.let { add("battery $it%") }
    }.joinToString(" · ")
  }

  Column(
    Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .padding(horizontal = 16.dp, vertical = 10.dp)
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box {
        Avatar(friend.name, 44.dp)
        Box(Modifier.align(Alignment.BottomEnd)) {
          Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
            Box(Modifier.padding(2.dp)) { StatusDot(friend.connected, 10.dp) }
          }
        }
      }
      Spacer(Modifier.width(14.dp))
      Column(Modifier.weight(1f)) {
        Text(friend.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
          status,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      if (!friend.sharing) {
        Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.tertiaryContainer) {
          Text(
            "hidden",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
          )
        }
      }
    }

    AnimatedVisibility(open) {
      Column(Modifier.padding(top = 10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          val tight = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp)
          FilledTonalButton(onClick = { Hub.ping(friend.publicKey) }, contentPadding = tight) {
            Icon(painterResource(R.drawable.ic_ping), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (friend.pinging) "Pinging…" else "Ping")
          }
          OutlinedButton(onClick = { Hub.locate(friend.publicKey) }, enabled = friend.connected && friend.theirSharing, contentPadding = tight) {
            Icon(painterResource(R.drawable.ic_refresh), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Refresh")
          }
          if (fix != null) {
            OutlinedButton(onClick = { openInMaps(context, fix, friend.name) }, contentPadding = tight) {
              Icon(painterResource(R.drawable.ic_directions), contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(6.dp))
              Text("Directions")
            }
          }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f)) {
            Text("Share my location", style = MaterialTheme.typography.bodyLarge)
            Text(
              if (friend.sharing) "${friend.name} sees where you are" else "Hidden from ${friend.name}",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Switch(checked = friend.sharing, onCheckedChange = { Hub.share(friend.publicKey, it) })
        }
        TextButton(onClick = { removing = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
          Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
          Spacer(Modifier.width(6.dp))
          Text("Remove ${friend.name}", color = MaterialTheme.colorScheme.error)
        }
      }
    }
  }

  if (removing) {
    AlertDialog(
      onDismissRequest = { removing = false },
      title = { Text("Remove ${friend.name}?") },
      text = { Text("You stop seeing each other's location, on both phones. To share again, add each other again.") },
      confirmButton = {
        TextButton(onClick = {
          removing = false
          Hub.unpair(friend.publicKey)
        }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
      },
      dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel") } },
    )
  }
}

@Composable
private fun Banner(title: String, body: String, action: String, onAction: () -> Unit, onClose: (() -> Unit)? = null) {
  var hidden by remember { mutableStateOf(false) }
  if (hidden) return
  Surface(
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.secondaryContainer,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
  ) {
    Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 8.dp, end = 4.dp)) {
      Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
        Spacer(Modifier.height(2.dp))
        Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
        TextButton(onClick = onAction, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text(action) }
      }
      if (onClose != null) {
        IconButton(onClick = { hidden = true; onClose() }) {
          Icon(painterResource(R.drawable.ic_close), contentDescription = "Close", modifier = Modifier.size(18.dp))
        }
      }
    }
  }
}

@Composable
private fun Empty(onAddFriend: () -> Unit) {
  Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Text("No friends yet", style = MaterialTheme.typography.titleLarge)
    Spacer(Modifier.height(6.dp))
    Text(
      "Add someone by scanning each other's code. Only the friends you add can see you.",
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(16.dp))
    Button(onClick = onAddFriend, modifier = Modifier.fillMaxWidth().height(52.dp)) {
      Icon(painterResource(R.drawable.ic_person_add), contentDescription = null, modifier = Modifier.size(20.dp))
      Spacer(Modifier.width(10.dp))
      Text("Add a friend", style = MaterialTheme.typography.titleMedium)
    }
  }
}

// "Ana pinged you" over the map while the app is open, instead of a
// notification. Tap to show her; it goes away on its own.
@Composable
private fun NoticeBanner(onShow: (String) -> Unit) {
  val notice by Hub.notice.collectAsStateWithLifecycle()
  LaunchedEffect(notice) {
    if (notice != null) {
      kotlinx.coroutines.delay(5_000)
      Hub.notice.value = null
    }
  }
  AnimatedVisibility(notice != null) {
    val n = notice ?: return@AnimatedVisibility
    Surface(
      shape = MaterialTheme.shapes.medium,
      color = MaterialTheme.colorScheme.primaryContainer,
      shadowElevation = 3.dp,
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp)
        .clickable {
          n.friend?.let(onShow)
          Hub.notice.value = null
        },
    ) {
      Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_ping), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(n.text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
      }
    }
  }
}
