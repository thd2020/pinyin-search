package io.github.thd2020.pinyinsearch.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Comprehensive standalone host-JVM unit test suite and latency benchmark for
 * PinyinDict, PinyinMatcher, and SettingsAliases.
 */
public final class PinyinMatcherTest {
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        long t0 = System.nanoTime();
        PinyinDict.warmUp();
        long dictMs = (System.nanoTime() - t0) / 1_000_000L;
        System.out.println("PinyinDict cold init: " + dictMs + " ms");

        testDictionaryCoverage();
        testFullPinyin();
        testInitials();
        testDigraphInitials();
        testPartialPrefix();
        testSpacesInQuery();
        testMixedChineseAndPinyin();
        testMixedLatinAndChinese();
        testPolyphones();
        testUmlautDualSpelling();
        testNegativeAndAntiFalsePositives();
        testRankingAndTieBreakers();
        testContactAndFileStarvationFix();
        testSettingsAliases();
        testPerformanceBenchmarks();

        System.out.println("\nSummary: " + passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testDictionaryCoverage() {
        checkNotNull("Dict has 微", PinyinDict.getPinyins('微'));
        checkContains("微 -> wei", PinyinDict.getPinyins('微'), "wei");
        checkContains("〇 -> ling", PinyinDict.getPinyins('〇'), "ling");
        checkContains("Traditional 銀 -> yin", PinyinDict.getPinyins('銀'), "yin");
        checkContains("Traditional 樂 -> yue", PinyinDict.getPinyins('樂'), "yue");
        checkContains("Traditional 樂 -> le", PinyinDict.getPinyins('樂'), "le");
        checkContains("Traditional 調 -> tiao", PinyinDict.getPinyins('調'), "tiao");
        checkContains("Traditional 綠 -> lv", PinyinDict.getPinyins('綠'), "lv");
        checkContains("Traditional 綠 -> lu", PinyinDict.getPinyins('綠'), "lu");
        // Verify no archaic noise on common chars
        checkNotContains("信 must not have archaic shen", PinyinDict.getPinyins('信'), "shen");
        checkNotContains("支 must not have archaic qi", PinyinDict.getPinyins('支'), "qi");
        checkNotContains("团 must not have archaic qiu", PinyinDict.getPinyins('团'), "qiu");
    }

    private static void testFullPinyin() {
        checkScoreEq("weixin == 微信 (exact full pinyin = 2)", "weixin", "微信", true, 2);
        checkScoreEq("zhifubao == 支付宝 (exact full pinyin = 2)", "zhifubao", "支付宝", true, 2);
        checkScoreEq("wangyiyunyinyue == 网易云音乐 (exact full pinyin = 2)", "wangyiyunyinyue", "网易云音乐", true, 2);
        checkScoreEq("zhaoshangyinhang == 招商银行 (exact full pinyin = 2)", "zhaoshangyinhang", "招商银行", true, 2);
        checkScoreEq("WEIXIN case-insensitive == 微信", "WEIXIN", "微信", true, 2);
    }

    private static void testInitials() {
        checkScoreEq("wx -> 微信 (complete initials = 4)", "wx", "微信", true, 4);
        checkScoreEq("zfb -> 支付宝 (complete initials = 4)", "zfb", "支付宝", true, 4);
        checkScoreEq("wyyyy -> 网易云音乐 (complete initials = 4)", "wyyyy", "网易云音乐", true, 4);
        checkScoreEq("zsyh -> 招商银行 (complete initials = 4)", "zsyh", "招商银行", true, 4);
        checkScoreEq("wyy -> 网易云音乐 (partial initials = 5)", "wyy", "网易云音乐", true, 5);
        checkScoreEq("zsgz -> 张三 (工作) (skip punctuation)", "zsgz", "张三 (工作)", false, 4);
    }

    private static void testDigraphInitials() {
        checkScoreRange("zhshyh -> 招商银行", "zhshyh", "招商银行", true, 2, 4);
        checkScoreRange("chq -> 重庆", "chq", "重庆", true, 2, 4);
        checkScoreRange("shzh -> 深圳", "shzh", "深圳", true, 2, 4);
        checkScoreRange("zhfb -> 支付宝", "zhfb", "支付宝", true, 2, 4);
    }

    private static void testPartialPrefix() {
        checkScoreEq("weix -> 微信 (pinyin prefix = 3)", "weix", "微信", true, 3);
        checkScoreEq("zhaosh -> 招商银行 (pinyin prefix = 3)", "zhaosh", "招商银行", true, 3);
        checkScoreEq("wxin -> 微信 (initial + full = 3)", "wxin", "微信", true, 3);
        checkScoreEq("zsyinhang -> 招商银行 (mixed = 3)", "zsyinhang", "招商银行", true, 3);
    }

    private static void testSpacesInQuery() {
        checkScoreEq("wei xin -> 微信", "wei xin", "微信", true, 2);
        checkScoreEq("zhao shang -> 招商银行", "zhao shang", "招商银行", true, 3);
        checkScoreEq("  wx  -> 微信", "  wx  ", "微信", true, 4);
    }

    private static void testMixedChineseAndPinyin() {
        checkScoreEq("微信jt -> 微信截图", "微信jt", "微信截图", false, 3);
        checkScoreEq("张s -> 张三", "张s", "张三", false, 3);
        checkScoreEq("微信jietu -> 微信截图", "微信jietu", "微信截图", false, 2);
        checkScoreEq("招商yh -> 招商银行", "招商yh", "招商银行", false, 3);
    }

    private static void testMixedLatinAndChinese() {
        checkScoreRange("qqyy -> QQ音乐", "qqyy", "QQ音乐", true, 2, 4);
        checkScoreEq("qqyinyue -> QQ音乐", "qqyinyue", "QQ音乐", true, 2);
        checkScoreEq("yinyue -> QQ音乐 (mid-string full = 7)", "yinyue", "QQ音乐", true, 7);
        checkScoreEq("yy -> QQ音乐 (mid-string initials = 8)", "yy", "QQ音乐", true, 8);
        checkScoreEq("2026ht -> 2026合同.pdf (covers stem = 4)", "2026ht", "2026合同.pdf", false, 4);
        checkScoreEq("2026hetong -> 2026合同.pdf (full stem = 2)", "2026hetong", "2026合同.pdf", false, 2);
        checkScoreEq("ht -> 合同.pdf (covers stem = 4)", "ht", "合同.pdf", false, 4);
        checkScoreEq("jt -> 微信截图_2026.png (mid-string = 8)", "jt", "微信截图_2026.png", false, 8);
    }

    private static void testPolyphones() {
        // 行: hang / xing
        checkScoreEq("zsyh -> 招商银行 (hang)", "zsyh", "招商银行", true, 4);
        checkScoreEq("lx -> 旅行 (xing)", "lx", "旅行", true, 4);
        // 乐: yue / le
        checkScoreEq("wyyyy -> 网易云音乐 (yue)", "wyyyy", "网易云音乐", true, 4);
        checkScoreEq("kl -> 快乐 (le)", "kl", "快乐", true, 4);
        // 重: chong / zhong
        checkScoreEq("cq -> 重庆 (chong)", "cq", "重庆", true, 4);
        checkScoreEq("chongqing -> 重庆", "chongqing", "重庆", true, 2);
        checkScoreEq("zy -> 重要 (zhong)", "zy", "重要", true, 4);
        // 长: chang / zhang
        checkScoreEq("cs -> 长沙 (chang)", "cs", "长沙", true, 4);
        checkScoreEq("changsha -> 长沙", "changsha", "长沙", true, 2);
        checkScoreEq("zd -> 长大 (zhang)", "zd", "长大", true, 4);
        // 深圳
        checkScoreEq("sz -> 深圳", "sz", "深圳", true, 4);
        // Surnames & common polyphones: 单/曾/沈/查/解/区/藏/调/贾/朴/仇/蔚/厦/朝/和/卡/率
        checkScoreEq("shan -> 单田芳 (shan)", "shan", "单田芳", false, 3);
        checkScoreEq("dan -> 单词 (dan)", "dan", "单词", false, 3);
        checkScoreEq("zeng -> 曾国藩 (zeng)", "zeng", "曾国藩", false, 3);
        checkScoreEq("ceng -> 曾经 (ceng)", "ceng", "曾经", false, 3);
        checkScoreEq("shen -> 沈阳 (shen)", "shen", "沈阳", false, 3);
        checkScoreEq("chen -> 沈姓 (chen)", "chen", "沈姓", false, 3);
        checkScoreEq("zha -> 查良镛 (zha)", "zha", "查良镛", false, 3);
        checkScoreEq("cha -> 查询 (cha)", "cha", "查询", false, 3);
        checkScoreEq("xie -> 解晓东 (xie)", "xie", "解晓东", false, 3);
        checkScoreEq("jie -> 解决 (jie)", "jie", "解决", false, 3);
        checkScoreEq("ou -> 区先生 (ou)", "ou", "区先生", false, 3);
        checkScoreEq("qu -> 区域 (qu)", "qu", "区域", false, 3);
        checkScoreEq("zang -> 西藏 (mid zang)", "zang", "西藏", false, 7);
        checkScoreEq("cang -> 收藏 (mid cang)", "cang", "收藏", false, 7);
        checkScoreEq("tiao -> 调节 (tiao)", "tiao", "调节", false, 3);
        checkScoreEq("diao -> 调查 (diao)", "diao", "调查", false, 3);
    }

    private static void testUmlautDualSpelling() {
        checkScoreEq("lv -> 绿色", "lv", "绿色", false, 3);
        checkScoreEq("lu -> 绿色", "lu", "绿色", false, 3);
        checkScoreEq("lvyou -> 旅游", "lvyou", "旅游", false, 2);
        checkScoreEq("luyou -> 旅游", "luyou", "旅游", false, 2);
        checkScoreEq("nv -> 女神", "nv", "女神", false, 3);
        checkScoreEq("nu -> 女神", "nu", "女神", false, 3);
        checkScoreEq("nvshi -> 女士", "nvshi", "女士", false, 2);
        checkScoreEq("nushi -> 女士", "nushi", "女士", false, 2);
    }

    private static void testNegativeAndAntiFalsePositives() {
        // Must NOT match mid-syllable substrings
        checkNoMatch("if must NOT match 支付宝", "if", "支付宝", true);
        checkNoMatch("nha must NOT match 银行", "nha", "银行", true);
        checkNoMatch("wexin must NOT match 微信", "wexin", "微信", true);
        checkNoMatch("wei must NOT match 网易云", "wei", "网易云", true);
        checkNoMatch("wx must NOT match 我的小号 (non-contiguous)", "wx", "我的小号", true);

        // Critical upstream bug fix: ASCII 2-letter query must NOT fuzzy-match unrelated 2-char Chinese apps!
        checkNoMatch("wx must NOT fuzzy-match 淘宝", "wx", "淘宝", true);
        checkNoMatch("wx must NOT fuzzy-match 抖音", "wx", "抖音", true);
        checkNoMatch("wx must NOT fuzzy-match 京东", "wx", "京东", true);
        checkNoMatch("wx must NOT fuzzy-match 美团", "wx", "美团", true);
        checkNoMatch("a must NOT fuzzy-match 抖音", "a", "抖音", true);
        // Also prevent unrelated short ASCII apps (e.g. QQ, MiX) from polluting 2-letter Pinyin queries
        checkNoMatch("wx must NOT fuzzy-match QQ", "wx", "QQ", true);
        checkNoMatch("wx must NOT fuzzy-match MiX", "wx", "MiX", true);
        checkNoMatch("dy must NOT fuzzy-match QQ", "dy", "QQ", true);

        // Native English fuzzy typo tolerance MUST still work!
        checkScoreRange("chrme still fuzzy-matches Chrome", "chrme", "Chrome", true, 20, 22);
        // Native Latin CamelCase / word initials MUST still work!
        checkScoreEq("ps still matches Pixel Search (CamelCase = 5)", "ps", "Pixel Search", true, 5);
        // Native Chinese typo tolerance MUST still work!
        checkScoreRange("微信 still fuzzy-matches 微视", "微信", "微视", true, 20, 22);

        // Defensive cap: very long pasted query / long filename must not overflow or throw
        StringBuilder longQ = new StringBuilder();
        for (int i = 0; i < 100; i++) longQ.append("wx");
        checkNoMatch("long pasted query does not throw", longQ.toString(), "微信", true);
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 300; i++) longName.append('微');
        checkScoreEq("long target still matches literal prefix", "微", longName.toString(), false, 1);
    }

