package cn.icla.ai;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic detection of conflicting score-weight rules across different materials.
 *
 * <p>Only percentages near "总评 / 过程考核 / 成绩构成" topics are considered. Two evidence
 * chunks from <em>different materials</em> conflict when they state the same topic with a
 * different percentage multiset (40/60 vs 50/50), or when the same numbers are attached to
 * different assessment items. Different topics (总评 vs 过程考核) are not conflicts; they are
 * complementary formulas. A single material never conflicts with itself.</p>
 */
public final class WeightConflictDetector {
    public record Side(StudyModels.Evidence evidence, String quote, List<String> weights, String labelText) {}

    public record Group(String topic, Side left, Side right) {}

    private record Span(String topic, List<BigDecimal> pcts, Map<String, BigDecimal> labels,
                        String quote, StudyModels.Evidence evidence) {}

    private static final List<String> GRADING_WORDS = List.of(
            "总评", "总成绩", "综合成绩", "总分", "过程考核", "过程成绩", "成绩构成", "成绩组成", "考核构成",
            "权重", "占比", "比例", "成绩", "分数", "考核", "评分", "怎么算", "如何算", "计算", "得分");

    public List<Group> detect(String question, List<StudyModels.Evidence> evidence) {
        if (question == null || evidence == null || evidence.size() < 2) return List.of();
        if (GRADING_WORDS.stream().noneMatch(question::contains)) return List.of();

        // Material order follows the retrieval evidence order (deterministic).
        Map<String, List<Span>> spansByTopic = new LinkedHashMap<>();
        Map<String, StudyModels.Evidence> firstEvidence = new LinkedHashMap<>();
        List<FormulaParser.Equation> allEquations = new ArrayList<>();

        for (StudyModels.Evidence ev : evidence) {
            if (ev == null || ev.text() == null || ev.text().isBlank()) continue;
            firstEvidence.putIfAbsent(ev.materialId(), ev);
            for (FormulaParser.Equation eq : FormulaParser.completeEquations(ev.text())) {
                allEquations.add(eq);
                List<BigDecimal> pcts = new ArrayList<>();
                Map<String, BigDecimal> labels = new LinkedHashMap<>();
                for (FormulaParser.Term t : eq.terms()) {
                    pcts.add(t.weight());
                    labels.put(t.key(), t.weight());
                }
                spansByTopic.computeIfAbsent(eq.topic(), k -> new ArrayList<>())
                        .add(new Span(eq.topic(), pcts, labels, eq.quote(), ev));
            }
            for (FormulaParser.WeightStatement st : FormulaParser.weightStatements(ev.text())) {
                spansByTopic.computeIfAbsent(st.topic(), k -> new ArrayList<>())
                        .add(new Span(st.topic(), st.percents(), st.labels(), st.quote(), ev));
            }
        }
        if (spansByTopic.isEmpty()) return List.of();

        Set<String> relevantTopics = relevantTopics(question, allEquations, spansByTopic.keySet());
        List<Group> out = new ArrayList<>();
        for (Map.Entry<String, List<Span>> e : spansByTopic.entrySet()) {
            String topic = e.getKey();
            if (relevantTopics != null && !relevantTopics.contains(topic)) continue;
            List<Span> spans = e.getValue();
            List<String> materials = new ArrayList<>();
            for (Span s : spans) if (!materials.contains(s.evidence().materialId())) materials.add(s.evidence().materialId());
            if (materials.size() < 2) continue;
            outer:
            for (int i = 0; i < materials.size(); i++) {
                for (int j = i + 1; j < materials.size(); j++) {
                    Span a = firstSpan(spans, materials.get(i));
                    Span b = firstSpan(spans, materials.get(j));
                    if (a == null || b == null) continue;
                    if (conflict(a, b)) {
                        out.add(new Group(topic,
                                new Side(a.evidence(), a.quote(), weightTexts(a), labelText(a.labels())),
                                new Side(b.evidence(), b.quote(), weightTexts(b), labelText(b.labels()))));
                        break outer;
                    }
                }
            }
            if (out.size() >= 4) break;
        }
        return out;
    }

    private static Span firstSpan(List<Span> spans, String materialId) {
        for (Span s : spans) if (materialId.equals(s.evidence().materialId())) return s;
        return null;
    }

    private static boolean conflict(Span a, Span b) {
        if (!multiset(a.pcts()).equals(multiset(b.pcts()))) return true;
        // Same numbers: only a conflict when both sides attach them to different items.
        if (!a.labels().isEmpty() && !b.labels().isEmpty()) {
            if (!a.labels().keySet().equals(b.labels().keySet())) return true;
            for (String key : a.labels().keySet()) {
                if (a.labels().get(key).compareTo(b.labels().get(key)) != 0) return true;
            }
        }
        return false;
    }

    private static List<String> multiset(List<BigDecimal> pcts) {
        List<String> out = new ArrayList<>();
        for (BigDecimal p : pcts) out.add(FormulaParser.fmt(p));
        out.sort(Comparator.naturalOrder());
        return out;
    }

    private static List<String> weightTexts(Span s) {
        List<String> out = new ArrayList<>();
        for (BigDecimal p : s.pcts()) out.add(FormulaParser.fmt(p) + "%");
        return out;
    }

    private static String labelText(Map<String, BigDecimal> labels) {
        if (labels == null || labels.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, BigDecimal> e : labels.entrySet()) {
            if (sb.length() > 0) sb.append("、");
            sb.append(FormulaParser.display(e.getKey())).append(" ").append(FormulaParser.fmt(e.getValue())).append("%");
        }
        return sb.toString();
    }

    /**
     * Topics that matter for the asked quantity: the target itself, its dependency formulas, and
     * the components referenced by those formulas. If the target cannot be matched to any formula,
     * every detected topic is considered.
     */
    private static Set<String> relevantTopics(String question, List<FormulaParser.Equation> equations, Set<String> detectedTopics) {
        String target = FormulaParser.detectQuestionTarget(question);
        if (target == null) return null; // unknown target -> all detected conflicts apply
        boolean targetHasFormula = equations.stream().anyMatch(e -> target.equals(e.targetKey()));
        if (!targetHasFormula) return null;
        Set<String> keys = new LinkedHashSet<>();
        Set<String> topics = new LinkedHashSet<>();
        keys.add(target);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (FormulaParser.Equation e : equations) {
                if (!keys.contains(e.targetKey())) continue;
                if (topics.add(e.topic())) changed = true;
                for (FormulaParser.Term t : e.terms()) {
                    if (keys.add(t.key())) changed = true;
                    if (detectedTopics.contains(FormulaParser.topicOf(t.key()))) {
                        if (topics.add(FormulaParser.topicOf(t.key()))) changed = true;
                    }
                }
            }
        }
        return topics;
    }
}
