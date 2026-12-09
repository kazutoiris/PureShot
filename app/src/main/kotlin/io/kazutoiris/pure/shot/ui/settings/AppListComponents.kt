package io.kazutoiris.pure.shot.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.kazutoiris.pure.shot.R
import io.kazutoiris.pure.shot.hook.AppPolicy
import io.kazutoiris.pure.shot.hook.Feature
import io.kazutoiris.pure.shot.hook.Override
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Shared picker used by the Apps tab and by [FeatureAppsScreen]. The search/filter bar stays outside
 * the list so search and visibility remain reachable while scrolling.
 *
 * [listState] is owned by the route so entering and leaving detail screens keeps the scroll
 * position; the route resets it when the query or visibility actually changes.
 */
@Composable
internal fun AppListPane(
    appList: AppListUiState,
    icons: AppIconStore,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    itemContent: @Composable (AppEntry) -> Unit,
) {
    val currentApps by rememberUpdatedState(appList.filtered)
    val rowIconSizePx = with(LocalDensity.current) { AppRowIconSize.roundToPx() }

    // Warm icons just outside the viewport. The window is recomputed only when the visible range
    // changes, and prefetch itself skips cached/in-flight entries, so flinging does not queue
    // duplicate PackageManager calls.
    LaunchedEffect(listState, icons, rowIconSizePx, appList.filtered) {
        snapshotFlow {
            val info = listState.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()?.index ?: -1
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            if (first < 0 || last < first) {
                IntRange.EMPTY
            } else {
                (first - PREFETCH_DISTANCE).coerceAtLeast(0)..(last + PREFETCH_DISTANCE)
            }
        }
            .distinctUntilChanged()
            .collect { range ->
                if (range.isEmpty()) return@collect
                val apps = currentApps
                if (apps.isEmpty()) return@collect
                val end = range.last.coerceAtMost(apps.lastIndex)
                val start = range.first.coerceAtMost(end)
                if (start > end) return@collect
                icons.prefetch(
                    packageNames = apps.subList(start, end + 1)
                        .filter { it.hasIcon }
                        .map { it.packageName },
                    sizePx = rowIconSizePx,
                )
            }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .imePadding(),
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        AppSearchFilterBar(
            query = appList.query,
            onQueryChange = actions.setQuery,
            visibility = appList.visibility,
            onVisibilityChange = actions.setVisibility,
        )
        if (appList.filtered.isNotEmpty()) {
            Text(
                text = pluralStringResource(
                    R.plurals.settings_app_count,
                    appList.filtered.size,
                    appList.filtered.size,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, end = 4.dp),
            )
        }
        when {
            appList.loading && appList.apps.isEmpty() -> LoadingState(Modifier.weight(1f))
            appList.failed && appList.apps.isEmpty() -> LoadFailedState(
                onRetry = actions.refreshApps,
                modifier = Modifier.weight(1f),
            )

            appList.filtered.isEmpty() -> EmptyState(
                hasQuery = appList.query.isNotEmpty(),
                onClearQuery = actions.clearQuery,
                modifier = Modifier.weight(1f),
            )

            else -> LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    items = appList.filtered,
                    key = { it.packageName },
                    contentType = { "app" },
                ) { app ->
                    itemContent(app)
                }
            }
        }
    }
}

/** Single-line search field with the visibility filter tucked into the trailing slot. */
@Composable
private fun AppSearchFilterBar(
    query: String,
    onQueryChange: (String) -> Unit,
    visibility: AppListVisibility,
    onVisibilityChange: (AppListVisibility) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val clearLabel = stringResource(R.string.settings_clear_search)
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        placeholder = { Text(text = stringResource(R.string.settings_app_search_placeholder)) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(
            onSearch = { focusManager.clearFocus() },
        ),
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (query.isNotEmpty()) {
                    TextButton(
                        onClick = { onQueryChange("") },
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.semantics { contentDescription = clearLabel },
                    ) {
                        Text(
                            text = "✕",
                            modifier = Modifier.clearAndSetSemantics { },
                        )
                    }
                }
                VerticalDivider(modifier = Modifier.height(24.dp))
                FilterMenuButton(
                    visibility = visibility,
                    onVisibilityChange = onVisibilityChange,
                )
            }
        },
    )
}

