/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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
@file:OptIn(androidx.compose.ui.ExperimentalTencentComposeUiApi::class)

package androidx.compose.ui.test.launcher

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BusinessFrameRateVote
import androidx.compose.ui.LocalBusinessFrameRateVoteController
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Manual/HDC target using standard CMP animation and scrolling without extra vote calls. */
@Composable
internal fun LtpoVotingTestContent() {
    val controller = LocalBusinessFrameRateVoteController.current
    val handle = remember { arrayOfNulls<BusinessFrameRateVote>(1) }
    DisposableEffect(controller) { onDispose { handle[0]?.release() } }
    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxWidth().height(34.dp).background(Color(0xFFEEEEEE)).pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        if (awaitPointerEvent().type == PointerEventType.Press) {
                            kLog.i("LTPO_TEST static press")
                        }
                    }
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            BasicText("静态触摸：不改变画面", style = TextStyle(fontSize = 13.sp))
        }
        LtpoAnimationArea(Modifier.fillMaxWidth().height(106.dp))
        LtpoInfiniteAnimationArea(Modifier.fillMaxWidth().height(118.dp))
        Row(Modifier.fillMaxWidth().height(44.dp)) {
            LtpoVoteButton("业务投票：72", Color(0xFF90CAF9), Modifier.weight(1f)) {
                if (handle[0] == null) handle[0] = controller.requestFrameRate(72)
            }
            LtpoVoteButton("释放业务投票", Color(0xFFFFCC80), Modifier.weight(1f)) {
                handle[0]?.release()
                handle[0] = null
            }
        }
        LtpoScrollArea(Modifier.fillMaxWidth().weight(1f))
    }
}

@Composable
private fun LtpoVoteButton(label: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.fillMaxSize().background(color).pointerInput(onClick) {
            detectTapGestures { onClick() }
        },
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = TextStyle(fontSize = 14.sp))
    }
}

@Composable
private fun LtpoAnimationArea(modifier: Modifier) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val animationJob = remember { arrayOfNulls<Job>(1) }
    val runCount = remember { mutableIntStateOf(0) }
    val status = remember { mutableStateOf("点击绿色区域播放") }

    Box(
        modifier.background(Color(0xFF80CBC4)).pointerInput(Unit) {
            // A tap starts after release; no ripple adds an unrelated animation vote.
            detectTapGestures {
                animationJob[0]?.cancel()
                animationJob[0] =
                    scope.launch {
                        progress.snapTo(0f)
                        val run = ++runCount.intValue
                        status.value = "播放中 · 再点从头播放"
                        kLog.i("LTPO_TEST animation start run=$run durationMs=2000")
                        var completed = false
                        try {
                            // Animatable reports velocity to the existing CMP LTPO animation path.
                            progress.animateTo(1f, tween(2000, easing = FastOutSlowInEasing))
                            completed = true
                            status.value = "已完成 · 点击再次播放"
                            kLog.i("LTPO_TEST animation end run=$run")
                        } finally {
                            if (!completed) kLog.i("LTPO_TEST animation cancelled run=$run")
                        }
                    }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicText("CMP 小球移动 · 2 秒", style = TextStyle(fontSize = 16.sp))
            Canvas(Modifier.fillMaxWidth(0.85f).height(36.dp)) {
                val radius = 16.dp.toPx()
                val start = Offset(radius, size.height / 2)
                val end = Offset(size.width - radius, size.height / 2)
                drawLine(Color.White, start, end, 6.dp.toPx(), StrokeCap.Round)
                // Read animated state only during drawing, keeping sibling controls static.
                val center = Offset(start.x + (end.x - start.x) * progress.value, start.y)
                drawCircle(Color(0xFF00695C), radius, center)
                drawCircle(Color.White, 5.dp.toPx(), center)
            }
            BasicText(status.value, style = TextStyle(fontSize = 12.sp))
        }
    }
}

@Composable
private fun LtpoInfiniteAnimationArea(modifier: Modifier) {
    val running = remember { mutableStateOf(false) }
    Box(
        modifier.background(Color(0xFFE1BEE7)).pointerInput(Unit) {
            detectTapGestures {
                running.value = !running.value
                kLog.i("LTPO_TEST infinite active=${running.value}")
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BasicText("CMP 无限旋转 · 每圈 2 秒", style = TextStyle(fontSize = 16.sp))
            if (running.value) {
                // Removing this child cancels the standard InfiniteTransition frame loop.
                LtpoInfiniteSpinner()
            } else {
                LtpoSpinner { 0f }
            }
            BasicText(
                if (running.value) "运行中 · 点击紫色区域停止" else "已停止 · 点击紫色区域开始",
                style = TextStyle(fontSize = 12.sp),
            )
        }
    }
}

@Composable
private fun LtpoInfiniteSpinner() {
    val transition = rememberInfiniteTransition(label = "LTPO infinite spinner")
    val rotation =
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec =
                infiniteRepeatable(tween(2000, easing = LinearEasing), RepeatMode.Restart),
            label = "LTPO rotation",
        )
    DisposableEffect(Unit) {
        kLog.i("LTPO_TEST infinite composition entered")
        onDispose { kLog.i("LTPO_TEST infinite composition exited") }
    }
    LtpoSpinner { rotation.value }
}

@Composable
private fun LtpoSpinner(rotation: () -> Float) {
    Canvas(Modifier.size(42.dp)) {
        val inset = 4.dp.toPx()
        val arcSize = Size(size.width - 2 * inset, size.height - 2 * inset)
        drawCircle(Color.White, size.minDimension / 2 - inset, style = Stroke(5.dp.toPx()))
        drawArc(
            Color(0xFF6A1B9A),
            rotation(),
            250f,
            false,
            Offset(inset, inset),
            arcSize,
            style = Stroke(5.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun LtpoScrollArea(modifier: Modifier) {
    val listState = rememberLazyListState()
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { active ->
                kLog.i(
                    "LTPO_TEST scroll active=$active first=${listState.firstVisibleItemIndex} " +
                        "offset=${listState.firstVisibleItemScrollOffset}"
                )
            }
    }
    Column(modifier.background(Color(0xFFF5F7FA))) {
        BasicText(
            "CMP 滑动列表 · 60 项 · 上下拖动或快速甩动",
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            style = TextStyle(fontSize = 13.sp),
        )
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = listState) {
            items(60, key = { it }) { index ->
                Box(
                    Modifier.fillMaxWidth()
                        .height(48.dp)
                        .background(if (index % 2 == 0) Color.White else Color(0xFFE8EEF7))
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    BasicText("第 ${index + 1} 项     CMP 列表内容", style = TextStyle(fontSize = 15.sp))
                }
            }
        }
    }
}
