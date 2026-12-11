package io.github.framevista.module

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.framevista.module.hook.HookCompatibilityIssue
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.DropdownArrowEndAction
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Help
import top.yukonga.miuix.kmp.overlay.OverlayListPopup
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

@Composable
internal fun FeatureSwitchPreference(
    option: Option,
    checked: Boolean,
    enabled: Boolean,
    issue: HookCompatibilityIssue?,
    version: DouyinVersion?,
    onCheckedChange: (Boolean) -> Unit,
) {
    if (issue == null) {
        SwitchPreference(
            title = option.title, summary = option.summary, checked = checked, enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    } else {
        BasicComponent(
            enabled = enabled,
            onClick = { onCheckedChange(!checked) },
            endActions = { Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange) },
        ) {
            CompatibilityTitle(option.title, issue, version, enabled, option.summary)
        }
    }
}

@Composable
internal fun FeatureDropdownPreference(
    selection: Selection,
    selectedIndex: Int,
    enabled: Boolean,
    issue: HookCompatibilityIssue?,
    version: DouyinVersion?,
    onSelectedIndexChange: (Int) -> Unit,
) {
    if (issue == null) {
        OverlayDropdownPreference(
            title = selection.title, items = selection.choices, selectedIndex = selectedIndex,
            enabled = enabled, maxHeight = 280.dp, onSelectedIndexChange = onSelectedIndexChange,
        )
    } else {
        var expanded by remember(enabled) { mutableStateOf(false) }
        BasicComponent(
            enabled = enabled,
            onClick = { expanded = true },
            holdDownState = expanded,
            endActions = {
                Box {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val color = MiuixTheme.colorScheme.onSurfaceVariantActions
                        Text(
                            selection.choices.getOrElse(selectedIndex) { "" },
                            style = MiuixTheme.textStyles.body2, color = color,
                        )
                        DropdownArrowEndAction(actionColor = color)
                    }
                    OverlayListPopup(
                        show = expanded, alignment = PopupPositionProvider.Align.TopEnd, maxHeight = 280.dp,
                        onDismissRequest = { expanded = false },
                    ) {
                        ListPopupColumn {
                            selection.choices.forEachIndexed { index, label ->
                                DropdownImpl(
                                    text = label, optionSize = selection.choices.size, index = index,
                                    isSelected = index == selectedIndex,
                                    onSelectedIndexChange = { picked ->
                                        expanded = false
                                        onSelectedIndexChange(picked)
                                    },
                                )
                            }
                        }
                    }
                }
            },
        ) {
            CompatibilityTitle(selection.title, issue, version, enabled)
        }
    }
}

@Composable
internal fun CompatibilityTitle(
    title: String,
    issue: HookCompatibilityIssue,
    version: DouyinVersion?,
    enabled: Boolean,
    summary: String? = null,
) {
    var showDetails by remember { mutableStateOf(false) }
    val dark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    val tint = if (issue.unmatched) {
        if (dark) Color(0xFFFCA5A5) else Color(0xFFB02641)
    } else {
        if (dark) Color(0xFFFCD34D) else Color(0xFF8A5000)
    }
    val disabledColor = MiuixTheme.colorScheme.disabledOnSecondaryVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            modifier = Modifier.weight(1f, fill = false),
            style = MiuixTheme.textStyles.headline1,
            fontWeight = FontWeight.Medium,
            color = if (enabled) MiuixTheme.colorScheme.onSurface else disabledColor,
        )
        Box(
            Modifier.clip(CircleShape).clickable(role = Role.Button) { showDetails = true }.padding(5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                rememberSymbolPainter(MiuixIcons.Symbol.Help),
                contentDescription = "$title，${issue.label}，查看适配详情",
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
        }
    }
    if (!summary.isNullOrBlank()) {
        Text(
            summary, style = MiuixTheme.textStyles.body2,
            color = if (enabled) MiuixTheme.colorScheme.onSurfaceVariantSummary else disabledColor,
        )
    }
    WindowDialog(title = title, show = showDetails, onDismissRequest = { showDetails = false }) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    issue.label,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(tint.copy(alpha = 0.14f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = tint,
                )
                version?.let {
                    Text("抖音 ${it.name}", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
            issue.checks.forEach { check ->
                val reason = check.problem.orEmpty()
                val detail = if (check.title == title) reason else "${check.title} · $reason"
                Text(detail, style = MiuixTheme.textStyles.body1)
            }
            Text(
                if (issue.unmatched) "当前版本缺少功能所需的入口，相关 Hook 可能无法生效。"
                else "当前版本只匹配到部分入口，相关功能可能受限。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            TextButton(
                text = "知道了", onClick = { showDetails = false }, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}
