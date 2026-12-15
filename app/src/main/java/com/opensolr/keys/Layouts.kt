package com.opensolr.keys

enum class KType { CHAR, SHIFT, DELETE, MODE, EMOJI, SPACE, ENTER }

class Key(val type: KType, val text: String = "", val label: String = text, val weight: Float = 1f, val special: Boolean = false, val heightScale: Float = 1f, val round: Boolean = false) {
    var x = 0f; var y = 0f; var w = 0f; var h = 0f
    fun hit(px: Float, py: Float) = px >= x && px < x + w && py >= y && py < y + h
}

enum class Mode {
    LETTERS, NUMBERS, SYMBOLS,
    /** Number pads, opened by the field itself: a PIN or plain number, a number with sign or decimals, a phone number, a date or time. */
    PIN, DIGITS, PHONE, DATETIME;
    val pad: Boolean get() = this == PIN || this == DIGITS || this == PHONE || this == DATETIME
}

/** Long-press alternatives: the Gboard symbol for the key first, then accents (Romanian first). */
object Accents {
    private val symbols = mapOf(
        'q' to '%', 'w' to '\\', 'e' to '|', 'r' to '=', 't' to '[', 'y' to ']', 'u' to '<', 'i' to '>', 'o' to '{', 'p' to '}',
        'a' to '@', 's' to '#', 'd' to '$', 'f' to '_', 'g' to '&', 'h' to '-', 'j' to '+', 'k' to '(', 'l' to ')',
        'z' to '*', 'x' to '"', 'c' to '\'', 'v' to ':', 'b' to ';', 'n' to '!', 'm' to '?'
    )
    private val accents = mapOf(
        'a' to "ăâáàäãåā", 'e' to "éèêëēę", 'i' to "îíìïī", 'o' to "öóòôõøō", 'u' to "üúùûū",
        's' to "șşßśš", 't' to "țţ", 'c' to "çćč", 'n' to "ñń", 'z' to "žźż", 'y' to "ÿý", 'l' to "ł",
        'g' to "ğ", 'd' to "đ", '-' to "–—•", '$' to "€£¥₩₽", '"' to "„“”«»", '\'' to "‘’`", '.' to "@\"'_-?!;/:,.",
        '?' to "¿", '!' to "¡", ',' to "@\"'_-?!;/:,.",
        '1' to "¹½⅓¼⅛", '2' to "²⅔", '3' to "³¾⅜", '4' to "⁴", '5' to "⁵⅝", '6' to "⁶", '7' to "⁷⅞", '8' to "⁸", '9' to "⁹", '0' to "⁰ⁿ∅°"
    )
    /** Which alternative starts selected: the comma on the period and comma keys, the first one elsewhere. */
    fun defaultIndex(ch: String, alts: String): Int = if (ch == "," || ch == ".") alts.indexOf(',').coerceAtLeast(0) else 0

    /** What a number pad's key holds: the minus on the period (the comma on a date's), the plus on a phone number's 0. */
    fun ofPad(ch: String, mode: Mode): String? = when {
        ch == "." -> if (mode == Mode.DATETIME) "," else "-"
        ch == "0" && mode == Mode.PHONE -> "+"
        else -> null
    }

    /** The small symbol drawn in the key's corner. */
    fun hint(ch: String): String? = if (ch.length == 1) symbols[ch[0]]?.toString() else null

    fun of(ch: String, shifted: Boolean): String? {
        if (ch.length != 1) return null
        val c = ch[0].lowercaseChar()
        val sym = symbols[c]?.toString() ?: ""
        val acc = accents[c] ?: ""
        val alts = sym + (if (shifted) acc.uppercase() else acc)
        return alts.ifEmpty { null }
    }
}

object Layouts {
    /** Shift and delete beside the seven letters, in letter widths: 45.67 against 33.47 on iOS 27. */
    private const val SIDE_KEY = 1.365f

    private fun chars(s: String) = s.map { Key(KType.CHAR, it.toString()) }

    /** The rows for [mode]; [split] gives the bottom row a space bar in each half. */
    fun rows(mode: Mode, split: Boolean): List<List<Key>> =
        if (!split || mode.pad) rows(mode) else rows(mode).let { r -> r.dropLast(1) + listOf(splitBottom(r.last())) }

    private fun splitBottom(row: List<Key>): List<Key> {
        val i = row.indexOfFirst { it.type == KType.SPACE }
        return row.subList(0, i + 1) + Key(KType.SPACE, " ", "space", weight = 0f) + row.subList(i + 1, row.size)
    }

    fun rows(mode: Mode): List<List<Key>> = when (mode) {
        Mode.LETTERS -> listOf(
            chars("1234567890"),
            chars("qwertyuiop"),
            chars("asdfghjkl"),
            listOf(Key(KType.SHIFT, weight = SIDE_KEY)) + chars("zxcvbnm") + Key(KType.DELETE, weight = SIDE_KEY),
            bottom("123")
        )
        // Both symbol pages keep the letters' five rows and their widths, so the keyboard does not change size between pages
        Mode.NUMBERS -> listOf(
            chars("1234567890"),
            chars("-/:;()$&@\""),
            chars("#%*+=_~<>"),
            listOf(Key(KType.MODE, "#+=", weight = SIDE_KEY)) + chars(".,?!'^`") + Key(KType.DELETE, weight = SIDE_KEY),
            bottom("ABC")
        )
        // Pads: a phone's number pad, equal square keys in columns, delete over return at the right; the plus of a phone
        // number is held on 0 and the minus of a signed number on the period, as on a phone
        Mode.PIN, Mode.DIGITS, Mode.PHONE -> pad("", ".,")
        Mode.DATETIME -> pad("/:", "-.")
        Mode.SYMBOLS -> listOf(
            chars("[]{}#%^*+="),
            chars("_\\|~<>€£¥•"),
            chars("°§¶©®™±×÷"),
            listOf(Key(KType.MODE, "123", weight = SIDE_KEY)) + chars(",?!'„”…") + Key(KType.DELETE, weight = SIDE_KEY),
            bottom("ABC")
        )
    }

    /** 1-9 with [side], if any, down the right, then [bottom] around 0 and return; delete over return. */
    private fun pad(side: String, bottom: String) = listOf(
        chars("123") + side.take(1).map { Key(KType.CHAR, it.toString(), special = true) },
        chars("456") + side.drop(1).map { Key(KType.CHAR, it.toString(), special = true) },
        chars("789") + Key(KType.DELETE, special = true),
        listOf(Key(KType.CHAR, bottom[0].toString(), special = true), Key(KType.CHAR, "0"), Key(KType.CHAR, bottom[1].toString(), special = true), Key(KType.ENTER, "\n", "return"))
    )

    // the bottom row is as tall as the others; its side keys are narrow, so the space bar is as wide as it gets
    private fun bottom(modeLabel: String) = listOf(
        Key(KType.MODE, modeLabel, weight = 1.1f),
        Key(KType.SPACE, " ", "space", weight = 0f),
        Key(KType.CHAR, ".", weight = 0.95f, special = true),
        // return is a send arrow in a circle in the middle of its slot; only a touch on the circle types it
        Key(KType.ENTER, "\n", "return", weight = 1.35f, round = true)
    )
}
