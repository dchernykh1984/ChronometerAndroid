package com.dchernykh.chronometer.data

import com.dchernykh.chronometer.source.DeviceId
import com.dchernykh.chronometer.source.SourceKind
import com.dchernykh.chronometer.source.board.BoardPick

/** UI language; SYSTEM follows the device locale, others force that language. */
enum class AppLanguage(
    val tag: String,
) {
    SYSTEM(""),
    RU("ru"),
    EN("en"),
    KK("kk"),
    ;

    companion object {
        /** Parse a stored enum name back to a language, defaulting to SYSTEM. */
        fun fromName(name: String?): AppLanguage = entries.firstOrNull { it.name == name } ?: SYSTEM
    }
}

/** Which color scheme the app uses; SYSTEM follows the device setting. */
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
    ;

    /** Resolve to a dark scheme, consulting the system flag only in SYSTEM mode. */
    fun resolvesToDark(systemInDark: Boolean): Boolean =
        when (this) {
            SYSTEM -> systemInDark
            LIGHT -> false
            DARK -> true
        }
}

/** User-facing configuration needed to record and push cutoffs. */
data class Settings(
    val siteUrl: String,
    val token: String,
    val pointNumber: Int,
    val deviceUuid: String,
    val folderPath: String,
    val sendEnabled: Boolean,
    /** Number field accepts digits only (true) or any text (false). */
    val numericInput: Boolean = true,
    /** Record `finish` instead of `nextLap` for a regular cutoff press. */
    val finishMode: Boolean = false,
    /** Color scheme selection (default follows the system). */
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** UI language selection (default follows the system). */
    val language: AppLanguage = AppLanguage.SYSTEM,
    /** Where cutoffs come from besides the hand: nothing more, a beam or chips. */
    val cutoffSource: SourceKind = SourceKind.HAND,
    val beamDevice: DeviceId = DeviceId.BOARDS,
    /** The beam boards picked in the list of the boards around: read, and no other (spec 003). */
    val beamBoards: List<BoardPick> = emptyList(),
    val chipsDevice: DeviceId = DeviceId.TEST_CHIPS,
    /** Chip reads of one bib closer than this are one pass (spec FR-010). */
    val deadTimeS: Int = DEFAULT_DEAD_TIME_S,
    /**
     * How far this chronometer is trusted among an event's timing sources (spec 002): a smaller
     * number the more, the same default in every timing program, so equal numbers change nothing.
     */
    val priority: Int = PRIORITY_DEFAULT,
)

const val DEFAULT_DEAD_TIME_S = 5
val DEAD_TIME_RANGE_S = 1..120
const val PRIORITY_DEFAULT = 50
val PRIORITY_RANGE = 1..99

private val ALLOWED_UPLOAD_SCHEMES = setOf("http", "https")

/**
 * True when [url] uses an allowed scheme (http/https). Anything else - ftp://,
 * file://, or a scheme-less string - is rejected so the upload never tries to
 * open a non-HTTP connection.
 */
fun hasAllowedUploadScheme(url: String): Boolean =
    url.substringBefore("://", missingDelimiterValue = "").lowercase() in ALLOWED_UPLOAD_SCHEMES

/** True when the upload target is fully configured (valid URL, token, device id, point). */
val Settings.isUploadConfigured: Boolean
    get() = hasAllowedUploadScheme(siteUrl) && token.isNotBlank() && deviceUuid.isNotBlank() && pointNumber >= 0

/** True when uploads should actually be attempted (configured and turned on). */
val Settings.isUploadReady: Boolean
    get() = sendEnabled && isUploadConfigured

/** The device the settings choose; null by hand. */
val Settings.chosenDevice: DeviceId?
    get() =
        when (cutoffSource) {
            SourceKind.HAND -> null
            SourceKind.BEAM -> beamDevice
            SourceKind.CHIPS -> chipsDevice
        }
