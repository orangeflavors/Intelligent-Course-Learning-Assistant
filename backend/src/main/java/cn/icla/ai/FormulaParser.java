package cn.icla.ai;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic parser for Chinese score-weight formulas such as
 * "总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%".
 * Pure functions only; all parsing failures degrade to an empty result so the engine can fall
 * back to extractive answers instead of inventing numbers.
 */
public final class FormulaParser {
    private FormulaParser() {}

    public static final List<String> ASSESSMENT_KEYS =
            List.of("总评", "过程", "实验", "作业", "期末", "平时", "期中", "课堂", "考勤", "出勤", "报告", "测验", "项目", "实践", "论文", "答辩");

    private static final List<String> ALIASES = List.of(
            "总评", "总成绩", "综合成绩", "总分", "过程考核", "过程成绩", "过程性考核", "实验", "作业",
            "期末", "平时", "期中", "课堂", "考勤", "出勤", "报告", "测验", "项目", "实践", "论文", "答辩"
    );

    private static final Pattern PCT = Pattern.compile("(\\d{1,3}(?:\\.\\d+)?)\\s*[%％]");
    private static final Pattern SENTENCE = Pattern.compile("(?<=[。！？!?；;\\n])");
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    public record Term(String key, String display, BigDecimal weight) {}

    public record Equation(
            String targetKey, String targetDisplay, String topic,
            String lhs, String rhs, String quote,
            List<Term> terms, boolean completeWeights
    ) {}

    public record WeightStatement(
            String topic, String quote, List<BigDecimal> percents, Map<String, BigDecimal> labels
    ) {}

    private static final class RawEquation {
        String lhs;
        String rhs;
        String quote;
        String targetKey;
        List<Term> terms = new ArrayList<>();
        boolean complete;
    }

    // ------------------------------------------------------------------ public API

    public static List<Equation> equations(String text) {
        List<Equation> out = new ArrayList<>();
        if (text == null || text.isBlank()) return out;
        for (String sentence : sentences(text)) {
            for (RawEquation raw : rawEquations(sentence)) {
                if (raw.targetKey == null || raw.terms.isEmpty()) continue;
                String targetDisplay = display(raw.targetKey);
                out.add(new Equation(raw.targetKey, targetDisplay, topicOf(raw.targetKey),
                        raw.lhs, raw.rhs, raw.quote, raw.terms, raw.complete));
            }
        }
        return out;
    }

    public static List<Equation> completeEquations(String text) {
        List<Equation> out = new ArrayList<>();
        for (Equation e : equations(text)) if (e.completeWeights()) out.add(e);
        return out;
    }

    /** Natural-language weight statements without "=" (e.g. "总评中，过程考核占 40%，期末占 60%"). */
    public static List<WeightStatement> weightStatements(String text) {
        List<WeightStatement> out = new ArrayList<>();
        if (text == null || text.isBlank()) return out;
        for (String sentence : sentences(text)) {
            if (sentence.indexOf('=') >= 0 || sentence.indexOf('＝') >= 0) continue;
            Matcher pm = PCT.matcher(sentence);
            List<BigDecimal> pcts = new ArrayList<>();
            List<int[]> spans = new ArrayList<>();
            while (pm.find()) {
                pcts.add(new BigDecimal(pm.group(1)));
                spans.add(new int[]{pm.start(), pm.end()});
            }
            if (pcts.size() < 2) continue;
            if (!sumsToHundred(pcts)) continue;
            String key = statementTopicKey(sentence);
            if (key == null) continue;
            Map<String, BigDecimal> labels = extractLabels(sentence, spans, pcts, null);
            out.add(new WeightStatement(topicOf(key), sentence.strip(), pcts, labels));
        }
        return out;
    }

    // ------------------------------------------------------------------ target / labels

    /** Canonical assessment key for a formula target / label ("过程考核成绩" -> "过程"). */
    public static String canonicalKey(String raw) {
        if (raw == null) return null;
        String s = TextTerms.normalize(raw);
        if (s.isBlank()) return null;
        if (s.contains("总评") || s.contains("总成绩") || s.contains("综合成绩") || s.contains("总分")) return "总评";
        if (s.contains("过程")) return "过程";
        if (s.contains("实验")) return "实验";
        if (s.contains("作业")) return "作业";
        if (s.contains("期末")) return "期末";
        if (s.contains("平时")) return "平时";
        if (s.contains("期中")) return "期中";
        if (s.contains("课堂")) return "课堂";
        if (s.contains("考勤")) return "考勤";
        if (s.contains("出勤")) return "出勤";
        if (s.contains("报告")) return "报告";
        if (s.contains("测验")) return "测验";
        if (s.contains("项目")) return "项目";
        if (s.contains("实践")) return "实践";
        if (s.contains("论文")) return "论文";
        if (s.contains("答辩")) return "答辩";
        return null;
    }

