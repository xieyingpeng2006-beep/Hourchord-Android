package com.hourchord.android

import java.math.BigDecimal
import java.time.Instant
import java.time.Duration

// Pure decisions for a single scoped predicate. No database, extraction or network entry point.
internal enum class FactState { ACTIVE, COOLING, ARCHIVED, SUPERSEDED }
internal enum class FactUse { LOCAL, REMOTE, SYNC, BACKUP }

internal data class FactEntity(val space: String, val type: String, val id: String) {
    init { require(space.isNotBlank() && type.isNotBlank() && id.isNotBlank()) }
}

internal data class FactAlias(val entity: FactEntity, val name: String)

// A shared alias is ambiguous even when one of the entities was mentioned more recently.
internal fun resolveFactAlias(space: String, type: String, name: String, aliases: List<FactAlias>): FactEntity? {
    val key = factKey(name).takeIf { it.isNotBlank() } ?: return null
    return aliases.asSequence().filter { it.entity.space == space && it.entity.type == type && factKey(it.name) == key }
        .map { it.entity }.distinct().singleOrNull()
}

internal data class FactLifetime(val coolDays: Long = 90, val archiveDays: Long = 180) {
    init { require(coolDays > 0 && archiveDays > coolDays) }
}

internal data class FactVersion(
    val id: String,
    val candidate: FactCandidate,
    val validFrom: Instant,
    val lastSeen: Instant = validFrom,
    val validTo: Instant? = null,
    val state: FactState = FactState.ACTIVE,
    val pinned: Boolean = false,
    // Each immutable evidence ID has its own independently confirmed permissions.
    val sources: Map<String, Set<FactUse>>,
) {
    val live get() = state == FactState.ACTIVE || state == FactState.COOLING

    fun age(now: Instant, limits: FactLifetime = FactLifetime()): FactVersion {
        if (!live || pinned || now < lastSeen) return this
        val days = Duration.between(lastSeen, now).toDays()
        return when {
            days >= limits.archiveDays -> copy(state = FactState.ARCHIVED, validTo = now)
            days >= limits.coolDays -> copy(state = FactState.COOLING)
            else -> this
        }
    }

    fun withoutSource(sourceId: String): FactVersion? {
        val remaining = sources - sourceId
        return if (remaining.isEmpty()) null else copy(sources = remaining)
    }

    // The caller supplies current independent switches, never model-provided grants.
    fun permits(use: FactUse, enabled: Set<FactUse>): Boolean {
        if (!live || use !in enabled || sources.values.none { use in it }) return false
        if (use == FactUse.LOCAL) return true
        if (factKey(candidate.predicate) in setOf("疾病", "过敏原", "月租", "血型")) return false
        return candidate.sensitivity in setOf("public", "internal") &&
            !memoryShareRestricted(candidate.subject, candidate.predicate + " " + candidate.value)
    }

    fun remoteLine(enabled: Set<FactUse>): String? {
        if (!permits(FactUse.REMOTE, enabled)) return null
        return when (candidate.sensitivity) {
            "public" -> "${candidate.subject} ${candidate.predicate} ${candidate.value}"
            // No arbitrary user text leaves the device at this level.
            "internal" -> if (localFactCardinality(candidate.predicate) != null)
                "已隐藏主体 · ${factKey(candidate.predicate)} · 已隐藏内容" else null
            else -> null
        }
    }
}

internal data class FactSlot(
    val entity: FactEntity,
    val predicate: String,
    val versions: List<FactVersion> = emptyList(),
) {
    private val cardinality = requireNotNull(localFactCardinality(predicate))
    init {
        val live = versions.filter { it.live }
        require(versions.all { factKey(it.candidate.predicate) == factKey(predicate) &&
            it.candidate.cardinality == cardinality && it.sources.isNotEmpty() })
        require(versions.distinctBy { it.id }.size == versions.size)
        require(live.distinctBy { factKey(it.candidate.value) }.size == live.size)
        require(cardinality != "single" || live.size <= 1)
    }

    // Only for a separately confirmed, resolved candidate. Stale/conflicting input fails before any write.
    fun confirm(
        subject: FactEntity, candidate: FactCandidate, evidenceId: String, now: Instant,
        newId: String, replaceId: String? = null,
    ): FactSlot {
        require(subject == entity && factKey(candidate.predicate) == factKey(predicate))
        require(candidate.cardinality == cardinality && factKey(candidate.value).isNotEmpty())
        require(candidate.sensitivity in setOf("public", "internal", "secret"))
        require(evidenceId.isNotBlank() && newId.isNotBlank())
        require(versions.none { now < it.lastSeen || it.validTo?.isAfter(now) == true })
        val live = versions.filter { it.live }
        val same = live.singleOrNull { factKey(it.candidate.value) == factKey(candidate.value) }
        val previous = live.singleOrNull()?.takeIf { cardinality == "single" && same == null }
        require(previous?.id == replaceId)
        if (versions.any { evidenceId in it.sources }) {
            require(same != null && evidenceId in same.sources)
            return this
        }
        val localOnly = setOf(FactUse.LOCAL)
        if (same != null) {
            val old = same.candidate
            val changed = (candidate.date != null && candidate.date != old.date) ||
                (candidate.openState != null && candidate.openState != old.openState)
            val sensitivity = when {
                "secret" in setOf(old.sensitivity, candidate.sensitivity) -> "secret"
                old.sensitivity == "public" && candidate.sensitivity == "public" -> "public"
                else -> "internal"
            }
            val updated = old.copy(
                confidence = (old.confidence + BigDecimal("0.05")).min(BigDecimal.ONE),
                date = candidate.date ?: old.date, openState = candidate.openState ?: old.openState,
                sensitivity = sensitivity,
            )
            if (changed) {
                // Old evidence cannot support a newly reported due date or completion state.
                require(versions.none { it.id == newId })
                val closed = same.copy(state = FactState.SUPERSEDED, validTo = now)
                val next = FactVersion(newId, updated, now, pinned = same.pinned,
                    sources = mapOf(evidenceId to localOnly))
                return copy(versions = versions.map { if (it.id == same.id) closed else it } + next)
            }
            val grants = if (sensitivity != old.sensitivity)
                same.sources.mapValues { it.value intersect localOnly } else same.sources
            val merged = same.copy(candidate = updated, lastSeen = now, state = FactState.ACTIVE,
                sources = grants + (evidenceId to localOnly))
            return copy(versions = versions.map { if (it.id == same.id) merged else it })
        }
        require(versions.none { it.id == newId })
        val history = versions.map {
            if (it.id == replaceId) it.copy(state = FactState.SUPERSEDED, validTo = now) else it
        }
        return copy(versions = history + FactVersion(newId, candidate, now, sources = mapOf(evidenceId to localOnly)))
    }
}
