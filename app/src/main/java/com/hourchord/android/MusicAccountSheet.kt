package com.hourchord.android

import android.animation.ValueAnimator
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * 「连接你的音乐世界」三平台统一账号面板（1:1 遵循第 7.7.1 & 7.7.4 节与 Windows MusicAccounts 规范）：
 * - ACCOUNT / CONNECTION 眉标 + 三平台状态与鎏金会员卡；
 * - 随选中平台变色的品牌渐变登录主按钮 + 网易云免网页二维码直登 + 相机扫码导入桌面端加密二维码；
 * - 状态呼吸动效（遵循系统减少动画设置）+ 可折叠手动 Cookie（密码掩码）+ 验证/退出。
 */
@Composable
internal fun MusicAccountSheetDialog(
    initialPlatform: MusicPlatform,
    accounts: Map<MusicPlatform, MusicAccountRecord>,
    busyPlatform: MusicPlatform?,
    hasPairedDesktop: Boolean,
    onStartWebLogin: (MusicPlatform) -> Unit,
    onStartNeteaseQrLogin: () -> Unit,
    onStartDesktopQrImport: () -> Unit,
    onSaveManualCookie: (MusicPlatform, String) -> Unit,
    onVerifyPlatform: (MusicPlatform) -> Unit,
    onLogoutPlatform: (MusicPlatform, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val animationsEnabled = remember { ValueAnimator.areAnimatorsEnabled() }

    var selectedPlatform by rememberSaveable(initialPlatform) { mutableStateOf(initialPlatform) }
    var manualExpanded by rememberSaveable { mutableStateOf(false) }
    var manualCookie by remember(selectedPlatform) { mutableStateOf("") }
    var showCookiePlain by remember(selectedPlatform, manualExpanded) { mutableStateOf(false) }
    var confirmingLogout by remember { mutableStateOf(false) }
    var confirmingWebLogin by remember { mutableStateOf<MusicPlatform?>(null) }

    val record = accounts[selectedPlatform] ?: MusicAccountRecord(selectedPlatform)
    val palette = MusicBrandPalette.forPlatform(selectedPlatform)
    val isBusy = busyPlatform != null

    val pulseAlpha = if (animationsEnabled && record.state == MusicAccountState.VERIFIED) {
        val infinite = rememberInfiniteTransition(label = "账号在线呼吸")
        infinite.animateFloat(
            initialValue = 0.45f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1500), RepeatMode.Reverse),
            label = "在线指示点",
        ).value
    } else 1f

    Dialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 24.dp),
            shape = RoundedCornerShape(26.dp),
            color = colors.surface,
            shadowElevation = 16.dp,
            border = BorderStroke(1.dp, palette.border(dark)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 头部：ACCOUNT / CONNECTION 眉标 + 连接你的音乐世界
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "ACCOUNT / CONNECTION",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.4.sp,
                            color = palette.text(dark),
                        )
                        Text(
                            text = "连接你的音乐世界",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.onSurface,
                        )
                        Muted("通过官方无痕登录、扫码或桌面端加密转移同步音乐会话", small = true)
                    }
                    ActionIcon(onClick = { if (!isBusy) onDismiss() }, enabled = !isBusy) {
                        Icon(AppIcons.Close, "关闭账号面板")
                    }
                }

                // 三平台切换状态卡（原色图标 + 连接状态 + 鎏金会员标）
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MusicPlatform.entries.forEach { pf ->
                        val rec = accounts[pf] ?: MusicAccountRecord(pf)
                        val pfPalette = MusicBrandPalette.forPlatform(pf)
                        val selected = pf == selectedPlatform
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable(enabled = !isBusy) { selectedPlatform = pf },
                            shape = RoundedCornerShape(16.dp),
                            color = if (selected) pfPalette.softBg(dark) else colors.surfaceVariant.copy(alpha = 0.45f),
                            border = BorderStroke(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) pfPalette.primary else colors.outlineVariant,
                            ),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box {
                                    MusicPlatformIcon(platform = pf, size = 28.dp)
                                    if (rec.state == MusicAccountState.VERIFIED) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .size(9.dp)
                                                .alpha(if (selected) pulseAlpha else 1f)
                                                .clip(CircleShape)
                                                .background(Color(0xFF28C76F))
                                                .border(1.5.dp, colors.surface, CircleShape),
                                        )
                                    }
                                }
                                Text(
                                    text = pf.shortLabel,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) pfPalette.text(dark) else colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = rec.state.label,
                                    fontSize = 10.sp,
                                    color = if (rec.state == MusicAccountState.EXPIRED) colors.error else colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // 当前平台详情与状态卡
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = palette.softBg(dark),
                    border = BorderStroke(1.dp, palette.border(dark)),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            MusicPlatformIcon(selectedPlatform, size = 32.dp)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(selectedPlatform.label, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                    if (record.configured) {
                                        MusicMembershipBadge(if (record.state == MusicAccountState.VERIFIED) record.membership else MusicMembership.UNKNOWN)
                                    }
                                }
                                val identityText = listOfNotNull(
                                    record.nickname.takeIf(String::isNotBlank),
                                    record.accountHint.takeIf(String::isNotBlank),
                                ).joinToString(" · ")
                                val sub = when {
                                    !record.configured -> "尚未登录 · 本地曲库仍可离线自由使用"
                                    record.state == MusicAccountState.VERIFIED && record.lastError.isNotEmpty() ->
                                        listOfNotNull(identityText.ifBlank { null }, "已保留上次验证通过的会话 · 稍后重试").joinToString("\n")
                                    record.state == MusicAccountState.VERIFIED ->
                                        listOfNotNull(identityText.ifBlank { null }, "会话有效 · 来源：${record.origin.label}").joinToString("\n")
                                    record.state == MusicAccountState.EXPIRED -> "会话已过期，请重新登录以继续收听在线曲库"
                                    else -> "${record.state.label} · ${record.lastError.ifBlank { "点击下方重新验证" }}"
                                }
                                Text(sub, fontSize = 12.sp, color = colors.onSurfaceVariant)
                            }
                        }

                        // 品牌渐变主登录按钮（随选中平台实时变色）
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.loginBrush())
                                .clickable(enabled = !isBusy) { confirmingWebLogin = selectedPlatform }
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (busyPlatform == selectedPlatform) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                                    Text("正在验证账号会话…", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                }
                            } else {
                                Text(
                                    text = if (record.configured) "重新打开${selectedPlatform.shortLabel}官方窗口登录"
                                    else "官方无痕窗口登录${selectedPlatform.label}",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                )
                            }
                        }

                        // 通道 2 / 通道 3 快捷入口
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (selectedPlatform == MusicPlatform.NETEASE) {
                                OutlineButton(
                                    onClick = onStartNeteaseQrLogin,
                                    enabled = !isBusy,
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                ) {
                                    Text("二维码直登", fontSize = 12.sp, maxLines = 1, softWrap = false)
                                }
                            }
                            OutlineButton(
                                onClick = onStartDesktopQrImport,
                                enabled = !isBusy,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    if (hasPairedDesktop) "扫桌面同步" else "扫桌面二维码",
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        if (record.configured) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                TonalButton(
                                    onClick = { onVerifyPlatform(selectedPlatform) },
                                    enabled = !isBusy,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(AppIcons.Refresh, null, Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("立即验活续期", fontSize = 12.sp)
                                }
                                OutlineButton(
                                    onClick = { confirmingLogout = true },
                                    enabled = !isBusy,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("退出账号", fontSize = 12.sp, color = colors.error)
                                }
                            }
                        }
                    }
                }

                // 终极兜底：可折叠手动 Cookie 表单（密码掩码）
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceVariant.copy(alpha = 0.42f),
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { manualExpanded = !manualExpanded }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("高级：手动粘贴 ${selectedPlatform.shortLabel} Cookie", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Icon(
                                if (manualExpanded) AppIcons.ArrowUpward else AppIcons.ArrowDropDown,
                                null,
                                Modifier.size(16.dp),
                                tint = colors.onSurfaceVariant,
                            )
                        }
                        if (manualExpanded) {
                            val hint = when (selectedPlatform) {
                                MusicPlatform.NETEASE -> "粘贴 MUSIC_U=... 或完整网易云 Cookie"
                                MusicPlatform.KUGOU -> "粘贴含 KugooID 与 t 的 KuGoo Cookie"
                                MusicPlatform.QQMUSIC -> "粘贴同会话的 uin 与 qqmusic_key Cookie"
                            }
                            OutlinedTextField(
                                value = manualCookie,
                                onValueChange = { manualCookie = it.take(16384) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = { Text(hint, fontSize = 12.sp) },
                                visualTransformation = if (showCookiePlain) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    ActionIcon(onClick = { showCookiePlain = !showCookiePlain }) {
                                        Icon(
                                            if (showCookiePlain) AppIcons.VisibilityOff else AppIcons.Visibility,
                                            if (showCookiePlain) "隐藏" else "显示",
                                        )
                                    }
                                },
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                PrimaryButton(
                                    onClick = {
                                        val draft = manualCookie
                                        manualCookie = ""
                                        onSaveManualCookie(selectedPlatform, draft)
                                    },
                                    enabled = !isBusy && manualCookie.isNotBlank(),
                                    modifier = Modifier.weight(1f),
                                ) { Text("验证并加密保存", fontSize = 12.sp) }
                            }
                        }
                    }
                }

                Muted(
                    "全部账号凭证经 Android Keystore AES-256-GCM 加密仅存于本机，不展示完整 Cookie，亦不写入普通 JSON 备份与日志。",
                    small = true,
                )
            }
        }
    }

    confirmingWebLogin?.let { targetPlatform ->
        PermissionModalDialog(
            spec = AppPermissionModals.externalMusicConnect(targetPlatform),
            onConfirm = {
                confirmingWebLogin = null
                onStartWebLogin(targetPlatform)
            },
            onDismiss = { confirmingWebLogin = null },
        )
    }
    if (confirmingLogout) {
        AlertDialog(
            onDismissRequest = { confirmingLogout = false },
            title = { Text("退出 ${selectedPlatform.label}？") },
            text = {
                Text(
                    if (record.origin == MusicCredentialOrigin.SYNC || record.origin == MusicCredentialOrigin.QR_TRANSFER) {
                        "将清除本机加密凭据并清理该平台私有播放缓存；不会影响桌面端或官方 App 的登录状态。"
                    } else {
                        "将清除本机加密凭据并清理该平台私有播放缓存，已导入的本地曲库与本地歌单不受影响。"
                    },
                )
            },
            confirmButton = {
                LinkButton(onClick = {
                    confirmingLogout = false
                    onLogoutPlatform(selectedPlatform, false)
                }) { Text("仅退出本机", color = colors.error) }
            },
            dismissButton = {
                Row {
                    if (record.origin == MusicCredentialOrigin.SYNC) {
                        LinkButton(onClick = {
                            confirmingLogout = false
                            onLogoutPlatform(selectedPlatform, true)
                        }) { Text("停用同步并退出", color = colors.error) }
                    }
                    LinkButton(onClick = { confirmingLogout = false }) { Text("取消") }
                }
            },
        )
    }
}
