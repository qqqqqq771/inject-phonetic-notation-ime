# KMP 拼音输入法

A full-pinyin input method for **Android** (26-key QWERTY or nine-key 九键) and **Windows**,
with Japanese (romaji, filtered by pitch-accent type) as a second language. Both platforms run
the same **Kotlin/Native** engine.

| Module | What it is |
|---|---|
| `engine` | Kotlin Multiplatform pinyin engine. It holds the syllable table, a trie lexicon and a lattice/Viterbi decoder. It also handles abbreviations (`zg` → 中国), half-typed syllables (`zhongg` → 中国), keypad digits (`64426` → 你好), partial selection and user learning. The Japanese side (`engine/…/japanese`) converts romaji to kana and kanji with a word lattice and filters by accent type. Targets: `mingwX64`, `androidNativeArm64`, `androidNativeX64`. |
| `engine-jni` | Kotlin/Native shared library `libpinyin.so`. It exposes the engine to the Android app over JNI (`@CName` exports). |
| `androidApp` | Android `InputMethodService`: a Canvas-drawn keyboard and candidate bar/grid that call `libpinyin.so`. |
| `ime-windows` | `KmpPinyinIme.dll`, a TSF text input processor (in-proc COM server) written in Kotlin/Native on top of `msctf.h` cinterop, and `KmpPinyinSettings.exe`, its settings app (GDI, same sources). |
| `dict/pinyin_dict.txt` | Dictionary of about 55k words/characters (`word freq syl1 syl2 …`, each syllable followed by its tones, e.g. `好 378543 hao34`), made by `tools/build_dict.sh`. |
| `dict/ja_dict.txt` | Japanese dictionary of about 132k entries (`reading surface freq accents [s\|f]`, e.g. `はし 橋 38019 2`), made by `tools/build_ja_dict.py`. |

## Build & test

```
gradlew :engine:mingwX64Test           # engine tests (decoder, ranking, learning, speed)
gradlew :ime-windows:mingwX64Test      # Windows text service driven through its COM vtables
gradlew :androidApp:assembleDebug      # APK with libpinyin.so for arm64-v8a and x86_64
gradlew :ime-windows:dist              # ime-windows/build/dist/KmpPinyin/
```

## Android

1. Install the APK: `adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk`.
2. Open the **KMP 拼音** app. Use button 1 to enable the keyboard in system settings, then button 2 to switch to it.

Keys:
- **Space** commits the first candidate. **Enter** commits the typed letters.
- **▾** opens all candidates. Picking a candidate that covers only part of the input keeps converting the rest.
- **123** switches to digits and common punctuation. **⇧** types one capital letter.

