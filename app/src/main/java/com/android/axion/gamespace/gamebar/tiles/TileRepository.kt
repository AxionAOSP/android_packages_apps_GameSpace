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
package com.android.axion.gamespace.gamebar.tiles

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.database.ContentObserver
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemProperties
import android.os.UserHandle
import android.provider.Settings
import android.util.LruCache
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.android.axion.gamespace.R
import com.android.axion.gamespace.data.AppSettings
import com.android.axion.gamespace.data.SystemSettings
import com.android.axion.gamespace.settings.SettingsActivity
import com.android.axion.platform.AxFeatureState
import com.android.axion.platform.AxPlatformClient
import com.android.axion.platform.AxPlatformFeature
import com.android.internal.memory.AxMemoryManager
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

enum class TileCategory {
    GAMING,
    EXTERNAL,
    DISPLAY_AUDIO,
    SYSTEM,
}

interface TileAction {
    val id: String
    val label: String
    val icon: Int
    val category: TileCategory
    val isEnabled: Boolean
    val isAvailable: Boolean get() = true
    val iconDrawable: Drawable? get() = null
    val isMonochromeIcon: Boolean get() = true
    val dismissPanelOnTrigger: Boolean get() = false
    @Composable fun observeEnabled(): State<Boolean>
    @Composable fun observeAvailable(): State<Boolean> = rememberUpdatedState(isAvailable)
    @Composable fun observeLabel(): State<String> = rememberUpdatedState(label)
    @Composable fun observeIcon(): State<Int> = rememberUpdatedState(icon)
    @Composable fun observeIconDrawable(): State<Drawable?> = rememberUpdatedState(iconDrawable)
    @Composable fun observeMonochromeIcon(): State<Boolean> = rememberUpdatedState(isMonochromeIcon)
    fun toggle()
}

class ToggleableTile(
    override val id: String,
    override var label: String,
    override val icon: Int,
    override val category: TileCategory = TileCategory.GAMING,
    val state: MutableState<Boolean>,
    private val setter: (Boolean) -> Unit,
) : TileAction {
    override val isEnabled: Boolean get() = state.value
    @Composable override fun observeEnabled(): State<Boolean> = rememberUpdatedState(state.value)
    override fun toggle() {
        state.value = !state.value
        setter(state.value)
    }
}

class FixedActionTile(
    override val id: String,
    override val label: String,
    override val icon: Int,
    override val category: TileCategory = TileCategory.GAMING,
    override val dismissPanelOnTrigger: Boolean = false,
    private val action: () -> Unit,
) : TileAction {
    override val isEnabled: Boolean = false
    @Composable override fun observeEnabled(): State<Boolean> = rememberUpdatedState(false)
    override fun toggle() = action()
}

