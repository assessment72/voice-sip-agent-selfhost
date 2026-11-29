package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Brand colours shared by the theme, the header banner and any custom drawing. */
internal object VoicxColors {
    val Violet = Color(0xFF6C4DE6)
    val VioletDeep = Color(0xFF4B32B8)
    val Rose = Color(0xFFE8478B)
    val Peach = Color(0xFFFF9F6B)
    val VioletSoft = Color(0xFFC9BCFF)
    val RoseSoft = Color(0xFFFF9CC4)
}

private val LightColors = lightColorScheme(
    primary = VoicxColors.Violet, onPrimary = Color.White,
    primaryContainer = Color(0xFFE9E2FF), onPrimaryContainer = Color(0xFF22106B),
    secondary = VoicxColors.Rose, onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFD9E8), onSecondaryContainer = Color(0xFF5A0F31),
    tertiary = Color(0xFFD9733A), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE3D1), onTertiaryContainer = Color(0xFF4A1E05),
    background = Color(0xFFFBF8FF), onBackground = Color(0xFF1D1A2B),
    surface = Color(0xFFFBF8FF), onSurface = Color(0xFF1D1A2B),
    surfaceVariant = Color(0xFFEDE8F7), onSurfaceVariant = Color(0xFF4A4660),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF6F2FD),
    surfaceContainer = Color(0xFFF1ECFA),
    surfaceContainerHigh = Color(0xFFEDE7F8),
    surfaceContainerHighest = Color.White,
    outline = Color(0xFF7C7794), outlineVariant = Color(0xFFD9D3EA),
    error = Color(0xFFD6336C), onError = Color.White,
)

private val DarkColors = darkColorScheme(
    primary = VoicxColors.VioletSoft, onPrimary = Color(0xFF2A1580),
    primaryContainer = Color(0xFF3F2A9B), onPrimaryContainer = Color(0xFFE9E2FF),
    secondary = VoicxColors.RoseSoft, onSecondary = Color(0xFF5A0F31),
    secondaryContainer = Color(0xFF7A2250), onSecondaryContainer = Color(0xFFFFD9E8),
    tertiary = Color(0xFFFFB78F), onTertiary = Color(0xFF4A1E05),
    tertiaryContainer = Color(0xFF6B3410), onTertiaryContainer = Color(0xFFFFE3D1),
    background = Color(0xFF14101F), onBackground = Color(0xFFE8E2F5),
    surface = Color(0xFF14101F), onSurface = Color(0xFFE8E2F5),
    surfaceVariant = Color(0xFF2B2640), onSurfaceVariant = Color(0xFFCBC4E0),
    surfaceContainerLowest = Color(0xFF0F0B19),
    surfaceContainerLow = Color(0xFF1A1528),
    surfaceContainer = Color(0xFF1F1A30),
    surfaceContainerHigh = Color(0xFF282239),
    surfaceContainerHighest = Color(0xFF2B2542),
    outline = Color(0xFF948DAD), outlineVariant = Color(0xFF3D3757),
    error = Color(0xFFFF8FB3), onError = Color(0xFF5A0F31),
)

private val VoicxShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private val Base = Typography()
private val VoicxTypography = Typography(
    headlineSmall = Base.headlineSmall.copy(fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 30.sp),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.Bold),
    titleMedium = Base.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = Base.bodyMedium.copy(lineHeight = 22.sp),
    bodySmall = Base.bodySmall.copy(lineHeight = 19.sp),
    labelLarge = Base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
)

@Composable
internal fun VoicxTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        shapes = VoicxShapes,
        typography = VoicxTypography,
        content = content,
    )
}

/** Gradient brand banner shown at the top of the main screen. */
@Composable
internal fun VoicxBanner(title: String, subtitle: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(Brush.linearGradient(listOf(VoicxColors.VioletDeep, VoicxColors.Violet, VoicxColors.Rose)))
            .padding(horizontal = 20.dp, vertical = 18.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = TextStyle(color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold))
            Text(subtitle, style = TextStyle(color = Color.White.copy(alpha = 0.88f), fontSize = 14.sp, lineHeight = 20.sp))
        }
    }
}
