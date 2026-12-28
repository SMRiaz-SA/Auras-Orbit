package com.lagradost.cloudstream3.desktop.ui.screens.links

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream3.desktop.ui.components.DesktopUi
import com.lagradost.cloudstream3.utils.ExtractorLink

private val SERVER_BRACKET_REGEX = Regex("\\[(.*?)\\]")
private val SIZE_BRACKET_REGEX = Regex("\\[([0-9.]+\\s*(?:MB|GB|KB))\\]", RegexOption.IGNORE_CASE)
private val SIZE_FALLBACK_REGEX = Regex("([0-9.]+\\s*(?:MB|GB|KB))", RegexOption.IGNORE_CASE)

internal fun extractCleanServer(rawName: String, fallback: String): String {
    val bracketMatch = SERVER_BRACKET_REGEX.find(rawName)
    if (bracketMatch != null) {
        val candidate = bracketMatch.groupValues[1].trim()
        if (!candidate.contains("MB", ignoreCase = true) && !candidate.contains("GB", ignoreCase = true)) {
            return candidate
        }
    }
    val parts = rawName.split(" ", "-", ".").filter { it.isNotBlank() }
    return parts.firstOrNull { it.length > 2 && !it.contains("720") && !it.contains("1080") && !it.contains("x264") } ?: fallback
}

internal fun extractCleanSize(rawName: String): String? {
    val sizeMatch = SIZE_BRACKET_REGEX.find(rawName) ?: SIZE_FALLBACK_REGEX.find(rawName)
    return sizeMatch?.groupValues?.get(1)
}

@Composable
fun StreamLinkCard(
    link: ExtractorLink,
    isP2pEnabled: Boolean = false,
    isBusy: Boolean,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onCopy: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val scale by animateFloatAsState(
        targetValue = if (hovered) 1.01f else 1f,
        animationSpec = tween(150),
        label = "cardScale",
    )

    val label = remember(link, isP2pEnabled) { StreamLinkLabelFormatter.format(link, isP2pEnabled) }
    val isAdaptive = remember(link) { StreamLinkLabelFormatter.isAdaptive(link) }
    val isP2pOff = remember(link, isP2pEnabled) { StreamLinkLabelFormatter.isTorrent(link) && !isP2pEnabled }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .hoverable(interaction),
        shape = RoundedCornerShape(10.dp),
        color = if (hovered) DesktopUi.SurfaceElevated else DesktopUi.SurfaceCard,
        tonalElevation = if (hovered) 6.dp else 2.dp,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (hovered) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f) else DesktopUi.Divider.copy(alpha = 0.4f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Keep link metadata in one shared, single-line label across desktop surfaces.
            Text(
                text = label,
                fontWeight = FontWeight.Medium,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                color = if (isP2pOff) Color(0xFFF59E0B) else DesktopUi.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
                lineHeight = 19.sp,
                modifier = Modifier.fillMaxWidth(),
            )

            // Action Buttons (Copy, Download, Play)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                IconButton(
                    onClick = onCopy,
                    enabled = !isBusy,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        Icons.Default.ContentCopy,
                        contentDescription = "Copy Stream URL",
                        tint = DesktopUi.TextMuted,
                        modifier = Modifier.size(16.dp),
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                if (isAdaptive) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, DesktopUi.Divider.copy(alpha = 0.5f)),
                        modifier = Modifier.defaultMinSize(minHeight = 34.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                Icons.Default.SmartDisplay,
                                contentDescription = null,
                                tint = DesktopUi.TextMuted,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Stream Only",
                                style = MaterialTheme.typography.labelSmall,
                                color = DesktopUi.TextMuted,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = onDownload,
                        enabled = !isBusy,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 34.dp),
                    ) {
                        Icon(
                            Icons.Default.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "Download",
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Button(
                    onClick = onPlay,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DesktopUi.Accent,
                        contentColor = Color.White,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 34.dp),
                ) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        "Play",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}
