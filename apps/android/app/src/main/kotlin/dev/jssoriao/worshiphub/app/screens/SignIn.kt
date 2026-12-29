package dev.jssoriao.worshiphub.app.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.jssoriao.worshiphub.app.AppModel
import kotlinx.coroutines.launch

private const val CODE_LENGTH = 6

/**
 * Email, then the 6-digit code it receives, in the middle of the screen. Invite only: there is no sign-up. Opened over
 * this device's songs; `cancel` goes back to them.
 */
@Composable
fun SignInScreen(model: AppModel, cancel: () -> Unit) {
    var email by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var codeSent by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val emailFocus = remember { FocusRequester() }
    val codeFocus = remember { FocusRequester() }

    fun send() {
        if (busy || email.isBlank()) return
        scope.launch {
            busy = true
            if (model.requestCode(email)) {
                code = ""
                codeSent = true
            }
            busy = false
        }
    }

    fun signIn() {
        if (busy || code.length != CODE_LENGTH) return
        scope.launch {
            busy = true
            model.signIn(email, code)
            if (model.problem != null) code = ""
            busy = false
        }
    }

    androidx.activity.compose.BackHandler { cancel() }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
        // the middle of the screen, and above the keyboard when it shows (scrolls when it does not fit)
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            val height = maxHeight
            Box(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = height),
                contentAlignment = Alignment.Center,
            ) {
            Column(
                Modifier.widthIn(max = 420.dp).fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Worship Hub", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                    Text(
                        if (codeSent) "If $email is on a team list, a code is on its way. It works once and expires in 10 minutes."
                        else "Sign in with the email address your team list has for you.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                if (codeSent) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { typed -> code = typed.filter(Char::isDigit).take(CODE_LENGTH) },
                        label = { Text("6-digit code") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleLarge.copy(textAlign = TextAlign.Center),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { signIn() }),
                        modifier = Modifier.fillMaxWidth().focusRequester(codeFocus).semantics { contentType = ContentType.SmsOtpCode },
                    )
                    LaunchedEffect(Unit) { codeFocus.requestFocus() }
                    MainButton("Sign In", busy, enabled = code.length == CODE_LENGTH) { signIn() }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { send() }, enabled = !busy) { Text("Send a New Code") }
                        TextButton(onClick = {
                            codeSent = false
                            code = ""
                            model.problem = null
                        }) { Text("Use a Different Email") }
                    }
                } else {
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it },
                        label = { Text("Email") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Send, autoCorrectEnabled = false),
                        keyboardActions = KeyboardActions(onSend = { send() }),
                        modifier = Modifier.fillMaxWidth().focusRequester(emailFocus).semantics { contentType = ContentType.EmailAddress },
                    )
                    MainButton("Email Me a Code", busy, enabled = email.isNotBlank()) { send() }
                }
                model.problem?.let { Problem(it) }
            }
            }
        }
        IconButton(onClick = cancel, modifier = Modifier.safeDrawingPadding().padding(4.dp)) {
            Icon(Icons.Outlined.Close, contentDescription = "Cancel")
        }
        }
    }
}

/** The screen's main action, full width, with a spinner while it works. */
@Composable
private fun MainButton(text: String, busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled && !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text(text)
    }
}

/** What went wrong, in red. */
@Composable
fun Problem(text: String, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error)
        Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    }
}
