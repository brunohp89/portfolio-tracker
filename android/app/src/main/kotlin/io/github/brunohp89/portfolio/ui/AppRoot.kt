package io.github.brunohp89.portfolio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.brunohp89.portfolio.MainActivity
import io.github.brunohp89.portfolio.R
import io.github.brunohp89.portfolio.Session
import io.github.brunohp89.portfolio.SessionViewModel

@Composable
fun AppRoot(activity: MainActivity, vm: SessionViewModel) {
    val session by vm.session.collectAsState()
    val busy by vm.busy.collectAsState()
    val message by vm.message.collectAsState()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (val s = session) {
            Session.NotConnected -> ConnectScreen(busy, message, onDismissMessage = vm::clearMessage) { url, token -> vm.connect(activity, url, token) }
            Session.Locked -> LockScreen(busy, message, onDismissMessage = vm::clearMessage) { vm.unlock(activity) }
            is Session.Open -> MainShell(activity, s.api, onDisconnect = vm::disconnect)
        }
    }
}

@Composable
private fun ConnectScreen(busy: Boolean, message: String?, onDismissMessage: () -> Unit, onConnect: (String, String) -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    var token by rememberSaveable { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AppMark()
        Text("Collega l'app", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Inserisci l'indirizzo del Worker e il token, gli stessi della PWA. Servono una volta sola: l'app riceve dal Worker un token suo, " +
                "lo cifra con l'impronta e dimentica quello che hai inserito. Banche e Plaid restano come sono.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Indirizzo del Worker") },
            placeholder = { Text("nome.workers.dev") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text("Token della PWA") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        if (message != null) ErrorLine(message)
        Button(
            onClick = { onDismissMessage(); onConnect(url, token) },
            enabled = !busy && url.isNotBlank() && token.length >= 16,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text("Collega")
        }
    }
}

@Composable
private fun LockScreen(busy: Boolean, message: String?, onDismissMessage: () -> Unit, onUnlock: () -> Unit) {
    LaunchedEffect(Unit) { onUnlock() }
    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Spacer(Modifier.height(40.dp))
            AppMark()
            Text("Portfolio", style = MaterialTheme.typography.headlineSmall)
            Text("Sblocca per vedere i tuoi dati.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.size(88.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer).clickable(enabled = !busy) { onDismissMessage(); onUnlock() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_fingerprint), contentDescription = "Sblocca con l'impronta", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(44.dp))
            }
            Text("Tocca per sbloccare", style = MaterialTheme.typography.bodyLarge)
            if (message != null) Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
        TextButton(onClick = { onDismissMessage(); onUnlock() }, enabled = !busy) { Text("Usa il PIN del telefono") }
    }
}

@Composable
private fun AppMark() {
    Box(
        Modifier.size(60.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(R.drawable.ic_tab_tracker), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
    }
}