    public static String display(String key) {
        if (key == null) return null;
        return switch (key) {
            case "总评" -> "总评成绩";
            case "过程" -> "过程考核成绩";
            case "实验" -> "实验成绩";
            case "作业" -> "作业成绩";
            case "期末" -> "期末成绩";
            case "平时" -> "平时成绩";
            case "期中" -> "期中成绩";
            default -> key + "成绩";
        };
    }

    public static String topicOf(String key) {
        if (key == null) return null;
        return switch (key) {
            case "总评" -> "总评";
            case "过程" -> "过程考核";
            case "实验" -> "实验成绩";
            case "作业" -> "作业成绩";
            case "期末" -> "期末成绩";
            case "平时" -> "平时成绩";
            case "期中" -> "期中成绩";
            default -> key + "成绩";
        };
    }

    /** Canonical assessment key of the quantity the question asks for, if any. */
    public static String detectQuestionTarget(String question) {
        if (question == null) return null;
        String q = TextTerms.normalize(question);
        if (q.contains("总评") || q.contains("总成绩") || q.contains("综合成绩") || q.contains("总分")) return "总评";
        if (q.contains("过程考核") || q.contains("过程成绩") || q.contains("过程性考核")) return "过程";
        if (q.contains("平时成绩") || q.contains("平时分")) return "平时";
        if (q.contains("期中成绩") || q.contains("期中考试") || q.contains("期中分")) return "期中";
        if (q.contains("实验成绩") || q.contains("实验分") || q.contains("实验得分")) return "实验";
        if (q.contains("作业成绩") || q.contains("作业分") || q.contains("作业得分")) return "作业";
        if (q.contains("期末成绩") || q.contains("期末分") || q.contains("期末得分") || q.contains("期末考")) return "期末";
        if (q.contains("总评") || q.contains("成绩")) {
            // "我的成绩是多少" has no more specific target; default to overall score.
            return "总评";
        }
        return null;
    }

    /** Topic key used when grouping natural-language statements. */
    static String statementTopicKey(String sentence) {
        String s = TextTerms.normalize(sentence);
        if (s.contains("总评") || s.contains("总成绩") || s.contains("综合成绩") || s.contains("总分")
                || s.contains("成绩构成") || s.contains("成绩组成") || s.contains("考核构成") || s.contains("总评构成")) {
            return "总评";
        }
        if (s.contains("期末")) return "总评";
        if (s.contains("过程")) return "过程";
        if (s.contains("平时")) return "平时";
        if (s.contains("实验") || s.contains("作业")) return "过程";
        return null;
    }

    // ------------------------------------------------------------------ question inputs

    private static final Pattern INPUT = Pattern.compile(
            "(实验|作业|期末|平时|过程|期中)(?:考核|考试|成绩|分数|得分)?\\s*(?:成绩|分数)?\\s*"
                    + "(?:是|为|有|考了|考|得了|得|拿到|拿了|拿|：|:|=|＝)?\\s*(\\d{1,3}(?:\\.\\d+)?)\\s*(分)?");

