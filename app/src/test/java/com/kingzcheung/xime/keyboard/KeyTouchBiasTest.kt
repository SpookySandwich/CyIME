package com.kingzcheung.xime.keyboard

import org.junit.Assert.*
import org.junit.Test

class KeyTouchBiasTest {
    /** 40×60 的键，三排错开半个键、一个半键，和手机上的 26 键一样。 */
    private fun keyboard(): Map<Char, LetterKeyRect> = listOf("qwertyuiop" to 0f, "asdfghjkl" to 20f, "zxcvbnm" to 60f)
        .flatMapIndexed { row, (text, offset) ->
            text.mapIndexed { col, key -> key to LetterKeyRect(offset + col * 40f, row * 60f, 40f, 60f) }
        }.toMap()

    private fun only(letter: Char, share: Float = 1f) = FloatArray(26) { (1f - share) / 25f }.also { it[letter - 'a'] = share }
    private val even = FloatArray(26) { 1f / 26f }

    // r 键是 x 120..160、y 0..60，中心 (140, 30)。
    @Test fun centreOfAKeyIsAlwaysThatKey() {
        assertEquals('r', KeyTouchBias.resolve(keyboard(), 'r', 140f, 30f, only('e')))
        assertEquals('r', KeyTouchBias.resolve(keyboard(), 'r', 130f, 22f, only('e')))
    }

    @Test fun edgeTapGoesToTheLikelyNeighbourOnThatSide() {
        assertEquals('e', KeyTouchBias.resolve(keyboard(), 'r', 122f, 30f, only('e')))
    }

    @Test fun sameTapStaysWhenNothingIsMoreLikely() {
        assertEquals('r', KeyTouchBias.resolve(keyboard(), 'r', 122f, 30f, even))
    }

    @Test fun neverJumpsOverTheTouchedKeyToTheOtherSide() {
        // 点在 r 的右边，e 再可能也不换成 e（e 在左边）。
        assertEquals('r', KeyTouchBias.resolve(keyboard(), 'r', 158f, 30f, only('e')))
    }

    @Test fun smallDifferencesDoNotMoveTheEdge() {
        val p = even.copyOf().also { it['e' - 'a'] = 0.12f; it['r' - 'a'] = 0.10f }
        assertEquals('r', KeyTouchBias.resolve(keyboard(), 'r', 126f, 30f, p))
    }

    @Test fun rowAboveAndBelowCountAsNeighbours() {
        // d 是 x 100..140、y 60..120。点在它上边缘偏左，下一个多半是 e。
        assertEquals('e', KeyTouchBias.resolve(keyboard(), 'd', 112f, 62f, only('e')))
    }

    @Test fun missingKeysOrBadInputKeepTheTouchedKey() {
        val keys = keyboard() - 'm'
        assertEquals('r', KeyTouchBias.resolve(keys, 'r', 122f, 30f, only('e')))
        assertEquals('r', KeyTouchBias.resolve(keyboard(), 'r', Float.NaN, 30f, only('e')))
        assertEquals('r', KeyTouchBias.resolve(keyboard(), 'r', 122f, 30f, FloatArray(3)))
    }

    @Test fun extraKeysLikeSemicolonDoNotTurnTheFeatureOff() {
        val keys = keyboard() + (';' to LetterKeyRect(380f, 60f, 40f, 60f))
        assertEquals('e', KeyTouchBias.resolve(keys, 'r', 122f, 30f, only('e')))
    }

    @Test fun nextLetterFollowsTheWordList() {
        val model = NextLetterModel(sequenceOf("the", "then", "they", "this", "tree"))
        val afterTh = model.nextLetters("th")!!
        assertEquals(1f, afterTh.sum(), 1e-4f)
        assertTrue(afterTh['e' - 'a'] > afterTh['i' - 'a'])
        assertEquals(0f, afterTh['r' - 'a'], 0f)
        assertTrue(model.nextLetters("T")!!['h' - 'a'] > model.nextLetters("t")!!['r' - 'a'])
    }

    @Test fun unknownOrNonLetterPrefixesGiveNothing() {
        val model = NextLetterModel(sequenceOf("the", "don't", "café"))
        assertNull(model.nextLetters("qz"))
        assertNull(model.nextLetters("don'"))
        assertNull(model.nextLetters("the"))
        assertNotNull(model.nextLetters(""))
    }

    @Test fun earlierRankWeighsMoreAndRepeatsAreIgnored() {
        val model = NextLetterModel(sequenceOf("ab", "ac", "ab"))
        val next = model.nextLetters("a")!!
        assertTrue(next['b' - 'a'] > next['c' - 'a'])
    }

    @Test fun pinyinBacksOffToTheLastSyllable() {
        val model = NextLetterModel(sequenceOf("ni hao", "shi", "shi jie", "zhong guo", "nian").map { it.replace(" ", "") })
        // 整串 nihaosh 接不上，退到 sh：下一个是 i。
        assertEquals(1f, model.nextLettersBackingOff("nihaosh")!!['i' - 'a'], 1e-4f)
        // 分隔符不算字母。
        assertEquals(1f, model.nextLettersBackingOff("ni'h")!!['a' - 'a'], 1e-4f)
        // 空串就是一段编码的首字母。
        assertTrue(model.nextLettersBackingOff("")!!['s' - 'a'] > 0f)
        // 整串能接上时用整串：ni 后面是 h 或 a。
        val afterNi = model.nextLettersBackingOff("ni")!!
        assertEquals(0f, afterNi['i' - 'a'], 0f)
    }
}
