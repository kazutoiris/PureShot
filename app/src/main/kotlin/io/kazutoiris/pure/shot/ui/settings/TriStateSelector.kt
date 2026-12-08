package io.kazutoiris.pure.shot.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.kazutoiris.pure.shot.R
import io.kazutoiris.pure.shot.hook.Override

private data class TriStateOption<T>(val value: T, val label: String)

/**
 * Three equal-width segments used for every override control.
 *
 * This replaces Material3's `SingleChoiceSegmentedButtonRow` on the hot list-row path. The M3 row
 * measures with `IntrinsicSize.Min`, and `SegmentedButtonContent` adds another intrinsic pass plus
 * a `MutableInteractionSource` and animation per segment; with hundreds of rows entering during a
 * fling those extra passes add up. The visuals and semantics below mirror the M3 defaults:
 * full-rounded ends, 40dp minimum height, 1dp outline, `secondaryContainer` for the selected
 * segment and `Role.RadioButton` inside a `selectableGroup`.
 */
@Composable
private fun <T> TriStateSelector(
    options: List<TriStateOption<T>>,
    selected: T,
    onSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(-BorderWidth),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { index, option ->
            val isSelected = option.value == selected
            val shape = segmentShape(index = index, count = options.size)
            val containerColor = when {
                isSelected -> MaterialTheme.colorScheme.secondaryContainer
                else -> Color.Transparent
            }
            val contentColor = when {
                !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = DisabledContentAlpha)
                isSelected -> MaterialTheme.colorScheme.onSecondaryContainer
                else -> MaterialTheme.colorScheme.onSurface
            }
            val borderColor = if (enabled) {
                MaterialTheme.colorScheme.outline
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = DisabledBorderAlpha)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 40.dp)
                    .clip(shape)
                    .background(containerColor)
                    .border(BorderWidth, borderColor, shape)
                    .selectable(
                        selected = isSelected,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { if (!isSelected) onSelected(option.value) },
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Per-feature override: follow the global switch, force hiding, or force showing.
 * `null` means inherit.
 */
@Composable
internal fun FeatureOverrideSelector(
    value: Boolean?,
    onValueChange: (Boolean?) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val inherit = stringResource(R.string.settings_tristate_inherit)
    val hide = stringResource(R.string.settings_tristate_hide)
    val show = stringResource(R.string.settings_tristate_show)
    val options = remember(inherit, hide, show) {
        listOf<TriStateOption<Boolean?>>(
            TriStateOption(null, inherit),
            TriStateOption(true, hide),
            TriStateOption(false, show),
        )
    }
    TriStateSelector(
        options = options,
        selected = value,
        onSelected = onValueChange,
        modifier = modifier,
        enabled = enabled,
    )
}

/** App-level override: follow the global switch, force this app on, or force it off. */
@Composable
internal fun MasterOverrideSelector(
    value: Override,
    onValueChange: (Override) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val inherit = stringResource(R.string.settings_tristate_inherit)
    val on = stringResource(R.string.settings_tristate_master_on)
    val off = stringResource(R.string.settings_tristate_master_off)
    val options = remember(inherit, on, off) {
        listOf<TriStateOption<Override>>(
            TriStateOption(Override.INHERIT, inherit),
            TriStateOption(Override.ON, on),
            TriStateOption(Override.OFF, off),
        )
    }
    TriStateSelector(
        options = options,
        selected = value,
        onSelected = onValueChange,
        modifier = modifier,
        enabled = enabled,
    )
}

/**
 * Mirrors `SegmentedButtonDefaults.itemShape`: fully rounded outer corners, square inner edges.
 * Percent corners keep the ends pill-shaped when a large font scale makes the row taller.
 */
private fun segmentShape(index: Int, count: Int): Shape = when {
    count <= 1 -> CircleShape
    index == 0 -> RoundedCornerShape(topStartPercent = 50, bottomStartPercent = 50)
    index == count - 1 -> RoundedCornerShape(topEndPercent = 50, bottomEndPercent = 50)
    else -> RectangleShape
}

private val BorderWidth = 1.dp
private const val DisabledContentAlpha = 0.38f
private const val DisabledBorderAlpha = 0.12f
