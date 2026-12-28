package com.hourchord.android

import android.database.sqlite.SQLiteDatabase
import java.util.UUID

private const val prefix = "models."
private const val legacyId = "legacy"
private const val catalogPrefsPrefix = "model_catalog_prefs."
private const val profileOrderOption = "models.order"
private const val maxCustomModelsPerScope = 64
private val fields = listOf("name", "url", "model", "key", "context", "reasoning_effort")

data class ModelProfile(
    val id: String,
    val name: String,
    val address: String,
    val model: String,
    val encryptedKey: String,
    val context: String,
    val reasoningEffort: String = "",
) {
    fun canReuseKey(address: String): Boolean {
        val target = ModelEndpoint.url(address) ?: return false
        return encryptedKey.isNotBlank() && target == ModelEndpoint.url(this.address)
    }

    fun historySource(): String? {
        val endpoint = ModelEndpoint.url(address) ?: return null
        return listOfNotNull(context.takeIf(String::isNotBlank), endpoint.toString(), model).joinToString("\n")
    }

    fun edit(name: String, address: String, model: String, key: String, effort: String = reasoningEffort): ModelProfile {
        val keepHistory = canReuseKey(address) && this.model == model && encryptedKey == key
        return copy(
            name = name,
            address = address,
            model = model,
            encryptedKey = key,
            context = if (keepHistory) context else UUID.randomUUID().toString(),
            reasoningEffort = compatibleReasoningEffort(address, model, effort).orEmpty(),
        )
    }
}

internal fun reasoningLabel(value: String): String = when (value.trim()) {
    "none" -> "关闭"
    "low" -> "低"
    "medium" -> "中"
    "high" -> "高"
    "xhigh" -> "极高"
    "max" -> "最高"
    else -> "由模型决定"
}

/**
 * 统一的思考强度展示文案：
 * - 模型不支持思考强度调节时返回 null；
 * - 支持调节时始终返回清晰状态（含“由模型决定”与具体档位），确保内外页面展示一致。
 */
internal fun reasoningBadgeText(address: String, modelId: String, effort: String): String? {
    val supported = reasoningEffortsFor(address, modelId)
    if (supported.isEmpty()) return null
    val effective = compatibleReasoningEffort(address, modelId, effort).orEmpty()
    return "思考：${reasoningLabel(effective)}"
}

internal data class SavedCustomModel(
    val id: String,
    val displayName: String = "",
)

internal data class OfficialModelOverride(
    val id: String = "",
    val displayName: String = "",
)

internal data class ManagedModelItem(
    val id: String,
    val displayName: String,
    val isOfficial: Boolean,
    val originOfficialId: String? = null,
    val isEdited: Boolean = false,
    val isDefault: Boolean = false,
)

