#!/usr/bin/env python3
"""Builds dict/ja_dict.txt, the Japanese dictionary of the KMP input method.

Sources (all CC BY-SA 4.0):
  * JMdict (EDRDG, https://www.edrdg.org/jmdict/j_jmdict.html): words, readings, parts of
    speech (for inflected forms) and priority tags.
  * Kanjium by Uros O. (https://github.com/mifunetoshiro/kanjium): pitch-accent types
    (data/source_files/raw/accents.txt) and word counts from novels and Wikipedia.
  * wordfreq by Robyn Speer (https://github.com/rspeer/wordfreq): word frequencies
    (wordfreq/data/small_ja.msgpack.gz).

Output (UTF-8): a "#total N" line (frequencies are per N words), then one entry per line,
sorted by reading, then by frequency (descending):
  <reading> <surface> <frequency> <accent types> [s|f]
The last column marks inflected stems (s: 食べ, 書い) and function words (f: particles,
auxiliaries); the converter prefers a stem followed by a function word (書い|て).
reading is hiragana (katakana words too: コーヒー → こーひー); accent types are the
comma-separated pitch-accent types (アクセント型, 0 = 平板, 1 = 頭高, …) or "-" when unknown.
Inflected stems of verbs and i-adjectives (食べ, 書き, 書い, 高く, …) carry the accent types of
their dictionary form, so that 食べ+ました is found with 食べる's type ②.

Usage: tools/build_ja_dict.py [--sources DIR]
  DIR holds JMdict_e.gz, accents.txt, novels_freq.txt, wikipedia_freq.txt and
  small_ja.msgpack.gz; missing files are downloaded into it (default: a temporary directory).
"""
import argparse
import gzip
import math
import os
import re
import sys
import tempfile
import urllib.request
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, 'dict', 'ja_dict.txt')

KANJIUM = 'https://raw.githubusercontent.com/mifunetoshiro/kanjium/master/data/source_files/raw/'
SOURCES = {
    'JMdict_e.gz': 'http://ftp.edrdg.org/pub/Nihongo/JMdict_e.gz',
    'accents.txt': KANJIUM + 'accents.txt',
    'novels_freq.txt': KANJIUM + 'novels_freq.txt',
    'wikipedia_freq.txt': KANJIUM + 'wikipedia_freq.txt',
    'small_ja.msgpack.gz': 'https://raw.githubusercontent.com/rspeer/wordfreq/master/wordfreq/data/small_ja.msgpack.gz',
}

KANA = re.compile(r'^[ぁ-ゖゝゞァ-ヺーヽヾ]+$')


def hira(s):
    return ''.join(chr(ord(c) - 0x60) if 'ァ' <= c <= 'ヶ' or c in 'ヽヾ' else c for c in s)


def fetch(directory):
    paths = {}
    for name, url in SOURCES.items():
        path = os.path.join(directory, name)
        if not os.path.exists(path):
            print('downloading', url, file=sys.stderr)
            urllib.request.urlretrieve(url, path)
        paths[name] = path
    return paths


# ---- Pitch accents (Kanjium) ------------------------------------------------------------

def read_accents(path):
    """(surface, reading) -> list of accent types; reading '' for words written in kana."""
    accents = {}
    with open(path, encoding='utf-8') as f:
        for line in f:
            parts = line.rstrip('\n').split('\t')
            if len(parts) != 3:
                continue
            word, reading, field = parts
            types = []
            for t in re.findall(r'\d+', field):
                v = int(t)
                if v not in types:
                    types.append(v)
            if types:
                accents[(word, hira(reading))] = types
    return accents


def read_freq(path):
    freq = {}
    with open(path, encoding='utf-8') as f:
        for line in f:
            if line.startswith('#'):
                continue
            parts = line.rstrip('\n').split('\t')
            if len(parts) == 2 and parts[1].isdigit():
                freq[parts[0]] = max(freq.get(parts[0], 0), int(parts[1]))
    return freq


# ---- JMdict ---------------------------------------------------------------------------------

