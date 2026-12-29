#!/usr/bin/env python3
"""
Generate src/io/github/thd2020/pixelsearchpinyin/PinyinDict.java from mozillazg/pinyin-data.

Merge priority for BMP CJK Unified Ideographs (U+4E00..U+9FFF):
  1. kXHC1983.txt (现代汉语词典) union kTGHZ2013.txt (通用规范汉字字典)
     -> clean modern Mandarin readings & polyphones without archaic 通假字 noise
  2. Fallback for remaining BMP chars (incl. Traditional Chinese not in XHC/TGHZ):
     pinyin.txt capped at first 2 distinct readings (keeping ü -> v/u pairs intact)
  3. U+3007 (〇) -> ["ling"]

All syllables containing ü are stored with BOTH 'v' and 'u' spellings
(e.g. 绿 -> lv, lu; 女 -> nv, nu; 略 -> lve, lue) so both keyboard conventions match.

Usage:
  python3 tools/gen_pinyin_dict.py <pinyin_data_dir> <out_java_path>
"""
import sys
import unicodedata
from pathlib import Path

B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"


def strip_tone(s: str) -> str:
    s = (
        s.replace("ǖ", "v")
        .replace("ǘ", "v")
        .replace("ǚ", "v")
        .replace("ǜ", "v")
        .replace("ü", "v")
    )
    s = unicodedata.normalize("NFD", s)
    out = []
    i = 0
    while i < len(s):
        ch = s[i]
        if ch == "u" and i + 1 < len(s) and s[i + 1] == "\u0308":
            out.append("v")
            i += 2
            continue
        if unicodedata.category(ch) != "Mn":
            out.append(ch)
        i += 1
    return "".join(out).lower().replace("ê", "e").replace("ɡ", "g")


def expand_v_u(readings):
    res = []
    for r in readings:
        if r not in res:
            res.append(r)
        if "v" in r:
            u = r.replace("v", "u")
            if u not in res:
                res.append(u)
    return res


