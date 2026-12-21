package com.maxos.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.maxos.app.R

/** Space Grotesk's x-height, as a share of the font size. */
private const val X_HEIGHT = 0.486f

/** "max" with the ember dot. The only wordmark: never in caps, never with "OS". */
@Composable
fun Wordmark(modifier: Modifier = Modifier, size: TextUnit = 22.sp) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        // The trailing space keeps room for the dot.
        "max ",
        modifier
            .clearAndSetSemantics { contentDescription = "Max" }
            .drawWithContent {
                drawContent()
                val l = layout ?: return@drawWithContent
                val em = size.toPx()
                val r = em * X_HEIGHT * 0.18f / 2
                drawCircle(MaxColors.ember, r, Offset(l.getHorizontalPosition(3, true) + em * 0.08f + r, l.firstBaseline - em * X_HEIGHT + r))
            },
        style = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.SemiBold, fontSize = size, letterSpacing = (-0.02).em, color = MaxColors.text),
        maxLines = 1,
        softWrap = false,
        onTextLayout = { layout = it }
    )
}

/** The Ember Orb on its dark tile, as on the home screen icon. */
@Composable
fun EmberMark(size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape), contentAlignment = Alignment.Center) {
        // Launchers show the middle 72 of the icon's 108 units.
        val full = Modifier.requiredSize(size * 1.5f)
        Image(painterResource(R.drawable.ic_launcher_background), null, full)
        Image(painterResource(R.drawable.ic_launcher_foreground), null, full)
    }
}

/** Mark and wordmark side by side. Only for the About screen. */
@Composable
fun Lockup(modifier: Modifier = Modifier) {
    val mark = 96.dp
    val orb = mark * (42f / 72f)
    Row(modifier, Arrangement.spacedBy(orb * 0.5f), Alignment.CenterVertically) {
        EmberMark(mark)
        Wordmark(size = 44.sp)
    }
}

/** The orb alone, lit as in the mark. */
fun DrawScope.emberOrb(center: Offset, radius: Float) {
    val u = radius / 21f // the mark's orb has radius 21
    drawCircle(
        Brush.radialGradient(
            0f to androidx.compose.ui.graphics.Color(0xFFFFF1DD),
            0.22f to MaxColors.amber,
            0.55f to MaxColors.ember,
            0.8f to MaxColors.rose,
            0.94f to MaxColors.violet,
            1f to androidx.compose.ui.graphics.Color(0xFF3A1A55),
            center = center + Offset(-6f * u, -7f * u),
            radius = 30f * u
        ),
        radius,
        center
    )
    val spot = center + Offset(-7f * u, -8.5f * u)
    drawCircle(
        Brush.radialGradient(0f to MaxColors.text.copy(alpha = 0.75f), 1f to MaxColors.text.copy(alpha = 0f), center = spot, radius = 7f * u),
        7f * u,
        spot
    )
}

/** Amber, ember, magenta and violet around a circle, for thin rings. */
fun ringBrush(center: Offset) = Brush.sweepGradient(
    0f to MaxColors.magenta,
    0.25f to MaxColors.violet,
    0.5f to MaxColors.amber,
    0.75f to MaxColors.ember,
    1f to MaxColors.magenta,
    center = center
)
