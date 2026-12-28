package com.hourchord.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface ModelCheckState {
    data object Checking : ModelCheckState
    data class Available(val tokens: Long?) : ModelCheckState
    data class Failed(val reason: String) : ModelCheckState
}

@Composable
fun ModelsScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val storedProfiles = remember(snapshot.options) { snapshot.modelProfiles() }
    var orderedProfiles by remember { mutableStateOf(storedProfiles) }
    val selected = snapshot.activeModelProfile()?.id
    val listState = rememberLazyListState()
    val canDragProfiles = orderedProfiles.size >= 2

    val reorderState = rememberLazyDragReorderState(
        listState = listState,
        keys = orderedProfiles.map { "profile:${it.id}" },
        onMove = { from, to ->
            if (from in orderedProfiles.indices && to in orderedProfiles.indices && from != to) {
                val mutable = orderedProfiles.toMutableList()
                val moved = mutable.removeAt(from)
                mutable.add(to, moved)
                orderedProfiles = mutable
            }
        },
        onDragFinished = {
            model.saveModelProfileOrder(orderedProfiles.map { it.id })
        },
    )

    LaunchedEffect(storedProfiles) {
        if (reorderState.draggingKey == null) {
            orderedProfiles = storedProfiles
        }
    }

    // 预索引每个官方渠道对应的首选已保存配置（优先选中当前使用项）
    val savedByChannel = remember(storedProfiles, selected) {
        ModelChannel.entries.associateWith { channel ->
            val matching = storedProfiles.filter { ModelChannel.match(it.address)?.channel == channel }
            matching.firstOrNull { it.id == selected } ?: matching.firstOrNull()
        }
    }

    ListPage(
        title = "模型管理",
        back = { nav.popBackStack() },
        state = listState,
        trailing = {
            ActionIcon(onClick = { nav.navigate("usage") }) {
                Icon(AppIcons.BarChart, "查看模型用量")
            }
        },
    ) {
        // 本机助手说明卡片（明确标出当前为离线规则引擎，无内置大模型）
        item(key = "local-assistant") {
            Panel {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Glyph(AppIcons.PhoneAndroid)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("本机助手", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            if (selected == null) ModelBadge("正在使用", highlighted = true)
                        }
                        Muted("离线规则引擎 · 无内置大模型（支持简报、待办、任务与记忆指令）", small = true)
                    }
                    if (selected != null) {
                        LinkButton(
                            onClick = { model.selectModel(null) },
                            contentPadding = PaddingValues(start = 8.dp, end = 0.dp, top = 4.dp, bottom = 4.dp),
                        ) { Text("切换") }
                    }
                }
            }
        }

        // 本机推理运行时只读状态卡（仅只读检查文件与 ABI，不在主进程加载原生库，不自动下载模型）
        item(key = "local-infer-runtime") {
            LocalInferRuntimeStatusCard()
        }

        // 已保存的 API 模型（支持按住拖动手柄自定义排序）
        if (orderedProfiles.isNotEmpty()) {
            item(key = "section-saved") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SectionTitle("已保存的 API 模型")
                    if (canDragProfiles) {
                        Muted("按住右侧手柄可上下拖动排序，同步生效于助手模型切换列表。", small = true)
                    }
                }
            }
            itemsIndexed(orderedProfiles, key = { _, item -> "profile:${item.id}" }) { _, profile ->
                val dragKey = "profile:${profile.id}"
                val dragging = reorderState.isDragging(dragKey)
                val channel = ModelChannel.match(profile.address)?.channel
                val displayModel = remember(snapshot.options, profile) {
                    snapshot.displayLabelForModel(profile.address, profile.model, profile.id)
                }
                val effortBadge = remember(profile) {
                    reasoningBadgeText(profile.address, profile.model, profile.reasoningEffort)
                }
                Panel(
                    modifier = Modifier
                        .dragReorderItem(reorderState, dragKey)
                        .then(
                            if (dragging) Modifier.border(
                                1.5.dp,
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.shapes.large,
                            ) else Modifier,
                        ),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            Modifier
                                .weight(1f)
                                .clip(MaterialTheme.shapes.small)
                                .actionFeedback(label = "配置 ${profile.name}") { nav.navigate("model-config/${profile.id}") }
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (channel == null) Glyph(AppIcons.SmartToy) else ChannelGlyph(channel)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    profile.name,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Muted(displayModel, small = true)
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (selected == profile.id) ModelBadge("正在使用", highlighted = true)
                                    if (effortBadge != null) ModelBadge(effortBadge)
                                }
                            }
                        }
                        if (selected != profile.id) {
                            LinkButton(
                                onClick = { model.selectModel(profile.id) },
                                contentPadding = if (canDragProfiles) {
                                    PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                                } else {
                                    PaddingValues(start = 8.dp, end = 0.dp, top = 4.dp, bottom = 4.dp)
                                },
                            ) { Text("使用") }
                        }
                        if (canDragProfiles) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .dragReorderHandle(reorderState, dragKey)
                                    .semantics { contentDescription = "拖动排序 ${profile.name}" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    AppIcons.DragHandle,
                                    contentDescription = "拖动排序",
                                    tint = if (dragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 官方渠道直接展示在模型管理主页面，消除多余的「添加 API 渠道」次页面
        item(key = "section-official") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionTitle("官方渠道")
                Muted("点选官方渠道即可配置 API Key、选择或排序模型及设置思考强度。", small = true)
            }
        }
        itemsIndexed(ModelChannel.entries, key = { _, provider -> "channel:${provider.name}" }) { _, provider ->
            val savedProfile = savedByChannel[provider]
            val defaultItem = remember(snapshot.options, provider) { snapshot.effectiveDefaultModel(provider) }
            val activeModelId = savedProfile?.model ?: defaultItem.id
            val displayModel = remember(snapshot.options, provider, savedProfile, defaultItem) {
                if (savedProfile != null) snapshot.displayLabelForModel(savedProfile.address, savedProfile.model, savedProfile.id)
                else defaultItem.displayName
            }
            val effectiveEffort = remember(snapshot.options, provider, activeModelId, savedProfile) {
                snapshot.effectiveChannelEffort(provider, activeModelId, savedProfile)
            }
            val effortBadge = remember(provider, activeModelId, effectiveEffort, savedProfile) {
                reasoningBadgeText(savedProfile?.address ?: provider.address, activeModelId, effectiveEffort)
            }
            val isInUse = savedProfile != null && savedProfile.id == selected
            Panel {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .actionFeedback(label = provider.title) {
                            if (savedProfile != null) nav.navigate("model-config/${savedProfile.id}")
                            else nav.navigate("model-config/channel/${provider.name}")
                        }
                        .padding(vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChannelGlyph(provider)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                provider.title,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            when {
                                isInUse -> ModelBadge("使用中", highlighted = true)
                                savedProfile != null -> ModelBadge("已配置", highlighted = true)
                                else -> ModelBadge("未配置")
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = displayModel,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (effortBadge != null) {
                                ModelBadge(effortBadge)
                            }
                        }
                    }
                    Icon(
                        AppIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 第三方 / 自定义渠道直达入口
        item(key = "section-custom") { SectionTitle("第三方 / 自定义渠道") }
        item(key = "custom-channel") {
            Panel {
                MenuRow(
                    AppIcons.Tune,
                    "添加自定义 API 渠道",
                    "兼容 Chat Completions 的任意 HTTPS 网关与自托管模型",
                ) {
                    nav.navigate("model-config/custom")
                }
            }
        }
    }
}

@Composable
internal fun ModelProfileScreen(
    snapshot: Snapshot,
    profile: ModelProfile?,
    presetChannel: ModelChannel?,
    isNew: Boolean,
    active: Boolean,
    model: WorkbenchModel,
    nav: NavController,
) {
    if (profile == null && !isNew) {
        Page("模型配置", back = { nav.popBackStack() }) { Muted("这条模型配置已不可用。") }
        return
    }
    val id = rememberSaveable(profile?.id, presetChannel?.name) { profile?.id ?: UUID.randomUUID().toString() }
    val matched = remember(profile?.address) { profile?.address?.let { ModelChannel.match(it) } }
    var channelId by rememberSaveable(id) {
        mutableStateOf(
            when {
                !isNew -> matched?.channel?.name ?: "custom"
                presetChannel != null -> presetChannel.name
                else -> "custom"
            },
        )
    }
    val channel = ModelChannel.entries.firstOrNull { it.name == channelId }
    val initialPrefsScope = remember(channel, id) { catalogPrefsScope(channel, id) }
    val initialPrefs = remember(initialPrefsScope) { snapshot.catalogPrefs(initialPrefsScope) }
    val initialModelId = remember(id, profile?.model, channel) {
        profile?.model ?: channel?.let { snapshot.effectiveDefaultModel(it).id }.orEmpty()
    }
    val initialEffort = remember(id, profile?.reasoningEffort, channel, initialModelId) {
        val raw = profile?.reasoningEffort ?: initialPrefs.defaultReasoningEffort
        val addr = profile?.address ?: channel?.address.orEmpty()
        if (addr.isNotEmpty() && initialModelId.isNotEmpty()) {
            compatibleReasoningEffort(addr, initialModelId, raw).orEmpty()
        } else {
            raw
        }
    }

    var name by rememberSaveable(id) { mutableStateOf(profile?.name.orEmpty()) }
    var address by rememberSaveable(id) { mutableStateOf(profile?.address.orEmpty()) }
    var modelId by rememberSaveable(id) { mutableStateOf(initialModelId) }
    var routeIndex by rememberSaveable(id) { mutableIntStateOf(matched?.routeIndex ?: 0) }
    var workspace by rememberSaveable(id) { mutableStateOf(matched?.workspace.orEmpty()) }
    var effort by rememberSaveable(id) { mutableStateOf(initialEffort) }
    var advanced by rememberSaveable(id) { mutableStateOf(false) }
    var showKeyGuide by rememberSaveable(id) { mutableStateOf(isNew) }
    var pickingModel by rememberSaveable(id) { mutableStateOf(false) }
    var key by remember(id) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var catalogJob by remember { mutableStateOf<Job?>(null) }
    var liveModels by remember { mutableStateOf(emptyList<String>()) }
    var catalogMessage by remember { mutableStateOf("") }
    var modelChecks by remember(id) { mutableStateOf<Map<String, ModelCheckState>>(emptyMap()) }
    var verificationJob by remember(id) { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val testing by model.testing.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    DisposableEffect(id) { onDispose { verificationJob?.cancel() } }

    fun clearCatalog() {
        catalogJob?.cancel()
        catalogJob = null
        liveModels = emptyList()
        catalogMessage = ""
        verificationJob?.cancel()
        verificationJob = null
        modelChecks = emptyMap()
    }

    val goBack = {
        if (pickingModel) pickingModel = false else nav.popBackStack()
        Unit
    }
    BackHandler(enabled = pickingModel) {
        if (!saving) pickingModel = false
    }

    val route = channel?.routes?.getOrNull(routeIndex)
    val targetName = name.trim().ifBlank { channel?.title.orEmpty() }
    val targetAddress = if (route == null) address.trim() else route.addressFor(workspace).orEmpty()
    val targetModel = modelId.trim()
    val prefsScope = remember(channel, id) { catalogPrefsScope(channel, id) }
    val catalogPrefs = remember(snapshot.options, prefsScope) { snapshot.catalogPrefs(prefsScope) }
    val managedModels = remember(channel, liveModels, catalogPrefs, targetModel) {
        resolveManagedModels(channel, liveModels, catalogPrefs, targetModel)
    }
    val currentModelItem = managedModels.firstOrNull { it.id == targetModel }
    val currentModelDisplay = currentModelItem?.displayName
        ?: channel?.displayNameFor(targetModel).orEmpty().ifBlank { targetModel }
    val reasoning = remember(targetAddress, targetModel, channel) {
        if (targetModel.isBlank()) emptyList()
        else channel?.reasoningEfforts(targetModel) ?: reasoningEffortsFor(targetAddress, targetModel)
    }
    val targetEffort = remember(targetAddress, targetModel, effort, channel, reasoning) {
        val clean = effort.trim()
        if (clean.isEmpty()) ""
        else if (clean in reasoning) clean
        else compatibleReasoningEffort(targetAddress, targetModel, clean).orEmpty()
    }
    val reuse = profile?.canReuseKey(targetAddress) == true
    val credentialValid = if (key.isBlank()) reuse else isModelApiKey(key.trim())
    val valid = targetName.isNotBlank() && targetModel.isNotBlank() && ModelEndpoint.url(targetAddress) != null && credentialValid
    val addressMatchesSaved = profile != null && ModelEndpoint.url(profile.address) == ModelEndpoint.url(targetAddress)
    val canAutoPersistProfile = profile != null && addressMatchesSaved && key.isBlank() && !saving
    val unchanged = profile != null && addressMatchesSaved &&
        profile.model == targetModel && profile.name == targetName && profile.reasoningEffort == targetEffort && key.isBlank()
    val refreshing = catalogJob != null
    val publicCatalog = publicModelCatalog(targetAddress) != null
    val canRefresh = channel != null && targetAddress.isNotEmpty() && (publicCatalog || credentialValid)

    fun resolveEffortAfterModelChange(nextModel: String): String {
        val nextOptions = channel?.reasoningEfforts(nextModel) ?: reasoningEffortsFor(targetAddress, nextModel)
        return effort.takeIf { it.isNotEmpty() && it in nextOptions }.orEmpty()
    }

    fun selectModelId(nextModel: String, quiet: Boolean = false) {
        val clean = nextModel.trim()
        val nextEffort = resolveEffortAfterModelChange(clean)
        modelId = clean
        effort = nextEffort
        if (clean.isEmpty()) return
        val label = managedModels.firstOrNull { it.id == clean }?.displayName
            ?: channel?.displayNameFor(clean) ?: clean
        val notice = if (quiet) null else "已选用模型：$label"
        if (profile == null) {
            val updated = if (channel != null) catalogPrefs.withDefaultModel(clean) else catalogPrefs
            model.saveCatalogPrefs(prefsScope, updated.withDefaultReasoningEffort(nextEffort), noticeText = notice)
        } else if (canAutoPersistProfile) {
            model.updateModelSelection(id, clean, nextEffort, noticeText = notice)
        }
    }

    fun selectReasoningEffort(nextEffort: String) {
        effort = nextEffort
        val notice = "当前思考强度：${reasoningLabel(nextEffort)}"
        if (profile == null) {
            model.saveCatalogPrefs(prefsScope, catalogPrefs.withDefaultReasoningEffort(nextEffort), noticeText = notice)
        } else if (canAutoPersistProfile && targetModel.isNotEmpty()) {
            model.updateModelSelection(id, targetModel, nextEffort, noticeText = notice)
        }
    }

    fun runModelVerification(checkModelId: String, checkEffort: String = "", onFinished: (ModelResult) -> Unit = {}) {
        val clean = checkModelId.trim()
        if (clean.isEmpty() || verificationJob?.isActive == true) return
        modelChecks = modelChecks + (clean to ModelCheckState.Checking)
        verificationJob = model.verifyModel(
            profileId = if (profile != null) id else null,
            address = targetAddress,
            modelId = clean,
            draftKey = key,
            reasoningEffort = checkEffort,
        ) { result ->
            val state = when (result) {
                is ModelResult.Reply -> ModelCheckState.Available(result.reportedTokens)
                is ModelResult.Failure -> ModelCheckState.Failed(result.reason)
            }
            modelChecks = modelChecks + (clean to state)
            onFinished(result)
        }
    }

    fun refreshCatalog() {
        if (channel == null || !canRefresh || catalogJob != null || saving) return
        catalogMessage = ""
        val request = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val current = model.refreshModelCatalog(id, targetAddress, key)
                val collapsed = channel.collapseLatestOfficialIds(current)
                liveModels = current
                catalogMessage = if (publicCatalog) {
                    "已从官方文档同步，同系列仅保留最新款（共 ${collapsed.size} 款）。"
                } else {
                    "已从供应商目录同步，同系列仅保留最新款（共 ${collapsed.size} 款）。"
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (error: ModelCatalogException) {
                catalogMessage = error.message.orEmpty()
            } catch (_: Exception) {
                catalogMessage = "暂时无法读取官方目录，可使用内置最新款或手动添加模型。"
            } finally {
                if (catalogJob == coroutineContext[Job]) catalogJob = null
            }
        }
        catalogJob = request
        request.start()
    }

    if (pickingModel) {
        ModelCatalogManageView(
            channel = channel,
            models = managedModels,
            selectedModelId = targetModel,
            catalogPrefs = catalogPrefs,
            refreshing = refreshing,
            canRefresh = canRefresh,
            catalogMessage = catalogMessage,
            canVerify = ModelEndpoint.url(targetAddress) != null && credentialValid,
            testing = testing,
            modelChecks = modelChecks,
            onBack = { pickingModel = false },
            onRefresh = ::refreshCatalog,
            onPick = { item ->
                selectModelId(item.id)
                pickingModel = false
            },
            onSetDefault = { item ->
                val updated = catalogPrefs.withDefaultModel(item.id)
                model.saveCatalogPrefs(prefsScope, updated, noticeText = "已将「${item.displayName}」设为默认模型")
            },
            onSaveCustom = { newId, newName, setAsDefault ->
                val cleanId = newId.trim()
                val updated = catalogPrefs.withAddedCustom(cleanId, newName, setAsDefault)
                val nextEffort = resolveEffortAfterModelChange(cleanId)
                modelId = cleanId
                effort = nextEffort
                model.saveCatalogPrefs(
                    scope = prefsScope,
                    prefs = updated.withDefaultReasoningEffort(nextEffort),
                    syncProfileId = if (canAutoPersistProfile) id else null,
                    syncModelId = if (canAutoPersistProfile) cleanId else null,
                    syncEffort = if (canAutoPersistProfile) nextEffort else null,
                    noticeText = "已保存并选用模型：${newName.trim().ifBlank { cleanId }}",
                )
            },
            onEditModel = { item, newId, newName, setAsDefault ->
                val cleanId = newId.trim()
                val storedName = if (item.isOfficial && channel != null && newName.trim() == channel.displayNameFor(cleanId)) {
                    ""
                } else {
                    newName
                }
                val basePrefs = catalogPrefs.withEditedItem(item, cleanId, storedName)
                val updated = if (setAsDefault) basePrefs.withDefaultModel(cleanId) else basePrefs
                val editingCurrent = targetModel == item.id
                val nextEffort = if (editingCurrent) resolveEffortAfterModelChange(cleanId) else effort
                if (editingCurrent) {
                    modelId = cleanId
                    effort = nextEffort
                }
                model.saveCatalogPrefs(
                    scope = prefsScope,
                    prefs = updated,
                    syncProfileId = if (editingCurrent && canAutoPersistProfile) id else null,
                    syncModelId = if (editingCurrent && canAutoPersistProfile) cleanId else null,
                    syncEffort = if (editingCurrent && canAutoPersistProfile) nextEffort else null,
                    noticeText = "模型信息已保存",
                )
            },
            onDeleteItems = { targets ->
                val updated = catalogPrefs.withDeletedItems(targets)
                val remaining = resolveManagedModels(channel, liveModels, updated)
                val deletedCurrent = targets.any { it.id == targetModel }
                val fallbackId = if (deletedCurrent) {
                    remaining.firstOrNull { it.isDefault }?.id ?: remaining.firstOrNull()?.id.orEmpty()
                } else targetModel
                val nextEffort = if (deletedCurrent) resolveEffortAfterModelChange(fallbackId) else effort
                if (deletedCurrent) {
                    modelId = fallbackId
                    effort = nextEffort
                }
                val notice = if (targets.size == 1) "已删除模型：${targets.first().displayName}"
                else "已批量删除 ${targets.size} 个模型"
                model.saveCatalogPrefs(
                    scope = prefsScope,
                    prefs = updated,
                    syncProfileId = if (deletedCurrent && canAutoPersistProfile && fallbackId.isNotEmpty()) id else null,
                    syncModelId = if (deletedCurrent && canAutoPersistProfile && fallbackId.isNotEmpty()) fallbackId else null,
                    syncEffort = if (deletedCurrent && canAutoPersistProfile && fallbackId.isNotEmpty()) nextEffort else null,
                    noticeText = notice,
                )
            },
            onMoveItem = { fromIndex, toIndex ->
                val currentIds = managedModels.map { it.id }
                val updated = catalogPrefs.withMovedItem(currentIds, fromIndex, toIndex)
                model.saveCatalogPrefs(prefsScope, updated)
            },
            onSaveOrder = { orderedIds ->
                val updated = catalogPrefs.withOrderedIds(orderedIds)
                model.saveCatalogPrefs(prefsScope, updated)
            },
            onPinItemsToTop = { selectedIds ->
                val currentIds = managedModels.map { it.id }
                val updated = catalogPrefs.withPinnedToTop(currentIds, selectedIds)
                model.saveCatalogPrefs(prefsScope, updated, noticeText = "已置顶所选模型")
            },
            onRestoreOfficial = {
                val updated = catalogPrefs.withRestoredOfficialDefaults()
                model.saveCatalogPrefs(prefsScope, updated, noticeText = "已恢复官方最新模型列表")
            },
            onVerifyModel = { checkId, onResult ->
                runModelVerification(checkId, if (checkId == targetModel) targetEffort else "", onResult)
            },
        )
        return
    }

    val currentCheck = modelChecks[targetModel]
    Page(
        title = channel?.title ?: if (isNew) "自定义渠道" else "模型配置",
        back = { if (!saving) goBack() },
        trailing = {
            if (profile != null && channel != null) {
                ActionIcon(onClick = { nav.navigate("model-config/channel/${channel.name}") }) {
                    Icon(AppIcons.Add, "新增同渠道配置")
                }
            }
        },
    ) {
        if (profile != null) {
            Panel {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (channel != null) ChannelGlyph(channel) else Glyph(AppIcons.SmartToy)
                        Column {
                            Text(targetName, fontWeight = FontWeight.SemiBold)
                            Muted(if (active) "当前对话正在使用此配置" else "已保存，未设为当前对话模型", small = true)
                        }
                    }
                    if (!active) {
                        LinkButton(onClick = { model.selectModel(id) }) { Text("设为使用") }
                    }
                }
            }
        }

        // 核心区域：模型选择、管理与直观可见的思考强度选择器（即时自动持久化）
        Panel {
            val subtitle = buildString {
                if (targetModel.isEmpty()) {
                    append("选择、管理或手动添加模型")
                } else {
                    append(currentModelDisplay)
                    if (!currentModelDisplay.equals(targetModel, ignoreCase = true)) {
                        append(" ($targetModel)")
                    }
                    if (currentModelItem?.isDefault == true) append(" · 默认")
                }
            }
            MenuRow(
                title = "选择与管理模型",
                detail = subtitle,
                leading = {
                    if (channel != null) ChannelGlyph(channel, size = 38.dp) else Glyph(AppIcons.SmartToy)
                },
            ) {
                pickingModel = true
            }
            if (reasoning.isNotEmpty()) {
                HcInsetDivider()
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("思考强度", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    ModelBadge("当前：${reasoningLabel(targetEffort)}", highlighted = true)
                }
                val effortOptions = remember(reasoning) { listOf("") + reasoning }
                ScrollChips(
                    labels = effortOptions.map(::reasoningLabel),
                    selected = reasoningLabel(targetEffort),
                ) { pickedLabel ->
                    val chosen = effortOptions.firstOrNull { reasoningLabel(it) == pickedLabel }.orEmpty()
                    if (chosen != targetEffort || effort != chosen) {
                        selectReasoningEffort(chosen)
                    }
                }
                Muted(
                    if (profile == null || canAutoPersistProfile) "选择的思考强度会立即保存。"
                    else "保存配置后，模型和思考强度将应用到变更后的接入信息。",
                    small = true,
                )
            }
            currentCheck?.let { check ->
                VerificationBanner(targetModel, check)
            }
        }

        // 凭据与接入信息
        Panel {
            if (channel == null) {
                OutlinedTextField(
                    name, { name = it.take(40) }, Modifier.fillMaxWidth(),
                    label = { Text("配置名称") }, singleLine = true, enabled = !saving,
                )
                OutlinedTextField(
                    address, {
                        if (address != it) {
                            key = ""
                            clearCatalog()
                        }
                        address = it.take(500)
                    }, Modifier.fillMaxWidth(),
                    label = { Text("HTTPS 地址") },
                    placeholder = { Text("https://example.com/v1") }, singleLine = true, enabled = !saving,
                )
            }
            OutlinedTextField(
                key,
                {
                    if (key != it) clearCatalog()
                    key = it.take(2000)
                },
                Modifier.fillMaxWidth(),
                label = { Text("API Key") },
                singleLine = true,
                placeholder = { if (reuse) Text("已加密保存，留空沿用") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                isError = key.isNotBlank() && !credentialValid,
                enabled = !saving,
            )
            if (channel != null && route != null) {
                MenuRow(
                    AppIcons.Tune,
                    "详细配置",
                    if (advanced) "点按收起" else if (channel.routes.size > 1) route.label else "配置名称与接入地址",
                ) { advanced = !advanced }
                if (advanced) {
                    OutlinedTextField(
                        name, { name = it.take(40) }, Modifier.fillMaxWidth(),
                        label = { Text("配置名称") }, placeholder = { Text(channel.title) },
                        singleLine = true, enabled = !saving,
                    )
                    if (channel.routes.size > 1) {
                        ConfigChoice("接入区域", route.label, channel.routes.indices.toList(), { channel.routes[it].label }) {
                            if (routeIndex != it) {
                                routeIndex = it
                                workspace = ""
                                key = ""
                                clearCatalog()
                            }
                        }
                    }
                    if (route.workspaceRegion != null) {
                        OutlinedTextField(
                            workspace,
                            {
                                if (workspace != it) {
                                    key = ""
                                    clearCatalog()
                                }
                                workspace = it.take(64)
                            },
                            Modifier.fillMaxWidth(),
                            label = { Text(if (route.baseAddress == null) "业务空间 ID" else "业务空间 ID（可选）") },
                            singleLine = true,
                            isError = workspace.isNotBlank() && targetAddress.isEmpty(),
                            enabled = !saving,
                        )
                    }
                    if (targetAddress.isNotEmpty()) Muted(targetAddress, small = true)
                    if (!isNew) LinkButton(onClick = {
                        address = targetAddress
                        clearCatalog()
                        channelId = "custom"
                    }) { Text("改用自定义地址") }
                }
            }
        }

        if (channel != null && route != null) {
            Panel {
                MenuRow(
                    title = "获取 API Key",
                    detail = if (showKeyGuide) (if (channel.routes.size > 1) route.label else "查看官方密钥获取说明") else "展开官方密钥获取指引",
                    leading = { ChannelGlyph(channel, size = 36.dp) },
                ) { showKeyGuide = !showKeyGuide }
                if (showKeyGuide) {
                    Muted(route.keySteps)
                    LinkButton(onClick = {
                        runCatching { uriHandler.openUri(route.keyPage) }
                            .onFailure { model.notify("无法打开官网，请检查设备的浏览器设置。") }
                    }) { Text("打开官方密钥页面") }
                }
            }
        }

        Muted(
            if (isNew) "可直接点击「验证模型」测试是否可用，保存后即可在模型管理中选择使用。"
            else "「验证模型」会向当前所选模型发送一条测试消息，无需先退出页面。",
            small = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton(
                onClick = {
                    val editor = nav.currentBackStackEntry
                    saving = true
                    model.saveModel(id, !isNew, targetName, targetAddress, targetModel, key, targetEffort) { succeeded ->
                        saving = false
                        if (succeeded) {
                            key = ""
                            if (isNew && nav.currentBackStackEntry == editor) nav.popBackStack()
                        }
                    }
                },
                enabled = valid && !unchanged && !testing && !saving,
            ) { Text(if (saving) "保存中…" else "保存配置") }
            OutlineButton(
                onClick = {
                    runModelVerification(targetModel, targetEffort) { result ->
                        when (result) {
                            is ModelResult.Reply -> model.notify("模型「$currentModelDisplay」验证通过，可正常使用")
                            is ModelResult.Failure -> model.notify(result.reason)
                        }
                    }
                },
                enabled = valid && !testing && !saving,
            ) { Text(if (testing) "验证中…" else "验证模型") }
        }
        if (profile != null) {
            LinkButton(onClick = { deleting = true }, enabled = !testing && !saving) {
                Text("删除此配置", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("删除模型配置？") },
            text = { Text(if (active) "删除后将切回本机助手，历史会话和用量记录仍可查看。" else "历史会话和用量记录仍可查看。") },
            confirmButton = {
                LinkButton(onClick = { deleting = false; model.clearModel(id) { nav.popBackStack() } }) { Text("删除") }
            },
            dismissButton = {
                LinkButton(onClick = { deleting = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ModelCatalogManageView(
    channel: ModelChannel?,
    models: List<ManagedModelItem>,
    selectedModelId: String,
    catalogPrefs: ChannelCatalogPrefs,
    refreshing: Boolean,
    canRefresh: Boolean,
    catalogMessage: String,
    canVerify: Boolean,
    testing: Boolean,
    modelChecks: Map<String, ModelCheckState>,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onPick: (ManagedModelItem) -> Unit,
    onSetDefault: (ManagedModelItem) -> Unit,
    onSaveCustom: (id: String, displayName: String, setAsDefault: Boolean) -> Unit,
    onEditModel: (item: ManagedModelItem, newId: String, newName: String, setAsDefault: Boolean) -> Unit,
    onDeleteItems: (List<ManagedModelItem>) -> Unit,
    onMoveItem: (fromIndex: Int, toIndex: Int) -> Unit,
    onSaveOrder: (List<String>) -> Unit,
    onPinItemsToTop: (Set<String>) -> Unit,
    onRestoreOfficial: () -> Unit,
    onVerifyModel: (modelId: String, onResult: (ModelResult) -> Unit) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var batchMode by rememberSaveable { mutableStateOf(false) }
    var checkedIds by remember { mutableStateOf(emptySet<String>()) }
    var addingCustom by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<ManagedModelItem?>(null) }
    var pendingDelete by remember { mutableStateOf<List<ManagedModelItem>>(emptyList()) }
    var confirmingRestore by remember { mutableStateOf(false) }
    var draftModels by remember { mutableStateOf(models) }
    val listState = rememberLazyListState()

    val cleanQuery = query.trim()
    val canReorder = cleanQuery.isEmpty() && draftModels.size >= 2

    val reorderState = rememberLazyDragReorderState(
        listState = listState,
        keys = draftModels.map { it.id },
        onMove = { from, to ->
            if (canReorder && from in draftModels.indices && to in draftModels.indices && from != to) {
                val mutable = draftModels.toMutableList()
                val moved = mutable.removeAt(from)
                mutable.add(to, moved)
                draftModels = mutable
            }
        },
        onDragFinished = {
            if (canReorder) onSaveOrder(draftModels.map { it.id })
        },
    )

    LaunchedEffect(models) {
        if (reorderState.draggingKey == null) {
            draftModels = models
        }
    }

    val visible = remember(draftModels, cleanQuery) {
        if (cleanQuery.isEmpty()) draftModels
        else draftModels.filter {
            it.displayName.contains(cleanQuery, ignoreCase = true) ||
                it.id.contains(cleanQuery, ignoreCase = true)
        }
    }
    val validCheckedIds = remember(checkedIds, draftModels) {
        val existing = draftModels.mapTo(hashSetOf()) { it.id }
        checkedIds.filterTo(linkedSetOf()) { it in existing }
    }
    val allVisibleChecked = visible.isNotEmpty() && visible.all { it.id in validCheckedIds }

    BackHandler(enabled = batchMode) {
        batchMode = false
        checkedIds = emptySet()
    }

    ListPage(
        title = if (batchMode) "已选 ${validCheckedIds.size} 项" else "选择与管理模型",
        back = {
            if (batchMode) {
                batchMode = false
                checkedIds = emptySet()
            } else {
                onBack()
            }
        },
        state = listState,
        trailing = {
            if (batchMode) {
                LinkButton(onClick = {
                    checkedIds = if (allVisibleChecked) emptySet() else visible.mapTo(linkedSetOf()) { it.id }
                }) { Text(if (allVisibleChecked) "取消全选" else "全选") }
                LinkButton(onClick = {
                    batchMode = false
                    checkedIds = emptySet()
                }) { Text("完成") }
            } else {
                if (draftModels.isNotEmpty()) {
                    ActionIcon(onClick = { batchMode = true; checkedIds = emptySet() }) {
                        Icon(AppIcons.Checklist, "批量管理")
                    }
                }
                ActionIcon(onClick = { addingCustom = true }) {
                    Icon(AppIcons.Add, "手动添加模型")
                }
            }
        },
    ) {
        item(key = "search-bar") {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(150) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("搜索模型名称或 ID") },
                leadingIcon = { Icon(AppIcons.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(AppIcons.Close, "清空搜索") }
                    }
                },
                singleLine = true,
            )
        }

        if (batchMode) {
            item(key = "batch-bar") {
                Panel {
                    Muted(
                        if (canReorder) "勾选可批量置顶或删除，按住右侧手柄可上下拖动排序。"
                        else "搜索状态下请先清空搜索词再拖动排序，当前可批量勾选删除。",
                        small = true,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlineButton(
                            onClick = {
                                onPinItemsToTop(validCheckedIds)
                                checkedIds = emptySet()
                            },
                            enabled = validCheckedIds.isNotEmpty() && canReorder,
                        ) { Text("置顶选中") }
                        OutlineButton(
                            onClick = {
                                pendingDelete = draftModels.filter { it.id in validCheckedIds }
                            },
                            enabled = validCheckedIds.isNotEmpty(),
                        ) {
                            Text(
                                "批量删除 (${validCheckedIds.size})",
                                color = if (validCheckedIds.isNotEmpty()) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        } else {
            item(key = "action-bar") {
                Panel {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlineButton(onClick = { addingCustom = true }) {
                            Icon(AppIcons.Add, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("手动添加")
                        }
                        if (channel != null) {
                            OutlineButton(onClick = onRefresh, enabled = canRefresh && !refreshing) {
                                Text(if (refreshing) "刷新中…" else "刷新官方")
                            }
                        }
                    }
                    if (channel != null && catalogPrefs.hasOfficialCustomizations) {
                        LinkButton(onClick = { confirmingRestore = true }) { Text("恢复官方最新默认列表") }
                    }
                    if (catalogMessage.isNotEmpty()) {
                        Muted(catalogMessage, small = true)
                    } else if (channel != null) {
                        Muted("按住右侧手柄可上下拖动排序；同系列默认仅保留最新款，其他型号请点「手动添加」。", small = true)
                    } else {
                        Muted("可手动保存多个模型，按住右侧手柄可自定义拖动排序，并支持实时验证可用性。", small = true)
                    }
                }
            }
        }

        if (visible.isEmpty()) {
            item(key = "empty-models") {
                Empty(
                    icon = AppIcons.SmartToy,
                    title = if (draftModels.isEmpty()) "暂无可用模型" else "没有匹配的模型",
                    detail = if (draftModels.isEmpty()) "点击右上角「+」手动添加模型，或恢复官方最新列表。"
                    else "可以换个关键词搜索，或直接手动添加该模型 ID。",
                    action = "手动添加模型",
                ) { addingCustom = true }
            }
        } else {
            itemsIndexed(visible, key = { _, item -> item.id }) { index, item ->
                val isSelected = item.id == selectedModelId
                val isChecked = item.id in validCheckedIds
                val checkState = modelChecks[item.id]
                val dragging = reorderState.isDragging(item.id)
                Panel(
                    modifier = Modifier
                        .dragReorderItem(reorderState, item.id)
                        .then(
                            if (dragging) Modifier.border(
                                1.5.dp,
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.shapes.large,
                            ) else Modifier,
                        ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(MaterialTheme.shapes.small)
                                .actionFeedback(
                                    action = {
                                        if (batchMode) {
                                            checkedIds = if (isChecked) validCheckedIds - item.id else validCheckedIds + item.id
                                        } else {
                                            onPick(item)
                                        }
                                    },
                                )
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (batchMode) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        checkedIds = if (checked) validCheckedIds + item.id else validCheckedIds - item.id
                                    },
                                )
                            } else {
                                if (channel != null) ChannelGlyph(channel) else Glyph(AppIcons.SmartToy)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = item.displayName,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!item.displayName.equals(item.id, ignoreCase = true)) {
                                    Muted(item.id, small = true)
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (item.isDefault) ModelBadge("默认", highlighted = true)
                                    if (!item.isOfficial) ModelBadge("手动")
                                    else if (item.isEdited) ModelBadge("已修改")
                                    when (checkState) {
                                        is ModelCheckState.Checking -> ModelBadge("验证中…")
                                        is ModelCheckState.Available -> ModelBadge("可用", highlighted = true)
                                        is ModelCheckState.Failed -> ModelBadge("不可用", error = true)
                                        null -> Unit
                                    }
                                }
                            }
                        }
                        if (!batchMode) {
                            RadioButton(selected = isSelected, onClick = { onPick(item) })
                            var menuOpen by remember { mutableStateOf(false) }
                            Box {
                                ActionIcon(onClick = { menuOpen = true }) {
                                    Icon(AppIcons.MoreVert, "更多操作 ${item.displayName}")
                                }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    if (!item.isDefault) {
                                        DropdownMenuItem(
                                            text = { Text("设为默认模型") },
                                            leadingIcon = { Icon(AppIcons.StarOutline, null) },
                                            onClick = {
                                                menuOpen = false
                                                onSetDefault(item)
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("验证是否可用") },
                                        leadingIcon = { Icon(AppIcons.VerifiedUser, null) },
                                        enabled = canVerify && !testing,
                                        onClick = {
                                            menuOpen = false
                                            onVerifyModel(item.id) {}
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("修改名称 / ID") },
                                        leadingIcon = { Icon(AppIcons.Edit, null) },
                                        onClick = {
                                            menuOpen = false
                                            editingItem = item
                                        },
                                    )
                                    if (canReorder && index > 0) {
                                        DropdownMenuItem(
                                            text = { Text("上移一位") },
                                            leadingIcon = { Icon(AppIcons.ArrowUpward, null) },
                                            onClick = {
                                                menuOpen = false
                                                onMoveItem(index, index - 1)
                                            },
                                        )
                                    }
                                    if (canReorder && index < visible.lastIndex) {
                                        DropdownMenuItem(
                                            text = { Text("下移一位") },
                                            leadingIcon = { Icon(AppIcons.ArrowDownward, null) },
                                            onClick = {
                                                menuOpen = false
                                                onMoveItem(index, index + 1)
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("删除模型", color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = {
                                            Icon(AppIcons.DeleteOutline, null, tint = MaterialTheme.colorScheme.error)
                                        },
                                        onClick = {
                                            menuOpen = false
                                            pendingDelete = listOf(item)
                                        },
                                    )
                                }
                            }
                        }
                        if (canReorder) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .dragReorderHandle(reorderState, item.id)
                                    .semantics { contentDescription = "拖动排序 ${item.displayName}" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    AppIcons.DragHandle,
                                    contentDescription = "拖动排序",
                                    tint = if (dragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (checkState is ModelCheckState.Failed) {
                        Text(
                            text = checkState.reason,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (checkState is ModelCheckState.Available) {
                        val tokenInfo = checkState.tokens?.let { " · 消耗 $it Token" }.orEmpty()
                        Muted("验证通过，该模型可正常调用$tokenInfo", small = true)
                    }
                }
            }
        }
    }

    if (addingCustom) {
        ModelItemEditorDialog(
            title = "手动添加模型",
            initialId = "",
            initialDisplayName = "",
            initialDefault = draftModels.isEmpty(),
            channel = channel,
            canVerify = canVerify,
            testing = testing,
            onDismiss = { addingCustom = false },
            onVerify = onVerifyModel,
            onConfirm = { newId, newName, setAsDefault ->
                addingCustom = false
                onSaveCustom(newId, newName, setAsDefault)
            },
        )
    }

    editingItem?.let { current ->
        ModelItemEditorDialog(
            title = if (current.isOfficial) "修改官方模型" else "修改手动模型",
            initialId = current.id,
            initialDisplayName = current.displayName,
            initialDefault = current.isDefault,
            channel = channel,
            canVerify = canVerify,
            testing = testing,
            onDismiss = { editingItem = null },
            onVerify = onVerifyModel,
            onConfirm = { newId, newName, setAsDefault ->
                editingItem = null
                onEditModel(current, newId, newName, setAsDefault)
            },
        )
    }

    if (pendingDelete.isNotEmpty()) {
        val count = pendingDelete.size
        val hasOfficial = pendingDelete.any { it.isOfficial }
        AlertDialog(
            onDismissRequest = { pendingDelete = emptyList() },
            title = { Text(if (count == 1) "删除「${pendingDelete.first().displayName}」？" else "删除所选 $count 个模型？") },
            text = {
                Text(
                    if (hasOfficial) "删除后将从列表移除；官方模型随时可通过「恢复官方最新默认列表」还原。"
                    else "删除后将从已保存的手动模型列表移除。",
                )
            },
            confirmButton = {
                LinkButton(onClick = {
                    val toDelete = pendingDelete
                    pendingDelete = emptyList()
                    onDeleteItems(toDelete)
                    if (batchMode) {
                        checkedIds = emptySet()
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                LinkButton(onClick = { pendingDelete = emptyList() }) { Text("取消") }
            },
        )
    }

    if (confirmingRestore) {
        AlertDialog(
            onDismissRequest = { confirmingRestore = false },
            title = { Text("恢复官方最新默认列表？") },
            text = { Text("将恢复已删除或修改过的官方模型并重置排序与默认选项，你手动添加的模型会保留。") },
            confirmButton = {
                LinkButton(onClick = {
                    confirmingRestore = false
                    onRestoreOfficial()
                }) { Text("恢复") }
            },
            dismissButton = {
                LinkButton(onClick = { confirmingRestore = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ModelItemEditorDialog(
    title: String,
    initialId: String,
    initialDisplayName: String,
    initialDefault: Boolean,
    channel: ModelChannel?,
    canVerify: Boolean,
    testing: Boolean,
    onDismiss: () -> Unit,
    onVerify: (modelId: String, onResult: (ModelResult) -> Unit) -> Unit,
    onConfirm: (id: String, displayName: String, setAsDefault: Boolean) -> Unit,
) {
    var modelId by remember { mutableStateOf(initialId) }
    var displayName by remember { mutableStateOf(initialDisplayName) }
    var setAsDefault by remember { mutableStateOf(initialDefault) }
    var checkState by remember { mutableStateOf<ModelCheckState?>(null) }

    val cleanId = modelId.trim()
    val idValid = isValidModelId(cleanId)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = modelId,
                    onValueChange = {
                        modelId = it.take(150)
                        checkState = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("模型 ID") },
                    placeholder = { Text(channel?.modelId ?: "例如：deepseek-chat") },
                    singleLine = true,
                    isError = cleanId.isNotEmpty() && !idValid,
                )
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it.take(80) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("显示名称（可选）") },
                    placeholder = {
                        val hint = channel?.displayNameFor(cleanId)?.takeIf { it.isNotBlank() } ?: "留空自动使用模型 ID"
                        Text(hint)
                    },
                    singleLine = true,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .toggleable(value = setAsDefault, role = Role.Checkbox, onValueChange = { setAsDefault = it })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(checked = setAsDefault, onCheckedChange = null)
                    Text("设为该渠道默认模型", fontSize = 14.sp)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlineButton(
                        onClick = {
                            checkState = ModelCheckState.Checking
                            onVerify(cleanId) { result ->
                                checkState = when (result) {
                                    is ModelResult.Reply -> ModelCheckState.Available(result.reportedTokens)
                                    is ModelResult.Failure -> ModelCheckState.Failed(result.reason)
                                }
                            }
                        },
                        enabled = idValid && canVerify && !testing,
                    ) {
                        Text(if (checkState is ModelCheckState.Checking) "验证中…" else "验证是否可用")
                    }
                    if (!canVerify) {
                        Muted("填好地址和 Key 后可验证", small = true)
                    }
                }
                checkState?.let { state ->
                    VerificationBanner(cleanId, state)
                }
            }
        },
        confirmButton = {
            LinkButton(
                onClick = { onConfirm(cleanId, displayName.trim(), setAsDefault) },
                enabled = idValid && checkState !is ModelCheckState.Checking,
            ) { Text("保存") }
        },
        dismissButton = {
            LinkButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun VerificationBanner(modelId: String, state: ModelCheckState) {
    val colors = MaterialTheme.colorScheme
    when (state) {
        is ModelCheckState.Checking -> Muted("正在验证「$modelId」是否可用…", small = true)
        is ModelCheckState.Available -> {
            val tokens = state.tokens?.let { "（返回 $it Token）" }.orEmpty()
            Text(
                text = "验证通过：「$modelId」可正常调用$tokens",
                fontSize = 12.sp,
                color = colors.primary,
                fontWeight = FontWeight.Medium,
            )
        }
        is ModelCheckState.Failed -> {
            Text(
                text = "验证失败：${state.reason}",
                fontSize = 12.sp,
                color = colors.error,
            )
        }
    }
}

@Composable
private fun ModelBadge(text: String, highlighted: Boolean = false, error: Boolean = false) {
    val hc = hcColors
    val bg = when {
        error -> hc.error.copy(alpha = 0.14f)
        highlighted -> hc.accentSoft
        else -> hc.fillSecondary
    }
    val fg = when {
        error -> hc.error
        highlighted -> hc.label
        else -> hc.secondaryLabel
    }
    Box(
        modifier = Modifier
            .clip(ContinuousRoundedShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text, fontSize = 11.sp, lineHeight = 14.sp, color = fg, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun <T> ConfigChoice(title: String, selected: String, options: List<T>, label: (T) -> String, onPick: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlineButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$title · $selected", Modifier.weight(1f))
            Icon(AppIcons.ArrowDropDown, null)
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                val text = label(option)
                DropdownMenuItem(
                    text = { Text(text) },
                    trailingIcon = { if (text == selected) Icon(AppIcons.Check, null) },
                    onClick = {
                        expanded = false
                        onPick(option)
                    },
                )
            }
        }
    }
}

@Composable
internal fun ChatModelPicker(
    snapshot: Snapshot,
    profiles: List<ModelProfile>,
    selectedId: String?,
    sending: Boolean,
    onDismiss: () -> Unit,
    onPick: (String?) -> Unit,
    onManage: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择对话模型") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                item {
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text("本机助手")
                                Muted("离线规则引擎 · 无内置大模型", small = true)
                            }
                        },
                        leadingIcon = { Glyph(AppIcons.PhoneAndroid) },
                        trailingIcon = { if (selectedId == null) Icon(AppIcons.Check, "正在使用") },
                        enabled = !sending,
                        onClick = { onPick(null) },
                    )
                }
                itemsIndexed(profiles, key = { _, item -> item.id }) { _, profile ->
                    val displayModel = remember(snapshot.options, profile) {
                        snapshot.displayLabelForModel(profile.address, profile.model, profile.id)
                    }
                    val detail = listOfNotNull(
                        displayModel,
                        reasoningBadgeText(profile.address, profile.model, profile.reasoningEffort),
                    ).joinToString(" · ")
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(profile.name)
                                Muted(detail, small = true)
                            }
                        },
                        leadingIcon = {
                            val channel = ModelChannel.match(profile.address)?.channel
                            if (channel == null) Glyph(AppIcons.SmartToy) else ChannelGlyph(channel)
                        },
                        trailingIcon = { if (selectedId == profile.id) Icon(AppIcons.Check, "正在使用") },
                        enabled = !sending,
                        onClick = { onPick(profile.id) },
                    )
                }
            }
        },
        confirmButton = { LinkButton(onClick = onManage) { Text("模型管理") } },
        dismissButton = { LinkButton(onClick = onDismiss) { Text("取消") } },
    )
}

private data class ChannelIconVisual(
    val containerColor: Color,
    val contentScale: ContentScale,
    val padding: Dp = 0.dp,
    val scale: Float = 1f,
    val darkSurface: Boolean = false,
)

private fun channelIconVisual(channel: ModelChannel): ChannelIconVisual = when (channel) {
    ModelChannel.DEEPSEEK -> ChannelIconVisual(
        containerColor = Color.White,
        contentScale = ContentScale.Crop,
        scale = 1.08f,
    )
    ModelChannel.MINIMAX -> ChannelIconVisual(
        containerColor = Color.White,
        contentScale = ContentScale.Fit,
        padding = 5.dp,
    )
    ModelChannel.KIMI -> ChannelIconVisual(
        containerColor = Color.Black,
        contentScale = ContentScale.Crop,
        darkSurface = true,
    )
    ModelChannel.GLM -> ChannelIconVisual(
        containerColor = Color(0xFF2D2D2D),
        contentScale = ContentScale.Crop,
        scale = 1.12f,
        darkSurface = true,
    )
    ModelChannel.QWEN -> ChannelIconVisual(
        containerColor = Color.White,
        contentScale = ContentScale.Fit,
        padding = 7.dp,
    )
    ModelChannel.HUNYUAN -> ChannelIconVisual(
        containerColor = Color.White,
        contentScale = ContentScale.Fit,
        padding = 5.dp,
    )
    ModelChannel.OPENAI -> ChannelIconVisual(
        containerColor = Color.White,
        contentScale = ContentScale.Fit,
        padding = 7.dp,
    )
    ModelChannel.XAI -> ChannelIconVisual(
        containerColor = Color(0xFF050505),
        contentScale = ContentScale.Crop,
        darkSurface = true,
    )
    ModelChannel.GEMINI -> ChannelIconVisual(
        containerColor = Color.White,
        contentScale = ContentScale.Fit,
        padding = 6.dp,
    )
}

@Composable
private fun ChannelGlyph(channel: ModelChannel, size: Dp = 40.dp) {
    val visual = remember(channel) { channelIconVisual(channel) }
    val dark = LocalDark.current
    val border = when {
        dark && visual.darkSurface -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        !dark && !visual.darkSurface -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        else -> BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    }
    Surface(
        modifier = Modifier.size(size),
        shape = RoundedCornerShape(12.dp),
        color = visual.containerColor,
        border = border,
    ) {
        Box(Modifier.fillMaxSize().padding(visual.padding), contentAlignment = Alignment.Center) {
            Image(
                painter = painterResource(channel.iconRes),
                contentDescription = null,
                contentScale = visual.contentScale,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(scaleX = visual.scale, scaleY = visual.scale),
            )
        }
    }
}
@Composable
internal fun ModelSwitchDialog(selection: ModelSwitch, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(AppIcons.Shuffle, contentDescription = null) },
        title = { Text("确认切换模型") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ModelSwitchLabel("当前", selection.from)
                ModelSwitchLabel("切换到", selection.to)
                Muted(
                    if (selection.to.id == null) "切换后，新的对话请求会在本机处理，并清除记忆的 API 授权。"
                    else "切换后，新的 API 请求将发送至所选渠道。记忆共享总开关及单条授权都会关闭。",
                    small = true,
                )
            }
        },
        confirmButton = { PrimaryButton(onClick = onConfirm) { Text("确认切换") } },
        dismissButton = { LinkButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ModelSwitchLabel(label: String, target: ModelSwitchTarget) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Muted(label, small = true)
        Text(listOf(target.providerLabel, target.title).distinct().joinToString(" · "), fontWeight = FontWeight.SemiBold)
        if (target.modelLabel.isNotEmpty() && target.modelLabel != target.title) Muted(target.modelLabel, small = true)
    }
}

@Composable
private fun LocalInferRuntimeStatusCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<LocalInferRuntimeStatus?>(null) }
    var checking by remember { mutableStateOf(false) }
    var healthText by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(context) {
        status = withContext(Dispatchers.IO) { inspectLocalInferRuntimeStatus(context) }
    }

    Panel {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Glyph(AppIcons.VerifiedUser)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("本机推理运行时", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    ModelBadge("隔离进程 :infer")
                }
                val current = status
                if (current == null) {
                    Muted("正在检查本机架构与私有模型目录…", small = true)
                } else {
                    val runtimeLine = when {
                        current.isArm64 && current.nativeBridgePackaged -> "原生库已随包就绪（${current.primaryAbi} · 6 库精简集 · v8.6 首选 / v8.0 兜底）"
                        current.isArm64 -> "arm64-v8a 未检测到原生桥，保持离线规则引擎"
                        else -> "当前架构 ${current.primaryAbi} 不含原生推理库，保持离线规则引擎"
                    }
                    val modelLine = if (current.pinnedModelReady) {
                        "私有目录已校验：${current.pinnedModelDisplayName}"
                    } else {
                        "私有目录未放置冻结模型（不内置大模型、不自动下载）"
                    }
                    Muted(runtimeLine, small = true)
                    Muted(modelLine, small = true)
                    Muted("默认保持离线规则与人工确认，仅在独立 :infer 进程按需运行。", small = true)
                }
            }
        }
        if (BuildConfig.DEBUG) {
            if (healthText.isNotEmpty()) {
                Muted(healthText, small = true)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlineButton(
                    enabled = !checking,
                    onClick = {
                        checking = true
                        healthText = "正在检测 :infer 隔离进程…"
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                LocalInferenceClient(context).use { it.healthCheck(timeoutMs = 5_000L) }
                            }
                            healthText = if (result == null) {
                                "自检失败：无法连接 :infer 服务"
                            } else {
                                "自检通过 · PID=${result.servicePid} · ${result.processName} · 原生库=${if (result.nativeLibLoaded) "已加载" else "未加载"} · 协议 v${result.protocolVersion}"
                            }
                            checking = false
                        }
                    },
                ) {
                    Text(if (checking) "自检中…" else ":infer 健康自检")
                }
            }
        }
    }
}

