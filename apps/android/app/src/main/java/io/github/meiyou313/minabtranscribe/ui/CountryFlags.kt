package io.github.meiyou313.minabtranscribe.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun CountryFlagBadge(
    code: String,
    width: Dp = 26.dp,
    height: Dp = 18.dp,
    modifier: Modifier = Modifier
) {
    val cc = code.uppercase()
    val shape = RoundedCornerShape(4.dp)
    Canvas(
        modifier = modifier
            .size(width, height)
            .clip(shape)
            .border(0.75.dp, Color(0x3894A3B8), shape)
    ) {
        drawFlag(cc)
    }
}

@Composable
fun ModelFlagRow(
    codes: List<String>,
    palette: MinabPalette,
    modifier: Modifier = Modifier
) {
    val list = codes.ifEmpty { listOf("US") }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        list.take(2).forEach { cc ->
            CountryFlagBadge(code = cc, width = 22.dp, height = 15.dp)
        }
        if (list.size > 2) {
            Text(
                "+${list.size - 2}",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textMuted
            )
        }
    }
}

private fun DrawScope.h3(c1: Color, c2: Color, c3: Color) {
    val h = size.height / 3f
    drawRect(c1, Offset.Zero, Size(size.width, h + 1f))
    drawRect(c2, Offset(0f, h), Size(size.width, h + 1f))
    drawRect(c3, Offset(0f, h * 2f), Size(size.width, h + 1f))
}

private fun DrawScope.v3(c1: Color, c2: Color, c3: Color) {
    val w = size.width / 3f
    drawRect(c1, Offset.Zero, Size(w + 1f, size.height))
    drawRect(c2, Offset(w, 0f), Size(w + 1f, size.height))
    drawRect(c3, Offset(w * 2f, 0f), Size(w + 1f, size.height))
}

private fun DrawScope.h2(c1: Color, c2: Color) {
    val h = size.height / 2f
    drawRect(c1, Offset.Zero, Size(size.width, h + 1f))
    drawRect(c2, Offset(0f, h), Size(size.width, h + 1f))
}

private fun DrawScope.nordic(bg: Color, cross: Color) {
    drawRect(bg)
    val t = size.height * 0.2f
    drawRect(cross, Offset(size.width * 0.28f, 0f), Size(t, size.height))
    drawRect(cross, Offset(0f, (size.height - t) / 2f), Size(size.width, t))
}