internal data class ChannelCatalogPrefs(
    val defaultModelId: String = "",
    val customModels: List<SavedCustomModel> = emptyList(),
    val officialOverrides: Map<String, OfficialModelOverride> = emptyMap(),
    val hiddenOfficialIds: Set<String> = emptySet(),
    val orderedIds: List<String> = emptyList(),
    val defaultReasoningEffort: String = "",
) {
    val hasOfficialCustomizations: Boolean
        get() = officialOverrides.isNotEmpty() || hiddenOfficialIds.isNotEmpty() || orderedIds.isNotEmpty() || defaultModelId.isNotEmpty()

    fun withDefaultModel(modelId: String): ChannelCatalogPrefs =
        copy(defaultModelId = modelId.trim())

    fun withDefaultReasoningEffort(effort: String): ChannelCatalogPrefs =
        copy(defaultReasoningEffort = effort.trim())

    fun withOrderedIds(ids: List<String>): ChannelCatalogPrefs =
        copy(orderedIds = ids.map(String::trim).filter(String::isNotEmpty).distinct())

    fun withAddedCustom(id: String, displayName: String, setAsDefault: Boolean = false): ChannelCatalogPrefs {
        val cleanId = id.trim()
        if (!isValidModelId(cleanId)) return this
        val cleanName = displayName.trim().take(80)
        val nextCustoms = (customModels.filterNot { it.id == cleanId } + SavedCustomModel(cleanId, cleanName))
            .takeLast(maxCustomModelsPerScope)
        val nextOrder = if (orderedIds.isEmpty() || cleanId in orderedIds) orderedIds else orderedIds + cleanId
        return copy(
            defaultModelId = if (setAsDefault) cleanId else defaultModelId,
            customModels = nextCustoms,
            orderedIds = nextOrder,
        )
    }

    fun withEditedItem(item: ManagedModelItem, newId: String, newDisplayName: String): ChannelCatalogPrefs {
        val cleanId = newId.trim()
        if (!isValidModelId(cleanId)) return this
        val cleanName = newDisplayName.trim().take(80)
        val migratedOrder = orderedIds.map { if (it == item.id) cleanId else it }.distinct()
        val migratedDefault = if (defaultModelId == item.id) cleanId else defaultModelId
        if (item.isOfficial && item.originOfficialId != null) {
            val origin = item.originOfficialId
            val nextOverrides = officialOverrides.toMutableMap()
            val overrideId = if (cleanId == origin) "" else cleanId
            if (overrideId.isEmpty() && cleanName.isEmpty()) {
                nextOverrides.remove(origin)
            } else {
                nextOverrides[origin] = OfficialModelOverride(id = overrideId, displayName = cleanName)
            }
            val cleanedCustoms = customModels.filterNot { it.id == cleanId }
            return copy(
                defaultModelId = migratedDefault,
                customModels = cleanedCustoms,
                officialOverrides = nextOverrides,
                orderedIds = migratedOrder,
            )
        }
        val replaced = if (customModels.any { it.id == item.id }) {
            customModels.map { if (it.id == item.id) SavedCustomModel(cleanId, cleanName) else it }
                .distinctBy { it.id }
        } else {
            (customModels.filterNot { it.id == cleanId } + SavedCustomModel(cleanId, cleanName))
                .takeLast(maxCustomModelsPerScope)
        }
        return copy(
            defaultModelId = migratedDefault,
            customModels = replaced,
            orderedIds = migratedOrder,
        )
    }

    fun withDeletedItems(items: List<ManagedModelItem>): ChannelCatalogPrefs {
        if (items.isEmpty()) return this
        val removedIds = items.mapTo(hashSetOf()) { it.id }
        val nextHidden = hiddenOfficialIds.toMutableSet()
        val nextOverrides = officialOverrides.toMutableMap()
        items.forEach { item ->
            if (item.isOfficial && item.originOfficialId != null) {
                nextHidden += item.originOfficialId
                nextOverrides.remove(item.originOfficialId)
            }
        }
        val nextCustoms = customModels.filterNot { it.id in removedIds }
        val nextOrder = orderedIds.filterNot { it in removedIds }
        val nextDefault = if (defaultModelId in removedIds) "" else defaultModelId
        return copy(
            defaultModelId = nextDefault,
            customModels = nextCustoms,
            officialOverrides = nextOverrides,
            hiddenOfficialIds = nextHidden,
            orderedIds = nextOrder,
        )
    }

    fun withMovedItem(currentResolvedIds: List<String>, fromIndex: Int, toIndex: Int): ChannelCatalogPrefs {
        if (fromIndex !in currentResolvedIds.indices || toIndex !in currentResolvedIds.indices || fromIndex == toIndex) {
            return this
        }
        val reordered = currentResolvedIds.toMutableList()
        val moved = reordered.removeAt(fromIndex)
        reordered.add(toIndex, moved)
        return copy(orderedIds = reordered.distinct())
    }

    fun withPinnedToTop(currentResolvedIds: List<String>, targetIds: Set<String>): ChannelCatalogPrefs {
        if (targetIds.isEmpty()) return this
        val pinned = currentResolvedIds.filter { it in targetIds }
        val rest = currentResolvedIds.filterNot { it in targetIds }
        return copy(orderedIds = (pinned + rest).distinct())
    }

    fun withRestoredOfficialDefaults(): ChannelCatalogPrefs = copy(
        defaultModelId = "",
        officialOverrides = emptyMap(),
        hiddenOfficialIds = emptySet(),
        orderedIds = emptyList(),
    )

    fun toJson(): String = MiniJson.encodeObject(
        buildMap {
            if (defaultModelId.isNotEmpty()) put("default", defaultModelId)
            if (defaultReasoningEffort.isNotEmpty()) put("effort", defaultReasoningEffort)
            if (customModels.isNotEmpty()) {
                put("custom", customModels.map { mapOf("id" to it.id, "name" to it.displayName) })
            }
            if (officialOverrides.isNotEmpty()) {
                put(
                    "overrides",
                    officialOverrides.mapValues { (_, value) ->
                        mapOf("id" to value.id, "name" to value.displayName)
                    },
                )
            }
            if (hiddenOfficialIds.isNotEmpty()) {
                put("hidden", hiddenOfficialIds.toList().sorted())
            }
            if (orderedIds.isNotEmpty()) {
                put("order", orderedIds)
            }
        },
    )

    companion object {
        fun fromJson(raw: String): ChannelCatalogPrefs {
            if (raw.isBlank()) return ChannelCatalogPrefs()
            return runCatching {
                val obj = MiniJson.parseObject(raw)
                val defaultId = (obj["default"] as? String).orEmpty().trim()
                val effort = (obj["effort"] as? String).orEmpty().trim()
                val customs = (obj["custom"] as? List<*>).orEmpty().mapNotNull { row ->
                    val map = row as? Map<*, *> ?: return@mapNotNull null
                    val id = (map["id"] as? String)?.trim().orEmpty()
                    if (!isValidModelId(id)) return@mapNotNull null
                    val name = (map["name"] as? String).orEmpty().trim().take(80)
                    SavedCustomModel(id, name)
                }.distinctBy { it.id }.take(maxCustomModelsPerScope)
                val overrides = buildMap {
                    val map = obj["overrides"] as? Map<*, *> ?: return@buildMap
                    for ((key, value) in map) {
                        val origin = (key as? String)?.trim().orEmpty()
                        val item = value as? Map<*, *> ?: continue
                        if (origin.isEmpty()) continue
                        val id = (item["id"] as? String)?.trim().orEmpty().takeIf { it.isEmpty() || isValidModelId(it) }.orEmpty()
                        val name = (item["name"] as? String).orEmpty().trim().take(80)
                        if (id.isNotEmpty() || name.isNotEmpty()) {
                            put(origin, OfficialModelOverride(id = id, displayName = name))
                        }
                    }
                }
                val hidden = (obj["hidden"] as? List<*>).orEmpty()
                    .mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }
                    .toSet()
                val order = (obj["order"] as? List<*>).orEmpty()
                    .mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }
                    .distinct()
                ChannelCatalogPrefs(defaultId, customs, overrides, hidden, order, effort)
            }.getOrDefault(ChannelCatalogPrefs())
        }
    }
}

