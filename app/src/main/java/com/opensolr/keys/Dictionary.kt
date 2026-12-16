package com.opensolr.keys

import android.content.Context
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.nio.channels.FileChannel
import java.text.Normalizer
import java.util.zip.CRC32
import kotlin.math.ln

/** Offline word and word-pair tables; corrections are chosen by the words around them. */
object Dictionary {
    /**
     * Compact tables: every word once, in one block of bytes (UTF-8), so six hundred thousand forms are a dozen arrays and no objects.
     * Text e is bytes[at[e] until at[e + 1]]: first the words, sorted (an id is a word's place among them), then the forms
     * without diacritics that are no words. A family (the same letters without diacritics) is a range of [members].
     */
    private class Model(
        val bytes: ByteArray,
        val at: IntArray,
        val freq: IntArray,
        /** Sorted; each entry is (id1 << 44) | (id2 << 24) | count (ids up to a million, counts up to 16M), so one primitive sort does it all. */
        val bi: LongBuffer,
        /** Every [STEP]th pair: a pair is found here to within one step, and only that piece of [bi], which may lie in a file, is read. */
        val marks: LongArray,
        /** The text of every distinct form without diacritics, in order; the family of form k is members[plainStart[k] until plainStart[k+1]], by count. */
        val forms: IntArray,
        val plainStart: IntArray,
        val members: IntArray,
        val plainFreq: IntArray,
        /** The forms common enough for the far search, in their order: all it has to walk. */
        val common: IntArray,
        /** Where the forms with each three first letters begin, aaa to zzz: a form is looked for among those alone. */
        val starts: IntArray,
        /** How likely each next letter is after every beginning of one and of two letters, see [lettersOfShort]. */
        val letters: FloatArray
    ) {
        fun length(text: Int) = at[text + 1] - at[text]
        fun word(id: Int) = String(bytes, at[id], length(id), Charsets.UTF_8)

        /** Text [e] against [key], as far as [key] goes: 0 when the text begins with it. */
        private fun compare(e: Int, key: ByteArray) = compare(bytes, at[e], minOf(length(e), key.size), key, 0, key.size)
        fun idOf(word: String): Int {
            val key = word.toByteArray()
            var lo = 0; var hi = freq.size
            while (lo < hi) { val mid = (lo + hi) ushr 1; if (compare(mid, key) < 0) lo = mid + 1 else hi = mid }
            return if (lo < freq.size && length(lo) == key.size && compare(lo, key) == 0) lo else -1
        }
        /** The first form that begins with [key] or comes after it; [past]: the first one after all that begin with it. */
        fun firstForm(key: ByteArray, past: Boolean = false): Int {
            val t = three(key, 0, key.size)
            var lo = if (t < 0) 0 else starts[t]; var hi = if (t < 0) forms.size else starts[t + 1]
            while (lo < hi) { val mid = (lo + hi) ushr 1; val c = compare(forms[mid], key); if (c < 0 || past && c == 0) lo = mid + 1 else hi = mid }
            return lo
        }
        fun formOf(plain: String): Int {
            val key = plain.toByteArray()
            val k = firstForm(key)
            return if (k < forms.size && length(forms[k]) == key.size && compare(forms[k], key) == 0) k else -1
        }
        fun contains(word: String) = idOf(word) >= 0
        fun family(plain: String): List<String> {
            val k = formOf(plain)
            if (k < 0) return emptyList()
            return (plainStart[k] until plainStart[k + 1]).map { word(members[it]) }
        }
        /** The letters of text [e] in [into]; how many there are. */
        fun read(e: Int, into: CharArray): Int {
            var i = at[e]; var n = 0
            while (i < at[e + 1]) {
                val b = bytes[i].toInt()
                into[n++] = when {
                    b >= 0 -> { i++; b }
                    b and 0x20 == 0 -> { i += 2; (b and 0x1f shl 6) or (bytes[i - 1].toInt() and 0x3f) }
                    else -> { i += 3; (b and 0x0f shl 12) or (bytes[i - 2].toInt() and 0x3f shl 6) or (bytes[i - 1].toInt() and 0x3f) }
                }.toChar()
            }
            return n
        }
    }

    @Volatile private var model: Model? = null
    @Volatile private var loadedLangs: Set<String> = emptySet()
    @Volatile private var loading = false

    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz'"
    private const val MIN_FIX_FREQ = 200
    /** A typo two slips away is fixed only in longer words, only to common ones, and only when the slips are likely ones. */
    private const val FAR_MIN_LENGTH = 6
    private const val FAR_MIN_FREQ = 3000
    private const val FAR_MAX_COST = 3.2
    /** Two words typed as one (thequick): both common and seen together. */
    private const val SPLIT_MIN_FREQ = 5000
    private const val SPLIT_MIN_PAIR = 20
    private const val COST_SPLIT = 1.2
    private const val SPLIT_PAIR_WEIGHT = 0.1
    /** A one-letter word is split off only when it is one of the commonest words there are (a lot, o zi). */
    private const val SPLIT_LETTER_FREQ = 1_000_000
    private const val SPLIT_LETTER_PAIR = 100
    /** Typos of three letters are fixed only when the slip is a likely one (teh, yuo). */
    private const val SHORT_MAX_COST = 1.0
    /** A word the corpus has seen only a handful of times, one likely slip from a word hundreds of times commoner, is a typo (helo, vreai). */
    private const val MARKED_MIN_LENGTH = 5
    private const val MARKED_MAX_COST = 1.0
    private const val SPLIT_LETTER_COST = 0.6
    private const val RARE_FREQ = 300
    private const val RARE_RATIO = 500L
    private const val RARE_MAX_COST = 1.6
    private const val COST_SWAP = 0.5
    private const val COST_NEAR = 1.0
    private const val COST_FAR = 3.0
    private const val COST_EXTRA = 1.5
    private const val COST_EXTRA_DOUBLE = 0.8
    private const val COST_MISSING = 1.6
    private const val COST_MISSING_DOUBLE = 0.7
    private const val COST_APOSTROPHE = 0.4

