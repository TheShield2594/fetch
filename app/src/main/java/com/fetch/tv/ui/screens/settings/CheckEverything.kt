package com.fetch.tv.ui.screens.settings

import com.fetch.tv.core.streams.AddonHealth
import com.fetch.tv.core.streams.AddonHealthStatus
import kotlin.math.abs

/**
 * Settings → Check everything: one row per thing that can quietly stop Fetch working, each green
 * (fine) or amber (needs you), said in a plain sentence with one thing to do about it. The pure
 * part lives here, so what turns a row amber is tested on its own.
 */
internal enum class CheckTone { GOOD, ATTENTION, CHECKING }

/** Whether the profile's sources are answering. */
internal sealed interface SourcesCheck {
    val tone: CheckTone

    /** No addon is turned on. Next step: add one. */
    data object NoneAdded : SourcesCheck {
        override val tone = CheckTone.ATTENTION
    }

    data class Answering(val count: Int) : SourcesCheck {
        override val tone = CheckTone.GOOD
    }

    /** Turned-on addons whose last request failed, longest-silent first. Next step: the addon list. */
    data class NotAnswering(val names: List<String>) : SourcesCheck {
        override val tone = CheckTone.ATTENTION
    }
}

/** [enabledAddonNames]' health, as the Sources row tells it. Addons never asked yet count as answering. */
internal fun sourcesCheck(enabledAddonNames: List<String>, health: Map<String, AddonHealth>): SourcesCheck {
    if (enabledAddonNames.isEmpty()) return SourcesCheck.NoneAdded
    val failing = enabledAddonNames
        .mapNotNull { name -> health[name]?.takeIf { it.status == AddonHealthStatus.FAILING } }
        .sortedBy { it.lastSuccessAtMs ?: 0L }
        .map { it.addonName }
    return if (failing.isEmpty()) SourcesCheck.Answering(enabledAddonNames.size) else SourcesCheck.NotAnswering(failing)
}

/** The website sync row. */
internal enum class SyncCheck(val tone: CheckTone) {
    /** This TV isn't paired with a Fetch website: nothing to check, nothing wrong. */
    NOT_SET_UP(CheckTone.GOOD),
    CHECKING(CheckTone.CHECKING),
    IN_SYNC(CheckTone.GOOD),
    /** A sync pass failed: the website is out of reach. Next step: try again. */
    UNREACHABLE(CheckTone.ATTENTION),
    /** The website signed this TV out. Next step: the Account page. */
    SIGNED_OUT(CheckTone.ATTENTION),
    /** This TV and the website are on versions that won't sync. Next step: the Account page. */
    VERSION_MISMATCH(CheckTone.ATTENTION)
}

/** The storage row: [freeBytes] left where Fetch keeps its data. */
internal data class StorageCheck(val freeBytes: Long) {
    val tone: CheckTone get() = if (freeBytes < LOW_STORAGE_BYTES) CheckTone.ATTENTION else CheckTone.GOOD

    companion object {
        /** Below this, caches can't grow and saving progress can fail on a TV. */
        const val LOW_STORAGE_BYTES = 500L * 1024 * 1024
    }
}

/** The clock row. */
internal sealed interface ClockCheck {
    val tone: CheckTone

    data object Checking : ClockCheck {
        override val tone = CheckTone.CHECKING
    }

    data object Right : ClockCheck {
        override val tone = CheckTone.GOOD
    }

    /** The TV's clock is [skewMs] ahead (positive) or behind (negative) the internet's. */
    data class Off(val skewMs: Long) : ClockCheck {
        override val tone = CheckTone.ATTENTION
    }

    /** A secure connection was refused for a certificate not valid "now": the clock is far out. */
    data object FarOut : ClockCheck {
        override val tone = CheckTone.ATTENTION
    }

    /** No answer to compare with. Next step: try again. */
    data object Unreachable : ClockCheck {
        override val tone = CheckTone.ATTENTION
    }
}

/**
 * The clock row from a server's Date header, read at [deviceNowMs] after a request that took
 * [roundTripMs]. The header has one-second resolution and the answer is half a round trip old,
 * so only a gap past [CLOCK_TOLERANCE_MS] counts.
 */
internal fun clockCheck(deviceNowMs: Long, serverDateMs: Long, roundTripMs: Long): ClockCheck {
    val serverNowMs = serverDateMs + roundTripMs / 2
    val skew = deviceNowMs - serverNowMs
    return if (abs(skew) <= CLOCK_TOLERANCE_MS) ClockCheck.Right else ClockCheck.Off(skew)
}

/** Two minutes: well past network delay, and enough to break sign-ins and some sources. */
internal const val CLOCK_TOLERANCE_MS = 2L * 60 * 1000

/** How far out a clock is, in the largest whole unit that fits. */
internal enum class SkewUnit { MINUTES, HOURS, DAYS }

internal fun skewAmount(skewMs: Long): Pair<Int, SkewUnit> {
    val minutes = abs(skewMs) / 60_000
    return when {
        minutes < 60 -> minutes.toInt().coerceAtLeast(1) to SkewUnit.MINUTES
        minutes < 48 * 60 -> (minutes / 60).toInt() to SkewUnit.HOURS
        else -> (minutes / (24 * 60)).toInt() to SkewUnit.DAYS
    }
}