class PlatformTile(
    override val id: String,
    initialLabel: String,
    initialIcon: Int,
    initialCategory: TileCategory,
    override val dismissPanelOnTrigger: Boolean = false,
    private val platform: AxPlatformClient,
    private val asyncIconLoader: (Icon?, Int, (Drawable?) -> Unit) -> Unit,
    private val onActivityLaunched: () -> Unit,
    private val stateMapper: ((PlatformTile, AxFeatureState) -> Unit)? = null,
) : TileAction {
    val activeState = mutableStateOf(false)
    val availableState = mutableStateOf(true)
    val labelState = mutableStateOf(initialLabel)
    val iconState = mutableIntStateOf(initialIcon)
    val drawableState = mutableStateOf<Drawable?>(null)
    var categoryState: TileCategory = initialCategory

    private var loadedSysUiIconRes: Int = 0
    private var lastLoadedIconKey: String? = null
    private var lastLoadedIcon: Icon? = null
    private var iconGeneration: Int = 0

    fun clearIconCache() {
        iconGeneration++
        loadedSysUiIconRes = 0
        lastLoadedIconKey = null
        lastLoadedIcon = null
        drawableState.value = null
    }

    override val label: String get() = labelState.value
    override val icon: Int get() = iconState.intValue
    override val category: TileCategory get() = categoryState
    override val isEnabled: Boolean get() = activeState.value
    override val isAvailable: Boolean get() = availableState.value
    override val iconDrawable: Drawable? get() = drawableState.value

    @Composable override fun observeEnabled(): State<Boolean> = rememberUpdatedState(activeState.value)
    @Composable override fun observeAvailable(): State<Boolean> = rememberUpdatedState(availableState.value)
    @Composable override fun observeLabel(): State<String> = rememberUpdatedState(labelState.value)
    @Composable override fun observeIcon(): State<Int> = rememberUpdatedState(iconState.intValue)
    @Composable override fun observeIconDrawable(): State<Drawable?> = rememberUpdatedState(drawableState.value)

    override fun toggle() {
        if (!availableState.value) return
        platform.toggle(id)
    }

    fun updateFromState(state: AxFeatureState, useDynamicIcon: Boolean) {
        if (state.launchedActivity()) {
            onActivityLaunched()
        }
        if (stateMapper != null) {
            stateMapper.invoke(this, state)
            return
        }
        val tileAvailable =
            state.isAvailable && state.tileState != AxFeatureState.TILE_STATE_UNAVAILABLE
        availableState.value = tileAvailable
        activeState.value = tileAvailable && state.isActive
        state.label?.takeIf { it.isNotBlank() }?.let { labelState.value = it }

        if (useDynamicIcon) {
            val remoteIcon = state.icon
            if (remoteIcon != null) {
                val key =
                    if (remoteIcon.type == Icon.TYPE_RESOURCE) {
                        "${remoteIcon.resPackage}:${remoteIcon.resId}"
                    } else {
                        null
                    }
                val previous = lastLoadedIcon
                val unchanged =
                    drawableState.value != null &&
                        ((key != null && key == lastLoadedIconKey) ||
                            (key == null &&
                                previous != null &&
                                runCatching { remoteIcon.sameAs(previous) }.getOrDefault(false)))
                if (!unchanged) {
                    lastLoadedIconKey = key
                    lastLoadedIcon = remoteIcon
                    loadedSysUiIconRes = 0
                    val gen = ++iconGeneration
                    asyncIconLoader(remoteIcon, 0) { loaded ->
                        if (loaded != null && gen == iconGeneration) {
                            drawableState.value = loaded
                        }
                    }
                }
            } else {
                lastLoadedIconKey = null
                lastLoadedIcon = null
                val sysUiIconRes = state.iconRes
                if (sysUiIconRes != 0 && sysUiIconRes != loadedSysUiIconRes) {
                    loadedSysUiIconRes = sysUiIconRes
                    val gen = ++iconGeneration
                    asyncIconLoader(null, sysUiIconRes) { loaded ->
                        if (loaded != null && gen == iconGeneration) {
                            drawableState.value = loaded
                        }
                    }
                }
            }
        }
    }
}

