package io.github.framevista.module

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.framevista.module.hook.HookCompatibilityIssue
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun OpacityScreen(
    connection: ConnectionState,
    compact: Boolean,
    onBack: () -> Unit,
    onChange: (Collection<OpacityTarget>, Int) -> Unit,
    issues: Map<String, HookCompatibilityIssue>,
    version: DouyinVersion?,
    highlightedKey: String?,
) {
    val editable = connection.settingsAvailable && !connection.saving
    val noticeCount = listOf(!connection.settingsAvailable, connection.error != null).count { it }
    val rightColumn = OpacityTarget.entries.filter(OpacityTarget::rightColumn)
    val otherTargets = OpacityTarget.entries.filterNot(OpacityTarget::rightColumn)
    val target = OpacityTarget.entries.find { it.key == highlightedKey }
    val initialIndex = when {
        target == null -> 0
        target.rightColumn -> 2
        else -> 1
    } + if (target != null) noticeCount else 0
    val listState = rememberLazyListState(initialIndex)
    SettingsList("界面透明度", onBack, compact, listState = listState) {
        if (!connection.settingsAvailable) item(key = "connection") { SettingsConnectionCard(version != null) }
        connection.error?.let { error -> item { StatusText(error) } }
        item {
            SettingsSectionCard("批量调节") {
                BulkOpacitySlider("全部控件", OpacityTarget.entries, connection.opacities, editable, onChange)
                BulkOpacitySlider("右侧栏一起调节", rightColumn, connection.opacities, editable, onChange)
            }
        }
        item { IndividualOpacityGroup("页面控件", otherTargets, connection.opacities, editable, issues, version, highlightedKey, onChange) }
        item { IndividualOpacityGroup("右侧栏", rightColumn, connection.opacities, editable, issues, version, highlightedKey, onChange) }
    }
}

@Composable
private fun IndividualOpacityGroup(
    title: String,
    targets: List<OpacityTarget>,
    levels: Map<OpacityTarget, Int>,
    editable: Boolean,
    issues: Map<String, HookCompatibilityIssue>,
    version: DouyinVersion?,
    highlightedKey: String?,
    onChange: (Collection<OpacityTarget>, Int) -> Unit,
) {
    SettingsSectionCard(title) {
        targets.forEach { target ->
            SearchResultHighlight(target.key == highlightedKey) {
                OpacitySlider(
                    target.title, levels[target] ?: 100, enabled = editable, issue = issues[target.key], version = version,
                ) { value -> onChange(listOf(target), value) }
            }
        }
    }
}

@Composable
private fun BulkOpacitySlider(
    title: String,
    targets: List<OpacityTarget>,
    levels: Map<OpacityTarget, Int>,
    editable: Boolean,
    onChange: (Collection<OpacityTarget>, Int) -> Unit,
) {
    val values = targets.map { levels[it] ?: 100 }.distinct()
    OpacitySlider(title, values.singleOrNull() ?: 100, mixed = values.size > 1, enabled = editable) {
        onChange(targets, it)
    }
}

@Composable
private fun OpacitySlider(
    title: String,
    level: Int,
    enabled: Boolean,
    mixed: Boolean = false,
    issue: HookCompatibilityIssue? = null,
    version: DouyinVersion? = null,
    save: (Int) -> Unit,
) {
    var draft by remember(level, mixed, enabled) { mutableFloatStateOf(level.toFloat()) }
    var moving by remember(level, mixed, enabled) { mutableStateOf(false) }
    val valueText = if (!moving && mixed) "不同" else "${draft.roundToInt()}%"
    val onValueChange: (Float) -> Unit = { value ->
        moving = true
        draft = value
    }
    val onValueChangeFinished: () -> Unit = {
        if (moving) save(draft.roundToInt())
        moving = false
    }
    if (issue == null) {
        SliderPreference(
            title = title, value = draft, valueText = valueText, enabled = enabled, valueRange = 0f..100f, steps = 19,
            onValueChange = onValueChange, onValueChangeFinished = onValueChangeFinished,
        )
    } else {
        BasicComponent(
            enabled = enabled,
            endActions = {
                Text(valueText, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantActions)
            },
            bottomAction = {
                Slider(
                    value = draft, enabled = enabled, valueRange = 0f..100f, steps = 19,
                    onValueChange = onValueChange, onValueChangeFinished = onValueChangeFinished,
                    modifier = Modifier.padding(top = 6.dp),
                )
            },
        ) {
            CompatibilityTitle(title, issue, version, enabled)
        }
    }
}
