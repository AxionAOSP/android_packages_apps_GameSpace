/*
 * Copyright (C) 2025 AxionOS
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
package com.android.axion.gamespace.gamebar.fps

import android.app.ActivityTaskManager
import android.content.Context
import android.os.SystemClock
import android.view.WindowManager
import android.window.TaskFpsCallback
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Singleton
class FpsInteractor @Inject constructor(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val taskManager = ActivityTaskManager.getService()
    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _currentFps = MutableStateFlow(0f)
    val currentFps: StateFlow<Float> get() = _currentFps

    private val _fpsText = MutableStateFlow("--")
    val fpsText: StateFlow<String> get() = _fpsText

    private val _fpsHistory = MutableStateFlow<List<Float>>(emptyList())
    val fpsHistory: StateFlow<List<Float>> get() = _fpsHistory

    private val _dynamicMaxFps = MutableStateFlow(60f)
    val dynamicMaxFps: StateFlow<Float> get() = _dynamicMaxFps

    val maxRefreshRate: Float
        get() = wm.defaultDisplay?.mode?.refreshRate ?: 60f

    private val historySize = 30
    private val buffer = ArrayDeque<Float>(historySize)

    @Volatile private var latestRawFps = 0f
    @Volatile private var lastReportRealtimeMs = 0L
    @Volatile private var registeredTaskId = -1
    @Volatile private var trackedPackage: String? = null
    @Volatile private var active = false
    private var samplerJob: Job? = null

    private val fpsCallback = object : TaskFpsCallback() {
        override fun onFpsReported(fps: Float) {
            val clean = fps.coerceAtLeast(0f)
            latestRawFps = clean
            lastReportRealtimeMs = SystemClock.elapsedRealtime()
            _currentFps.value = clean
            _fpsText.value = clean.roundToInt().toString()
        }
    }

    @Synchronized
    fun start(packageName: String? = trackedPackage) {
        val packageChanged = packageName != null && packageName != trackedPackage
        if (packageName != null) {
            trackedPackage = packageName
        }
        if (packageChanged) {
            resetHistoryLocked()
        }
        if (active && !packageChanged && registeredTaskId != -1) {
            return
        }
        active = true
        bindToGameTaskLocked()
        if (samplerJob?.isActive != true) {
            samplerJob = coroutineScope.launch {
                while (isActive && active) {
                    if (registeredTaskId == -1) {
                        synchronized(this@FpsInteractor) {
                            if (active && registeredTaskId == -1) {
                                bindToGameTaskLocked()
                            }
                        }
                    }
                    val now = SystemClock.elapsedRealtime()
                    val ageMs = now - lastReportRealtimeMs
                    if (lastReportRealtimeMs > 0L) {
                        val effectiveFps = if (ageMs > 2000L) 0f else latestRawFps
                        if (ageMs > 2000L) {
                            _currentFps.value = 0f
                            _fpsText.value = "0"
                        }
                        synchronized(buffer) {
                            val prev = buffer.lastOrNull() ?: effectiveFps
                            val smoothed = prev * 0.65f + effectiveFps * 0.35f
                            if (buffer.size >= historySize) buffer.removeFirst()
                            buffer.addLast(smoothed)
                            _fpsHistory.value = buffer.toList()
                            val peak = buffer.maxOrNull() ?: 60f
                            _dynamicMaxFps.value = maxOf(peak, maxRefreshRate).coerceAtLeast(30f)
                        }
                    }
                    delay(1000L)
                }
            }
        }
    }

    @Synchronized
    fun dispose(clearHistory: Boolean = false) {
        active = false
        samplerJob?.cancel()
        samplerJob = null
        unregisterCallbackLocked()
        if (clearHistory) {
            trackedPackage = null
            resetHistoryLocked()
        }
    }

    private fun bindToGameTaskLocked() {
        val targetTaskId = resolveGameTaskId(trackedPackage) ?: return
        if (targetTaskId == registeredTaskId) return
        unregisterCallbackLocked()
        runCatching {
            wm.registerTaskFpsCallback(targetTaskId, Runnable::run, fpsCallback)
            registeredTaskId = targetTaskId
        }
    }

    private fun unregisterCallbackLocked() {
        if (registeredTaskId != -1) {
            runCatching { wm.unregisterTaskFpsCallback(fpsCallback) }
            registeredTaskId = -1
        }
    }

    private fun resetHistoryLocked() {
        latestRawFps = 0f
        lastReportRealtimeMs = 0L
        _currentFps.value = 0f
        _fpsText.value = "--"
        synchronized(buffer) {
            buffer.clear()
            _fpsHistory.value = emptyList()
            _dynamicMaxFps.value = maxRefreshRate.coerceAtLeast(60f)
        }
    }

    private fun resolveGameTaskId(packageName: String?): Int? {
        val tm = taskManager ?: return null
        if (!packageName.isNullOrEmpty()) {
            val matched = runCatching {
                tm.allRootTaskInfos.firstOrNull { info ->
                    info.isVisible && (
                        info.topActivity?.packageName == packageName ||
                            info.baseActivity?.packageName == packageName
                        )
                }?.taskId
            }.getOrNull()
            if (matched != null) return matched
        }
        return runCatching { tm.focusedRootTaskInfo?.taskId }.getOrNull()
    }
}
