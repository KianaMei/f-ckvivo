package dev.ganvivo.bgguard.root

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SettingsSuggest
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ganvivo.bgguard.LibXposedEntry
import dev.ganvivo.bgguard.installer.InstallerSwitches

@Composable
fun InstallerAndRootTab(
    state: SystemTweaksState,
    rootOptedIn: Boolean,
    contentPadding: PaddingValues,
    onOptInRoot: () -> Unit,
    onRefresh: () -> Unit,
    onToggleSetting: (key: String, value: Int, label: String) -> Unit,
    onGrantWriteSecure: () -> Unit,
    onPushBgGuardConfig: () -> Unit,
    onRestartScopes: (List<String>) -> Unit
) {
    var selectedScopes by remember {
        mutableStateOf(
            setOf(
                LibXposedEntry.TARGET_PKG,
                LibXposedEntry.PKG_IQOO_SECURE,
                LibXposedEntry.PKG_SAFECENTER
            )
        )
    }
    var pendingRestartScopes by remember { mutableStateOf<List<String>?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 28.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 检测到旧独立模块时的防重复 Hook 提示
        if (state.legacyUnlockerInstalled) {
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(18.dp).padding(top = 2.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "检测到机内仍安装旧版独立模块「安装免检自由装 (dev.ganvivo.installerunlocker)」。安装免检 0.1.1 安全版已合入本应用，建议在 LSPosed 中取消勾选旧模块以免重复 Hook 或引发 ADB 安装确认异常。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }
        }

        if (state.lastMessage.isNotBlank()) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = state.lastMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }

        // 卡片 1：安装免检自由装（融合 0.1.1 安全版）
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.VerifiedUser,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "安装免检自由装（0.1.1 安全版）",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (state.isBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        }
                    }

                    Text(
                        text = "保留系统安装确认与 ADB 会话回传，仅跳过云端风控、多引擎查毒等待、vivo 账号/密码校验与隔离箱写入；全部开关实时读自 Settings.Global（默认开启）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    ConfigSwitchRow(
                        title = "拦截病毒 / 风控 / 密码与假等倒计时",
                        subtitle = "清洗商店风控与 VirusInfo，归零扫描等待，短路 i管家多引擎查毒与事后弹窗",
                        checked = state.bypassRisk,
                        enabled = !state.isBusy,
                        onCheckedChange = { c ->
                            onToggleSetting(InstallerSwitches.KEY_BYPASS_RISK, if (c) 1 else 0, "安装风控与查毒拦截")
                        }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    ConfigSwitchRow(
                        title = "彻底禁用安全中心隔离箱",
                        subtitle = "阻断安装器与安全中心自动移入隔离箱及引导横幅（保留手动移出已有隔离能力）",
                        checked = state.disableQuarantine,
                        enabled = !state.isBusy,
                        onCheckedChange = { c ->
                            onToggleSetting(InstallerSwitches.KEY_DISABLE_QUARANTINE, if (c) 1 else 0, "禁用安装隔离箱")
                        }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    val scopeInfoText = listOf(
                        LibXposedEntry.PKG_INSTALLER to "软件包安装程序",
                        LibXposedEntry.PKG_IQOO_SECURE to "i管家",
                        LibXposedEntry.PKG_SAFECENTER to "安全中心"
                    ).joinToString("\n") { (pkg, name) ->
                        val ver = state.scopeVersions[pkg].orEmpty()
                        "• $name（$pkg${if (ver.isNotBlank()) " · v$ver" else ""}）"
                    }
                    Text(
                        text = "LSPosed 需同时勾选以下 3 个安装作用域 + com.vivo.sps（零 system_server）：\n$scopeInfoText",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 卡片 2：Root 系统配置直改（可选 Root 赋能）
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.SettingsSuggest,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Root 系统配置直改",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (!rootOptedIn) {
                        Text(
                            text = "当前处于无 Root 模式。启用可选 Root 后，可直接在 App 内免 ADB 改写安装免检开关、系统验证器/温控配置，并按精确 PID 重启作用域。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onOptInRoot,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Rounded.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("启用可选 Root 通道")
                        }
                    } else {
                        ConfigSwitchRow(
                            title = "ADB 安装云端验证（verifier_verify_adb_installs）",
                            subtitle = "关闭可加速 ADB 覆盖安装，减少超时阻塞（当前：${if (state.verifyAdbInstalls) "开" else "关"}）",
                            checked = state.verifyAdbInstalls,
                            enabled = !state.isBusy,
                            onCheckedChange = { c ->
                                onToggleSetting(SystemControlManager.KEY_VERIFY_ADB, if (c) 1 else 0, "ADB 安装云端验证")
                            }
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                        ConfigSwitchRow(
                            title = "系统应用验证器（package_verifier_user_consent）",
                            subtitle = "关闭（-1）可避免系统安装前二次扫描拦截（当前：${if (state.packageVerifierEnabled) "开" else "关"}）",
                            checked = state.packageVerifierEnabled,
                            enabled = !state.isBusy,
                            onCheckedChange = { c ->
                                onToggleSetting(SystemControlManager.KEY_PKG_VERIFIER, if (c) 1 else -1, "系统应用验证器")
                            }
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                        ConfigSwitchRow(
                            title = "vivo 游戏温控开关（vivo_gamethermal_switch）",
                            subtitle = "控制 OriginOS 游戏场景温控介入开关（实时写入 Settings.Global）",
                            checked = state.vivoGameThermalEnabled,
                            enabled = !state.isBusy,
                            onCheckedChange = { c ->
                                onToggleSetting(SystemControlManager.KEY_GAME_THERMAL, if (c) 1 else 0, "vivo 游戏温控开关")
                            }
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = onGrantWriteSecure,
                                enabled = !state.isBusy && !state.hasWriteSecureSettings,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.AdminPanelSettings, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if (state.hasWriteSecureSettings) "已具直写权限" else "授直写权限", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = onPushBgGuardConfig,
                                enabled = !state.isBusy,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("直写保活配置", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // 卡片 3：精确 PID 可选重启作用域
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "可选重启作用域（精确 PID）",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (rootOptedIn) {
                            TextButton(onClick = onRefresh, enabled = !state.isBusy) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("查 PID")
                            }
                        }
                    }

                    Text(
                        text = "仅允许白名单内的本模块 4 个作用域，按 /proc/<pid>/cmdline 精确匹配后 kill -9，绝不触碰 system_server / zygote / lspd。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (!rootOptedIn) {
                        OutlinedButton(
                            onClick = onOptInRoot,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("启用可选 Root 后查看进程 PID 并重启作用域")
                        }
                    } else {
                        ScopeRestarter.SCOPES.forEachIndexed { idx, entry ->
                            if (idx > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                            }
                            val pids = state.scopeRunningPids[entry.pkg].orEmpty()
                            val checked = entry.pkg in selectedScopes
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    enabled = !state.isBusy,
                                    onCheckedChange = { c ->
                                        selectedScopes = if (c) selectedScopes + entry.pkg else selectedScopes - entry.pkg
                                    }
                                )
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = entry.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = if (pids.isEmpty()) {
                                            "${entry.pkg} · 当前未运行"
                                        } else {
                                            "${entry.pkg} · PID ${pids.joinToString(", ")}"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (pids.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = entry.roleDesc,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                FilledTonalButton(
                                    onClick = { pendingRestartScopes = listOf(entry.pkg) },
                                    enabled = !state.isBusy,
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text("重启", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }

                        Spacer(Modifier.height(2.dp))
                        Button(
                            onClick = {
                                val ordered = ScopeRestarter.SCOPES.map { it.pkg }.filter { it in selectedScopes }
                                if (ordered.isNotEmpty()) pendingRestartScopes = ordered
                            },
                            enabled = !state.isBusy && selectedScopes.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("按精确 PID 重启已勾选作用域（${selectedScopes.size} 项）")
                        }
                    }
                }
            }
        }
    }

    // 精确 PID 重启二次确认对话框
    val confirmList = pendingRestartScopes
    if (confirmList != null) {
        val summaryLines = confirmList.joinToString("\n") { pkg ->
            val def = ScopeRestarter.SCOPES.firstOrNull { it.pkg == pkg }
            val pids = state.scopeRunningPids[pkg].orEmpty()
            val pidStr = if (pids.isEmpty()) "当前未运行" else "PID ${pids.joinToString(", ")}"
            val note = def?.cautionNote?.let { "\n   注意：$it" }.orEmpty()
            "• ${def?.displayName ?: pkg}（$pidStr）$note"
        }
        AlertDialog(
            onDismissRequest = { pendingRestartScopes = null },
            title = { Text("确认精确 PID 重启作用域？") },
            text = {
                Text(
                    text = "将仅对以下作用域进程执行精确 PID 终止并等待系统重建（绝不触碰 system_server / zygote / lspd）：\n\n$summaryLines",
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val targets = confirmList
                        pendingRestartScopes = null
                        onRestartScopes(targets)
                    }
                ) {
                    Text("确认重启")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestartScopes = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun ConfigSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    }
}