    /** For each letter a..z, the keys around it on the keyboard: the letters a slipping finger types instead. */
    private val near: Array<String> = run {
        val rows = listOf("qwertyuiop" to 0f, "asdfghjkl" to 0.5f, "zxcvbnm" to 1.5f)
        Array(26) { i ->
            val c = 'a' + i
            val r = rows.indexOfFirst { c in it.first }
            val x = rows[r].first.indexOf(c) + rows[r].second
            buildString {
                for ((rr, row) in rows.withIndex()) for ((j, o) in row.first.withIndex())
                    if (o != c && kotlin.math.abs(rr - r) <= 1 && kotlin.math.abs(j + row.second - x) <= 1.1f) append(o)
            }
        }
    }

    private fun subCost(typed: Char, meant: Char): Double =
        if (typed in 'a'..'z' && meant in near[typed - 'a']) COST_NEAR else COST_FAR

    /** English contractions typed without the apostrophe; none of them is a word of its own in either language. */
    private val contractions: Map<String, String> = listOf(
        "don't", "doesn't", "didn't", "can't", "won't", "isn't", "aren't", "wasn't", "weren't", "hasn't", "haven't", "hadn't",
        "couldn't", "shouldn't", "wouldn't", "mustn't", "i'm", "i've", "you're", "you've", "you'll", "you'd", "they're",
        "they've", "they'll", "we've", "that's", "what's", "he's", "she's", "it'll", "ain't", "where's", "here's", "there's",
        "who's", "how's", "y'all"
    ).associateBy { it.replace("'", "") } - "whos"
    private const val UNI_WEIGHT = 0.2
    private const val MARGIN_CONTEXT = 0.8
    private const val MARGIN_REVISE = 0.3
    private const val MARGIN_ALONE = 0.46
    /** A typed word that only lacks diacritics (masina → mașina) switches on a smaller lead: both spellings are in the corpus. */
    private const val MARGIN_DIACRITICS = 0.25
    private const val PROTECTED_FREQ = 40_000
    private const val EXTRA_FREQ = 1000
    private const val SHORT_TYPO_FREQ = 1_000_000

    /** Words that are all valid but often swapped; the context picks between them. */
    private val confusables = listOf(
        listOf("their", "there", "they're"), listOf("its", "it's"), listOf("your", "you're"),
        listOf("then", "than"), listOf("to", "too"), listOf("were", "we're", "where"),
        listOf("whose", "who's"), listOf("lose", "loose"), listOf("affect", "effect"), listOf("of", "off")
    ).flatMap { set -> set.map { it to set } }.toMap()

    fun ensureLoaded(ctx: Context, langs: Set<String>) {
        if (langs == loadedLangs || loading) return
        loading = true
        val app = ctx.applicationContext
        Thread {
            // every install has its own tables, also one of the same version
            val install = try { app.packageManager.getPackageInfo(app.packageName, 0).let { "${it.versionName} ${it.lastUpdateTime}" } } catch (_: Exception) { null }
            load(langs, install?.let { File(app.noBackupFilesDir, "words.bin") }, install ?: "") { app.assets.open(it).readBytes() }
        }.start()
    }

    /** The number of the three letters a..z a text begins with, or -1. */
    private fun three(b: ByteArray, i: Int, len: Int): Int {
        if (len < 3) return -1
        val x = b[i] - A; val y = b[i + 1] - A; val z = b[i + 2] - A
        return if (x in 0..25 && y in 0..25 && z in 0..25) (x * 26 + y) * 26 + z else -1
    }

    /** [n] bytes of [a] from [i] against [m] bytes of [b] from [j]: the order the tables are packed in. */
    private fun compare(a: ByteArray, i: Int, n: Int, b: ByteArray, j: Int, m: Int): Int {
        for (x in 0 until minOf(n, m)) {
            val p = a[i + x]; val q = b[j + x]
            if (p != q) return (p.toInt() and 0xff) - (q.toInt() and 0xff)
        }
        return n - m
    }

    /** A sorted list of texts inside a block of bytes: where each begins, its length in the byte before it. */
    private class Texts(val bytes: ByteArray, val at: IntArray) {
        fun length(i: Int) = bytes[at[i] - 1].toInt() and 0xff
        fun compare(i: Int, other: Texts, j: Int) = compare(bytes, at[i], length(i), other.bytes, other.at[j], other.length(j))
    }

    private fun texts(sorted: Array<String>): Texts {
        val out = java.io.ByteArrayOutputStream()
        val at = IntArray(sorted.size)
        for ((i, w) in sorted.withIndex()) { val b = w.toByteArray(); out.write(b.size); at[i] = out.size(); out.write(b) }
        return Texts(out.toByteArray(), at)
    }

    /** The block of [Model.bytes] while it is filled: text e is bytes[at[e] until at[e + 1]]. */
    private class Block(size: Int, count: Int) {
        var bytes = ByteArray(size)
        var at = IntArray(count + 1)
        var n = 0
        fun add(from: Texts, i: Int): Int {
            val len = from.length(i); val start = at[n]
            if (start + len > bytes.size) bytes = bytes.copyOf(bytes.size + bytes.size / 8 + len)
            if (n + 1 == at.size) at = at.copyOf(at.size + at.size / 8 + 1)
            System.arraycopy(from.bytes, from.at[i], bytes, start, len)
            at[++n] = start + len
            return n - 1
        }
        fun compare(e: Int, other: Texts, j: Int) = compare(bytes, at[e], at[e + 1] - at[e], other.bytes, other.at[j], other.length(j))
    }

    /** One language's tables as packed ahead of time (tools/dict/pack.py): sorted, ready to be merged. */
    private class Lex(val words: Texts, val freq: IntArray, val forms: Texts, val plainOf: IntArray, val pairs: LongArray)

    private const val LEX_MAGIC = 0x3158454C

