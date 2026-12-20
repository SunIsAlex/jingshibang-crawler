package com.jingshibang.crawler.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jingshibang.crawler.ui.theme.DuoPalette

enum class DuoButtonStyle(
    val face: Color,
    val lip: Color,
    val border: Color,
    val content: Color,
) {
    GREEN(DuoPalette.Green, DuoPalette.GreenDark, DuoPalette.Green, DuoPalette.White),
    BLUE(DuoPalette.Blue, DuoPalette.BlueDark, DuoPalette.Blue, DuoPalette.White),
    RED(DuoPalette.Red, DuoPalette.RedDark, DuoPalette.Red, DuoPalette.White),
    ORANGE(DuoPalette.Orange, DuoPalette.OrangeDark, DuoPalette.Orange, DuoPalette.White),
    WHITE(DuoPalette.White, DuoPalette.Gray200, DuoPalette.Gray200, DuoPalette.Gray500),
    BLUE_SOFT(DuoPalette.BlueLight, DuoPalette.BlueDark, DuoPalette.Blue, DuoPalette.BlueDark),
}

/**
 * Signature Duolingo 3D tactile button with chunky bottom lip that depresses when pressed.
 */
@Composable
fun DuoButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: DuoButtonStyle = DuoButtonStyle.GREEN,
    enabled: Boolean = true,
    lipDepth: Dp = 4.dp,
    cornerRadius: Dp = 15.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val effectiveDepth = if (enabled) lipDepth else 0.dp
    val pressOffset by animateDpAsState(
        targetValue = if (pressed && enabled) effectiveDepth else 0.dp,
        animationSpec = tween(durationMillis = 70),
        label = "duoBtnPress",
    )

    val faceColor = if (enabled) style.face else DuoPalette.Gray200
    val lipColor = if (enabled) style.lip else DuoPalette.Gray200
    val borderColor = if (enabled) style.border else DuoPalette.Gray200
    val textColor = if (enabled) style.content else DuoPalette.Gray300
    val shape = RoundedCornerShape(cornerRadius)

    Box(
        modifier = modifier
            .padding(bottom = effectiveDepth)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
    ) {
        // Bottom 3D lip shadow
        if (effectiveDepth > 0.dp) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .offset(y = effectiveDepth)
                    .clip(shape)
                    .background(lipColor),
            )
        }
        // Main button face
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset(y = pressOffset)
                .clip(shape)
                .background(faceColor)
                .then(
                    if (style == DuoButtonStyle.WHITE || style == DuoButtonStyle.BLUE_SOFT) {
                        Modifier.border(2.dp, borderColor, shape)
                    } else {
                        Modifier
                    },
                )
                .padding(contentPadding),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalContentColor provides textColor) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    content = content,
                )
            }
        }
    }
}

/**
 * Compact wrap-content Duo 3D button (for chips/cards where full width is not desired).
 */
@Composable
fun DuoCompactButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: DuoButtonStyle = DuoButtonStyle.GREEN,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val lipDepth = if (enabled) 3.dp else 0.dp
    val pressOffset by animateDpAsState(
        targetValue = if (pressed && enabled) lipDepth else 0.dp,
        animationSpec = tween(durationMillis = 70),
        label = "duoCompactPress",
    )
    val shape = RoundedCornerShape(13.dp)
    val faceColor = if (enabled) style.face else DuoPalette.Gray200
    val lipColor = if (enabled) style.lip else DuoPalette.Gray200
    val contentColor = if (enabled) style.content else DuoPalette.Gray300

    Box(
        modifier = modifier
            .padding(bottom = lipDepth)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
    ) {
        if (lipDepth > 0.dp) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .offset(y = lipDepth)
                    .clip(shape)
                    .background(lipColor),
            )
        }
        Box(
            modifier = Modifier
                .offset(y = pressOffset)
                .clip(shape)
                .background(faceColor)
                .then(
                    if (style == DuoButtonStyle.WHITE || style == DuoButtonStyle.BLUE_SOFT) {
                        Modifier.border(2.dp, style.border, shape)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 14.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                color = contentColor,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * Authentic Duolingo crisp bordered card with optional 3D bottom lip.
 */
@Composable
fun DuoCard(
    modifier: Modifier = Modifier,
    containerColor: Color = DuoPalette.White,
    borderColor: Color = DuoPalette.Gray200,
    lipColor: Color = borderColor,
    lipDepth: Dp = 3.dp,
    cornerRadius: Dp = 18.dp,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(modifier = modifier.padding(bottom = lipDepth)) {
        if (lipDepth > 0.dp) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .offset(y = lipDepth)
                    .clip(shape)
                    .background(lipColor),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(containerColor)
                .border(2.dp, borderColor, shape)
                .padding(contentPadding),
            content = content,
        )
    }
}

/**
 * Glossy Duolingo rounded pill progress bar with animated fill and top specular shine.
 */
@Composable
fun DuoProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Dp = 14.dp,
    fillColor: Color = DuoPalette.Green,
    trackColor: Color = DuoPalette.Gray200,
) {
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "duoProgress",
    )
    val pillShape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .height(height)
            .clip(pillShape)
            .background(trackColor),
    ) {
        if (animated > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animated.coerceAtLeast(0.06f))
                    .fillMaxHeight()
                    .clip(pillShape)
                    .background(fillColor),
            ) {
                // Authentic .progress-shine highlight
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = (height * 0.22f))
                        .height((height * 0.25f).coerceAtLeast(2.5.dp))
                        .clip(pillShape)
                        .background(Color.White.copy(alpha = 0.42f)),
                )
            }
        }
    }
}

