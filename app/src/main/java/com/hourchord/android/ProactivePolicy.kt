package com.hourchord.android

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

// A simulation for proactive cards only. No notification, alarm or storage side effects.
internal enum class CardFeedback { OPENED, DISMISSED, IGNORED, MUTED }
internal enum class CardRoute { LOG, FEED, BRIEF, NOTIFY }

internal data class CardPreference(
    val score: Double = 0.5, val misses: Int = 0, val muted: Boolean = false,
) {
    init { require(score in 0.0..1.0 && misses >= 0) }

    fun record(feedback: CardFeedback): CardPreference = when (feedback) {
        CardFeedback.OPENED -> copy(score = score + 0.25 * (1 - score), misses = 0)
        CardFeedback.DISMISSED -> copy(score = score * 0.65, misses = misses + 1)
        CardFeedback.IGNORED -> copy(misses = misses + 1)
        CardFeedback.MUTED -> copy(score = score * 0.65, muted = true)
    }
}

internal data class CardSignal(
    val eventId: String, val subject: String, val category: String,
    val due: Instant? = null, val goal: Boolean = false, val conflict: Boolean = false,
    val keyPersonOrGroup: Boolean = false, val waitingSince: Instant? = null,
    val retrospective: Boolean = false, val urgent: Boolean = false,
    val lastViewedOrEdited: Instant? = null,
) {
    init { require(eventId.isNotBlank() && factKey(subject).isNotBlank() && category.isNotBlank()) }

    fun score(now: Instant, preference: CardPreference): Double {
        val until = due?.let { Duration.between(now, it) }
        val time = when {
            retrospective -> 0.25
            until == null -> 0.3
            until.isNegative -> 0.85
            until <= Duration.ofHours(2) -> 1.0
            until <= Duration.ofHours(6) -> 1.0 - 0.4 * (until.seconds - 7200) / 14400.0
            else -> 0.3
        }
        val impact = (if (goal) 0.45 else 0.0) + (if (conflict) 0.30 else 0.0) +
            (if (keyPersonOrGroup) 0.25 else 0.0)
        val uncertainty = when {
            conflict -> 0.8
            waitingSince != null && Duration.between(waitingSince, now) > Duration.ofDays(3) -> 0.7
            due == null && !retrospective -> 0.6
            else -> 0.2
        }
        return 0.35 * time + 0.30 * impact + 0.15 * uncertainty + 0.20 * preference.score
    }
}

// eventId identifies a particular change, not the whole calendar series.
internal data class CardDelivery(val eventId: String, val subject: String, val sent: Instant)
internal data class CardDecision(val eventId: String, val score: Double, val route: CardRoute)

internal fun planProactiveCards(
    signals: List<CardSignal>, now: ZonedDateTime, history: List<CardDelivery>,
    preferences: Map<String, CardPreference>, notificationsAllowed: Boolean = false,
): List<CardDecision> {
    val instant = now.toInstant()
    val clock = now.toLocalTime()
    val quiet = clock >= LocalTime.of(23, 0) || clock < LocalTime.of(7, 30)
    val delivered = history.mapTo(hashSetOf()) { it.eventId }
    val cooling = history.asSequence().filter { Duration.between(it.sent, instant) < Duration.ofHours(24) }
        .mapTo(hashSetOf()) { factKey(it.subject) }
    var remaining = 3 - history.count { it.sent.atZone(now.zone).toLocalDate() == now.toLocalDate() }
    val ranked = signals.map {
        val preference = preferences[it.category] ?: CardPreference()
        Triple(it, preference, it.score(instant, preference))
    }.sortedByDescending { it.third }.distinctBy { it.first.eventId }
    return ranked.map { (signal, preference, score) ->
        val subject = factKey(signal.subject)
        val recent = signal.lastViewedOrEdited?.let { Duration.between(it, instant) < Duration.ofHours(2) } == true
        val route = when {
            signal.eventId in delivered || preference.muted || score < 0.50 -> CardRoute.LOG
            preference.misses >= 3 -> CardRoute.BRIEF
            !notificationsAllowed || score < 0.65 || remaining <= 0 || recent || subject in cooling -> CardRoute.FEED
            quiet && (score < 0.90 || !signal.urgent) -> CardRoute.FEED
            else -> {
                remaining--
                cooling.add(subject)
                CardRoute.NOTIFY
            }
        }
        CardDecision(signal.eventId, score, route)
    }
}