    private fun readLex(bytes: ByteArray): Lex {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(b.int == LEX_MAGIC)
        val n = b.int
        fun text(len: Int): Int { val at = b.position(); b.position(at + len); return at }
        fun ints(n: Int): IntArray { val v = IntArray(n); b.asIntBuffer().get(v); b.position(b.position() + 4 * n); return v }
        val words = IntArray(n) { text(b.get().toInt() and 0xff) }
        val freq = ints(n)
        val p = b.int
        // a form spelled like a word is that word's own text
        val forms = IntArray(p) { val len = b.get().toInt() and 0xff; if (len == 0) words[b.int] else text(len) }
        val plainOf = ints(n)
        val pairs = LongArray(b.int)
        b.asLongBuffer().get(pairs)
        return Lex(Texts(bytes, words), freq, Texts(bytes, forms), plainOf, pairs)
    }

    /** Sorted lists read as one sorted list of distinct texts, each handed to [take]; [maps] gets, for each list, where its texts went. */
    private inline fun mergeSorted(lists: List<Texts>, maps: List<IntArray>, take: (Texts, Int) -> Unit): Int {
        val at = IntArray(lists.size)
        var n = 0
        while (true) {
            // the smallest text at the head of the lists, and which lists have it
            var min = -1; var having = 0
            for (s in lists.indices) if (at[s] < lists[s].at.size) {
                val c = if (min < 0) -1 else lists[s].compare(at[s], lists[min], at[min])
                if (c < 0) { min = s; having = 1 shl s } else if (c == 0) having = having or (1 shl s)
            }
            if (min < 0) return n
            take(lists[min], at[min])
            for (s in lists.indices) if (having and (1 shl s) != 0) { maps[s][at[s]] = n; at[s]++ }
            n++
        }
    }

    /** Two sorted pair tables as one, a pair both have once with its counts added. */
    private fun mergePairs(a: LongArray, b: LongArray): LongArray {
        val out = LongArray(a.size + b.size)
        var i = 0; var j = 0; var n = 0
        while (i < a.size || j < b.size) {
            val v = if (j >= b.size || (i < a.size && a[i] <= b[j])) a[i++] else b[j++]
            if (n > 0 && (out[n - 1] ushr 24) == (v ushr 24)) {
                val sum = minOf((out[n - 1] and 0xffffff) + (v and 0xffffff), 0xffffffL)
                out[n - 1] = (v and (-1L shl 24)) or sum
            } else out[n++] = v
        }
        return if (n == out.size) out else out.copyOf(n)
    }

    /**
     * The tables of [langs]: as [keep] holds them from an earlier start, else merged from the packed ones ([open]) and kept
     * there for the next start. [version] tells the app's versions apart: another one's tables are not read.
     */
    internal fun load(langs: Set<String>, keep: File? = null, version: String = "", open: (String) -> ByteArray) {
        // the pairs after it stand at a multiple of their own size
        val key = (version + " " + langs.sorted().joinToString(" ")).let { it.padEnd((it.length + 7) / 8 * 8) }
        val file = keep.takeIf { langs.isNotEmpty() }
        val kept = file?.let { readKept(it, key) }
        if (kept != null) use(kept, langs)
        else {
            var whole = true
            use(build(langs, open) { whole = false }, langs)
            // a table that could not be read this time is not left out for good
            if (file != null && whole) { writeKept(file, key, model!!); readKept(file, key)?.let { use(it, langs) } }
        }
        loading = false
    }

    private fun use(m: Model, langs: Set<String>) {
        model = m
        loadedLangs = langs
        // answers kept from the old tables are dropped: each memo holds the tables it came from
        chosen = null; completed = null
    }