/**
 * Authentic Duolingo .tab-chip category / filter pill.
 */
@Composable
fun DuoChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    activeBg: Color = DuoPalette.BlueLight,
    activeBorder: Color = DuoPalette.Blue,
    activeText: Color = DuoPalette.BlueDark,
    badgeCount: Int? = null,
) {
    val shape = RoundedCornerShape(999.dp)
    Surface(
        onClick = onClick,
        shape = shape,
        color = if (selected) activeBg else DuoPalette.Gray100,
        border = BorderStroke(
            width = 1.5.dp,
            color = if (selected) activeBorder.copy(alpha = 0.7f) else Color.Transparent,
        ),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                color = if (selected) activeText else DuoPalette.Gray400,
                maxLines = 1,
            )
            if (badgeCount != null && badgeCount > 0) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (selected) activeBorder else DuoPalette.Gray200)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = badgeCount.toString(),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (selected) DuoPalette.White else DuoPalette.Gray400,
                    )
                }
            }
        }
    }
}

private data class ChoiceTileColors(
    val bg: Color,
    val border: Color,
    val lip: Color,
    val badgeBg: Color,
    val badgeBorder: Color,
    val badgeText: Color,
)

/**
 * Authentic Duolingo .word-tile.choice-tile option card with key badge + 3D bottom lip.
 */
@Composable
fun DuoChoiceTile(
    label: String,
    selected: Boolean,
    eliminated: Boolean,
    isSubmitted: Boolean,
    isCorrectOption: Boolean,
    onClick: () -> Unit,
    onToggleEliminate: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val lipDepth = 3.dp
    val pressOffset by animateDpAsState(
        targetValue = if (pressed && !isSubmitted) lipDepth else 0.dp,
        animationSpec = tween(durationMillis = 70),
        label = "choicePress",
    )

    val colors = when {
        isSubmitted && isCorrectOption -> ChoiceTileColors(
            DuoPalette.GreenLight, DuoPalette.Green, DuoPalette.GreenDark,
            DuoPalette.Green, DuoPalette.GreenDark, DuoPalette.White,
        )
        isSubmitted && selected && !isCorrectOption -> ChoiceTileColors(
            DuoPalette.RedLight, DuoPalette.Red, DuoPalette.RedDark,
            DuoPalette.Red, DuoPalette.RedDark, DuoPalette.White,
        )
        selected -> ChoiceTileColors(
            DuoPalette.BlueLight, DuoPalette.Blue, DuoPalette.BlueDark,
            DuoPalette.Blue, DuoPalette.BlueDark, DuoPalette.White,
        )
        else -> ChoiceTileColors(
            DuoPalette.White, DuoPalette.Gray200, DuoPalette.Gray200,
            DuoPalette.Gray100, DuoPalette.Gray200, DuoPalette.Gray400,
        )
    }
    val bg = colors.bg
    val border = colors.border
    val lip = colors.lip
    val badgeBg = colors.badgeBg
    val badgeBorder = colors.badgeBorder
    val badgeText = colors.badgeText

    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = lipDepth)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = !isSubmitted,
                onClick = onClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .offset(y = lipDepth)
                .clip(shape)
                .background(lip),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset(y = pressOffset)
                .clip(shape)
                .background(bg)
                .border(2.dp, border, shape)
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Square key badge A / B / C / D
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(badgeBg)
                    .border(1.5.dp, badgeBorder, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = badgeText,
                )
            }
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
            if (onToggleEliminate != null && !isSubmitted) {
                Text(
                    text = if (eliminated) "恢复" else "排除",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoPalette.Gray400,
                    textDecoration = if (eliminated) TextDecoration.Underline else TextDecoration.None,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onToggleEliminate() }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
    }
}

