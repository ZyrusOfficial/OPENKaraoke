package com.openkaraoke.ui.security

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backspace
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openkaraoke.security.PinVault
import com.openkaraoke.ui.components.PrimaryAction
import com.openkaraoke.ui.components.SecondaryAction
import com.openkaraoke.ui.theme.Space
import com.openkaraoke.ui.theme.StagePalette
import com.openkaraoke.ui.theme.contentMaxWidth
import com.openkaraoke.ui.theme.LocalWindowWidth

/**
 * First-launch PIN setup.
 *
 * Shown once: the host creates a 4–8 digit code, or chooses "not now" (in which case the
 * room has no master control and the host keeps every button). The copy says what the PIN
 * is *for* before asking for it, because an unexplained PIN prompt is a prompt people
 * abandon.
 *
 * Two pieces of honesty the old app lacked:
 *  - a weak code (1234, 0000) is flagged as a warning, but **accepted** — locking a host
 *    out of their own party is worse than a guessable code;
 *  - the confirmation step actually compares, so a typo at setup does not lock the host
 *    out on the first night.
 */
@Composable
fun PinOnboardingScreen(
    onPinCreated: (String) -> Unit,
    onSkip: () -> Unit,
) {
    var step by remember { mutableStateOf(SetupStep.Enter) }
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val widthClass = LocalWindowWidth.current
    val maxContent = contentMaxWidth(widthClass)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = maxContent)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = Space.lg, vertical = Space.xxl),
            verticalArrangement = Arrangement.spacedBy(Space.lg)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(Space.md))
                Text(
                    text = "One last thing",
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Text(
                text = "Set a PIN for this phone. If you host a party, a guest can type it " +
                    "to skip a song or change the volume from their own phone — without it, " +
                    "only this phone can run the room.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(Space.lg), verticalArrangement = Arrangement.spacedBy(Space.md)) {
                    Text(
                        text = if (step == SetupStep.Enter) "Choose a PIN" else "Type it again",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    PinTextField(
                        value = if (step == SetupStep.Enter) first else second,
                        onValueChange = {
                            val clean = it.filter { c -> c.isDigit() }.take(PinVault.MAX_LENGTH)
                            error = null
                            if (step == SetupStep.Enter) first = clean else second = clean
                        },
                        label = if (step == SetupStep.Enter) "4–8 digits" else "Same PIN",
                        // Keyboard "done" just moves to the confirm step; saving is the
                        // explicit button, so a fat-fingered Enter cannot set a typo.
                        onSubmit = {
                            if (step == SetupStep.Enter && first.length >= PinVault.MIN_LENGTH) {
                                step = SetupStep.Confirm
                            }
                        }
                    )

                    val warning = when {
                        step != SetupStep.Enter || first.length < PinVault.MIN_LENGTH -> null
                        PinVault.isTooObvious(first) ->
                            "That code is easy to guess (1234, 0000, 1111). Fine for a living room, " +
                                "weak if you host often."
                        else -> null
                    }
                    if (warning != null) {
                        Text(
                            text = warning,
                            style = MaterialTheme.typography.bodySmall,
                            color = StagePalette.Amber
                        )
                    }
                    if (error != null) {
                        Text(
                            text = error!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            PrimaryAction(
                label = if (step == SetupStep.Enter) "Continue" else "Save PIN",
                onClick = {
                    if (step == SetupStep.Enter) {
                        when {
                            first.length < PinVault.MIN_LENGTH ->
                                error = "Use at least ${PinVault.MIN_LENGTH} digits."
                            else -> step = SetupStep.Confirm
                        }
                    } else {
                        when {
                            second != first -> {
                                error = "Those don't match. Try again."
                                second = ""
                            }
                            else -> onPinCreated(first)
                        }
                    }
                },
                enabled = if (step == SetupStep.Enter) first.length >= PinVault.MIN_LENGTH
                else second.length >= PinVault.MIN_LENGTH,
                icon = {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )

            if (step == SetupStep.Confirm) {
                SecondaryAction(
                    label = "Start over",
                    onClick = {
                        step = SetupStep.Enter
                        first = ""
                        second = ""
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            TextButton(onClick = onSkip, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(
                    text = "Not now — only this phone controls the room",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private enum class SetupStep { Enter, Confirm }

@Composable
private fun PinTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    onSubmit: () -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(8.dp),
        textStyle = MaterialTheme.typography.titleLarge.copy(
            fontFamily = FontFamily.Monospace,
            letterSpacing = 6.sp
        ),
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.NumberPassword,
            imeAction = ImeAction.Done
        ),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        modifier = Modifier.fillMaxWidth()
    )
}

/**
 * The guest's "unlock master control" screen.
 *
 * The PIN is typed here, sent as a guess, and the host answers yes/no — the code itself
 * is never transmitted back and is not stored on the guest. The screen is intentionally
 * quiet: one field, one button, and the reason it exists.
 */
@Composable
fun MasterControlScreen(
    hostName: String,
    message: String?,
    retryAfterMs: Long,
    hasControl: Boolean,
    onRequestMaster: (String) -> Unit,
    onReleaseMaster: () -> Unit,
    onDismiss: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    var countdown by remember { mutableStateOf(0L) }

    // A lockout is real time, so tick it down rather than showing a frozen "wait 60s".
    LaunchedEffect(retryAfterMs) {
        var remaining = retryAfterMs
        countdown = remaining
        while (remaining > 0) {
            kotlinx.coroutines.delay(1_000)
            remaining -= 1_000
            countdown = remaining.coerceAtLeast(0)
        }
    }

    val blocked = countdown > 0

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = Space.lg, vertical = Space.xxl),
        verticalArrangement = Arrangement.spacedBy(Space.lg)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        if (hasControl) StagePalette.Emerald else MaterialTheme.colorScheme.primary,
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (hasControl) Icons.Default.LockOpen else Icons.Default.Lock,
                    contentDescription = null,
                    tint = if (hasControl) StagePalette.Obsidian else MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(Space.md))
            Column {
                Text(
                    text = if (hasControl) "You run the room" else "Master control",
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = hostName.ifBlank { "The host" } + "'s room",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (hasControl) {
            Text(
                text = "Play, pause, skip and volume are on your phone. The host keeps their " +
                    "own controls too; you're sharing them.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SecondaryAction(
                label = "Hand it back to the host",
                onClick = onReleaseMaster,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            Text(
                text = "Type the PIN shown on the host's phone to control the room from here. " +
                    "You'll need to ask them for it — it isn't broadcast.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedTextField(
                value = pin,
                onValueChange = { pin = it.filter { c -> c.isDigit() }.take(PinVault.MAX_LENGTH) },
                label = { Text("Host PIN") },
                singleLine = true,
                enabled = !blocked,
                shape = RoundedCornerShape(8.dp),
                textStyle = MaterialTheme.typography.titleLarge.copy(
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 6.sp
                ),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = {
                    if (pin.length >= PinVault.MIN_LENGTH && !blocked) onRequestMaster(pin)
                }),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "Host PIN" }
            )

            PrimaryAction(
                label = if (blocked) "Wait ${(countdown + 999) / 1000}s" else "Unlock controls",
                onClick = {
                    onRequestMaster(pin)
                    pin = ""
                },
                enabled = pin.length >= PinVault.MIN_LENGTH && !blocked
            )

            if (!message.isNullOrBlank()) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (message.contains("unlocked", ignoreCase = true)) StagePalette.Emerald
                    else MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Start
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Backspace,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(Space.sm))
                Text(
                    text = "Wrong PINs are rate-limited: three free tries, then a short wait.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Back to the room")
        }
    }
}
