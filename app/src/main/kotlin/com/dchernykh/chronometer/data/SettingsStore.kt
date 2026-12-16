package com.dchernykh.chronometer.data

import android.content.Context
import android.os.Environment
import androidx.core.content.edit
import com.dchernykh.chronometer.source.DeviceId
import com.dchernykh.chronometer.source.SourceKind
import com.dchernykh.chronometer.source.board.BoardLink
import com.dchernykh.chronometer.source.board.BoardPick
import com.dchernykh.chronometer.source.board.USB_KEY
import com.dchernykh.chronometer.source.board.decodePicks
import com.dchernykh.chronometer.source.board.encodePicks
import java.io.File
import java.util.UUID

/**
 * Persists [Settings] plus the internal `client_revision` counter in
 * SharedPreferences. A device UUID is generated on first use if none is set.
 *
 * SECURITY TECH DEBT: the upload [Settings.token] is stored in plain
 * SharedPreferences. That storage is app-private and Auto Backup is disabled
 * (see AndroidManifest `allowBackup=false`), but the token should be moved to
 * Android Keystore-backed storage before wider distribution.
 *
 * Its many functions are one place that reads and writes every setting and the upload's own
 * counters, the priority's among them (spec 002).
 */
@Suppress("TooManyFunctions")
class SettingsStore(
    context: Context,
) {
    // applicationContext is null while an Activity is still in attachBaseContext
    // (where we read the language), so fall back to the given context; both map to
    // the same per-app SharedPreferences file.
    private val prefs =
        (context.applicationContext ?: context)
            .getSharedPreferences("chronometer_settings", Context.MODE_PRIVATE)

    /** Default local folder: `android_chronometer` in the phone's shared storage root. */
    fun defaultFolderPath(): String =
        File(Environment.getExternalStorageDirectory(), "android_chronometer").absolutePath

    fun load(): Settings {
        ensureDeviceUuid()
        return settingsOf(prefs.all)
    }

    /**
     * The settings and the revision from one read of the store, so a save landing between two
     * reads never pairs the old priority with the new revision (spec 002, R2): the upload's.
     */
    fun loadWithRevision(): Pair<Settings, Long> {
        ensureDeviceUuid()
        val all = prefs.all
        return settingsOf(all) to revisionOf(all)
    }

    private fun settingsOf(all: Map<String, *>): Settings {
        fun text(key: String): String? = all[key] as? String

        fun flag(
            key: String,
            default: Boolean,
        ): Boolean = all[key] as? Boolean ?: default
        return Settings(
            siteUrl = text(KEY_URL).orEmpty(),
            token = text(KEY_TOKEN).orEmpty(),
            pointNumber = all[KEY_POINT] as? Int ?: 0,
            deviceUuid = text(KEY_UUID).orEmpty(),
            folderPath = text(KEY_FOLDER) ?: defaultFolderPath(),
            sendEnabled = flag(KEY_SEND, false),
            numericInput = flag(KEY_NUMERIC, true),
            finishMode = flag(KEY_FINISH, false),
            themeMode =
                runCatching { ThemeMode.valueOf(text(KEY_THEME) ?: ThemeMode.SYSTEM.name) }
                    .getOrDefault(ThemeMode.SYSTEM),
            language = AppLanguage.fromName(text(KEY_LANG)),
            cutoffSource = SourceKind.fromName(text(KEY_SOURCE)),
            beamDevice = DeviceId.fromName(text(KEY_BEAM_DEVICE), SourceKind.BEAM),
            beamBoards =
                text(KEY_BEAM_BOARDS)?.let(::decodePicks)
                    ?: carriedOverPick(text(KEY_BEAM_DEVICE), text(KEY_BEAM_BOARD).orEmpty()),
            chipsDevice = DeviceId.fromName(text(KEY_CHIPS_DEVICE), SourceKind.CHIPS),
            deadTimeS = (all[KEY_DEAD_TIME] as? Int ?: DEFAULT_DEAD_TIME_S).coerceIn(DEAD_TIME_RANGE_S),
            priority = priorityOf(all),
        )
    }

    // One lock with nextClientRevision: a batch's revision taken between this read and the write
    // below would be the same number, and one of the two steps lost.
    fun save(settings: Settings) = synchronized(REVISION_LOCK) { saveHoldingTheLock(settings) }

    private fun saveHoldingTheLock(settings: Settings) {
        val priorityBefore = priorityOf(prefs.all)
        // One out of range is no priority: the one stored stays, as the dead time's does.
        val priority = settings.priority.takeIf { it in PRIORITY_RANGE } ?: priorityBefore
        prefs.edit {
            putInt(KEY_PRIORITY, priority)
            if (priority != priorityBefore) {
                // In the same edit: no upload carries the new number at an old revision -- the
                // site keeps its number for a repeat of one --, and what the site holds is
                // unknown until an upload of it succeeds (spec 002, R2).
                putLong(KEY_REV, clientRevision() + 1)
                if (prefs.contains(KEY_SENT_PRIORITY)) {
                    putInt(KEY_SENT_PRIORITY, SENT_PRIORITY_UNKNOWN)
                }
            }
            putString(KEY_URL, settings.siteUrl.trim())
            putString(KEY_TOKEN, settings.token.trim())
            putInt(KEY_POINT, settings.pointNumber)
            putString(KEY_UUID, settings.deviceUuid.ifBlank { UUID.randomUUID().toString() })
            putString(KEY_FOLDER, settings.folderPath.ifBlank { defaultFolderPath() })
            putBoolean(KEY_SEND, settings.sendEnabled)
            putBoolean(KEY_NUMERIC, settings.numericInput)
            putBoolean(KEY_FINISH, settings.finishMode)
            putString(KEY_THEME, settings.themeMode.name)
            putString(KEY_LANG, settings.language.name)
            putString(KEY_SOURCE, settings.cutoffSource.name)
            putString(KEY_BEAM_DEVICE, settings.beamDevice.name)
            putString(KEY_BEAM_BOARDS, encodePicks(settings.beamBoards))
            putString(KEY_CHIPS_DEVICE, settings.chipsDevice.name)
            // One out of range is no dead time: the one stored stays, never one clamped to 1 s.
            putInt(
                KEY_DEAD_TIME,
                settings.deadTimeS.takeIf { it in DEAD_TIME_RANGE_S }
                    ?: prefs.getInt(KEY_DEAD_TIME, DEFAULT_DEAD_TIME_S).coerceIn(DEAD_TIME_RANGE_S),
            )
        }
    }

    /**
     * The priority the last successful upload carried: null when none has since this version (the
     * first cutoff carries the number), [SENT_PRIORITY_UNKNOWN] from a save that changed it until
     * an upload of it succeeds.
     */
    fun sentPriority(): Int? =
        if (prefs.contains(KEY_SENT_PRIORITY)) prefs.getInt(KEY_SENT_PRIORITY, SENT_PRIORITY_UNKNOWN) else null

    /** The site took an upload carrying [priority]. */
    fun recordSentPriority(priority: Int) {
        prefs.edit { putInt(KEY_SENT_PRIORITY, priority) }
    }

    /**
     * Start a new competition: clear the upload token and reset the control point to
     * 0. Folder, device id and preferences are kept; the on-disk backups are not
     * touched here (the caller only resets `results.txt`).
     *
     * The revision counter is kept too: the referee may enter the same competition's
     * token again to overwrite what this device sent, and the server rejects any
     * revision not above the one it holds for this device.
     */
    fun resetForNewCompetition() {
        prefs.edit {
            putString(KEY_TOKEN, "")
            putInt(KEY_POINT, 0)
            putBoolean(KEY_EMPTY_SNAPSHOT, false)
            // The priority stays, as the site's address does; what the last event's site took is
            // no word on the next one's.
            remove(KEY_SENT_PRIORITY)
        }
    }

    /**
     * Current highest revision (the server rejects a stale one with HTTP 409). A Long,
     * since it counts every cutoff the device ever records; versions up to 0.6.1 stored
     * it as an Int, which getLong would refuse with a ClassCastException, so both are read.
     */
    fun clientRevision(): Long = revisionOf(prefs.all)

    private fun revisionOf(all: Map<String, *>): Long =
        when (val stored = all[KEY_REV]) {
            is Long -> stored
            is Int -> stored.toLong()
            else -> 0L
        }

    /** The stored priority; one outside 1-99, written by hand or an older build, reads as 50. */
    private fun priorityOf(all: Map<String, *>): Int =
        (all[KEY_PRIORITY] as? Int)?.takeIf { it in PRIORITY_RANGE } ?: PRIORITY_DEFAULT

    /** Bump the revision on each cutoff so the newest snapshot is always accepted. */
    fun nextClientRevision(): Long =
        synchronized(REVISION_LOCK) {
            val next = clientRevision() + 1
            prefs.edit { putLong(KEY_REV, next) }
            next
        }

    /** An empty list may clear the server only after an explicit cutoff deletion. */
    fun allowsEmptySnapshot(): Boolean = prefs.getBoolean(KEY_EMPTY_SNAPSHOT, false)

    fun allowEmptySnapshot() {
        prefs.edit { putBoolean(KEY_EMPTY_SNAPSHOT, true) }
    }

    private fun ensureDeviceUuid() {
        if (prefs.getString(KEY_UUID, "").isNullOrBlank()) {
            prefs.edit { putString(KEY_UUID, UUID.randomUUID().toString()) }
        }
    }

    private companion object {
        /** Every store of the process writes one file: the revision is read and raised under this. */
        val REVISION_LOCK = Any()

        const val KEY_URL = "site_url"
        const val KEY_TOKEN = "token"
        const val KEY_POINT = "point_number"
        const val KEY_UUID = "device_uuid"
        const val KEY_FOLDER = "folder_path"
        const val KEY_SEND = "send_enabled"
        const val KEY_NUMERIC = "numeric_input"
        const val KEY_FINISH = "finish_mode"
        const val KEY_THEME = "theme_mode"
        const val KEY_LANG = "language"
        const val KEY_SOURCE = "cutoff_source"
        const val KEY_BEAM_DEVICE = "beam_device"
        const val KEY_CHIPS_DEVICE = "chips_device"
        const val KEY_DEAD_TIME = "dead_time_s"
        const val KEY_BEAM_BOARD = "beam_board_name" // before spec 003: carried over
        const val KEY_BEAM_BOARDS = "beam_boards"
        const val KEY_REV = "client_revision"
        const val KEY_EMPTY_SNAPSHOT = "allow_empty_snapshot"
        const val KEY_PRIORITY = "priority"
        const val KEY_SENT_PRIORITY = "sent_priority"
    }
}

/** [SettingsStore.sentPriority] while a changed priority has not reached the site. */
const val SENT_PRIORITY_UNKNOWN = 0

/**
 * The board an older version read, [device] its beam then and [named] the board's name typed, as
 * the same board picked: the Bluetooth beam's by that name, the USB beam's as the board on the
 * phone's USB (spec 003).
 */
internal fun carriedOverPick(
    device: String?,
    named: String,
): List<BoardPick> =
    when (device) {
        "BLE_BEAM" -> if (named.isBlank()) emptyList() else listOf(BoardPick(BoardLink.BLE, named.trim(), named.trim()))
        "USB_BEAM" -> listOf(BoardPick(BoardLink.USB, USB_KEY, "USB"))
        else -> emptyList()
    }