BAD_KANJI = {'iK', 'oK', 'rK', 'sK', 'ateji'}
BAD_READING = {'ok', 'ik', 'sk', 'rk'}


def priority(tags):
    """A base frequency from JMdict priority tags (nfXX: rank in 500-word bands of news text)."""
    if not tags:
        return 0.0
    best = 0.0
    for t in tags:
        m = re.match(r'nf(\d+)', t)
        if m:
            best = max(best, 1_000_000 * 0.9 ** (int(m.group(1)) - 1))
        elif t in ('news1', 'ichi1', 'spec1', 'gai1'):
            best = max(best, 30_000)
        elif t in ('news2', 'ichi2', 'spec2', 'gai2'):
            best = max(best, 4_000)
    return best


def read_jmdict(path):
    """Yields (kanji forms, readings, parts of speech, misc) per entry."""
    with gzip.open(path, 'rt', encoding='utf-8') as f:
        text = f.read()
    # Keep entity names (&v5k; -> v5k) instead of their English expansions.
    text = re.sub(r'<!DOCTYPE.*?\]>', '', text, count=1, flags=re.S)
    text = re.sub(r'&([\w-]+);', r'\1', text)
    root = ET.fromstring(text)
    for entry in root.iter('entry'):
        kanji = []
        for k in entry.findall('k_ele'):
            inf = {e.text for e in k.findall('ke_inf')}
            if inf & BAD_KANJI:
                continue
            kanji.append((k.findtext('keb'), [e.text for e in k.findall('ke_pri')]))
        readings = []
        for r in entry.findall('r_ele'):
            inf = {e.text for e in r.findall('re_inf')}
            if inf & BAD_READING:
                continue
            readings.append((
                r.findtext('reb'),
                [e.text for e in r.findall('re_pri')],
                r.find('re_nokanji') is not None,
                [e.text for e in r.findall('re_restr')],
            ))
        pos, misc = [], set()
        for s in entry.findall('sense'):
            pos += [e.text for e in s.findall('pos')]
            misc |= {e.text for e in s.findall('misc')}
        yield kanji, readings, pos, misc


# ---- Inflected stems --------------------------------------------------------------------

GODAN = {  # class: (a-row, i-row, e-row, o-row, onbin)
    'v5k': ('か', 'き', 'け', 'こ', 'い'), 'v5g': ('が', 'ぎ', 'げ', 'ご', 'い'),
    'v5s': ('さ', 'し', 'せ', 'そ', 'し'), 'v5t': ('た', 'ち', 'て', 'と', 'っ'),
    'v5n': ('な', 'に', 'ね', 'の', 'ん'), 'v5b': ('ば', 'び', 'べ', 'ぼ', 'ん'),
    'v5m': ('ま', 'み', 'め', 'も', 'ん'), 'v5r': ('ら', 'り', 'れ', 'ろ', 'っ'),
    'v5r-i': ('ら', 'り', 'れ', 'ろ', 'っ'), 'v5u': ('わ', 'い', 'え', 'お', 'っ'),
    'v5k-s': ('か', 'き', 'け', 'こ', 'っ'), 'v5u-s': ('わ', 'い', 'え', 'お', 'う'),
    'v5aru': ('ら', 'い', 'れ', 'ろ', 'っ'),
}
GODAN_SHARE = (0.25, 0.6, 0.12, 0.08, 0.5)


