package io.github.meiyou313.minabtranscribe.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.meiyou313.minabtranscribe.R
import io.github.meiyou313.minabtranscribe.data.*
import kotlin.math.roundToInt

enum class SettingsSubPage {
    MENU, APPEARANCE, LANGUAGE, KEYBOARD, HISTORY, FILTERS, LLM, FAQ, BUGS, ABOUT
}

@Composable
fun SettingsScreen(
    subPage: SettingsSubPage,
    onNavigateSub: (SettingsSubPage) -> Unit,
    onOpenModels: () -> Unit,
    palette: MinabPalette,
    settings: AppSettings,
    languages: List<UiLanguage>,
    activeUiLang: UiLanguage,
    history: List<HistoryItem>,
    logsText: String,
    appVersion: String,
    updateMsg: String,
    updateInfo: UpdateResult?,
    tr: (String) -> String,
    onUpdateSettings: (AppSettings) -> Unit,
    onCopyText: (String) -> Unit,
    onShareText: (String) -> Unit,
    onDeleteHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    onClearLogs: () -> Unit,
    onOpenImeSettings: () -> Unit,
    onCheckUpdates: () -> Unit,
    onOpenReleaseUrl: (String) -> Unit,
) {
    if (subPage == SettingsSubPage.MENU) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = tr("nav_settings"),
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )

            SectionTitle(tr("nav_appearance"), palette)
            GroupedCard(palette) {
                SettingsRow(
                    icon = R.drawable.ic_palette,
                    title = tr("nav_appearance"),
                    subtitle = "${settings.themeMode.replaceFirstChar { it.uppercase() }} · ${settings.fontSize}sp",
                    palette = palette,
                    onClick = { onNavigateSub(SettingsSubPage.APPEARANCE) }
                )
                RowDivider(palette)
                SettingsRow(
                    icon = R.drawable.ic_globe,
                    title = tr("ui_language"),
                    subtitle = activeUiLang.name,
                    palette = palette,
                    trailing = { CountryFlagBadge(activeUiLang.countryCode, width = 22.dp, height = 15.dp) },
                    onClick = { onNavigateSub(SettingsSubPage.LANGUAGE) }
                )
                RowDivider(palette)
                SettingsRow(
                    icon = R.drawable.ic_models,
                    title = tr("nav_models"),
                    palette = palette,
                    onClick = onOpenModels
                )
            }

            SectionTitle(tr("settings_dictation"), palette)
            GroupedCard(palette) {
                SettingsRow(
                    icon = R.drawable.ic_keyboard,
                    title = "Voice Keyboard & Audio",
                    palette = palette,
                    onClick = { onNavigateSub(SettingsSubPage.KEYBOARD) }
                )
                RowDivider(palette)
                SettingsRow(
                    icon = R.drawable.ic_sliders,
                    title = tr("settings_text"),
                    palette = palette,
                    onClick = { onNavigateSub(SettingsSubPage.FILTERS) }
                )
                RowDivider(palette)
                SettingsRow(
                    icon = R.drawable.ic_sparkles,
                    title = tr("settings_llm"),
                    palette = palette,
                    onClick = { onNavigateSub(SettingsSubPage.LLM) }
                )
                RowDivider(palette)
                SettingsRow(
                    icon = R.drawable.ic_history,
                    title = tr("nav_history"),
                    subtitle = "${history.size} items",
                    palette = palette,
                    onClick = { onNavigateSub(SettingsSubPage.HISTORY) }
                )
            }

            SectionTitle(tr("nav_about"), palette)
            GroupedCard(palette) {
                SettingsRow(
                    icon = R.drawable.ic_help,
                    title = tr("nav_faq"),
                    palette = palette,
                    onClick = { onNavigateSub(SettingsSubPage.FAQ) }
                )
                RowDivider(palette)
                SettingsRow(
                    icon = R.drawable.ic_bug,
                    title = tr("nav_bugs"),
                    palette = palette,
                    onClick = { onNavigateSub(SettingsSubPage.BUGS) }
                )
                RowDivider(palette)
                SettingsRow(
                    icon = R.drawable.ic_info,
                    title = tr("nav_about"),
                    subtitle = "v$appVersion",
                    palette = palette,
                    onClick = { onNavigateSub(SettingsSubPage.ABOUT) }
                )
            }
        }
        return
    }

    // Sub-screen with clean Arman-VPN back bar
    val subTitle = when (subPage) {
        SettingsSubPage.APPEARANCE -> tr("nav_appearance")
        SettingsSubPage.LANGUAGE -> tr("ui_language")
        SettingsSubPage.KEYBOARD -> "Voice Keyboard & Audio"
        SettingsSubPage.HISTORY -> tr("nav_history")
        SettingsSubPage.FILTERS -> tr("settings_text")
        SettingsSubPage.LLM -> tr("settings_llm")
        SettingsSubPage.FAQ -> tr("nav_faq")
        SettingsSubPage.BUGS -> tr("nav_bugs")
        SettingsSubPage.ABOUT -> tr("nav_about")
        SettingsSubPage.MENU -> tr("nav_settings")
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { onNavigateSub(SettingsSubPage.MENU) }) {
                Icon(
                    painter = painterResource(R.drawable.ic_back),
                    contentDescription = "Back",
                    tint = palette.textPrimary
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = subTitle,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        when (subPage) {
            SettingsSubPage.APPEARANCE -> AppearanceSubScreen(palette, settings, tr, onUpdateSettings)
            SettingsSubPage.LANGUAGE -> LanguageSubScreen(palette, settings, languages, onUpdateSettings)
            SettingsSubPage.KEYBOARD -> KeyboardSubScreen(palette, settings, tr, onUpdateSettings, onOpenImeSettings)
            SettingsSubPage.HISTORY -> HistorySubScreen(palette, history, tr, onCopyText, onShareText, onDeleteHistory, onClearHistory)
            SettingsSubPage.FILTERS -> FiltersSubScreen(palette, settings, tr, onUpdateSettings)
            SettingsSubPage.LLM -> LlmSubScreen(palette, settings, tr, onUpdateSettings)
            SettingsSubPage.FAQ -> FaqSubScreen(palette, activeUiLang, languages, tr)
            SettingsSubPage.BUGS -> BugsSubScreen(palette, logsText, tr, onShareText, onCopyText, onClearLogs)
            SettingsSubPage.ABOUT -> AboutSubScreen(palette, appVersion, updateMsg, updateInfo, tr, onCheckUpdates, onOpenReleaseUrl)
            SettingsSubPage.MENU -> Unit
        }
    }
}

