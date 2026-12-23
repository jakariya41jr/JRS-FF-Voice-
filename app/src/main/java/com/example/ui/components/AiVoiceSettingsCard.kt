package com.example.ui.components

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.VerifiedUser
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.audio.InjectionMode
import com.example.audio.InjectionStatus
import com.example.tts.TtsKeyTestState
import com.example.tts.TtsVoiceProfile
import com.example.ui.theme.ClampedFontScale
import com.example.ui.theme.AmberHighlight
import com.example.ui.theme.CyanVoice
import com.example.ui.theme.EmeraldActive
import com.example.ui.theme.GlassSurface
import com.example.ui.theme.MutedBorder
import com.example.ui.theme.MutedCard
import com.example.ui.theme.MutedText
import com.example.ui.theme.NeonRoseJannat
import com.example.ui.theme.SoftRedStop
import com.example.ui.theme.VioletPlaying

private const val GEMINI_API_KEYS_URL = "https://aistudio.google.com/api-keys"
private const val FREE_API_KEY_HELPER_BN =
    "সম্পূর্ণ ফ্রি — কোনো অ্যাড বা পেমেন্ট নেই, সম্পূর্ণ ফ্রিতে API Key তৈরি করে নিন।"

/**
 * Collapsible "JRS AI Voice Settings" accordion card — the ONLY location in the app
 * that accepts the user's BYOK Google Gemini API Key.
 */