internal fun catalogPrefsScope(channel: ModelChannel?, profileId: String): String =
    if (channel != null) "channel.${channel.name}" else "profile.$profileId"

internal fun Snapshot.catalogPrefs(scope: String): ChannelCatalogPrefs =
    ChannelCatalogPrefs.fromJson(option(catalogPrefsPrefix + scope))

internal fun Snapshot.channelCatalogPrefs(channel: ModelChannel): ChannelCatalogPrefs =
    catalogPrefs(catalogPrefsScope(channel, ""))

internal fun SQLiteDatabase.saveCatalogPrefs(scope: String, prefs: ChannelCatalogPrefs) {
    val key = catalogPrefsPrefix + scope
    val encoded = prefs.toJson()
    if (encoded == "{}") {
        delete("options", "key = ?", arrayOf(key))
    } else {
        option(key, encoded)
    }
}

internal fun SQLiteDatabase.deleteCatalogPrefs(scope: String) {
    delete("options", "key = ?", arrayOf(catalogPrefsPrefix + scope))
}

internal fun resolveManagedModels(
    channel: ModelChannel?,
    liveIds: List<String>,
    prefs: ChannelCatalogPrefs,
    activeModelId: String = "",
): List<ManagedModelItem> {
    val items = mutableListOf<ManagedModelItem>()
    val seenIds = linkedSetOf<String>()

    if (channel != null) {
        val officialIds = channel.collapseLatestOfficialIds(liveIds)
        for (originId in officialIds) {
            if (originId in prefs.hiddenOfficialIds) continue
            val override = prefs.officialOverrides[originId]
            val effectiveId = override?.id?.takeIf { isValidModelId(it) } ?: originId
            if (!seenIds.add(effectiveId)) continue
            val effectiveName = override?.displayName?.takeIf { it.isNotBlank() }
                ?: channel.displayNameFor(effectiveId)
            val edited = override != null && (
                (override.id.isNotBlank() && override.id != originId) ||
                    override.displayName.isNotBlank()
                )
            items += ManagedModelItem(
                id = effectiveId,
                displayName = effectiveName,
                isOfficial = true,
                originOfficialId = originId,
                isEdited = edited,
            )
        }
    }

    for (custom in prefs.customModels) {
        if (!isValidModelId(custom.id)) continue
        if (!seenIds.add(custom.id)) continue
        val label = custom.displayName.ifBlank {
            channel?.displayNameFor(custom.id) ?: custom.id
        }
        items += ManagedModelItem(
            id = custom.id,
            displayName = label,
            isOfficial = false,
        )
    }

    val cleanActive = activeModelId.trim()
    if (cleanActive.isNotEmpty() && seenIds.add(cleanActive)) {
        items += ManagedModelItem(
            id = cleanActive,
            displayName = channel?.displayNameFor(cleanActive) ?: cleanActive,
            isOfficial = false,
        )
    }

    val ordered = if (prefs.orderedIds.isEmpty()) {
        items
    } else {
        val rank = prefs.orderedIds.withIndex().associate { (index, id) -> id to index }
        items.withIndex().sortedWith(
            compareBy<IndexedValue<ManagedModelItem>> { rank[it.value.id] ?: Int.MAX_VALUE }
                .thenBy { it.index },
        ).map { it.value }
    }

    val recommendedDefault = channel?.latestFlash(liveIds)?.let { latestOrigin ->
        if (latestOrigin in prefs.hiddenOfficialIds) null
        else prefs.officialOverrides[latestOrigin]?.id?.takeIf { isValidModelId(it) } ?: latestOrigin
    }
    val effectiveDefaultId = when {
        prefs.defaultModelId.isNotBlank() && ordered.any { it.id == prefs.defaultModelId } -> prefs.defaultModelId
        recommendedDefault != null && ordered.any { it.id == recommendedDefault } -> recommendedDefault
        else -> ordered.firstOrNull()?.id.orEmpty()
    }

    return ordered.map { it.copy(isDefault = it.id == effectiveDefaultId && effectiveDefaultId.isNotEmpty()) }
}

