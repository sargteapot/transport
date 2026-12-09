package nz.co.fordwalls.transportercam.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

// Falcon Blue shared with FW Sales Tracker and FW Fuel.
private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF80BAFF), onPrimary = Color(0xFF10263D),
    primaryContainer = Color(0xFF20374E), onPrimaryContainer = Color(0xFFCFE4FF),
    secondary = Color(0xFFD3B67D), onSecondary = Color(0xFF30250E),
    secondaryContainer = Color(0xFF23364B), onSecondaryContainer = Color(0xFFD5E5F5),
    tertiary = Color(0xFFD3B67D), onTertiary = Color(0xFF30250E),
    tertiaryContainer = Color(0xFF3B3324), onTertiaryContainer = Color(0xFFF0D293),
    background = Color(0xFF101923), onBackground = Color(0xFFF3F5F8),
    surface = Color(0xFF172431), onSurface = Color(0xFFF3F5F8),
    surfaceVariant = Color(0xFF23364B), onSurfaceVariant = Color(0xFFA9B8C9),
    surfaceTint = Color(0xFF80BAFF),
    surfaceContainerLowest = Color(0xFF101923),
    surfaceContainerLow = Color(0xFF172431),
    surfaceContainer = Color(0xFF1B2B3B),
    surfaceContainerHigh = Color(0xFF20374E),
    surfaceContainerHighest = Color(0xFF263D54),
    surfaceDim = Color(0xFF101923), surfaceBright = Color(0xFF263D54),
    outline = Color(0xFF8295A8), outlineVariant = Color(0xFF324253),
    inverseSurface = Color(0xFFF3F5F8), inverseOnSurface = Color(0xFF172431),
    inversePrimary = Color(0xFF1557A6),
    error = Color(0xFFFFB9BA), onError = Color(0xFF541D24),
    errorContainer = Color(0xFF40262C), onErrorContainer = Color(0xFFFFD0CE)
)

// Daylight counterpart for outdoor work.
private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF1557A6), onPrimary = Color.White,
    primaryContainer = Color(0xFFDCEAFF), onPrimaryContainer = Color(0xFF16385F),
    secondary = Color(0xFF755A20), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E9F3), onSecondaryContainer = Color(0xFF23364B),
    tertiary = Color(0xFF755A20), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF4E5C3), onTertiaryContainer = Color(0xFF513D13),
    background = Color(0xFFF0F4F8), onBackground = Color(0xFF101923),
    surface = Color.White, onSurface = Color(0xFF172431),
    surfaceVariant = Color(0xFFE0E9F3), onSurfaceVariant = Color(0xFF45586A),
    surfaceTint = Color(0xFF1557A6),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F9FC),
    surfaceContainer = Color(0xFFEAF0F6),
    surfaceContainerHigh = Color(0xFFE0E9F3),
    surfaceContainerHighest = Color(0xFFD5E1ED),
    surfaceDim = Color(0xFFD5E1ED), surfaceBright = Color.White,
    outline = Color(0xFF64788B), outlineVariant = Color(0xFFC3D0DE),
    inverseSurface = Color(0xFF172431), inverseOnSurface = Color(0xFFF3F5F8),
    inversePrimary = Color(0xFF80BAFF),
    error = Color(0xFF9C303D), onError = Color.White,
    errorContainer = Color(0xFFFFDAD9), onErrorContainer = Color(0xFF541D24)
)

private val DriverShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(9.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(20.dp)
)

@Composable
fun TransporterCamTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Disable dynamic color to enforce branding
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }
    
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = DriverShapes,
        content = content
    )
}