def load_file(path: Path):
    data = {}
    with path.open(encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            left, rest = line.split(":", 1)
            cp = int(left.strip()[2:], 16)
            pinyins_str = rest.split("#", 1)[0].strip()
            seen = []
            for r in pinyins_str.split(","):
                t = strip_tone(r.strip())
                if not t or not t.isalpha():
                    continue
                if t not in seen:
                    seen.append(t)
            if seen:
                data[cp] = seen
    return data


def enc2(val: int) -> str:
    assert 0 <= val < 4096, f"val out of range: {val}"
    return B64[val >> 6] + B64[val & 63]


def enc3(val: int) -> str:
    assert 0 <= val < 262144, f"val out of range: {val}"
    return B64[(val >> 12) & 63] + B64[(val >> 6) & 63] + B64[val & 63]


def format_java_string_chunks(name: str, data: str, chunk_size: int = 16000) -> str:
    chunks = [data[i : i + chunk_size] for i in range(0, len(data), chunk_size)]
    lines = [f"    private static final String[] {name}_CHUNKS = new String[]{{"]
    for c in chunks:
        lines.append(f'        "{c}",')
    lines.append("    };")
    return "\n".join(lines)


def main():
    if len(sys.argv) != 3:
        sys.exit(f"Usage: {sys.argv[0]} <data_dir> <out_java>")
    data_dir = Path(sys.argv[1])
    out_java = Path(sys.argv[2])

    xhc = load_file(data_dir / "kXHC1983.txt")
    tghz = load_file(data_dir / "kTGHZ2013.txt")
    py = load_file(data_dir / "pinyin.txt")

    merged = {}
    for cp in range(0x4E00, 0xA000):
        if cp in xhc or cp in tghz:
            readings = list(xhc.get(cp, []))
            for r in tghz.get(cp, []):
                if r not in readings:
                    readings.append(r)
            merged[cp] = expand_v_u(readings)
        elif cp in py:
            # Cap fallback readings at 2 base readings (before v/u expansion) to avoid archaic noise
            merged[cp] = expand_v_u(py[cp][:2])

    # Build sorted unique syllable table (1-based: 0 means no reading)
    syllable_set = set()
    for readings in merged.values():
        syllable_set.update(readings)
    syllables = sorted(syllable_set)
    syl_to_id = {s: i + 1 for i, s in enumerate(syllables)}

    # Encode single-reading primary table (20992 * 2 chars)
    # 0 = none, 1..len(syllables) = single reading, 0xFFF = polyphone (stored in POLY_DATA)
    # Better: store single reading ID (1..N) directly; for polyphones store 0 here and populate from POLY_DATA
    single_chars = []
    poly_entries = []  # (offset, [syl_ids])
    for cp in range(0x4E00, 0xA000):
        offset = cp - 0x4E00
        readings = merged.get(cp)
        if not readings:
            single_chars.append(enc2(0))
        elif len(readings) == 1:
            single_chars.append(enc2(syl_to_id[readings[0]]))
        else:
            single_chars.append(enc2(0))
            poly_entries.append((offset, [syl_to_id[r] for r in readings]))

    single_str = "".join(single_chars)
    poly_chunks = []
    for offset, ids in poly_entries:
        assert len(ids) < 64
        poly_chunks.append(enc3(offset))
        poly_chunks.append(B64[len(ids)])
        for sid in ids:
            poly_chunks.append(enc2(sid))
    poly_str = "".join(poly_chunks)

    syl_packed = ",".join(syllables)

    java_src = f"""package io.github.thd2020.pixelsearchpinyin;

import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Compact zero-I/O Mandarin Pinyin dictionary for all BMP CJK Unified Ideographs (U+4E00..U+9FFF)
 * plus U+3007, generated from mozillazg/pinyin-data (kXHC1983 + kTGHZ2013 + pinyin.txt).
 *
 * <ul>
 *   <li>{len(merged)} BMP CJK code points covered ({len(poly_entries)} polyphones + v/u ü variants)</li>
 *   <li>{len(syllables)} unique toneless Mandarin syllables</li>
 *   <li>O(1) array lookup, zero heap allocations per lookup</li>
 *   <li>Lazy ICU Transliterator fallback for rare CJK Ext-A / Compatibility chars</li>
 * </ul>
 */
public final class PinyinDict {{
    private static final int BMP_START = 0x4E00;
    private static final int BMP_END = 0x9FFF;
    private static final int BMP_SIZE = BMP_END - BMP_START + 1;

    private static final String[] LING = new String[]{{ "ling" }};
    private static final String SYLLABLES_CSV = "{syl_packed}";

{format_java_string_chunks("SINGLE_DATA", single_str, 16000)}

{format_java_string_chunks("POLY_DATA", poly_str, 16000)}

    private static final String[][] SINGLE_ARRAYS;
    private static final short[] TABLE = new short[BMP_SIZE];
    private static final String[][] POLY_ARRAYS;

    // Lazy fallback cache for rare CJK Ext-A (0x3400..0x4DBF) / Compatibility (0xF900..0xFAFF)
    private static final ConcurrentHashMap<Character, String[]> RARE_CACHE = new ConcurrentHashMap<>();
    private static volatile boolean icuChecked;
    private static volatile Object icuTransliterator;
    private static volatile Method icuTransliterate;

    static {{
        String[] syllables = SYLLABLES_CSV.split(",");
        SINGLE_ARRAYS = new String[syllables.length + 1][];
        for (int i = 0; i < syllables.length; i++) {{
            SINGLE_ARRAYS[i + 1] = new String[]{{ syllables[i] }};
        }}

        int[] rev = new int[128];
        for (int i = 0; i < 128; i++) rev[i] = -1;
        String b64 = "{B64}";
        for (int i = 0; i < b64.length(); i++) {{
            rev[b64.charAt(i)] = i;
        }}

        String singleData = joinChunks(SINGLE_DATA_CHUNKS);
        for (int i = 0; i < BMP_SIZE; i++) {{
            int hi = rev[singleData.charAt(i * 2)];
            int lo = rev[singleData.charAt(i * 2 + 1)];
            TABLE[i] = (short) ((hi << 6) | lo);
        }}

        String polyData = joinChunks(POLY_DATA_CHUNKS);
        int polyCount = {len(poly_entries)};
        POLY_ARRAYS = new String[polyCount][];
        int p = 0;
        int len = polyData.length();
        int polyIdx = 0;
        while (p < len) {{
            int offset = (rev[polyData.charAt(p)] << 12)
                    | (rev[polyData.charAt(p + 1)] << 6)
                    | rev[polyData.charAt(p + 2)];
            p += 3;
            int cnt = rev[polyData.charAt(p++)];
            String[] arr = new String[cnt];
            for (int k = 0; k < cnt; k++) {{
                int sid = (rev[polyData.charAt(p)] << 6) | rev[polyData.charAt(p + 1)];
                p += 2;
                arr[k] = syllables[sid - 1];
            }}
            POLY_ARRAYS[polyIdx] = arr;
            TABLE[offset] = (short) (-(polyIdx + 1));
            polyIdx++;
        }}
    }}

    private static String joinChunks(String[] chunks) {{
        int total = 0;
        for (String c : chunks) total += c.length();
        StringBuilder sb = new StringBuilder(total);
        for (String c : chunks) sb.append(c);
        return sb.toString();
    }}

    private PinyinDict() {{}}

    /** Touch static initializer during background warm-up. */
    public static void warmUp() {{
        // Static initializer runs when class is loaded.
        int ignored = TABLE.length;
        if (ignored == 0) throw new AssertionError();
    }}

    public static boolean isCjk(char c) {{
        return (c >= BMP_START && c <= BMP_END)
                || c == '\\u3007'
                || (c >= 0x3400 && c <= 0x4DBF)
                || (c >= 0xF900 && c <= 0xFAFF);
    }}

    public static boolean hasCjk(String s) {{
        if (s == null) return false;
        for (int i = 0, n = s.length(); i < n; i++) {{
            if (isCjk(s.charAt(i))) return true;
        }}
        return false;
    }}

    /**
     * Returns all toneless lowercase Mandarin pinyin readings for {{@code c}}, or {{@code null}}
     * if {{@code c}} is not a CJK character with a known reading.
     */
    public static String[] getPinyins(char c) {{
        if (c >= BMP_START && c <= BMP_END) {{
            int v = TABLE[c - BMP_START];
            if (v > 0) return SINGLE_ARRAYS[v];
            if (v < 0) return POLY_ARRAYS[-v - 1];
            return null;
        }}
        if (c == '\\u3007') {{
            return LING;
        }}
        if ((c >= 0x3400 && c <= 0x4DBF) || (c >= 0xF900 && c <= 0xFAFF)) {{
            return lookupRareViaIcu(c);
        }}
        return null;
    }}

    private static String[] lookupRareViaIcu(char c) {{
        String[] cached = RARE_CACHE.get(c);
        if (cached != null) {{
            return cached.length == 0 ? null : cached;
        }}
        String[] result = transliterateIcu(c);
        RARE_CACHE.put(c, result != null ? result : new String[0]);
        return result;
    }}

    private static synchronized String[] transliterateIcu(char c) {{
        if (!icuChecked) {{
            icuChecked = true;
            try {{
                Class<?> cls = Class.forName("android.icu.text.Transliterator");
                Method getInst = cls.getMethod("getInstance", String.class);
                icuTransliterator = getInst.invoke(null, "Han-Latin; NFD; [:Nonspacing Mark:] Remove; NFC");
                icuTransliterate = cls.getMethod("transliterate", String.class);
            }} catch (Throwable ignored) {{
                icuTransliterator = null;
            }}
        }}
        if (icuTransliterator == null || icuTransliterate == null) {{
            return null;
        }}
        try {{
            String raw = (String) icuTransliterate.invoke(icuTransliterator, String.valueOf(c));
            if (raw == null) return null;
            StringBuilder sb = new StringBuilder(raw.length());
            for (int i = 0; i < raw.length(); i++) {{
                char ch = Character.toLowerCase(raw.charAt(i));
                if (ch >= 'a' && ch <= 'z') sb.append(ch);
            }}
            if (sb.length() == 0) return null;
            return new String[]{{ sb.toString() }};
        }} catch (Throwable ignored) {{
            return null;
        }}
    }}
}}
"""
    out_java.write_text(java_src, encoding="utf-8")
    print(
        f"Generated {out_java}: {len(merged)} BMP chars, {len(poly_entries)} polyphones, "
        f"{len(syllables)} syllables, SINGLE={len(single_str)}B, POLY={len(poly_str)}B, "
        f"Java file={out_java.stat().st_size}B"
    )


if __name__ == "__main__":
    main()
