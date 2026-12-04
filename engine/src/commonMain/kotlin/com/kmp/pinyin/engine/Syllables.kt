package com.kmp.pinyin.engine

/**
 * The table of valid (toneless) pinyin syllables.
 *
 * Syllables are sorted alphabetically and identified by their index, so every set of
 * syllables sharing a spelling prefix ("zh" -> zha..zhuo, "xia" -> xia..xiao) is a
 * contiguous id range. The lattice relies on that to express abbreviations and
 * half-typed syllables as a single [IntRange].
 *
 * `ü` is spelled `v` (lv, nv); `lve`/`nve` are accepted as aliases of `lue`/`nue`.
 *
 * Keypad (九键) input types digits 2–9 instead of letters, each standing for any letter on
 * its key (2 abc, 3 def, … 9 wxyz): "426" spells hao, gao, gan, …. The `matching*` functions
 * accept such typed text, letters and digits mixed.
 */
object Syllables {
    private const val TABLE =
        "a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu " +
            "ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou " +
            "chu chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo da dai dan dang " +
            "dao de dei deng di dia dian diao die ding diu dong dou du duan dui dun duo e ei en er " +
            "fa fan fang fei fen feng fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua " +
            "guai guan guang gui gun guo ha hai han hang hao he hei hen heng hong hou hu hua huai " +
            "huan huang hui hun huo ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun " +
            "ka kai kan kang kao ke ken keng kong kou ku kua kuai kuan kuang kui kun kuo la lai lan " +
            "lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lue " +
            "lun luo lv ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu " +
            "na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu " +
            "nuan nue nuo nv o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou " +
            "pu qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren " +
            "reng ri rong rou ru ruan rui run ruo sa sai san sang sao se sen seng sha shai shan " +
            "shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si " +
            "song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian tiao tie ting " +
            "tong tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao " +
            "xie xin xing xiong xiu xu xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu " +
            "yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei " +
            "zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu " +
            "zuan zui zun zuo"

    /** All syllables, sorted; a syllable's id is its index here. */
    val all: List<String> = TABLE.split(' ').sorted()

    val count: Int get() = all.size

    /** Longest syllable spelling ("chuang", "shuang", "zhuang"). */
    const val MAX_LENGTH = 6

    private val aliases = mapOf("lve" to "lue", "nve" to "nue")

    private val ids: Map<String, Int> = HashMap<String, Int>(all.size * 2).apply {
        all.forEachIndexed { i, s -> put(s, i) }
        aliases.forEach { (alias, real) -> put(alias, getValue(real)) }
    }

    /** Initials usable as one-letter (or zh/ch/sh) abbreviations of a whole syllable. */
    private val initials = setOf(
        "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "j", "q", "x",
        "zh", "ch", "sh", "r", "z", "c", "s", "y", "w",
    )

    /** The keypad digit of each letter a–z. */
    private const val KEYPAD = "22233344455566677778889999"

    /** Whether [c] is a keypad digit (2–9), standing for any letter on its key. */
    fun isKeyDigit(c: Char): Boolean = c in '2'..'9'

    /** The letters on keypad key [digit]: "abc" for '2'. */
    fun keyLetters(digit: Char): String = ('a'..'z').filter { KEYPAD[it - 'a'] == digit }.joinToString("")

    private fun typedAs(typed: Char, letter: Char): Boolean =
        typed == letter || (isKeyDigit(typed) && letter in 'a'..'z' && KEYPAD[letter - 'a'] == typed)

    /** Whether [typed] spells [spelling] in full, or (not [exact]) its start. */
    private fun spells(typed: String, spelling: String, exact: Boolean): Boolean {
        if (spelling.length < typed.length || (exact && spelling.length != typed.length)) return false
        for (k in typed.indices) if (!typedAs(typed[k], spelling[k])) return false
        return true
    }

    private val spellingsAndAliases: List<Pair<String, Int>> =
        all.mapIndexed { i, s -> s to i } + aliases.map { (alias, real) -> alias to all.indexOf(real) }

    private fun keypadMatches(typed: String, exact: Boolean): IntArray =
        spellingsAndAliases.filter { spells(typed, it.first, exact) }.map { it.second }.distinct().sorted().toIntArray()

    /** Ids of the syllables [typed] spells exactly (keypad digits allowed), ascending. */
    fun matching(typed: String): IntArray {
        if (typed.any(::isKeyDigit)) return keypadMatches(typed, exact = true)
        val id = idOf(typed)
        return if (id >= 0) intArrayOf(id) else IntArray(0)
    }

    /** Ids of the syllables that start as [typed] (keypad digits allowed), exact ones included, ascending. */
    fun matchingStart(typed: String): IntArray {
        if (typed.any(::isKeyDigit)) return keypadMatches(typed, exact = false)
        return prefixRange(typed)?.toList()?.toIntArray() ?: IntArray(0)
    }

    /** Whether some syllable starts as [typed] (keypad digits allowed). */
    fun canStart(typed: String): Boolean =
        if (typed.any(::isKeyDigit)) spellingsAndAliases.any { spells(typed, it.first, exact = false) } else prefixRange(typed) != null

    /** The initials (b, zh, …) that [typed] spells (keypad digits allowed). */
    fun initialsSpelledBy(typed: String): List<String> = initials.filter { spells(typed, it, exact = true) }.sorted()

    /** Id of an exact syllable spelling (aliases included), or -1. */
    fun idOf(spelling: String): Int = ids[spelling] ?: -1

    fun spelling(id: Int): String = all[id]

    fun isInitial(text: String): Boolean = text in initials

    /**
     * Ids of all syllables starting with [prefix] (including [prefix] itself when it is a
     * syllable), or null when no syllable starts with it.
     */
    fun prefixRange(prefix: String): IntRange? {
        val lo = lowerBound(prefix)
        var hi = lo
        while (hi < all.size && all[hi].startsWith(prefix)) hi++
        return if (hi > lo) lo until hi else null
    }

    private fun lowerBound(key: String): Int {
        var lo = 0
        var hi = all.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (all[mid] < key) lo = mid + 1 else hi = mid
        }
        return lo
    }
}
