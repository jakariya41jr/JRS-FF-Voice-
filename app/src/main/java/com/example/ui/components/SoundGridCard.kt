package com.example.ui.components

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HideImage
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.db.SoundCardEntity
import com.example.ui.theme.AmberHighlight
import com.example.ui.theme.CyanVoice
import com.example.ui.theme.MutedBorder
import com.example.ui.theme.MutedCard
import com.example.ui.theme.MutedSurface
import com.example.ui.theme.MutedText
import com.example.ui.theme.SoftRedStop
import com.example.ui.theme.VioletPlaying
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SoundGridCard(
    card: SoundCardEntity,
    isPlaying: Boolean,
    playbackProgress: Float,
    isRootGranted: Boolean,
    onPlayStop: () -> Unit,
    onTogglePin: () -> Unit,
    onSetCoverClick: () -> Unit,
    onRemoveCoverClick: () -> Unit,
    onRenameClick: () -> Unit,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val cardInteraction = remember { MutableInteractionSource() }
    val pinInteraction = remember { MutableInteractionSource() }
    val moreInteraction = remember { MutableInteractionSource() }

    val thumbBitmap by produceState<ImageBitmap?>(initialValue = null, card.thumbnailPath) {
        val path = card.thumbnailPath
        value = if (!path.isNullOrBlank() && File(path).exists()) {
            withContext(Dispatchers.IO) {
                decodeSampledThumb(path, 220)
            }
        } else {
            null
        }
    }

    val containerColor by animateColorAsState(
        targetValue = if (isPlaying) VioletPlaying.copy(alpha = 0.24f) else MutedCard,
        animationSpec = tween(durationMillis = 180),
        label = "card_container_color"
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            isPlaying -> VioletPlaying
            card.isPinned -> AmberHighlight.copy(alpha = 0.45f)
            else -> MutedBorder
        },
        animationSpec = tween(durationMillis = 180),
        label = "card_border_color"
    )
    val pinColor by animateColorAsState(
        targetValue = if (card.isPinned) AmberHighlight else MutedText,
        animationSpec = tween(durationMillis = 160),
        label = "pin_tint"
    )
    val pinRotation by animateFloatAsState(
        targetValue = if (card.isPinned) 0f else 35f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "pin_rotation"
    )
    val playPulse = rememberPlayingPulseScale(isPlaying)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = BorderStroke(if (isPlaying) 1.5.dp else 1.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .pressScale(cardInteraction, pressedScale = 0.95f)
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = cardInteraction,
                indication = androidx.compose.material3.ripple(),
                enabled = isRootGranted,
                onClick = onPlayStop
            )
            .testTag("sound_item_${card.id}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Top Visual Preview / Thumbnail + Play/Stop Overlay
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(82.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                if (isPlaying) VioletPlaying.copy(alpha = 0.4f) else MutedSurface,
                                MutedCard
                            )
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                val bmp = thumbBitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = card.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Black.copy(alpha = if (isPlaying) 0.45f else 0.25f),
                                        Color.Black.copy(alpha = if (isPlaying) 0.65f else 0.50f)
                                    )
                                )
                            )
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = (if (isPlaying) AmberHighlight else CyanVoice).copy(alpha = 0.16f),
                        modifier = Modifier.size(56.dp)
                    )
                }

                // Format chip top-left
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.56f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                ) {
                    Text(
                        text = card.format,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isPlaying) AmberHighlight else Color(0xFFE2E8F0),
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }

                // Center Play / Stop pill with active pulse
                Surface(
                    shape = CircleShape,
                    color = when {
                        isPlaying -> VioletPlaying
                        thumbBitmap != null -> Color.Black.copy(alpha = 0.60f)
                        else -> MutedSurface.copy(alpha = 0.92f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (isPlaying) AmberHighlight else Color.White.copy(alpha = 0.18f)
                    ),
                    modifier = Modifier
                        .size(36.dp)
                        .graphicsLayer {
                            scaleX = playPulse
                            scaleY = playPulse
                        }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        AnimatedContent(
                            targetState = isPlaying,
                            transitionSpec = {
                                (fadeIn(tween(120)) + scaleIn(initialScale = 0.8f, animationSpec = tween(120)))
                                    .togetherWith(fadeOut(tween(90)) + scaleOut(targetScale = 0.8f, animationSpec = tween(90)))
                            },
                            label = "play_stop_icon"
                        ) { active ->
                            Icon(
                                imageVector = if (active) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                                contentDescription = if (active) "Stop" else "Play",
                                tint = when {
                                    active -> Color.White
                                    isRootGranted -> CyanVoice
                                    else -> MutedText
                                },
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // Active progress indicator along bottom of artwork
                androidx.compose.animation.AnimatedVisibility(
                    visible = isPlaying,
                    enter = fadeIn(tween(140)),
                    exit = fadeOut(tween(140)),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    LinearProgressIndicator(
                        progress = { playbackProgress },
                        color = AmberHighlight,
                        trackColor = Color.Black.copy(alpha = 0.45f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                    )
                }
            }

            // Title & Duration
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 7.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = card.title,
                    fontSize = 11.5.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isPlaying) Color.White else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                val metaText = when {
                    isPlaying -> "Playing"
                    card.durationMs > 0 -> String.format("%.1fs", card.durationMs / 1000f)
                    else -> card.format
                }
                Text(
                    text = metaText,
                    fontSize = 10.sp,
                    color = if (isPlaying) AmberHighlight else MutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Bottom Action Bar: Pin toggle + Overflow menu (well-spaced, no overlap)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp, vertical = 1.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onTogglePin,
                    interactionSource = pinInteraction,
                    modifier = Modifier
                        .size(38.dp)
                        .pressScale(pinInteraction, pressedScale = 0.85f)
                        .testTag("pin_sound_${card.id}")
                ) {
                    Icon(
                        imageVector = if (card.isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        contentDescription = "Pin to Floating Panel",
                        tint = pinColor,
                        modifier = Modifier
                            .size(17.dp)
                            .graphicsLayer { rotationZ = pinRotation }
                    )
                }

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        interactionSource = moreInteraction,
                        modifier = Modifier
                            .size(38.dp)
                            .pressScale(moreInteraction, pressedScale = 0.85f)
                            .testTag("more_sound_${card.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = "More",
                            tint = MutedText,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Set Cover Image") },
                            leadingIcon = { Icon(Icons.Filled.Image, contentDescription = "Set Cover Image") },
                            onClick = {
                                menuExpanded = false
                                onSetCoverClick()
                            }
                        )
                        if (!card.thumbnailPath.isNullOrBlank()) {
                            DropdownMenuItem(
                                text = { Text("Remove Cover") },
                                leadingIcon = { Icon(Icons.Filled.HideImage, contentDescription = "Remove Cover") },
                                onClick = {
                                    menuExpanded = false
                                    onRemoveCoverClick()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = "Rename") },
                            onClick = {
                                menuExpanded = false
                                onRenameClick()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = SoftRedStop) },
                            leadingIcon = {
                                Icon(Icons.Filled.Delete, contentDescription = "Delete", tint = SoftRedStop)
                            },
                            onClick = {
                                menuExpanded = false
                                onDeleteClick()
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun decodeSampledThumb(path: String, maxDim: Int): ImageBitmap? {
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > maxDim * 2 || bounds.outHeight / sampleSize > maxDim * 2) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
    }.getOrNull()
}
