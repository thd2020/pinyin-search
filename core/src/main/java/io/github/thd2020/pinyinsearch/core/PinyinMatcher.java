package io.github.thd2020.pinyinsearch.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Syllable-aligned Mandarin Pinyin matcher and unified scorer for Pixel Search.
 *
 * <p>Scoring tiers (lower is better; {@link #NO_MATCH} = -1):
 * <ul>
 *   <li>0: Exact literal match (case-insensitive)</li>
 *   <li>1: Literal prefix match</li>
 *   <li>2: Exact full-pinyin match from index 0 (covers full name or filename stem)</li>
 *   <li>3: Full/mixed pinyin prefix from index 0 (e.g. "weix", "zhaosh", "wxin", "微信jt", "张s")</li>
 *   <li>4: Complete initials from index 0 covering full name or stem (e.g. "wx", "zfb", "zsyh", "qqyy", "2026ht")</li>
 *   <li>5: Native Latin CamelCase/word-initial prefix OR partial initials prefix from index 0 (e.g. "wyy")</li>
 *   <li>7: Mid-string full-pinyin match (e.g. "yinyue" -> "QQ音乐")</li>
 *   <li>8: Mid-string initials/mixed pinyin match (e.g. "yy" -> "QQ音乐", "jt" -> "微信截图")</li>
 *   <li>10 + levenshtein: Literal substring match</li>
 *   <li>20 + levenshtein: Fuzzy Levenshtein distance &lt; 3 (only when scripts match: prevents ASCII queries
 *       from matching unrelated 2-char Chinese apps)</li>
 * </ul>
 */
public final class PinyinMatcher {
    public static final int NO_MATCH = -1;

    private static final int MAX_KEY_CACHE = 8192;
    private static final ConcurrentHashMap<String, PinyinKey> KEY_CACHE = new ConcurrentHashMap<>(512);
    private static final ThreadLocal<byte[]> VISITED_SCRATCH = new ThreadLocal<>();

    private PinyinMatcher() {}

    /** Pre-tokenized representation of a searchable label (app name, contact, filename, etc.). */
    public static final class PinyinKey {
        public final String original;
        public final String lower;
        public final boolean hasCjk;
        final String latinInitials; // Matches Pixel Search's native AppsUtils CamelCase/space initials
        final Unit[] units;
        final int stemEndUnit; // Unit index where a filename extension begins (e.g. before "pdf" in "合同.pdf"), or -1
        final long firstCharMask; // Bitmask of ASCII a-z/0-9 that can start any unit or reading
        final long allCharMask;   // Bitmask of all ASCII a-z/0-9 in lower or any pinyin reading

        PinyinKey(
                String original,
                String lower,
                boolean hasCjk,
                String latinInitials,
                Unit[] units,
                int stemEndUnit,
                long firstCharMask,
                long allCharMask
        ) {
            this.original = original;
            this.lower = lower;
            this.hasCjk = hasCjk;
            this.latinInitials = latinInitials;
            this.units = units;
            this.stemEndUnit = stemEndUnit;
            this.firstCharMask = firstCharMask;
            this.allCharMask = allCharMask;
        }
    }

    static final class Unit {
        final char orig;         // Lowercase literal char (or original CJK char)
        final String[] readings; // Non-null iff CJK with known pinyin reading(s)
        final boolean isWordStart;

        Unit(char orig, String[] readings, boolean isWordStart) {
            this.orig = orig;
            this.readings = readings;
            this.isWordStart = isWordStart;
        }

        boolean isCjk() {
            return readings != null;
        }
    }

    /** Normalized query parsed once per search keystroke and reused across all candidates. */
    public static final class Query {
        public final String raw;
        public final String lower;
        public final String trimmedLower;
        public final String compact; // Lowercase with whitespace removed
        public final boolean hasCjk;
        public final boolean empty;
        final long firstCharBit; // Bit for compact.charAt(0) if ASCII a-z/0-9, else 0
        final long asciiMask;    // Bitmask of all ASCII a-z/0-9 chars present in compact

        public Query(String raw) {
            this.raw = raw == null ? "" : raw;
            this.lower = this.raw.toLowerCase(Locale.ROOT);
            this.trimmedLower = this.lower.trim();
            StringBuilder sb = new StringBuilder(this.trimmedLower.length());
            boolean cjk = false;
            long mask = 0L;
            for (int i = 0, n = this.trimmedLower.length(); i < n; i++) {
                char c = this.trimmedLower.charAt(i);
                if (!Character.isWhitespace(c)) {
                    sb.append(c);
                    if (PinyinDict.isCjk(c)) {
                        cjk = true;
                    } else {
                        mask |= asciiBit(c);
                    }
                }
            }
            this.compact = sb.toString();
            this.hasCjk = cjk;
            this.empty = this.compact.isEmpty();
            this.asciiMask = mask;
            this.firstCharBit = this.empty ? 0L : asciiBit(this.compact.charAt(0));
        }
    }

    private static long asciiBit(char c) {
        if (c >= 'a' && c <= 'z') return 1L << (c - 'a');
        if (c >= '0' && c <= '9') return 1L << (26 + (c - '0'));
        return 0L;
    }

    public static Query parseQuery(String rawQuery) {
        return new Query(rawQuery);
    }

    public static PinyinKey getKey(String text) {
        if (text == null) text = "";
        PinyinKey cached = KEY_CACHE.get(text);
        if (cached != null) return cached;
        PinyinKey built = buildKey(text);
        if (KEY_CACHE.size() >= MAX_KEY_CACHE) {
            KEY_CACHE.clear();
        }
        KEY_CACHE.put(text, built);
        return built;
    }

    public static PinyinKey buildKey(String text) {
        if (text == null) text = "";
        String lower = text.toLowerCase(Locale.ROOT);
        int len = text.length();

        int extDotIdx = findExtensionDot(text);

        // Compute native AppsUtils CamelCase / space-separated initials
        StringBuilder latinInit = new StringBuilder();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (Character.isUpperCase(c)) {
                latinInit.append(Character.toLowerCase(c));
            }
        }
        if (latinInit.length() <= 1 && lower.indexOf(' ') >= 0) {
            latinInit.setLength(0);
            int i = 0;
            while (i < len) {
                while (i < len && Character.isWhitespace(lower.charAt(i))) i++;
                if (i < len) {
                    latinInit.append(lower.charAt(i));
                    while (i < len && !Character.isWhitespace(lower.charAt(i))) i++;
                }
            }
        }
        String latinInitials = latinInit.length() > 1 ? latinInit.toString() : "";

        ArrayList<Unit> unitList = new ArrayList<>(len);
        boolean hasCjk = false;
        boolean nextWordStart = true;
        boolean prevWasCjk = false;
        int stemEndUnit = -1;
        long firstMask = 0L;
        long allMask = 0L;

        for (int i = 0; i < len; i++) {
            if (i == extDotIdx && !unitList.isEmpty()) {
                stemEndUnit = unitList.size();
            }
            char c = text.charAt(i);
            String[] readings = PinyinDict.getPinyins(c);
            if (readings != null) {
                hasCjk = true;
                unitList.add(new Unit(c, readings, true));
                for (int ri = 0; ri < readings.length; ri++) {
                    String r = readings[ri];
                    firstMask |= asciiBit(r.charAt(0));
                    for (int k = 0, rLen = r.length(); k < rLen; k++) {
                        allMask |= asciiBit(r.charAt(k));
                    }
                }
                nextWordStart = true;
                prevWasCjk = true;
            } else if (Character.isLetterOrDigit(c)) {
                char lc = Character.toLowerCase(c);
                boolean wordStart = nextWordStart || prevWasCjk || Character.isUpperCase(c);
                unitList.add(new Unit(lc, null, wordStart));
                long b = asciiBit(lc);
                allMask |= b;
                if (wordStart || unitList.size() == 1) {
                    firstMask |= b;
                }
                nextWordStart = false;
                prevWasCjk = false;
            } else {
                nextWordStart = true;
                prevWasCjk = false;
            }
        }

        return new PinyinKey(
                text,
                lower,
                hasCjk,
                latinInitials,
                unitList.toArray(new Unit[0]),
                stemEndUnit,
                firstMask,
                allMask
        );
    }

    private static int findExtensionDot(String text) {
        int dot = text.lastIndexOf('.');
        if (dot <= 0) return -1;
        int extLen = text.length() - dot - 1;
        if (extLen < 1 || extLen > 6) return -1;
        boolean hasLetter = false;
        for (int i = dot + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                hasLetter = true;
            } else if (c < '0' || c > '9') {
                return -1;
            }
        }
        return hasLetter ? dot : -1;
    }

    public static int score(String rawQuery, String text, boolean allowFuzzy) {
        Query q = parseQuery(rawQuery);
        if (q.empty) return NO_MATCH;
        return score(q, getKey(text), allowFuzzy);
    }

    public static int score(Query q, String text, boolean allowFuzzy) {
        if (q == null || q.empty || text == null || text.isEmpty()) return NO_MATCH;
        return score(q, getKey(text), allowFuzzy);
    }

    public static boolean matches(String rawQuery, String text) {
        return score(rawQuery, text, false) != NO_MATCH;
    }

    public static int score(Query q, PinyinKey key, boolean allowFuzzy) {
        if (q == null || q.empty || key == null || key.original.isEmpty()) {
            return NO_MATCH;
        }

        // Fast O(1) bitmask rejection: if query has ASCII chars absent from target & all its pinyin readings,
        // neither exact/prefix/pinyin/substring nor Latin initials can match — only same-script fuzzy can.
        boolean allAsciiPresent = (key.allCharMask & q.asciiMask) == q.asciiMask;
        if (!allAsciiPresent) {
            if (allowFuzzy && key.hasCjk == q.hasCjk) {
                int minLen = Math.min(key.lower.length(), q.trimmedLower.length());
                if (minLen >= 2 && Math.abs(key.lower.length() - q.trimmedLower.length()) < 3) {
                    int dist = calculateLevenshteinDistance(key.lower, q.trimmedLower);
                    if (dist < 3 && dist < minLen) return 20 + dist;
                }
            }
            return NO_MATCH;
        }

        // 0: exact literal match
        if (key.lower.equals(q.lower) || key.lower.equals(q.trimmedLower)) {
            return 0;
        }

        // 1: literal prefix match
        if (key.lower.startsWith(q.lower) || key.lower.startsWith(q.trimmedLower)) {
            return 1;
        }

        int best = NO_MATCH;

        // 2..8: Pinyin syllable-boundary DP match (for targets containing CJK)
        if (key.hasCjk && key.units.length > 0
                && (q.firstCharBit == 0L || (key.firstCharMask & q.firstCharBit) != 0L)) {
            best = matchPinyin(q.compact, key);
        }

        // 5: native Latin CamelCase / space-separated initials prefix
        if (!key.latinInitials.isEmpty()
                && (key.latinInitials.startsWith(q.lower) || key.latinInitials.startsWith(q.trimmedLower))) {
            if (best == NO_MATCH || 5 < best) {
                best = 5;
            }
        }

        // 10 + levenshtein: literal substring match
        if (best == NO_MATCH) {
            if (key.lower.contains(q.lower) || key.lower.contains(q.trimmedLower)) {
                best = 10 + calculateLevenshteinDistance(key.lower, q.trimmedLower);
            }
        }

        // 20 + levenshtein: fuzzy typo fallback (ONLY when scripts match and dist < minLen!
        // Fixes Pixel Search bug where Levenshtein("淘宝", "wx") == 2 and Levenshtein("qq", "wx") == 2 match unrelated 2-char apps)
        if (best == NO_MATCH && allowFuzzy && key.hasCjk == q.hasCjk) {
            int minLen = Math.min(key.lower.length(), q.trimmedLower.length());
            if (minLen >= 2 && Math.abs(key.lower.length() - q.trimmedLower.length()) < 3) {
                int dist = calculateLevenshteinDistance(key.lower, q.trimmedLower);
                if (dist < 3 && dist < minLen) {
                    best = 20 + dist;
                }
            }
        }

        return best;
    }

    /**
     * Scores a target against a query using strict syllable-boundary DP matching.
     * Requires at least one CJK unit to participate in the match so pure-Latin substrings
     * (like "ht" inside ".html") do not get inflated Pinyin scores.
     */
    private static int matchPinyin(String q, PinyinKey key) {
        Unit[] units = key.units;
        int n = units.length;
        int m = q.length();
        if (n == 0 || m == 0 || m > 64 || n > 256) return NO_MATCH;

        int needed = n * m;
        byte[] visited = null;
        int bestScore = NO_MATCH;
        char q0 = q.charAt(0);

        for (int start = 0; start < n; start++) {
            if (start > 0 && !units[start].isCjk() && !units[start].isWordStart) {
                continue;
            }
            if (!canStartAt(units[start], q0)) {
                continue;
            }
            if (bestScore == 2) break;
            if (start > 0 && bestScore != NO_MATCH && bestScore <= 5) break;

            if (visited == null) {
                visited = borrowVisited(needed);
            }
            Arrays.fill(visited, 0, needed, (byte) 0);
            int s = dfs(units, n, key.stemEndUnit, q, m, start, start, 0, true, false, false, visited);
            if (s != NO_MATCH && (bestScore == NO_MATCH || s < bestScore)) {
                bestScore = s;
            }
        }
        return bestScore;
    }

    private static byte[] borrowVisited(int needed) {
        byte[] buf = VISITED_SCRATCH.get();
        if (buf == null || buf.length < needed) {
            buf = new byte[Math.max(needed, 256)];
            VISITED_SCRATCH.set(buf);
        }
        return buf;
    }

    private static boolean canStartAt(Unit u, char qc) {
        if (u.orig == qc) return true;
        if (u.readings != null) {
            for (int i = 0, len = u.readings.length; i < len; i++) {
                if (u.readings[i].charAt(0) == qc) return true;
            }
        }
        return false;
    }

    private static int dfs(
            Unit[] units,
            int n,
            int stemEndUnit,
            String q,
            int m,
            int start,
            int i,
            int pos,
            boolean allFull,
            boolean hadFull,
            boolean matchedCjk,
            byte[] visited
    ) {
        if (pos == m) {
            if (!matchedCjk) return NO_MATCH;
            boolean coveredAll = (i == n) || (stemEndUnit > 0 && i == stemEndUnit);
            if (start == 0) {
                if (coveredAll && allFull) return 2;
                if (hadFull) return 3;
                if (coveredAll) return 4;
                return 5;
            } else {
                return allFull ? 7 : 8;
            }
        }
        if (i >= n) return NO_MATCH;

        int stateBit = 1 << ((allFull ? 4 : 0) | (hadFull ? 2 : 0) | (matchedCjk ? 1 : 0));
        int cell = i * m + pos;
        if ((visited[cell] & stateBit) != 0) {
            return NO_MATCH;
        }
        visited[cell] |= (byte) stateBit;

        Unit u = units[i];
        int best = NO_MATCH;
        char qc = q.charAt(pos);

        if (u.readings != null) {
            // 1. Direct Chinese character match (supports mixed Chinese+Pinyin e.g. "微信jt", "张s")
            if (qc == u.orig) {
                int s = dfs(units, n, stemEndUnit, q, m, start, i + 1, pos + 1, allFull, true, true, visited);
                if (s != NO_MATCH) best = s;
            }

            // 2. Pinyin syllable matching across all readings of this character
            for (int ri = 0; ri < u.readings.length; ri++) {
                String r = u.readings[ri];
                if (r.charAt(0) != qc) continue;
                int rLen = r.length();
                int rem = m - pos;
                int limit = Math.min(rLen, rem);
                int common = 1;
                while (common < limit && r.charAt(common) == q.charAt(pos + common)) {
                    common++;
                }

                // 2a. Full syllable match (highest priority)
                if (common == rLen) {
                    int s = dfs(units, n, stemEndUnit, q, m, start, i + 1, pos + rLen, allFull, true, true, visited);
                    if (s != NO_MATCH && (best == NO_MATCH || s < best)) best = s;
                }

                // 2b. Query ends cleanly on a prefix of this syllable (e.g. "weix", "zhaosh", "wx")
                if (pos + common == m && common < rLen) {
                    boolean multiNonDigraph = common >= 2 && !(common == 2 && isDigraph(r));
                    int s = dfs(units, n, stemEndUnit, q, m, start, i + 1, m, false, hadFull || multiNonDigraph, true, visited);
                    if (s != NO_MATCH && (best == NO_MATCH || s < best)) best = s;
                }

                // 2c. Single-char initial (e.g. "wx", "wxin", "zsyh")
                if (pos + 1 < m && rLen > 1) {
                    int s = dfs(units, n, stemEndUnit, q, m, start, i + 1, pos + 1, false, hadFull, true, visited);
                    if (s != NO_MATCH && (best == NO_MATCH || s < best)) best = s;
                }

                // 2d. Digraph initial zh/ch/sh (e.g. "zhshyh", "chq", "shzh")
                if (common >= 2 && pos + 2 < m && rLen > 2 && isDigraph(r)) {
                    int s = dfs(units, n, stemEndUnit, q, m, start, i + 1, pos + 2, false, hadFull, true, visited);
                    if (s != NO_MATCH && (best == NO_MATCH || s < best)) best = s;
                }
            }
        } else {
            // Non-CJK literal letter/digit (e.g. "qqyy" -> "QQ音乐", "2026ht" -> "2026合同.pdf")
            if (qc == u.orig) {
                int s = dfs(units, n, stemEndUnit, q, m, start, i + 1, pos + 1, allFull, hadFull, matchedCjk, visited);
                if (s != NO_MATCH) best = s;
            }
        }

        return best;
    }

    private static boolean isDigraph(String r) {
        if (r.length() < 2 || r.charAt(1) != 'h') return false;
        char c0 = r.charAt(0);
        return c0 == 'z' || c0 == 'c' || c0 == 's';
    }

    public static int calculateLevenshteinDistance(String s1, String s2) {
        int len1 = s1.length();
        int len2 = s2.length();
        int[] prev = new int[len2 + 1];
        for (int j = 0; j <= len2; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= len1; i++) {
            int diag = prev[0];
            prev[0] = i;
            char c1 = s1.charAt(i - 1);
            for (int j = 1; j <= len2; j++) {
                int up = prev[j];
                int cost = (c1 == s2.charAt(j - 1)) ? diag : (Math.min(Math.min(diag, prev[j - 1]), up) + 1);
                diag = up;
                prev[j] = cost;
            }
        }
        return prev[len2];
    }
}
