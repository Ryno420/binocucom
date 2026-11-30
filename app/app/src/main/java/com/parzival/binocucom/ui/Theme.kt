package com.parzival.binocucom.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.parzival.binocucom.BinocucomApp
import com.parzival.binocucom.R
import com.parzival.binocucom.sound.FeedbackPlayer

object RynoColors {
    val SpaceBlack = Color(0xFF02070C)
    val DeepNavy = Color(0xFF081426)
    val ElevatedNavy = Color(0xFF0C1D36)
    val FloatingNavy = Color(0xEB0A1A34)
    val NeonGreen = Color(0xFF1EFF3C)
    val OnNeonGreen = Color(0xFF021208)
    val CosmicTeal = Color(0xFF34B69C)
    val TonalEmerald = Color(0xFF0B3D32)
    val StarlightWhite = Color(0xFFE8FBF4)
    val NebulaMist = Color(0xFFA6C8C2)
    val HairlineTeal = Color(0x2934B69C)
    val ErrorRed = Color(0xFFFF5A6E)
    val ErrorContainer = Color(0xFF3B121D)
}

val OnlineDotColor = RynoColors.NeonGreen

val LocalFeedback = staticCompositionLocalOf<FeedbackPlayer?> { null }

val RynoDarkColorScheme = darkColorScheme(
    primary = RynoColors.NeonGreen,
    onPrimary = RynoColors.OnNeonGreen,
    primaryContainer = RynoColors.TonalEmerald,
    onPrimaryContainer = RynoColors.StarlightWhite,
    secondary = RynoColors.CosmicTeal,
    onSecondary = RynoColors.OnNeonGreen,
    secondaryContainer = RynoColors.ElevatedNavy,
    onSecondaryContainer = RynoColors.StarlightWhite,
    background = RynoColors.SpaceBlack,
    onBackground = RynoColors.StarlightWhite,
    surface = RynoColors.DeepNavy,
    onSurface = RynoColors.StarlightWhite,
    surfaceVariant = RynoColors.ElevatedNavy,
    onSurfaceVariant = RynoColors.NebulaMist,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = RynoColors.DeepNavy,
    surfaceContainerLow = RynoColors.DeepNavy,
    surfaceContainer = RynoColors.DeepNavy,
    surfaceContainerHigh = RynoColors.ElevatedNavy,
    surfaceContainerHighest = RynoColors.ElevatedNavy,
    outline = RynoColors.HairlineTeal,
    outlineVariant = RynoColors.HairlineTeal,
    error = RynoColors.ErrorRed,
    onError = Color.White,
    errorContainer = RynoColors.ErrorContainer,
    onErrorContainer = Color(0xFFFFD9DE),
)

private val RynoTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
)

private val RynoShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
)

@Composable
fun BinocucomTheme(content: @Composable () -> Unit) {
    val feedback = (LocalContext.current.applicationContext as? BinocucomApp)?.feedback
    CompositionLocalProvider(
        LocalFeedback provides feedback,
        LocalContentColor provides RynoColors.StarlightWhite,
    ) {
        MaterialTheme(
            colorScheme = RynoDarkColorScheme,
            typography = RynoTypography,
            shapes = RynoShapes,
            content = content,
        )
    }
}

@Composable
fun NebulaBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(RynoColors.SpaceBlack),
    ) {
        Image(
            painter = painterResource(R.drawable.bg_nebula),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        CompositionLocalProvider(LocalContentColor provides RynoColors.StarlightWhite) {
            content()
        }
    }
}