enum class DuoOwlMood {
    IDLE,
    HAPPY,
    SAD,
    THINKING,
}

/**
 * Expressive animated Duolingo-inspired green owl mascot drawn crisply in native Compose Canvas.
 */
@Composable
fun DuoOwlMascot(
    mood: DuoOwlMood = DuoOwlMood.IDLE,
    modifier: Modifier = Modifier.size(64.dp),
) {
    val transition = rememberInfiniteTransition(label = "owlAnim")
    val bob by transition.animateFloat(
        initialValue = 0f,
        targetValue = when (mood) {
            DuoOwlMood.HAPPY -> -7f
            DuoOwlMood.IDLE -> -3f
            DuoOwlMood.THINKING -> -2f
            DuoOwlMood.SAD -> 2f
        },
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (mood == DuoOwlMood.HAPPY) 340 else 1100,
                easing = FastOutSlowInEasing,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "owlBob",
    )

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val yOff = bob * (h / 64f)

        val bodyColor = DuoPalette.Green
        val bodyDark = DuoPalette.GreenDark
        val bellyColor = Color(0xFF89E219)
        val beakColor = DuoPalette.Orange
        val footColor = DuoPalette.OrangeDark

        // Shadow under feet
        drawOval(
            color = DuoPalette.Gray200,
            topLeft = Offset(w * 0.22f, h * 0.88f),
            size = Size(w * 0.56f, h * 0.10f),
        )

        // Feet
        drawOval(footColor, Offset(w * 0.28f, h * 0.80f + yOff * 0.3f), Size(w * 0.16f, h * 0.10f))
        drawOval(footColor, Offset(w * 0.56f, h * 0.80f + yOff * 0.3f), Size(w * 0.16f, h * 0.10f))

        // Wings
        val wingLift = if (mood == DuoOwlMood.HAPPY) -h * 0.08f else 0f
        drawOval(
            color = bodyDark,
            topLeft = Offset(w * 0.06f, h * 0.42f + yOff + wingLift),
            size = Size(w * 0.22f, h * 0.32f),
        )
        drawOval(
            color = bodyDark,
            topLeft = Offset(w * 0.72f, h * 0.42f + yOff + wingLift),
            size = Size(w * 0.22f, h * 0.32f),
        )

        // Main rounded owl body
        drawRoundRect(
            color = bodyColor,
            topLeft = Offset(w * 0.14f, h * 0.16f + yOff),
            size = Size(w * 0.72f, h * 0.68f),
            cornerRadius = CornerRadius(w * 0.34f, w * 0.34f),
        )

        // Ear tufts
        val leftEar = Path().apply {
            moveTo(w * 0.18f, h * 0.26f + yOff)
            lineTo(w * 0.22f, h * 0.09f + yOff)
            lineTo(w * 0.36f, h * 0.20f + yOff)
            close()
        }
        val rightEar = Path().apply {
            moveTo(w * 0.82f, h * 0.26f + yOff)
            lineTo(w * 0.78f, h * 0.09f + yOff)
            lineTo(w * 0.64f, h * 0.20f + yOff)
            close()
        }
        drawPath(leftEar, bodyColor)
        drawPath(rightEar, bodyColor)

        // Belly patch
        drawOval(
            color = bellyColor,
            topLeft = Offset(w * 0.28f, h * 0.54f + yOff),
            size = Size(w * 0.44f, h * 0.26f),
        )

        // Eye mask circles
        val eyeY = h * 0.39f + yOff
        val eyeR = w * 0.155f
        drawCircle(bellyColor, radius = eyeR * 1.15f, center = Offset(w * 0.35f, eyeY))
        drawCircle(bellyColor, radius = eyeR * 1.15f, center = Offset(w * 0.65f, eyeY))
        drawCircle(Color.White, radius = eyeR, center = Offset(w * 0.35f, eyeY))
        drawCircle(Color.White, radius = eyeR, center = Offset(w * 0.65f, eyeY))

        // Pupils / expression
        when (mood) {
            DuoOwlMood.HAPPY -> {
                // Happy ^ ^ eyes
                val stroke = Stroke(width = w * 0.055f, cap = StrokeCap.Round)
                val lArc = Path().apply {
                    moveTo(w * 0.27f, eyeY + h * 0.02f)
                    quadraticTo(w * 0.35f, eyeY - h * 0.09f, w * 0.43f, eyeY + h * 0.02f)
                }
                val rArc = Path().apply {
                    moveTo(w * 0.57f, eyeY + h * 0.02f)
                    quadraticTo(w * 0.65f, eyeY - h * 0.09f, w * 0.73f, eyeY + h * 0.02f)
                }
                drawPath(lArc, DuoPalette.Gray500, style = stroke)
                drawPath(rArc, DuoPalette.Gray500, style = stroke)
                // Little yellow sparkles
                drawCircle(DuoPalette.Yellow, radius = w * 0.045f, center = Offset(w * 0.10f, h * 0.14f + yOff))
                drawCircle(DuoPalette.Yellow, radius = w * 0.035f, center = Offset(w * 0.90f, h * 0.18f + yOff))
            }
            DuoOwlMood.SAD -> {
                drawCircle(DuoPalette.Gray500, radius = eyeR * 0.52f, center = Offset(w * 0.36f, eyeY + h * 0.02f))
                drawCircle(DuoPalette.Gray500, radius = eyeR * 0.52f, center = Offset(w * 0.64f, eyeY + h * 0.02f))
                drawCircle(Color.White, radius = eyeR * 0.18f, center = Offset(w * 0.38f, eyeY))
                drawCircle(Color.White, radius = eyeR * 0.18f, center = Offset(w * 0.66f, eyeY))
                // Worried brows
                drawLine(bodyDark, Offset(w * 0.24f, eyeY - eyeR * 0.8f), Offset(w * 0.42f, eyeY - eyeR * 1.15f), strokeWidth = w * 0.045f, cap = StrokeCap.Round)
                drawLine(bodyDark, Offset(w * 0.76f, eyeY - eyeR * 0.8f), Offset(w * 0.58f, eyeY - eyeR * 1.15f), strokeWidth = w * 0.045f, cap = StrokeCap.Round)
            }
            DuoOwlMood.THINKING -> {
                drawCircle(DuoPalette.Gray500, radius = eyeR * 0.52f, center = Offset(w * 0.38f, eyeY - h * 0.03f))
                drawCircle(DuoPalette.Gray500, radius = eyeR * 0.52f, center = Offset(w * 0.68f, eyeY - h * 0.03f))
                drawCircle(Color.White, radius = eyeR * 0.18f, center = Offset(w * 0.40f, eyeY - h * 0.05f))
                drawCircle(Color.White, radius = eyeR * 0.18f, center = Offset(w * 0.70f, eyeY - h * 0.05f))
            }
            DuoOwlMood.IDLE -> {
                drawCircle(DuoPalette.Gray500, radius = eyeR * 0.55f, center = Offset(w * 0.36f, eyeY))
                drawCircle(DuoPalette.Gray500, radius = eyeR * 0.55f, center = Offset(w * 0.64f, eyeY))
                drawCircle(Color.White, radius = eyeR * 0.20f, center = Offset(w * 0.385f, eyeY - h * 0.03f))
                drawCircle(Color.White, radius = eyeR * 0.20f, center = Offset(w * 0.665f, eyeY - h * 0.03f))
            }
        }

        // Golden diamond beak
        val beak = Path().apply {
            moveTo(w * 0.50f, h * 0.45f + yOff)
            lineTo(w * 0.58f, h * 0.53f + yOff)
            lineTo(w * 0.50f, h * 0.60f + yOff)
            lineTo(w * 0.42f, h * 0.53f + yOff)
            close()
        }
        drawPath(beak, beakColor)
    }
}