private fun DrawScope.drawFlag(cc: String) {
    val w = size.width
    val h = size.height
    when (cc) {
        "IR" -> {
            h3(Color(0xFF239F40), Color.White, Color(0xFFDA0000))
            drawCircle(Color(0xFFDA0000), radius = h * 0.11f, center = Offset(w / 2f, h / 2f))
        }
        "US" -> {
            drawRect(Color.White)
            val sh = h / 7f
            for (i in 0..6 step 2) drawRect(Color(0xFFB22234), Offset(0f, i * sh), Size(w, sh + 0.5f))
            drawRect(Color(0xFF3C3B6E), Offset.Zero, Size(w * 0.45f, h * 0.54f))
        }
        "GB" -> {
            drawRect(Color(0xFF012169))
            drawLine(Color.White, Offset.Zero, Offset(w, h), strokeWidth = h * 0.18f)
            drawLine(Color.White, Offset(w, 0f), Offset(0f, h), strokeWidth = h * 0.18f)
            drawLine(Color(0xFFC8102E), Offset.Zero, Offset(w, h), strokeWidth = h * 0.08f)
            drawLine(Color(0xFFC8102E), Offset(w, 0f), Offset(0f, h), strokeWidth = h * 0.08f)
            drawRect(Color.White, Offset(w * 0.4f, 0f), Size(w * 0.2f, h))
            drawRect(Color.White, Offset(0f, h * 0.36f), Size(w, h * 0.28f))
            drawRect(Color(0xFFC8102E), Offset(w * 0.44f, 0f), Size(w * 0.12f, h))
            drawRect(Color(0xFFC8102E), Offset(0f, h * 0.42f), Size(w, h * 0.16f))
        }
        "SA" -> {
            drawRect(Color(0xFF006C35))
            drawRect(Color.White, Offset(w * 0.2f, h * 0.38f), Size(w * 0.6f, h * 0.11f))
            drawRect(Color.White, Offset(w * 0.24f, h * 0.58f), Size(w * 0.52f, h * 0.08f))
        }
        "TR" -> {
            drawRect(Color(0xFFE30A17))
            drawCircle(Color.White, radius = h * 0.22f, center = Offset(w * 0.42f, h * 0.5f))
            drawCircle(Color(0xFFE30A17), radius = h * 0.17f, center = Offset(w * 0.46f, h * 0.5f))
            drawCircle(Color.White, radius = h * 0.07f, center = Offset(w * 0.66f, h * 0.5f))
        }
        "AZ" -> {
            h3(Color(0xFF00B5E2), Color(0xFFEF3340), Color(0xFF509E2F))
            drawCircle(Color.White, radius = h * 0.13f, center = Offset(w * 0.49f, h * 0.5f))
            drawCircle(Color(0xFFEF3340), radius = h * 0.09f, center = Offset(w * 0.52f, h * 0.5f))
        }
        "IQ" -> {
            h3(Color(0xFFCE1126), Color.White, Color.Black)
            drawCircle(Color(0xFF007A3D), radius = h * 0.1f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "FR" -> v3(Color(0xFF0055A4), Color.White, Color(0xFFEF4135))
        "DE" -> h3(Color.Black, Color(0xFFDD0000), Color(0xFFFFCE00))
        "ES" -> {
            drawRect(Color(0xFFAA151B), Offset.Zero, Size(w, h * 0.25f))
            drawRect(Color(0xFFF1BF00), Offset(0f, h * 0.25f), Size(w, h * 0.5f))
            drawRect(Color(0xFFAA151B), Offset(0f, h * 0.75f), Size(w, h * 0.25f))
            drawCircle(Color(0xFFAA151B), radius = h * 0.11f, center = Offset(w * 0.32f, h * 0.5f))
        }
        "IT" -> v3(Color(0xFF009246), Color.White, Color(0xFFCE2B37))
        "PT" -> {
            drawRect(Color(0xFF006600), Offset.Zero, Size(w * 0.4f, h))
            drawRect(Color(0xFFFF0000), Offset(w * 0.4f, 0f), Size(w * 0.6f, h))
            drawCircle(Color(0xFFFFCC00), radius = h * 0.16f, center = Offset(w * 0.4f, h * 0.5f))
        }
        "RU" -> h3(Color.White, Color(0xFF0039A6), Color(0xFFD52B1E))
        "UA" -> h2(Color(0xFF0057B7), Color(0xFFFFD700))
        "IN" -> {
            h3(Color(0xFFFF9933), Color.White, Color(0xFF138808))
            drawCircle(Color(0xFF000080), radius = h * 0.11f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "PK" -> {
            drawRect(Color.White, Offset.Zero, Size(w * 0.26f, h))
            drawRect(Color(0xFF01411C), Offset(w * 0.26f, 0f), Size(w * 0.74f, h))
            drawCircle(Color.White, radius = h * 0.19f, center = Offset(w * 0.62f, h * 0.5f))
            drawCircle(Color(0xFF01411C), radius = h * 0.15f, center = Offset(w * 0.66f, h * 0.46f))
        }
        "CN" -> {
            drawRect(Color(0xFFDE2910))
            drawCircle(Color(0xFFFFDE00), radius = h * 0.13f, center = Offset(w * 0.24f, h * 0.3f))
        }
        "HK" -> {
            drawRect(Color(0xFFDE2910))
            drawCircle(Color.White, radius = h * 0.18f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "JP" -> {
            drawRect(Color.White)
            drawCircle(Color(0xFFBC002D), radius = h * 0.27f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "KR" -> {
            drawRect(Color.White)
            drawCircle(Color(0xFFCD2E3A), radius = h * 0.21f, center = Offset(w * 0.5f, h * 0.45f))
            drawCircle(Color(0xFF0047A0), radius = h * 0.21f, center = Offset(w * 0.5f, h * 0.56f))
        }
        "ID" -> h2(Color(0xFFFF0000), Color.White)
        "MY" -> {
            drawRect(Color.White)
            val sh = h / 7f
            for (i in 0..6 step 2) drawRect(Color(0xFFCC0001), Offset(0f, i * sh), Size(w, sh + 0.5f))
            drawRect(Color(0xFF010066), Offset.Zero, Size(w * 0.46f, h * 0.55f))
            drawCircle(Color(0xFFFFCC00), radius = h * 0.14f, center = Offset(w * 0.22f, h * 0.28f))
        }
        "VN" -> {
            drawRect(Color(0xFFDA251D))
            drawCircle(Color(0xFFFFCD00), radius = h * 0.19f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "TH" -> {
            drawRect(Color(0xFFA51931))
            drawRect(Color(0xFFF4F5F8), Offset(0f, h * 0.17f), Size(w, h * 0.66f))
            drawRect(Color(0xFF2D2A4A), Offset(0f, h * 0.34f), Size(w, h * 0.32f))
        }
        "LA" -> {
            drawRect(Color(0xFFCE1126))
            drawRect(Color(0xFF002868), Offset(0f, h * 0.25f), Size(w, h * 0.5f))
            drawCircle(Color.White, radius = h * 0.17f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "MM" -> {
            h3(Color(0xFFFECB00), Color(0xFF34B233), Color(0xFFEA2839))
            drawCircle(Color.White, radius = h * 0.15f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "KH" -> {
            drawRect(Color(0xFF032EA1))
            drawRect(Color(0xFFE00025), Offset(0f, h * 0.25f), Size(w, h * 0.5f))
            drawRect(Color.White, Offset(w * 0.34f, h * 0.38f), Size(w * 0.32f, h * 0.24f))
        }
        "BD" -> {
            drawRect(Color(0xFF006A4E))
            drawCircle(Color(0xFFF42A41), radius = h * 0.25f, center = Offset(w * 0.45f, h * 0.5f))
        }
        "LK" -> {
            drawRect(Color(0xFFFFBE29))
            drawRect(Color(0xFF00534E), Offset(w * 0.08f, h * 0.14f), Size(w * 0.16f, h * 0.72f))
            drawRect(Color(0xFFEB7400), Offset(w * 0.24f, h * 0.14f), Size(w * 0.16f, h * 0.72f))
            drawRect(Color(0xFF8D153A), Offset(w * 0.45f, h * 0.14f), Size(w * 0.47f, h * 0.72f))
        }
        "NL" -> h3(Color(0xFFAE1C28), Color.White, Color(0xFF21468B))
        "SE" -> nordic(Color(0xFF006AA7), Color(0xFFFECC00))
        "NO" -> {
            nordic(Color(0xFFBA0C2F), Color.White)
            nordic(Color.Transparent, Color(0xFF00205B))
        }
        "DK" -> nordic(Color(0xFFC60C30), Color.White)
        "IS" -> {
            nordic(Color(0xFF02529C), Color.White)
            nordic(Color.Transparent, Color(0xFFDC1E35))
        }
        "ZA" -> {
            h2(Color(0xFFE03C31), Color(0xFF001489))
            val tri = Path().apply { moveTo(0f, 0f); lineTo(w * 0.46f, h * 0.5f); lineTo(0f, h); close() }
            drawPath(tri, Color(0xFF007749))
        }
        "PL" -> h2(Color.White, Color(0xFFDC143C))
        "CZ" -> {
            h2(Color.White, Color(0xFFD7141A))
            val tri = Path().apply { moveTo(0f, 0f); lineTo(w * 0.46f, h * 0.5f); lineTo(0f, h); close() }
            drawPath(tri, Color(0xFF11457E))
        }
        "SK" -> h3(Color.White, Color(0xFF0B4EA2), Color(0xFFEE1C25))
        "BG" -> h3(Color.White, Color(0xFF00966E), Color(0xFFD62612))
        "RS" -> h3(Color(0xFFC6363C), Color(0xFF0C4076), Color.White)
        "HR" -> h3(Color(0xFFFF0000), Color.White, Color(0xFF171796))
        "BA" -> {
            drawRect(Color(0xFF002395))
            val tri = Path().apply { moveTo(w * 0.25f, 0f); lineTo(w * 0.75f, 0f); lineTo(w * 0.75f, h); close() }
            drawPath(tri, Color(0xFFFECB00))
        }
        "SI" -> h3(Color.White, Color(0xFF005DA4), Color(0xFFED1C24))
        "MK" -> {
            drawRect(Color(0xFFD20000))
            drawCircle(Color(0xFFFFE600), radius = h * 0.18f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "HU" -> h3(Color(0xFFCD2A3E), Color.White, Color(0xFF436F4D))
        "FI" -> nordic(Color.White, Color(0xFF003580))
        "EE" -> h3(Color(0xFF0072CE), Color.Black, Color.White)
        "RO" -> v3(Color(0xFF002B7F), Color(0xFFFCD116), Color(0xFFCE1126))
        "AL" -> {
            drawRect(Color(0xFFE41E20))
            drawCircle(Color.Black, radius = h * 0.18f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "GR" -> {
            drawRect(Color(0xFF0D5EAF))
            val sh = h / 9f
            for (i in 1..7 step 2) drawRect(Color.White, Offset(0f, i * sh), Size(w, sh))
            drawRect(Color(0xFF0D5EAF), Offset.Zero, Size(w * 0.4f, h * 0.56f))
            drawRect(Color.White, Offset(w * 0.16f, 0f), Size(w * 0.08f, h * 0.56f))
            drawRect(Color.White, Offset(0f, h * 0.22f), Size(w * 0.4f, h * 0.12f))
        }
        "IL" -> {
            drawRect(Color.White)
            drawRect(Color(0xFF0038B8), Offset(0f, h * 0.12f), Size(w, h * 0.14f))
            drawRect(Color(0xFF0038B8), Offset(0f, h * 0.74f), Size(w, h * 0.14f))
            drawCircle(Color(0xFF0038B8), radius = h * 0.14f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "GE" -> {
            drawRect(Color.White)
            drawRect(Color(0xFFFF0000), Offset(w * 0.42f, 0f), Size(w * 0.16f, h))
            drawRect(Color(0xFFFF0000), Offset(0f, h * 0.39f), Size(w, h * 0.22f))
        }
        "AM" -> h3(Color(0xFFD90012), Color(0xFF0033A0), Color(0xFFF2A800))
        "KZ" -> {
            drawRect(Color(0xFF00AFCA))
            drawCircle(Color(0xFFFEC50C), radius = h * 0.17f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "KG" -> {
            drawRect(Color(0xFFE8112D))
            drawCircle(Color(0xFFFFEF00), radius = h * 0.19f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "UZ" -> h3(Color(0xFF0099B5), Color.White, Color(0xFF1EB53A))
        "TJ" -> {
            h3(Color(0xFFCC0000), Color.White, Color(0xFF006600))
            drawCircle(Color(0xFFF8C300), radius = h * 0.09f, center = Offset(w * 0.5f, h * 0.5f))
        }
        "TM" -> {
            drawRect(Color(0xFF00843D))
            drawRect(Color(0xFFA61C30), Offset(w * 0.12f, 0f), Size(w * 0.15f, h))
        }
        "MN" -> v3(Color(0xFFDA2032), Color(0xFF0066B3), Color(0xFFDA2032))
        "BY" -> h2(Color(0xFFC8313E), Color(0xFF4AA657))
        "LT" -> h3(Color(0xFFFDB913), Color(0xFF006A44), Color(0xFFC1272D))
        "LV" -> {
            drawRect(Color(0xFF9E3039))
            drawRect(Color.White, Offset(0f, h * 0.38f), Size(w, h * 0.24f))
        }
        "ET" -> {
            h3(Color(0xFF078930), Color(0xFFFCDD09), Color(0xFFDA121A))
            drawCircle(Color(0xFF0F47AF), radius = h * 0.16f, center = Offset(w * 0.5f, h * 0.5f))
        }
        else -> h2(Color(0xFF475569), Color(0xFF94A3B8))
    }
}
