package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PlayCircleOutline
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
private val TacticalEmber = Color(0xFFFF6D2D)

private data class EmberParticle(
    val xFraction: Float,
    val startYFraction: Float,
    val speed: Float,
    val radiusDp: Float,
    val alpha: Float,
    val isCyan: Boolean
)

@Composable
fun LoginScreen(
    savedAccessKey: String,
    dynamicLinks: DynamicLinks,
    isLoading: Boolean,
    errorMessage: String?,
    integrityLocked: Boolean = false,
    integrityStatusLabel: String? = null,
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
        targetValue = 0.26f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow_alpha"
    )
    // Single normalized float drives all drifting embers for minimal GPU/CPU work
    val emberPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ember_phase"
    )
    val embers = remember {
        listOf(
            EmberParticle(0.08f, 0.92f, 1.0f, 2.0f, 0.26f, false),
            EmberParticle(0.18f, 0.45f, 0.7f, 1.5f, 0.20f, true),
            EmberParticle(0.27f, 0.78f, 1.2f, 2.3f, 0.22f, false),
            EmberParticle(0.39f, 0.22f, 0.8f, 1.6f, 0.18f, false),
            EmberParticle(0.51f, 0.64f, 0.9f, 1.4f, 0.18f, true),
            EmberParticle(0.62f, 0.88f, 1.1f, 2.2f, 0.24f, false),
            EmberParticle(0.73f, 0.36f, 0.75f, 1.7f, 0.20f, true),
            EmberParticle(0.84f, 0.72f, 1.15f, 2.0f, 0.26f, false),
            EmberParticle(0.92f, 0.54f, 0.85f, 1.5f, 0.20f, false),
            EmberParticle(0.33f, 0.58f, 0.65f, 1.3f, 0.16f, true),
            EmberParticle(0.68f, 0.18f, 0.95f, 1.8f, 0.20f, false)
        )
    }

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
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF070B12),
                        DeepBg,
                        Color(0xFF120C14)
                    )
                )
            )
    ) {
        // Low-GPU animated Free Fire-themed tactical dark backdrop (zero allocations in draw)
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Top-left cyan tactical rim glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        CyanVoice.copy(alpha = glowAlpha * 0.48f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.18f, size.height * 0.18f),
                    radius = size.minDimension * 0.68f
                ),
                radius = size.minDimension * 0.68f,
                center = Offset(size.width * 0.18f, size.height * 0.18f)
            )
            // Lower warm ember horizon glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        TacticalEmber.copy(alpha = glowAlpha * 0.42f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.80f, size.height * 0.84f),
                    radius = size.minDimension * 0.82f
                ),
                radius = size.minDimension * 0.82f,
                center = Offset(size.width * 0.80f, size.height * 0.84f)
            )
            // Subtle diagonal tactical lines
            val step = size.minDimension * 0.14f
            if (step > 8f) {
                var x = -size.height
                while (x < size.width + size.height) {
                    drawLine(
                        color = CyanVoice.copy(alpha = 0.032f),
                        start = Offset(x, size.height),
                        end = Offset(x + size.height * 0.45f, 0f),
                        strokeWidth = 1f
                    )
                    x += step
                }
            }
            // Subtle rising ember sparks
            embers.forEach { p ->
                val rawY = (p.startYFraction - emberPhase * p.speed) % 1f
                val yFrac = if (rawY < 0f) rawY + 1f else rawY
                val drift = kotlin.math.sin((emberPhase * 6.28318f) + p.xFraction * 12f) * 14f
                val cx = size.width * p.xFraction + drift
                val cy = size.height * yFrac
                val edgeFade = (1f - kotlin.math.abs(yFrac - 0.5f) * 1.9f).coerceIn(0f, 1f)
                val color = if (p.isCyan) CyanVoice else TacticalEmber
                drawCircle(
                    color = color.copy(alpha = p.alpha * edgeFade),
                    radius = p.radiusDp * density,
                    center = Offset(cx, cy)
                )
            }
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
                Spacer(modifier = Modifier.height(6.dp))

                // Bengali guidance note above the Login card (YouTube video guide)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MutedSurface.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, YouTubeBrandRed.copy(alpha = 0.34f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 520.dp)
                        .padding(bottom = 12.dp)
                        .testTag("login_youtube_guidance")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayCircleOutline,
                            contentDescription = "YouTube Video Guide",
                            tint = YouTubeBrandRed,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "অ্যাপ সেটআপ ও ব্যবহারের নিয়ম বুঝতে নিচের YouTube চ্যানেলের ভিডিও গাইডটি দেখে নিন।",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f)
                        )
                    }
                }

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
                                enabled = !isLoading && !integrityLocked,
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
                                        enabled = !isLoading && !integrityLocked,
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

                            AnimatedVisibility(
                                visible = integrityLocked,
                                enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                                exit = fadeOut(tween(140)) + shrinkVertically(tween(160))
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = SoftRedStop.copy(alpha = 0.20f),
                                    border = BorderStroke(1.5.dp, SoftRedStop),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("integrity_lock_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.ErrorOutline,
                                            contentDescription = "Integrity verification failed",
                                            tint = SoftRedStop,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = "Security Verification Failed${integrityStatusLabel?.let { " ($it)" }.orEmpty()}",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = SoftRedStop
                                            )
                                            Text(
                                                text = "অ্যাপের পরিচয় বা সিগনেচার যাচাই ব্যর্থ হয়েছে। অফিসিয়াল JRS FF Voice ইনস্টল করুন।",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }

                            Button(
                                onClick = { onVerifyKeySubmit(accessKey) },
                                interactionSource = submitInteraction,
                                enabled = !isLoading && !integrityLocked,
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

                // Bengali guidance note below Login card / above footer buttons (Telegram channel)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 520.dp)
                        .padding(top = 14.dp, bottom = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MutedSurface.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, TelegramBrandBlue.copy(alpha = 0.34f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_telegram_guidance")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Campaign,
                                contentDescription = "Telegram Updates",
                                tint = TelegramBrandBlue,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "নতুন আপডেট ও ফ্রি ভয়েস প্যাক (.jrsff) পেতে আমাদের Telegram চ্যানেলে যুক্ত থাকুন।",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f)
                            )
                        }
                    }

                    // Bottom / Footer: YouTube & Telegram channel buttons (links & handlers unchanged)
                    if (youtubeUrl != null || telegramUrl != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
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
                    }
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
