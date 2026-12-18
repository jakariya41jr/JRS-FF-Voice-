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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.VerifiedUser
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.auth.DynamicLinkParser
import com.example.auth.DynamicLinks
import com.example.ui.components.pressScale
import com.example.ui.theme.CyanVoice
import com.example.ui.theme.DeepBg
import com.example.ui.theme.MutedBorder
import com.example.ui.theme.MutedCard
import com.example.ui.theme.MutedSurface
import com.example.ui.theme.MutedText
import com.example.ui.theme.SoftRedStop
import com.example.ui.theme.VioletPlaying

private val YouTubeBrandRed = Color(0xFFFF0033)
private val TelegramBrandBlue = Color(0xFF2AABEE)

@Composable
fun LoginScreen(
    savedAccessKey: String,
    dynamicLinks: DynamicLinks,
    isLoading: Boolean,
    errorMessage: String?,
    onSyncDynamicLinks: () -> Unit,
    onVerifyKeySubmit: (String) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onClearError: () -> Unit,
    modifier: Modifier = Modifier
) {
    var accessKey by remember { mutableStateOf(savedAccessKey) }
    var cardVisible by remember { mutableStateOf(false) }

    // Sync auto-filled key whenever EncryptedSharedPreferences loads or clears it
    LaunchedEffect(savedAccessKey) {
        accessKey = savedAccessKey
    }

    // Fetch latest dynamic links immediately every time LoginScreen opens
    LaunchedEffect(Unit) {
        cardVisible = true
        onSyncDynamicLinks()
    }

    val websiteUrl = DynamicLinkParser.sanitizeHttpsUrl(dynamicLinks.websiteUrl)
    val getKeyUrl = DynamicLinkParser.sanitizeHttpsUrl(dynamicLinks.getKeyUrl)
    val youtubeUrl = DynamicLinkParser.sanitizeHttpsUrl(dynamicLinks.youtubeUrl)
    val telegramUrl = DynamicLinkParser.sanitizeHttpsUrl(dynamicLinks.telegramUrl)

    val clipboardManager = LocalClipboardManager.current
    val submitInteraction = remember { MutableInteractionSource() }
    val getKeyInteraction = remember { MutableInteractionSource() }
    val websiteInteraction = remember { MutableInteractionSource() }
    val youtubeInteraction = remember { MutableInteractionSource() }
    val telegramInteraction = remember { MutableInteractionSource() }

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
            !errorMessage.isNullOrBlank() -> SoftRedStop.copy(alpha = 0.72f)
            else -> CyanVoice.copy(alpha = glowAlpha + 0.14f)
        },
        animationSpec = tween(250),
        label = "login_card_border"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(DeepBg)
    ) {
        // Dark-mode ambient glassmorphism glow backdrop
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        CyanVoice.copy(alpha = glowAlpha * 0.58f),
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
            // Top Bar: App title on the left, dynamic Website button on the right
            Surface(
                color = MutedSurface.copy(alpha = 0.78f),
                border = BorderStroke(1.dp, MutedBorder.copy(alpha = 0.75f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.jrs_ff_logo),
                            contentDescription = "JRS FF Voice Logo",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                        )
                        Text(
                            text = "JRS FF Voice",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (websiteUrl != null) {
                        OutlinedButton(
                            onClick = { onOpenExternalUrl(websiteUrl) },
                            interactionSource = websiteInteraction,
                            border = BorderStroke(1.dp, CyanVoice.copy(alpha = 0.55f)),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .pressScale(websiteInteraction)
                                .testTag("login_website_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Language,
                                contentDescription = "Website",
                                tint = CyanVoice,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Website",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = CyanVoice
                            )
                        }
                    }
                }
            }

            // Center Gate-Key Card + Bottom Channel Links Footer
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Spacer(modifier = Modifier.height(8.dp))

                androidx.compose.animation.AnimatedVisibility(
                    visible = cardVisible,
                    enter = fadeIn(tween(320)) + slideInVertically(
                        animationSpec = tween(360, easing = FastOutSlowInEasing),
                        initialOffsetY = { it / 10 }
                    )
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MutedSurface.copy(alpha = 0.86f),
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
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = DeepBg,
                                    border = BorderStroke(
                                        1.5.dp,
                                        Brush.linearGradient(
                                            listOf(
                                                VioletPlaying.copy(alpha = 0.9f),
                                                CyanVoice.copy(alpha = 0.9f)
                                            )
                                        )
                                    ),
                                    modifier = Modifier.size(62.dp)
                                ) {
                                    Image(
                                        painter = painterResource(id = R.drawable.jrs_ff_logo),
                                        contentDescription = "JRS FF Voice",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(CircleShape)
                                    )
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "JRS FF Voice",
                                        style = MaterialTheme.typography.titleLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "প্রবেশ করতে আপনার ভ্যালিড Access Key দিন",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MutedText
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = accessKey,
                                onValueChange = {
                                    accessKey = it
                                    if (!errorMessage.isNullOrBlank()) {
                                        onClearError()
                                    }
                                },
                                label = { Text("Access Key") },
                                placeholder = { Text("আপনার Key লিখুন বা পেস্ট করুন", color = MutedText) },
                                singleLine = true,
                                enabled = !isLoading,
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Characters,
                                    keyboardType = KeyboardType.Ascii,
                                    imeAction = ImeAction.Done
                                ),
                                keyboardActions = KeyboardActions(
                                    onDone = {
                                        if (!isLoading) onVerifyKeySubmit(accessKey)
                                    }
                                ),
                                trailingIcon = {
                                    IconButton(
                                        onClick = {
                                            val clip = clipboardManager.getText()?.text?.trim().orEmpty()
                                            if (clip.isNotEmpty()) {
                                                accessKey = clip
                                                if (!errorMessage.isNullOrBlank()) {
                                                    onClearError()
                                                }
                                            }
                                        },
                                        modifier = Modifier.testTag("paste_key_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.ContentPaste,
                                            contentDescription = "Paste Key",
                                            tint = CyanVoice
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = CyanVoice,
                                    unfocusedBorderColor = MutedBorder,
                                    focusedContainerColor = MutedCard.copy(alpha = 0.85f),
                                    unfocusedContainerColor = MutedCard.copy(alpha = 0.85f),
                                    focusedLabelColor = CyanVoice
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("login_key_input")
                            )

                            AnimatedVisibility(
                                visible = !errorMessage.isNullOrBlank(),
                                enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                                exit = fadeOut(tween(140)) + shrinkVertically(tween(160))
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = SoftRedStop.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, SoftRedStop),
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
                                            imageVector = Icons.Filled.ErrorOutline,
                                            contentDescription = null,
                                            tint = SoftRedStop,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = "লগইন / ভেরিফিকেশন সমস্যা",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = SoftRedStop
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

                            Button(
                                onClick = { onVerifyKeySubmit(accessKey) },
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
                                                text = "Key যাচাই করা হচ্ছে...",
                                                fontWeight = FontWeight.Bold
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Filled.VerifiedUser,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "Login",
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }

                            if (getKeyUrl != null) {
                                OutlinedButton(
                                    onClick = { onOpenExternalUrl(getKeyUrl) },
                                    interactionSource = getKeyInteraction,
                                    enabled = !isLoading,
                                    border = BorderStroke(1.dp, VioletPlaying.copy(alpha = 0.75f)),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .pressScale(getKeyInteraction)
                                        .testTag("get_key_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Key,
                                        contentDescription = "Get Key",
                                        tint = VioletPlaying,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Get Key",
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = null,
                                        tint = VioletPlaying,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Bottom / Footer: YouTube & Telegram channel buttons with brand logos & Bengali labels
                if (youtubeUrl != null || telegramUrl != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 520.dp)
                            .padding(top = 18.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (youtubeUrl != null) {
                            ChannelFooterButton(
                                label = "YouTube চ্যানেল",
                                accentColor = YouTubeBrandRed,
                                interactionSource = youtubeInteraction,
                                onClick = { onOpenExternalUrl(youtubeUrl) },
                                icon = { YouTubeBadgeIcon() },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("login_youtube_button")
                            )
                        }
                        if (telegramUrl != null) {
                            ChannelFooterButton(
                                label = "Telegram চ্যানেল",
                                accentColor = TelegramBrandBlue,
                                interactionSource = telegramInteraction,
                                onClick = { onOpenExternalUrl(telegramUrl) },
                                icon = { TelegramBadgeIcon() },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("login_telegram_button")
                            )
                        }
                    }
                } else {
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun ChannelFooterButton(
    label: String,
    accentColor: Color,
    interactionSource: MutableInteractionSource,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MutedSurface.copy(alpha = 0.84f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
        modifier = modifier
            .heightIn(min = 78.dp)
            .clip(RoundedCornerShape(16.dp))
            .pressScale(interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = androidx.compose.material3.ripple(color = accentColor),
                onClick = onClick
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            icon()
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun YouTubeBadgeIcon() {
    Canvas(modifier = Modifier.size(width = 40.dp, height = 28.dp)) {
        drawRoundRect(
            color = YouTubeBrandRed,
            cornerRadius = CornerRadius(x = size.height * 0.30f, y = size.height * 0.30f),
            size = Size(size.width, size.height)
        )
        val triWidth = size.width * 0.28f
        val triHeight = size.height * 0.44f
        val left = (size.width - triWidth) / 2f + size.width * 0.03f
        val top = (size.height - triHeight) / 2f
        val playPath = Path().apply {
            moveTo(left, top)
            lineTo(left + triWidth, top + triHeight / 2f)
            lineTo(left, top + triHeight)
            close()
        }
        drawPath(path = playPath, color = Color.White)
    }
}

@Composable
private fun TelegramBadgeIcon() {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(TelegramBrandBlue),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.Send,
            contentDescription = "Telegram",
            tint = Color.White,
            modifier = Modifier
                .size(16.dp)
                .rotate(-20f)
        )
    }
}
