#!/usr/bin/env python3
"""Adds tone sets to dict/pinyin_dict.txt (used to filter candidates by tone, 注音筛选).

Each syllable token gets the tones (1-5, 5 = neutral) the word can be read with there:
    好 1033 hao34          (hǎo / hào)
    爱好 120 ai4 hao4
    我们 900 wo3 men5      (neutral syllables also accept the character's own tones: men25)
A token without digits means "unknown": every tone matches.

Sources, all MIT licensed (by mozillazg, derived from Unihan and other public data):
    per character: https://github.com/mozillazg/pinyin-data        kTGHZ2013.txt (通用规范汉字字典),
                   kXHC1983.txt (现代汉语词典), and pinyin.txt (all sources merged)
    per word:      https://github.com/mozillazg/phrase-pinyin-data  large_pinyin.txt
Words found in the phrase data get its tones; others (and single characters) get every
tone their characters have for that syllable. Character readings come from the two modern
standard dictionaries, so rare and archaic ones (尼 nǐ, 呢 nī) do not defeat the filter;
the merged data only fills in characters, or syllables of them, those two lack.

Usage: tools/add_tones.py [dict]   (rewrites the file in place; safe to run again)
"""
import os
import sys
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CHAR_DATA = "https://raw.githubusercontent.com/mozillazg/pinyin-data/master/"
STANDARD_FILES = ["kTGHZ2013.txt", "kXHC1983.txt"]
MERGED_FILE = "pinyin.txt"
PHRASE_URL = "https://raw.githubusercontent.com/mozillazg/phrase-pinyin-data/master/large_pinyin.txt"

TONED = {}
for base, forms in {"a": "āáǎà", "o": "ōóǒò", "e": "ēéěè", "i": "īíǐì", "u": "ūúǔù", "ü": "ǖǘǚǜ"}.items():
    for tone, ch in enumerate(forms, 1):
        TONED[ch] = (base, tone)


def split_tone(reading):
    """'hǎo' -> ('hao', 3); 'lüè' -> ('lue', 4); 'de' -> ('de', 5). None if not plain pinyin."""
    tone = 5
    out = []
    for ch in reading.strip().lower():
        if ch in TONED:
            base, tone = TONED[ch]
            out.append(base)
        elif "a" <= ch <= "z" or ch == "ü":
            out.append(ch)
        else:
            return None  # combining marks (m̀, ê̄) and the like
    s = "".join(out).replace("ü", "v")
    s = {"lve": "lue", "nve": "nue"}.get(s, s)
    return s, tone


def fetch(url):
    with urllib.request.urlopen(url, timeout=120) as r:
        return r.read().decode("utf-8")


def read_chars(names):
    tones = {}  # (char, syllable) -> set of tones
    for name in names:
        for line in fetch(CHAR_DATA + name).splitlines():
            if not line.startswith("U+"):
                continue
            code, rest = line.split(":", 1)
            ch = chr(int(code[2:], 16))
            for reading in rest.split("#", 1)[0].split(","):
                st = split_tone(reading)
                if st:
                    tones.setdefault((ch, st[0]), set()).add(st[1])
    return tones


def load_chars():
    """Standard-dictionary readings, completed by the merged data where they have none."""
    tones = read_chars(STANDARD_FILES)
    for key, merged in read_chars([MERGED_FILE]).items():
        tones.setdefault(key, merged)
    return tones


def load_phrases():
    phrases = {}  # word -> list of readings, each a list of (syllable, tone)
    for line in fetch(PHRASE_URL).splitlines():
        if not line or line.startswith("#") or ":" not in line:
            continue
        word, rest = line.split(":", 1)
        readings = [split_tone(r) for r in rest.split("#", 1)[0].split()]
        if all(readings) and len(readings) == len(word):
            phrases.setdefault(word, []).append(readings)
    return phrases


def strip_digits(token):
    return token.rstrip("0123456789")


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "dict", "pinyin_dict.txt")
    chars = load_chars()
    phrases = load_phrases()
    lines = open(path, encoding="utf-8").read().splitlines()
    out = []
    known = 0
    for line in lines:
        parts = line.split(" ")
        if len(parts) < 3:
            out.append(line)
            continue
        word, freq = parts[0], parts[1]
        syls = [strip_digits(t) for t in parts[2:]]
        masks = [set() for _ in syls]
        if len(word) == len(syls):
            for i, (ch, syl) in enumerate(zip(word, syls)):
                masks[i] = set(chars.get((ch, syl), ()))
            if len(word) > 1:
                matching = [r for r in phrases.get(word, []) if [s for s, _ in r] == syls]
                if matching:
                    exact = [set() for _ in syls]
                    for r in matching:
                        for i, (_, t) in enumerate(r):
                            exact[i].add(t)
                    for i in range(len(syls)):
                        # A neutral syllable may also be marked with its character's own tone.
                        if 5 in exact[i]:
                            exact[i] |= masks[i]
                        masks[i] = exact[i]
        tokens = [s + "".join(str(t) for t in sorted(m)) for s, m in zip(syls, masks)]
        known += all(masks)
        out.append(" ".join([word, freq] + tokens))
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(out) + "\n")
    print(f"tones for {known} of {len(out)} entries in {path}")


if __name__ == "__main__":
    main()
