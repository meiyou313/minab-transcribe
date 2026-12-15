package io.github.meiyou313.minabtranscribe.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.meiyou313.minabtranscribe.R
import io.github.meiyou313.minabtranscribe.asr.ModelEntry
import io.github.meiyou313.minabtranscribe.data.UiLanguage
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(
    palette: MinabPalette,
    activeUiLang: UiLanguage,
    activeModel: ModelEntry?,
    installedCount: Int,
    totalModelsCount: Int,
    installedMb: Double,
    isRecording: Boolean,
    micLevel: Float,
    qualityBeam: Int,
    liveText: String,
    partialText: String,
    statusMessage: String,
    fontSize: Int,
    tr: (String) -> String,
    onToggleRecord: () -> Unit,
    onCycleQuality: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenLanguagePicker: () -> Unit,
    onOpenFiles: () -> Unit,
    onEditLiveText: (String) -> Unit,
    onClearLive: () -> Unit,
    onCopyLive: () -> Unit,
    onShareLive: () -> Unit,
    onSaveHistory: () -> Unit,
) {
    var elapsedSec by remember { mutableIntStateOf(0) }
    LaunchedEffect(isRecording) {
        if (isRecording) {
            elapsedSec = 0
            while (true) {
                delay(1000)
                elapsedSec += 1
            }
        }
    }

    val pulseAnim = rememberInfiniteTransition(label = "orb")
    val breathe by pulseAnim.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isRecording) 1200 else 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ring"
    )

    val orbColor = when {
        isRecording -> palette.orbRed
        activeModel != null -> palette.orbGreen
        else -> palette.accent
    }

    val qualityTitle = when (qualityBeam) {
        1 -> tr("quality_1")
        2 -> tr("quality_2")
        8 -> tr("quality_8")
        else -> tr("quality_4")
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Top Brand Row + Language Pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Brush.linearGradient(listOf(palette.accent, Color(0xFF0EA5E9)))),
                    contentAlignment = Alignment.Center
                ) {
                    Text("M", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                }
                Text(
                    "Minab Transcribe",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary
                )
            }

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = palette.surface,
                border = BorderStroke(1.dp, palette.border),
                modifier = Modifier.clickable { onOpenLanguagePicker() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CountryFlagBadge(activeUiLang.countryCode, width = 20.dp, height = 14.dp)
                    Text(
                        activeUiLang.code.uppercase(),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        // Arman-VPN-inspired Hero Concentric Rings + Central Orb
        Box(
            modifier = Modifier.size(230.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val c = center
                val baseR = size.minDimension * 0.30f
                val maxR = size.minDimension * 0.49f
                // Subtle soft radial halo
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(orbColor.copy(alpha = if (isRecording) 0.24f else 0.14f), Color.Transparent),
                        center = c,
                        radius = maxR
                    ),
                    radius = maxR,
                    center = c
                )
                // Concentric radar rings
                for (i in 1..4) {
                    val fraction = ((i * 0.25f + (if (isRecording) breathe * 0.25f else 0f)) % 1f)
                    val r = baseR + (maxR - baseR) * fraction
                    val alpha = (1f - fraction) * (if (isRecording) 0.38f else 0.18f)
                    drawCircle(
                        color = orbColor.copy(alpha = alpha),
                        radius = r,
                        center = c,
                        style = Stroke(width = 1.5.dp.toPx())
                    )
                }
                if (isRecording && micLevel > 0.02f) {
                    drawCircle(
                        color = orbColor.copy(alpha = 0.22f),
                        radius = baseR + micLevel * 28.dp.toPx(),
                        center = c
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(134.dp)
                    .shadow(14.dp, CircleShape, ambientColor = orbColor, spotColor = orbColor)
                    .clip(CircleShape)
                    .background(orbColor)
                    .clickable { onToggleRecord() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(if (isRecording) R.drawable.ic_stop else R.drawable.ic_mic),
                    contentDescription = if (isRecording) "Stop" else "Record",
                    tint = Color.White,
                    modifier = Modifier.size(44.dp)
                )
            }
        }

        Text(
            text = when {
                isRecording -> tr("status_rec")
                activeModel != null -> tr("status_ready")
                else -> statusMessage.ifBlank { tr("status_offline") }
            },
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold,
            color = orbColor
        )

        Spacer(Modifier.height(8.dp))

        // Floating Latency / Quality Pill (clickable to cycle beam)
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = palette.surface,
            border = BorderStroke(1.dp, palette.border),
            shadowElevation = 2.dp,
            modifier = Modifier.clickable { onCycleQuality() }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_sparkles),
                    contentDescription = null,
                    tint = orbColor,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = if (isRecording) {
                        String.format("%02d:%02d · %s", elapsedSec / 60, elapsedSec % 60, qualityTitle)
                    } else {
                        "$qualityTitle · Offline"
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = orbColor
                )
            }
        }

        Spacer(Modifier.height(22.dp))

        // Card 1: Active Model Selector Card (modeled on Arman VPN Location Card)
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surface,
            border = BorderStroke(1.dp, palette.border),
            shadowElevation = 1.dp,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenModels() }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                CountryFlagBadge(
                    code = activeModel?.countryCodes?.firstOrNull() ?: "IR",
                    width = 36.dp,
                    height = 25.dp
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_sparkles),
                            contentDescription = null,
                            tint = palette.orbGreen,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = if (activeModel != null) tr("btn_active") else tr("nav_models"),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.orbGreen
                        )
                    }
                    Text(
                        text = if (activeModel != null) {
                            if (activeUiLang.code == "fa") activeModel.nameFa else activeModel.nameEn
                        } else {
                            tr("model_load_hint")
                        },
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_right),
                    contentDescription = null,
                    tint = palette.textMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Card 2: Either Live Transcript Editor (when text active) OR Storage/Models Circular Progress Summary Card
        val hasTranscript = liveText.isNotBlank() || partialText.isNotBlank() || isRecording
        if (!hasTranscript) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = palette.surface,
                border = BorderStroke(1.dp, palette.border),
                shadowElevation = 1.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenFiles() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    val ratio = (installedCount.toFloat() / totalModelsCount.coerceAtLeast(1)).coerceIn(0.05f, 1f)
                    Box(modifier = Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val strokeW = 5.dp.toPx()
                            drawArc(
                                color = palette.border,
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                style = Stroke(width = strokeW)
                            )
                            drawArc(
                                color = palette.orbGreen,
                                startAngle = -90f,
                                sweepAngle = 360f * ratio,
                                useCenter = false,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round)
                            )
                        }
                        Text(
                            text = "${installedCount}",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = tr("nav_models"),
                            fontSize = 12.sp,
                            color = palette.textMuted
                        )
                        Text(
                            text = String.format("%.1f MB", installedMb),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = palette.textPrimary
                        )
                        Text(
                            text = "$installedCount / $totalModelsCount packs · Tap to transcribe audio file",
                            fontSize = 12.sp,
                            color = palette.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        painter = painterResource(R.drawable.ic_chevron_right),
                        contentDescription = null,
                        tint = palette.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        } else {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = palette.surface,
                border = BorderStroke(1.dp, palette.border),
                shadowElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = liveText,
                        onValueChange = onEditLiveText,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = fontSize.sp),
                        placeholder = { Text("...") },
                        minLines = 3,
                        maxLines = 7,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (partialText.isNotBlank()) {
                        Text(
                            text = partialText,
                            fontSize = 13.sp,
                            color = palette.accent,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledTonalIconButton(onClick = onCopyLive) {
                            Icon(painterResource(R.drawable.ic_copy), contentDescription = "Copy", modifier = Modifier.size(18.dp))
                        }
                        FilledTonalIconButton(onClick = onShareLive) {
                            Icon(painterResource(R.drawable.ic_share), contentDescription = "Share", modifier = Modifier.size(18.dp))
                        }
                        FilledTonalIconButton(onClick = onSaveHistory) {
                            Icon(painterResource(R.drawable.ic_save), contentDescription = "Save", modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onClearLive) {
                            Text(tr("btn_clear"))
                        }
                    }
                }
            }
        }
    }
}