internal fun Snapshot.effectiveDefaultModel(channel: ModelChannel, liveIds: List<String> = emptyList()): ManagedModelItem {
    val prefs = channelCatalogPrefs(channel)
    val resolved = resolveManagedModels(channel, liveIds, prefs)
    return resolved.firstOrNull { it.isDefault }
        ?: resolved.firstOrNull()
        ?: ManagedModelItem(channel.modelId, channel.displayNameFor(channel.modelId), isOfficial = true, originOfficialId = channel.modelId, isDefault = true)
}

internal fun Snapshot.effectiveChannelEffort(channel: ModelChannel, modelId: String, savedProfile: ModelProfile? = null): String {
    val preferred = savedProfile?.reasoningEffort ?: channelCatalogPrefs(channel).defaultReasoningEffort
    return compatibleReasoningEffort(savedProfile?.address ?: channel.address, modelId, preferred).orEmpty()
}

internal fun Snapshot.displayLabelForModel(address: String, modelId: String, profileId: String = ""): String {
    val cleanId = modelId.trim()
    if (cleanId.isEmpty()) return ""
    val channel = ModelChannel.match(address)?.channel
    val scope = catalogPrefsScope(channel, profileId)
    val resolved = resolveManagedModels(channel, emptyList(), catalogPrefs(scope), cleanId)
    return resolved.firstOrNull { it.id == cleanId }?.displayName
        ?: channel?.displayNameFor(cleanId)
        ?: cleanId
}

internal fun Snapshot.activeModelSummaryLine(): String {
    val active = activeModelProfile() ?: return "本机助手 · 离线规则"
    val label = displayLabelForModel(active.address, active.model, active.id)
    val effort = reasoningBadgeText(active.address, active.model, active.reasoningEffort)
    return listOfNotNull(
        active.name,
        label.takeIf { !it.equals(active.name, ignoreCase = true) },
        effort,
    ).joinToString(" · ")
}

internal data class ModelSwitchTarget(
    val id: String?,
    val provider: String,
    val providerLabel: String,
    val title: String,
    val modelId: String,
    val modelLabel: String = modelId,
    val address: String = "",
    val context: String = "",
)

internal data class ModelSwitch(val from: ModelSwitchTarget, val to: ModelSwitchTarget) {
    val needsConfirmation: Boolean get() = from.provider != to.provider
}

internal fun Snapshot.modelSwitchTo(id: String?): ModelSwitch? {
    val active = activeModelProfile()
    if (active?.id == id) return null
    val target = if (id == null) null else (modelProfiles().firstOrNull { it.id == id } ?: return null)
    return ModelSwitch(modelSwitchTarget(active), modelSwitchTarget(target))
}