    /**
     * Parses student-provided scores from a question. Accepts "实验 85 分、作业 90 分、期末 88 分"
     * and the "实验、作业、期末分别是 85、90、88 分" form. Values outside 0..100 or followed by
     * a non-score unit (e.g. "3 个实验") are ignored.
     */
    public static Map<String, BigDecimal> parseInputs(String question) {
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        if (question == null || question.isBlank()) return out;
        Set<String> labelsInOrder = new LinkedHashSet<>();
        Matcher lm = Pattern.compile("(实验|作业|期末|平时|过程|期中)").matcher(question);
        while (lm.find()) labelsInOrder.add(lm.group(1));
        if (question.contains("分别") && labelsInOrder.size() >= 2) {
            List<BigDecimal> nums = new ArrayList<>();
            int idx = question.indexOf("分别");
            String after = question.substring(idx + 2);
            Matcher nm = Pattern.compile("(\\d{1,3}(?:\\.\\d+)?)").matcher(after);
            while (nm.find()) {
                int end = nm.end();
                String tail = after.substring(end, Math.min(after.length(), end + 2)).strip();
                if (tail.startsWith("%") || tail.startsWith("％") || tail.startsWith("个") || tail.startsWith("门")
                        || tail.startsWith("章") || tail.startsWith("页") || tail.startsWith("周") || tail.startsWith("天")
                        || tail.startsWith("次") || tail.startsWith("年") || tail.startsWith("月") || tail.startsWith("日")) {
                    continue;
                }
                BigDecimal v = new BigDecimal(nm.group(1));
                if (v.compareTo(BigDecimal.ZERO) < 0 || v.compareTo(HUNDRED) > 0) continue;
                nums.add(v);
            }
            if (nums.size() >= labelsInOrder.size()) {
                int i = 0;
                for (String label : labelsInOrder) out.put(label, nums.get(i++));
            }
        }
        Matcher m = INPUT.matcher(question);
        while (m.find()) {
            String label = m.group(1);
            BigDecimal value;
            try {
                value = new BigDecimal(m.group(2));
            } catch (NumberFormatException e) {
                continue;
            }
            if (value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(HUNDRED) > 0) continue;
            int end = m.end();
            String tail = question.substring(end, Math.min(question.length(), end + 2)).strip();
            if (tail.startsWith("%") || tail.startsWith("％") || tail.startsWith("个") || tail.startsWith("门")
                    || tail.startsWith("章") || tail.startsWith("页") || tail.startsWith("周") || tail.startsWith("天")
                    || tail.startsWith("次") || tail.startsWith("年") || tail.startsWith("月") || tail.startsWith("日")) {
                continue;
            }
            out.putIfAbsent(label, value);
        }
        return out;
    }

    /** Personal ("我的/我") + score-related question pattern used for clarification. */
    public static boolean isPersonalScoreQuestion(String question) {
        if (question == null) return false;
        if (!question.contains("我") && !question.contains("本人") && !question.contains("俺")) return false;
        if (question.replace("我们", "").replace("我国", "").indexOf('我') < 0 && !question.contains("本人") && !question.contains("俺")) {
            return false;
        }
        String q = question;
        return q.contains("总评") || q.contains("总成绩") || q.contains("成绩") || q.contains("多少")
                || q.contains("能过") || q.contains("及格") || q.contains("怎么算") || q.contains("如何算")
                || q.contains("计算") || q.contains("得分") || q.contains("分数") || q.contains("几分")
                || q.contains("能拿") || q.contains("过不过") || q.contains("挂科");
    }

    // ------------------------------------------------------------------ internals