def stems(surface, reading, pos):
    """(surface, reading, share of the dictionary form's frequency) for each inflected stem."""
    out = []
    for p in pos:
        if p in GODAN and len(surface) > 1 and len(reading) > 1 and surface[-1] == reading[-1]:
            for kana, share in zip(GODAN[p], GODAN_SHARE):
                out.append((surface[:-1] + kana, reading[:-1] + kana, share))
        elif p in ('v1', 'v1-s') and surface.endswith('る') and reading.endswith('る') and len(reading) > 1:
            s, r = surface[:-1], reading[:-1]
            if len(s) > 0:
                out += [(s, r, 0.7), (s + 'れ', r + 'れ', 0.1), (s + 'ろ', r + 'ろ', 0.05), (s + 'よ', r + 'よ', 0.05)]
        elif p == 'adj-i' and surface.endswith('い') and reading.endswith('い') and len(surface) > 1:
            s, r = surface[:-1], reading[:-1]
            out += [(s + 'く', r + 'く', 0.4), (s + 'かっ', r + 'かっ', 0.3), (s + 'けれ', r + 'けれ', 0.05),
                    (s + 'さ', r + 'さ', 0.05), (s + 'そう', r + 'そう', 0.05)]
        elif p == 'adj-ix' and surface.endswith('いい') and len(surface) >= 2:
            s, r = surface[:-2], reading[:-2]
            out += [(s + 'よく', r + 'よく', 0.4), (s + 'よかっ', r + 'よかっ', 0.3), (s + 'よけれ', r + 'よけれ', 0.05)]
        elif p == 'vk' and surface.endswith('る') and reading.endswith('くる'):
            s, r = surface[:-1], reading[:-2]
            if s.endswith('来') or s.endswith('く'):
                base = s[:-1] if s.endswith('く') else s
                stem_k = s if s.endswith('来') else base + 'き'
                stem_ko = s if s.endswith('来') else base + 'こ'
                out += [(stem_k, r + 'き', 0.6), (stem_ko, r + 'こ', 0.3), (s + 'れ', r + 'くれ', 0.05),
                        (stem_ko + 'い', r + 'こい', 0.05)]
    return out


# Particles, auxiliaries and inflection endings: written in kana, very frequent, no accent of
# their own. They let phrases split into words: 食べ|ました, 私|は, 書い|て|いる.
FUNCTION_WORDS = '''
は が を に へ と で も の や か な ね よ わ ぞ さ ば し て た だ う ん っ ず ぬ
から まで より ので のに けど けれど けれども ながら でも しか だけ ばかり など なら って とか
くらい ぐらい ほど こそ さえ すら へと には とは では にも でも のは のが のを のに のも ね よね
です でした でしょう でしょ だっ だった だろう だろ じゃ じゃない ではない
ます まし ました ません ませ ましょう ませんでした
ない なかっ なかった なく なくて なけれ なきゃ ず ずに
たい たかっ たく たけれ たがる
れる られる せる させる させ られ れ せ
よう ろ
いる い いた いて いれ いろ いよう ある あっ あった あり あれ
する し した して しよう すれ しろ せよ さ され させ
なる なっ なり なれ なろう
くる き きた きて こ こない くれ
いく いっ いき
しまう しまっ ちゃう ちゃっ じゃう
おく おい
みる み
くれる くれ もらう もらっ あげる あげ
こと もの ところ とき ため よう そう
'''.split()


# Auxiliary sequences that read as one piece (して|います, not 私邸|ます).
FUNCTION_SEQUENCES = """
ている ています ていた ていました ていない ていません ていて ていれば てる てた てない
でいる でいます でいた でいました でいない
てしまう てしまった てしまいました ちゃった じゃった
てください でください ないで なければ なくて
ましたが ますが ですが でしたが ですか ますか でしょうか ません
のです んです のだ んだ のでした んでした
という といった といって として について によって にとって
かもしれない かもしれません でしょう だろう
""".split()

# Function words that are words in their own right and keep their accent types.
CONTENT_FUNCTION_WORDS = set('''
いる ある する なる くる いく しまう おく みる くれる もらう あげる こと もの ところ とき ため よう そう
'''.split())

MIN_FREQ = 4            # per 10^9 words; entries rarer than this are left out
MIN_STEM_FREQ = 30      # verbs and adjectives rarer than this get no inflected stems
FUNCTION_FREQ = 500_000  # function words wordfreq does not list
SEQUENCE_FREQ = 400_000
TOTAL = 1_000_000_000   # frequencies are per this many words (the "#total" header)


