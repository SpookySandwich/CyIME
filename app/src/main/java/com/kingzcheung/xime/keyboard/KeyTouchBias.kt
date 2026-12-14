package com.kingzcheung.xime.keyboard

import kotlin.math.ln

/**
 * 下一个字母的概率（动态点击热区用，#344）。[words] 按常用程度排好，第一行最常用：英文是 assets/english.txt，
 * 全拼是 assets/glide_pinyin.txt 去掉音节间的空格。
 * 一个词的分量按排名递减（齐夫分布），已打的前缀后面接各个字母的分量加起来就是下一个字母的概率。
 * 只存排好序的词和分量的前缀和：一个前缀查 26 次二分，不建树，也不改联想用的 TrieAssociationEngine。
 */
class NextLetterModel(words: Sequence<String>) {
    private val sorted: Array<String>
    private val cumulative: DoubleArray

    init {
        val weights = LinkedHashMap<String, Double>()
        var rank = 0
        for (raw in words) {
            val word = raw.trim().lowercase()
            if (word.isEmpty() || word.any { it !in 'a'..'z' }) continue
            // 同一个词出现两次只认排名靠前的那次。
            if (word !in weights) weights[word] = 1.0 / (rank + RANK_OFFSET)
            rank++
        }
        sorted = weights.keys.sorted().toTypedArray()
        cumulative = DoubleArray(sorted.size + 1)
        sorted.forEachIndexed { i, word -> cumulative[i + 1] = cumulative[i] + weights.getValue(word) }
    }

    /**
     * 已打 [prefix] 之后接 a–z 各自的概率（合起来是 1）。前缀里有字母以外的字符、词表里没有以它起头的更长的词时
     * 给 null：这时不偏向任何键（人名、网址、生词照常按键位打）。
     */
    fun nextLetters(prefix: String): FloatArray? {
        val start = prefix.lowercase()
        if (start.any { it !in 'a'..'z' }) return null
        val out = FloatArray(26)
        var total = 0.0
        for (i in 0 until 26) {
            val head = start + ('a' + i)
            // 以 head 起头的词在排好序的表里连成一段：[head, head + '{')，'{' 紧跟在 'z' 后面。
            val mass = cumulative[lowerBound(head + '{')] - cumulative[lowerBound(head)]
            out[i] = mass.toFloat()
            total += mass
        }
        if (total <= 0.0) return null
        for (i in 0 until 26) out[i] = (out[i] / total).toFloat()
        return out
    }

    /**
     * 全拼用：[input] 是组字区里打了的整串（可能是好几个音节、带分隔符 '）。只看最后 [maxContext] 个字母，
     * 整串在编码表里接不上时去掉开头的字母再试（前面的音节、词已经打完，后面从新的一段开始），最短退到空串，
     * 那就是一段编码首字母的概率。
     */
    fun nextLettersBackingOff(input: String, maxContext: Int = MAX_CONTEXT): FloatArray? {
        val tail = input.lowercase().filter { it in 'a'..'z' }.takeLast(maxContext)
        for (start in 0..tail.length) nextLetters(tail.substring(start))?.let { return it }
        return null
    }

    private fun lowerBound(key: String): Int {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid] < key) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private companion object {
        /** 排名加上这个数再取倒数：最常用的几个词（the、of）不至于压过其余所有词。 */
        const val RANK_OFFSET = 10.0
        /** 全拼往回看的字母数：够一个长词组的编码，再长也不会更准。 */
        const val MAX_CONTEXT = 12
    }
}

/**
 * 动态点击热区（#344）：键帽不变，只挪看不见的边界。点在本键中间一块（[CORE]）时永远是本键；点在键边上时，
 * 在本键和手指偏向那一侧紧挨着的键里按「离哪个键中心近」乘「哪个字母更可能是下一个」挑一个（落点按二维正态分布，
 * 宽度 [SIGMA] 个键）。两个键的边界最多挪到本键中间那一块的边上，不会越过本键换成另一边的键，
 * 故意点准的键不会被换掉。
 */
object KeyTouchBias {
    /** 点在离键中心这么多（占键宽、键高的比例）以内永远是本键：边界最多往里挪键宽的 0.2。 */
    const val CORE = 0.3f
    /** 落点分布的标准差，以键宽、键高计。越小越相信落点，越大越相信概率（概率差 5 倍时边界挪约 0.2 键）。 */
    const val SIGMA = 0.35f
    /** 词表给 0 的字母（生词、拼写不在表里）也留一点概率，避免一个键完全点不出来。 */
    const val FLOOR = 0.1f
    /** 键中心距离（以两键平均宽高计）在这以内算紧挨着，含上下排错开的斜邻键；和 [encodeLetterNeighbors] 一样。 */
    private const val ADJACENT = 1.3f

    /**
     * 点在 [touched] 键上 ([x], [y]) 处（和 [keys] 同一坐标），下一个字母的概率是 [next]（a–z，见
     * [NextLetterModel.nextLetters]）时，这一下应该是哪个字母。a–z 没量齐、量出怪值时原样给 [touched]。
     */
    fun resolve(keys: Map<Char, LetterKeyRect>, touched: Char, x: Float, y: Float, next: FloatArray): Char {
        val key = keys[touched] ?: return touched
        if (('a'..'z').any { it !in keys } || next.size != 26 || key.width <= 0f || key.height <= 0f || !x.isFinite() || !y.isFinite())
            return touched
        val u = (x - key.x) / key.width - 0.5f
        val v = (y - key.y) / key.height - 0.5f
        if (u in -CORE..CORE && v in -CORE..CORE) return touched
        val sx = SIGMA * key.width
        val sy = SIGMA * key.height
        fun score(letter: Char, rect: LetterKeyRect): Float {
            val dx = (x - rect.x - rect.width / 2f) / sx
            val dy = (y - rect.y - rect.height / 2f) / sy
            val p = (1f - FLOOR) * next[letter - 'a'] + FLOOR / 26f
            return -0.5f * (dx * dx + dy * dy) + ln(p)
        }
        var best = touched
        var bestScore = score(touched, key)
        for ((letter, rect) in keys) {
            if (letter == touched || letter !in 'a'..'z' || rect.width <= 0f || rect.height <= 0f) continue
            val cx = (rect.x + rect.width / 2f - key.x - key.width / 2f) / ((rect.width + key.width) / 2f)
            val cy = (rect.y + rect.height / 2f - key.y - key.height / 2f) / ((rect.height + key.height) / 2f)
            if (cx * cx + cy * cy > ADJACENT * ADJACENT) continue
            // 只看手指偏过去的那一侧：点在 d 的左边，可能是 s，不会是 f。
            if (u * cx + v * cy <= 0f) continue
            val s = score(letter, rect)
            if (s > bestScore) {
                best = letter
                bestScore = s
            }
        }
        return best
    }
}