@Composable
private fun FilterMenuButton(
    visibility: AppListVisibility,
    onVisibilityChange: (AppListVisibility) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val filterDescription = stringResource(
        R.string.settings_filter_content_description,
        stringResource(visibility.labelRes()),
    )
    Box {
        TextButton(
            onClick = { expanded = true },
            contentPadding = PaddingValues(horizontal = 8.dp),
            modifier = Modifier.semantics { contentDescription = filterDescription },
        ) {
            Text(
                text = stringResource(visibility.labelRes()),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = " ▾",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clearAndSetSemantics { },
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 180.dp),
        ) {
            AppListVisibility.entries.forEach { level ->
                val selected = level == visibility
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (selected) {
                                "✓ " + stringResource(level.labelRes())
                            } else {
                                stringResource(level.labelRes())
                            },
                        )
                    },
                    onClick = {
                        expanded = false
                        if (!selected) {
                            onVisibilityChange(level)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun LoadingState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator()
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.settings_apps_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LoadFailedState(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.settings_apps_load_failed),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        TextButton(onClick = onRetry) {
            Text(text = stringResource(R.string.settings_retry))
        }
    }
}

@Composable
private fun EmptyState(
    hasQuery: Boolean,
    onClearQuery: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.settings_apps_empty),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        if (hasQuery) {
            TextButton(onClick = onClearQuery) {
                Text(text = stringResource(R.string.settings_clear_search))
            }
        }
    }
}

private sealed interface IconUiState {
    data object Loading : IconUiState
    data object Missing : IconUiState
    data class Ready(val bitmap: ImageBitmap) : IconUiState
}

/**
 * Three-state app icon: a neutral placeholder while a real icon loads, the bitmap when it is
 * available, and a generated package-derived avatar when the package has no icon (or loading
 * failed). Icon-less packages skip [AppIconStore.load] entirely so the framework default robot icon
 * is never shown.
 */
@Composable
private fun AppIcon(
    app: AppEntry,
    icons: AppIconStore,
    size: Dp,
) {
    val shape = remember { RoundedCornerShape(10.dp) }
    val sizePx = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(1)
    val initial = remember(app.packageName, app.hasIcon, sizePx, icons) {
        initialIconState(app = app, icons = icons, sizePx = sizePx)
    }
    val iconState by produceState<IconUiState>(
        initialValue = initial,
        app.packageName,
        app.hasIcon,
        sizePx,
        icons,
    ) {
        if (!app.hasIcon) {
            value = IconUiState.Missing
            return@produceState
        }
        val cached = icons.peek(app.packageName, sizePx)
        if (cached != null) {
            value = IconUiState.Ready(cached)
            return@produceState
        }
        if (value !is IconUiState.Ready) {
            value = IconUiState.Loading
        }
        val bitmap = icons.load(app.packageName, sizePx)
        value = if (bitmap != null) IconUiState.Ready(bitmap) else IconUiState.Missing
    }

    when (val state = iconState) {
        is IconUiState.Ready -> Image(
            bitmap = state.bitmap,
            contentDescription = null,
            modifier = Modifier
                .size(size)
                .clip(shape),
        )

        IconUiState.Loading -> LoadingAppIcon(label = app.label, size = size, shape = shape)
        IconUiState.Missing -> GeneratedAppIcon(packageName = app.packageName, size = size)
    }
}

private fun initialIconState(app: AppEntry, icons: AppIconStore, sizePx: Int): IconUiState =
    when {
        !app.hasIcon -> IconUiState.Missing
        else -> icons.peek(app.packageName, sizePx)
            ?.let(IconUiState::Ready)
            ?: IconUiState.Loading
    }