    /** The packed tables of [langs] merged; [missed] is told of one that could not be read. */
    private fun build(langs: Set<String>, open: (String) -> ByteArray, missed: () -> Unit): Model {
        // every language's tables come sorted: they are merged in one pass each, with no hash table and no sorting
        val lexes = langs.mapNotNull { lang -> try { readLex(open("lex_$lang.bin")) } catch (_: Exception) { missed(); null } }
        // the hand-kept list (slang, regional and old words) and the protected words: a few thousand, sorted here
        val extra = langs.flatMap { lang ->
            try { String(open("words_$lang.txt"), Charsets.UTF_8).lineSequence().filter { it.isNotEmpty() }.toList() }
            catch (e: Exception) { if (e !is FileNotFoundException) missed(); emptyList() }
        }.distinct().sorted().toTypedArray()
        val prot = Fun.PROTECTED.sorted().toTypedArray()
        val lists = lexes.map { it.words } + listOf(texts(extra), texts(prot))
        val maps = lists.map { IntArray(it.at.size) }
        val block = Block(lists.sumOf { l -> l.at.indices.sumOf { l.length(it) } }, lists.sumOf { it.at.size })
        val n = mergeSorted(lists, maps) { from, i -> block.add(from, i) }
        // counts of a word in both languages are added
        val freq = IntArray(n)
        for ((k, lex) in lexes.withIndex()) { val map = maps[k]; for (i in lex.freq.indices) freq[map[i]] += lex.freq[i] }
        // known words, never taken for a typo of a commoner one; protected words are never rare
        for (i in extra.indices) { val g = maps[lexes.size][i]; freq[g] = maxOf(freq[g], EXTRA_FREQ) }
        for (i in prot.indices) { val g = maps[lexes.size + 1][i]; freq[g] = maxOf(freq[g], PROTECTED_FREQ) }
        // the forms without diacritics, merged the same way; each word gets its form's merged index
        val extraPlain = extra.map { strip(it) }.distinct().sorted().toTypedArray()
        val protPlain = prot.map { strip(it) }.distinct().sorted().toTypedArray()
        val plainLists = lexes.map { it.forms } + listOf(texts(extraPlain), texts(protPlain))
        val plainMaps = plainLists.map { IntArray(it.at.size) }
        val forms = IntArray(plainLists.sumOf { it.at.size })
        // a form that is a word too is that word's text: both come in order, so one walk over the words finds it
        var w = 0; var k = 0
        val p = mergeSorted(plainLists, plainMaps) { from, i ->
            var c = 1
            while (w < n) { c = block.compare(w, from, i); if (c >= 0) break; w++ }
            forms[k++] = if (w < n && c == 0) w else block.add(from, i)
        }
        val plainOf = IntArray(n)
        for ((k, lex) in lexes.withIndex()) { val map = maps[k]; val pm = plainMaps[k]; for (i in lex.plainOf.indices) plainOf[map[i]] = pm[lex.plainOf[i]] }
        for (i in extra.indices) plainOf[maps[lexes.size][i]] = plainMaps[lexes.size][extraPlain.binarySearch(strip(extra[i]))]
        for (i in prot.indices) plainOf[maps[lexes.size + 1][i]] = plainMaps[lexes.size + 1][protPlain.binarySearch(strip(prot[i]))]
        // families: ids grouped by their form without diacritics, each family by count (ties in sorted order)
        val starts = IntArray(p + 1)
        for (g in 0 until n) starts[plainOf[g] + 1]++
        for (k in 0 until p) starts[k + 1] += starts[k]
        val fill = starts.copyOf(p)
        val members = IntArray(n)
        for (g in 0 until n) members[fill[plainOf[g]]++] = g
        val plainFreq = IntArray(p)
        for (k in 0 until p) {
            val from = starts[k]; val to = starts[k + 1]
            for (x in from + 1 until to) {
                val id = members[x]; val f = freq[id]
                var y = x - 1
                while (y >= from && freq[members[y]] < f) { members[y + 1] = members[y]; y-- }
                members[y + 1] = id
            }
            var sum = 0
            for (x in from until to) sum += freq[members[x]]
            plainFreq[k] = sum
        }
        // pairs: each language's ids become merged ids (in the same order, so each table stays sorted), then merged
        var pairsTable = LongArray(0)
        for ((k, lex) in lexes.withIndex()) {
            val map = maps[k]
            val mine = LongArray(lex.pairs.size)
            for ((i, v) in lex.pairs.withIndex()) {
                val g1 = map[(v ushr 44).toInt()].toLong()
                val g2 = map[((v ushr 24) and 0xfffff).toInt()].toLong()
                mine[i] = (g1 shl 44) or (g2 shl 24) or (v and 0xffffff)
            }
            // the table is searched as signed numbers: pairs whose first id reaches the top bit come first
            val neg = mine.indexOfFirst { it < 0 }
            val signed = if (neg <= 0) mine else mine.copyOfRange(neg, mine.size) + mine.copyOfRange(0, neg)
            pairsTable = if (pairsTable.isEmpty()) signed else mergePairs(pairsTable, signed)
        }
        val bytes = block.bytes.copyOf(block.at[block.n]); val at = block.at.copyOf(block.n + 1); val form = forms.copyOf(p)
        val common = plainFreq.indices.filter { plainFreq[it] >= FAR_MIN_FREQ && at[form[it] + 1] > at[form[it]] }.toIntArray()
        val threes = IntArray(THREES)
        var t = 0
        for (k in 0 until p) { val x = three(bytes, at[form[k]], at[form[k] + 1] - at[form[k]]); while (t <= x) threes[t++] = k }
        while (t < THREES) threes[t++] = p
        val marks = LongArray((pairsTable.size + STEP - 1) / STEP) { pairsTable[it * STEP] }
        return Model(bytes, at, freq, LongBuffer.wrap(pairsTable), marks, form, starts, members, plainFreq, common, threes, lettersOfShort(bytes, at, form, plainFreq))
    }

    // ---- the merged tables, kept in a file ----

    private const val KEPT_MAGIC = 0x3154574B
    private const val CHUNK = 1 shl 18

    /**
     * Keeps [m] in [file]: its sizes and [key], the pairs, the other arrays, the texts, and the sum of it all at the end.
     * Written beside and put in place whole; where there is no room, or it fails, the packed tables serve the next start too.
     */
    private fun writeKept(file: File, key: String, m: Model) {
        val name = key.toByteArray()
        val ints = listOf(m.at, m.freq, m.forms, m.plainStart, m.members, m.plainFreq, m.common, m.starts)
        val fresh = File(file.path + ".new")
        try {
            val size = keptSize(name.size, m.bytes.size, m.bi.limit(), ints.sumOf { it.size.toLong() })
            if (fresh.absoluteFile.parentFile!!.usableSpace < 4 * size) return
            FileOutputStream(fresh).channel.use { out ->
                val sum = CRC32()
                val b = ByteBuffer.allocateDirect(CHUNK).order(ByteOrder.LITTLE_ENDIAN)
                fun send() { b.flip(); sum.update(b); b.rewind(); while (b.hasRemaining()) out.write(b); b.clear() }
                b.putInt(KEPT_MAGIC).putInt(name.size).putInt(m.bytes.size).putInt(m.bi.limit())
                for (v in ints) b.putInt(v.size)
                b.put(name); send()
                val pairs = m.bi.duplicate(); pairs.position(0)
                while (pairs.hasRemaining()) {
                    val n = minOf(CHUNK / 8, pairs.remaining())
                    val part = pairs.duplicate(); part.limit(pairs.position() + n)
                    b.asLongBuffer().put(part); b.position(8 * n); pairs.position(pairs.position() + n); send()
                }
                for (v in ints) for (i in v.indices step CHUNK / 4) { val n = minOf(CHUNK / 4, v.size - i); b.asIntBuffer().put(v, i, n); b.position(4 * n); send() }
                b.asFloatBuffer().put(m.letters); b.position(4 * m.letters.size); send()
                for (i in m.bytes.indices step CHUNK) { b.put(m.bytes, i, minOf(CHUNK, m.bytes.size - i)); send() }
                b.putInt(sum.value.toInt()); b.flip(); while (b.hasRemaining()) out.write(b)
            }
            if (!fresh.renameTo(file)) fresh.delete()
        } catch (_: Exception) { fresh.delete() }
    }

    private fun keptSize(name: Int, bytes: Int, pairs: Int, ints: Long): Long =
        4L * (4 + KEPT_INTS) + name + 8L * pairs + 4 * ints + 4L * BEGINNINGS * 26 + bytes + 4
    /** The arrays of whole numbers in the file. */
    private const val KEPT_INTS = 8

