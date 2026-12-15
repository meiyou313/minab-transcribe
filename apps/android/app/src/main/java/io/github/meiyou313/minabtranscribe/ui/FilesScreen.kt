package io.github.meiyou313.minabtranscribe.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.meiyou313.minabtranscribe.R

@Composable
fun FilesScreen(
    palette: MinabPalette,
    qualityBeam: Int,
    langsInput: String,
    isTranscribing: Boolean,
    fileMetaText: String,
    fileEditorText: String,
    fontSize: Int,
    tr: (String) -> String,
    onSelectQuality: (Int) -> Unit,
    onChangeLangs: (String) -> Unit,
    onPickFile: () -> Unit,
    onAutoLid: () -> Unit,
    onCancelTranscribe: () -> Unit,
    onEditText: (String) -> Unit,
    onCopy: () -> Unit,
    onShareTxt: () -> Unit,
    onShareSrt: () -> Unit,
    onShareVtt: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = tr("nav_file"),
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        // Controls Card
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surface,
            border = BorderStroke(1.dp, palette.border)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(1 to "Fast", 2 to "Balanced", 4 to "Accurate", 8 to "Ultra").forEach { (b, lbl) ->
                        FilterChip(
                            selected = qualityBeam == b,
                            onClick = { onSelectQuality(b) },
                            label = { Text(lbl, fontSize = 12.sp) }
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = langsInput,
                        onValueChange = onChangeLangs,
                        label = { Text("Langs") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(onClick = onAutoLid) {
                        Icon(painterResource(R.drawable.ic_sparkles), contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("TinyLID")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onPickFile,
                        enabled = !isTranscribing,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(painterResource(R.drawable.ic_file), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(tr("nav_file"))
                    }
                    if (isTranscribing) {
                        FilledTonalButton(
                            onClick = onCancelTranscribe,
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = palette.orbRed.copy(alpha = 0.16f))
                        ) {
                            Text(tr("btn_cancel"), color = palette.orbRed)
                        }
                    }
                }
                if (isTranscribing) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (fileMetaText.isNotBlank()) {
                    Text(fileMetaText, fontSize = 12.sp, color = palette.textMuted)
                }
            }
        }

        // Transcript Output Card
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surface,
            border = BorderStroke(1.dp, palette.border)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = fileEditorText,
                    onValueChange = onEditText,
                    placeholder = { Text(tr("drop_hint")) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = fontSize.sp),
                    minLines = 7,
                    maxLines = 14,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(onClick = onCopy) { Text(tr("btn_copy")) }
                    OutlinedButton(onClick = onShareTxt) { Text("TXT") }
                    OutlinedButton(onClick = onShareSrt) { Text("SRT") }
                    OutlinedButton(onClick = onShareVtt) { Text("VTT") }
                }
            }
        }
    }
}
