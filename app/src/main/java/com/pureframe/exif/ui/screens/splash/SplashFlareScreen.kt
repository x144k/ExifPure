package com.pureframe.exif.ui.screens.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pureframe.exif.R
import com.pureframe.exif.ui.theme.TealDark
import com.pureframe.exif.ui.theme.TealLight
import com.pureframe.exif.ui.theme.TealPrimary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Card entrance timing in milliseconds; the cards start one after another.
private const val CARD_MOVE_MS = 1200
private const val CARD_FADE_IN_MS = 800
private const val CARD_TILT_MS = 1400
private const val CARD_STAGGER_MS = 250L

// How long the finished splash stays up, and how long it takes to fade away.
private const val HOLD_MS = 2500L
private const val FADE_OUT_MS = 600

// Shorter screens (landscape phones) stack a smaller card pile above the title.
private val FULL_LAYOUT_MIN_HEIGHT = 550.dp
private val CARD_PILE_SIZE = 260.dp

@Composable
fun SplashFlareScreen(
    onFinished: () -> Unit
) {

    val card1Scale = remember { Animatable(0.3f) }
    val card1Alpha = remember { Animatable(0f) }
    val card1Rotate = remember { Animatable(-45f) }
    val card1OffsetX = remember { Animatable(-180f) }
    val card1OffsetY = remember { Animatable(60f) }

    val card2Scale = remember { Animatable(0.3f) }
    val card2Alpha = remember { Animatable(0f) }
    val card2Rotate = remember { Animatable(35f) }
    val card2OffsetX = remember { Animatable(120f) }
    val card2OffsetY = remember { Animatable(-150f) }

    val card3Scale = remember { Animatable(0.3f) }
    val card3Alpha = remember { Animatable(0f) }
    val card3Rotate = remember { Animatable(-25f) }
    val card3OffsetX = remember { Animatable(150f) }
    val card3OffsetY = remember { Animatable(120f) }

    val float1 = remember { Animatable(0f) }
    val float2 = remember { Animatable(0f) }
    val float3 = remember { Animatable(0f) }

    val textAlpha = remember { Animatable(0f) }
    val textOffset = remember { Animatable(50f) }
    val dividerScale = remember { Animatable(0f) }
    val taglineAlpha = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        enterCard(card1Scale, card1Alpha, card1Rotate, card1OffsetX, card1OffsetY, restingTilt = -8f)

        delay(CARD_STAGGER_MS)

        enterCard(card2Scale, card2Alpha, card2Rotate, card2OffsetX, card2OffsetY, restingTilt = 6f)

        delay(CARD_STAGGER_MS)

        enterCard(card3Scale, card3Alpha, card3Rotate, card3OffsetX, card3OffsetY, restingTilt = -4f)

        delay(CARD_TILT_MS.toLong())

        // Slightly different periods so the cards drift out of step.
        launch {
            float1.animateTo(
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(2000, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse
                )
            )
        }
        launch {
            delay(400)
            float2.animateTo(
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(2500, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse
                )
            )
        }
        launch {
            delay(800)
            float3.animateTo(
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(2200, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse
                )
            )
        }

        delay(400)
        launch {
            dividerScale.animateTo(1f, tween(600, easing = FastOutSlowInEasing))
        }
        delay(200)
        launch {
            textAlpha.animateTo(1f, tween(900))
            textOffset.animateTo(0f, tween(900, easing = FastOutSlowInEasing))
        }
        delay(400)
        launch {
            taglineAlpha.animateTo(1f, tween(700))
        }

        delay(HOLD_MS)

        launch {
            card1Alpha.animateTo(0f, tween(FADE_OUT_MS))
            card2Alpha.animateTo(0f, tween(FADE_OUT_MS))
            card3Alpha.animateTo(0f, tween(FADE_OUT_MS))
            textAlpha.animateTo(0f, tween(500))
            taglineAlpha.animateTo(0f, tween(500))
            dividerScale.animateTo(0f, tween(400))
        }

        delay(FADE_OUT_MS.toLong())
        onFinished()
    }

    // A tap skips the animation; the full sequence still plays if left alone.
    val skipInteraction = remember { MutableInteractionSource() }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = skipInteraction,
                indication = null,
                onClickLabel = stringResource(R.string.splash_skip),
                onClick = onFinished
            )
            .background(
                Brush.verticalGradient(
                    colors = listOf(TealDark, TealPrimary, TealLight)
                )
            )
    ) {
        if (maxHeight >= FULL_LAYOUT_MIN_HEIGHT) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier.size(CARD_PILE_SIZE),
                    contentAlignment = Alignment.Center
                ) {
                    PhotoCard(
                        modifier = Modifier
                            .offset(
                                x = card1OffsetX.value.dp,
                                y = (card1OffsetY.value - 8f + float1.value * 4f).dp
                            )
                            .rotate(card1Rotate.value)
                            .scale(card1Scale.value)
                            .alpha(card1Alpha.value),
                        color = Color(0xFFE8F5E9),
                        innerColor = Color(0xFF81C784),
                        shape = RoundedCornerShape(10.dp)
                    )

                    PhotoCard(
                        modifier = Modifier
                            .offset(
                                x = (card2OffsetX.value + 20f).dp,
                                y = (card2OffsetY.value - 12f + float2.value * 5f).dp
                            )
                            .rotate(card2Rotate.value)
                            .scale(card2Scale.value)
                            .alpha(card2Alpha.value),
                        color = Color(0xFFFFF3E0),
                        innerColor = Color(0xFFFFB74D),
                        shape = RoundedCornerShape(12.dp)
                    )

                    PhotoCard(
                        modifier = Modifier
                            .offset(
                                x = (card3OffsetX.value - 10f).dp,
                                y = (card3OffsetY.value + 10f + float3.value * 3f).dp
                            )
                            .rotate(card3Rotate.value)
                            .scale(card3Scale.value)
                            .alpha(card3Alpha.value),
                        color = Color(0xFFE3F2FD),
                        innerColor = Color(0xFF64B5F6),
                        shape = RoundedCornerShape(14.dp)
                    )
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 140.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = (40f * dividerScale.value).dp, height = 2.dp)
                            .background(Color.White.copy(alpha = 0.6f), RoundedCornerShape(1.dp))
                    )

                    Text(
                        text = stringResource(R.string.app_name),
                        color = Color.White,
                        fontSize = 36.sp,
                        fontWeight = FontWeight.Light,
                        letterSpacing = 3.sp,
                        modifier = Modifier
                            .alpha(textAlpha.value)
                            .offset(y = textOffset.value.dp)
                    )

                    Text(
                        text = stringResource(R.string.splash_tagline),
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                        letterSpacing = 2.sp,
                        modifier = Modifier
                            .alpha(taglineAlpha.value)
                            .offset(y = (textOffset.value * 0.5f).dp)
                    )
                }
            }
        } else {
            val boxSize = (maxHeight * 0.45f).coerceAtMost(CARD_PILE_SIZE).coerceAtLeast(140.dp)

            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(modifier = Modifier.weight(1f))

                Box(
                    modifier = Modifier.size(boxSize),
                    contentAlignment = Alignment.Center
                ) {
                    PhotoCard(
                        modifier = Modifier
                            .offset(
                                x = card1OffsetX.value.dp,
                                y = (card1OffsetY.value - 8f + float1.value * 4f).dp
                            )
                            .rotate(card1Rotate.value)
                            .scale(card1Scale.value)
                            .alpha(card1Alpha.value),
                        color = Color(0xFFE8F5E9),
                        innerColor = Color(0xFF81C784),
                        shape = RoundedCornerShape(10.dp)
                    )

                    PhotoCard(
                        modifier = Modifier
                            .offset(
                                x = (card2OffsetX.value + 20f).dp,
                                y = (card2OffsetY.value - 12f + float2.value * 5f).dp
                            )
                            .rotate(card2Rotate.value)
                            .scale(card2Scale.value)
                            .alpha(card2Alpha.value),
                        color = Color(0xFFFFF3E0),
                        innerColor = Color(0xFFFFB74D),
                        shape = RoundedCornerShape(12.dp)
                    )

                    PhotoCard(
                        modifier = Modifier
                            .offset(
                                x = (card3OffsetX.value - 10f).dp,
                                y = (card3OffsetY.value + 10f + float3.value * 3f).dp
                            )
                            .rotate(card3Rotate.value)
                            .scale(card3Scale.value)
                            .alpha(card3Alpha.value),
                        color = Color(0xFFE3F2FD),
                        innerColor = Color(0xFF64B5F6),
                        shape = RoundedCornerShape(14.dp)
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))

                Column(
                    modifier = Modifier.padding(bottom = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = (40f * dividerScale.value).dp, height = 2.dp)
                            .background(Color.White.copy(alpha = 0.6f), RoundedCornerShape(1.dp))
                    )

                    Text(
                        text = stringResource(R.string.app_name),
                        color = Color.White,
                        fontSize = 36.sp,
                        fontWeight = FontWeight.Light,
                        letterSpacing = 3.sp,
                        modifier = Modifier
                            .alpha(textAlpha.value)
                            .offset(y = textOffset.value.dp)
                    )

                    Text(
                        text = stringResource(R.string.splash_tagline),
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                        letterSpacing = 2.sp,
                        modifier = Modifier
                            .alpha(taglineAlpha.value)
                            .offset(y = (textOffset.value * 0.5f).dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PhotoCard(
    modifier: Modifier = Modifier,
    color: Color,
    innerColor: Color,
    shape: RoundedCornerShape
) {
    Box(
        modifier = modifier
            .size(150.dp, 110.dp)
            .shadow(12.dp, shape)
            .clip(shape)
            .background(color)
            .padding(8.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(8.dp))
                .background(innerColor)
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .size(90.dp, 45.dp)
                    .background(
                        Color.Black.copy(alpha = 0.12f),
                        RoundedCornerShape(topStart = 45.dp, topEnd = 45.dp)
                    )
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .size(14.dp)
                    .background(Color.White.copy(alpha = 0.5f), RoundedCornerShape(7.dp))
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp, 16.dp, 0.dp, 0.dp)
                    .size(24.dp, 8.dp)
                    .background(Color.White.copy(alpha = 0.3f), RoundedCornerShape(4.dp))
            )
        }
    }
}

/** Scales, fades and swings one card in from its start position to its resting tilt. */
private fun CoroutineScope.enterCard(
    scale: Animatable<Float, AnimationVector1D>,
    alpha: Animatable<Float, AnimationVector1D>,
    rotate: Animatable<Float, AnimationVector1D>,
    offsetX: Animatable<Float, AnimationVector1D>,
    offsetY: Animatable<Float, AnimationVector1D>,
    restingTilt: Float
) {
    launch { scale.animateTo(1f, tween(CARD_MOVE_MS, easing = FastOutSlowInEasing)) }
    launch { alpha.animateTo(1f, tween(CARD_FADE_IN_MS)) }
    launch { rotate.animateTo(restingTilt, tween(CARD_TILT_MS, easing = FastOutSlowInEasing)) }
    launch { offsetX.animateTo(0f, tween(CARD_MOVE_MS, easing = FastOutSlowInEasing)) }
    launch { offsetY.animateTo(0f, tween(CARD_MOVE_MS, easing = FastOutSlowInEasing)) }
}
