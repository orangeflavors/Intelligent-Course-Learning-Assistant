package cn.icla.ai;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic term extraction for the local study engine. Pure helper: no external model,
 * no I/O. Chinese is represented by character unigrams plus bigrams so short questions such as
 * "栈和队列的区别" still overlap with evidence that only mentions "栈" and "队列" separately.
 */
public final class TextTerms {
    private TextTerms() {}

    /** Generic/relational words that carry no topical evidence on their own. */
    private static final Set<String> STOP = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "什么", "怎么", "怎样", "如何", "多少", "哪些", "哪个", "哪里", "请问", "一下", "可以", "是否",
            "以及", "分别", "区别", "比较", "联系", "差异", "不同", "相同", "课程", "资料", "老师", "教师",
            "学生", "同学", "我们", "你们", "他们", "这个", "那个", "这些", "那些", "需要", "应该", "为什么",
            "能否", "一个", "进行", "关于", "对于", "通过", "或者", "还是", "如果", "那么", "然后", "现在",
            "知道", "告诉", "问题", "回答", "内容", "部分", "时候", "方面", "其中", "主要", "具体", "简单",
            "介绍", "说明", "解释", "分析", "概括", "总结", "评价", "影响", "作用", "意义", "特点",
            "的", "了", "吗", "呢", "是", "在", "和", "与", "及", "有", "对", "把", "被", "给", "让", "从",
            "到", "上", "下", "中", "里", "等", "呀", "吧", "哦", "嗯", "我", "你", "他", "她", "它", "这",
            "那", "哪", "个", "几", "能", "会", "要", "可", "以", "为", "就", "都", "也", "还", "又", "很",
            "更", "最", "不", "没", "无", "用", "做", "说", "看", "想", "算", "占", "各", "分", "问", "答",
            "帮", "按", "照", "请", "其", "之", "者", "而", "且", "或", "并", "则", "于", "由", "将", "所",
            "吗", "嘛", "啊", "么", "怎样", "如何", "分别", "各自", "一共", "总共", "合计", "包括", "包含",
            "属于", "属于", "算是", "属于", "一下", "一些", "一点", "这种", "那种", "这里", "那里"
    )));

    private static final Pattern ASCII_RUN = Pattern.compile("[a-z0-9]+");
    private static final Pattern CJK_RUN = Pattern.compile("[\\u3400-\\u9fff]+");
    private static final Pattern SENTENCE_BREAK = Pattern.compile("(?<=[。！？!?；;\\n])");

    public static String normalize(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFKC);
        return n.toLowerCase();
    }

    /** All index terms (CJK unigrams + bigrams, ASCII words/numbers) of a text. */
    public static Set<String> terms(String s) {
        Set<String> out = new LinkedHashSet<>();
        String n = normalize(s);
        Matcher am = ASCII_RUN.matcher(n);
        while (am.find()) out.add(am.group());
        Matcher cm = CJK_RUN.matcher(n);
        while (cm.find()) {
            String run = cm.group();
            int[] cps = run.codePoints().toArray();
            for (int i = 0; i < cps.length; i++) {
                out.add(new String(Character.toChars(cps[i])));
                if (i + 1 < cps.length) out.add(new String(cps, i, 2));
            }
        }
        return out;
    }

    /** Terms that are topical enough to decide coverage/relevance. */
    public static Set<String> contentTerms(String s) {
        Set<String> out = new LinkedHashSet<>();
        for (String t : terms(s)) {
            if (t.length() == 1 && t.charAt(0) < 128) continue; // single ASCII letters are too noisy
            if (STOP.contains(t)) continue;
            out.add(t);
        }
        return out;
    }

    public static Set<String> contentTerms(String s, Set<String> extraStop) {
        Set<String> out = contentTerms(s);
        if (extraStop != null) out.removeAll(extraStop);
        return out;
    }

    /** Number of distinct content terms of {@code wanted} that appear in {@code text}. */
    public static int matchedCount(String wanted, String text) {
        Set<String> have = contentTerms(text);
        int n = 0;
        for (String t : contentTerms(wanted)) {
            if (have.contains(t)) n++;
        }
        return n;
    }

    public static int matchedCount(Set<String> wanted, String text) {
        Set<String> have = contentTerms(text);
        return matchedCountSet(wanted, have);
    }

    public static int matchedCountSet(Set<String> wanted, Set<String> have) {
        int n = 0;
        for (String t : wanted) if (have.contains(t)) n++;
        return n;
    }

    /** Text terms (evidence) do not need the stop-word filter when matching against content terms. */
    public static boolean anyContentMatch(String wanted, String text) {
        if (wanted == null || wanted.isBlank()) return false;
        Set<String> have = terms(text);
        for (String t : contentTerms(wanted)) {
            if (have.contains(t)) return true;
        }
        return false;
    }

    public static List<String> sentences(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        String clean = text.replace("\r\n", "\n").replace('\r', '\n');
        for (String piece : SENTENCE_BREAK.split(clean)) {
            String t = piece.strip();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    public static String truncateCp(String s, int maxCp) {
        if (s == null) return null;
        int len = s.codePointCount(0, s.length());
        if (len <= maxCp) return s;
        return s.substring(0, s.offsetByCodePoints(0, maxCp));
    }

    public static int cpLength(String s) {
        return s == null ? 0 : s.codePointCount(0, s.length());
    }

    /** Plain text support check used by semantic validation (ignoring whitespace and markdown noise). */
    public static String plain(String s) {
        if (s == null) return "";
        String n = normalize(s);
        n = n.replaceAll("[\\[\\]【】*`#>_~|]", "");
        n = n.replaceAll("\\s+", "");
        return n;
    }

    public static boolean whitespaceEquals(String a, String b) {
        if (a == null || b == null) return false;
        return a.replaceAll("\\s+", " ").strip().equals(b.replaceAll("\\s+", " ").strip());
    }
}
