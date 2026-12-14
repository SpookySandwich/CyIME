package com.kingzcheung.xime.keyboard

import kotlin.math.ln
import kotlin.math.sign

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

    /** 已打的 [prefix] 本身就是词表里一个完整的词的概率（在以它起头的所有词里占多少）；接不上时给 0。 */
    fun wordEnds(prefix: String): Float {
        val start = prefix.lowercase()
        if (start.isEmpty() || start.any { it !in 'a'..'z' }) return 0f
        val from = lowerBound(start)
        val total = cumulative[lowerBound(start + '{')] - cumulative[from]
        if (total <= 0.0 || from >= sorted.size || sorted[from] != start) return 0f
        return ((cumulative[from + 1] - cumulative[from]) / total).toFloat()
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
 * 动态点击热区（#344）：键帽不变，只挪看不见的边界。两个挨着的键之间的边界按「哪个字母更可能是下一个」往不太可能的
 * 那个键里挪：可能的键变大，吃掉邻键靠近它那一条，最多 reach 个键宽（上下排按键高算，设置里可调，默认
 * [DEFAULT_REACH]）。挪多少按一维正态分布（宽度 [SIGMA] 个键）：两个键一样可能时边界不动，可能性差得越多挪得越远。
 * 每个邻键只和本键单独比（不拿离哪个键中心近来比，错开的上下排才不会把点在本键里的换走），挑最该换的那个。
 */
object KeyTouchBias {
    /** 边界往本键里最多挪多少（占键宽、键高）：设置「热区能扩大多少」的范围和默认。 */
    const val MIN_REACH = 0.1f
    const val MAX_REACH = 0.4f
    const val DEFAULT_REACH = 0.25f
    /** 落点分布的标准差，以键宽、键高计。越小越相信落点，越大越相信概率（概率差 5 倍时边界挪约 0.2 键）。 */
    const val SIGMA = 0.35f
    /** 词表给 0 的字母（生词、拼写不在表里）也留一点概率，避免一个键完全点不出来。 */
    const val FLOOR = 0.1f
    /** 打完一个词的字母之后，下一下是空格的大约概率（其余是句号、逗号）：只用来判空格和旁边标点键之间的边界。 */
    const val SPACE_AFTER_WORD = 0.85f

    /**
     * 点在 [touched] 键上 ([x], [y]) 处（和 [keys] 同一坐标），下一个字母的概率是 [next]（a–z，见
     * [NextLetterModel.nextLetters]）时，这一下应该是哪个字母。a–z 没量齐、量出怪值时原样给 [touched]。
     */
    fun resolve(keys: Map<Char, LetterKeyRect>, touched: Char, x: Float, y: Float, next: FloatArray,
        reach: Float = DEFAULT_REACH): Char {
        val key = keys[touched] ?: return touched
        if (('a'..'z').any { it !in keys } || next.size != 26 || key.width <= 0f || key.height <= 0f || !x.isFinite() || !y.isFinite())
            return touched
        fun p(letter: Char) = (1f - FLOOR) * next[letter - 'a'] + FLOOR / 26f
        var best = touched
        var bestMargin = 0f
        for ((letter, rect) in keys) {
            if (letter == touched || letter !in 'a'..'z' || rect.width <= 0f || rect.height <= 0f) continue
            // 落点到邻键键框的距离：左右挨着的看横向，上下挨着的看纵向；斜对角（两个方向都隔着）不算。
            val gapX = maxOf(rect.x - x, 0f, x - rect.x - rect.width) / key.width
            val gapY = maxOf(rect.y - y, 0f, y - rect.y - rect.height) / key.height
            val gap = when {
                gapX > 0f && gapY > 0f -> continue
                gapX > 0f -> gapX
                gapY > 0f -> gapY
                else -> continue
            }
            val m = margin(0.5f - gap, p(touched), p(letter), reach)
            if (m > bestMargin) {
                best = letter
                bestMargin = m
            }
        }
        return best
    }

    /**
     * 本键（中心在 0）和挨着的一个键（中心在 1，两键边界原本在 0.5）之间，点在 [t] 处时邻键比本键多出的分数；
     * 正数就该换成邻键。离边界超过 [reach] 的一律不换。
     */
    private fun margin(t: Float, pSelf: Float, pOther: Float, reach: Float): Float {
        if (!t.isFinite() || t < 0.5f - reach.coerceIn(0f, 0.5f) || pSelf <= 0f || pOther <= 0f) return 0f
        return (2f * t - 1f) / (2f * SIGMA * SIGMA) + ln(pOther / pSelf)
    }

    /**
     * 字母键以外的一处：空格旁边的句号、逗号键。[u] 是点在这个键上的横向位置（-0.5 左边缘到 0.5 右边缘），
     * 空格在 [spaceSide] 那边（1 右、-1 左）。刚打完一个词的字母时，点在靠空格那一条上的算空格，
     * 下一下是空格的概率按 [SPACE_AFTER_WORD]。
     */
    fun spaceInstead(u: Float, spaceSide: Int, reach: Float = DEFAULT_REACH): Boolean =
        spaceSide != 0 && margin(u * sign(spaceSide.toFloat()), 1f - SPACE_AFTER_WORD, SPACE_AFTER_WORD, reach) > 0f

    /**
     * 最下一排字母键和它下面的空格：点在 [touched] 键 ([x], [y]) 处、[space] 是空格键框时，这一下该不该算空格。
     * [wordEnds] 是已打的前缀本身就是一个完整的词的概率（见 [NextLetterModel.wordEnds]），[next] 是接着打各字母的概率
     * （用户 12-14：to have 打成 tobhave）。
     */
    fun spaceBelow(keys: Map<Char, LetterKeyRect>, touched: Char, x: Float, y: Float, space: LetterKeyRect,
        wordEnds: Float, next: FloatArray, reach: Float = DEFAULT_REACH): Boolean {
        val key = keys[touched] ?: return false
        if (key.height <= 0f || next.size != 26 || !x.isFinite() || !y.isFinite() || !wordEnds.isFinite()) return false
        // 空格得在这个键正下方：键框横向盖住落点，上边缘离这一排下边缘不到半个键高。
        val below = space.y - (key.y + key.height)
        if (x < space.x || x > space.x + space.width || below < -key.height / 2f || below > key.height / 2f) return false
        val end = wordEnds.coerceIn(0f, 1f)
        val pSelf = (1f - FLOOR) * (1f - end) * next[touched - 'a'] + FLOOR / 27f
        val pSpace = (1f - FLOOR) * end + FLOOR / 27f
        return margin((y - key.y) / key.height - 0.5f, pSelf, pSpace, reach) > 0f
    }
}