@Composable
private fun LoadingAppIcon(label: String, size: Dp, shape: Shape) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label.trim().take(1).uppercase().ifBlank { "?" },
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun GeneratedAppIcon(packageName: String, size: Dp) {
    val background = remember(packageName) { AppIconPalette.colorFor(packageName) }
    val contentColor = remember(background) { AppIconPalette.contentColorFor(background) }
    val initial = remember(packageName) { AppDisplayName.initial(packageName) }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(background)
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            color = contentColor,
            fontSize = (size.value * 0.4f).sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun AppBadges(app: AppEntry, modifier: Modifier = Modifier) {
    val showDisabled = !app.enabled
    // Updated system apps are still system apps; show one badge for both.
    val showSystem = app.isSystem || app.isUpdatedSystem
    if (!showDisabled && !showSystem) {
        return
    }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showDisabled) {
            AppBadge(
                text = stringResource(R.string.settings_app_disabled),
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
        if (showSystem) {
            AppBadge(
                text = stringResource(R.string.settings_app_system),
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun AppBadge(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
internal fun AppHeader(
    app: AppEntry,
    icons: AppIconStore,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    iconSize: Dp = 40.dp,
) {
    val clickModifier = if (onClick != null) {
        Modifier.clickable(onClickLabel = onClickLabel, onClick = onClick)
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(clickModifier)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app = app, icons = icons, size = iconSize)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // fill = false keeps the name at its intrinsic width so the badges sit right
                    // next to it; long names ellipsize instead of pushing the badges away.
                    modifier = Modifier.weight(1f, fill = false),
                )
                AppBadges(app = app, modifier = Modifier.padding(start = 8.dp))
            }
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (trailing != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailing()
        }
    }
}

/** Apps tab row: app facts, the app-level master selector and a shortcut to details. */
@Composable
internal fun AppMasterCard(
    app: AppEntry,
    policy: AppPolicy,
    actions: SettingsActions,
    icons: AppIconStore,
) {
    val overrideCount = policy.features.size
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            AppHeader(
                app = app,
                icons = icons,
                onClick = { actions.openApp(app.packageName) },
                onClickLabel = stringResource(R.string.settings_open_app_details),
                trailing = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (overrideCount > 0) {
                            OverrideCountBadge(count = overrideCount)
                        }
                        AppChevron()
                    }
                },
            )
            Spacer(modifier = Modifier.height(8.dp))
            MasterOverrideSelector(
                value = policy.master,
                onValueChange = { actions.setAppMaster(app.packageName, it) },
            )
        }
    }
}

/**
 * Round override counter. The minimum box plus horizontal padding keeps two-digit counts and large
 * font scales from clipping while still rendering as a 24dp circle at the default scale.
 */
@Composable
private fun OverrideCountBadge(count: Int, modifier: Modifier = Modifier) {
    val description = pluralStringResource(
        R.plurals.settings_app_override_count,
        count,
        count,
    )
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = modifier.clearAndSetSemantics { contentDescription = description },
    ) {
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 24.dp, minHeight = 24.dp)
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}

/**
 * Decorative disclosure chevron drawn on a 24dp canvas so it shares the count badge's optical
 * center (the `›` glyph has asymmetric font padding). Mirrored in RTL layouts.
 *
 * Two `drawLine` calls keep this allocation-free; a `Path` + `Stroke` was rebuilt on every frame.
 */
@Composable
private fun AppChevron(modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(
        modifier = modifier
            .size(24.dp)
            .then(if (isRtl) Modifier.scale(scaleX = -1f, scaleY = 1f) else Modifier)
            .clearAndSetSemantics { },
    ) {
        val strokeWidth = 2.dp.toPx()
        val startX = size.width * 0.36f
        val endX = size.width * 0.64f
        val topY = size.height * 0.22f
        val middleY = size.height * 0.50f
        val bottomY = size.height * 0.78f
        drawLine(
            color = color,
            start = Offset(startX, topY),
            end = Offset(endX, middleY),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(endX, middleY),
            end = Offset(startX, bottomY),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round,
        )
    }
}

/** Feature-apps row: the same app facts plus a selector for one feature. */
@Composable
internal fun FeatureAppCard(
    feature: Feature,
    app: AppEntry,
    policy: AppPolicy,
    actions: SettingsActions,
    icons: AppIconStore,
) {
    val masterOff = policy.master == Override.OFF
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            AppHeader(
                app = app,
                icons = icons,
            )
            Spacer(modifier = Modifier.height(8.dp))
            FeatureOverrideSelector(
                value = policy.getFeatureOverride(feature),
                onValueChange = { actions.setAppFeature(app.packageName, feature, it) },
                enabled = !masterOff,
            )
            if (masterOff) {
                Text(
                    text = stringResource(R.string.settings_app_master_disabled_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

/** Matches [AppHeader]'s default icon size; used for prefetch rasterization. */
private val AppRowIconSize = 40.dp

/** Number of rows before/after the viewport that are warmed while scrolling. */
private const val PREFETCH_DISTANCE = 8
