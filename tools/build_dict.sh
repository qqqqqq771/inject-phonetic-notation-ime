#!/usr/bin/env bash
# Regenerates dict/pinyin_dict.txt from the AOSP PinyinIME raw dictionary (Apache-2.0).
#
# Output format (UTF-8, one entry per line):
#   <word> <frequency:int> <syllable> [<syllable> ...]
# Each syllable then gets the tones it can be read with (hao34 = hǎo/hào) by
# tools/add_tones.py, for filtering candidates by tone (注音).
#
# Filtering ("common characters for dev"):
#   * single characters: keep only the common set (flag 0 in the raw data)
#   * multi-character words: keep all
#   * drop interjection-only syllables (m, n, ng, hm, hng) which collide with
#     initial-letter abbreviations.
#
# Usage: tools/build_dict.sh            (needs curl, base64, iconv, awk, python3)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/dict/pinyin_dict.txt"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

URL="https://android.googlesource.com/platform/packages/inputmethods/PinyinIME/+/refs/heads/main/jni/data/rawdict_utf16_65105_freq.txt?format=TEXT"
curl -sSfL "$URL" | base64 -d > "$TMP/raw_u16.txt"
iconv -f UTF-16LE -t UTF-8 "$TMP/raw_u16.txt" | sed '1s/^\xEF\xBB\xBF//' | tr -d '\r' > "$TMP/raw.txt"

awk '
  BEGIN { bad["m"]=1; bad["n"]=1; bad["ng"]=1; bad["hm"]=1; bad["hng"]=1 }
  NF >= 4 {
    word = $1; freq = $2; flag = $3; nsyl = NF - 3
    if (nsyl == 1 && flag != 0) next
    skip = 0; py = ""
    for (i = 4; i <= NF; i++) { if ($i in bad) skip = 1; py = py " " $i }
    if (skip) next
    f = int(freq + 0.5); if (f < 1) f = 1
    print word " " f py
  }

' "$TMP/raw.txt" > "$OUT"

echo "wrote $(wc -l < "$OUT") entries to $OUT"
"${PYTHON:-python3}" "$ROOT/tools/add_tones.py" "$OUT"
