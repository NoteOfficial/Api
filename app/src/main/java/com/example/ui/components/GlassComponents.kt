package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.data.model.FluxErrorCode
import com.example.ui.theme.AmberHold
import com.example.ui.theme.AmberHoldDim
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.CrimsonAlertDim
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.FrostHairline
import com.example.ui.theme.LocalFluxVisualPrefs
import com.example.ui.theme.MintSignal
import com.example.ui.theme.MintSignalDim
import com.example.ui.theme.NeonIris
import com.example.ui.theme.NeonIrisDim
import com.example.ui.theme.SlateGlass
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

/**
 * Slate Glass surface with optional 60fps Signature RGB rim glow (off by default & disabled under Reduced Motion).
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    accentGlow: Boolean = false,
    padding: Dp = 16.dp,
    containerColor: Color = SlateGlass.copy(alpha = 0.92f),
    content: @Composable ColumnScope.() -> Unit
) {
    val visualPrefs = LocalFluxVisualPrefs.current
    val useAnimatedRim = accentGlow && visualPrefs.signatureRgbGlass

    val borderModifier = if (useAnimatedRim) {
        val transition = rememberInfiniteTransition(label = "rgb_glass_rim")
        val shift by transition.animateFloat(
            initialValue = 0f,
            targetValue = 900f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 4800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "rgb_shift"
        )
        val brush = Brush.linearGradient(
            colors = listOf(
                ElectricCyan.copy(alpha = 0.65f),
                NeonIris.copy(alpha = 0.55f),
                MintSignal.copy(alpha = 0.45f),
                ElectricCyan.copy(alpha = 0.65f)
            ),
            start = Offset(shift - 450f, 0f),
            end = Offset(shift + 450f, 360f)
        )
        Modifier.border(width = 1.2.dp, brush = brush, shape = shape)
    } else {
        Modifier.border(width = 1.dp, color = FrostHairline, shape = shape)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(containerColor, shape)
            .then(borderModifier)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(padding),
            content = content
        )
    }
}

enum class PillTone { CYAN, IRIS, MINT, AMBER, CRIMSON, NEUTRAL }

@Composable
fun StatusPill(
    text: String,
    tone: PillTone,
    modifier: Modifier = Modifier
) {
    val (bg, fg, border) = when (tone) {
        PillTone.CYAN -> Triple(ElectricCyanDim, ElectricCyan, ElectricCyan.copy(alpha = 0.35f))
        PillTone.IRIS -> Triple(NeonIrisDim, NeonIris, NeonIris.copy(alpha = 0.35f))
        PillTone.MINT -> Triple(MintSignalDim, MintSignal, MintSignal.copy(alpha = 0.35f))
        PillTone.AMBER -> Triple(AmberHoldDim, AmberHold, AmberHold.copy(alpha = 0.35f))
        PillTone.CRIMSON -> Triple(CrimsonAlertDim, CrimsonAlert, CrimsonAlert.copy(alpha = 0.35f))
        PillTone.NEUTRAL -> Triple(Color(0x14FFFFFF), TextSecondary, FrostHairline)
    }

    Surface(
        modifier = modifier,
        color = bg,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, border)
    ) {
        Text(
            text = text,
            color = fg,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun FluxErrorCard(
    code: FluxErrorCode,
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null
) {
    GlassCard(
        modifier = modifier,
        containerColor = CrimsonAlertDim.copy(alpha = 0.22f)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = code.title,
                tint = CrimsonAlert,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                StatusPill(text = code.name, tone = PillTone.CRIMSON)
                Spacer(modifier = Modifier.size(6.dp))
                Text(
                    text = code.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
            }
        }
        Spacer(modifier = Modifier.size(8.dp))
        Text(
            text = message.ifBlank { code.guidance },
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary
        )
        if (code.retryable && onRetry != null) {
            Spacer(modifier = Modifier.size(12.dp))
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CrimsonAlert.copy(alpha = 0.22f),
                    contentColor = TextPrimary
                ),
                border = BorderStroke(1.dp, CrimsonAlert.copy(alpha = 0.5f)),
                modifier = Modifier.testTag("error_retry_button")
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Retry")
            }
        }
    }
}