    private static void testRankingAndTieBreakers() {
        // Exact > literal prefix > exact full pinyin > pinyin prefix > complete initials > partial initials > mid-string > substring
        int sExact = PinyinMatcher.score("微信", "微信", true);
        int sLitPrefix = PinyinMatcher.score("微", "微信", true);
        int sFullPy = PinyinMatcher.score("weixin", "微信", true);
        int sPyPrefix = PinyinMatcher.score("weix", "微信", true);
        int sFullInit = PinyinMatcher.score("wx", "微信", true);
        int sPartInit = PinyinMatcher.score("wx", "微信读书", true);
        int sMidFull = PinyinMatcher.score("weixin", "企业微信", true);
        int sMidInit = PinyinMatcher.score("wx", "企业微信", true);
        int sSubstr = PinyinMatcher.score("html", "my_index.html", true);

        checkTrue("exact(0) < litPrefix(1)", sExact < sLitPrefix);
        checkTrue("litPrefix(1) < fullPy(2)", sLitPrefix < sFullPy);
        checkTrue("fullPy(2) < pyPrefix(3)", sFullPy < sPyPrefix);
        checkTrue("pyPrefix(3) < fullInit(4)", sPyPrefix < sFullInit);
        checkTrue("fullInit(4) < partInit(5)", sFullInit < sPartInit);
        checkTrue("partInit(5) < midFull(7)", sPartInit < sMidFull);
        checkTrue("midFull(7) < midInit(8)", sMidFull < sMidInit);
        checkTrue("midInit(8) < substr(10+)", sMidInit < sSubstr);

        // App ranking with last_launched / rank tie-breaker (matching AppsUtils.lambda$getSortedApps$0)
        final class FakeApp {
            final String name;
            final long lastLaunched;
            final int rank;
            FakeApp(String n, long ll, int r) { name = n; lastLaunched = ll; rank = r; }
        }
        List<FakeApp> apps = Arrays.asList(
                new FakeApp("淘宝", 9000L, 50),
                new FakeApp("抖音", 8000L, 40),
                new FakeApp("企业微信", 7000L, 30),
                new FakeApp("微信读书", 6000L, 20),
                new FakeApp("微视", 1000L, 5),
                new FakeApp("微信", 5000L, 10)
        );
        PinyinMatcher.Query q = PinyinMatcher.parseQuery("wx");
        List<FakeApp> matched = new ArrayList<>();
        for (FakeApp a : apps) {
            if (PinyinMatcher.score(q, a.name, true) != PinyinMatcher.NO_MATCH) {
                matched.add(a);
            }
        }
        matched.sort(new Comparator<FakeApp>() {
            @Override
            public int compare(FakeApp a, FakeApp b) {
                int c = Integer.compare(PinyinMatcher.score(q, a.name, true), PinyinMatcher.score(q, b.name, true));
                if (c != 0) return c;
                c = Long.compare(b.lastLaunched, a.lastLaunched);
                if (c != 0) return c;
                c = Integer.compare(b.rank, a.rank);
                if (c != 0) return c;
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        checkTrue("wx only matches 3 WeChat-related apps (not 淘宝/抖音/微视)", matched.size() == 3);
        checkTrue("wx #1 is 微信", matched.get(0).name.equals("微信"));
        checkTrue("wx #2 is 微信读书", matched.get(1).name.equals("微信读书"));
        checkTrue("wx #3 is 企业微信", matched.get(2).name.equals("企业微信"));

        // Tie-breaker test: two score-4 apps ("微星" vs "微信") -> higher last_launched wins
        FakeApp a1 = new FakeApp("微星", 100L, 1);
        FakeApp a2 = new FakeApp("微信", 999L, 1);
        int sc1 = PinyinMatcher.score("wx", a1.name, true);
        int sc2 = PinyinMatcher.score("wx", a2.name, true);
        checkTrue("微星 and 微信 tie on wx score (4)", sc1 == 4 && sc2 == 4);
    }

    private static void testContactAndFileStarvationFix() {
        // Contacts starvation check: "li" -> 李明 (score 3) MUST beat Alice/Charlie/Elizabeth (score 10+)
        int sLisa = PinyinMatcher.score("li", "Lisa", false);
        int sLiMing = PinyinMatcher.score("li", "李明", false);
        int sAlice = PinyinMatcher.score("li", "Alice", false);
        int sCharlie = PinyinMatcher.score("li", "Charlie", false);
        checkTrue("li: Lisa(1) < 李明(3) < Alice(10+) & Charlie(10+)",
                sLisa == 1 && sLiMing == 3 && sLiMing < sAlice && sLiMing < sCharlie);

        // Files starvation check: "ht" -> 合同.pdf (4) & 我的合同.pdf (8) MUST beat index.html & 我的page.html (10+)
        int sHeTong = PinyinMatcher.score("ht", "合同.pdf", false);
        int sMyHeTong = PinyinMatcher.score("ht", "我的合同.pdf", false);
        int sIndexHtml = PinyinMatcher.score("ht", "index.html", false);
        int sMixedHtml = PinyinMatcher.score("ht", "我的page.html", false);
        checkTrue("ht: 合同.pdf(4) < index.html(" + sIndexHtml + ")", sHeTong == 4 && sHeTong < sIndexHtml);
        checkTrue("ht: 我的合同.pdf(8) < 我的page.html(" + sMixedHtml + ")", sMyHeTong == 8 && sMyHeTong < sMixedHtml);
    }

    private static void testSettingsAliases() {
        checkTrue("SettingsAliases covers 51 actions", SettingsAliases.size() == 51);
        checkSettingMatches("lanya -> Bluetooth", "lanya", "android.settings.BLUETOOTH_SETTINGS");
        checkSettingMatches("ly -> Bluetooth", "ly", "android.settings.BLUETOOTH_SETTINGS");
        checkSettingMatches("蓝牙 -> Bluetooth", "蓝牙", "android.settings.BLUETOOTH_SETTINGS");
        checkSettingMatches("kfz -> Developer options", "kfz", "android.settings.APPLICATION_DEVELOPMENT_SETTINGS");
        checkSettingMatches("kaifazhe -> Developer options", "kaifazhe", "android.settings.APPLICATION_DEVELOPMENT_SETTINGS");
        checkSettingMatches("dc -> Battery", "dc", "android.intent.action.POWER_USAGE_SUMMARY");
        checkSettingMatches("wxwl -> WiFi", "wxwl", "android.settings.WIFI_SETTINGS");
        checkSettingMatches("sy -> Sound", "sy", "android.settings.SOUND_SETTINGS");
        checkSettingMatches("xs -> Display", "xs", "android.settings.DISPLAY_SETTINGS");
    }

    private static void testPerformanceBenchmarks() {
        // Prepare 500 synthetic apps + 2000 synthetic Chinese/mixed files
        String[] appPool = {
                "微信", "支付宝", "网易云音乐", "招商银行", "高德地图", "淘宝", "京东", "美团",
                "抖音", "小红书", "哔哩哔哩", "企业微信", "QQ音乐", "拼多多", "携程旅行",
                "Chrome", "Pixel Search", "Settings", "Google Photos", "Telegram"
        };
        List<PinyinMatcher.PinyinKey> apps = new ArrayList<>(500);
        for (int i = 0; i < 500; i++) {
            apps.add(PinyinMatcher.buildKey(appPool[i % appPool.length] + (i >= appPool.length ? " " + i : "")));
        }

        String[] filePool = {
                "2026合同.pdf", "微信截图_20261228.png", "项目汇报PPT.pptx", "财务报表_第四季度.xlsx",
                "招商银行对账单.pdf", "出差报销单.docx", "旅游攻略_重庆长沙.md", "学习笔记.txt",
                "index.html", "IMG_20261228_120000.jpg"
        };
        List<PinyinMatcher.PinyinKey> files = new ArrayList<>(2000);
        for (int i = 0; i < 2000; i++) {
            files.add(PinyinMatcher.buildKey(filePool[i % filePool.length] + "_" + i + ".pdf"));
        }

        String[] queries = {"wx", "weixin", "zsyh", "wyyyy", "2026ht", "qqyy", "chq", "微信jt"};

        // JIT warm-up
        for (int r = 0; r < 20; r++) {
            PinyinMatcher.Query q = PinyinMatcher.parseQuery(queries[r % queries.length]);
            for (PinyinMatcher.PinyinKey k : apps) PinyinMatcher.score(q, k, true);
            for (PinyinMatcher.PinyinKey k : files) PinyinMatcher.score(q, k, false);
        }

        int iters = 50;
        long tAppsStart = System.nanoTime();
        int appHits = 0;
        for (int r = 0; r < iters; r++) {
            PinyinMatcher.Query q = PinyinMatcher.parseQuery(queries[r % queries.length]);
            for (PinyinMatcher.PinyinKey k : apps) {
                if (PinyinMatcher.score(q, k, true) != PinyinMatcher.NO_MATCH) appHits++;
            }
        }
        double avgAppsMs = (System.nanoTime() - tAppsStart) / 1_000_000.0 / iters;

        long tFilesStart = System.nanoTime();
        int fileHits = 0;
        for (int r = 0; r < iters; r++) {
            PinyinMatcher.Query q = PinyinMatcher.parseQuery(queries[r % queries.length]);
            for (PinyinMatcher.PinyinKey k : files) {
                if (PinyinMatcher.score(q, k, false) != PinyinMatcher.NO_MATCH) fileHits++;
            }
        }
        double avgFilesMs = (System.nanoTime() - tFilesStart) / 1_000_000.0 / iters;

        System.out.printf("Benchmark: 500 apps avg = %.3f ms (hits=%d), 2000 files avg = %.3f ms (hits=%d)%n",
                avgAppsMs, appHits, avgFilesMs, fileHits);
        checkTrue("500 apps scan < 5.0 ms (was " + String.format("%.3f", avgAppsMs) + " ms)", avgAppsMs < 5.0);
        checkTrue("2000 files scan < 10.0 ms (was " + String.format("%.3f", avgFilesMs) + " ms)", avgFilesMs < 10.0);
    }

    // --- Assertion helpers ---

    private static void checkSettingMatches(String label, String query, String action) {
        String[] aliases = SettingsAliases.getAliases(action);
        PinyinMatcher.Query q = PinyinMatcher.parseQuery(query);
        int best = PinyinMatcher.NO_MATCH;
        if (aliases != null) {
            for (String a : aliases) {
                int s = PinyinMatcher.score(q, a, false);
                if (s != PinyinMatcher.NO_MATCH && (best == PinyinMatcher.NO_MATCH || s < best)) {
                    best = s;
                }
            }
        }
        checkTrue(label + " (score=" + best + ")", best != PinyinMatcher.NO_MATCH && best <= 5);
    }

    private static void checkScoreEq(String label, String query, String target, boolean fuzzy, int expected) {
        int actual = PinyinMatcher.score(query, target, fuzzy);
        if (actual == expected) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL [" + label + "]: query='" + query + "', target='" + target
                    + "' expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkScoreRange(String label, String query, String target, boolean fuzzy, int min, int max) {
        int actual = PinyinMatcher.score(query, target, fuzzy);
        if (actual >= min && actual <= max) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL [" + label + "]: query='" + query + "', target='" + target
                    + "' expected in [" + min + "," + max + "] actual=" + actual);
        }
    }

    private static void checkNoMatch(String label, String query, String target, boolean fuzzy) {
        int actual = PinyinMatcher.score(query, target, fuzzy);
        if (actual == PinyinMatcher.NO_MATCH) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL [" + label + "]: query='" + query + "', target='" + target
                    + "' expected NO_MATCH(-1) actual=" + actual);
        }
    }

    private static void checkNotNull(String label, Object obj) {
        checkTrue(label, obj != null);
    }

    private static void checkContains(String label, String[] arr, String val) {
        boolean found = arr != null && Arrays.asList(arr).contains(val);
        if (found) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL [" + label + "]: got " + Arrays.toString(arr));
        }
    }

    private static void checkNotContains(String label, String[] arr, String val) {
        boolean found = arr != null && Arrays.asList(arr).contains(val);
        if (!found) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL [" + label + "]: unexpectedly found '" + val + "' in " + Arrays.toString(arr));
        }
    }

    private static void checkTrue(String label, boolean cond) {
        if (cond) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL [" + label + "]");
        }
    }
}
