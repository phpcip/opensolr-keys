package com.opensolr.keys

import android.content.Context

/** The words kept as typed, offered on the bar and as the fix for a typo of them, the most used first. */
object Learned {
    const val FILE = "learned_uses"

    private class Snap(val plain: Array<String>, val words: Array<String>, val uses: IntArray, val byLen: HashMap<Int, IntArray>) {
        /** The letters the words begin with. */
        val firsts: List<Char> = plain.mapNotNull { it.firstOrNull() }.distinct()
    }

    /** The last question to [fix] and its answer, good for the same list with the same uses: the space key asks what the bar just asked. */
    private class Answer(val snap: Snap, val turn: Int, val typed: String, val fix: String?)
    @Volatile private var answer: Answer? = null
    /** Counts the uses noted since the start. */
    @Volatile private var turn = 0

    @Volatile private var snap = Snap(emptyArray(), emptyArray(), IntArray(0), HashMap())
    /** Uses counted since the last save; written in one go when a field closes. Touched on the dictionary's thread only. */
    private val changed = HashMap<String, Int>()

    /** Built again when the list changes, on the dictionary's thread: sorted by the word without diacritics. */
    fun rebuild(ctx: Context, learned: Set<String>) {
        val sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val counts = sp.all
        val raw = learned.toTypedArray()
        val rawPlain = Array(raw.size) { Dictionary.strip(raw[it]) }
        val order = raw.indices.sortedWith(compareBy<Int>({ rawPlain[it] }, { raw[it] }))
        val words = Array(order.size) { raw[order[it]] }
        val plain = Array(order.size) { rawPlain[order[it]] }
        val uses = IntArray(words.size) { changed[words[it]] ?: (counts[words[it]] as? Int) ?: 0 }
        val lists = HashMap<Int, MutableList<Int>>()
        for (i in plain.indices) lists.getOrPut(plain[i].length) { ArrayList() }.add(i)
        val byLen = HashMap<Int, IntArray>(lists.size)
        for ((len, ids) in lists) byLen[len] = ids.toIntArray()
        changed.keys.retainAll(learned)
        val gone = counts.keys.filter { it !in learned }
        if (gone.isNotEmpty()) sp.edit().apply { for (k in gone) remove(k) }.apply()
        snap = Snap(plain, words, uses, byLen)
    }

    /** One more use of [word], when it is one of the list. */
    fun bump(word: String) {
        val s = snap
        val i = indexOf(s, word.lowercase())
        if (i < 0) return
        s.uses[i]++
        turn++
        changed[s.words[i]] = s.uses[i]
    }

    fun save(ctx: Context) {
        if (changed.isEmpty()) return
        val e = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
        for ((w, n) in changed) e.putInt(w, n)
        e.apply()
        changed.clear()
    }

    /** The words of the list that [typed] is the start of, the most used first, then the shortest. */
    fun complete(typed: String, limit: Int): List<String> {
        if (typed.length < 2 || limit <= 0) return emptyList()
        val lw = typed.lowercase()
        val pre = Dictionary.strip(lw)
        val s = snap
        val best = ArrayList<Int>(limit + 1)
        var k = lowerBound(s.plain, pre)
        while (k < s.plain.size && s.plain[k].startsWith(pre)) {
            if (s.plain[k].length > pre.length && (lw == pre || s.words[k].startsWith(lw))) {
                var at = best.size
                while (at > 0 && better(s, k, best[at - 1])) at--
                if (at < limit) {
                    best.add(at, k)
                    if (best.size > limit) best.removeAt(best.size - 1)
                }
            }
            k++
        }
        return best.map { Dictionary.recase(typed, s.words[it]) }
    }

    /** The word of the list [typed] is one slip away from (a letter wrong, missing, extra or swapped, or diacritics), the most used. */
    fun fix(typed: String): String? {
        if (typed.length < 3) return null
        val s = snap; val t = turn
        answer?.let { if (it.snap === s && it.turn == t && it.typed == typed) return it.fix }
        return find(s, typed).also { answer = Answer(s, t, typed, it) }
    }

    private fun find(s: Snap, typed: String): String? {
        val p = Dictionary.strip(typed.lowercase())
        if (p.isEmpty()) return null
        var best = -1
        // the most used; of those used as often the shortest, then the first in order
        fun take(i: Int) {
            if (best < 0 || s.uses[i] > s.uses[best] || s.uses[i] == s.uses[best] &&
                (s.plain[i].length < s.plain[best].length || s.plain[i].length == s.plain[best].length && i < best)) best = i
        }
        // the slip after the first letter: the words of nearly its length that begin with the same one, which stand together
        for (len in p.length - 1..p.length + 1) {
            val ids = s.byLen[len] ?: continue
            var lo = 0; var hi = ids.size
            while (lo < hi) { val mid = (lo + hi) ushr 1; val w = s.plain[ids[mid]]; if (w.isEmpty() || w[0] < p[0]) lo = mid + 1 else hi = mid }
            while (lo < ids.size && s.plain[ids[lo]][0] == p[0]) { if (oneSlip(p, s.plain[ids[lo]])) take(ids[lo]); lo++ }
        }
        // the first letter itself is the slip: what was meant is then known but for one letter, and looked up
        fun look(plain: String) { var k = lowerBound(s.plain, plain); while (k < s.plain.size && s.plain[k] == plain) take(k++) }
        val rest = p.substring(1)
        look(rest)
        if (p.length > 1) look("" + p[1] + p[0] + p.substring(2))
        for (c in s.firsts) if (c != p[0]) { look(c + rest); look(c + p) }
        if (best < 0 || s.words[best] == typed.lowercase()) return null
        return Dictionary.recase(typed, s.words[best])
    }

    private fun better(s: Snap, a: Int, b: Int): Boolean =
        s.uses[a] > s.uses[b] || s.uses[a] == s.uses[b] && s.words[a].length < s.words[b].length

    private fun indexOf(s: Snap, lw: String): Int {
        var k = lowerBound(s.plain, Dictionary.strip(lw))
        val p = Dictionary.strip(lw)
        while (k < s.plain.size && s.plain[k] == p) { if (s.words[k] == lw) return k; k++ }
        return -1
    }

    private fun lowerBound(a: Array<String>, key: String): Int {
        var lo = 0; var hi = a.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (a[mid] < key) lo = mid + 1 else hi = mid }
        return lo
    }

    /** Equal, or one letter replaced, added, dropped, or two neighbours swapped. */
    private fun oneSlip(a: String, b: String): Boolean {
        if (a == b) return true
        val la = a.length; val lb = b.length
        if (la == lb) {
            var i = 0
            while (i < la && a[i] == b[i]) i++
            if (i + 1 < la && a[i] == b[i + 1] && a[i + 1] == b[i] && a.regionMatches(i + 2, b, i + 2, la - i - 2)) return true
            return a.regionMatches(i + 1, b, i + 1, la - i - 1)
        }
        if (kotlin.math.abs(la - lb) != 1) return false
        val (long, short) = if (la > lb) a to b else b to a
        var i = 0
        while (i < short.length && long[i] == short[i]) i++
        return long.regionMatches(i + 1, short, i, short.length - i)
    }
}
