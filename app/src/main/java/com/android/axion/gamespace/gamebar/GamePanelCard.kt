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
@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalAnimationApi::class, ExperimentalFoundationApi::class)

package com.android.axion.gamespace.gamebar

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.*
import android.database.ContentObserver
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.view.WindowManager
import android.widget.Toast
import com.android.settingslib.display.BrightnessUtils.*
import androidx.collection.LruCache
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.*
import androidx.palette.graphics.Palette
import androidx.compose.*
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.EnergySavingsLeaf
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.painter.*
import androidx.compose.ui.hapticfeedback.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.*
import com.android.axion.gamespace.R
import com.android.axion.gamespace.data.AppSettings
import com.android.axion.gamespace.data.SystemSettings
import com.android.axion.gamespace.gamebar.brightness.*
import com.android.axion.gamespace.gamebar.fps.*
import com.android.axion.gamespace.gamebar.tiles.*
import com.android.axion.gamespace.settings.SettingsActivity
import com.android.axion.gamespace.utils.GameModeUtils
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.math.*
import java.util.Date
import java.util.Locale

private val RoundedTileShape = RoundedCornerShape(100f)

@Composable
fun GamePanelCard(
    appSettings: AppSettings,
    musicController: MusicController,
    interactor: BrightnessInteractor,
    fpsInteractor: FpsInteractor,
    apps: List<AppInfo>,
    gameModeUtils: GameModeUtils,
    systemSettings: SystemSettings,
    tileRepository: TileRepository,
    maxHeight: Dp = Dp.Unspecified,
    dockedOnLeft: Boolean = true,
    onDismissPanel: () -> Unit = {},
    onFocusableChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val screenWidthDp = LocalConfiguration.current.screenWidthDp.dp
    val panelWidth = minOf(300.dp, (screenWidthDp - 92.dp).coerceAtLeast(250.dp))

    val initialMode = remember {
        fromSystemGameMode(gameModeUtils.activeGame?.mode ?: GameManager.GAME_MODE_STANDARD)
    }
    var selectedMode by remember { mutableStateOf(initialMode) }
    var headerExpanded by remember { mutableStateOf(false) }
    var isEditingApps by remember { mutableStateOf(false) }
    LaunchedEffect(isEditingApps) {
        onFocusableChanged(isEditingApps)
    }
    DisposableEffect(Unit) {
        onDispose { onFocusableChanged(false) }
    }
    var quickStartCsv by remember { mutableStateOf(appSettings.quickStartApps) }
    var cardHeightPx by remember { mutableIntStateOf(0) }

    val seededByPkg = remember(apps) { apps.associateBy { it.packageName } }
    val currentApps = remember(quickStartCsv, seededByPkg) {
        val pm = context.packageManager
        quickStartCsv.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .mapNotNull { pkg ->
                seededByPkg[pkg] ?: runCatching {
                    val info = pm.getApplicationInfo(pkg, 0)
                    AppInfo(
                        name = pm.getApplicationLabel(info).toString(),
                        icon = pm.getApplicationIcon(info),
                        packageName = pkg,
                    )
                }.getOrNull()
            }
    }

    val time = rememberCurrentTime()
    val rawCardHeightDp = with(density) { cardHeightPx.toDp() }
    val animatedCardHeightDp by animateDpAsState(
        targetValue = rawCardHeightDp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "quick_rail_height",
    )
    val cardHeightDp = if (cardHeightPx > 0) animatedCardHeightDp else Dp.Unspecified
    val menuAlpha = (appSettings.menuOpacity / 100f).coerceIn(0.4f, 1f)
    val panelContainerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = menuAlpha)
    val showQuickStartSidebar = tileRepository.isQuickStartAppsVisible.value

    LaunchedEffect(showQuickStartSidebar) {
        if (!showQuickStartSidebar && isEditingApps) {
            isEditingApps = false
        }
    }

    val sidebarContent = @Composable {
        if (showQuickStartSidebar) {
            QuickStartAppSidebar(
                apps = currentApps,
                targetHeight = cardHeightDp,
                containerColor = panelContainerColor,
                isEditingApps = isEditingApps,
                onToggleEditApps = { isEditingApps = !isEditingApps },
                onLongPressApp = { isEditingApps = true },
                onAppLaunched = onDismissPanel,
            )
        }
    }

    val mainCardContent = @Composable {
        Card(
            modifier = Modifier
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .width(panelWidth)
                .wrapContentHeight()
                .onSizeChanged { cardHeightPx = it.height },
            shape = RoundedCornerShape(16.dp),
            elevation = CardDefaults.cardElevation(),
            colors = CardDefaults.cardColors(containerColor = panelContainerColor)
        ) {
            GamePanelContent(
                appSettings = appSettings,
                musicController = musicController,
                headerExpanded = headerExpanded,
                onToggleExpand = { headerExpanded = !headerExpanded },
                selectedMode = selectedMode,
                onModeChange = { mode ->
                    selectedMode = mode
                    gameModeUtils.setActiveGameMode(systemSettings, mode.toSystemGameMode())
                },
                interactor = interactor,
                fpsInteractor = fpsInteractor,
                time = time,
                tileRepository = tileRepository,
                maxHeight = maxHeight,
                isEditingApps = isEditingApps,
                selectedQuickAppsCsv = quickStartCsv,
                onQuickAppsChanged = { updatedCsv ->
                    quickStartCsv = updatedCsv
                    appSettings.quickStartApps = updatedCsv
                },
                onCloseEditApps = { isEditingApps = false },
                onDismissPanel = onDismissPanel,
            )
        }
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (dockedOnLeft) {
            sidebarContent()
            mainCardContent()
        } else {
            mainCardContent()
            sidebarContent()
        }
    }
}

