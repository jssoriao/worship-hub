package dev.jssoriao.worshiphub.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.jssoriao.worshiphub.R

/** The brand serif (Cormorant Bold, SIL OFL; see THIRD_PARTY_NOTICES.md). Used only for the wordmark. */
private val BrandFont = FontFamily(Font(R.font.cormorant_bold, FontWeight.Bold))

/** "Worship Hub" in the brand serif, the only place that font is used. */
@Composable
fun Wordmark(modifier: Modifier = Modifier, name: String = "Worship Hub", size: TextUnit = 36.sp) {
    Text(name, modifier, style = TextStyle(fontFamily = BrandFont, fontWeight = FontWeight.Bold, fontSize = size, letterSpacing = 0.025.em), maxLines = 1)
}

/** The mark above the wordmark, centred: the sign-in screen and the church picker's header. */
@Composable
fun BrandLockup(modifier: Modifier = Modifier, markHeight: Dp = 88.dp, size: TextUnit = 36.sp) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LogoMark(height = markHeight)
        Wordmark(size = size)
    }
}
