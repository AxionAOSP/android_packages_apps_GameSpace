/*
 * Copyright (C) 2025-2026 AxionOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.android.axion.gamespace.gamebar

import android.view.HapticFeedbackConstants
import kotlin.math.abs
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.SceneTransitionLayout
import com.android.compose.animation.scene.SwipeDetector
import com.android.compose.animation.scene.rememberMutableSceneTransitionLayoutState
import com.android.axion.gamespace.R

private const val PILL_WIDTH_DP = 36
private const val PILL_BUTTON_SIZE_DP = 40
private const val NOTCH_WIDTH_DP = 14
private const val NOTCH_HEIGHT_DP = 36
private const val NOTCH_CHEVRON_SIZE_DP = 10
private const val NOTCH_TOUCH_WIDTH_DP = 32
private const val NOTCH_TOUCH_HEIGHT_DP = 56
private const val FPS_TOUCH_SIZE_DP = 36
private const val SWIPE_OPEN_THRESHOLD_DP = 20
private const val HOLD_DRAG_TIMEOUT_MS = 280L

private enum class EdgeGestureOutcome {
    TAPPED,
    SWIPED,
    MOVING,
    CANCELLED,
}

@Composable
fun GameBarView(
    showFps: Boolean,
    fpsText: String,
    isLocked: Boolean,
    isIdle: Boolean,
    idleAlpha: Float,
    dockedOnLeft: Boolean,
    mapperEnabled: Boolean,
    onTouchActivity: () -> Unit = {},
    onShowPanel: () -> Unit,
    onToggleLock: () -> Unit,
    onMapControls: () -> Unit,
    pillExpanded: Boolean,
    barTopPx: Int,
    onToggleFps: () -> Unit,
    onExpanded: () -> Unit,
    onCollapsed: () -> Unit,
    collapseRequestKey: Int,
    onDragStart: () -> Unit,
    onDragMove: () -> Unit,
    onDragEnd: () -> Unit,
) {
    val state = rememberMutableSceneTransitionLayoutState(
        initialScene = GameBarScenes.Pill,
        transitions = GameBarTransitions,
    )
    val scope = rememberCoroutineScope()
    val noSwipe = remember {
        object : SwipeDetector {
            override fun detectSwipe(change: PointerInputChange) = false
        }
    }

    val effectiveIdle = isIdle && !pillExpanded
    val animatedPillAlpha by animateFloatAsState(
        targetValue = if (effectiveIdle) idleAlpha else 1f,
        animationSpec = tween(
            durationMillis = if (effectiveIdle) 550 else 140,
            easing = FastOutSlowInEasing,
        ),
        label = "pillAlpha",
    )

    LaunchedEffect(collapseRequestKey) {
        if (collapseRequestKey > 0) {
            state.setTargetScene(GameBarScenes.Pill, scope)
            onCollapsed()
        }
    }

    val hostView = LocalView.current
    var isHoldingDrag by remember { mutableStateOf(false) }
    val dragScale by animateFloatAsState(
        targetValue = if (isHoldingDrag) 1.14f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "dragScale",
    )

    val onTapAction = {
        state.setTargetScene(GameBarScenes.VerticalPill, scope)
        onExpanded()
    }

    val edgeGestureModifier = Modifier
        .pointerInput(dockedOnLeft, onShowPanel, onTouchActivity) {
            val swipeThresholdPx = SWIPE_OPEN_THRESHOLD_DP.dp.toPx()
            val touchSlop = viewConfiguration.touchSlop

            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                onTouchActivity()
                val downPos = down.position
                var latestPos = downPos

                val preHold = withTimeoutOrNull(HOLD_DRAG_TIMEOUT_MS) {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                            ?: return@withTimeoutOrNull EdgeGestureOutcome.CANCELLED
                        if (!change.pressed) {
                            change.consume()
                            return@withTimeoutOrNull EdgeGestureOutcome.TAPPED
                        }
                        latestPos = change.position
                        val dx = latestPos.x - downPos.x
                        val dy = latestPos.y - downPos.y
                        val inwardDx = if (dockedOnLeft) dx else -dx
                        if (inwardDx >= swipeThresholdPx && abs(dx) > abs(dy)) {
                            change.consume()
                            return@withTimeoutOrNull EdgeGestureOutcome.SWIPED
                        }
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            return@withTimeoutOrNull EdgeGestureOutcome.MOVING
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    EdgeGestureOutcome.CANCELLED
                }

                when (preHold) {
                    EdgeGestureOutcome.TAPPED -> {
                        onTapAction()
                    }
                    EdgeGestureOutcome.SWIPED -> {
                        hostView.performHapticFeedback(HapticFeedbackConstants.GESTURE_START)
                        onShowPanel()
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    }
                    EdgeGestureOutcome.MOVING -> {
                        var opened = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            val dx = change.position.x - downPos.x
                            val dy = change.position.y - downPos.y
                            val inwardDx = if (dockedOnLeft) dx else -dx
                            change.consume()
                            if (!opened && inwardDx >= swipeThresholdPx && abs(dx) > abs(dy)) {
                                opened = true
                                hostView.performHapticFeedback(HapticFeedbackConstants.GESTURE_START)
                                onShowPanel()
                            }
                        }
                        if (!opened) {
                            onTouchActivity()
                        }
                    }
                    EdgeGestureOutcome.CANCELLED -> onTouchActivity()
                    null -> {
                        isHoldingDrag = true
                        hostView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        onDragStart()
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                change.consume()
                                onDragMove()
                            }
                        } finally {
                            isHoldingDrag = false
                            onDragEnd()
                        }
                    }
                }
            }
        }

    val density = LocalDensity.current
    val barTopDp = with(density) { barTopPx.toDp() }

    val sceneContent = @Composable {
        SceneTransitionLayout(
            state = state,
            swipeDetector = noSwipe,
        ) {
            scene(GameBarScenes.Pill) {
                PillTab(
                    dockedOnLeft = dockedOnLeft,
                    showFps = showFps,
                    fpsText = fpsText,
                    idleAlpha = if (isHoldingDrag) 1f else animatedPillAlpha,
                    dragScale = dragScale,
                    gestureModifier = edgeGestureModifier,
                    modifier = Modifier.element(GameBarElements.PillContent),
                )
            }
            scene(GameBarScenes.VerticalPill) {
                VerticalPill(
                    isLocked = isLocked,
                    mapperEnabled = mapperEnabled,
                    dockedOnLeft = dockedOnLeft,
                    showFps = showFps,
                    onToggleFps = onToggleFps,
                    onShowPanel = onShowPanel,
                    onToggleLock = onToggleLock,
                    onMapControls = onMapControls,
                    modifier = Modifier.element(GameBarElements.VerticalPillContent),
                )
            }
        }
    }

    if (pillExpanded) {
        val dismissAlignment = if (dockedOnLeft) Alignment.TopStart else Alignment.TopEnd
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        state.setTargetScene(GameBarScenes.Pill, scope)
                        onCollapsed()
                    },
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = barTopDp),
                contentAlignment = dismissAlignment,
            ) {
                sceneContent()
            }
        }
    } else {
        sceneContent()
    }
}

private const val FPS_CIRCLE_SIZE_DP = 28

@Composable
private fun PillTab(
    dockedOnLeft: Boolean,
    showFps: Boolean,
    fpsText: String,
    idleAlpha: Float,
    dragScale: Float,
    gestureModifier: Modifier,
    modifier: Modifier = Modifier,
) {
    if (showFps) {
        Box(
            modifier = modifier
                .size(FPS_TOUCH_SIZE_DP.dp)
                .then(gestureModifier),
            contentAlignment = if (dockedOnLeft) Alignment.CenterStart else Alignment.CenterEnd,
        ) {
            Box(
                modifier = Modifier
                    .size(FPS_CIRCLE_SIZE_DP.dp)
                    .graphicsLayer {
                        scaleX = dragScale
                        scaleY = dragScale
                    }
                    .alpha(idleAlpha)
                    .border(0.5.dp, Color.White.copy(alpha = 0.4f), CircleShape)
                    .clip(CircleShape)
                    .background(Color(0xCC1A1A1A)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = fpsText,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    } else {
        val notchShape = if (dockedOnLeft) {
            RoundedCornerShape(topEndPercent = 100, bottomEndPercent = 100)
        } else {
            RoundedCornerShape(topStartPercent = 100, bottomStartPercent = 100)
        }
        Box(
            modifier = modifier
                .width(NOTCH_TOUCH_WIDTH_DP.dp)
                .height(NOTCH_TOUCH_HEIGHT_DP.dp)
                .then(gestureModifier),
            contentAlignment = if (dockedOnLeft) Alignment.CenterStart else Alignment.CenterEnd,
        ) {
            Box(
                modifier = Modifier
                    .width(NOTCH_WIDTH_DP.dp)
                    .height(NOTCH_HEIGHT_DP.dp)
                    .graphicsLayer {
                        scaleX = dragScale
                        scaleY = dragScale
                    }
                    .alpha(idleAlpha)
                    .border(0.5.dp, Color.White.copy(alpha = 0.35f), notchShape)
                    .clip(notchShape)
                    .background(Color(0xCC1A1A1A)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(
                        if (dockedOnLeft) R.drawable.ic_arrow_left
                        else R.drawable.ic_arrow_right
                    ),
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(NOTCH_CHEVRON_SIZE_DP.dp),
                )
            }
        }
    }
}

@Composable
private fun VerticalPill(
    isLocked: Boolean,
    mapperEnabled: Boolean,
    dockedOnLeft: Boolean,
    showFps: Boolean,
    onToggleFps: () -> Unit,
    onShowPanel: () -> Unit,
    onToggleLock: () -> Unit,
    onMapControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillShape = RoundedCornerShape((PILL_WIDTH_DP / 2).dp)
    Column(
        modifier = modifier
            .padding(
                start = if (dockedOnLeft) 12.dp else 0.dp,
                end = if (dockedOnLeft) 0.dp else 12.dp,
            )
            .width(PILL_WIDTH_DP.dp)
            .background(color = Color(0xCC1A1A1A), shape = pillShape)
            .clip(pillShape),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        IconButton(
            onClick = onToggleFps,
            modifier = Modifier.size(PILL_BUTTON_SIZE_DP.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_fps),
                contentDescription = null,
                tint = if (showFps) MaterialTheme.colorScheme.primary else Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
        IconButton(
            onClick = onShowPanel,
            modifier = Modifier.size(PILL_BUTTON_SIZE_DP.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.materialsymbols_ic_dashboard_rounded_filled),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
        IconButton(
            onClick = onToggleLock,
            modifier = Modifier.size(PILL_BUTTON_SIZE_DP.dp),
        ) {
            Icon(
                painter = painterResource(
                    if (isLocked) R.drawable.materialsymbols_ic_lock_rounded_filled
                    else R.drawable.materialsymbols_ic_lock_open_rounded_filled
                ),
                contentDescription = null,
                tint = if (isLocked) MaterialTheme.colorScheme.primary else Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
        if (mapperEnabled) {
            IconButton(
                onClick = onMapControls,
                modifier = Modifier.size(PILL_BUTTON_SIZE_DP.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.materialsymbols_ic_sports_esports_rounded_filled),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
