package io.github.meiyou313.minabtranscribe.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.meiyou313.minabtranscribe.R
import io.github.meiyou313.minabtranscribe.asr.DownloadProgress
import io.github.meiyou313.minabtranscribe.asr.ModelEntry

@Composable
fun ModelsScreen(
    palette: MinabPalette,
    uiLangCode: String,
    models: List<ModelEntry>,
    loadedModelId: String?,
    lidInstalled: Boolean,
    dlProgress: DownloadProgress,
    tr: (String) -> String,
    onImportLocal: () -> Unit,
    onDownloadLid: () -> Unit,
    onDeleteLid: () -> Unit,
    onDownloadModel: (ModelEntry) -> Unit,
    onLoadModel: (ModelEntry) -> Unit,
    onDeleteModel: (ModelEntry) -> Unit,
    onCancelDownload: () -> Unit,
) {
    var search by remember { mutableStateOf("") }
    val filtered = remember(models, search) {
        models.filter {
            search.isBlank() ||
                it.id.contains(search, ignoreCase = true) ||
                it.nameEn.contains(search, ignoreCase = true) ||
                it.nameFa.contains(search, ignoreCase = true) ||
                it.languages.any { l -> l.contains(search, ignoreCase = true) }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = tr("nav_models"),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary
                )
                FilledTonalButton(onClick = onImportLocal) {
                    Text(".tzf / .gz")
                }
            }
        }

        // Compact Search Input
        item {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text(tr("search_placeholder")) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Active download bar
        if (dlProgress.active) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = palette.surface,
                    border = BorderStroke(1.dp, palette.accent)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "${dlProgress.item} · ${String.format("%.1f", dlProgress.downloadedBytes / 1_048_576.0)} MB",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary
                            )
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        TextButton(onClick = onCancelDownload) {
                            Text(tr("btn_cancel"))
                        }
                    }
                }
            }
        }

        // Section 1: Smart Engine (TinyLID) inspired by Arman VPN's top Automatic card
        item {
            Text(
                text = "Smart Support",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.sectionLabel,
                modifier = Modifier.padding(top = 4.dp, start = 4.dp)
            )
        }
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = palette.surface,
                border = BorderStroke(1.dp, palette.border)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.lavenderBg),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_sparkles),
                            contentDescription = null,
                            tint = palette.lavenderFg,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "TinyLID Auto-Detect",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )
                        Text(
                            text = "Offline 78-language identifier",
                            fontSize = 12.sp,
                            color = palette.textMuted
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.mintBg
                    ) {
                        Text(
                            text = "3.7 MB",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.mintFg,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                    if (lidInstalled) {
                        IconButton(onClick = onDeleteLid, modifier = Modifier.size(34.dp)) {
                            Icon(
                                painter = painterResource(R.drawable.ic_delete),
                                contentDescription = "Delete",
                                tint = palette.orbRed,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    } else {
                        IconButton(
                            onClick = onDownloadLid,
                            enabled = !dlProgress.active,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_download),
                                contentDescription = "Download",
                                tint = palette.accent,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }
        }

        // Section 2: Compact Grouped Language Packs (Arman VPN Servers list style)
        item {
            Text(
                text = "Language Packs (${filtered.size})",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.sectionLabel,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp)
            )
        }

        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = palette.surface,
                border = BorderStroke(1.dp, palette.border)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    filtered.forEachIndexed { idx, m ->
                        val isActive = loadedModelId == m.id
                        if (idx > 0) {
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = palette.border,
                                modifier = Modifier.padding(horizontal = 14.dp)
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (m.installed) onLoadModel(m)
                                    else if (!dlProgress.active) onDownloadModel(m)
                                }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            ModelFlagRow(codes = m.countryCodes, palette = palette)

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (uiLangCode == "fa") m.nameFa else m.nameEn,
                                    fontSize = 14.sp,
                                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${m.id} · ${m.languages.joinToString(", ")}",
                                    fontSize = 11.5.sp,
                                    color = palette.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (isActive) palette.mintBg else palette.surfaceMuted
                            ) {
                                Text(
                                    text = if (isActive) tr("btn_active") else "${m.sizeMb} MB",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isActive) palette.mintFg else palette.textMuted,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }

                            if (m.installed) {
                                RadioButton(
                                    selected = isActive,
                                    onClick = { onLoadModel(m) },
                                    modifier = Modifier.size(28.dp)
                                )
                                IconButton(
                                    onClick = { onDeleteModel(m) },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_delete),
                                        contentDescription = "Delete",
                                        tint = palette.orbRed,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            } else {
                                IconButton(
                                    onClick = { onDownloadModel(m) },
                                    enabled = !dlProgress.active,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_download),
                                        contentDescription = "Download",
                                        tint = palette.accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