    /**
     * The tables [file] holds, or null when there are none, they are not [key]'s, or the file is not whole and sound. The pairs
     * stay in the file and are read through the system's memory, which takes it back when it needs it.
     */
    private fun readKept(file: File, key: String): Model? = try {
        FileInputStream(file).channel.use { ch ->
            val name = key.toByteArray()
            val sum = CRC32()
            val b = ByteBuffer.allocateDirect(CHUNK).order(ByteOrder.LITTLE_ENDIAN)
            fun take(n: Int) { b.clear(); b.limit(n); while (b.hasRemaining()) if (ch.read(b) < 0) throw EOFException(); b.flip(); sum.update(b); b.rewind() }
            take(4 * (4 + KEPT_INTS) + name.size)
            val magic = b.int; val nameSize = b.int; val textBytes = b.int; val pairs = b.int
            val sizes = IntArray(KEPT_INTS) { b.int }
            val has = ByteArray(name.size).also { b.get(it) }
            val sound = magic == KEPT_MAGIC && nameSize == name.size && has.contentEquals(name) && textBytes >= 0 && pairs >= 0 && sizes.all { it >= 0 } &&
                keptSize(name.size, textBytes, pairs, sizes.sumOf { it.toLong() }) == ch.size()
            if (!sound) return null
            val at = ch.position()
            val marks = LongArray((pairs + STEP - 1) / STEP)
            val some = LongArray(CHUNK / 8)
            for (i in 0 until pairs step some.size) {
                val n = minOf(some.size, pairs - i)
                take(8 * n); b.asLongBuffer().get(some, 0, n)
                for (j in 0 until n step STEP) marks[(i + j) / STEP] = some[j]
            }
            val ints = sizes.map { size -> IntArray(size).also { v -> for (i in v.indices step CHUNK / 4) { val n = minOf(CHUNK / 4, size - i); take(4 * n); b.asIntBuffer().get(v, i, n) } } }
            val letters = FloatArray(BEGINNINGS * 26).also { take(4 * it.size); b.asFloatBuffer().get(it) }
            val bytes = ByteArray(textBytes).also { v -> for (i in v.indices step CHUNK) { val n = minOf(CHUNK, textBytes - i); take(n); b.get(v, i, n) } }
            val summed = sum.value.toInt()
            take(4)
            if (b.int != summed) return null
            val bi = ch.map(FileChannel.MapMode.READ_ONLY, at, 8L * pairs).order(ByteOrder.LITTLE_ENDIAN).asLongBuffer()
            Model(bytes, ints[0], ints[1], bi, marks, ints[2], ints[3], ints[4], ints[5], ints[6], ints[7], letters)
        }
    } catch (_: Exception) { null }

    private const val STEP = 64
    private const val A = 'a'.code.toByte()
    /** The beginnings of one letter and of two. */
    private const val BEGINNINGS = 26 + 26 * 26
    /** All beginnings of three letters, and the end. */
    private const val THREES = 26 * 26 * 26 + 1

    private val marks = Regex("\\p{M}+")

