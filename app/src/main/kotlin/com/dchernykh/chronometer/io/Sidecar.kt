package com.dchernykh.chronometer.io

/**
 * The file beside `results.txt` that names this chronometer among an event's timing sources (spec 002,
 * contracts/sidecar.md), in the protocol generator's format: its device id, priority, stream and point.
 */
object Sidecar {
    const val NAME = "results.source.txt"

    // The generator's contract: an id of at most 64 characters, read line by line as Python's
    // splitlines() reads, so each of these would cut the id's line in two.
    private const val DEVICE_ID_MAX = 64
    private val BREAKS =
        setOf('\n', '\r', '\u000B', '\u000C', '\u001C', '\u001D', '\u001E', '\u0085', '\u2028', '\u2029')

    /**
     * The sidecar's `key=value` lines. The id is written trimmed, without `#` and line breaks; one
     * with nothing left names none, and the generator then names the device by its folder.
     */
    fun text(
        deviceId: String,
        priority: Int,
        point: Int,
    ): String {
        val clean = deviceId.filterNot { it == '#' || it in BREAKS }.trim()
        // Cut by characters as the generator and the site count them, never inside a surrogate pair.
        val device =
            clean.substring(
                0,
                clean.offsetByCodePoints(0, minOf(DEVICE_ID_MAX, clean.codePointCount(0, clean.length))),
            )
        val lines =
            listOfNotNull(
                device.takeIf { it.isNotEmpty() }?.let { "device_id=$it" },
                "priority=$priority",
                "stream=crossings",
                "point=$point",
            )
        return lines.joinToString(separator = "\n", postfix = "\n")
    }
}