private fun Snapshot.modelSwitchTarget(profile: ModelProfile?): ModelSwitchTarget {
    if (profile == null) return ModelSwitchTarget(null, "local", "本机", "本机助手", "")
    val channel = ModelChannel.match(profile.address)?.channel
    val url = ModelEndpoint.url(profile.address)
    val authority = url?.let { it.host + if (it.port == 443) "" else ":${it.port}" }
    val provider = channel?.name ?: "custom:${authority ?: profile.address}"
    return ModelSwitchTarget(profile.id, provider, channel?.title ?: authority ?: "自定义渠道",
        profile.name, profile.model, displayLabelForModel(profile.address, profile.model, profile.id), profile.address, profile.context)
}

private fun Snapshot.profile(id: String): ModelProfile? {
    val base = "$prefix$id."
    val model = option(base + "model")
    val url = option(base + "url")
    val key = option(base + "key")
    return if (model.isBlank() || url.isBlank() || key.isBlank()) null
    else ModelProfile(
        id,
        option(base + "name").ifEmpty { model },
        url,
        model,
        key,
        option(base + "context"),
        compatibleReasoningEffort(url, model, option(base + "reasoning_effort")).orEmpty(),
    )
}

fun Snapshot.legacyModelProfile(): ModelProfile? {
    if (profile(legacyId) != null) return null
    val model = option("model_id")
    val url = option("model_url")
    val key = option("model_key")
    return if (model.isBlank() || url.isBlank() || key.isBlank()) null else ModelProfile(legacyId, model, url, model, key, "")
}

internal fun Snapshot.modelProfileOrder(): List<String> {
    val raw = option(profileOrderOption)
    if (raw.isBlank()) return emptyList()
    return runCatching {
        val obj = MiniJson.parseObject(raw)
        (obj["ids"] as? List<*>).orEmpty()
            .mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }
            .distinct()
    }.getOrDefault(emptyList())
}

internal fun SQLiteDatabase.saveModelProfileOrder(orderedIds: List<String>) {
    val clean = orderedIds.map(String::trim).filter(String::isNotEmpty).distinct()
    if (clean.isEmpty()) {
        delete("options", "key = ?", arrayOf(profileOrderOption))
    } else {
        option(profileOrderOption, MiniJson.encodeObject(mapOf("ids" to clean)))
    }
}

fun Snapshot.modelProfiles(): List<ModelProfile> {
    val stored = options.keys.filter { it.startsWith(prefix) && it.endsWith(".url") }
        .map { it.removePrefix(prefix).removeSuffix(".url") }.mapNotNull { profile(it) }
    val all = (stored + listOfNotNull(legacyModelProfile()))
    val order = modelProfileOrder()
    if (order.isEmpty()) {
        return all.sortedWith(compareBy<ModelProfile> { it.name }.thenBy { it.id })
    }
    val rank = order.withIndex().associate { (index, id) -> id to index }
    return all.sortedWith(
        compareBy<ModelProfile> { rank[it.id] ?: Int.MAX_VALUE }
            .thenBy { it.name }
            .thenBy { it.id },
    )
}

fun Snapshot.activeModelProfile(): ModelProfile? {
    if (option("model_mode") != "remote") return null
    val id = option("active_model").ifEmpty { legacyId }
    return profile(id) ?: legacyModelProfile()?.takeIf { it.id == id }
}

fun SQLiteDatabase.saveModelProfile(item: ModelProfile) {
    val values = listOf(item.name, item.address, item.model, item.encryptedKey, item.context, item.reasoningEffort)
    fields.zip(values).forEach { (field, value) -> option("$prefix${item.id}.$field", value) }
}

fun SQLiteDatabase.migrateLegacyModel(snapshot: Snapshot) {
    val legacy = snapshot.legacyModelProfile() ?: return
    saveModelProfile(legacy)
    if (snapshot.activeModelProfile()?.id == legacy.id) option("active_model", legacy.id)
    delete("options", "key IN ('model_url', 'model_id', 'model_key')", null)
}

fun SQLiteDatabase.deleteModelProfile(id: String) {
    val placeholders = fields.joinToString(", ") { "?" }
    delete("options", "key IN ($placeholders)", fields.map { "$prefix$id.$it" }.toTypedArray())
    deleteCatalogPrefs(catalogPrefsScope(null, id))
}