From top to bottom, the keyboard shows the pinyin being typed, the candidates, the tone row and the letter keys. While nothing is being typed, the candidate bar holds the toolbar (功能区):
- **⌨ 键盘** opens the keyboard picker: **26键** (full keyboard), **9键** (九宫格) or **日本語** (romaji, see below). The choice is remembered. Password, e-mail and URL fields always get the 26 keys.
- **⚙ 设置** opens the settings screen (also reachable from the system's input method settings). It currently has **注音即分词**, see below, and a link to the setup and help screen. Changes take effect in the next text field.

Nine-key (九键) keyboard:
- **2–9** type the letters on the key (`64426` → `ni'hao` → 你好), **1 分词** separates syllables (`94'26` → `xi'an` → 西安), **重输** drops the input.
- The column on the left lists what the first syllable can be spelled as: its reading in the best conversion first (highlighted), then the other syllables the keys spell, then the letters of its first key (`64426`: ni, mi, o, m, n). Tap one to settle it; the column moves on to the next syllable. While nothing is being typed, the column holds punctuation.
- Once **◀ ▶** have moved the tone row's syllable (注音位), the column lists that syllable's spellings instead, a settled one too, and follows every move. `326426` reads `fan'gan` (column: fan, dang, fang, dan …); tap fang → `fang'an` (column: an, ao, bo, a); ◀ → the tone row shows fang and the column fang, dang, dan, dao, fan …; tap dang → `dang'an` → 档案. A shorter spelling gives its last keys back to the next syllable (`fang'an`, ◀, fan → `fan'gan`). Typing, Backspace or picking a spelling or candidate hands the column back to the first unsettled syllable.
- Space, Enter (commits the letters read, `nihao`), the tone row, ◀ ▶ and **123** work as on the 26 keys.

Tone marks (注音) narrow the candidates. While you type, the tone row (◀ 阴平 1, 阳平 2, 上声 3, 去声 4, 轻声 5 ▶) shows one syllable of the input in its five tones (hāo háo hǎo hào hao). That syllable is underlined in the pinyin line. Tap a tone and only candidates read with that tone there remain: `hao` lists 好 号 浩 豪 …, and `hao` + 上声 leaves 好 郝, because 号 has no third tone. The pinyin line then shows the mark (`hǎo`). Tap the highlighted tone again to remove the mark. If no word has the tapped tone there, nothing changes.
- **Only the initial typed** (声母): the tone filters every syllable it can start. `sh` lists 是 说 上 声 时 …; `sh` + 去声 (shown `shˋ`) leaves 是 上 事 少 睡 市 …, because 声 is shēng and 时 is shí. The same goes for half-typed syllables (`zho` + 去声 → 众 重, not 钟) and for initials inside abbreviations (`zhg`: zh 阴平 + g 阳平 → 中国). Such a tone stays as you spell the syllable out (`shˋ` + `i` → `shì`), and Backspace takes it back (`shˋ`).
- **◀ ▶** pick the syllable to mark (`haoma`: ▶ to `ma`, 轻声 → `hǎo·ma` → 好吗 好嘛 …). A **double tap** jumps to the first (◀◀) or last (▶▶) syllable. New letters move the mark target back to the last syllable.
- When nothing is being typed, ◀ ▶ move the text cursor left/right, and a double tap jumps to the start / end of the line. Holding them repeats.
- Marks stay on their syllables while you keep typing. They disappear with the part of the input they belong to (Backspace, or picking a candidate for it).
- **注音即分词** (⚙ 设置, off by default): on the 26 keys, a tone given to the syllable being typed ends it, and the next letter starts a new syllable: `xi` + 阴平 + `an` → `xī'an` → 西安, not `xian`. Backspace takes the separator away with the letter after it. The nine keys are unaffected (the left column splits syllables there).

Japanese (日本語). Pick **日本語** in the keyboard picker. The first time, the Japanese dictionary loads in the background, in about a quarter of a second.
- Type romaji: `watashihagakuseidesu` → わたしはがくせいです → 私は学生です. **ー** (end of the second row) is the long vowel (`ra` ー `men` → らーめん). Double consonants give っ, and `n'` gives ん before a vowel. Space commits the first candidate and Enter the kana. The bottom row has 、 and 。, and **123** holds digits and Japanese punctuation (「」『』・…).
- **かな / カナ** (bottom row, next to 123) switches between hiragana and katakana. In katakana (カナ) the reading shows in katakana (`hashi` → ハシ), Enter commits it as katakana, and the katakana form comes before any hiragana spelling in the candidates. Space still converts (橋). Kana left unconverted in a phrase are katakana too (箸ガ). Switching while typing redraws the reading.
- Candidates show their pitch-accent types (アクセント型) as circled numbers: 橋②, 端⓪, 箸①.
- **Accent types narrow the candidates.** The tone row becomes two rows of digits, 0–4 and 5–9, with ◀ ▶ on the sides. While you type, each digit shows the type it would give, and digits that no word fits are dimmed. Tap **1** and only words of type ① remain (`hashi` → 箸, not 橋 ② or 端 ⓪). Digits add up to a number: tap 1, then 2, and the filter is ⑫ (after 1 only the digits that make an existing type stay lit: `chuukajinminkyouwakoku` 1 0 → 中華人民共和国 ⑩). If no word has a type, the digit is refused. The type typed so far shows after the kana (はし ①). It applies to the first word, so `hashiwotsukau` + 1 → 箸を使う. **⌫** removes the last digit before any kana, and picking a candidate clears the type.
- When nothing is being typed, the digits type themselves, and ◀ ▶ move the cursor.

## Windows

From `ime-windows/build/dist/KmpPinyin/`, run `install.ps1`. It asks for administrator rights. It then copies the files to `Program Files\KmpPinyin`, runs `regsvr32` and adds **KMP 拼音 设置** to the Start menu. Switch to the input method with **Win+Space**. If it isn't listed, add it under Settings › Time & language › Language & region › 中文(简体) › Keyboards.

Keys (the defaults; the ones marked ⚙ can be changed in the settings app, see 键位设置 below):

| Key | Action |
|---|---|
| a–z | type pinyin; `'` separates syllables |
| Space / 1–7 | commit the highlighted / numbered candidate |
| Enter | commit the letters as typed |
| Esc | cancel the input |
| Backspace | delete a letter, or undo a partial selection |
| ⚙ = / PgUp PgDn / ↑ ↓ | page through candidates (`=` next page) |
| ← → | move the highlight |
| `, . ; / \ [ ] ' "` etc. | Chinese punctuation: the first candidate is committed first (while typing, `` - [ ] ` 0 `` set tones instead, see below) |
| ⚙ Shift (tap) | switch between 中 (or 日) and 英 |
| ⚙ Ctrl (tap) | when nothing is being typed: switch between 中 and 日 (Japanese, see below) |
| ⚙ Ctrl / Alt (tap) | while typing: move the point (注音位): a pinyin syllable, or a Japanese mora (see below) |
| ⚙ Ctrl + Caps Lock / Alt + Caps Lock | Japanese in hiragana (平假名, flash あ) / katakana (片假名, flash ア), from 中 or 英 too (see below) |

Tone marks (注音) narrow the candidates of the pinyin being typed. `hao` lists 好 号 浩 豪 …; press `]` (上声) and only 好 郝 remain, because 号 has no third tone. The tone keys always work while you type, with no mode to turn on. They mark the syllable at the point (注音位), which the popup underlines. The point is the last syllable unless you move it, and it goes back there whenever the input changes.

| ⚙ Key (while typing) | Action |
|---|---|
| `-` or `_` | 阴平 ā |
| `[` or `{` | 阳平 á |
| `]` or `}` | 上声 ǎ |
| `` ` `` or `~` | 去声 à |
| `0` or `)` | 轻声 a |
| Ctrl (tap) | move the point one syllable **left**; double tap: the **first** syllable |
| Alt (tap) | move the point one syllable **right**; double tap: the **last** syllable |

Pressing the tone a syllable already has removes it again. If no word has that tone there, nothing changes. A double tap is two taps within the system double-click time, and the point stops at either end. Marked syllables show their tone in the pinyin (`ni'hǎo·ma`; `·` is the neutral tone). An initial on its own can be marked too: `sh` + `` ` `` (shown `shˋ`) leaves 是 上 事 …, not 声 (shēng) or 时 (shí). This also works for half-typed syllables (`zho`) and initials inside abbreviations (`zhg`). The tone stays as you spell the syllable out (`shˋ` + `i` → `shì`). With **注音即分词** turned on (settings, 拼音键位 › 选项), a tone instead ends the syllable being typed: `xi` `-` `an` → `xī'an` → 西安, not `xian`. A Ctrl or Alt tap only counts on its own: shortcuts like Ctrl+C or Alt+F are left alone. When nothing is being typed, these keys and Alt taps go to the application as usual: Alt opens menus, and `[` `]` `` ` `` type 【 】 ·. A Ctrl tap then switches to Japanese. A modifier pressed together with a mouse click or wheel turn (Shift+click, Ctrl+wheel) is not a tap.

### Japanese (日)

Tap **Ctrl** while nothing is being typed: a flash says **日**, and the same input method now types Japanese. Another Ctrl tap (again with nothing being typed) goes back to **中**. Shift still switches to **英** and back to the language you were in. The first switch loads `ja_dict.txt`, which takes under a second.

| Key (日) | Action |
|---|---|
| a–z | romaji → kana (`kaite` → かいて → 書いて); `-` is ー; `'` ends an n (`kon'i` → こんい) |
| 0–9, numpad 0–9 | while typing: the accent type (アクセント型) of the first word, see below; otherwise the digit |
| ⚙ `` ` `` or `~` (高音键) | while typing: the mora at the point is the last high one, so its position is the accent type (は of はし: ①, し: ②); otherwise ｀ / ～ |
| ⚙ Ctrl / Alt (tap) | while typing: move the point one mora left / right; double tap: the first / last mora (as in pinyin) |
| Space / Enter | commit the highlighted candidate / the kana |
| ← → ↑ ↓ PgUp PgDn, ⚙ `=` | move the highlight, page (candidates are not numbered: digits are accent types) |
| Backspace | the accent type first (the last digit, or a type from the high-pitch key), then the last kana |
| `, . / [ ] \` … | 、 。 ・ 「 」 ￥ …; Shift: ＜ ＞ ？ 『 』 ｜ ！ … |

**Katakana (片假名).** **Alt + Caps Lock** types Japanese in katakana and **Ctrl + Caps Lock** in hiragana, as in Microsoft IME. Either works from any mode: from 中 or 英 it switches to 日 (pinyin being typed is committed as typed). In katakana the reading shows in katakana (`hashi` → ハシ), Enter commits it as katakana, and the katakana form comes before any hiragana spelling in the candidates. Space still converts (橋). Switching while typing redraws the reading. The combination does not turn Caps Lock on or off, and Alt + Caps Lock does not open the application's menu. The kana stays chosen when you switch to 中 and back.

Each candidate shows its accent types (橋②, 端⓪, 箸①). Type a digit and only words of that type remain: `hashi` + `1` → 箸 はし 覇者 …, while `2` gives 橋 and `0` gives 端. A second digit makes a two-digit type: `1` then `2` asks for ⑫. A digit that no word fits is refused, and the type stays as it was. The type you typed shows after the kana in the popup (はし ①). It applies to the first word of a phrase (`hashiwotsukau` + `1` → 箸を使う) and is cleared once a candidate is picked.

The high-pitch key (高音键, `` ` `` or `~`) gives the type by position instead of by number. It marks the mora at the point, which the popup underlines (きょ, う, っ, ん and ー are one mora each). That mora is where the pitch falls (アクセント核), so its position is the type. The point is the last mora typed, so pressing the key as you type works: `ha` `` ` `` `shi` → 箸 ①, and `hashi` `` ` `` → 橋 ②. Ctrl and Alt taps move the point as they do in pinyin, so `hashi`, Ctrl, `` ` `` also gives ①. Pressing the key again on the same mora removes the type. If no word has that type, nothing changes. Words of type ⓪ (端) have no fall, so type `0` for them.

### 键位设置 (settings)

Open **KMP 拼音 设置** from the Start menu. The keys are grouped by keyboard:
- **拼音键位**: 注音键 (the five tones), 翻页, the 注音位 taps (左移 / 右移), and 选项: **注音即分词** (开 / 关).
- **日语键位**: 高音键 and 翻页, the 注音位 taps, and 假名: the modifier that goes with Caps Lock for 平假名 and 片假名. Then the fixed keys (0–9 accent types, `-` ー, `'`).
- **切换键**: 中 / 英切换 and 中 / 日切换, shared by both keyboards.
- Key boxes: click one, then press the new key. Backspace or Delete leaves the action without a key; Esc cancels. Allowed keys are the punctuation-row keys (`-` `=` `[` `]` `\` `;` `,` `.` `/` `` ` ``) and `0`; on 日语键位 not `-` or `0`, which are ー and an accent digit there. Letters, 1–9, Space, Enter, `'` and the like already have a job while you type, so the app refuses them.
- Taps and the Caps Lock combinations: choose Shift, Ctrl, Alt or 无.
- Within a group, a key does one thing. If you give a key to another action of the group, the action that had it takes your action's old key in exchange, and the status line says so. Each card on 拼音键位 and 日语键位 belongs to that keyboard's groups, and 切换键 is a group of its own. So one key can serve each keyboard (`` ` `` is 去声 in pinyin and the high-pitch key in Japanese). A tap can also serve a keyboard and a switch: by default Ctrl moves the point while something is being typed and switches 中/日 otherwise. **恢复默认** brings back the defaults of every page.

Changes are saved at once to `%APPDATA%\KmpPinyin\keys.ini`. Running input methods re-read it within a second, so there is no restart. **关于** shows where the files are.

Learned words are saved in `%APPDATA%\KmpPinyin\user_dict.txt` (Japanese: `user_dict_ja.txt`; on Android both are in the app's files). A log is written to `%TEMP%\KmpPinyinIme.log`. To remove the input method, run `uninstall.ps1`.

## Dictionary

`dict/pinyin_dict.txt` comes from the AOSP PinyinIME raw dictionary (`rawdict_utf16_65105_freq.txt`), © The Android Open Source Project, licensed under the Apache License 2.0.

`tools/add_tones.py` adds the tones (called by `build_dict.sh`). They come from mozillazg's [pinyin-data](https://github.com/mozillazg/pinyin-data) (per character: the 通用规范汉字字典 and 现代汉语词典 readings, with the merged Unihan data as fallback) and [phrase-pinyin-data](https://github.com/mozillazg/phrase-pinyin-data) (per word). Both are © mozillazg and MIT licensed. In a token, digits list the tones the word allows there (`hao34` = hǎo or hào; 5 = neutral). A token without digits matches any tone.

`dict/ja_dict.txt` is built by `tools/build_ja_dict.py` from:
- [JMdict](https://www.edrdg.org/jmdict/j_jmdict.html) (words, readings, parts of speech, priority tags). It is the property of the [Electronic Dictionary Research and Development Group](https://www.edrdg.org/) and is used in conformance with the Group's [licence](https://www.edrdg.org/edrdg/licence.html) (CC BY-SA 4.0).
- [Kanjium](https://github.com/mifunetoshiro/kanjium) by Uros O. (pitch-accent types, and word counts from novels and Wikipedia), CC BY-SA 4.0.
- [wordfreq](https://github.com/rspeer/wordfreq) by Robyn Speer (word frequencies), CC BY-SA 4.0.

Because of these sources, `dict/ja_dict.txt` is itself under CC BY-SA 4.0. The script also marks inflected stems (`s`: 書い, 食べ) and function words (`f`: particles, auxiliaries). The converter uses these marks to prefer 書い|て over 買い手.