@Composable
private fun SectionTitle(title: String, palette: MinabPalette) {
    Text(
        text = title,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = palette.sectionLabel,
        modifier = Modifier.padding(top = 4.dp, start = 4.dp)
    )
}

@Composable
private fun GroupedCard(palette: MinabPalette, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun RowDivider(palette: MinabPalette) {
    HorizontalDivider(
        thickness = 1.dp,
        color = palette.border,
        modifier = Modifier.padding(horizontal = 16.dp)
    )
}

@Composable
private fun SettingsRow(
    icon: Int,
    title: String,
    subtitle: String? = null,
    palette: MinabPalette,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = palette.textPrimary,
            modifier = Modifier.size(21.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = 12.sp, color = palette.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.invoke()
        Icon(
            painter = painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            tint = palette.textMuted,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun AppearanceSubScreen(
    palette: MinabPalette,
    settings: AppSettings,
    tr: (String) -> String,
    onUpdateSettings: (AppSettings) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        GroupedCard(palette) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(tr("theme_mode"), fontWeight = FontWeight.Bold, color = palette.textPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("system" to tr("theme_system"), "dark" to tr("theme_dark"), "light" to tr("theme_light")).forEach { (mode, lbl) ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { onUpdateSettings(settings.copy(themeMode = mode)) },
                            label = { Text(lbl) }
                        )
                    }
                }
                Text(tr("accent_color"), fontWeight = FontWeight.Bold, color = palette.textPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf("indigo", "teal", "emerald", "rose", "amber").forEach { acc ->
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(accentColorFor(acc))
                                .border(2.5.dp, if (settings.accent == acc) palette.textPrimary else Color.Transparent, CircleShape)
                                .clickable { onUpdateSettings(settings.copy(accent = acc)) }
                        )
                    }
                }
                Text("${tr("font_size")}: ${settings.fontSize} px", fontWeight = FontWeight.Bold, color = palette.textPrimary)
                Slider(
                    value = settings.fontSize.toFloat(),
                    onValueChange = { onUpdateSettings(settings.copy(fontSize = it.roundToInt())) },
                    valueRange = 13f..22f
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = palette.surfaceMuted,
                    border = BorderStroke(1.dp, palette.border)
                ) {
                    Text(
                        text = tr("font_preview_sample"),
                        fontSize = settings.fontSize.sp,
                        color = palette.textPrimary,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LanguageSubScreen(
    palette: MinabPalette,
    settings: AppSettings,
    languages: List<UiLanguage>,
    onUpdateSettings: (AppSettings) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
    ) {
        item {
            GroupedCard(palette) {
                languages.forEachIndexed { idx, l ->
                    if (idx > 0) RowDivider(palette)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onUpdateSettings(settings.copy(uiLang = l.code)) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CountryFlagBadge(l.countryCode, width = 26.dp, height = 18.dp)
                        Text(
                            text = l.name,
                            fontSize = 15.sp,
                            fontWeight = if (settings.uiLang == l.code) FontWeight.Bold else FontWeight.Normal,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        RadioButton(
                            selected = settings.uiLang == l.code,
                            onClick = { onUpdateSettings(settings.copy(uiLang = l.code)) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyboardSubScreen(
    palette: MinabPalette,
    settings: AppSettings,
    tr: (String) -> String,
    onUpdateSettings: (AppSettings) -> Unit,
    onOpenImeSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        GroupedCard(palette) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Minab Voice Keyboard (Offline IME)", fontWeight = FontWeight.Bold, color = palette.textPrimary)
                Text(
                    "Type by voice inside WhatsApp, Telegram, Chrome, and any Android app using your offline Minab models.",
                    fontSize = 13.sp,
                    color = palette.textMuted
                )
                Button(onClick = onOpenImeSettings, shape = RoundedCornerShape(12.dp)) {
                    Text("Open Android Keyboard Settings")
                }
                HorizontalDivider(color = palette.border)
                SwitchRow(
                    title = tr("audio_feedback"),
                    checked = settings.audioFeedback,
                    onCheckedChange = { onUpdateSettings(settings.copy(audioFeedback = it)) }
                )
                SwitchRow(
                    title = tr("trailing_space"),
                    checked = settings.appendTrailingSpace,
                    onCheckedChange = { onUpdateSettings(settings.copy(appendTrailingSpace = it)) }
                )
            }
        }
    }
}

@Composable
private fun FiltersSubScreen(
    palette: MinabPalette,
    settings: AppSettings,
    tr: (String) -> String,
    onUpdateSettings: (AppSettings) -> Unit,
) {
    var fromWord by remember { mutableStateOf("") }
    var toWord by remember { mutableStateOf("") }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        GroupedCard(palette) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchRow(
                    title = tr("persian_norm"),
                    checked = settings.persianNormalizer,
                    onCheckedChange = { onUpdateSettings(settings.copy(persianNormalizer = it)) }
                )
                SwitchRow(
                    title = tr("filler_removal"),
                    checked = settings.fillerWordRemoval,
                    onCheckedChange = { onUpdateSettings(settings.copy(fillerWordRemoval = it)) }
                )
            }
        }
        SectionTitle(tr("custom_words"), palette)
        GroupedCard(palette) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = fromWord,
                        onValueChange = { fromWord = it },
                        placeholder = { Text("Spoken") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = toWord,
                        onValueChange = { toWord = it },
                        placeholder = { Text("Replace") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalIconButton(onClick = {
                        if (fromWord.isNotBlank()) {
                            onUpdateSettings(settings.copy(customWords = settings.customWords + CustomWordRule(fromWord.trim(), toWord.trim())))
                            fromWord = ""; toWord = ""
                        }
                    }) {
                        Icon(painterResource(R.drawable.ic_plus), contentDescription = "Add", modifier = Modifier.size(18.dp))
                    }
                }
                settings.customWords.forEachIndexed { idx, rule ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${rule.from} → ${rule.to}", modifier = Modifier.weight(1f), color = palette.textPrimary)
                        IconButton(onClick = {
                            onUpdateSettings(settings.copy(customWords = settings.customWords.filterIndexed { i, _ -> i != idx }))
                        }) {
                            Icon(painterResource(R.drawable.ic_close), contentDescription = "Remove", tint = palette.orbRed, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LlmSubScreen(
    palette: MinabPalette,
    settings: AppSettings,
    tr: (String) -> String,
    onUpdateSettings: (AppSettings) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        GroupedCard(palette) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchRow(
                    title = tr("llm_enabled"),
                    checked = settings.llmEnabled,
                    onCheckedChange = { onUpdateSettings(settings.copy(llmEnabled = it)) }
                )
                OutlinedTextField(
                    value = settings.llmUrl,
                    onValueChange = { onUpdateSettings(settings.copy(llmUrl = it)) },
                    label = { Text(tr("llm_url")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = settings.llmModel,
                    onValueChange = { onUpdateSettings(settings.copy(llmModel = it)) },
                    label = { Text(tr("llm_model")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = settings.llmApiKey,
                    onValueChange = { onUpdateSettings(settings.copy(llmApiKey = it)) },
                    label = { Text(tr("llm_api_key")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = settings.llmPrompt,
                    onValueChange = { onUpdateSettings(settings.copy(llmPrompt = it)) },
                    label = { Text(tr("llm_prompt")) },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun HistorySubScreen(
    palette: MinabPalette,
    history: List<HistoryItem>,
    tr: (String) -> String,
    onCopyText: (String) -> Unit,
    onShareText: (String) -> Unit,
    onDeleteHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
) {
    var search by remember { mutableStateOf("") }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text(tr("search_placeholder")) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onClearHistory) { Text(tr("btn_clear_history"), color = palette.orbRed) }
        }
        Spacer(Modifier.height(10.dp))
        val filtered = history.filter { search.isBlank() || it.title.contains(search, true) || it.text.contains(search, true) }
        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(tr("no_history"), color = palette.textMuted)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(filtered, key = { it.id }) { item ->
                    GroupedCard(palette) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("${item.title} · ${item.modelId}", fontWeight = FontWeight.Bold, color = palette.textPrimary)
                            Text(item.text, maxLines = 4, overflow = TextOverflow.Ellipsis, color = palette.textPrimary)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { onCopyText(item.text) }) { Text(tr("btn_copy")) }
                                TextButton(onClick = { onShareText(item.text) }) { Text("Share") }
                                TextButton(onClick = { onDeleteHistory(item.id) }) { Text(tr("btn_delete"), color = palette.orbRed) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FaqSubScreen(
    palette: MinabPalette,
    activeUiLang: UiLanguage,
    languages: List<UiLanguage>,
    tr: (String) -> String,
) {
    var faqSearch by remember { mutableStateOf("") }
    val cats = activeUiLang.faq.ifEmpty { languages.first { it.code == "en" }.faq }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = faqSearch,
            onValueChange = { faqSearch = it },
            placeholder = { Text(tr("search_placeholder")) },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(cats) { cat ->
                val items = cat.items.filter { faqSearch.isBlank() || it.q.contains(faqSearch, true) || it.a.contains(faqSearch, true) }
                if (items.isNotEmpty()) {
                    GroupedCard(palette) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(cat.category, fontWeight = FontWeight.Bold, color = palette.sectionLabel)
                            items.forEach { qna ->
                                Text(qna.q, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                                Text(qna.a, fontSize = 13.sp, color = palette.textMuted)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BugsSubScreen(
    palette: MinabPalette,
    logsText: String,
    tr: (String) -> String,
    onShareText: (String) -> Unit,
    onCopyText: (String) -> Unit,
    onClearLogs: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onShareText(logsText) }) { Text(tr("btn_download_log")) }
            OutlinedButton(onClick = { onCopyText(logsText) }) { Text(tr("btn_copy")) }
            OutlinedButton(onClick = onClearLogs) { Text(tr("btn_clear_log")) }
        }
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = palette.surface,
            border = BorderStroke(1.dp, palette.border),
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) {
            Text(
                text = logsText.ifBlank { "No logs yet." },
                modifier = Modifier.padding(14.dp).verticalScroll(rememberScrollState()),
                fontSize = 12.sp,
                color = palette.textPrimary
            )
        }
    }
}

@Composable
private fun AboutSubScreen(
    palette: MinabPalette,
    appVersion: String,
    updateMsg: String,
    updateInfo: UpdateResult?,
    tr: (String) -> String,
    onCheckUpdates: () -> Unit,
    onOpenReleaseUrl: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Minab Transcribe v$appVersion", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = palette.textPrimary)
        Text(tr("subtitle"), color = palette.textMuted)
        Button(onClick = onCheckUpdates, shape = RoundedCornerShape(12.dp)) { Text(tr("btn_check_update")) }
        if (updateMsg.isNotBlank()) Text(updateMsg, color = palette.textPrimary)
        updateInfo?.takeIf { it.hasUpdate }?.let { info ->
            OutlinedButton(onClick = { onOpenReleaseUrl(info.releaseUrl) }) {
                Text("Download v${info.latestVersion}")
            }
        }
        Text("Engine: dkaraush/tinyasr · License: GPL-3.0-or-later", fontSize = 12.sp, color = palette.textMuted)
    }
}

@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, modifier = Modifier.weight(1f), fontSize = 14.sp)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
