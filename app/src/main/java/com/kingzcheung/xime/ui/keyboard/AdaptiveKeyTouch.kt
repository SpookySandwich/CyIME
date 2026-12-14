package com.kingzcheung.xime.ui.keyboard

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.kingzcheung.xime.keyboard.KeyTouchBias
import com.kingzcheung.xime.keyboard.NextLetterModel
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.InputProfile
import com.kingzcheung.xime.settings.KeysConfigHelper
import com.kingzcheung.xime.settings.LayoutFeature
import com.kingzcheung.xime.settings.LayoutFeatures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 动态点击热区（#344，默认关）：键帽看起来不变，点在两个键中间时偏向更可能是下一个字母的键。
 * 在字母键点按结算那一刻算（[detectExclusiveKeyGestures] 的 retargetLetterTap），不改键的大小、位置，也不让键重组。
 * 开关关着、不是英文或全拼 26 键时 [LocalAdaptiveKeyTouch] 是 null，键上不多挂任何东西。
 */
internal class AdaptiveKeyTouch(
    private val geometry: LetterGeometry,
    /** 这一刻下一个字母的概率；给 null 时这一下不偏向任何键（词表没读好、前缀接不上、中文按着 Shift）。 */
    private val next: () -> FloatArray?,
    private val press: (Char) -> Unit,
    /** 边界最多往键里挪多少（键宽的比例），设置里调。 */
    private val reach: () -> Float = { KeyTouchBias.DEFAULT_REACH },
    /** 刚打完一个词的字母，下一下多半是空格（英文）。 */
    private val afterWord: () -> Boolean = { false },
    private val pressSpace: () -> Unit = {},
    /** 已打的正好是一个完整的词的概率（英文）；不知道时给 0，不往空格换。 */
    private val wordEnds: () -> Float = { 0f },
) {
    /** 点在 [letter] 键上 ([x], [y])（和 [LetterGeometry] 同一坐标）。换成了旁边的键时打那个键并返回 true。 */
    fun tapInstead(letter: Char, x: Float, y: Float): Boolean {
        val probabilities = next() ?: return false
        val keys = geometry.snapshot()
        // 最下一排点偏到空格那边、已打的正好是一个完整的词时算空格（英文，用户 12-14：to have 打成 tobhave）。
        val space = geometry.space
        if (space != null && KeyTouchBias.spaceBelow(keys, letter, x, y, space, wordEnds(), probabilities, reach())) {
            pressSpace()
            return true
        }
        val target = KeyTouchBias.resolve(keys, letter, x, y, probabilities, reach())
        if (target == letter) return false
        press(target)
        return true
    }

    /**
     * 点在空格旁边的句号、逗号键上，横向位置 [u]（-0.5 左边缘到 0.5 右边缘），空格在 [spaceSide] 那边。
     * 刚打完一个词、又点在靠空格的一条上时打空格并返回 true（用户 12-14：typed on 打成 typed.on）。
     */
    fun spaceInstead(u: Float, spaceSide: Int): Boolean {
        if (!afterWord() || !KeyTouchBias.spaceInstead(u, spaceSide, reach())) return false
        pressSpace()
        return true
    }
}

/** 这个键是空格旁边的标点键时，空格在它哪边：1 右、-1 左；别的键是 0。见 [AdaptiveKeyTouch.spaceInstead]。 */
internal val LocalSpaceBeside = staticCompositionLocalOf { 0 }

internal val LocalAdaptiveKeyTouch = staticCompositionLocalOf<AdaptiveKeyTouch?> { null }

/** 用哪份词表算下一个字母。 */
internal enum class AdaptiveTouchLanguage { ENGLISH, PINYIN }

/**
 * 这块键盘该不该开动态热区、按哪种语言算。英文：英文模式（中文、日文等键盘切到英文，或英文键盘），
 * 西、德、法等别的字母语言没有词表，不开。全拼：中文全拼，哪些布局能开看 [LayoutFeature.ADAPTIVE_KEY_TOUCH]
 * （26 个字母各占一个键的才开，14 键、九键、合并键不开）。
 */