/**
 * Duolingo Mascot + Speech Bubble row (.duo-character-section).
 */
@Composable
fun DuoMascotBanner(
    headline: String,
    subtitle: String? = null,
    mood: DuoOwlMood = DuoOwlMood.IDLE,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DuoOwlMascot(mood = mood, modifier = Modifier.size(62.dp))
        // Speech bubble with left pointer
        Box(modifier = Modifier.weight(1f)) {
            DuoCard(
                containerColor = DuoPalette.White,
                borderColor = DuoPalette.Gray200,
                lipColor = DuoPalette.Gray200,
                lipDepth = 3.dp,
                cornerRadius = 16.dp,
                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = headline,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DuoPalette.Gray500,
                            lineHeight = 20.sp,
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = subtitle,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = DuoPalette.Gray400,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                    if (trailing != null) trailing()
                }
            }
        }
    }
}

/**
 * Duolingo Stat Card (.p-stat-card / .stat-box).
 */
@Composable
fun DuoStatBox(
    value: String,
    label: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(DuoPalette.Gray100)
            .border(1.5.dp, DuoPalette.Gray200, RoundedCornerShape(14.dp))
            .padding(horizontal = 8.dp, vertical = 11.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            fontSize = 18.sp,
            fontWeight = FontWeight.ExtraBold,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = DuoPalette.Gray400,
            maxLines = 1,
        )
    }
}
