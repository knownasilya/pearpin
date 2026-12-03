package dev.pearpin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.pearpin.Hub
import dev.pearpin.PhoneName
import dev.pearpin.R

// First start: name the phone and allow location.
@Composable
fun OnboardScreen(onAskLocation: () -> Unit, onDone: () -> Unit) {
  val context = LocalContext.current
  var name by rememberSaveable { mutableStateOf(PhoneName.get(context)) }
  val ok = name.isNotBlank()

  Column(
    Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()
      .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)
  ) {
    Spacer(Modifier.height(56.dp))
    Box(
      Modifier.size(64.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(20.dp)),
      contentAlignment = Alignment.Center,
    ) {
      Icon(painterResource(R.drawable.ic_pin), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(32.dp))
    }
    Spacer(Modifier.height(24.dp))
    Text("See where your\npeople are", style = MaterialTheme.typography.displaySmall)
    Spacer(Modifier.height(12.dp))
    Text(
      "Share your location with the friends you pick, straight from phone to phone. No account, and no server in between.",
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Spacer(Modifier.height(32.dp))
    Text("Your name", style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
      value = name,
      onValueChange = { name = it.take(64) },
      singleLine = true,
      isError = !ok,
      shape = MaterialTheme.shapes.medium,
      supportingText = { Text(if (ok) "Your friends see this name." else "Give yourself a name.") },
      modifier = Modifier.fillMaxWidth(),
    )

    Spacer(Modifier.height(24.dp))
    Button(
      enabled = ok,
      onClick = {
        Hub.rename(context, name)
        onAskLocation()
        onDone()
      },
      modifier = Modifier.fillMaxWidth().height(56.dp),
    ) {
      Text("Continue", style = MaterialTheme.typography.titleMedium)
    }

    Spacer(Modifier.height(24.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(painterResource(R.drawable.ic_lock), contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(16.dp))
      Spacer(Modifier.width(8.dp))
      Text(
        "Next, Android asks for location access. Your location only goes to friends you add.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.outline,
      )
    }
  }
}