    private static List<String> sentences(String text) {
        List<String> out = new ArrayList<>();
        String clean = text.replace("\r\n", "\n").replace('\r', '\n');
        for (String piece : SENTENCE.split(clean)) {
            String t = piece.strip();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static List<RawEquation> rawEquations(String sentence) {
        List<RawEquation> out = new ArrayList<>();
        List<Integer> positions = new ArrayList<>();
        for (int i = 0; i < sentence.length(); i++) {
            char c = sentence.charAt(i);
            if (c == '=' || c == '＝') positions.add(i);
        }
        if (positions.isEmpty()) return out;
        for (int k = 0; k < positions.size(); k++) {
            int eq = positions.get(k);
            int start = eq - 1;
            while (start >= 0) {
                char c = sentence.charAt(start);
                if (c == '=' || c == '＝' || c == '，' || c == ',' || c == '。' || c == '；' || c == ';' || c == '\n') break;
                start--;
            }
            String lhs = sentence.substring(start + 1, eq).strip();
            int nextEq = k + 1 < positions.size() ? positions.get(k + 1) : -1;
            int end;
            if (nextEq >= 0) {
                int comma = -1;
                for (int i = nextEq - 1; i > eq; i--) {
                    char c = sentence.charAt(i);
                    if (c == '，' || c == ',') { comma = i; break; }
                }
                end = comma >= 0 ? comma : nextEq;
            } else {
                end = sentence.length();
            }
            String rhs = sentence.substring(eq + 1, end).strip();
            String quote = sentence.substring(start + 1, end).strip();
            RawEquation re = new RawEquation();
            re.lhs = cleanLhs(lhs);
            re.rhs = rhs;
            re.quote = quote;
            re.targetKey = canonicalKey(lhs);
            re.terms = parseTerms(rhs);
            BigDecimal total = BigDecimal.ZERO;
            for (Term t : re.terms) total = total.add(t.weight());
            re.complete = !re.terms.isEmpty() && total.subtract(HUNDRED).abs().compareTo(BigDecimal.ONE) <= 0;
            out.add(re);
        }
        return out;
    }

    private static String cleanLhs(String lhs) {
        String s = lhs.strip();
        for (String prefix : List.of("其中", "并且", "且", "而", "另外", "同时")) {
            if (s.startsWith(prefix)) s = s.substring(prefix.length()).strip();
        }
        return s;
    }

    private static List<Term> parseTerms(String rhs) {
        List<Term> terms = new ArrayList<>();
        if (rhs == null || rhs.isBlank()) return terms;
        String normalized = rhs.replace('＋', '+');
        List<String> pieces = new ArrayList<>();
        for (String p : normalized.split("\\+")) pieces.add(p);
        List<String> expanded = new ArrayList<>();
        for (String p : pieces) {
            if (countPct(p) > 1) {
                for (String sub : p.split("[、,，和与]")) if (countPct(sub) == 1) expanded.add(sub);
            } else {
                expanded.add(p);
            }
        }
        for (String piece : expanded) {
            Matcher pm = PCT.matcher(piece);
            if (!pm.find()) continue;
            BigDecimal weight = new BigDecimal(pm.group(1));
            String labelRaw = piece.substring(0, pm.start()) + " " + piece.substring(pm.end());
            String key = labelFromTerm(labelRaw);
            if (key == null) continue;
            terms.add(new Term(key, display(key), weight));
        }
        return terms;
    }

    private static int countPct(String s) {
        Matcher m = PCT.matcher(s);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    private static String labelFromTerm(String term) {
        if (term == null) return null;
        String s = term;
        // 1) prefer a known alias that appears in the term
        String best = null;
        int bestLen = 0;
        for (String alias : ALIASES) {
            if (s.contains(alias) && alias.length() > bestLen) {
                best = alias;
                bestLen = alias.length();
            }
        }
        if (best != null) return canonicalKey(best);
        // 2) generic label: strip operators, digits, weights and filler words
        String cleaned = s.replaceAll("[0-9.%％×*xX\\s()（）\\[\\]【】+＋，,、：:=]", "")
                .replaceAll("成绩|分数|得分|权重|比例|占比|占|为|是|的|其中", "").strip();
        if (cleaned.isEmpty()) return null;
        String ck = canonicalKey(cleaned);
        if (ck != null) return ck;
        if (cleaned.codePointCount(0, cleaned.length()) > 8) return null;
        return cleaned;
    }

    private static Map<String, BigDecimal> extractLabels(String sentence, List<int[]> spans,
                                                        List<BigDecimal> pcts, Set<String> ignore) {
        Map<String, BigDecimal> labels = new LinkedHashMap<>();
        for (int i = 0; i < spans.size(); i++) {
            String key = labelNear(sentence, spans.get(i)[0], spans.get(i)[1], ignore);
            if (key == null || labels.containsKey(key)) return new LinkedHashMap<>();
            labels.put(key, pcts.get(i));
        }
        // Only trust fully labelled statements for label comparisons.
        return labels.size() == spans.size() ? labels : new LinkedHashMap<>();
    }

    /** Closest known assessment alias before (preferred) or after a percentage. */
    static String labelNear(String text, int start, int end, Set<String> ignore) {
        for (int i = start - 1; i >= Math.max(0, start - 28); i--) {
            for (String alias : ALIASES) {
                if (text.startsWith(alias, i)) {
                    String key = canonicalKey(alias);
                    if (key != null && (ignore == null || !ignore.contains(key))) return key;
                }
            }
        }
        for (int i = end; i < Math.min(text.length(), end + 16); i++) {
            for (String alias : ALIASES) {
                if (text.startsWith(alias, i)) {
                    String key = canonicalKey(alias);
                    if (key != null && (ignore == null || !ignore.contains(key))) return key;
                }
            }
        }
        return null;
    }

    static boolean sumsToHundred(List<BigDecimal> pcts) {
        BigDecimal total = BigDecimal.ZERO;
        for (BigDecimal p : pcts) total = total.add(p);
        return total.subtract(HUNDRED).abs().compareTo(BigDecimal.ONE) <= 0;
    }

    public static String fmt(BigDecimal value) {
        if (value == null) return "";
        BigDecimal v = value.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros();
        if (v.scale() < 0) v = v.setScale(0);
        return v.toPlainString();
    }
}
