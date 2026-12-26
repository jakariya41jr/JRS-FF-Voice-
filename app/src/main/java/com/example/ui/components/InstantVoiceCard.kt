package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.tts.TtsEngineType
import com.example.tts.TtsSpeakState
import com.example.tts.TtsVoiceProfile
import com.example.ui.theme.AmberHighlight
import com.example.ui.theme.ClampedFontScale
import com.example.ui.theme.CyanVoice
import com.example.ui.theme.EmeraldActive
import com.example.ui.theme.GlassSurface
import com.example.ui.theme.MutedBorder
import com.example.ui.theme.MutedCard
import com.example.ui.theme.MutedText
import com.example.ui.theme.NeonRoseJannat
import com.example.ui.theme.SoftRedStop
import com.example.ui.theme.VioletPlaying

/**
 * Compact dark-cyberpunk glassmorphic "Instant Voice" card for the Main Dashboard.
 * Intentionally contains NO API key input (BYOK Gemini setup lives solely in Settings).
 */
@Composable
fun InstantVoiceCard(
    selectedProfile: TtsVoiceProfile,
    speakState: TtsSpeakState,
    engineBadge: String,
    hasApiKey: Boolean,
    androidFallbackEnabled: Boolean,
    onSelectProfile: (TtsVoiceProfile) -> Unit,
    onSpeakOrInject: (String) -> Unit,
    onStop: () -> Unit,
    onOpenAiSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var inputText by rememberSaveable { mutableStateOf("") }
    val isBusy = speakState is TtsSpeakState.Synthesizing
    val isPlaying = speakState is TtsSpeakState.Playing
    val playInteraction = remember { MutableInteractionSource() }

    val profileAccent by animateColorAsState(
        targetValue = when (selectedProfile) {
            TtsVoiceProfile.GIRL_PORI_MONI -> NeonRoseJannat
            TtsVoiceProfile.GIRL_TISHA_SOFT -> VioletPlaying
            TtsVoiceProfile.BOY_HERO_ALOM -> CyanVoice
        },
        animationSpec = tween(180),
        label = "instant_voice_accent"
    )

    val badgeColor = when {
        speakState is TtsSpeakState.Playing && speakState.engineType == TtsEngineType.ANDROID_FALLBACK -> AmberHighlight
        speakState is TtsSpeakState.Playing -> EmeraldActive
        speakState is TtsSpeakState.Error -> SoftRedStop
        hasApiKey -> CyanVoice
        androidFallbackEnabled -> AmberHighlight
        else -> MutedText
    }

    val badgeLabel = when (speakState) {
        is TtsSpeakState.Synthesizing -> "Generating (${speakState.boundVoiceName})..."
        is TtsSpeakState.Playing -> "${speakState.engineBadge} • ${speakState.boundVoiceName}"
        is TtsSpeakState.Error -> "Error"
        TtsSpeakState.Idle -> "$engineBadge • ${selectedProfile.geminiVoiceName}"
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = GlassSurface,
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.linearGradient(
                colors = listOf(
                    profileAccent.copy(alpha = 0.65f),
                    VioletPlaying.copy(alpha = 0.45f)
                )
            )
        ),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(tween(180))
            .testTag("instant_voice_card")
    ) {
        Column(
            modifier = Modifier
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            profileAccent.copy(alpha = 0.08f),
                            Color.Transparent
                        )
                    )
                )
                .padding(dimensionResource(id = R.dimen.instant_voice_padding)),
            verticalArrangement = Arrangement.spacedBy(dimensionResource(id = R.dimen.instant_voice_gap))
        ) {
            // Header row + compact auto-detected engine badge (clickable to open Settings AI card)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.RecordVoiceOver,
                        contentDescription = "Instant Voice TTS",
                        tint = profileAccent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Instant Voice",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                ClampedFontScale {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = badgeColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .widthIn(max = 152.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onOpenAiSettings)
                            .testTag("instant_voice_engine_badge")
                    ) {
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeColor,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // Compact verbatim text input row + Play/Inject button (NO API key field!)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { if (it.length <= 500) inputText = it },
                    placeholder = {
                        Text(
                            text = "যা বলবে ঠিক তাই লিখো...",
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    trailingIcon = {
                        if (inputText.isNotEmpty()) {
                            IconButton(
                                onClick = { inputText = "" },
                                modifier = Modifier.testTag("instant_voice_clear_text")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Clear text",
                                    tint = MutedText,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (inputText.isNotBlank() && !isBusy) {
                                onSpeakOrInject(inputText)
                            }
                        }
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = profileAccent,
                        unfocusedBorderColor = MutedBorder,
                        focusedContainerColor = MutedCard.copy(alpha = 0.85f),
                        unfocusedContainerColor = MutedCard.copy(alpha = 0.65f),
                        cursorColor = profileAccent
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("instant_voice_input")
                )

                ClampedFontScale {
                    Button(
                        onClick = {
                            if (isBusy || isPlaying) {
                                onStop()
                            } else {
                                onSpeakOrInject(inputText)
                            }
                        },
                        interactionSource = playInteraction,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = when {
                                isPlaying || isBusy -> SoftRedStop
                                else -> profileAccent
                            },
                            contentColor = if (isPlaying || isBusy || selectedProfile == TtsVoiceProfile.GIRL_TISHA_SOFT) {
                                Color.White
                            } else {
                                Color(0xFF0A1014)
                            }
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .wrapContentWidth()
                            .heightIn(min = 48.dp)
                            .pressScale(playInteraction)
                            .testTag("instant_voice_play_button")
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                        } else if (isPlaying) {
                            Icon(
                                imageVector = Icons.Filled.Stop,
                                contentDescription = "Stop Voice",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Stop",
                                fontWeight = FontWeight.Bold,
                                softWrap = false,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = "Play and Inject Voice",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(
                                text = "Inject",
                                fontWeight = FontWeight.Bold,
                                softWrap = false,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Quick 3-profile locked switcher: 2 Female (Kore, Aoede) | 1 Male (Charon)
            ClampedFontScale {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    QuickVoiceProfileChip(
                        label = TtsVoiceProfile.GIRL_PORI_MONI.shortLabel,
                        selected = selectedProfile == TtsVoiceProfile.GIRL_PORI_MONI,
                        accent = NeonRoseJannat,
                        onClick = { onSelectProfile(TtsVoiceProfile.GIRL_PORI_MONI) },
                        testTag = "instant_voice_mode_pori_moni",
                        modifier = Modifier.weight(1f)
                    )
                    QuickVoiceProfileChip(
                        label = TtsVoiceProfile.GIRL_TISHA_SOFT.shortLabel,
                        selected = selectedProfile == TtsVoiceProfile.GIRL_TISHA_SOFT,
                        accent = VioletPlaying,
                        onClick = { onSelectProfile(TtsVoiceProfile.GIRL_TISHA_SOFT) },
                        testTag = "instant_voice_mode_tisha_soft",
                        modifier = Modifier.weight(1f)
                    )
                    QuickVoiceProfileChip(
                        label = TtsVoiceProfile.BOY_HERO_ALOM.shortLabel,
                        selected = selectedProfile == TtsVoiceProfile.BOY_HERO_ALOM,
                        accent = CyanVoice,
                        onClick = { onSelectProfile(TtsVoiceProfile.BOY_HERO_ALOM) },
                        testTag = "instant_voice_mode_hero_alom",
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Concise inline live status / error feedback
            AnimatedVisibility(visible = speakState is TtsSpeakState.Error || speakState is TtsSpeakState.Playing) {
                when (speakState) {
                    is TtsSpeakState.Error -> {
                        Text(
                            text = speakState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = SoftRedStop,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("instant_voice_status_text")
                        )
                    }
                    is TtsSpeakState.Playing -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.GraphicEq,
                                contentDescription = null,
                                tint = EmeraldActive,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "${speakState.profile.shortLabel} (${speakState.boundVoiceName}) • ${speakState.engineBadge}: \"${speakState.textPreview}\"",
                                style = MaterialTheme.typography.bodySmall,
                                color = EmeraldActive,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("instant_voice_status_text")
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun QuickVoiceProfileChip(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) accent.copy(alpha = 0.18f) else MutedCard.copy(alpha = 0.7f),
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) accent else MutedBorder
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = if (selected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                contentDescription = label,
                tint = if (selected) accent else MutedText,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) accent else MutedText,
                softWrap = false,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