internal fun adaptiveTouchLanguage(enabled: Boolean, isAsciiMode: Boolean, profile: InputProfile, mergedKeys: Boolean): AdaptiveTouchLanguage? = when {
    !enabled || mergedKeys -> null
    isAsciiMode -> AdaptiveTouchLanguage.ENGLISH.takeIf {
        profile.language == InputLanguage.ENGLISH || !profile.language.typesLettersDirectly
    }
    profile.language == InputLanguage.CHINESE &&
        LayoutFeatures.supports(LayoutFeature.ADAPTIVE_KEY_TOUCH, profile) -> AdaptiveTouchLanguage.PINYIN
    else -> null
}

/** 词表第一次用到时在后台读一次，之后所有键盘共用；读不到就不偏向任何键。 */
internal object NextLetterModels {
    private const val TAG = "NextLetterModels"
    private val mutex = Mutex()
    private val models = HashMap<AdaptiveTouchLanguage, NextLetterModel?>()

    fun cached(language: AdaptiveTouchLanguage): NextLetterModel? = synchronized(models) { models[language] }

    suspend fun load(context: Context, language: AdaptiveTouchLanguage): NextLetterModel? = cached(language) ?: mutex.withLock {
        cached(language) ?: withContext(Dispatchers.IO) {
            val (file, clean) = when (language) {
                AdaptiveTouchLanguage.ENGLISH -> "english.txt" to { line: String -> line }
                // 一行一个编码，音节用空格隔开（xiao liang）：去掉空格就是打出来的字母串。
                AdaptiveTouchLanguage.PINYIN -> "glide_pinyin.txt" to { line: String -> line.replace(" ", "") }
            }
            try {
                context.assets.open(file).bufferedReader().useLines { lines -> NextLetterModel(lines.map(clean)) }
            } catch (e: java.io.IOException) {
                Log.w(TAG, "Cannot read $file", e)
                null
            }
        }.also { model -> synchronized(models) { models[language] = model } }
    }
}

/**
 * [language] 不是 null 时给这块键盘一个 [AdaptiveKeyTouch]，否则 null。[typed] 是光标前正在打的那一段：
 * 英文是正在打的单词，全拼是组字区里的编码。换成旁边的键时照点按那个键一样送出，和 [KeyboardRowWithConfig] 里的
 * 点按同一个取值（按这一刻的 Shift 状态大小写）；中文按着 Shift 时不换键（大写字母不进拼音）。
 */
@Composable
internal fun rememberAdaptiveKeyTouch(
    language: AdaptiveTouchLanguage?,
    geometry: LetterGeometry,
    typed: (() -> String)?,
    isShifted: Boolean,
    reach: Float,
    onKeyPress: (String) -> Unit,
): AdaptiveKeyTouch? {
    if (language == null || typed == null) return null
    val context = LocalContext.current
    val model by produceState(NextLetterModels.cached(language), language) { value = NextLetterModels.load(context, language) }
    val shifted by rememberUpdatedState(isShifted)
    val keyPress by rememberUpdatedState(onKeyPress)
    val text by rememberUpdatedState(typed)
    val reachNow by rememberUpdatedState(reach)
    return remember(geometry, language) {
        val ascii = language == AdaptiveTouchLanguage.ENGLISH
        AdaptiveKeyTouch(geometry, next = {
            val m = model
            when {
                m == null -> null
                ascii -> m.nextLetters(text())
                shifted -> null
                else -> m.nextLettersBackingOff(text())
            }
        }, press = { letter ->
            val key = letter.toString()
            keyPress(com.kingzcheung.xime.rime.MergedLetterInput.tapValue(
                key, KeysConfigHelper.getKeyCommitValue(key, isAsciiMode = ascii), false, shifted))
        }, reach = { reachNow },
            // 只管英文：全拼组字时句号、空格都会上屏，判错代价不一样，先不动。
            afterWord = { ascii && text().lastOrNull()?.isLetter() == true },
            pressSpace = { keyPress("space") },
            wordEnds = { val m = model; if (ascii && m != null) m.wordEnds(text()) else 0f })
    }
}
