package pl.vizcraft.glowjob

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** GlowJob brand palette (from the logo: deep purple night, neon pink, gold, violet). */
object Glow {
    val Bg = Color(0xFF120424)          // app background
    val Deep = Color(0xFF0B0218)        // photo well, light picker
    val Panel = Color(0xFF1E0A36)       // cards, action bar
    val PanelHi = Color(0xFF2A1248)     // raised surfaces, menus
    val CardSel = Color(0xFF3A0F4E)     // selected card fill
    val Line = Color(0xFF3A1F5C)        // dividers
    val Border = Color(0xFF5A2F86)      // outlines
    val Pink = Color(0xFFFF2EA6)
    val PinkSoft = Color(0xFFFF5EC4)
    val Gold = Color(0xFFFFD15C)
    val Purple = Color(0xFF8F2BFF)
    val Violet = Color(0xFFB94DFF)
    val Text = Color(0xFFF6EEFF)
    val Muted = Color(0xFFB9A3D6)
    val Dim = Color(0xFF5E4A78)
    val Ok = Color(0xFF6CFFC0)
    val Warn = Gold
    val Err = Color(0xFFFF5470)

    /** The logo's neon sweep: violet -> pink -> gold. */
    val Neon = Brush.horizontalGradient(listOf(Purple, Pink, Gold))

    val scheme = darkColorScheme(
        primary = Pink, onPrimary = Color.White,
        primaryContainer = CardSel, onPrimaryContainer = Text,
        secondary = Gold, onSecondary = Color.Black,
        secondaryContainer = Color(0xFF4A1458), onSecondaryContainer = Color.White,
        tertiary = Violet,
        background = Bg, onBackground = Text,
        surface = Panel, onSurface = Text,
        surfaceVariant = PanelHi, onSurfaceVariant = Muted,
        surfaceContainer = PanelHi, surfaceContainerHigh = PanelHi, surfaceContainerHighest = Color(0xFF341758),
        surfaceContainerLow = Panel, surfaceContainerLowest = Deep,
        outline = Border, outlineVariant = Line,
        error = Err,
    )
}

@Composable
fun GlowTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Glow.scheme, content = content)

/** "Glow" gold + "Job" pink, each with a soft neon halo. */
@Composable
fun Wordmark(modifier: Modifier = Modifier) {
    Text(buildAnnotatedString {
        pushStyle(SpanStyle(color = Glow.Gold, shadow = Shadow(Glow.Gold.copy(alpha = 0.7f), blurRadius = 18f))); append("Glow"); pop()
        pushStyle(SpanStyle(color = Glow.PinkSoft, shadow = Shadow(Glow.Pink.copy(alpha = 0.8f), blurRadius = 18f))); append("Job"); pop()
    }, fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = modifier)
}

/** Primary action: neon gradient pill with a pink glow. */
@Composable
fun NeonButton(text: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(modifier
        .alpha(if (enabled) 1f else 0.35f)
        .shadow(if (enabled) 14.dp else 0.dp, shape, ambientColor = Glow.Pink, spotColor = Glow.Pink)
        .clip(shape).background(Glow.Neon)
        .clickable(enabled = enabled, onClick = onClick)
        .padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        Text(text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp,
            style = MaterialTheme.typography.labelLarge.copy(shadow = Shadow(Color(0x66000000), blurRadius = 6f)))
    }
}