    fun strip(s: String): String {
        var ascii = true
        for (ch in s) if (ch.code > 0x7f) { ascii = false; break }
        if (ascii) return s
        return Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "")
    }

    /**
     * How likely each letter a..z is to follow [prefix], from the words that start with it, as a share of 1;
     * null when nothing is known (no prefix, no words). Binary search for the range, one pass over it.
     */
    fun nextLetters(prefix: String): FloatArray? {
        val m = model ?: return null
        val pre = strip(prefix.lowercase())
        if (pre.isEmpty() || pre.any { it !in 'a'..'z' }) return null
        if (pre.length <= 2) {
            val at = 26 * if (pre.length == 1) pre[0] - 'a' else 26 + (pre[0] - 'a') * 26 + (pre[1] - 'a')
            return m.letters.copyOfRange(at, at + 26).takeIf { v -> v.any { it > 0f } }
        }
        val known = synchronized(lettersOf) {
            if (lettersModel !== m) { lettersOf.clear(); lettersModel = m }
            lettersOf[pre]
        }
        if (known != null) return if (known === NONE) null else known
        val v = lettersFor(m, pre)
        synchronized(lettersOf) { if (lettersModel === m) lettersOf[pre] = v ?: NONE }
        return v
    }

    /**
     * The answers of [lettersFor] for the beginnings with the most words under them, a..z then aa..zz, all worked out in
     * one pass over the forms while the tables are loaded: no key waits for such a scan.
     */
    private fun lettersOfShort(bytes: ByteArray, at: IntArray, forms: IntArray, freq: IntArray): FloatArray {
        val out = FloatArray(BEGINNINGS * 26)
        val total = DoubleArray(BEGINNINGS)
        for (k in forms.indices) {
            val from = at[forms[k]]; val len = at[forms[k] + 1] - from
            if (len < 2) continue
            val a = bytes[from] - A; val b = bytes[from + 1] - A
            if (a !in 0..25 || b !in 0..25) continue
            val f = freq[k].toFloat()
            out[a * 26 + b] += f; total[a] += f
            val c = if (len > 2) bytes[from + 2] - A else -1
            if (c in 0..25) { val two = 26 + a * 26 + b; out[two * 26 + c] += f; total[two] += f }
        }
        for (i in out.indices) if (total[i / 26] > 0.0) out[i] = (out[i] / total[i / 26]).toFloat()
        return out
    }

    private fun lettersFor(m: Model, pre: String): FloatArray? {
        val key = pre.toByteArray()
        val out = FloatArray(26)
        var total = 0.0
        for (k in m.firstForm(key) until m.firstForm(key, past = true)) {
            val e = m.forms[k]
            if (m.length(e) > key.size) {
                val c = m.bytes[m.at[e] + key.size] - A
                if (c in 0..25) { val f = m.plainFreq[k].toFloat(); out[c] += f; total += f }
            }
        }
        if (total <= 0.0) return null
        for (j in 0 until 26) out[j] = (out[j] / total).toFloat()
        return out
    }

    fun contains(word: String): Boolean = model?.contains(word.lowercase()) == true

    /** True when the dictionary has [word] or a word of the same letters with diacritics; also while it is not loaded yet. */
    fun knows(word: String): Boolean {
        val m = model ?: return true
        val lw = word.lowercase()
        return m.contains(lw) || m.family(strip(lw)).isNotEmpty()
    }

    /** How often the words with these ids were seen side by side; 0 when one of them is no word (-1). */
    private fun bigram(m: Model, i1: Int, i2: Int): Int {
        if (i1 < 0 || i2 < 0) return 0
        val key = (i1.toLong() shl 44) or (i2.toLong() shl 24)
        var lo = 0; var hi = m.marks.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (m.marks[mid] and (-1L shl 24) <= key) lo = mid + 1 else hi = mid }
        hi = minOf(lo * STEP, m.bi.limit()) - 1
        lo = maxOf(0, (lo - 1) * STEP)
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val k = m.bi.get(mid) and (-1L shl 24)
            when {
                k < key -> lo = mid + 1
                k > key -> hi = mid - 1
                else -> return (m.bi.get(mid) and 0xffffff).toInt()
            }
        }
        return 0
    }

    private fun score(m: Model, prev: Int, c: Int, next: Int): Double =
        ln(1.0 + bigram(m, prev, c)) + ln(1.0 + bigram(m, c, next)) + UNI_WEIGHT * ln(1.0 + if (c >= 0) m.freq[c] else 0)

    /** The other readings of a known word: the same letters with other diacritics, and the words it is often swapped with. */
    private fun candidates(m: Model, lw: String): List<String> {
        val out = LinkedHashSet<String>()
        out.addAll(m.family(strip(lw)))
        confusables[lw]?.let { out.addAll(it) }
        out.remove(lw)
        return out.toList()
    }

    /** True when the context could change this word later (several readings exist). */
    fun isAmbiguous(typed: String): Boolean {
        val m = model ?: return false
        val lw = typed.lowercase()
        return m.family(strip(lw)).size > 1 || confusables.containsKey(lw)
    }

    /**
     * The word to write instead of [typed] given the word before and (when known) after it,
     * with the typed capitalization, or null to leave it alone.
     */
    /** The most common spelling of a word's family (si → și), used as context for its neighbours. */
    fun canonical(word: String): String {
        val m = model ?: return word
        val lw = word.lowercase()
        return m.family(strip(lw)).firstOrNull() ?: lw
    }

    /** The last answer, its question and the tables it came from, kept together: the bar's thread and the keys' never mix two. */
    private class Memo<T>(val model: Any?, val key: String, val value: T)
    @Volatile private var chosen: Memo<String?>? = null

    fun choose(prev: String?, typed: String, next: String?, revising: Boolean = false): String? {
        // the bar and the space key ask about the same word one after the other
        if (next != null || revising) return pick(prev, typed, next, revising)
        val key = (prev ?: "") + "\u0001" + typed
        val m = model
        chosen?.let { if (it.key == key && it.model === m) return it.value }
        val v = pick(prev, typed, null, false)
        chosen = Memo(m, key, v)
        return v
    }

    private fun pick(prev: String?, typed: String, next: String?, revising: Boolean): String? {
        val m = model ?: return null
        if (typed == "i" && loadedLangs.size == 1 && "en" in loadedLangs) return "I"
        if (typed.length < 2) return null
        if (typed.length > 1 && typed.substring(1).any { it.isUpperCase() }) return null
        val lw = typed.lowercase()
        if (!lw.all { it.isLetter() || it == '\'' }) return null
        if (Fun.protectedWord(lw)) return null
        // a known word typed with its diacritics is what was meant; an unknown one may still hide a slip (mâncarw)
        if (!revising && lw != strip(lw) && m.contains(lw)) return null
        if ("en" in loadedLangs) contractions[lw]?.let { return recase(typed, it) }
        // the words around it, looked up once for every candidate
        val p = prev?.let { m.idOf(it.lowercase()) } ?: -1; val n = next?.let { m.idOf(canonical(it)) } ?: -1
        val plain = strip(lw)
        val known = m.idOf(lw)
        if (known >= 0) {
            var best: String? = null; var bestScore = Double.NEGATIVE_INFINITY
            for (c in candidates(m, lw)) {
                val s = score(m, p, m.idOf(c), n)
                if (s > bestScore) { bestScore = s; best = c }
            }
            if (best != null) {
                val margin = when {
                    revising -> MARGIN_REVISE
                    strip(best) == plain -> MARGIN_DIACRITICS
                    prev == null && next == null -> MARGIN_ALONE
                    else -> MARGIN_CONTEXT
                }
                if (bestScore - score(m, p, known, n) > margin) return recase(typed, best)
            }
            val own = m.freq[known]
            if (revising || own >= RARE_FREQ || lw != plain || plain.length < 4) return null
            val costs = HashMap<String, Slip>()
            edits(m, plain, costs, false)
            if (plain.length >= FAR_MIN_LENGTH) far(m, plain, costs)
            val floor = own * RARE_RATIO
            val fix = best(m, costs.filter { it.value.cost <= RARE_MAX_COST && m.freq[it.value.id] >= floor }, p, n, MIN_FIX_FREQ)
            return (fix?.first ?: split(m, plain, p)?.first)?.let { recase(typed, it) }
        }
        // letters held down on purpose (nuuuu, hahaha) stay as typed
        if (stretched(plain)) return null
        // an unknown word: its diacritics, then one slip of the finger, two words typed as one, two slips
        val costs = HashMap<String, Slip>()
        keep(m, plain, 0.0, false, costs)
        if (plain.length >= 3) edits(m, plain, costs, plain.length < 4)
        if (lw != plain) {
            // typed with diacritics: only a longer word, only a likely slip, and the fix keeps its diacritics
            if (plain.length < MARKED_MIN_LENGTH) return null
            val marks = lw.count { it.code > 0x7f }
            val fix = best(m, costs.filter { it.value.cost in 0.01..MARKED_MAX_COST && it.key.count { c -> c.code > 0x7f } >= marks }, p, n, MIN_FIX_FREQ)
            return fix?.let { recase(typed, it.first) }
        }
        val one = best(m, costs, p, n, MIN_FIX_FREQ)
        val two = split(m, plain, p)
        if (one != null || two != null) {
            val pickTwo = two != null && (one == null || two.second > one.second)
            return recase(typed, if (pickTwo) two!!.first else one!!.first)
        }
        if (plain.length >= FAR_MIN_LENGTH) {
            far(m, plain, costs)
            best(m, costs, p, n, FAR_MIN_FREQ)?.let { return recase(typed, it.first) }
        }
        return null
    }

    private val laughter = Regex("^(?:(?:ha|he|hi|ho|ah|la|na|bla|mua|mwa)+h?|a+h+|o+h+|m+h*m+|z+)$")

    private fun stretched(w: String): Boolean {
        var run = 1
        for (i in 1 until w.length) { run = if (w[i] == w[i - 1]) run + 1 else 1; if (run >= 4) return true }
        return laughter.matches(w)
    }

    /** A word a slip away from what was typed: its id and the cost of the slip. */
    private class Slip(val id: Int, var cost: Double)

    private fun best(m: Model, costs: Map<String, Slip>, p: Int, n: Int, minFreq: Int): Pair<String, Double>? {
        var best: String? = null; var bestScore = Double.NEGATIVE_INFINITY
        for ((c, slip) in costs) {
            if (m.freq[slip.id] < minFreq) continue
            val s = score(m, p, slip.id, n) - slip.cost
            if (s > bestScore) { bestScore = s; best = c }
        }
        return best?.let { it to bestScore }
    }

    private fun keep(m: Model, plain: String, cost: Double, shortOnly: Boolean, out: HashMap<String, Slip>) {
        if (shortOnly && cost > SHORT_MAX_COST) return
        val k = m.formOf(plain)
        if (k >= 0) keep(m, k, cost, shortOnly, out)
    }

    private fun keep(m: Model, form: Int, cost: Double, shortOnly: Boolean, out: HashMap<String, Slip>) {
        for (x in m.plainStart[form] until m.plainStart[form + 1]) {
            val id = m.members[x]
            if (shortOnly && m.freq[id] < SHORT_TYPO_FREQ) continue
            val f = m.word(id)
            val old = out[f]
            if (old == null) out[f] = Slip(id, cost) else if (cost < old.cost) old.cost = cost
        }
    }

    /**
     * The words one slip away from [w] (letters without diacritics, so mancarw reaches mâncare as well as mancare), each with
     * the cost of its slip: a neighbouring key is a likelier mistake than a far one. Typos of three letters reach only the commonest words.
     */
    private fun edits(m: Model, w: String, out: HashMap<String, Slip>, shortOnly: Boolean) {
        val n = w.length
        for (i in 0 until n) {
            val doubled = (i > 0 && w[i - 1] == w[i]) || (i < n - 1 && w[i + 1] == w[i])
            keep(m, w.substring(0, i) + w.substring(i + 1), if (doubled) COST_EXTRA_DOUBLE else COST_EXTRA, shortOnly, out)
        }
        for (i in 0 until n - 1) if (w[i] != w[i + 1]) keep(m, w.substring(0, i) + w[i + 1] + w[i] + w.substring(i + 2), COST_SWAP, shortOnly, out)
        for (i in 0 until n) for (ch in ALPHABET) if (ch != w[i]) keep(m, w.substring(0, i) + ch + w.substring(i + 1), subCost(w[i], ch), shortOnly, out)
        for (i in 0..n) for (ch in ALPHABET) {
            val cost = when {
                ch == '\'' -> COST_APOSTROPHE
                (i > 0 && w[i - 1] == ch) || (i < n && w[i] == ch) -> COST_MISSING_DOUBLE
                else -> COST_MISSING
            }
            keep(m, w.substring(0, i) + ch + w.substring(i), cost, shortOnly, out)
        }
    }

    /** Two common words typed as one, with the space missed or a bottom-row key hit instead of it; scored like a one-word fix. */
    private fun split(m: Model, w: String, p: Int): Pair<String, Double>? {
        if (w.length < 4) return null
        var best: String? = null; var bestScore = Double.NEGATIVE_INFINITY
        fun consider(a: String, b: String, replaced: Boolean = false) {
            if (a == b) return
            // each half in the spelling the two are most often seen together in (in the, not în the)
            val ka = m.formOf(a); if (ka < 0) return
            val kb = m.formOf(b); if (kb < 0) return
            var wa = -1; var wb = -1; var pair = -1
            for (x in m.plainStart[ka] until m.plainStart[ka + 1]) for (y in m.plainStart[kb] until m.plainStart[kb + 1]) {
                val c = bigram(m, m.members[x], m.members[y])
                if (c > pair) { pair = c; wa = m.members[x]; wb = m.members[y] }
            }
            if (pair < 0) return
            val fa = m.freq[wa]; val fb = m.freq[wb]
            val letter = a.length < 2 || b.length < 2
            if (fa < SPLIT_MIN_FREQ || fb < SPLIT_MIN_FREQ) return
            if (letter && (if (a.length < 2) fa else fb) < SPLIT_LETTER_FREQ) return
            if (pair < (if (letter) SPLIT_LETTER_PAIR else SPLIT_MIN_PAIR)) return
            // the word before fits the two only as far as the two go together (de la ha is no commoner than la ha);
            // a letter taken for the space weighs the two by how often they come together, as one word is weighed (lanha is lângă)
            val ctx = ln(1.0 + minOf(bigram(m, p, wa), pair))
            val uni = if (replaced) UNI_WEIGHT * ln(1.0 + pair) else UNI_WEIGHT * ln(1.0 + minOf(fa, fb)) + SPLIT_PAIR_WEIGHT * ln(1.0 + pair)
            val s = ctx + uni - COST_SPLIT - (if (letter) SPLIT_LETTER_COST else 0.0)
            if (s > bestScore) { bestScore = s; best = m.word(wa) + " " + m.word(wb) }
        }
        for (i in 1..w.length - 1) consider(w.substring(0, i), w.substring(i))
        if (best == null) for (i in 2..w.length - 3) if (w[i] in "cvbnm") consider(w.substring(0, i), w.substring(i + 1), true)
        return best?.let { it to bestScore }
    }

    /**
     * The common words two slips away: every common word with the same first letter and nearly the same length is measured
     * against [w] (weighted edit distance, the costs of [edits]); the ones within reach are added to [out].
     */
    private fun far(m: Model, w: String, out: HashMap<String, Slip>) {
        val first = w[0]
        var lo = 0; var hi = m.common.size
        val c = CharArray(MAX_TEXT)
        while (lo < hi) { val mid = (lo + hi) ushr 1; m.read(m.forms[m.common[mid]], c); if (c[0] < first) lo = mid + 1 else hi = mid }
        val n = w.length
        var prev2 = DoubleArray(n + 4); var prev = DoubleArray(n + 4); var cur = DoubleArray(n + 4)
        for (at in lo until m.common.size) {
            val k = m.common[at]
            val len = m.read(m.forms[k], c)
            if (c[0] != first) break
            if (len >= n - 2 && len <= n + 2) {
                // rows run over the typed letters, columns over the candidate's
                for (j in 0..len) prev[j] = j * COST_MISSING
                var reach = true
                var i = 1
                while (i <= n && reach) {
                    cur[0] = i * COST_EXTRA
                    var rowMin = cur[0]
                    val t = w[i - 1]
                    for (j in 1..len) {
                        val d = c[j - 1]
                        var v = prev[j - 1] + (if (t == d) 0.0 else subCost(t, d))
                        val extra = prev[j] + (if (i > 1 && w[i - 2] == t) COST_EXTRA_DOUBLE else COST_EXTRA)
                        if (extra < v) v = extra
                        val missing = cur[j - 1] + (if (d == '\'') COST_APOSTROPHE else if (j > 1 && c[j - 2] == d) COST_MISSING_DOUBLE else COST_MISSING)
                        if (missing < v) v = missing
                        if (i > 1 && j > 1 && t == c[j - 2] && w[i - 2] == d && t != d) {
                            val swap = prev2[j - 2] + COST_SWAP
                            if (swap < v) v = swap
                        }
                        cur[j] = v
                        if (v < rowMin) rowMin = v
                    }
                    if (rowMin > FAR_MAX_COST) reach = false
                    val tmp = prev2; prev2 = prev; prev = cur; cur = tmp
                    i++
                }
                if (reach && prev[len] <= FAR_MAX_COST && prev[len] > 0.0) keep(m, k, prev[len], false, out)
            }
        }
    }

    @Volatile private var completed: Memo<List<String>>? = null

    /** The commonest families under each prefix met so far (the scan over thousands of words is done once per prefix and tables). */
    private val familiesOf = object : java.util.LinkedHashMap<String, IntArray>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>?) = size > 512
    }
    @Volatile private var familiesModel: Any? = null

    /** How likely each next letter is, per prefix met so far; worked out once per prefix and tables. */
    private val lettersOf = object : java.util.LinkedHashMap<String, FloatArray>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?) = size > 512
    }
    @Volatile private var lettersModel: Any? = null
    private val NONE = FloatArray(0)

    /**
     * The words [typed] is the start of, the likeliest after [prev] first, in the typed capitalization.
     * One pass over the words sharing the prefix (a binary search finds them), then the best few are weighed with the word before.
     */
    fun complete(prev: String?, typed: String, limit: Int): List<String> {
        val m = model ?: return emptyList()
        if (typed.length < 2 || (typed.length > 1 && typed.substring(1).any { it.isUpperCase() })) return emptyList()
        val lw = typed.lowercase()
        if (!lw.all { it.isLetter() || it == '\'' }) return emptyList()
        val key = (prev ?: "") + "\u0001" + typed + "\u0001" + limit
        completed?.let { if (it.key == key && it.model === m) return it.value }
        val pre = strip(lw)
        val top = synchronized(familiesOf) {
            if (familiesModel !== m) { familiesOf.clear(); familiesModel = m }
            familiesOf[pre]
        } ?: topFamilies(m, pre).also { t -> synchronized(familiesOf) { if (familiesModel === m) familiesOf[pre] = t } }
        val size = top.size
        val p = prev?.let { m.idOf(it.lowercase()) } ?: -1
        val scored = ArrayList<Pair<String, Double>>(size)
        for (t in 0 until size) {
            val fam = top[t]
            // the commonest spelling of the family that continues what was typed, diacritics included
            var id = -1
            for (x in m.plainStart[fam] until m.plainStart[fam + 1]) {
                if (lw == pre || m.word(m.members[x]).startsWith(lw)) { id = m.members[x]; break }
            }
            if (id < 0) continue
            val c = m.word(id)
            if (Fun.protectedWord(c) && !Fun.protectedWord(lw)) continue
            scored.add(c to (ln(1.0 + bigram(m, p, id)) + COMPLETE_UNI_WEIGHT * ln(1.0 + m.freq[id])))
        }
        scored.sortByDescending { it.second }
        val out = scored.take(limit).map { recase(typed, it.first) }
        completed = Memo(m, key, out)
        return out
    }

    /** The commonest families with this prefix, most common first: one pass over the words sharing it, found by a binary search. */
    private fun topFamilies(m: Model, pre: String): IntArray {
        val key = pre.toByteArray()
        val top = IntArray(POOL); var size = 0
        for (k in m.firstForm(key) until m.firstForm(key, past = true)) {
            val f = m.plainFreq[k]
            if (f >= MIN_FIX_FREQ && (size < POOL || f > m.plainFreq[top[size - 1]]) && m.length(m.forms[k]) > key.size) {
                var at = if (size < POOL) size++ else size - 1
                while (at > 0 && m.plainFreq[top[at - 1]] < f) { top[at] = top[at - 1]; at-- }
                top[at] = k
            }
        }
        return top.copyOf(size)
    }

    private const val POOL = 24
    /** The most bytes one text takes: its length is packed in one byte. */
    private const val MAX_TEXT = 255
    private const val COMPLETE_UNI_WEIGHT = 0.5

    fun recase(typed: String, word: String): String = when {
        word.startsWith("i'") -> "I" + word.substring(1)
        typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } -> word.uppercase()
        typed[0].isUpperCase() -> word.replaceFirstChar { it.uppercase() }
        else -> word
    }
}
