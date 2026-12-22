package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.system.ActivePrivilegeBackend
import com.example.system.DiagnosticDeviceSnapshot
import com.example.system.DiagnosticLevel
import com.example.system.DiagnosticLogEntry
import com.example.system.RootAccessState
import com.example.system.RootAudioCapabilities
import com.example.system.ShizukuServiceStatus
import com.example.ui.theme.AmberHighlight
import com.example.ui.theme.CyanVoice
import com.example.ui.theme.EmeraldActive
import com.example.ui.theme.MutedBorder
import com.example.ui.theme.MutedCard
import com.example.ui.theme.MutedText
import com.example.ui.theme.SoftRedStop
import com.example.ui.theme.VioletPlaying

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticLogsCard(
    deviceSnapshot: DiagnosticDeviceSnapshot,
    rootState: RootAccessState,
    activeBackend: ActivePrivilegeBackend,
    audioCapabilities: RootAudioCapabilities,
    shizukuStatus: ShizukuServiceStatus,
    shizukuRebindState: String,
    isKeepAliveRunning: Boolean,
    entries: List<DiagnosticLogEntry>,
    expanded: Boolean = false,
    onToggleExpanded: () -> Unit,
    onCopyLogs: () -> Unit,
    onSaveLogsTxt: () -> Unit,
    onShareLogsTxt: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val logScrollState = rememberScrollState()
    val horizontalLogScroll = rememberScrollState()

    LaunchedEffect(entries.size, expanded) {
        if (expanded && entries.isNotEmpty()) {
            logScrollState.animateScrollTo(logScrollState.maxValue)
        }
    }

    val errorCount = entries.count { it.level == DiagnosticLevel.ERROR }
    val warnCount = entries.count { it.level == DiagnosticLevel.WARN }
    val badgeText = when {
        errorCount > 0 -> "$errorCount ERR"
        warnCount > 0 -> "$warnCount WARN"
        else -> "${entries.size} LOGS"
    }
    val badgeColor = when {
        errorCount > 0 -> SoftRedStop
        warnCount > 0 -> AmberHighlight
        else -> CyanVoice
    }

    CollapsibleSettingsCard(
        title = "Diagnostic Logs",
        subtitle = "Real-time device, permission, Root/Shizuku & audio routing logs",
        icon = Icons.Filled.BugReport,
        iconTint = badgeColor,
        badgeText = badgeText,
        badgeColor = badgeColor,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        headerTestTag = "settings_header_diagnostic_logs",
        badgeTestTag = "settings_badge_diagnostic_logs",
        modifier = modifier.testTag("settings_diagnostic_logs_card")
    ) {
        // Device & Permission Summary Chips
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DiagChip(label = deviceSnapshot.shortDeviceLabel(), color = CyanVoice)
            DiagChip(
                label = "v${deviceSnapshot.appVersionName} (${deviceSnapshot.appVersionCode})",
                color = VioletPlaying
            )
            DiagChip(
                label = "Root: ${rootState.name}",
                color = if (rootState == RootAccessState.GRANTED) EmeraldActive else AmberHighlight
            )
            DiagChip(
                label = "SELinux: ${audioCapabilities.selinuxMode}",
                color = if (audioCapabilities.selinuxMode == "Permissive") EmeraldActive else AmberHighlight
            )
            DiagChip(
                label = "Backend: ${activeBackend.name}",
                color = when (activeBackend) {
                    ActivePrivilegeBackend.ROOT -> EmeraldActive
                    ActivePrivilegeBackend.SHIZUKU -> VioletPlaying
                    else -> MutedText
                }
            )
            DiagChip(
                label = "Shizuku: ${if (shizukuStatus.isRunning && shizukuStatus.isPermissionGranted) "OK" else shizukuRebindState.take(18)}",
                color = if (shizukuStatus.isRunning && shizukuStatus.isPermissionGranted) EmeraldActive else AmberHighlight
            )
            DiagChip(
                label = "Overlay: ${if (deviceSnapshot.overlayGranted) "OK" else "NO"}",
                color = if (deviceSnapshot.overlayGranted) EmeraldActive else SoftRedStop
            )
            DiagChip(
                label = "Notif: ${if (deviceSnapshot.notificationGranted) "OK" else "NO"}",
                color = if (deviceSnapshot.notificationGranted) EmeraldActive else AmberHighlight
            )
            DiagChip(
                label = "Battery: ${if (deviceSnapshot.batteryUnrestricted) "Unrestricted" else "Optimized"}",
                color = if (deviceSnapshot.batteryUnrestricted) EmeraldActive else AmberHighlight
            )
            DiagChip(
                label = "Keep-Alive: ${if (isKeepAliveRunning) "ON" else "OFF"}",
                color = if (isKeepAliveRunning) EmeraldActive else MutedText
            )
        }

        // Terminal-style scrollable log viewer
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = Color(0xFF070C12),
            border = BorderStroke(1.dp, MutedBorder),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 148.dp, max = 260.dp)
                .testTag("diagnostic_logs_viewport")
        ) {
            if (entries.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No diagnostic events logged yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedText
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(logScrollState)
                        .horizontalScroll(horizontalLogScroll)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    entries.forEach { entry ->
                        val lineColor = when (entry.level) {
                            DiagnosticLevel.OK -> EmeraldActive
                            DiagnosticLevel.WARN -> AmberHighlight
                            DiagnosticLevel.ERROR -> SoftRedStop
                            DiagnosticLevel.INFO -> Color(0xFFD6E4F0)
                        }
                        Text(
                            text = entry.formatLine(),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = lineColor,
                            softWrap = false,
                            modifier = Modifier.background(Color.Transparent)
                        )
                    }
                }
            }
        }

        Text(
            text = "API keys, license keys, and tokens are automatically redacted before export.",
            style = MaterialTheme.typography.labelSmall,
            color = MutedText
        )

        // Action Buttons Row 1: Copy + Save .txt
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onCopyLogs,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CyanVoice,
                    contentColor = Color(0xFF061318)
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("diag_copy_logs_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = "Copy Logs",
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Copy Logs",
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = onSaveLogsTxt,
                border = BorderStroke(1.dp, EmeraldActive.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("diag_save_txt_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Save,
                    contentDescription = "Save as .txt",
                    tint = EmeraldActive,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Save .txt",
                    color = EmeraldActive,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Action Buttons Row 2: Share .txt + Clear Logs
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onShareLogsTxt,
                border = BorderStroke(1.dp, VioletPlaying.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("diag_share_txt_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Share,
                    contentDescription = "Share .txt report",
                    tint = VioletPlaying,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Share .txt",
                    color = VioletPlaying,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = onClearLogs,
                border = BorderStroke(1.dp, SoftRedStop.copy(alpha = 0.6f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("diag_clear_logs_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.DeleteSweep,
                    contentDescription = "Clear Logs",
                    tint = SoftRedStop,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Clear Logs",
                    color = SoftRedStop,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun DiagChip(
    label: String,
    color: Color
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MutedCard,
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f))
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
