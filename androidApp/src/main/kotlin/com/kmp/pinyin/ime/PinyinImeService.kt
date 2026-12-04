package com.kmp.pinyin.ime

import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The Android input method: a 26-key or nine-key (九键) pinyin keyboard, or a Japanese romaji
 * keyboard, whose conversion runs in the Kotlin/Native engine (libpinyin.so). All engine calls
 * happen on the main thread; the dictionaries are loaded (Japanese: the first time it is
 * picked) and user data is saved on a background thread.
 */
class PinyinImeService : InputMethodService() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var io: ExecutorService
    private lateinit var prefs: SharedPreferences

    private var engine: PinyinEngine? = null
    private var japaneseEngine: JapaneseEngine? = null
    private var japaneseLoading = false

    /** Input typed before the engine finished loading; replayed once it is ready. */
    private val pendingInput = StringBuilder()

    private lateinit var theme: ImeTheme
    private var toneBar: ToneBarView? = null
    private var compositionView: TextView? = null
    private var candidateRow: View? = null
    private var strip: CandidateView? = null
    private var expandButton: TextView? = null
    private var toolbar: View? = null
    private var keyboardButton: TextView? = null
    private var keyboard: KeyboardView? = null
    private var nineKeys: NineKeyView? = null
    private var grid: CandidateView? = null
    private var chooser: KeyboardChooserView? = null

    /** The user's keyboard: 26-key or nine-key (九键) pinyin, or Japanese. */
    private var keyboardKind = KeyboardKind.QWERTY
    private val japanese: Boolean get() = keyboardKind == KeyboardKind.JAPANESE

    /** The engine of the keyboard in use (null while it loads). */
    private val active: Conversion? get() = if (japanese) japaneseEngine else engine
    private var symbols = false
    private var shifted = false
    private var gridOpen = false
    private var chooserOpen = false

    /** Password-like fields: letters are typed as-is, no conversion. */
    private var directInput = false

    private var commitsSinceSave = 0

    /** The syllable the tone row marks (index into the engine's syllables); -1 = the last one. */
    private var toneIndex = -1

    /**
     * The tone row's syllable was moved to with ◀ ▶: the nine-key column then offers its
     * spellings ([spellingIndex]), else those of the first syllable still to settle.
     */
    private var pointMoved = false

    /** The syllable the nine-key column's spellings are for, or -1: the first one still to settle. */
    private var spellingIndex = -1

    /** Japanese is typed in katakana (カナ) rather than hiragana (かな). */
    private var katakana = false

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences(SettingsActivity.PREFS, MODE_PRIVATE)
        keyboardKind = when {
            prefs.getBoolean(PREF_JAPANESE, false) -> KeyboardKind.JAPANESE
            prefs.getBoolean(PREF_NINE_KEY, false) -> KeyboardKind.NINE
            else -> KeyboardKind.QWERTY
        }
        io = Executors.newSingleThreadExecutor()
        io.execute {
            try {
                val loaded = PinyinEngine.load(applicationContext)
                main.post { onEngineReady(loaded) }
            } catch (t: Throwable) {
                Log.e(TAG, "engine load failed", t)
            }
        }
        if (japanese) loadJapanese()
    }

    private fun onEngineReady(loaded: PinyinEngine) {
        engine = loaded
        applySettings()
        if (!japanese) replayPendingInput(loaded)
    }

    /** Puts the settings (SettingsActivity) in force. */
    private fun applySettings() {
        engine?.toneSeparates = prefs.getBoolean(SettingsActivity.PREF_TONE_SEPARATES, false)
    }

    /** Loads the Japanese dictionary in the background, once. */
    private fun loadJapanese() {
        if (japaneseEngine != null || japaneseLoading) return
        japaneseLoading = true
        io.execute {
            try {
                val loaded = JapaneseEngine.load(applicationContext)
                main.post {
                    japaneseLoading = false
                    japaneseEngine = loaded
                    loaded.katakana = katakana
                    if (japanese) replayPendingInput(loaded)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Japanese engine load failed", t)
                main.post {
                    japaneseLoading = false
                    if (japanese) {
                        commitRaw()
                        chooseKeyboard(KeyboardKind.QWERTY)
                    }
                }
            }
        }
    }

    private fun replayPendingInput(e: Conversion) {
        if (pendingInput.isNotEmpty()) {
            pendingInput.forEach { e.type(it) }
            pendingInput.clear()
        }
        refresh()
    }

    override fun onDestroy() {
        saveUserData(force = true)
        engine?.close()
        engine = null
        japaneseEngine?.close()
        japaneseEngine = null
        io.shutdown()
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onCreateInputView(): View {
        theme = ImeTheme(this)
        val context = this

        val tones = ToneBarView(context, theme).apply {
            onTone = ToneBarView.OnTone { applyTone(it) }
            onDigit = ToneBarView.OnDigit { applyAccentDigit(it) }
            onMove = ToneBarView.OnMove { step, toEnd -> moveCursor(step, toEnd) }
            japanese = this@PinyinImeService.japanese
        }
        val composition = TextView(context).apply {
            textSize = 14f
            setTextColor(theme.secondaryText)
            setPadding(theme.dp(12f).toInt(), 0, theme.dp(12f).toInt(), 0)
            gravity = Gravity.CENTER_VERTICAL
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.START
        }
        val candidateStrip = CandidateView(context, theme, horizontal = true).apply {
            onSelect = CandidateView.OnSelect { selectCandidate(it) }
        }
        val expand = TextView(context).apply {
            text = "▾"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(theme.secondaryText)
            setOnClickListener { setGridOpen(!gridOpen) }
            visibility = View.INVISIBLE
        }
        val stripRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(candidateStrip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(expand, LinearLayout.LayoutParams(theme.dp(48f).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))
        }

        // The toolbar (功能区) takes the candidates' place while nothing is being typed.
        val keyboardItem = TextView(context).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(theme.text)
            setPadding(theme.dp(14f).toInt(), 0, theme.dp(14f).toInt(), 0)
            background = GradientDrawable().apply {
                cornerRadius = theme.dp(16f)
                setColor(theme.functionalKey)
            }
            setOnClickListener { setChooserOpen(!chooserOpen) }
        }
        val settingsItem = TextView(context).apply {
            text = "⚙  设置"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(theme.text)
            setPadding(theme.dp(14f).toInt(), 0, theme.dp(14f).toInt(), 0)
            background = GradientDrawable().apply {
                cornerRadius = theme.dp(16f)
                setColor(theme.functionalKey)
            }
            setOnClickListener { openSettings() }
        }
        val tools = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = theme.dp(6f).toInt()
            setPadding(pad * 2, pad, pad * 2, pad)
            addView(keyboardItem, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(
                settingsItem,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    marginStart = pad * 2
                },
            )
        }
        val stripArea = FrameLayout(context).apply {
            addView(stripRow)
            addView(tools)
        }

        val keys = KeyboardView(context, theme).apply {
            listener = KeyboardView.Listener { onKey(it) }
        }
        val pad = NineKeyView(context, theme).apply {
            listener = KeyboardView.Listener { onKey(it) }
            onItem = NineKeyView.OnItem { onNineKeyItem(it) }
            visibility = View.INVISIBLE
        }
        val candidateGrid = CandidateView(context, theme, horizontal = false).apply {
            onSelect = CandidateView.OnSelect { selectCandidate(it) }
            visibility = View.GONE
            setBackgroundColor(theme.background)
        }
        val picker = KeyboardChooserView(context, theme).apply {
            onChoose = KeyboardChooserView.OnChoose { chooseKeyboard(it) }
            visibility = View.GONE
        }
        val body = KeyboardFrame(context, keys, listOf(pad, candidateGrid, picker))

        toneBar = tones
        compositionView = composition
        candidateRow = stripRow
        strip = candidateStrip
        expandButton = expand
        toolbar = tools
        keyboardButton = keyboardItem
        keyboard = keys
        nineKeys = pad
        grid = candidateGrid
        chooser = picker
        keyboardItem.text = keyboardButtonLabel()

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.background)
            // Pinyin and candidates on top, then the tone row right above the keys.
            addView(composition, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(22f).toInt()))
            addView(stripArea, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(44f).toInt()))
            addView(tones, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, toneBarHeight()))
            addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        resetComposition()
        val inputClass = attribute.inputType and InputType.TYPE_MASK_CLASS
        val variation = attribute.inputType and InputType.TYPE_MASK_VARIATION
        symbols = inputClass == InputType.TYPE_CLASS_NUMBER || inputClass == InputType.TYPE_CLASS_PHONE ||
            inputClass == InputType.TYPE_CLASS_DATETIME
        directInput = inputClass == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_URI ||
                variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
            )
        shifted = false
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val enter = enterLabelFor(info)
        keyboard?.apply {
            rows = currentRows()
            shifted = this@PinyinImeService.shifted
            enterLabel = enter
        }
        nineKeys?.enterLabel = enter
        keyboard?.kanaLabel = kanaLabel()
        updateSpaceLabel()
        applySettings()
        chooserOpen = false
        setGridOpen(false)
        refresh()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        resetComposition()
        setChooserOpen(false)
        setGridOpen(false)
        saveUserData(force = true)
    }

    // ---- Key handling -----------------------------------------------------------------

    private val isComposing: Boolean
        get() = active?.isComposing ?: pendingInput.isNotEmpty()

    private fun onKey(key: Key) {
        when (key.type) {
            KeyType.CHAR -> onCharKey(key.text)
            KeyType.KEYPAD -> {
                val c = key.text.single()
                // 分词 only separates syllables of something being typed.
                if (c != '\'' || isComposing) typeLetter(c)
            }
            KeyType.CLEAR -> if (isComposing) resetComposition()
            KeyType.SHIFT -> {
                shifted = !shifted
                keyboard?.shifted = shifted
            }
            KeyType.BACKSPACE -> onBackspace()
            KeyType.SPACE -> if (isComposing) commitFirstCandidate() else commit(" ")
            KeyType.ENTER -> if (isComposing) commitRaw() else performEnter()
            KeyType.TO_SYMBOLS -> switchLayout(toSymbols = true)
            KeyType.TO_LETTERS -> switchLayout(toSymbols = false)
            KeyType.KANA -> toggleKatakana()
        }
    }

    /** かな / カナ: Japanese in hiragana or katakana; what is being typed is shown in the new kana. */
    private fun toggleKatakana() {
        katakana = !katakana
        japaneseEngine?.katakana = katakana
        keyboard?.kanaLabel = kanaLabel()
        refresh()
    }

    private fun kanaLabel() = if (katakana) "カナ" else "かな"

    /** The settings (⚙ 设置 in the toolbar). */
    private fun openSettings() {
        setChooserOpen(false)
        startActivity(
            android.content.Intent(this, SettingsActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }

    private fun onCharKey(text: String) {
        val c = text.singleOrNull()
        when {
            c != null && c in 'a'..'z' && (shifted || directInput) -> {
                if (isComposing) commitFirstCandidate()
                commit(if (shifted) c.uppercase() else c.toString())
                if (shifted) {
                    shifted = false
                    keyboard?.shifted = false
                }
            }
            c != null && c in 'a'..'z' -> typeLetter(c)
            c == '\'' && isComposing -> typeLetter(c)
            c == 'ー' && japanese && !directInput -> typeLetter('-') // the long vowel mark, part of the reading
            else -> {
                // Digits / punctuation: finish the composition first, then type the symbol.
                if (isComposing) commitFirstCandidate()
                commit(text)
            }
        }
    }

    /** Feeds the engine a letter, a keypad digit (九键), a separator or ー (Japanese). */
    private fun typeLetter(c: Char) {
        toneIndex = -1
        pointMoved = false
        val e = active
        if (e == null) {
            pendingInput.append(c)
        } else {
            e.type(c)
        }
        refresh()
    }

    /** A tap on the nine-key column: settle a spelling, or type a punctuation mark. */
    private fun onNineKeyItem(index: Int) {
        val pad = nineKeys ?: return
        val item = pad.items.getOrNull(index) ?: return
        if (pad.itemsAreSpellings) {
            val e = engine ?: return
            if (spellingIndex >= 0) e.chooseSpellingAt(spellingIndex, item) else e.chooseSpelling(item)
            toneIndex = -1
            pointMoved = false
            refresh()
        } else {
            onCharKey(item)
        }
    }

    private fun onBackspace() {
        val e = active
        when {
            e != null && e.isComposing -> {
                e.backspace()
                toneIndex = -1
                pointMoved = false
                refresh()
            }
            e == null && pendingInput.isNotEmpty() -> {
                pendingInput.setLength(pendingInput.length - 1)
                refresh()
            }
            else -> {
                val ic = currentInputConnection ?: return
                val selected = ic.getSelectedText(0)
                if (selected.isNullOrEmpty()) {
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                } else {
                    ic.commitText("", 1)
                }
            }
        }
    }

    private fun selectCandidate(index: Int) {
        val e = active ?: return
        toneIndex = -1
        pointMoved = false
        val committed = e.select(index)
        if (committed != null) {
            commit(committed)
            onCommitted()
        }
        if (gridOpen && !e.isComposing) setGridOpen(false)
        refresh()
    }

    private fun commitFirstCandidate() {
        val e = active
        if (e == null) {
            commit(pendingInput.toString())
            pendingInput.clear()
        } else {
            e.commitFirst()?.let {
                commit(it)
                onCommitted()
            }
        }
        setGridOpen(false)
        refresh()
    }

    private fun commitRaw() {
        val e = active
        if (e == null) {
            commit(pendingInput.toString())
            pendingInput.clear()
        } else {
            commit(e.commitRaw())
        }
        setGridOpen(false)
        refresh()
    }

    private fun performEnter() {
        val info = currentInputEditorInfo
        val ic = currentInputConnection ?: return
        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
        val multiLine = info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        if (!noEnterAction && !multiLine && action != EditorInfo.IME_ACTION_NONE &&
            action != EditorInfo.IME_ACTION_UNSPECIFIED
        ) {
            ic.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    private fun commit(text: String) {
        if (text.isEmpty()) return
        currentInputConnection?.commitText(text, 1)
    }

    private fun onCommitted() {
        if (++commitsSinceSave >= SAVE_EVERY_COMMITS) saveUserData(force = false)
    }

    private fun resetComposition() {
        toneIndex = -1
        pointMoved = false
        engine?.reset()
        japaneseEngine?.reset()
        pendingInput.clear()
        refresh()
    }

    // ---- Keyboard area ------------------------------------------------------------------

    private fun switchLayout(toSymbols: Boolean) {
        symbols = toSymbols
        keyboard?.rows = currentRows()
        updateKeyboardArea()
    }

    private fun currentRows(): List<KeyRow> = when {
        japanese && symbols -> KeyboardLayouts.japaneseSymbols
        japanese -> KeyboardLayouts.japaneseLetters
        symbols -> KeyboardLayouts.symbols
        else -> KeyboardLayouts.letters
    }

    private fun updateSpaceLabel() {
        val space = when {
            directInput -> "English"
            japanese -> "KMP 日本語"
            else -> "KMP 拼音"
        }
        keyboard?.spaceLabel = space
        nineKeys?.spaceLabel = space
    }

    /** The tone row: one row of five tones, or (Japanese) two rows of accent digits. */
    private fun toneBarHeight(): Int = theme.dp(if (japanese) 84f else 44f).toInt()

    /**
     * Shows the keys in use (the 26 keys or symbols, or the nine-key pad; password fields
     * always get the 26 keys) unless the candidate grid or the keyboard picker covers them.
     */
    private fun updateKeyboardArea() {
        val covered = gridOpen || chooserOpen
        val nine = keyboardKind == KeyboardKind.NINE && !symbols && !directInput
        keyboard?.visibility = if (!covered && !nine) View.VISIBLE else View.INVISIBLE
        nineKeys?.visibility = if (!covered && nine) View.VISIBLE else View.INVISIBLE
        grid?.visibility = if (gridOpen) View.VISIBLE else View.GONE
        chooser?.visibility = if (chooserOpen) View.VISIBLE else View.GONE
    }

    private fun setGridOpen(open: Boolean) {
        val e = active
        val canOpen = open && e != null && e.candidateCount > 0
        gridOpen = canOpen
        expandButton?.text = if (canOpen) "▴" else "▾"
        if (canOpen) e.candidatePage(0, GRID_CANDIDATES).let { (texts, notes) -> grid?.setItems(texts, notes) }
        updateKeyboardArea()
    }

    /** Opens or closes the keyboard picker (only while nothing is being typed). */
    private fun setChooserOpen(open: Boolean) {
        chooserOpen = open && !isComposing
        chooser?.current = keyboardKind
        keyboardButton?.setTextColor(if (chooserOpen) theme.accent else theme.text)
        updateKeyboardArea()
    }

    private fun chooseKeyboard(kind: KeyboardKind) {
        val wasJapanese = japanese
        keyboardKind = kind
        prefs.edit()
            .putBoolean(PREF_NINE_KEY, kind == KeyboardKind.NINE)
            .putBoolean(PREF_JAPANESE, kind == KeyboardKind.JAPANESE)
            .apply()
        if (japanese) loadJapanese()
        symbols = false
        keyboard?.rows = currentRows()
        updateSpaceLabel()
        keyboardButton?.text = keyboardButtonLabel()
        if (japanese != wasJapanese) {
            toneBar?.let { bar ->
                bar.japanese = japanese
                bar.layoutParams = bar.layoutParams.apply { height = toneBarHeight() }
            }
        }
        setChooserOpen(false)
        refresh()
    }

    private fun keyboardButtonLabel() = "⌨  键盘 · " + when (keyboardKind) {
        KeyboardKind.QWERTY -> "26键"
        KeyboardKind.NINE -> "九键"
        KeyboardKind.JAPANESE -> "日本語"
    }

    /** Pushes the engine state (composition + candidates) to the views. */
    private fun refresh() {
        val e = active
        val composing = isComposing
        val (candidates, notes) = if (e != null && composing) {
            e.candidatePage(0, STRIP_CANDIDATES)
        } else {
            emptyList<String>() to emptyList()
        }
        strip?.setItems(candidates, notes)
        expandButton?.visibility = if (candidates.isNotEmpty()) View.VISIBLE else View.INVISIBLE
        candidateRow?.visibility = if (composing) View.VISIBLE else View.INVISIBLE
        toolbar?.visibility = if (composing) View.GONE else View.VISIBLE
        if (composing && chooserOpen) setChooserOpen(false)
        if (gridOpen) {
            if (candidates.isEmpty()) {
                setGridOpen(false)
            } else {
                e!!.candidatePage(0, GRID_CANDIDATES).let { (texts, n) -> grid?.setItems(texts, n) }
            }
        }
        refreshNineKeys()
        if (japanese) refreshAccentBar() else refreshToneBar()
    }

    /**
     * The nine-key column: the spellings of the digits typed, or punctuation. They are those of
     * the first syllable still to settle, or once ◀ ▶ moved the tone row, of the syllable it
     * marks (a settled one too: fang → fang, dang, fan, …).
     */
    private fun refreshNineKeys() {
        val pad = nineKeys ?: return
        val e = engine
        var spellings = emptyList<String>()
        spellingIndex = -1
        if (!japanese && e != null && e.isComposing) {
            if (pointMoved && toneIndex >= 0) {
                spellings = e.spellingsAt(toneIndex)
                if (spellings.isNotEmpty()) spellingIndex = toneIndex
            }
            if (spellings.isEmpty()) spellings = e.spellings()
        }
        pad.itemsAreSpellings = spellings.isNotEmpty()
        pad.items = spellings.ifEmpty { NINE_KEY_PUNCTUATION }
    }

    // ---- Tone marks (注音) -------------------------------------------------------------

    /**
     * Shows the composition with the syllable the tone row marks underlined, and points the
     * tone row at it. Nothing to mark (no pinyin being typed): the row is idle.
     */
    private fun refreshToneBar() {
        val e = engine
        val syllables = if (e != null && e.isComposing && !directInput) e.syllables() else emptyList()
        val target = syllables.getOrNull(toneIndex) ?: syllables.lastOrNull()
        toneBar?.target = target
        val composition = e?.composition ?: pendingInput.toString()
        compositionView?.text = if (target == null || target.end > composition.length) {
            composition
        } else {
            SpannableString(composition).apply {
                setSpan(ForegroundColorSpan(theme.accent), target.start, target.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(UnderlineSpan(), target.start, target.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    /**
     * Marks the syllable in the tone row with [tone] (1–5), which narrows the candidates to
     * words read with that tone there; tapping its current tone again clears the mark.
     */
    private fun applyTone(tone: Int) {
        val e = engine ?: return
        val target = toneBar?.target ?: return
        if (!e.isComposing) return
        // False: no word has that tone there, so the input is left as it was.
        if (!e.setTone(target.index, tone)) return
        toneIndex = target.index
        refresh()
    }

    // ---- Accent types (Japanese: アクセント型) ------------------------------------------

    /**
     * Japanese: the composition with the accent type typed so far after it (はし ⑫), and the
     * digit rows: what each digit would give, the ones no word fits dimmed.
     */
    private fun refreshAccentBar() {
        val j = japaneseEngine
        val composing = j != null && j.isComposing
        val accent = if (composing) j.accent else ""
        toneBar?.setAccentState(composing, accent, if (composing) j.accentMask else 0)
        val composition = j?.composition ?: pendingInput.toString()
        compositionView?.text = if (accent.isEmpty()) {
            composition
        } else {
            val hint = AccentMarks.circled(accent.toInt())
            SpannableString("$composition  $hint").apply {
                setSpan(ForegroundColorSpan(theme.accent), composition.length + 2, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    /**
     * Japanese: a digit of the accent row. While typing it narrows the candidates of the first
     * word to that accent type (1, then 2: ⑫); otherwise it types the digit.
     */
    private fun applyAccentDigit(digit: Int) {
        val j = japaneseEngine
        when {
            j != null && j.isComposing -> if (j.typeAccent(digit)) refresh()
            !isComposing -> commit(digit.toString())
        }
    }

    /**
     * ◀ ▶: the previous/next syllable to mark while typing, else the text cursor; a double
     * tap ([toEnd]) goes to the first/last syllable, or the start/end of the line.
     */
    private fun moveCursor(step: Int, toEnd: Boolean) {
        val e = engine
        if (!japanese && e != null && e.isComposing) {
            val syllables = e.syllables()
            if (syllables.isEmpty()) return
            val current = if (toneIndex in syllables.indices) toneIndex else syllables.lastIndex
            toneIndex = when {
                toEnd && step < 0 -> 0
                toEnd -> syllables.lastIndex
                else -> (current + step).coerceIn(0, syllables.lastIndex)
            }
            pointMoved = true
            refreshNineKeys()
            refreshToneBar()
            return
        }
        if (isComposing) return // letters typed before the engine loaded
        sendDownUpKeyEvents(
            when {
                toEnd && step < 0 -> KeyEvent.KEYCODE_MOVE_HOME
                toEnd -> KeyEvent.KEYCODE_MOVE_END
                step < 0 -> KeyEvent.KEYCODE_DPAD_LEFT
                else -> KeyEvent.KEYCODE_DPAD_RIGHT
            },
        )
    }

    private fun saveUserData(force: Boolean) {
        if (!force && commitsSinceSave < SAVE_EVERY_COMMITS) return
        commitsSinceSave = 0
        for (e in listOfNotNull<Conversion>(engine, japaneseEngine)) {
            val data = e.exportUserData() ?: continue
            if (!io.isShutdown) io.execute { e.writeUserData(data) } else e.writeUserData(data)
        }
    }

    private fun enterLabelFor(info: EditorInfo): String {
        if (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return "换行"
        if (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0) return "换行"
        return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> "前往"
            EditorInfo.IME_ACTION_SEARCH -> "搜索"
            EditorInfo.IME_ACTION_SEND -> "发送"
            EditorInfo.IME_ACTION_NEXT -> "下一项"
            EditorInfo.IME_ACTION_DONE -> "完成"
            EditorInfo.IME_ACTION_PREVIOUS -> "上一项"
            else -> "换行"
        }
    }

    /**
     * Holds the 26-key keyboard and, stacked on top of it, the nine-key pad, the expanded
     * candidate grid and the keyboard picker. The frame is always exactly as tall as the
     * keyboard, so switching between them never resizes the IME.
     */
    private class KeyboardFrame(
        context: android.content.Context,
        private val keyboard: View,
        private val overlays: List<View>,
    ) : FrameLayout(context) {
        init {
            addView(keyboard)
            overlays.forEach { addView(it) }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            keyboard.measure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val height = keyboard.measuredHeight
            val exact = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
            for (v in overlays) v.measure(widthMeasureSpec, exact)
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), height)
        }
    }

    private companion object {
        const val TAG = "KmpPinyin"
        const val STRIP_CANDIDATES = 60
        const val GRID_CANDIDATES = 300
        const val SAVE_EVERY_COMMITS = 20
        const val PREF_NINE_KEY = "nine_key"
        const val PREF_JAPANESE = "japanese"

        /** The nine-key column while nothing is being typed. */
        val NINE_KEY_PUNCTUATION = listOf("，", "。", "？", "！", "、", "：", "；", "…", "～", "“", "”", "（", "）", "@")
    }
}