@Composable
fun GamePanelContent(
    appSettings: AppSettings,
    musicController: MusicController,
    headerExpanded: Boolean,
    onToggleExpand: () -> Unit,
    selectedMode: GameMode,
    onModeChange: (GameMode) -> Unit,
    interactor: BrightnessInteractor,
    fpsInteractor: FpsInteractor,
    time: String,
    tileRepository: TileRepository,
    maxHeight: Dp = Dp.Unspecified,
    isEditingApps: Boolean = false,
    selectedQuickAppsCsv: String = "",
    onQuickAppsChanged: (String) -> Unit = {},
    onCloseEditApps: () -> Unit = {},
    onDismissPanel: () -> Unit = {},
) {
    var isEditing by remember { mutableStateOf(false) }

    LaunchedEffect(isEditingApps) {
        if (isEditingApps) isEditing = false
    }

    val scrollState = rememberScrollState()
    val crosshairTile = tileRepository.allAvailableTiles.find { it.id == "crosshair" }
    val crosshairEnabled = crosshairTile?.observeEnabled()?.value ?: appSettings.crosshairEnabled
    var prevCrosshairEnabled by remember { mutableStateOf(crosshairEnabled) }

    LaunchedEffect(crosshairEnabled) {
        val newlyEnabled = !prevCrosshairEnabled && crosshairEnabled
        prevCrosshairEnabled = crosshairEnabled
        if (newlyEnabled && !isEditing && !isEditingApps) {
            withFrameNanos { }
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    val resolvedMaxHeight = if (maxHeight != Dp.Unspecified) maxHeight else {
        (LocalConfiguration.current.screenHeightDp - 64).dp
    }

    if (isEditingApps) {
        QuickStartAppsEditPanel(
            selectedCsv = selectedQuickAppsCsv,
            activeGamePackage = appSettings.activeGamePackage,
            maxHeight = resolvedMaxHeight,
            onSelectionChanged = onQuickAppsChanged,
            onClose = onCloseEditApps,
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = resolvedMaxHeight)
            .verticalScroll(scrollState)
            .padding(top = if (isEditing) 4.dp else 12.dp, start = 12.dp, bottom = 12.dp, end = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!isEditing) {
            HeaderInfoBar(
                modifier = Modifier.fillMaxWidth(),
                headerExpanded = headerExpanded,
                time = time,
                currentMode = selectedMode,
                onModeChange = onModeChange,
                fpsInteractor = fpsInteractor,
                onToggleExpand = onToggleExpand,
                onEditClick = {
                    tileRepository.onEditModeEntered()
                    isEditing = true
                },
                tileRepository = tileRepository
            )

            if (tileRepository.isMusicPlayerVisible.value) {
                MusicPlayerCard(
                    musicController = musicController,
                    onDismissPanel = onDismissPanel,
                )
            }

            if (tileRepository.isBrightnessVisible.value || tileRepository.tiles.isNotEmpty()) {
                PanelContent(
                    interactor = interactor,
                    tileRepository = tileRepository,
                    currentMode = selectedMode,
                    onEditClick = { isEditing = true },
                    onTriggerTile = { tile ->
                        if (tile.dismissPanelOnTrigger) {
                            onDismissPanel()
                            tileRepository.triggerAfterDismiss(tile)
                        } else {
                            tile.toggle()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (crosshairEnabled) {
                CrosshairSettingsCard(appSettings = appSettings)
            }
        } else {
            TileEditPanel(
                tileRepository = tileRepository,
                onClose = { isEditing = false }
            )
        }
    }
}

@Composable
fun PanelContent(
    interactor: BrightnessInteractor,
    tileRepository: TileRepository,
    currentMode: GameMode,
    onEditClick: () -> Unit,
    onTriggerTile: (TileAction) -> Unit = { it.toggle() },
    modifier: Modifier = Modifier
) {
    val tiles = tileRepository.tiles
    val tilesPerPage = 8
    val pages by remember {
        derivedStateOf { tiles.chunked(tilesPerPage) }
    }
    val pagerState = rememberPagerState { pages.size }

    Column(
        modifier = modifier.padding(start = 4.dp, end = 4.dp, bottom = 0.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (tileRepository.isBrightnessVisible.value) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
                    .padding(start = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BrightnessSlider(interactor = interactor)
            }
        }

        if (pages.isNotEmpty()) {
            val isSingleRowGrid = tiles.size <= 4
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(
                        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()
                    ),
                key = { pageIndex -> "page_$pageIndex" }
            ) { pageIndex ->
                val pageTiles = pages.getOrNull(pageIndex).orEmpty()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isSingleRowGrid) {
                                Modifier.wrapContentHeight()
                            } else {
                                Modifier.height(168.dp)
                            }
                        )
                        .padding(horizontal = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Top)
                ) {
                    pageTiles.chunked(4).forEach { rowTiles ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            rowTiles.forEach { tile ->
                                key(tile.id) {
                                    TileButton(
                                        tile = tile,
                                        onTrigger = { onTriggerTile(tile) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            if (!isSingleRowGrid) {
                                repeat(4 - rowTiles.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (pages.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(pages.size) { index ->
                    val isSelected = index == pagerState.currentPage
                    val dotWidth by animateDpAsState(
                        targetValue = if (isSelected) 18.dp else 6.dp,
                        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "tile_page_dot",
                    )
                    Box(
                        modifier = Modifier
                            .size(width = dotWidth, height = 6.dp)
                            .clip(CircleShape)
                            .background(
                                if (isSelected)
                                    MaterialTheme.colorScheme.primary
                                else
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                            )
                    )
                }
            }
        }
    }
}

@Composable
fun HeaderInfoBar(
    modifier: Modifier = Modifier,
    headerExpanded: Boolean = true,
    time: String,
    currentMode: GameMode,
    onModeChange: (GameMode) -> Unit,
    fpsInteractor: FpsInteractor,
    onToggleExpand: () -> Unit,
    onEditClick: () -> Unit,
    tileRepository: TileRepository
) {
    val batteryInfo = rememberBatteryInfo()
    val batteryLevel = batteryInfo.level
    val temp = batteryInfo.temperatureC.toInt()

    val modeColor = when (currentMode) {
        GameMode.Performance -> Color(0xFFD32F2F)
        GameMode.PowerSave -> Color(0xFF388E3C)
        GameMode.Balanced -> Color(0xFFEF6C00)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()
            )
            .background(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp)
            )
            .padding(
                top = if (headerExpanded) 12.dp else 8.dp,
                bottom = if (headerExpanded) 12.dp else 8.dp,
                start = 12.dp,
                end = 4.dp
            )
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            TopRowHeader(
                time = time,
                headerExpanded = headerExpanded,
                onToggleExpand = onToggleExpand,
                onEditClick = onEditClick
            )
            InfoRow(
                batteryInfo = batteryInfo,
                currentMode = currentMode,
                modeColor = modeColor
            )
        }

        AnimatedVisibility(
            visible = headerExpanded,
            enter = fadeIn(
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()
            ) + expandVertically(
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()
            ),
            exit = fadeOut(
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()
            ) + shrinkVertically(
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()
            )
        ) {
            Column {
                if (tileRepository.isFpsGraphVisible.value) {
                    Spacer(modifier = Modifier.height(8.dp))
                    FpsGraph(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        interactor = fpsInteractor
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                GameModeSelector(
                    selectedMode = currentMode,
                    onModeSelected = onModeChange
                )
            }
        }
    }
}

@Composable
private fun TopRowHeader(
    time: String,
    headerExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onEditClick: () -> Unit
) {
    val rotateArrow by animateFloatAsState(
        targetValue = if (headerExpanded) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.slowSpatialSpec()
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = time,
            style = MaterialTheme.typography.titleMedium,
            fontSize = 18.sp
        )

        Spacer(modifier = Modifier.weight(1f))

        IconButton(
            onClick = onEditClick,
            modifier = Modifier.size(18.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.materialsymbols_ic_edit_rounded_filled),
                contentDescription = stringResource(R.string.cd_edit_tiles)
            )
        }

        IconButton(
            onClick = onToggleExpand,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.materialsymbols_ic_expand_more_rounded_filled),
                contentDescription = if (headerExpanded) stringResource(R.string.cd_collapse) else stringResource(R.string.cd_expand),
                modifier = Modifier.rotate(rotateArrow)
            )
        }
    }
}

@Composable
private fun InfoRow(
    batteryInfo: BatteryInfo, 
    modeColor: Color,
    currentMode: GameMode) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val temp = batteryInfo.temperatureC.toInt()
        BatteryIndicator(batteryLevel = batteryInfo.level)
        Spacer(modifier = Modifier.width(4.dp))
        InfoItem(
            icon = painterResource(R.drawable.materialsymbols_ic_device_thermostat_rounded_filled),
            value = "$temp"
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = currentMode.displayName,
            style = MaterialTheme.typography.bodyLarge,
            color = modeColor
        )
    }
}

@Composable
private fun InfoItem(
    icon: Any?,
    value: String,
    onClick: (() -> Unit)? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    ) {
        if (icon != null) {
            when (icon) {
                is ImageVector -> Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                is Painter -> Icon(
                    painter = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(1.dp))
        }
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
fun TileEditPanel(
    tileRepository: TileRepository,
    onClose: () -> Unit
) {
    val allTiles = tileRepository.allAvailableTiles
    val dragDropState = remember { TileDragDropState(tileRepository.tiles, columns = 2) }

    val availableList = remember {
        val activeIds = tileRepository.tiles.map { it.id }.toSet()
        allTiles.filter { it.id !in activeIds }
            .map { it.toDragData() }
            .toMutableStateList()
    }

    LaunchedEffect(allTiles) {
        if (dragDropState.draggedTile == null) {
            val activeIds = dragDropState.tileIds().toSet()
            val refreshed = allTiles.filter { it.id !in activeIds }.map { it.toDragData() }
            if (refreshed.map { it.id } != availableList.map { it.id }) {
                availableList.clear()
                availableList.addAll(refreshed)
            }
        }
    }

    var activeGridOffset by remember { mutableStateOf(Offset.Zero) }

    BackHandler {
        tileRepository.updateTileSelection(dragDropState.tileIds())
        onClose()
    }

    val localMaxHeight = (LocalConfiguration.current.screenHeightDp - 64).dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = localMaxHeight)
            .padding(top = 4.dp, start = 12.dp, end = 12.dp, bottom = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.back)
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            FilledTonalButton(
                onClick = {
                    val defaults = tileRepository.resetToDefaultTiles()
                    dragDropState.replaceAll(defaults)
                    val activeIds = defaults.map { it.id }.toSet()
                    availableList.clear()
                    availableList.addAll(
                        allTiles.filter { it.id !in activeIds }.map { it.toDragData() }
                    )
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.materialsymbols_ic_restart_alt_rounded_filled),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.tile_reset))
            }
            Button(
                onClick = {
                    tileRepository.updateTileSelection(dragDropState.tileIds())
                    onClose()
                }
            ) {
                Text(stringResource(R.string.save))
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {

        Spacer(modifier = Modifier.height(8.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
                .padding(12.dp)
        ) {
            Text(stringResource(R.string.panel_options), style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(8.dp))

            SettingToggleRow(
                title = stringResource(R.string.brightness_slider),
                checked = tileRepository.isBrightnessVisible.value,
                onCheckedChange = { tileRepository.setBrightnessEnabled(it) }
            )

            SettingToggleRow(
                title = stringResource(R.string.fps_graph),
                checked = tileRepository.isFpsGraphVisible.value,
                onCheckedChange = { tileRepository.setFpsGraphEnabled(it) }
            )

            SettingToggleRow(
                title = stringResource(R.string.music_player_enabled_title),
                checked = tileRepository.isMusicPlayerVisible.value,
                onCheckedChange = { tileRepository.setMusicPlayerEnabled(it) }
            )

            SettingToggleRow(
                title = stringResource(R.string.quick_start_apps_title),
                checked = tileRepository.isQuickStartAppsVisible.value,
                onCheckedChange = { tileRepository.setQuickStartAppsEnabled(it) }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            stringResource(R.string.selected_tiles),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )

        Spacer(modifier = Modifier.height(8.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    activeGridOffset = coords.positionInRoot()
                }
                .dragAndDropActiveGrid(
                    contentOffset = { activeGridOffset },
                    dragDropState = dragDropState,
                ) { ids ->
                    dragDropState.draggedTile?.let { dragged ->
                        if (dragDropState.dragType == DragType.Add) {
                            availableList.removeAll { it.id == dragged.id }
                        }
                    }
                    tileRepository.updateTileSelection(ids)
                },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val tiles = dragDropState.tiles
            val rows = tiles.chunked(4)
            rows.forEachIndexed { rowIndex, rowTiles ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowTiles.forEachIndexed { colIndex, tile ->
                        val index = rowIndex * 4 + colIndex
                        val isBeingDragged = dragDropState.isMoving(tile.id)

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(80.dp)
                                .onGloballyPositioned { coords ->
                                    val posInRoot = coords.positionInRoot()
                                    val relativeOffset = posInRoot - activeGridOffset
                                    dragDropState.updateItemPosition(
                                        tile.id,
                                        index,
                                        IntOffset(relativeOffset.x.toInt(), relativeOffset.y.toInt()),
                                        coords.size,
                                    )
                                }
                        ) {
                            if (isBeingDragged) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(
                                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.3f)
                                        )
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .dragAndDropTileSource(tile, dragDropState, DragType.Move)
                                ) {
                                    EditorGameTile(
                                        label = tile.label,
                                        icon = tile.icon,
                                        iconDrawable = tile.iconDrawable,
                                        isMonochromeIcon = tile.isMonochromeIcon,
                                        isAdded = true,
                                        onAction = {
                                            val removed = dragDropState.removeTile(tile.id)
                                            if (removed != null) {
                                                availableList.add(removed)
                                                tileRepository.updateTileSelection(dragDropState.tileIds())
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                    repeat(4 - rowTiles.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
            if (tiles.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(80.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.drag_tiles_here),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            stringResource(R.string.available_tiles),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )

        Spacer(modifier = Modifier.height(8.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .dragAndDropAvailableZone(dragDropState) { id ->
                    val removed = dragDropState.removeTile(id)
                    if (removed != null) {
                        availableList.add(removed)
                        tileRepository.updateTileSelection(dragDropState.tileIds())
                    }
                },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val categorySections = listOf(
                TileCategory.GAMING to R.string.tile_category_gaming,
                TileCategory.EXTERNAL to R.string.tile_category_external,
                TileCategory.DISPLAY_AUDIO to R.string.tile_category_display_audio,
                TileCategory.SYSTEM to R.string.tile_category_system,
            )
            categorySections.forEach { (category, titleRes) ->
                val sectionTiles = availableList.filter { it.category == category }
                if (sectionTiles.isNotEmpty()) {
                    Text(
                        text = stringResource(titleRes),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, start = 2.dp),
                    )
                    sectionTiles.chunked(4).forEach { rowTiles ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowTiles.forEach { tile ->
                                val isBeingDragged = dragDropState.isMoving(tile.id)

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(80.dp)
                                        .graphicsLayer { alpha = if (isBeingDragged) 0.3f else 1f }
                                        .dragAndDropAvailableTileSource(tile, dragDropState)
                                ) {
                                    EditorGameTile(
                                        label = tile.label,
                                        icon = tile.icon,
                                        iconDrawable = tile.iconDrawable,
                                        isMonochromeIcon = tile.isMonochromeIcon,
                                        isAdded = false,
                                        onAction = {
                                            availableList.remove(tile)
                                            dragDropState.addTile(tile)
                                            tileRepository.updateTileSelection(dragDropState.tileIds())
                                        },
                                    )
                                }
                            }
                            repeat(4 - rowTiles.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            if (availableList.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(80.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.all_tiles_added),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun rememberTileIconPainter(drawable: Drawable?): Painter? {
    if (drawable == null) return null
    val sizePx = with(LocalDensity.current) { 24.dp.roundToPx().coerceAtLeast(48) }
    return remember(drawable, sizePx) {
        runCatching {
            val bmpDrawable = drawable as? android.graphics.drawable.BitmapDrawable
            val existingBmp = bmpDrawable?.bitmap
            if (existingBmp != null && !existingBmp.isRecycled) {
                BitmapPainter(existingBmp.asImageBitmap())
            } else {
                val copy = drawable.constantState?.newDrawable()?.mutate() ?: drawable.mutate()
                BitmapPainter(copy.toBitmap(width = sizePx, height = sizePx).asImageBitmap())
            }
        }.getOrNull()
    }
}

@Composable
fun EditorGameTile(
    label: String,
    icon: Int,
    iconDrawable: Drawable? = null,
    isMonochromeIcon: Boolean = true,
    isAdded: Boolean,
    onAction: () -> Unit,
) {
    val drawablePainter = rememberTileIconPainter(iconDrawable)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceBright)
                    .clickable { onAction() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = drawablePainter ?: painterResource(icon),
                    contentDescription = label,
                    tint = if (drawablePainter != null && !isMonochromeIcon) {
                        Color.Unspecified
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.size(22.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(18.dp)
                    .align(Alignment.TopEnd)
                    .offset(x = 2.dp, y = (-2).dp)
                    .clip(CircleShape)
                    .background(
                        if (isAdded) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary
                    )
                    .clickable { onAction() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (isAdded) Icons.Rounded.Remove else Icons.Rounded.Add,
                    contentDescription = null,
                    tint = if (isAdded) MaterialTheme.colorScheme.onError
                    else MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(12.dp),
                )
            }
        }

        Text(
            text = label,
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.width(70.dp).basicMarquee(),
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun SettingToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
fun TileButton(
    tile: TileAction,
    onTrigger: () -> Unit = { tile.toggle() },
    modifier: Modifier = Modifier,
) {
    val isEnabled by tile.observeEnabled()
    val isAvailable by tile.observeAvailable()
    val liveLabel by tile.observeLabel()
    val liveIcon by tile.observeIcon()
    val liveDrawable by tile.observeIconDrawable()
    val isMonochrome by tile.observeMonochromeIcon()
    val drawablePainter = rememberTileIconPainter(liveDrawable)

    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val targetCorner = when {
        isPressed && isAvailable -> 10.dp
        isEnabled && isAvailable -> 14.dp
        else -> 24.dp
    }
    val cornerRadius by animateDpAsState(
        targetValue = targetCorner,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "tile_shape_morph",
    )
    val bgColor by animateColorAsState(
        targetValue = if (isEnabled && isAvailable) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceBright
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "tile_bg_color",
    )
    val fgColor by animateColorAsState(
        targetValue = if (isEnabled && isAvailable) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "tile_fg_color",
    )
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed && isAvailable) 0.92f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "press_scale",
    )
    val tileShape = RoundedCornerShape(cornerRadius)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
                alpha = if (isAvailable) 1f else 0.38f
            }
            .height(80.dp),
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(tileShape)
                .background(bgColor)
                .clickable(
                    enabled = isAvailable,
                    interactionSource = interactionSource,
                    indication = null,
                ) { onTrigger() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = drawablePainter ?: painterResource(liveIcon),
                contentDescription = liveLabel,
                tint = if (drawablePainter != null && !isMonochrome) Color.Unspecified else fgColor,
                modifier = Modifier.size(22.dp),
            )
        }
        Text(
            text = liveLabel,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (isEnabled && isAvailable) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (isEnabled && isAvailable) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .width(64.dp)
                .basicMarquee(),
        )
    }
}

@Composable
fun BrightnessSlider(interactor: BrightnessInteractor) {
    val brightnessInfo by interactor.brightnessInfo.collectAsState()
    val isAuto by interactor.isAuto.collectAsState()

    var sliderPosition by remember { mutableFloatStateOf(0.5f) }
    var userIsAdjusting by remember { mutableStateOf(false) }

    val targetSliderPosition = remember(brightnessInfo) {
        brightnessInfo?.let { info ->
            val gamma = convertLinearToGammaFloat(
                info.brightness,
                info.brightnessMinimum,
                info.brightnessMaximum
            )
            getPercentage(
                gamma.toDouble(),
                GAMMA_SPACE_MIN.toFloat(),
                GAMMA_SPACE_MAX.toFloat()
            ).toFloat()
        } ?: 0.5f
    }

    LaunchedEffect(targetSliderPosition) {
        if (!userIsAdjusting) {
            sliderPosition = targetSliderPosition
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow { sliderPosition }
            .distinctUntilChanged()
            .collectLatest { value ->
                if (userIsAdjusting) {
                    interactor.onUserInteracted()
                    interactor.setBrightness(value)
                    delay(100)
                }
            }
    }

    Row {
        Slider(
            value = sliderPosition,
            onValueChange = { newValue ->
                userIsAdjusting = true
                sliderPosition = newValue
                interactor.onUserInteracted()
                interactor.setBrightness(newValue)
            },
            onValueChangeFinished = {
                userIsAdjusting = false
            },
            enabled = true,
            valueRange = 0f..1f,
            modifier = Modifier.weight(1f)
        )

        IconButton(
            onClick = { interactor.toggleAutoMode() },
            enabled = brightnessInfo != null,
            modifier = Modifier.padding(start = 8.dp)
        ) {
            Icon(
                painter =
                    if (isAuto == true)
                        painterResource(R.drawable.materialsymbols_ic_brightness_auto_rounded_filled)
                    else
                        painterResource(R.drawable.materialsymbols_ic_brightness_7_rounded_filled),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
fun BatteryIndicator(
    batteryLevel: Int,
    modifier: Modifier = Modifier
) {
    val icon = when {
        batteryLevel >= 90 -> painterResource(R.drawable.materialsymbols_ic_battery_android_full_rounded_filled)
        batteryLevel >= 70 -> painterResource(R.drawable.materialsymbols_ic_battery_android_4_rounded_filled)
        batteryLevel >= 50 -> painterResource(R.drawable.materialsymbols_ic_battery_android_3_rounded_filled)
        batteryLevel >= 30 -> painterResource(R.drawable.materialsymbols_ic_battery_android_2_rounded_filled)
        batteryLevel >= 10 -> painterResource(R.drawable.materialsymbols_ic_battery_android_1_rounded_filled)
        else -> painterResource(R.drawable.materialsymbols_ic_battery_android_0_rounded_filled)
    }

    val batteryText = "$batteryLevel%"

    InfoItem(
        icon = icon,
        value = batteryText
    )
}

@Composable
fun FpsGraph(
    modifier: Modifier = Modifier,
    interactor: FpsInteractor
) {
    val fpsHistory by interactor.fpsHistory.collectAsState(initial = emptyList())
    val maxFps by interactor.dynamicMaxFps.collectAsState()
    
    val graphData = remember(fpsHistory, maxFps) {
        if (fpsHistory.isNotEmpty()) {
            val minFps = fpsHistory.minOrNull() ?: 0f
            val avgFps = fpsHistory.average().toFloat()
            val maxFpsSeen = fpsHistory.maxOrNull() ?: 0f
            val clampedMaxFps = maxFps.takeIf { it > 0f } ?: 60f
            val fpsColor = when {
                avgFps >= clampedMaxFps * 0.9f -> Color(0xFF4CAF50)
                avgFps >= clampedMaxFps * 0.75f -> Color(0xFFFFA000)
                else -> Color(0xFFD32F2F)
            }
            Triple(Triple(minFps, avgFps, maxFpsSeen), clampedMaxFps, fpsColor)
        } else {
            Triple(Triple(0f, 0f, 0f), 60f, Color.Gray)
        }
    }
    
    val normalizedPoints = remember(fpsHistory, graphData.second) {
        val clampedMaxFps = graphData.second
        val mapped = fpsHistory.map { fps -> (fps / clampedMaxFps).coerceIn(0f, 1f) }
        if (mapped.size == 1) listOf(mapped[0], mapped[0]) else mapped
    }
    
    Box(
        modifier = modifier
            .height(50.dp)
            .fillMaxWidth()
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (normalizedPoints.isNotEmpty() && normalizedPoints.size > 1) {
                val width = size.width
                val height = size.height
                val stepX = width / (normalizedPoints.size - 1)
                
                val path = Path().apply {
                    moveTo(0f, height)
                    
                    lineTo(0f, height - (normalizedPoints[0] * height))
                    
                    for (i in 1 until normalizedPoints.size) {
                        val currentX = i * stepX
                        val currentY = height - (normalizedPoints[i] * height)
                        
                        if (i == 1) {
                            lineTo(currentX, currentY)
                        } else {
                            val prevX = (i - 1) * stepX
                            val prevY = height - (normalizedPoints[i - 1] * height)
                            val controlX = (prevX + currentX) / 2f
                            val controlY = (prevY + currentY) / 2f
                            
                            quadraticBezierTo(controlX, controlY, currentX, currentY)
                        }
                    }
                    
                    lineTo(width, height)
                    close()
                }
                
                val gradient = Brush.verticalGradient(
                    colors = listOf(
                        graphData.third.copy(alpha = 0.6f),
                        graphData.third.copy(alpha = 0.1f)
                    ),
                    startY = 0f,
                    endY = height
                )
                
                drawPath(
                    path = path,
                    brush = gradient
                )
                
                val linePath = Path().apply {
                    moveTo(0f, height - (normalizedPoints[0] * height))
                    for (i in 1 until normalizedPoints.size) {
                        val currentX = i * stepX
                        val currentY = height - (normalizedPoints[i] * height)
                        if (i == 1) {
                            lineTo(currentX, currentY)
                        } else {
                            val prevX = (i - 1) * stepX
                            val prevY = height - (normalizedPoints[i - 1] * height)
                            val controlX = (prevX + currentX) / 2f
                            val controlY = (prevY + currentY) / 2f
                            quadraticBezierTo(controlX, controlY, currentX, currentY)
                        }
                    }
                }
                
                drawPath(
                    path = linePath,
                    color = graphData.third,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        }
        
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val (minFps, avgFps, maxFpsSeen) = graphData.first
            Text(
                text = stringResource(R.string.fps_stats, minFps.toInt(), avgFps.toInt(), maxFpsSeen.toInt()),
                color = graphData.third,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp)
            )
        }
    }
}

@Composable
fun GameModeSelector(
    selectedMode: GameMode,
    onModeSelected: (GameMode) -> Unit
) {
    val modes = GameMode.values()
    val haptic = LocalHapticFeedback.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        modes.forEach { mode ->
            val isSelected = mode == selectedMode

            val color = when (mode) {
                GameMode.Performance -> Color(0xFFD32F2F)
                GameMode.PowerSave -> Color(0xFF388E3C)
                GameMode.Balanced -> Color(0xFFEF6C00)
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(color.copy(alpha = if (isSelected) 0.4f else 0.2f))
                    .clickable {
                        if (!isSelected) {
                            onModeSelected(mode)
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = mode.icon,
                    contentDescription = mode.displayName,
                    tint = color.copy(alpha = if (isSelected) 1f else 0.4f),
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

@Composable
fun QuickStartAppSidebar(
    apps: List<AppInfo>,
    targetHeight: Dp = Dp.Unspecified,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    isEditingApps: Boolean = false,
    onToggleEditApps: () -> Unit = {},
    onLongPressApp: () -> Unit = {},
    onAppLaunched: () -> Unit = {},
) {
    val scrollState = rememberScrollState()
    val hasApps = apps.isNotEmpty()
    val hasMaxHeightCap = hasApps && targetHeight != Dp.Unspecified && targetHeight > 56.dp
    val maxSidebarHeight = if (hasMaxHeightCap) targetHeight.coerceAtLeast(124.dp) else Dp.Unspecified
    val heightModifier = if (hasMaxHeightCap) {
        Modifier
            .heightIn(max = maxSidebarHeight)
            .wrapContentHeight()
    } else {
        Modifier.wrapContentHeight()
    }

    Card(
        modifier = Modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .width(56.dp)
            .then(heightModifier),
        shape = RoundedCornerShape(28.dp),
        elevation = CardDefaults.cardElevation(),
        colors = CardDefaults.cardColors(
            containerColor = containerColor
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (hasApps) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (hasMaxHeightCap) {
                                Modifier
                                    .weight(1f, fill = false)
                                    .verticalScroll(scrollState)
                            } else {
                                Modifier
                            }
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    apps.forEach { app ->
                        key(app.packageName) {
                            QuickStartAppIcon(
                                appInfo = app,
                                onLongPress = onLongPressApp,
                                onLaunched = onAppLaunched,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .width(24.dp)
                        .height(1.5.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f))
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        if (isEditingApps) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surface
                    )
                    .clickable(onClick = onToggleEditApps),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isEditingApps) Icons.Rounded.Check else Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.quick_start_apps_title),
                    tint = if (isEditingApps) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun QuickStartAppsEditPanel(
    selectedCsv: String,
    activeGamePackage: String?,
    maxHeight: Dp,
    onSelectionChanged: (String) -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var installedApps by remember { mutableStateOf<List<AppInfo>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    val selectedList = remember(selectedCsv) {
        selectedCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }
    val selectedSet = remember(selectedList) { selectedList.toSet() }

    LaunchedEffect(activeGamePackage) {
        val loaded = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
                .mapNotNull { ri ->
                    val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg == context.packageName || pkg == activeGamePackage) return@mapNotNull null
                    runCatching {
                        val info = pm.getApplicationInfo(
                            pkg,
                            PackageManager.ApplicationInfoFlags.of(0),
                        )
                        AppInfo(
                            name = pm.getApplicationLabel(info).toString(),
                            icon = pm.getApplicationIcon(info),
                            packageName = pkg,
                        )
                    }.getOrNull()
                }
                .distinctBy { it.packageName }
                .sortedBy { it.name.lowercase() }
        }
        installedApps = loaded
        isLoading = false
    }

    val initialSelectedOnOpen = remember { selectedSet }
    val filteredApps = remember(installedApps, searchQuery, initialSelectedOnOpen) {
        val q = searchQuery.trim().lowercase()
        val base = if (q.isEmpty()) {
            installedApps
        } else {
            installedApps.filter {
                it.name.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
        val (pinned, rest) = base.partition { it.packageName in initialSelectedOnOpen }
        pinned + rest
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .padding(top = 4.dp, start = 12.dp, end = 12.dp, bottom = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                )
            }
            Text(
                text = stringResource(R.string.quick_start_apps_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = {
                Text(
                    text = stringResource(R.string.search_apps),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
        )

        if (isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                filteredApps.forEach { app ->
                    val isSelected = app.packageName in selectedSet
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.secondaryContainer
                                else MaterialTheme.colorScheme.surface
                            )
                            .clickable {
                                val next = if (isSelected) {
                                    selectedList.filterNot { it == app.packageName }
                                } else {
                                    selectedList + app.packageName
                                }
                                onSelectionChanged(next.joinToString(","))
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Image(
                            painter = rememberDrawablePainter(app.icon),
                            contentDescription = app.name,
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = app.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun rememberCurrentTime(): String {
    val context = LocalContext.current
    var currentTime by remember(context) {
        mutableStateOf(DateFormat.getTimeFormat(context).format(Date()))
    }

    DisposableEffect(context) {
        fun updateTime() {
            currentTime = DateFormat.getTimeFormat(context).format(Date())
        }

        updateTime()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                updateTime()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_LOCALE_CHANGED)
        }
        context.registerReceiver(receiver, filter)

        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                updateTime()
            }
        }
        context.contentResolver.registerContentObserver(
            Settings.System.getUriFor(Settings.System.TIME_12_24),
            false,
            observer,
        )

        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
    }

    return currentTime
}

private val drawablePainterCache = LruCache<Int, Painter>(100)

@Composable
fun rememberDrawablePainter(drawable: Drawable?): Painter {
    return remember(drawable?.hashCode()) {
        drawable?.let {
            val key = it.hashCode()
            drawablePainterCache.get(key) ?: run {
                val painter = it.toPainter()
                drawablePainterCache.put(key, painter)
                painter
            }
        } ?: ColorPainter(Color.Gray)
    }
}

fun Drawable.toPainter(): Painter {
    return BitmapPainter(this.toBitmap().asImageBitmap())
}

@Composable
fun QuickStartAppIcon(
    appInfo: AppInfo,
    onLongPress: (() -> Unit)? = null,
    onLaunched: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val painter = rememberDrawablePainter(appInfo.icon)
    val haptic = LocalHapticFeedback.current
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .combinedClickable(
                onClick = {
                    launchAppInFreeformMode(appInfo.packageName)
                    onLaunched()
                },
                onLongClick = onLongPress?.let { callback ->
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        callback()
                    }
                },
            ),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painter,
            contentDescription = appInfo.name,
            modifier = Modifier.size(40.dp)
        )
    }
}

fun launchAppInFreeformMode(packageName: String) {
    FreeformLauncher.launch(packageName)
}

@Composable
fun rememberBatteryInfo(): BatteryInfo {
    val context = LocalContext.current
    val batteryInfo = remember { mutableStateOf(BatteryInfo()) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                intent?.let {
                    val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    val percentage = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
                    
                    val tempTenths = it.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
                    val tempCelsius = tempTenths / 10f
                    
                    batteryInfo.value = BatteryInfo(
                        level = percentage,
                        temperatureC = tempCelsius
                    )
                }
            }
        }
        
        val intentFilter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_BATTERY_LOW)
            addAction(Intent.ACTION_BATTERY_OKAY)
        }
        
        context.registerReceiver(receiver, intentFilter)
        
        val batteryStatus: Intent? = context.registerReceiver(null, intentFilter)
        batteryStatus?.let { intent ->
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val percentage = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
            val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
            val tempCelsius = tempTenths / 10f
            
            batteryInfo.value = BatteryInfo(
                level = percentage,
                temperatureC = tempCelsius
            )
        }
        
        onDispose {
            context.unregisterReceiver(receiver)
        }
    }
    
    return batteryInfo.value
}

private fun getPercentage(value: Double, min: Float, max: Float): Double {
    return ((value - min) / (max - min)).coerceIn(0.0, 1.0)
}

enum class GameMode(val displayName: String, val icon: ImageVector) {
    Balanced("Balanced", Icons.Filled.SportsEsports),
    PowerSave("Power Save", Icons.Filled.EnergySavingsLeaf),
    Performance("Performance", Icons.Filled.ElectricBolt)
}

fun GameMode.toSystemGameMode(): Int = when (this) {
    GameMode.Balanced -> GameManager.GAME_MODE_STANDARD
    GameMode.PowerSave -> GameManager.GAME_MODE_BATTERY
    GameMode.Performance -> GameManager.GAME_MODE_PERFORMANCE
}

fun fromSystemGameMode(value: Int): GameMode = when (value) {
    GameManager.GAME_MODE_PERFORMANCE -> GameMode.Performance
    GameManager.GAME_MODE_BATTERY -> GameMode.PowerSave
    else -> GameMode.Balanced
}

data class AppInfo(
    val name: String,
    val icon: Drawable,
    val packageName: String
)

data class BatteryInfo(
    val level: Int = -1,
    val temperatureC: Float = 0f
)

@Composable
fun CrosshairSettingsCard(
    appSettings: AppSettings,
    modifier: Modifier = Modifier
) {
    var crosshairStyle by remember { mutableStateOf(appSettings.crosshairStyle) }
    var crosshairSize by remember { mutableStateOf(appSettings.crosshairSize) }
    var crosshairColor by remember { mutableStateOf(appSettings.crosshairColor) }
    var crosshairOpacity by remember { mutableStateOf(appSettings.crosshairOpacity) }
    var crosshairOffsetX by remember { mutableStateOf(appSettings.crosshairOffsetX) }
    var crosshairOffsetY by remember { mutableStateOf(appSettings.crosshairOffsetY) }
    var isExpanded by remember { mutableStateOf(false) }

    val presetColors = listOf(
        0xFF00FF00.toInt() to Color(0xFF00FF00), // Green
        0xFFFF0000.toInt() to Color(0xFFFF0000), // Red
        0xFF00FFFF.toInt() to Color(0xFF00FFFF), // Cyan
        0xFFFFFF00.toInt() to Color(0xFFFFFF00), // Yellow
        0xFFFFFFFF.toInt() to Color(0xFFFFFFFF), // White
        0xFF2196F3.toInt() to Color(0xFF2196F3)  // Blue
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { isExpanded = !isExpanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Crosshair Settings",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Icon(
                painter = painterResource(R.drawable.ic_arrow_left),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(20.dp)
                    .rotate(if (isExpanded) 90f else 270f)
            )
        }

        AnimatedVisibility(
            visible = isExpanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Style",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val styles = listOf(
                    1 to R.drawable.crosshair_style_1,
                    2 to R.drawable.crosshair_style_2,
                    3 to R.drawable.crosshair_style_3,
                    4 to R.drawable.crosshair_style_4,
                    5 to R.drawable.crosshair_style_5,
                    6 to R.drawable.crosshair_style_6,
                    7 to R.drawable.crosshair_style_7,
                    8 to R.drawable.crosshair_style_8
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    styles.chunked(4).forEach { rowStyles ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowStyles.forEach { (index, resId) ->
                                val isSelected = crosshairStyle == index
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                            else MaterialTheme.colorScheme.surfaceContainerHighest
                                        )
                                        .border(
                                            width = 2.dp,
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                            shape = RoundedCornerShape(8.dp)
                                        )
                                        .clickable {
                                            appSettings.crosshairStyle = index
                                            crosshairStyle = index
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        painter = painterResource(resId),
                                        contentDescription = "Style $index",
                                        tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Text(
                    text = "Color",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start)
                ) {
                    presetColors.forEach { (colorVal, composeColor) ->
                        val isSelected = crosshairColor == colorVal
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(composeColor)
                                .border(
                                    width = 2.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                    shape = CircleShape
                                )
                                .clickable {
                                    appSettings.crosshairColor = colorVal
                                    crosshairColor = colorVal
                                }
                        )
                    }
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Size",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${crosshairSize}dp",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Slider(
                        value = crosshairSize.toFloat(),
                        onValueChange = {
                            val rounded = it.roundToInt()
                            appSettings.crosshairSize = rounded
                            crosshairSize = rounded
                        },
                        valueRange = 24f..64f,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Opacity",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${(crosshairOpacity * 100).roundToInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Slider(
                        value = crosshairOpacity,
                        onValueChange = {
                            appSettings.crosshairOpacity = it
                            crosshairOpacity = it
                        },
                        valueRange = 0.2f..1f,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Position Tuning",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (crosshairOffsetX != 0 || crosshairOffsetY != 0) {
                            Text(
                                text = "Reset",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.clickable {
                                    appSettings.crosshairOffsetX = 0
                                    appSettings.crosshairOffsetY = 0
                                    crosshairOffsetX = 0
                                    crosshairOffsetY = 0
                                }
                            )
                        }
                    }

                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "X Offset",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "${if (crosshairOffsetX > 0) "+" else ""}${crosshairOffsetX}dp",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Slider(
                            value = crosshairOffsetX.toFloat(),
                            onValueChange = {
                                val rounded = it.roundToInt()
                                appSettings.crosshairOffsetX = rounded
                                crosshairOffsetX = rounded
                            },
                            valueRange = -100f..100f,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Y Offset",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "${if (crosshairOffsetY > 0) "+" else ""}${crosshairOffsetY}dp",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Slider(
                            value = crosshairOffsetY.toFloat(),
                            onValueChange = {
                                val rounded = it.roundToInt()
                                appSettings.crosshairOffsetY = rounded
                                crosshairOffsetY = rounded
                            },
                            valueRange = -100f..100f,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

private data class MediaPaletteColors(
    val accent: Color,
    val onAccent: Color,
    val backdrop: Color,
)

private fun extractMediaPalette(
    bitmap: android.graphics.Bitmap,
    fallbackAccent: Color,
    fallbackBackdrop: Color,
): MediaPaletteColors {
    val palette = Palette.from(bitmap).maximumColorCount(16).generate()
    val seedRgb = palette.lightVibrantSwatch?.rgb
        ?: palette.vibrantSwatch?.rgb
        ?: palette.lightMutedSwatch?.rgb
        ?: palette.dominantSwatch?.rgb
    val accent = if (seedRgb != null) {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(seedRgb, hsl)
        hsl[1] = hsl[1].coerceIn(0.35f, 0.85f)
        hsl[2] = hsl[2].coerceIn(0.74f, 0.86f)
        Color(ColorUtils.HSLToColor(hsl))
    } else {
        fallbackAccent
    }
    val onAccent = if (seedRgb != null) {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(seedRgb, hsl)
        hsl[1] = hsl[1].coerceIn(0.35f, 0.75f)
        hsl[2] = 0.14f
        Color(ColorUtils.HSLToColor(hsl))
    } else {
        Color(0xFF141318)
    }
    val bgSeed = palette.darkVibrantSwatch?.rgb
        ?: palette.darkMutedSwatch?.rgb
        ?: seedRgb
    val backdrop = if (bgSeed != null) {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(bgSeed, hsl)
        hsl[1] = hsl[1].coerceIn(0.20f, 0.55f)
        hsl[2] = hsl[2].coerceIn(0.11f, 0.17f)
        Color(ColorUtils.HSLToColor(hsl))
    } else {
        fallbackBackdrop
    }
    return MediaPaletteColors(accent = accent, onAccent = onAccent, backdrop = backdrop)
}

private val SkipPreviousVector: ImageVector by lazy {
    ImageVector.Builder(
        name = "SkipPrevious",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(6f, 6f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(12f)
            horizontalLineTo(6f)
            close()
            moveTo(9.5f, 12f)
            lineToRelative(8.5f, 6f)
            verticalLineTo(6f)
            close()
        }
    }.build()
}

private val SkipNextVector: ImageVector by lazy {
    ImageVector.Builder(
        name = "SkipNext",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(6f, 18f)
            lineToRelative(8.5f, -6f)
            lineTo(6f, 6f)
            verticalLineToRelative(12f)
            close()
            moveTo(16f, 6f)
            verticalLineToRelative(12f)
            horizontalLineToRelative(2f)
            verticalLineTo(6f)
            horizontalLineToRelative(-2f)
            close()
        }
    }.build()
}

private fun formatMediaDuration(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MusicPlayerCard(
    musicController: MusicController,
    modifier: Modifier = Modifier,
    onDismissPanel: () -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current

    val trackTitle by remember { musicController.trackTitle }
    val artistName by remember { musicController.artistName }
    val isPlaying by remember { musicController.isPlaying }
    val hasActiveMedia by remember { musicController.hasActiveMedia }
    val albumArt by remember { musicController.albumArt }
    val activeApp by remember { musicController.activeApp }
    val activePackage by remember { musicController.activePackage }
    val activeAppIcon by remember { musicController.activeAppIcon }
    val durationMs by remember { musicController.durationMs }
    val basePositionMs by remember { musicController.positionMs }
    val canSeek by remember { musicController.canSeek }

    var seekExpanded by remember { mutableStateOf(false) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }
    var livePositionMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(hasActiveMedia, durationMs) {
        if (!hasActiveMedia || durationMs <= 0L) {
            seekExpanded = false
        }
    }

    LaunchedEffect(hasActiveMedia, isPlaying, durationMs, basePositionMs) {
        livePositionMs = musicController.currentPositionMs()
        if (hasActiveMedia && isPlaying && durationMs > 0L) {
            while (isActive) {
                delay(500L)
                if (!isScrubbing) {
                    livePositionMs = musicController.currentPositionMs()
                }
            }
        }
    }

    val defaultAccent = MaterialTheme.colorScheme.primary
    val defaultOnAccent = MaterialTheme.colorScheme.onPrimary
    val defaultBackdrop = MaterialTheme.colorScheme.surfaceVariant

    var paletteColors by remember {
        mutableStateOf(MediaPaletteColors(defaultAccent, defaultOnAccent, defaultBackdrop))
    }

    LaunchedEffect(albumArt, defaultAccent, defaultOnAccent, defaultBackdrop) {
        val bmp = albumArt
        paletteColors = if (bmp != null && !bmp.isRecycled) {
            withContext(Dispatchers.Default) {
                runCatching { extractMediaPalette(bmp, defaultAccent, defaultBackdrop) }
                    .getOrDefault(MediaPaletteColors(defaultAccent, defaultOnAccent, defaultBackdrop))
            }
        } else {
            MediaPaletteColors(defaultAccent, defaultOnAccent, defaultBackdrop)
        }
    }

    val accentColor by animateColorAsState(
        targetValue = if (hasActiveMedia && albumArt != null) paletteColors.accent else defaultAccent,
        animationSpec = tween(280),
        label = "mediaAccent",
    )
    val onAccentColor by animateColorAsState(
        targetValue = if (hasActiveMedia && albumArt != null) paletteColors.onAccent else defaultOnAccent,
        animationSpec = tween(280),
        label = "mediaOnAccent",
    )
    val backdropColor by animateColorAsState(
        targetValue = if (hasActiveMedia && albumArt != null) paletteColors.backdrop else defaultBackdrop,
        animationSpec = tween(280),
        label = "mediaBackdrop",
    )

    val playButtonCorner by animateDpAsState(
        targetValue = if (isPlaying) 12.dp else 18.dp,
        animationSpec = spring(
            dampingRatio = 0.65f,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "playMorphCorner",
    )

    val displayTitle = if (hasActiveMedia) trackTitle else stringResource(R.string.no_music_playing)
    val displayArtist = when {
        !hasActiveMedia -> stringResource(R.string.tap_to_play)
        !seekExpanded && !activeApp.isNullOrBlank() && artistName != "Unknown Artist" ->
            "$artistName · $activeApp"
        !activeApp.isNullOrBlank() && artistName == "Unknown Artist" -> activeApp!!
        else -> artistName
    }

    val progressFraction = remember(livePositionMs, durationMs, isScrubbing, scrubFraction) {
        if (durationMs <= 0L) 0f
        else if (isScrubbing) scrubFraction.coerceIn(0f, 1f)
        else (livePositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }
    val displayedPositionMs = if (isScrubbing && durationMs > 0L) {
        (scrubFraction * durationMs).toLong().coerceIn(0L, durationMs)
    } else {
        livePositionMs
    }

    val cardShape = RoundedCornerShape(16.dp)
    val hasArtwork = hasActiveMedia && albumArt != null
    val titleColor = if (hasArtwork) Color.White else MaterialTheme.colorScheme.onSurface
    val subtitleColor = if (hasArtwork) {
        Color.White.copy(alpha = 0.74f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val transportTint = if (hasArtwork) Color.White else MaterialTheme.colorScheme.onSurface

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(backdropColor)
            .border(
                width = 1.dp,
                color = if (hasArtwork) accentColor.copy(alpha = 0.32f)
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                shape = cardShape,
            ),
    ) {
        if (hasArtwork && albumArt != null) {
            val artBitmap = remember(albumArt) { albumArt!!.asImageBitmap() }
            Image(
                bitmap = artBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = 0.28f },
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                backdropColor.copy(alpha = 0.88f),
                                backdropColor.copy(alpha = 0.74f),
                                backdropColor.copy(alpha = 0.84f),
                            )
                        )
                    ),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 10.dp,
                    end = 10.dp,
                    top = 10.dp,
                    bottom = if (!seekExpanded && hasActiveMedia && durationMs > 0L) 7.dp else 10.dp,
                ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            val pkg = activePackage
                            if (!pkg.isNullOrBlank()) {
                                launchAppInFreeformMode(pkg)
                                onDismissPanel()
                            } else {
                                musicController.togglePlayPause()
                            }
                        },
                ) {
                    if (albumArt != null) {
                        val thumbBitmap = remember(albumArt) { albumArt!!.asImageBitmap() }
                        Image(
                            bitmap = thumbBitmap,
                            contentDescription = "Album Art",
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(12.dp)),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(12.dp))
                                .background(accentColor.copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_music_note),
                                contentDescription = "No Art",
                                tint = accentColor,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    if (activeAppIcon != null) {
                        val appIconBitmap = remember(activeAppIcon) {
                            activeAppIcon!!.toBitmap(28, 28).asImageBitmap()
                        }
                        Box(
                            modifier = Modifier
                                .size(17.dp)
                                .align(Alignment.BottomEnd)
                                .offset(x = 3.dp, y = 3.dp)
                                .clip(CircleShape)
                                .background(backdropColor)
                                .padding(1.5.dp),
                        ) {
                            Image(
                                bitmap = appIconBitmap,
                                contentDescription = "App Icon",
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (hasActiveMedia && durationMs > 0L) {
                                seekExpanded = !seekExpanded
                            } else {
                                musicController.togglePlayPause()
                            }
                        }
                        .padding(end = 6.dp, top = 2.dp, bottom = 2.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = titleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (isPlaying) Modifier.basicMarquee() else Modifier,
                    )
                    Text(
                        text = displayArtist,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = subtitleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable { musicController.skipToPrevious() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = SkipPreviousVector,
                            contentDescription = "Previous",
                            tint = transportTint.copy(alpha = 0.90f),
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(playButtonCorner))
                            .background(accentColor)
                            .clickable { musicController.togglePlayPause() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(
                                if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                            ),
                            contentDescription = "Play/Pause",
                            tint = onAccentColor,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable { musicController.skipToNext() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = SkipNextVector,
                            contentDescription = "Next",
                            tint = transportTint.copy(alpha = 0.90f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = seekExpanded && hasActiveMedia && durationMs > 0L,
                enter = expandVertically(animationSpec = tween(200)) + fadeIn(tween(180)),
                exit = shrinkVertically(animationSpec = tween(180)) + fadeOut(tween(140)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = formatMediaDuration(displayedPositionMs),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = subtitleColor,
                    )

                    MediaSplitTrackSeekBar(
                        progress = progressFraction,
                        accentColor = accentColor,
                        thumbColor = titleColor,
                        inactiveColor = transportTint.copy(alpha = 0.22f),
                        enabled = canSeek,
                        onScrubStart = { fraction ->
                            isScrubbing = true
                            scrubFraction = fraction
                        },
                        onScrubChange = { fraction ->
                            scrubFraction = fraction
                        },
                        onScrubEnd = { fraction ->
                            val target = (fraction * durationMs).toLong().coerceIn(0L, durationMs)
                            livePositionMs = target
                            isScrubbing = false
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            musicController.seekTo(target)
                        },
                        onScrubCancel = {
                            isScrubbing = false
                        },
                        modifier = Modifier.weight(1f),
                    )

                    Text(
                        text = formatMediaDuration(durationMs),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = subtitleColor,
                    )
                }
            }

            if (!seekExpanded && hasActiveMedia && durationMs > 0L) {
                Spacer(modifier = Modifier.height(7.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp)
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(transportTint.copy(alpha = 0.16f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progressFraction)
                            .clip(CircleShape)
                            .background(accentColor),
                    )
                }
            }
        }
    }
}

@Composable
private fun MediaSplitTrackSeekBar(
    progress: Float,
    accentColor: Color,
    thumbColor: Color,
    inactiveColor: Color,
    enabled: Boolean,
    onScrubStart: (Float) -> Unit,
    onScrubChange: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
    onScrubCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentProgress by rememberUpdatedState(progress.coerceIn(0f, 1f))
    var latestDragFraction by remember { mutableFloatStateOf(progress.coerceIn(0f, 1f)) }

    Canvas(
        modifier = modifier
            .height(22.dp)
            .then(
                if (enabled) {
                    Modifier
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                val f = if (size.width > 0) {
                                    (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                } else 0f
                                onScrubStart(f)
                                onScrubEnd(f)
                            }
                        }
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragStart = { offset ->
                                    val f = if (size.width > 0) {
                                        (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                    } else currentProgress
                                    latestDragFraction = f
                                    onScrubStart(f)
                                },
                                onDragEnd = {
                                    onScrubEnd(latestDragFraction)
                                },
                                onDragCancel = {
                                    onScrubCancel()
                                },
                                onHorizontalDrag = { change, _ ->
                                    change.consume()
                                    val f = if (size.width > 0) {
                                        (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                    } else latestDragFraction
                                    latestDragFraction = f
                                    onScrubChange(f)
                                },
                            )
                        }
                } else {
                    Modifier
                }
            ),
    ) {
        val trackHeight = 6.dp.toPx()
        val trackRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f)
        val thumbWidth = 3.5.dp.toPx()
        val thumbHeight = 14.dp.toPx()
        val thumbGap = 4.dp.toPx()
        val centerY = size.height / 2f
        val trackTop = centerY - trackHeight / 2f

        val clamped = progress.coerceIn(0f, 1f)
        val thumbX = (clamped * (size.width - thumbWidth)).coerceIn(0f, (size.width - thumbWidth).coerceAtLeast(0f))

        val leftWidth = (thumbX - thumbGap).coerceAtLeast(0f)
        if (leftWidth > 1f) {
            drawRoundRect(
                color = accentColor,
                topLeft = Offset(0f, trackTop),
                size = Size(leftWidth, trackHeight),
                cornerRadius = trackRadius,
            )
        }

        val rightStart = (thumbX + thumbWidth + thumbGap).coerceAtMost(size.width)
        val rightWidth = (size.width - rightStart).coerceAtLeast(0f)
        if (rightWidth > 1f) {
            drawRoundRect(
                color = inactiveColor,
                topLeft = Offset(rightStart, trackTop),
                size = Size(rightWidth, trackHeight),
                cornerRadius = trackRadius,
            )
        }

        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(thumbX, centerY - thumbHeight / 2f),
            size = Size(thumbWidth, thumbHeight),
            cornerRadius = CornerRadius(thumbWidth / 2f, thumbWidth / 2f),
        )
    }
}

