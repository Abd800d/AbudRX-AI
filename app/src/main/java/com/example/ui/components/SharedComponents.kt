package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.LocalAppStrings
import com.example.ui.theme.CautionAmber
import com.example.ui.theme.CautionAmberBg
import com.example.ui.theme.ClinicalWhite
import com.example.ui.theme.CriticalRed
import com.example.ui.theme.CriticalRedBg
import com.example.ui.theme.Navy800
import com.example.ui.theme.Navy900
import com.example.ui.theme.Turquoise300
import com.example.ui.theme.Turquoise500
import com.example.ui.theme.Turquoise700
import com.example.ui.theme.VerifiedEmerald
import com.example.ui.theme.VerifiedEmeraldBg

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AbudRxTopBar(
    title: String,
    canNavigateBack: Boolean,
    onNavigateBack: () -> Unit = {},
    onToggleLanguage: (() -> Unit)? = null,
) {
    val strings = LocalAppStrings.current
    CenterAlignedTopAppBar(
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        navigationIcon = {
            if (canNavigateBack) {
                IconButton(
                    onClick = onNavigateBack,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("top_bar_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = strings.backLabel,
                    )
                }
            }
        },
        actions = {
            if (onToggleLanguage != null) {
                TextButton(
                    onClick = onToggleLanguage,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("language_toggle_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Language,
                        contentDescription = strings.languageSettingLabel,
                        modifier = Modifier.size(18.dp),
                        tint = Turquoise300,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (strings.isArabic) "EN" else "عربي",
                        color = ClinicalWhite,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
            containerColor = Navy900,
            titleContentColor = ClinicalWhite,
            navigationIconContentColor = ClinicalWhite,
        ),
    )
}

@Composable
fun MedicalSafetyBanner(modifier: Modifier = Modifier) {
    val strings = LocalAppStrings.current
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CautionAmberBg),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Filled.HealthAndSafety,
                contentDescription = strings.safetyBannerTitle,
                tint = CautionAmber,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    text = strings.safetyBannerTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = Navy900,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = strings.safetyBannerBody,
                    style = MaterialTheme.typography.bodySmall,
                    color = Navy800,
                )
            }
        }
    }
}

@Composable
fun OnlineOfflineBadge(
    isOnline: Boolean,
    offlineForced: Boolean,
    modifier: Modifier = Modifier,
) {
    val strings = LocalAppStrings.current
    val effectiveOnline = isOnline && !offlineForced
    val bgColor = if (effectiveOnline) VerifiedEmeraldBg else CautionAmberBg
    val fgColor = if (effectiveOnline) VerifiedEmerald else CautionAmber
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = bgColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (effectiveOnline) Icons.Filled.CloudDone else Icons.Filled.CloudOff,
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (effectiveOnline) strings.onlineBadge else strings.offlineBadge,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = Navy900,
            )
        }
    }
}

enum class BadgeTone {
    VERIFIED,
    CAUTION,
    CRITICAL,
    INFO,
}

@Composable
fun ClinicalPillBadge(
    text: String,
    tone: BadgeTone,
    modifier: Modifier = Modifier,
) {
    val (bg, fg) = when (tone) {
        BadgeTone.VERIFIED -> VerifiedEmeraldBg to VerifiedEmerald
        BadgeTone.CAUTION -> CautionAmberBg to CautionAmber
        BadgeTone.CRITICAL -> CriticalRedBg to CriticalRed
        BadgeTone.INFO -> Color(0xFFE0F7FA) to Turquoise700
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(1.dp, fg.copy(alpha = 0.25f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val icon = when (tone) {
                BadgeTone.VERIFIED -> Icons.Filled.VerifiedUser
                BadgeTone.CAUTION, BadgeTone.CRITICAL -> Icons.Filled.WarningAmber
                BadgeTone.INFO -> null
            }
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = fg,
            )
        }
    }
}

fun navyTurquoiseGradient(): Brush = Brush.linearGradient(
    colors = listOf(Navy900, Navy800, Turquoise700, Turquoise500)
)