def read_wordfreq(path):
    """wordfreq's cBpack: [header, bucket0, bucket1, ...]; words in bucket i occur 10^(-i/100) of the time."""
    import struct

    def unpack(b, i):
        t = b[i]
        if t <= 0x7f:
            return t, i + 1
        if 0x80 <= t <= 0x8f or 0x90 <= t <= 0x9f or t in (0xdc, 0xdd):
            if t <= 0x9f:
                n, i = t & 0x0f, i + 1
            elif t == 0xdc:
                n, i = struct.unpack('>H', b[i + 1:i + 3])[0], i + 3
            else:
                n, i = struct.unpack('>I', b[i + 1:i + 5])[0], i + 5
            if 0x80 <= t <= 0x8f:
                d = {}
                for _ in range(n):
                    k, i = unpack(b, i)
                    d[k], i = unpack(b, i)
                return d, i
            a = []
            for _ in range(n):
                v, i = unpack(b, i)
                a.append(v)
            return a, i
        if 0xa0 <= t <= 0xbf:
            n = t & 0x1f
            return b[i + 1:i + 1 + n].decode('utf-8'), i + 1 + n
        if t == 0xd9:
            n = b[i + 1]
            return b[i + 2:i + 2 + n].decode('utf-8'), i + 2 + n
        if t == 0xda:
            n = struct.unpack('>H', b[i + 1:i + 3])[0]
            return b[i + 3:i + 3 + n].decode('utf-8'), i + 3 + n
        if t == 0xc0:
            return None, i + 1
        if t == 0xcc:
            return b[i + 1], i + 2
        if t == 0xcd:
            return struct.unpack('>H', b[i + 1:i + 3])[0], i + 3
        raise ValueError('unsupported msgpack type 0x%x' % t)

    data, _ = unpack(gzip.open(path).read(), 0)
    freq = {}
    for cb, bucket in enumerate(data[1:]):
        for w in bucket:
            freq.setdefault(w, 10 ** (-cb / 100))
    return freq


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--sources')
    args = ap.parse_args()
    directory = args.sources or tempfile.mkdtemp()
    os.makedirs(directory, exist_ok=True)
    paths = fetch(directory)

    accents = read_accents(paths['accents.txt'])
    novels = read_freq(paths['novels_freq.txt'])
    wiki = read_freq(paths['wikipedia_freq.txt'])
    wf = read_wordfreq(paths['small_ja.msgpack.gz'])

    def estimate(base, surface):
        """Words wordfreq does not list (rarer than ~1 in 10^6): from JMdict's priority and
        the novel counts, combined by geometric mean so each damps the other's mistakes (coarse
        bands; kana counted under the wrong kanji, いた as 板), kept under 1000 per 10^9."""
        count = max(novels.get(surface, 0), wiki.get(surface, 0) * 40)
        if count <= 0:
            b = base * 0.5 if base > 0 else 30.0
        elif base <= 0:
            b = min(math.sqrt(300 * count * 3), 3000.0)
        else:
            b = math.sqrt(base * min(count, base * 4) * 3)
        return 1000 * b / (b + 30_000)

    def accent_of(surface, reading, kanji_forms):
        for key in ((surface, reading), (surface, ''), (hira(surface), '')):
            if key in accents:
                return accents[key]
        for k in kanji_forms:  # a kana spelling shares its word's accent
            if (k, reading) in accents:
                return accents[(k, reading)]
        return []

    # 1. Every (surface, reading) of JMdict with its priority, accents and parts of speech.
    pairs = []  # [surface, reading, base, accents, pos]
    for kanji, readings, pos, misc in read_jmdict(paths['JMdict_e.gz']):
        usually_kana = 'uk' in misc
        kanji_forms = [k for k, _ in kanji]
        tagged_reading = any(priority(r[1]) for r in readings)
        for reb, rpri, nokanji, restr in readings:
            if not KANA.match(reb):
                continue
            reading = hira(reb)
            rbase = priority(rpri)
            forms = []
            if not nokanji:
                for keb, kpri in kanji:
                    if restr and keb not in restr:
                        continue
                    kbase = priority(kpri)
                    if kbase and rbase:
                        base = min(kbase, rbase)
                    elif tagged_reading and not rbase:
                        base = 0.0  # an unusual reading of a word usually read otherwise (今日 こんち)
                    else:
                        base = (kbase or rbase) * 0.5
                    forms.append((keb, base * (0.3 if usually_kana else 1)))
            if not kanji or nokanji or usually_kana:
                forms.append((reb, rbase or max((priority(p) for _, p in kanji), default=0.0) * 0.5))
            for surface, base in forms:
                pairs.append([surface, reading, base, accent_of(surface, reading, kanji_forms), pos])

    # 2. Frequencies: wordfreq's for a spelling, in full for its usual readings (今日: きょう
    #    and こんにち) and a tenth for the others (こんじつ); else the estimate.
    best_base = {}
    for surface, reading, base, _, pos in pairs:
        best_base[surface] = max(best_base.get(surface, 0.0), base)
        # Stems count too: wordfreq's 愛し is mostly 愛す's (あいし), not the classical はし.
        for stem, _, _ in stems(surface, reading, pos):
            best_base[stem] = max(best_base.get(stem, 0.0), base)
    entries = {}  # (reading, surface) -> [freq, accents]

    def add(reading, surface, freq, types):
        if not surface or any(c.isspace() for c in surface) or len(reading) > 32 or not KANA.match(reading):
            return
        old = entries.get((reading, surface))
        if old is None:
            entries[(reading, surface)] = [freq, list(types), '']
        else:
            old[0] = max(old[0], freq)
            if not old[1]:
                old[1] = list(types)

    def frequency(surface, base):
        if surface in wf:
            usual = base >= 4000 or base >= best_base.get(surface, 0.0)
            return wf[surface] * TOTAL * (1.0 if usual else 0.1)
        return estimate(base, surface)

    for surface, reading, base, types, pos in pairs:
        f = frequency(surface, base)
        add(reading, surface, f, types)
        if f >= MIN_STEM_FREQ:
            for s, r, share in stems(surface, reading, pos):
                if s != surface:
                    # MeCab-segmented wordfreq counts stems (食べ, 書い) on their own.
                    add(r, s, wf[s] * TOTAL if s in wf else f * share, types)
                    if (r, s) in entries:
                        entries[(r, s)][2] = 's'

    # 3. Words with a known accent that JMdict does not have (or spells differently).
    known = {(s, r) for s, r, _, t, _ in pairs if t}
    for (word, reading), types in accents.items():
        r = reading or hira(word)
        if (word, r) not in known and (r, word) not in entries:
            # Its spelling's count may belong to another word (愛し はし, not あいし).
            add(r, word, estimate(0, word) if word in best_base else frequency(word, 0), types)

    # 4. Function words and auxiliary sequences, written in kana. Particles and auxiliaries
    #    have no accent type of their own (Kanjium's は ① is 歯's or 葉's).
    for w in FUNCTION_WORDS + FUNCTION_SEQUENCES:
        f = SEQUENCE_FREQ if w in FUNCTION_SEQUENCES else (wf.get(w, 0) * TOTAL or FUNCTION_FREQ)
        add(w, w, f, [])
        e = entries[(w, w)]
        e[0] = max(e[0], f)
        e[2] = 'f'
        if w not in CONTENT_FUNCTION_WORDS:
            e[1] = []

    # Rare words make the file large and the conversion worse: keep the attested ones.
    rows = sorted(((k, v) for k, v in entries.items() if v[0] >= MIN_FREQ),
                  key=lambda kv: (kv[0][0], -kv[1][0], kv[0][1]))
    with open(OUT, 'w', encoding='utf-8', newline='\n') as out:
        out.write('#total %d\n' % TOTAL)
        for (reading, surface), (freq, types, kind) in rows:
            out.write('%s %s %d %s%s\n' % (reading, surface, max(1, round(freq)),
                                           ','.join(map(str, types[:4])) or '-', ' ' + kind if kind else ''))
    with_accent = sum(1 for _, (_, t, _) in rows if t)
    print('wrote %d entries (%d with accent types) to %s' % (len(rows), with_accent, OUT), file=sys.stderr)


if __name__ == '__main__':
    main()