@Singleton
class TileRepository @Inject constructor(
    private val context: Context,
    private val appSettings: AppSettings,
    private val systemSettings: SystemSettings,
) {
    private lateinit var platform: AxPlatformClient
    private var localGamingTiles: List<TileAction> = emptyList()
    private val defaultTilesState = mutableStateOf<List<TileAction>>(emptyList())
    private var defaultTiles: List<TileAction>
        get() = defaultTilesState.value
        set(value) {
            defaultTilesState.value = value
        }
    private var syncedPlatformFeatures: List<String> = emptyList()
    private var platformSynced = false

    private val platformTiles = ConcurrentHashMap<String, PlatformTile>()
    private val dismissTriggerToken = Any()
    private val customUnbindToken = Any()
    private val drawableConstantCache = LruCache<String, Drawable.ConstantState>(64)
    private val refreshQueued = AtomicBoolean(false)
    @Volatile private var cachedSysUiResources: Resources? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val platformExecutor = Executor { command -> mainHandler.post(command) }
    private val ioExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "gs-tile-io").apply { isDaemon = true }
        }
    private var initialized = false
    private var platformRegistered = false
    private var observersRegistered = false
    private var panelVisible = false
    private var onRequestDismissPanel: (() -> Unit)? = null

    var onGestureLockChanged: ((Boolean) -> Unit)? = null

    private var gestureLockTile: ToggleableTile? = null
    private var bypassChargeTile: ToggleableTile? = null
    private var crosshairTileRef: ToggleableTile? = null

    private val platformSyncRetry = object : Runnable {
        override fun run() {
            if (!::platform.isInitialized) return
            if (platform.isAvailable) {
                refreshPlatformStates()
            } else if (platformRegistered) {
                mainHandler.postDelayed(this, 250L)
            }
        }
    }

    private val settingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            val locked = Settings.Secure.getIntForUser(
                context.contentResolver,
                KEY_GESTURE_LOCK,
                0,
                UserHandle.USER_CURRENT,
            ) == 1
            gestureLockTile?.state?.value = locked
            onGestureLockChanged?.invoke(locked)
            bypassChargeTile?.state?.value = systemSettings.bypassChargeEnabled
        }
    }

    private val platformCallback =
        AxPlatformClient.StateCallback { key, state ->
            if (key == AxPlatformClient.KEY_SUPPORTED_FEATURES) {
                refreshPlatformStates()
                return@StateCallback
            }
            val existing = platformTiles[key]
            if (existing != null) {
                val oldLabel = existing.label
                existing.updateFromState(
                    state = state,
                    useDynamicIcon = key !in FEATURE_ICONS,
                )
                if (existing.category == TileCategory.EXTERNAL && existing.label != oldLabel) {
                    rebuildInventory()
                }
            } else if (AxPlatformFeature.isCustomFeature(key) && state.isAvailable) {
                refreshPlatformStates()
            }
        }

    private val _tileOrder = mutableStateListOf<String>()

    val allAvailableTiles: List<TileAction>
        get() = defaultTiles

    private val _tiles = mutableStateListOf<TileAction>()
    val tiles: SnapshotStateList<TileAction> get() = _tiles

    val isBrightnessVisible: MutableState<Boolean> = mutableStateOf(appSettings.brightnessEnabled)
    val isFpsGraphVisible: MutableState<Boolean> = mutableStateOf(appSettings.fpsGraphEnabled)
    val isMusicPlayerVisible: MutableState<Boolean> = mutableStateOf(appSettings.musicPlayerEnabled)
    val isQuickStartAppsVisible: MutableState<Boolean> = mutableStateOf(appSettings.quickStartAppsEnabled)

    fun onSessionStarted(platform: AxPlatformClient) {
        ensureInitialized(platform)
        isBrightnessVisible.value = appSettings.brightnessEnabled
        isFpsGraphVisible.value = appSettings.fpsGraphEnabled
        isMusicPlayerVisible.value = appSettings.musicPlayerEnabled
        isQuickStartAppsVisible.value = appSettings.quickStartAppsEnabled
        refreshPlatformStates()
    }

    fun onSessionStopped() {
        panelVisible = false
        onRequestDismissPanel = null
        onGestureLockChanged = null
        mainHandler.removeCallbacks(platformSyncRetry)
        mainHandler.removeCallbacksAndMessages(dismissTriggerToken)
        mainHandler.removeCallbacksAndMessages(customUnbindToken)
        stopCustomTilesListeningImmediate()
        if (observersRegistered) {
            runCatching { context.contentResolver.unregisterContentObserver(settingsObserver) }
            observersRegistered = false
        }
        if (platformRegistered) {
            platform.unregisterCallback(platformCallback)
            platformRegistered = false
        }
    }

    private fun ensureInitialized(platform: AxPlatformClient) {
        this.platform = platform
        if (!initialized) {
            initialized = true
            localGamingTiles = buildLocalGamingTiles()
            rebuildInventory()
            reloadSelectedTiles()
        }
        registerPlatformCallback()
        registerSettingsObservers()
        if (!platformSynced) {
            refreshPlatformStates()
            mainHandler.removeCallbacks(platformSyncRetry)
            mainHandler.postDelayed(platformSyncRetry, 200L)
        }
    }

    fun onPanelShown(onRequestDismiss: () -> Unit) {
        panelVisible = true
        onRequestDismissPanel = onRequestDismiss
        mainHandler.removeCallbacksAndMessages(customUnbindToken)
        syncSessionTiles()
        if (!platformSynced) {
            refreshPlatformStates()
        } else {
            syncCustomTilesListening()
        }
    }

    fun onEditModeEntered() {
        if (!::platform.isInitialized) return
        ioExecutor.execute {
            if (platform.isAvailable) {
                platform.discoverCustomTiles()
            }
        }
    }

    fun onPanelHidden() {
        panelVisible = false
        onRequestDismissPanel = null
        mainHandler.removeCallbacksAndMessages(customUnbindToken)
        mainHandler.postDelayed(
            {
                if (!panelVisible) {
                    stopCustomTilesListeningImmediate()
                }
            },
            customUnbindToken,
            CUSTOM_UNBIND_GRACE_MS,
        )
    }

    private fun stopCustomTilesListeningImmediate() {
        if (::platform.isInitialized && platform.isAvailable) {
            ioExecutor.execute {
                if (!panelVisible && platform.isAvailable) {
                    platform.setCustomTilesListening("")
                }
            }
        }
    }

    fun syncSessionTiles() {
        crosshairTileRef?.state?.value = appSettings.crosshairEnabled
        val locked = Settings.Secure.getIntForUser(
            context.contentResolver,
            KEY_GESTURE_LOCK,
            0,
            UserHandle.USER_CURRENT,
        ) == 1
        gestureLockTile?.state?.value = locked
        bypassChargeTile?.state?.value = systemSettings.bypassChargeEnabled
    }

    fun refreshPlatformStates() {
        if (!::platform.isInitialized || !platform.isAvailable) return
        if (!refreshQueued.compareAndSet(false, true)) return
        ioExecutor.execute {
            try {
                if (!platform.isAvailable) return@execute
                val remoteSupported = platform.supportedFeatures.toList()
                val states = platform.states
                mainHandler.post {
                    applyPlatformSnapshot(remoteSupported, states)
                }
            } finally {
                refreshQueued.set(false)
            }
        }
    }

    private fun applyPlatformSnapshot(
        remoteSupported: List<String>,
        states: Map<String, AxFeatureState>,
    ) {
        syncSessionTiles()
        val changed =
            remoteSupported.isNotEmpty() &&
                (!platformSynced || remoteSupported != syncedPlatformFeatures)

        if (changed) {
            syncedPlatformFeatures = remoteSupported
            platformSynced = true
            mainHandler.removeCallbacks(platformSyncRetry)
            syncPlatformTiles(remoteSupported, states)
            rebuildInventory()
            reloadSelectedTiles()
        }

        if (states.isNotEmpty()) {
            var customLabelsChanged = false
            platformTiles.forEach { (id, tile) ->
                states[id]?.let { state ->
                    if (!state.isEmpty) {
                        val oldLabel = tile.label
                        tile.categoryState = resolvePlatformCategory(id, state.category)
                        tile.updateFromState(
                            state = state,
                            useDynamicIcon = id !in FEATURE_ICONS,
                        )
                        if (tile.category == TileCategory.EXTERNAL && tile.label != oldLabel) {
                            customLabelsChanged = true
                        }
                    }
                }
            }
            if (customLabelsChanged) {
                rebuildInventory()
            }
        }

        if (panelVisible) {
            syncCustomTilesListening()
        }
    }

    fun setBrightnessEnabled(enabled: Boolean) {
        isBrightnessVisible.value = enabled
        appSettings.brightnessEnabled = enabled
    }

    fun setFpsGraphEnabled(enabled: Boolean) {
        isFpsGraphVisible.value = enabled
        appSettings.fpsGraphEnabled = enabled
    }

    fun setMusicPlayerEnabled(enabled: Boolean) {
        isMusicPlayerVisible.value = enabled
        appSettings.musicPlayerEnabled = enabled
    }

    fun setQuickStartAppsEnabled(enabled: Boolean) {
        isQuickStartAppsVisible.value = enabled
        appSettings.quickStartAppsEnabled = enabled
    }

    fun updateTileSelection(selectedIds: List<String>) {
        val byId = defaultTiles.associateBy { it.id }
        _tiles.clear()
        _tiles.addAll(selectedIds.mapNotNull { byId[it] })
        _tileOrder.clear()
        _tileOrder.addAll(_tiles.map { it.id })
        saveTileOrder()
        if (panelVisible) {
            syncCustomTilesListening()
        }
    }

    fun triggerAfterDismiss(tile: TileAction, delayMs: Long = 240L) {
        mainHandler.postDelayed({ tile.toggle() }, dismissTriggerToken, delayMs)
    }

    fun resetToDefaultTiles(): List<TileAction> {
        val defaults = defaultSeededIds()
        appSettings.tileOrder = emptyList()
        _tileOrder.clear()
        _tileOrder.addAll(defaults)
        val byId = defaultTiles.associateBy { it.id }
        _tiles.clear()
        _tiles.addAll(defaults.mapNotNull { byId[it] })
        saveTileOrder()
        if (panelVisible) {
            syncCustomTilesListening()
        }
        return _tiles.toList()
    }

    private fun syncCustomTilesListening() {
        if (!::platform.isInitialized || !platform.isAvailable) return
        val activeCustomCsv =
            _tiles
                .map { it.id }
                .filter { AxPlatformFeature.isCustomFeature(it) }
                .joinToString(",")
        ioExecutor.execute {
            if (platform.isAvailable) {
                platform.setCustomTilesListening(activeCustomCsv)
            }
        }
    }

    private fun syncPlatformTiles(
        features: List<String>,
        initialStates: Map<String, AxFeatureState>,
    ) {
        val activeSet = features.toSet()
        val iterator = platformTiles.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in activeSet) {
                entry.value.clearIconCache()
                iterator.remove()
            }
        }
        for (feature in features) {
            if (platformTiles.containsKey(feature)) continue
            val initialState = initialStates[feature]
            val iconRes =
                FEATURE_ICONS[feature] ?: R.drawable.materialsymbols_ic_grid_on_rounded_filled
            val fallbackLabel =
                initialState?.label?.takeIf { it.isNotBlank() }
                    ?: formatFeatureName(feature)
            val category =
                resolvePlatformCategory(
                    feature,
                    initialState?.category ?: AxPlatformFeature.getCategory(feature),
                )
            val mapper = if (feature == AxPlatformFeature.RINGER_MODE) ::mapRingerState else null
            val tile =
                PlatformTile(
                    id = feature,
                    initialLabel = fallbackLabel,
                    initialIcon = iconRes,
                    initialCategory = category,
                    dismissPanelOnTrigger = feature in DISMISS_ON_TRIGGER_FEATURES,
                    platform = platform,
                    asyncIconLoader = ::loadTileDrawableAsync,
                    onActivityLaunched = {
                        if (panelVisible) {
                            mainHandler.post { onRequestDismissPanel?.invoke() }
                        }
                    },
                    stateMapper = mapper,
                )
            if (initialState != null && !initialState.isEmpty) {
                tile.updateFromState(
                    state = initialState,
                    useDynamicIcon = feature !in FEATURE_ICONS,
                )
            }
            platformTiles[feature] = tile
        }
    }

    private fun rebuildInventory() {
        val orderedPlatform = syncedPlatformFeatures.mapNotNull { platformTiles[it] }
        val gamingPlatform = orderedPlatform.filter { it.category == TileCategory.GAMING }
        val externalPlatform =
            orderedPlatform
                .filter { it.category == TileCategory.EXTERNAL }
                .sortedBy { it.label.lowercase() }
        val displayPlatform = orderedPlatform.filter { it.category == TileCategory.DISPLAY_AUDIO }
        val systemPlatform = orderedPlatform.filter { it.category == TileCategory.SYSTEM }

        val rebuilt = buildList {
            addAll(gamingPlatform)
            addAll(localGamingTiles)
            addAll(externalPlatform)
            addAll(displayPlatform)
            addAll(systemPlatform)
        }
        if (rebuilt.map { it.id } != defaultTiles.map { it.id }) {
            defaultTiles = rebuilt
            if (platformSynced) {
                val byId = defaultTiles.associateBy { it.id }
                val updatedActive = _tileOrder.mapNotNull { byId[it] }
                if (updatedActive.map { it.id } != _tiles.map { it.id }) {
                    _tiles.clear()
                    _tiles.addAll(updatedActive)
                }
            }
        }
    }

    private fun resolvePlatformCategory(feature: String, rawCategory: String?): TileCategory =
        when {
            AxPlatformFeature.isCustomFeature(feature) -> TileCategory.EXTERNAL
            rawCategory == AxPlatformFeature.CATEGORY_CUSTOM -> TileCategory.EXTERNAL
            feature in GAMING_PLATFORM_FEATURES -> TileCategory.GAMING
            feature == AxPlatformFeature.RINGER_MODE -> TileCategory.DISPLAY_AUDIO
            rawCategory == AxPlatformFeature.CATEGORY_DISPLAY -> TileCategory.DISPLAY_AUDIO
            rawCategory == AxPlatformFeature.CATEGORY_ACCESSIBILITY -> TileCategory.DISPLAY_AUDIO
            else -> TileCategory.SYSTEM
        }

    private fun loadTileDrawableAsync(
        remoteIcon: Icon?,
        sysUiResId: Int,
        onLoaded: (Drawable?) -> Unit,
    ) {
        if (remoteIcon != null && remoteIcon.type == Icon.TYPE_RESOURCE) {
            val cacheKey = "${remoteIcon.resPackage}:${remoteIcon.resId}"
            val cachedState = drawableConstantCache.get(cacheKey)
            if (cachedState != null) {
                onLoaded(cachedState.newDrawable(context.resources))
                return
            }
            ioExecutor.execute {
                val loaded = runCatching { remoteIcon.loadDrawable(context) }.getOrNull()
                loaded?.constantState?.let { drawableConstantCache.put(cacheKey, it) }
                mainHandler.post { onLoaded(loaded) }
            }
            return
        }
        if (remoteIcon != null) {
            ioExecutor.execute {
                val loaded = runCatching { remoteIcon.loadDrawable(context) }.getOrNull()
                mainHandler.post { onLoaded(loaded) }
            }
            return
        }
        if (sysUiResId != 0) {
            val cacheKey = "${AxPlatformClient.SYSTEMUI_PACKAGE}:$sysUiResId"
            val cachedState = drawableConstantCache.get(cacheKey)
            if (cachedState != null) {
                onLoaded(cachedState.newDrawable(context.resources))
                return
            }
            ioExecutor.execute {
                val loaded = loadSysUiDrawable(sysUiResId)
                loaded?.constantState?.let { drawableConstantCache.put(cacheKey, it) }
                mainHandler.post { onLoaded(loaded) }
            }
        }
    }

    private fun loadSysUiDrawable(resId: Int): Drawable? = runCatching {
        val res =
            cachedSysUiResources
                ?: context.packageManager
                    .getResourcesForApplication(AxPlatformClient.SYSTEMUI_PACKAGE)
                    .also { cachedSysUiResources = it }
        res.getDrawable(resId, null)
    }.getOrNull()

    private fun formatFeatureName(feature: String): String {
        val customComponent = AxPlatformFeature.parseCustomComponent(feature)
        if (customComponent != null) {
            return customComponent.shortClassName.trimStart('.').ifEmpty { customComponent.packageName }
        }
        return feature
            .split('_')
            .filter { it.isNotBlank() }
            .joinToString(" ") { part ->
                part.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
                }
            }
    }

    private fun reloadSelectedTiles() {
        val byId = defaultTiles.associateBy { it.id }
        val resolvedIds = loadTileOrder(byId.keys)
        _tileOrder.clear()
        _tileOrder.addAll(resolvedIds)
        _tiles.clear()
        _tiles.addAll(resolvedIds.mapNotNull { byId[it] })
    }

    private fun registerPlatformCallback() {
        if (platformRegistered) return
        platform.registerCallback(platformExecutor, platformCallback)
        platformRegistered = true
    }

    private fun registerSettingsObservers() {
        if (observersRegistered) return
        val cr = context.contentResolver
        cr.registerContentObserver(
            Settings.Secure.getUriFor(KEY_GESTURE_LOCK),
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        cr.registerContentObserver(
            Settings.System.getUriFor("bypass_charge_enabled"),
            false,
            settingsObserver,
            UserHandle.USER_ALL,
        )
        observersRegistered = true
    }

    private fun saveTileOrder() {
        appSettings.tileOrder = _tileOrder
    }

    private fun defaultSeededIds(): List<String> {
        if (!platformSynced) return DEFAULT_PREFERRED_ORDER
        val availableIds = defaultTiles.map { it.id }.toSet()
        val seeded = DEFAULT_PREFERRED_ORDER.filter { it in availableIds }
        return if (seeded.isNotEmpty()) seeded else defaultTiles.map { it.id }
    }

    private fun normalizeSavedId(rawId: String): String {
        if (rawId.startsWith("custom:")) {
            val comp = rawId.removePrefix("custom:")
            return "custom($comp)"
        }
        return rawId
    }

    private fun loadTileOrder(availableIds: Set<String>): List<String> {
        val savedOrder = appSettings.tileOrder.map(::normalizeSavedId)
        if (savedOrder.isNotEmpty()) {
            if (!platformSynced) return savedOrder
            val valid = savedOrder.filter { it in availableIds }
            if (valid.isNotEmpty()) return valid
        }
        return defaultSeededIds()
    }

    private fun mapRingerState(tile: PlatformTile, state: AxFeatureState) {
        val available =
            state.isAvailable && state.tileState != AxFeatureState.TILE_STATE_UNAVAILABLE
        tile.availableState.value = available
        val mode = state.getRingerMode(AudioManager.RINGER_MODE_NORMAL)
        when (mode) {
            AudioManager.RINGER_MODE_SILENT -> {
                tile.activeState.value = false
                tile.iconState.intValue = R.drawable.materialsymbols_ic_volume_off_rounded_filled
                tile.labelState.value = context.getString(R.string.tile_ringer_silent)
            }
            AudioManager.RINGER_MODE_VIBRATE -> {
                tile.activeState.value = available
                tile.iconState.intValue = R.drawable.materialsymbols_ic_vibration_rounded_filled
                tile.labelState.value = context.getString(R.string.tile_ringer_vibrate)
            }
            else -> {
                tile.activeState.value = available
                tile.iconState.intValue = R.drawable.materialsymbols_ic_volume_up_rounded_filled
                tile.labelState.value = context.getString(R.string.tile_ringer_ring)
            }
        }
    }

    private fun buildLocalGamingTiles(): List<TileAction> = buildList {
        add(
            ToggleableTile(
                id = "notification",
                label = context.getString(R.string.tile_danmaku),
                icon = R.drawable.materialsymbols_ic_notifications_rounded_filled,
                category = TileCategory.GAMING,
                state = mutableStateOf(appSettings.danmakuNotification),
                setter = {
                    appSettings.danmakuNotification = it
                    systemSettings.headsup = !it
                },
            )
        )

        val initialLocked = Settings.Secure.getIntForUser(
            context.contentResolver,
            KEY_GESTURE_LOCK,
            0,
            UserHandle.USER_CURRENT,
        ) == 1
        ToggleableTile(
            id = "gesture_lock",
            label = context.getString(R.string.tile_gesture_lock),
            icon = R.drawable.materialsymbols_ic_swipe_rounded_filled,
            category = TileCategory.GAMING,
            state = mutableStateOf(initialLocked),
            setter = { locked ->
                Settings.Secure.putIntForUser(
                    context.contentResolver,
                    KEY_GESTURE_LOCK,
                    if (locked) 1 else 0,
                    UserHandle.USER_CURRENT,
                )
                onGestureLockChanged?.invoke(locked)
            },
        ).also {
            gestureLockTile = it
            add(it)
        }

        ToggleableTile(
            id = "crosshair",
            label = context.getString(R.string.tile_crosshair),
            icon = R.drawable.materialsymbols_ic_adjust_rounded_filled,
            category = TileCategory.GAMING,
            state = mutableStateOf(appSettings.crosshairEnabled),
            setter = { appSettings.crosshairEnabled = it },
        ).also {
            crosshairTileRef = it
            add(it)
        }

        val isBypassSupported = Build.MANUFACTURER.equals("Google", ignoreCase = true) ||
            SystemProperties.getBoolean("persist.sys.ax_chg_bypass", false)
        if (isBypassSupported) {
            ToggleableTile(
                id = "bypass_charge",
                label = context.getString(R.string.tile_bypass_charge),
                icon = R.drawable.materialsymbols_ic_bolt_rounded_filled,
                category = TileCategory.GAMING,
                state = mutableStateOf(systemSettings.bypassChargeEnabled),
                setter = { systemSettings.bypassChargeEnabled = it },
            ).also {
                bypassChargeTile = it
                add(it)
            }
        } else {
            bypassChargeTile = null
        }

        if (SystemProperties.getBoolean("persist.sys.ax_touch_boost", false)) {
            val touchBoostState = mutableStateOf(
                SystemProperties.getInt("persist.sys.touchboost_enable", 0) == 1
            )
            add(
                ToggleableTile(
                    id = "touch_boost",
                    label = context.getString(R.string.tile_touch_boost),
                    icon = R.drawable.materialsymbols_ic_touch_app_rounded_filled,
                    category = TileCategory.GAMING,
                    state = touchBoostState,
                    setter = {
                        val newVal = if (it) 1 else 0
                        SystemProperties.set("persist.sys.touchboost_enable", "$newVal")
                        touchBoostState.value = it
                    },
                )
            )
        }

        add(
            ToggleableTile(
                id = "fps_info",
                label = context.getString(R.string.tile_fps_info),
                icon = R.drawable.materialsymbols_ic_bar_chart_rounded_filled,
                category = TileCategory.GAMING,
                state = mutableStateOf(appSettings.showFps),
                setter = { appSettings.showFps = it },
            )
        )

        add(
            FixedActionTile(
                id = "boost_memory",
                label = context.getString(R.string.tile_boost_memory),
                icon = R.drawable.materialsymbols_ic_speed_rounded_filled,
                category = TileCategory.GAMING,
                action = {
                    val freedMb = try {
                        AxMemoryManager.releaseMemory()
                    } catch (_: Exception) {
                        -1L
                    }
                    val msg = if (freedMb > 0) {
                        "${context.getString(R.string.boost_memory)} (${freedMb}MB freed)"
                    } else {
                        context.getString(R.string.boost_memory)
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                },
            )
        )

        add(
            ToggleableTile(
                id = "stay_awake",
                label = context.getString(R.string.tile_stay_awake),
                icon = R.drawable.materialsymbols_ic_bedtime_rounded_filled,
                category = TileCategory.GAMING,
                state = mutableStateOf(systemSettings.stayAwake),
                setter = { systemSettings.stayAwake = it },
            )
        )

        add(
            FixedActionTile(
                id = "settings",
                label = context.getString(R.string.tile_settings),
                icon = R.drawable.materialsymbols_ic_settings_rounded_filled,
                category = TileCategory.GAMING,
                dismissPanelOnTrigger = true,
                action = {
                    val intent = Intent(context, SettingsActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    runCatching { context.startActivity(intent) }
                },
            )
        )
    }

    companion object {
        private const val KEY_GESTURE_LOCK = "ax_gaming_gesture_lock"
        private const val CUSTOM_UNBIND_GRACE_MS = 15_000L

        private val GAMING_PLATFORM_FEATURES = setOf(
            AxPlatformFeature.SCREEN_RECORD,
            AxPlatformFeature.SCREENSHOT,
            AxPlatformFeature.ZEN,
        )

        private val DISMISS_ON_TRIGGER_FEATURES = setOf(
            AxPlatformFeature.SCREEN_RECORD,
            AxPlatformFeature.SCREENSHOT,
        )

        private val DEFAULT_PREFERRED_ORDER = listOf(
            AxPlatformFeature.SCREEN_RECORD,
            AxPlatformFeature.SCREENSHOT,
            "notification",
            AxPlatformFeature.ZEN,
            "gesture_lock",
            "crosshair",
            "bypass_charge",
            "boost_memory",
            "touch_boost",
            "fps_info",
            "stay_awake",
            AxPlatformFeature.RINGER_MODE,
            AxPlatformFeature.WIFI,
            AxPlatformFeature.BLUETOOTH,
            AxPlatformFeature.MOBILE_DATA,
        )

        private val FEATURE_ICONS = mapOf(
            AxPlatformFeature.WIFI to R.drawable.materialsymbols_ic_wifi_rounded_filled,
            AxPlatformFeature.MOBILE_DATA to R.drawable.materialsymbols_ic_android_cell_4_bar_rounded_filled,
            AxPlatformFeature.BLUETOOTH to R.drawable.materialsymbols_ic_bluetooth_rounded_filled,
            AxPlatformFeature.HOTSPOT to R.drawable.materialsymbols_ic_wifi_tethering_rounded_filled,
            AxPlatformFeature.FLASHLIGHT to R.drawable.materialsymbols_ic_flashlight_on_rounded_filled,
            AxPlatformFeature.LOCATION to R.drawable.materialsymbols_ic_location_on_rounded_filled,
            AxPlatformFeature.ROTATION to R.drawable.materialsymbols_ic_screen_rotation_up_rounded_filled,
            AxPlatformFeature.BATTERY_SAVER to R.drawable.materialsymbols_ic_battery_saver_rounded_filled,
            AxPlatformFeature.ZEN to R.drawable.materialsymbols_ic_do_not_disturb_on_rounded_filled,
            AxPlatformFeature.AOD to R.drawable.materialsymbols_ic_aod_rounded_filled,
            AxPlatformFeature.AMBIENT_DISPLAY to R.drawable.materialsymbols_ic_aod_rounded_filled,
            AxPlatformFeature.DATA_SAVER to R.drawable.materialsymbols_ic_data_saver_on_rounded_filled,
            AxPlatformFeature.AIRPLANE_MODE to R.drawable.materialsymbols_ic_flight_rounded_filled,
            AxPlatformFeature.NFC to R.drawable.materialsymbols_ic_nfc_rounded_filled,
            AxPlatformFeature.DARK_MODE to R.drawable.materialsymbols_ic_dark_mode_rounded_filled,
            AxPlatformFeature.NIGHT_LIGHT to R.drawable.materialsymbols_ic_nights_stay_rounded_filled,
            AxPlatformFeature.COLOR_INVERSION to R.drawable.materialsymbols_ic_invert_colors_rounded_filled,
            AxPlatformFeature.COLOR_CORRECTION to R.drawable.materialsymbols_ic_palette_rounded_filled,
            AxPlatformFeature.REDUCE_BRIGHTNESS to R.drawable.materialsymbols_ic_brightness_low_rounded_filled,
            AxPlatformFeature.ONE_HANDED_MODE to R.drawable.materialsymbols_ic_phone_android_rounded_filled,
            AxPlatformFeature.HEADS_UP to R.drawable.materialsymbols_ic_notifications_active_rounded_filled,
            AxPlatformFeature.AUTO_SYNC to R.drawable.materialsymbols_ic_sync_rounded_filled,
            AxPlatformFeature.CAMERA_PRIVACY to R.drawable.materialsymbols_ic_photo_camera_rounded_filled,
            AxPlatformFeature.MIC_PRIVACY to R.drawable.materialsymbols_ic_mic_rounded_filled,
            AxPlatformFeature.WORK_PROFILE to R.drawable.materialsymbols_ic_work_rounded_filled,
            AxPlatformFeature.USB_TETHER to R.drawable.materialsymbols_ic_usb_rounded_filled,
            AxPlatformFeature.DREAM to R.drawable.materialsymbols_ic_bedtime_rounded_filled,
            AxPlatformFeature.READING_MODE to R.drawable.materialsymbols_ic_menu_book_rounded_filled,
            AxPlatformFeature.POWER_SHARE to R.drawable.materialsymbols_ic_battery_charging_full_rounded_filled,
            AxPlatformFeature.CAFFEINE to R.drawable.materialsymbols_ic_local_cafe_rounded_filled,
            AxPlatformFeature.VPN to R.drawable.materialsymbols_ic_vpn_key_rounded_filled,
            AxPlatformFeature.CAST to R.drawable.materialsymbols_ic_cast_rounded_filled,
            AxPlatformFeature.PROFILES to R.drawable.materialsymbols_ic_manage_accounts_rounded_filled,
            AxPlatformFeature.SMART_PIXELS to R.drawable.materialsymbols_ic_grid_on_rounded_filled,
            AxPlatformFeature.SCREEN_RECORD to R.drawable.materialsymbols_ic_videocam_rounded_filled,
            AxPlatformFeature.SCREENSHOT to R.drawable.materialsymbols_ic_screenshot_rounded_filled,
            AxPlatformFeature.RINGER_MODE to R.drawable.materialsymbols_ic_volume_up_rounded_filled,
        )

    }
}