@Composable
fun AiVoiceSettingsCard(
    hasApiKey: Boolean,
    maskedKey: String,
    isKeystoreDegraded: Boolean,
    detectedModel: String?,
    detectedEngineLabel: String,
    keyTestState: TtsKeyTestState,
    selectedProfile: TtsVoiceProfile,
    androidFallbackEnabled: Boolean,
    myVoiceEnabled: Boolean,
    injectionStatus: InjectionStatus,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onTestAndSaveKey: (String) -> Unit,
    onClearKey: () -> Unit,
    onSelectProfile: (TtsVoiceProfile) -> Unit,
    onAndroidFallbackChange: (Boolean) -> Unit,
    onMyVoiceChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var keyDraft by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var browserError by remember { mutableStateOf<String?>(null) }
    val testInteraction = remember { MutableInteractionSource() }
    val clearInteraction = remember { MutableInteractionSource() }
    val getKeyInteraction = remember { MutableInteractionSource() }
    val isTesting = keyTestState is TtsKeyTestState.Testing

    val openApiKeyPage = {
        browserError = null
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(GEMINI_API_KEYS_URL)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            val msg = "No browser app found to open Google AI Studio."
            browserError = msg
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        } catch (_: Throwable) {
            val msg = "Unable to open link. Visit aistudio.google.com/api-keys"
            browserError = msg
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    val statusColor = when (keyTestState) {
        is TtsKeyTestState.Valid -> EmeraldActive
        is TtsKeyTestState.Invalid -> SoftRedStop
        TtsKeyTestState.Testing -> AmberHighlight
        TtsKeyTestState.Idle -> if (detectedModel != null) EmeraldActive else CyanVoice
    }

    val badgeLabel = when {
        isTesting -> "TESTING"
        keyTestState is TtsKeyTestState.Valid || detectedModel != null -> "ACTIVE"
        hasApiKey -> "SAVED"
        else -> "NO KEY"
    }

    val collapsedSubtitle = if (detectedModel != null) {
        "${selectedProfile.shortLabel} (${selectedProfile.geminiVoiceName}) • $detectedModel"
    } else {
        "${selectedProfile.shortLabel} (${selectedProfile.geminiVoiceName}) • BYOK Gemini TTS"
    }

    val routeColor = when (injectionStatus.mode) {
        InjectionMode.ACTIVE_AUDIOPOLICY, InjectionMode.ACTIVE_ALSA_LOOPBACK -> EmeraldActive
        InjectionMode.STARTING, InjectionMode.SPEAKER_FALLBACK -> AmberHighlight
        InjectionMode.FAILED -> SoftRedStop
        InjectionMode.OFF -> MutedText
    }

    CollapsibleSettingsCard(
        title = "JRS AI Voice Settings",
        subtitle = collapsedSubtitle,
        icon = Icons.Filled.AutoAwesome,
        iconTint = CyanVoice,
        badgeText = badgeLabel,
        badgeColor = statusColor,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        cardColor = GlassSurface,
        borderBrush = Brush.linearGradient(
            colors = listOf(
                CyanVoice.copy(alpha = if (expanded) 0.78f else 0.45f),
                NeonRoseJannat.copy(alpha = if (expanded) 0.62f else 0.35f)
            )
        ),
        backgroundBrush = Brush.verticalGradient(
            colors = listOf(
                CyanVoice.copy(alpha = 0.08f),
                VioletPlaying.copy(alpha = 0.04f)
            )
        ),
        headerTestTag = "settings_header_ai_voice",
        badgeTestTag = "ai_key_status_badge",
        modifier = modifier.testTag("ai_voice_settings_card")
    ) {
        // Keystore Encryption Assurance Strip
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MutedCard.copy(alpha = 0.85f),
            border = BorderStroke(
                1.dp,
                if (isKeystoreDegraded) AmberHighlight.copy(alpha = 0.6f) else EmeraldActive.copy(alpha = 0.45f)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.VerifiedUser,
                    contentDescription = "Keystore Security",
                    tint = if (isKeystoreDegraded) AmberHighlight else EmeraldActive,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = if (isKeystoreDegraded) {
                        "Keystore unavailable — API Key kept in memory only (never written plaintext)."
                    } else {
                        "Stored strictly in Android Keystore / EncryptedSharedPreferences on this device. Never sent to JRS servers."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isKeystoreDegraded) AmberHighlight else MutedText
                )
            }
        }

        // Direct "Get API Key" Action (Full prominence when no key, compact secondary when key exists)
        if (!hasApiKey) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = CyanVoice.copy(alpha = 0.08f),
                border = BorderStroke(1.dp, CyanVoice.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = openApiKeyPage,
                        interactionSource = getKeyInteraction,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyanVoice,
                            contentColor = Color(0xFF061318)
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .pressScale(getKeyInteraction)
                            .testTag("ai_get_api_key_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = "Get API Key from Google AI Studio",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Get API Key",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                    Text(
                        text = FREE_API_KEY_HELPER_BN,
                        style = MaterialTheme.typography.bodySmall,
                        color = EmeraldActive,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.testTag("ai_get_api_key_helper_text")
                    )
                    browserError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = SoftRedStop
                        )
                    }
                }
            }
        }

        // BYOK Gemini API Key Input (with Hide / Show toggle)
        OutlinedTextField(
            value = keyDraft,
            onValueChange = { keyDraft = it },
            label = { Text("Gemini API Key (BYOK)") },
            placeholder = {
                Text(
                    text = if (hasApiKey && maskedKey.isNotBlank()) "Saved: $maskedKey" else "Paste your AIza... key",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Key,
                    contentDescription = "API Key",
                    tint = CyanVoice
                )
            },
            trailingIcon = {
                IconButton(
                    onClick = { showKey = !showKey },
                    modifier = Modifier.testTag("ai_key_visibility_toggle")
                ) {
                    Icon(
                        imageVector = if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = if (showKey) "Hide API Key" else "Show API Key",
                        tint = MutedText
                    )
                }
            },
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = CyanVoice,
                unfocusedBorderColor = MutedBorder,
                focusedContainerColor = MutedCard,
                unfocusedContainerColor = MutedCard.copy(alpha = 0.7f)
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ai_gemini_api_key_input")
        )

        // Test Key + Clear Key buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val toTest = keyDraft.trim()
                    onTestAndSaveKey(toTest)
                    if (toTest.isNotEmpty()) {
                        keyDraft = ""
                    }
                },
                interactionSource = testInteraction,
                enabled = !isTesting && (keyDraft.isNotBlank() || hasApiKey),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CyanVoice,
                    contentColor = Color(0xFF061318)
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1.2f)
                    .heightIn(min = 48.dp)
                    .pressScale(testInteraction)
                    .testTag("ai_test_key_button")
            ) {
                if (isTesting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = Color(0xFF061318)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Testing...", fontWeight = FontWeight.Bold)
                } else {
                    Text(
                        text = if (keyDraft.isNotBlank()) "Save & Test Key" else "Test Key",
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    keyDraft = ""
                    onClearKey()
                },
                interactionSource = clearInteraction,
                enabled = !isTesting && (hasApiKey || keyDraft.isNotBlank()),
                border = BorderStroke(1.dp, SoftRedStop.copy(alpha = 0.65f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(0.8f)
                    .heightIn(min = 48.dp)
                    .pressScale(clearInteraction)
                    .testTag("ai_clear_key_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = "Clear API Key",
                    tint = SoftRedStop,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Clear Key", color = SoftRedStop, maxLines = 1)
            }
        }

        // Compact secondary "Get / Change Key" link stays visible even when a key is saved
        if (hasApiKey) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(
                    onClick = openApiKeyPage,
                    interactionSource = getKeyInteraction,
                    border = BorderStroke(1.dp, CyanVoice.copy(alpha = 0.48f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .pressScale(getKeyInteraction)
                        .testTag("ai_get_api_key_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "Get or Change API Key",
                        tint = CyanVoice,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Get / Change Key",
                        color = CyanVoice,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
                Text(
                    text = FREE_API_KEY_HELPER_BN,
                    style = MaterialTheme.typography.labelSmall,
                    color = MutedText,
                    modifier = Modifier.testTag("ai_get_api_key_helper_text")
                )
                browserError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = SoftRedStop
                    )
                }
            }
        }

        // Auto-Detected Model Badge & Engine Label
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MutedCard,
            border = BorderStroke(1.dp, statusColor.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "AUTO-DETECTED ENGINE & MODEL",
                    style = MaterialTheme.typography.labelSmall,
                    color = MutedText,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = when {
                        detectedModel != null -> detectedEngineLabel.ifBlank { "Gemini TTS ($detectedModel)" }
                        hasApiKey -> "Tap \"Test Key\" to auto-detect best audio model"
                        else -> "No Gemini key configured"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (detectedModel != null) CyanVoice else MutedText,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("ai_detected_model_badge")
                )
                if (detectedModel != null) {
                    Text(
                        text = "Model ID: $detectedModel • Strict Verbatim Audio Mode",
                        style = MaterialTheme.typography.bodySmall,
                        color = EmeraldActive
                    )
                }
                Text(
                    text = "Bound Voice: ${selectedProfile.displayName} → ${selectedProfile.geminiVoiceName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = CyanVoice,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("ai_bound_voice_status_text")
                )
                AnimatedVisibility(visible = keyTestState is TtsKeyTestState.Valid || keyTestState is TtsKeyTestState.Invalid) {
                    when (keyTestState) {
                        is TtsKeyTestState.Valid -> {
                            if (keyTestState.modelId != null) {
                                Text(
                                    text = "API Key Valid (${keyTestState.latencyMs} ms) — Auto-detected ${keyTestState.modelId}.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EmeraldActive,
                                    modifier = Modifier.testTag("ai_key_test_message")
                                )
                            } else {
                                Text(
                                    text = keyTestState.modelWarning
                                        ?: "API Key Valid (${keyTestState.latencyMs} ms), no dedicated TTS model listed.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AmberHighlight,
                                    modifier = Modifier.testTag("ai_key_test_message")
                                )
                            }
                        }
                        is TtsKeyTestState.Invalid -> {
                            Text(
                                text = keyTestState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = SoftRedStop,
                                modifier = Modifier.testTag("ai_key_test_message")
                            )
                        }
                        else -> Unit
                    }
                }
            }
        }

        // Voice Profile Selector (2 Female: Kore, Aoede | 1 Male: Charon)
        Text(
            text = "Voice Profile (Locked Binding)",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        ClampedFontScale {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VoiceProfileSelectorCard(
                        profile = TtsVoiceProfile.GIRL_PORI_MONI,
                        selected = selectedProfile == TtsVoiceProfile.GIRL_PORI_MONI,
                        accent = NeonRoseJannat,
                        onClick = { onSelectProfile(TtsVoiceProfile.GIRL_PORI_MONI) },
                        testTag = "settings_voice_profile_pori_moni",
                        modifier = Modifier.weight(1f)
                    )
                    VoiceProfileSelectorCard(
                        profile = TtsVoiceProfile.GIRL_TISHA_SOFT,
                        selected = selectedProfile == TtsVoiceProfile.GIRL_TISHA_SOFT,
                        accent = VioletPlaying,
                        onClick = { onSelectProfile(TtsVoiceProfile.GIRL_TISHA_SOFT) },
                        testTag = "settings_voice_profile_tisha_soft",
                        modifier = Modifier.weight(1f)
                    )
                }
                VoiceProfileSelectorCard(
                    profile = TtsVoiceProfile.BOY_HERO_ALOM,
                    selected = selectedProfile == TtsVoiceProfile.BOY_HERO_ALOM,
                    accent = CyanVoice,
                    onClick = { onSelectProfile(TtsVoiceProfile.BOY_HERO_ALOM) },
                    testTag = "settings_voice_profile_hero_alom",
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Optional Android TTS Fallback Toggle
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MutedCard,
            border = BorderStroke(1.dp, MutedBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Offline Android TTS Fallback",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "If Gemini quota ends or fails, route local Android TTS cleanly (clearly labeled).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedText
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = androidFallbackEnabled,
                    onCheckedChange = onAndroidFallbackChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF0A1014),
                        checkedTrackColor = AmberHighlight
                    ),
                    modifier = Modifier.testTag("ai_android_fallback_switch")
                )
            }
        }

        // "My Voice" Mic-Gating Toggle + Root Audio Route Status Indicator
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MutedCard,
            border = BorderStroke(1.dp, if (myVoiceEnabled) CyanVoice.copy(alpha = 0.6f) else MutedBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Mic,
                            contentDescription = "My Voice Mic Gate",
                            tint = if (myVoiceEnabled) CyanVoice else MutedText,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = "My Voice (Mic Gating)",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (myVoiceEnabled) CyanVoice else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (myVoiceEnabled) {
                                    "Live mic mixes with AI TTS & soundboard"
                                } else {
                                    "Isolated — only AI TTS / soundboard goes to VC"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MutedText
                            )
                        }
                    }
                    Switch(
                        checked = myVoiceEnabled,
                        onCheckedChange = onMyVoiceChange,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF061318),
                            checkedTrackColor = CyanVoice
                        ),
                        modifier = Modifier.testTag("ai_my_voice_gate_switch")
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = routeColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, routeColor.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Root Audio Route: ${injectionStatus.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = routeColor,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("ai_root_route_status_text")
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceProfileSelectorCard(
    profile: TtsVoiceProfile,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) accent.copy(alpha = 0.16f) else MutedCard,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) accent else MutedBorder),
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (selected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                contentDescription = profile.displayName,
                tint = if (selected) accent else MutedText,
                modifier = Modifier.size(18.dp)
            )
            Column {
                Text(
                    text = profile.shortLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
                    softWrap = false,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = profile.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MutedText,
                    softWrap = false,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
