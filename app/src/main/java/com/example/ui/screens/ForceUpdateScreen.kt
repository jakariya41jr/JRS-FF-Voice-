package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.auth.ForceUpdateInfo
import com.example.ui.theme.AmberHighlight
import com.example.ui.theme.CyanVoice
import com.example.ui.theme.MutedBorder
import com.example.ui.theme.MutedCard
import com.example.ui.theme.MutedSurface
import com.example.ui.theme.MutedText
import com.example.ui.theme.SoftRedStop

/**
 * Non-dismissible full-screen blocker shown whenever the backend signals a mandatory update
 * (`forceUpdate: true`, HTTP 426, or local version below server Minimum Version).
 * Back navigation is intentionally disabled until the user updates the app.
 */
@Composable
fun ForceUpdateScreen(
    info: ForceUpdateInfo,
    currentVersionName: String,
    currentVersionCode: Int,
    onDownloadUpdate: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    // Prevent dismissing the mandatory update lock with the system Back button.
    BackHandler(enabled = true) {}

    val requiredVersionLabel = buildString {
        when {
            !info.latestVersionName.isNullOrBlank() -> append("v${info.latestVersionName}")
            !info.minVersionName.isNullOrBlank() -> append("v${info.minVersionName}")
            else -> append("Latest")
        }
        if (info.minVersionCode != null && info.minVersionCode > 0) {
            append(" (min code ${info.minVersionCode})")
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 24.dp)
            .testTag("force_update_screen"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MutedSurface,
            border = BorderStroke(1.5.dp, SoftRedStop.copy(alpha = 0.75f)),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(SoftRedStop.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.SystemUpdate,
                        contentDescription = "Update Required",
                        tint = SoftRedStop,
                        modifier = Modifier.size(38.dp)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = SoftRedStop.copy(alpha = 0.15f),
                    border = BorderStroke(1.dp, SoftRedStop.copy(alpha = 0.6f))
                ) {
                    Text(
                        text = "MANDATORY UPDATE REQUIRED",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = SoftRedStop,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }

                Text(
                    text = "JRS FF Voice আপডেট প্রয়োজন",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )

                Text(
                    text = info.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MutedText,
                    textAlign = TextAlign.Center
                )

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MutedCard,
                    border = BorderStroke(1.dp, MutedBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(horizontalAlignment = Alignment.Start) {
                            Text(
                                text = "Current",
                                style = MaterialTheme.typography.labelSmall,
                                color = MutedText
                            )
                            Text(
                                text = "v$currentVersionName ($currentVersionCode)",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = AmberHighlight
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = "Required",
                                style = MaterialTheme.typography.labelSmall,
                                color = MutedText
                            )
                            Text(
                                text = requiredVersionLabel,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = CyanVoice
                            )
                        }
                    }
                }

                val safeDownloadUrl = info.downloadUrl
                if (!safeDownloadUrl.isNullOrBlank()) {
                    Button(
                        onClick = { onDownloadUpdate(safeDownloadUrl) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyanVoice,
                            contentColor = Color(0xFF061318)
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .testTag("force_update_download_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Download,
                            contentDescription = "Download Update",
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "ডাউনলোড / আপডেট করুন",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AmberHighlight.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, AmberHighlight.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "ডাউনলোড লিংক পাওয়া যায়নি। অনুগ্রহ করে অফিসিয়াল Telegram বা Website চ্যানেল থেকে সর্বশেষ ভার্সনটি ইনস্টল করুন।",
                            style = MaterialTheme.typography.bodySmall,
                            color = AmberHighlight,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "নিরাপত্তার কারণে আপডেট না করা পর্যন্ত অ্যাপের সকল ফিচার বন্ধ থাকবে।",
                    style = MaterialTheme.typography.labelSmall,
                    color = MutedText,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
