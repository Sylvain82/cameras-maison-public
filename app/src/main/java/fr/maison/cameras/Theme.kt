package fr.maison.cameras

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

val LiveGreen = Color(0xFF3DDC84)
val WaitAmber = Color(0xFFFFB74D)
val ErrorRed = Color(0xFFFF6B6B)
val Scrim = Color(0xA6000000)

private val Colors = darkColorScheme(
    primary = Color(0xFFA78BFA),          // violet lumineux
    onPrimary = Color(0xFF1E1240),
    primaryContainer = Color(0xFF4C2F9E),
    onPrimaryContainer = Color(0xFFEDE6FF),
    secondary = Color(0xFF22D3EE),        // cyan
    onSecondary = Color(0xFF002A33),
    secondaryContainer = Color(0xFF3B2A7A),
    onSecondaryContainer = Color(0xFFEDE6FF),
    tertiary = Color(0xFFF472B6),         // rose
    // Fond transparent : le dégradé est dessiné une fois sous toute l'application.
    background = Color.Transparent,
    onBackground = Color(0xFFF1EEFF),
    surface = Color(0xFF151231),
    onSurface = Color(0xFFF1EEFF),
    surfaceVariant = Color(0x33FFFFFF),   // cartes « verre dépoli »
    onSurfaceVariant = Color(0xFFC4BEE6),
    surfaceContainer = Color(0xFF1C1840),
    surfaceContainerHigh = Color(0xFF241F4E),
    surfaceContainerHighest = Color(0xFF2C2660),
    outline = Color(0xFF5B5590),
    outlineVariant = Color(0x33FFFFFF),
)

/** Fond de l'application : nuit bleu-violet. */
val AppBackground = Brush.verticalGradient(
    listOf(Color(0xFF0E1030), Color(0xFF1A1145), Color(0xFF2A0F45)),
)

/** Dégradés des raccourcis et cartes. */
val GradLights = Brush.linearGradient(listOf(Color(0xFFFFC145), Color(0xFFFF7A45)))
val GradClimate = Brush.linearGradient(listOf(Color(0xFF22D3EE), Color(0xFF3B82F6)))
val GradTv = Brush.linearGradient(listOf(Color(0xFF34D399), Color(0xFF0EA5E9)))
val GradGate = Brush.linearGradient(listOf(Color(0xFFF472B6), Color(0xFF8B5CF6)))
val GradHeat = Brush.linearGradient(listOf(Color(0xFFFF8A4C), Color(0xFFE0457B)))
val GradCool = Brush.linearGradient(listOf(Color(0xFF38BDF8), Color(0xFF6366F1)))
val GradAuto = Brush.linearGradient(listOf(Color(0xFF8B5CF6), Color(0xFF22D3EE)))
val GradDry = Brush.linearGradient(listOf(Color(0xFF2DD4BF), Color(0xFF0EA5E9)))
val GradOff = Brush.linearGradient(listOf(Color(0x26FFFFFF), Color(0x14FFFFFF)))

@Composable
fun CamerasTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}

enum class TileState { Connecting, Live, Error }

/** Pastille posée sur une vignette : point d'état (vert qui pulse en direct), nom, détail. */
@Composable
fun TileBadge(label: String, state: TileState, modifier: Modifier = Modifier, detail: String? = null) {
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "alpha",
    )
    val dot = when (state) {
        TileState.Live -> LiveGreen
        TileState.Connecting -> WaitAmber
        TileState.Error -> ErrorRed
    }
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(Scrim)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(8.dp)
                .alpha(if (state == TileState.Live) pulse else 1f)
                .clip(CircleShape)
                .background(dot),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            label,
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (detail != null) {
            Text(
                "  $detail",
                color = Color.White.copy(alpha = 0.65f),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}

/** Message centré sur une vignette (erreur, reconnexion…). */
@Composable
fun TileMessage(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        color = Color.White,
        style = MaterialTheme.typography.bodySmall,
        modifier = modifier
            .padding(16.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Scrim)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}
