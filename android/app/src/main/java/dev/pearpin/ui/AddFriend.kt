package dev.pearpin.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dev.pearpin.Hub
import dev.pearpin.Pairing
import dev.pearpin.PhoneName
import dev.pearpin.R

// Two phones become friends when one scans the other's code. Both ways work:
// show yours, or scan theirs.
@Composable
fun AddFriendScreen(onBack: () -> Unit, onDone: () -> Unit) {
  val pairing by Hub.pairing.collectAsStateWithLifecycle()
  val invite by Hub.invite.collectAsStateWithLifecycle()

  // The invite is open only while this screen shows.
  DisposableEffect(Unit) {
    Hub.startInvite()
    onDispose { Hub.cancelInvite() }
  }

  Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
    if (pairing !is Pairing.Done) {
      IconButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp, top = 8.dp)) {
        Icon(painterResource(R.drawable.ic_back), contentDescription = "Back")
      }
    }
    when (val p = pairing) {
      is Pairing.Done -> Success(p.name, onDone)
      else -> Steps(invite, p)
    }
  }
}

@Composable
private fun Steps(invite: String?, pairing: Pairing) {
  val context = LocalContext.current
  var code by rememberSaveable { mutableStateOf("") }
  var typing by rememberSaveable { mutableStateOf(false) }
  val busy = pairing == Pairing.Busy
  val name = PhoneName.get(context)

  val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
    result.contents?.let {
      code = it
      Hub.pair(it, name)
    }
  }

  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
    Text("Add a friend", style = MaterialTheme.typography.displaySmall)
    Spacer(Modifier.height(10.dp))
    Text(
      "Have your friend open pearpin and scan this code, or scan theirs. You'll see each other on the map.",
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Spacer(Modifier.height(24.dp))
    Surface(
      shape = MaterialTheme.shapes.large,
      color = androidx.compose.ui.graphics.Color.White,
      modifier = Modifier.fillMaxWidth(0.8f).aspectRatio(1f).align(Alignment.CenterHorizontally),
    ) {
      Box(contentAlignment = Alignment.Center) {
        val bmp = remember(invite) { invite?.let(::qr) }
        if (bmp != null) {
          Image(
            bmp.asImageBitmap(),
            contentDescription = "Your invite code",
            filterQuality = FilterQuality.None,
            modifier = Modifier.fillMaxSize().padding(16.dp),
          )
        } else {
          CircularProgressIndicator()
        }
      }
    }
    Spacer(Modifier.height(8.dp))
    Text(
      "They'll see you as $name · good for one friend",
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.outline,
      textAlign = TextAlign.Center,
      modifier = Modifier.fillMaxWidth(),
    )
    if (invite != null) {
      TextButton(onClick = { copy(context, invite) }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
        Text("Copy code instead")
      }
    }

    Spacer(Modifier.height(16.dp))
    Button(
      onClick = {
        scan.launch(
          ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("Point at your friend's pearpin code")
            .setBeepEnabled(false)
            .setOrientationLocked(false)
        )
      },
      enabled = !busy,
      modifier = Modifier.fillMaxWidth().height(56.dp),
    ) {
      Icon(painterResource(R.drawable.ic_qr), contentDescription = null, modifier = Modifier.size(20.dp))
      Spacer(Modifier.width(10.dp))
      Text("Scan their code", style = MaterialTheme.typography.titleMedium)
    }

    TextButton(onClick = { typing = !typing }, modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp)) {
      Text(if (typing) "Hide code field" else "Paste their code instead")
    }

    AnimatedVisibility(typing) {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = code,
          onValueChange = { code = it },
          label = { Text("Their code") },
          placeholder = { Text("pearpin1:…") },
          singleLine = true,
          shape = MaterialTheme.shapes.medium,
          textStyle = Mono,
          modifier = Modifier.fillMaxWidth(),
        )
        FilledTonalButton(
          enabled = code.isNotBlank() && !busy,
          onClick = { Hub.pair(code, name) },
          modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text("Add") }
      }
    }

    Spacer(Modifier.height(16.dp))
    when (pairing) {
      Pairing.Busy -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text("Reaching your friend's phone…", style = MaterialTheme.typography.bodyMedium)
      }
      is Pairing.Failed -> Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Text(
          "Could not add them: ${pairing.error}. Is their pearpin open on the Add a friend screen?",
          modifier = Modifier.padding(14.dp),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onErrorContainer,
        )
      }
      else -> {}
    }

    Spacer(Modifier.height(24.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(painterResource(R.drawable.ic_lock), contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(16.dp))
      Spacer(Modifier.width(8.dp))
      Text(
        "Phone to phone and end-to-end encrypted. No account, no server keeps your location.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.outline,
      )
    }
    Spacer(Modifier.height(24.dp))
  }
}

@Composable
private fun Success(name: String, onDone: () -> Unit) {
  Column(
    Modifier.fillMaxSize().padding(24.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Box(
      Modifier.size(96.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
    }
    Spacer(Modifier.height(28.dp))
    Text("You and $name are friends", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    Spacer(Modifier.height(8.dp))
    Text(
      "You now see each other on the map. Either of you can hide from the other, or pause sharing, at any time.",
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(40.dp))
    Button(onClick = {
      Hub.pairing.value = Pairing.Idle
      onDone()
    }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
      Text("Show the map", style = MaterialTheme.typography.titleMedium)
    }
    OutlinedButton(onClick = {
      // Another friend: a fresh invite.
      Hub.startInvite()
    }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(52.dp)) {
      Text("Add someone else")
    }
  }
}

private fun qr(code: String): Bitmap =
  BarcodeEncoder().encodeBitmap(code, BarcodeFormat.QR_CODE, 512, 512, mapOf(EncodeHintType.MARGIN to 0))
