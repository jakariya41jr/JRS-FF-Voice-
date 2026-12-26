package com.example.ui.components

import android.graphics.BitmapFactory
import android.util.LruCache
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
import androidx.compose.material.icons.filled.Folder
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.db.SoundCardEntity
import com.example.ui.theme.AmberHighlight
import com.example.ui.theme.MutedCard
import com.example.ui.theme.MutedSurface
import com.example.ui.theme.MutedText
import com.example.ui.theme.SoftRedStop
import com.example.ui.theme.VioletPlaying
import com.example.ui.theme.formatCardAccentColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private object SoundThumbCache {
    private val cache = object : LruCache<String, ImageBitmap>(48) {}
    fun get(path: String): ImageBitmap? = cache.get(path)
    fun put(path: String, bmp: ImageBitmap) {
        cache.put(path, bmp)
    }
    fun remove(path: String) {
        cache.remove(path)
    }
}

@Composable
fun SoundGridCard(
    card: SoundCardEntity,
    folderCount: Int,
    isPlaying: Boolean,
    playbackProgress: Float,
    isRootGranted: Boolean,
    onPlayStop: () -> Unit,
    onTogglePin: () -> Unit,
    onManageFoldersClick: () -> Unit,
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

    val cardAccent = remember(card.format, card.id) {
        formatCardAccentColor(card.format, card.id)
    }

    val thumbBitmap by produceState<ImageBitmap?>(
        initialValue = card.thumbnailPath?.let { SoundThumbCache.get(it) },
        key1 = card.thumbnailPath
    ) {
        val path = card.thumbnailPath
        if (path.isNullOrBlank()) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            val file = File(path)
            if (file.exists() && file.length() > 0L) {
                SoundThumbCache.get(path)
                    ?: decodeSampledThumb(path, 220)?.also { SoundThumbCache.put(path, it) }
            } else {
                SoundThumbCache.remove(path)
                null
            }
        }
    }

    val containerColor by animateColorAsState(
        targetValue = if (isPlaying) {
            VioletPlaying.copy(alpha = 0.24f)
        } else {
            Color(
                red = MutedCard.red * 0.90f + cardAccent.red * 0.10f,
                green = MutedCard.green * 0.90f + cardAccent.green * 0.10f,
                blue = MutedCard.blue * 0.90f + cardAccent.blue * 0.10f,
                alpha = 1f
            )
        },
        animationSpec = tween(durationMillis = 160),
        label = "card_container_color"
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            isPlaying -> VioletPlaying
            card.isPinned -> AmberHighlight.copy(alpha = 0.62f)
            else -> cardAccent.copy(alpha = 0.34f)
        },
        animationSpec = tween(durationMillis = 160),
        label = "card_border_color"
    )
    val pinColor by animateColorAsState(
        targetValue = if (card.isPinned) AmberHighlight else MutedText,
        animationSpec = tween(durationMillis = 150),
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

    val durationText = when {
        isPlaying -> "Playing"
        card.durationMs > 0 -> String.format("%.1fs", card.durationMs / 1000f)
        else -> card.format
    }

    Surface(
        shape = RoundedCornerShape(13.dp),
        color = containerColor,
        border = BorderStroke(if (isPlaying) 1.5.dp else 1.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .pressScale(cardInteraction, pressedScale = 0.96f)
            .clip(RoundedCornerShape(13.dp))
            .clipToBounds()
            .clickable(
                interactionSource = cardInteraction,
                indication = androidx.compose.material3.ripple(color = cardAccent),
                enabled = isRootGranted,
                onClick = onPlayStop
            )
            .testTag("sound_item_${card.id}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Responsive artwork preview with format, duration & play/stop overlay
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(dimensionResource(id = R.dimen.grid_card_art_height))
                    .clipToBounds()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                if (isPlaying) VioletPlaying.copy(alpha = 0.42f) else cardAccent.copy(alpha = 0.18f),
                                MutedSurface.copy(alpha = 0.92f)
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
                                        Color.Black.copy(alpha = if (isPlaying) 0.40f else 0.22f),
                                        Color.Black.copy(alpha = if (isPlaying) 0.68f else 0.56f)
                                    )
                                )
                            )
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = (if (isPlaying) AmberHighlight else cardAccent).copy(alpha = 0.20f),
                        modifier = Modifier.size(44.dp)
                    )
                }

                // Format chip top-left
                Surface(
                    shape = RoundedCornerShape(5.dp),
                    color = Color.Black.copy(alpha = 0.62f),
                    border = BorderStroke(0.5.dp, cardAccent.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                ) {
                    Text(
                        text = card.format,
                        fontSize = 8.5.sp,
                        lineHeight = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isPlaying) AmberHighlight else cardAccent,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }

                // Folder count chip top-right (if inside any custom folder)
                if (folderCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(5.dp),
                        color = Color.Black.copy(alpha = 0.62f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Folder,
                                contentDescription = "Folders",
                                tint = cardAccent,
                                modifier = Modifier.size(9.dp)
                            )
                            Text(
                                text = "$folderCount",
                                fontSize = 8.5.sp,
                                lineHeight = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1
                            )
                        }
                    }
                }

                // Duration tag bottom-left inside artwork to keep card height compact
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = Color.Black.copy(alpha = 0.62f),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 4.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = durationText,
                        fontSize = 8.5.sp,
                        lineHeight = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (isPlaying) AmberHighlight else Color(0xFFE2E8F0),
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }

                // Center Play / Stop pill
                Surface(
                    shape = CircleShape,
                    color = when {
                        isPlaying -> VioletPlaying
                        thumbBitmap != null -> Color.Black.copy(alpha = 0.62f)
                        else -> MutedSurface.copy(alpha = 0.92f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (isPlaying) AmberHighlight else cardAccent.copy(alpha = 0.65f)
                    ),
                    modifier = Modifier
                        .size(30.dp)
                        .graphicsLayer {
                            scaleX = playPulse
                            scaleY = playPulse
                        }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        AnimatedContent(
                            targetState = isPlaying,
                            transitionSpec = {
                                (fadeIn(tween(110)) + scaleIn(initialScale = 0.82f, animationSpec = tween(110)))
                                    .togetherWith(fadeOut(tween(80)) + scaleOut(targetScale = 0.82f, animationSpec = tween(80)))
                            },
                            label = "play_stop_icon"
                        ) { active ->
                            Icon(
                                imageVector = if (active) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                                contentDescription = if (active) "Stop" else "Play",
                                tint = when {
                                    active -> Color.White
                                    isRootGranted -> cardAccent
                                    else -> MutedText
                                },
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Active playback progress bar along bottom edge
                androidx.compose.animation.AnimatedVisibility(
                    visible = isPlaying,
                    enter = fadeIn(tween(130)),
                    exit = fadeOut(tween(130)),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    LinearProgressIndicator(
                        progress = { playbackProgress },
                        color = AmberHighlight,
                        trackColor = Color.Black.copy(alpha = 0.45f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                    )
                }
            }

            // Tight title section (2 lines max, aligned height across rows)
            Text(
                text = card.title,
                fontSize = 11.sp,
                lineHeight = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isPlaying) Color.White else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 6.dp, top = 3.dp)
            )

            // Compact bottom controls row keeping full 48.dp touch targets for Pin & More menu
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onTogglePin,
                    interactionSource = pinInteraction,
                    modifier = Modifier
                        .pressScale(pinInteraction, pressedScale = 0.86f)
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
                            .pressScale(moreInteraction, pressedScale = 0.86f)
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
                            text = { Text("Add to Folder") },
                            leadingIcon = { Icon(Icons.Filled.Folder, contentDescription = "Add to Folder") },
                            onClick = {
                                menuExpanded = false
                                onManageFoldersClick()
                            }
                        )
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
