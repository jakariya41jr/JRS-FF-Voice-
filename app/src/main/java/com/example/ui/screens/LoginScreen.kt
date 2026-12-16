package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.components.pressScale
import com.example.ui.theme.AmberHighlight
import com.example.ui.theme.CyanVoice
import com.example.ui.theme.DeepBg
import com.example.ui.theme.EmeraldActive
import com.example.ui.theme.MutedBorder
import com.example.ui.theme.MutedCard
import com.example.ui.theme.MutedSurface
import com.example.ui.theme.MutedText
import com.example.ui.theme.SoftRedStop
import com.example.ui.theme.VioletPlaying

@Composable
fun LoginScreen(
    deviceUserId: String,
    savedPassword: String,
    isLoading: Boolean,
    isRefreshing: Boolean,
    errorMessage: String?,
    infoMessage: String?,
    isSystemOff: Boolean,
    onLoginSubmit: (String) -> Unit,
    onRefreshConnection: () -> Unit,
    onClearError: () -> Unit,
    onCopyDeviceId: () -> Unit,
    onOpenDeveloperLink: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Pre-fill previously saved password so returning users can tap Login immediately
    var password by rememberSaveable { mutableStateOf(savedPassword) }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var cardVisible by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        cardVisible = true
    }

    LaunchedEffect(savedPassword) {
        if (savedPassword.isNotEmpty() && password.isEmpty()) {
            password = savedPassword
        }
    }

    val clipboardManager = LocalClipboardManager.current
    val submitInteraction = remember { MutableInteractionSource() }
    val refreshInteraction = remember { MutableInteractionSource() }
    val webInteraction = remember { MutableInteractionSource() }

    // Subtle dark-mode ambient glow pulse
    val infiniteTransition = rememberInfiniteTransition(label = "login_ambient_glow")
    val glowAlpha by infiniteTransition.animateFloat(
        initialValue = 0.14f,
        targetValue = 0.28f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow_alpha"
    )

    val cardBorderColor by animateColorAsState(
        targetValue = when {
            isSystemOff -> AmberHighlight.copy(alpha = 0.65f)
            !errorMessage.isNullOrBlank() -> SoftRedStop.copy(alpha = 0.65f)
            !infoMessage.isNullOrBlank() -> EmeraldActive.copy(alpha = 0.65f)
            else -> CyanVoice.copy(alpha = glowAlpha + 0.12f)
        },
        animationSpec = tween(250),
        label = "login_card_border"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(DeepBg)
    ) {
        // Ambient radial dark-mode glow canvas
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        CyanVoice.copy(alpha = glowAlpha * 0.55f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.22f, size.height * 0.24f),
                    radius = size.minDimension * 0.72f
                ),
                radius = size.minDimension * 0.72f,
                center = Offset(size.width * 0.22f, size.height * 0.24f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        VioletPlaying.copy(alpha = glowAlpha * 0.52f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.82f, size.height * 0.74f),
                    radius = size.minDimension * 0.78f
                ),
                radius = size.minDimension * 0.78f,
                center = Offset(size.width * 0.82f, size.height * 0.74f)
            )
        }

        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar with clean JRS FF Voice branding and icon-only website button
            Surface(
                color = MutedSurface.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, MutedBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "JRS FF Voice",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Md Jakariya Hasan",
                            style = MaterialTheme.typography.labelMedium,
                            color = MutedText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    IconButton(
                        onClick = onOpenDeveloperLink,
                        interactionSource = webInteraction,
                        modifier = Modifier
                            .size(48.dp)
                            .pressScale(webInteraction, pressedScale = 0.90f)
                            .clip(CircleShape)
                            .background(MutedCard)
                            .testTag("login_developer_link_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Public,
                            contentDescription = "Md Jakariya Hasan",
                            tint = CyanVoice
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = cardVisible,
                    enter = fadeIn(tween(320)) + slideInVertically(
                        animationSpec = tween(360, easing = FastOutSlowInEasing),
                        initialOffsetY = { it / 10 }
                    )
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MutedSurface.copy(alpha = 0.95f),
                        border = BorderStroke(1.dp, cardBorderColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 520.dp)
                            .animateContentSize(tween(200))
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(50.dp)
                                        .clip(RoundedCornerShape(15.dp))
                                        .background(
                                            Brush.linearGradient(
                                                listOf(
                                                    CyanVoice.copy(alpha = glowAlpha + 0.08f),
                                                    VioletPlaying.copy(alpha = glowAlpha + 0.12f)
                                                )
                                            )
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Lock,
                                        contentDescription = "JRS FF Voice Access",
                                        tint = CyanVoice,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "JRS FF Voice",
                                        style = MaterialTheme.typography.titleLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "প্রবেশ করতে আপনার পাসওয়ার্ড দিন",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MutedText
                                    )
                                }
                            }

                            // Persistent Device ID pill (kept across app updates without clearing data)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MutedCard,
                                border = BorderStroke(1.dp, MutedBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Device ID",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MutedText
                                        )
                                        Text(
                                            text = deviceUserId,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.testTag("login_device_id_text")
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            clipboardManager.setText(AnnotatedString(deviceUserId))
                                            onCopyDeviceId()
                                        },
                                        modifier = Modifier.testTag("copy_device_id_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.ContentCopy,
                                            contentDescription = "Copy Device ID",
                                            tint = CyanVoice,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = password,
                                onValueChange = {
                                    password = it
                                    if (!errorMessage.isNullOrBlank() || !infoMessage.isNullOrBlank()) {
                                        onClearError()
                                    }
                                },
                                label = { Text("Password") },
                                placeholder = { Text("পাসওয়ার্ড লিখুন", color = MutedText) },
                                singleLine = true,
                                enabled = !isLoading,
                                visualTransformation = if (passwordVisible) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done
                                ),
                                keyboardActions = KeyboardActions(
                                    onDone = {
                                        if (!isLoading) onLoginSubmit(password)
                                    }
                                ),
                                trailingIcon = {
                                    IconButton(
                                        onClick = { passwordVisible = !passwordVisible },
                                        modifier = Modifier.testTag("toggle_password_visibility_button")
                                    ) {
                                        Icon(
                                            imageVector = if (passwordVisible) {
                                                Icons.Filled.VisibilityOff
                                            } else {
                                                Icons.Filled.Visibility
                                            },
                                            contentDescription = if (passwordVisible) {
                                                "Hide password"
                                            } else {
                                                "Show password"
                                            },
                                            tint = MutedText
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = CyanVoice,
                                    unfocusedBorderColor = MutedBorder,
                                    focusedContainerColor = MutedCard,
                                    unfocusedContainerColor = MutedCard,
                                    focusedLabelColor = CyanVoice
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("login_password_input")
                            )

                            // Friendly Bengali error / system OFF banner (never exposes raw codes or stack traces)
                            AnimatedVisibility(
                                visible = !errorMessage.isNullOrBlank(),
                                enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                                exit = fadeOut(tween(140)) + shrinkVertically(tween(160))
                            ) {
                                val accentColor = if (isSystemOff) AmberHighlight else SoftRedStop
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = accentColor.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, accentColor),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("login_error_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (isSystemOff) {
                                                Icons.Filled.PowerSettingsNew
                                            } else {
                                                Icons.Filled.ErrorOutline
                                            },
                                            contentDescription = null,
                                            tint = accentColor,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = if (isSystemOff) "অ্যাপ সাময়িকভাবে বন্ধ" else "লগইন সমস্যা",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = accentColor
                                            )
                                            Text(
                                                text = errorMessage.orEmpty(),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }

                            // Friendly connection-active notice after Refresh
                            AnimatedVisibility(
                                visible = !infoMessage.isNullOrBlank() && errorMessage.isNullOrBlank(),
                                enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                                exit = fadeOut(tween(140)) + shrinkVertically(tween(160))
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = EmeraldActive.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, EmeraldActive),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("login_info_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.CheckCircleOutline,
                                            contentDescription = null,
                                            tint = EmeraldActive,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Text(
                                            text = infoMessage.orEmpty(),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }

                            // Login button stays enabled even after SystemOff so users are never stuck
                            Button(
                                onClick = { onLoginSubmit(password) },
                                interactionSource = submitInteraction,
                                enabled = !isLoading,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = CyanVoice,
                                    contentColor = Color(0xFF061318),
                                    disabledContainerColor = CyanVoice.copy(alpha = 0.55f),
                                    disabledContentColor = Color(0xFF061318)
                                ),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .pressScale(submitInteraction)
                                    .testTag("login_submit_button")
                            ) {
                                AnimatedContent(
                                    targetState = isLoading,
                                    transitionSpec = { fadeIn(tween(160)).togetherWith(fadeOut(tween(120))) },
                                    label = "login_btn_content"
                                ) { loading ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        if (loading) {
                                            CircularProgressIndicator(
                                                color = Color(0xFF061318),
                                                strokeWidth = 2.5.dp,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Text(
                                                text = "যাচাই করা হচ্ছে...",
                                                fontWeight = FontWeight.Bold
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Filled.Lock,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "লগইন করুন",
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }

                            // Reconnect / Refresh server button so users can clear stale locks & retry cleanly
                            OutlinedButton(
                                onClick = onRefreshConnection,
                                interactionSource = refreshInteraction,
                                enabled = !isLoading && !isRefreshing,
                                border = BorderStroke(1.dp, MutedBorder),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .pressScale(refreshInteraction)
                                    .testTag("login_refresh_button")
                            ) {
                                if (isRefreshing) {
                                    CircularProgressIndicator(
                                        color = CyanVoice,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("সংযোগ পরীক্ষা করা হচ্ছে...", color = MutedText)
                                } else {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = "Refresh Connection",
                                        tint = CyanVoice,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("সার্ভার রিফ্রেশ করুন", color = MaterialTheme.colorScheme.onSurface)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
