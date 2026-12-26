package cn.icla.ai;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Local deterministic study engine: no network, no model, no external dependency.
 *
 * <p>Pipeline: (1) split the question into coverage points; (2) detect conflicting weight rules
 * across different materials; (3) run deterministic score calculation when the question supplies
 * inputs and the evidence contains parseable formulas; (4) ask for clarification when personal
 * score inputs are missing; otherwise (5) build an extractive answer from the most relevant
 * evidence sentences, attaching one citation per used evidence. Short templates are used for
 * insufficient evidence and clarification.</p>
 *
 * <p>Result types: GROUNDED, PARTIALLY_GROUNDED, INSUFFICIENT_EVIDENCE, NEEDS_CLARIFICATION,
 * CONFLICTING_SOURCES. The worker runs {@link CitationValidator} before persisting anything.</p>
 */
@Component
public class LocalStudyEngine implements StudyEngine {
    private static final String DECL = StudyModels.AI_DECLARATION;
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final int MAX_CITATIONS = 4;

    private final QueryPlanner planner = new QueryPlanner();
    private final WeightConflictDetector conflictDetector = new WeightConflictDetector();

    // ------------------------------------------------------------------ planning

    @Override
    public StudyModels.StudyPlan plan(String question, List<String> priorVisibleQuestions, int maxSubqueries) {
        return planner.plan(question, priorVisibleQuestions, maxSubqueries);
    }

    // ------------------------------------------------------------------ main entry

    @Override
    public StudyModels.EngineAnswer answer(String question, List<StudyModels.Evidence> evidence,
                                           StudyModels.StudyPlan plan) {
        String q = question == null ? "" : question.strip();
        List<StudyModels.Evidence> list = evidence == null ? List.of()
                : evidence.stream().filter(Objects::nonNull).toList();

        Map<String, Object> analysis = new LinkedHashMap<>();
        analysis.put("plan", planMap(plan));
        analysis.put("decision", null);
        analysis.put("missingPoints", new ArrayList<String>());
        analysis.put("clarification", null);
        analysis.put("conflictGroups", new ArrayList<>());
        analysis.put("evidenceToUse", new ArrayList<String>());
        analysis.put("mode", null);
        analysis.put("calculation", null);

        // 1. No evidence at all.
        if (list.isEmpty()) {
            return insufficient(analysis, List.of("课程资料中未找到与该问题直接相关的依据"), "NO_EVIDENCE", q);
        }

        // 2. Point coverage (also our relevance gate: unrelated evidence covers no point).
        List<Coverage> coverage = cover(q, list);
        analysis.put("coverage", coverageMaps(coverage));
        long coveredCount = coverage.stream().filter(Coverage::covered).count();
        if (coveredCount == 0) {
            return insufficient(analysis, List.of("课程资料中未找到与该问题直接相关的依据"), "NO_COVERAGE", q);
        }

        // 3. Conflicting weight rules across different materials.
        List<WeightConflictDetector.Group> conflicts = conflictDetector.detect(q, list);
        if (!conflicts.isEmpty()) {
            return conflictAnswer(analysis, conflicts);
        }

        // 4. Calculation / clarification.
        Map<String, BigDecimal> inputs = FormulaParser.parseInputs(q);
        boolean personal = FormulaParser.isPersonalScoreQuestion(q);
        String target = FormulaParser.detectQuestionTarget(q);
        List<BoundFormula> formulas = boundFormulas(list);

        if (personal && inputs.isEmpty()) {
            List<String> required = requiredInputs(target, formulas);
            return clarificationAnswer(analysis, target, required);
        }
        if (target != null && !inputs.isEmpty()) {
            boolean hasTargetFormula = formulas.stream().anyMatch(f -> target.equals(f.eq().targetKey()));
            if (!hasTargetFormula) {
                return insufficient(analysis,
                        List.of("缺少「" + FormulaParser.display(target) + "」的计算公式（权重依据）"),
                        "FORMULA_MISSING", q);
            }
            CalcSolution solution = solve(target, inputs, formulas);
            if (solution.success()) {
                return calculationAnswer(analysis, target, inputs, solution);
            }
            if (!solution.missingInputs().isEmpty()) {
                List<String> required = new ArrayList<>();
                for (String key : solution.missingInputs()) required.add(FormulaParser.display(key));
                return clarificationAnswer(analysis, target, required);
            }
            return insufficient(analysis,
                    List.of("缺少「" + FormulaParser.display(target) + "」的计算公式（权重依据）"),
                    "FORMULA_INCOMPLETE", q);
        }

        // 5. Extractive grounded / partially grounded answer.
        return extractiveAnswer(analysis, q, list, coverage);
    }

    // ------------------------------------------------------------------ templates: insufficient

    private StudyModels.EngineAnswer insufficient(Map<String, Object> analysis, List<String> missingPoints,
                                                  String reason, String question) {
        analysis.put("decision", StudyModels.ResultType.INSUFFICIENT_EVIDENCE.name());
        analysis.put("mode", "TEMPLATE");
        analysis.put("missingPoints", new ArrayList<>(missingPoints));
        analysis.put("shortReason", reason);
        analysis.put("evidenceToUse", new ArrayList<String>());

        StringBuilder md = new StringBuilder();
        md.append("现有课程资料不足以回答该问题。\n\n");
        md.append("**资料缺口**：\n");
        for (String mp : missingPoints) {
            md.append("- ").append(safeInline(mp)).append("\n");
        }
        md.append("\n**建议**：请尝试换一种问法、补充具体条件，或向任课教师确认是否有尚未发布的资料。\n\n");
        md.append(DECL);
        return new StudyModels.EngineAnswer(StudyModels.ResultType.INSUFFICIENT_EVIDENCE, md.toString(),
                new ArrayList<>(missingPoints), null, List.of(), false, analysis);
    }

    // ------------------------------------------------------------------ templates: clarification

    private StudyModels.EngineAnswer clarificationAnswer(Map<String, Object> analysis, String target,
                                                         List<String> requiredDisplay) {
        List<String> required = new ArrayList<>(requiredDisplay);
        if (required.isEmpty()) required.addAll(List.of("实验成绩", "作业成绩", "期末成绩"));
        String targetDisplay = target == null ? null : FormulaParser.display(target);
        String clarification = "请补充以下成绩后重新提问：" + String.join("、", required) + "。";
        if (targetDisplay != null) {
            clarification += "缺少这些数值时无法计算" + targetDisplay + "。";
        } else {
            clarification += "缺少这些数值时无法给出确定结果。";
        }

        analysis.put("decision", StudyModels.ResultType.NEEDS_CLARIFICATION.name());
        analysis.put("mode", "CLARIFICATION");
        analysis.put("missingPoints", new ArrayList<>(required));
        analysis.put("clarification", clarification);
        analysis.put("evidenceToUse", new ArrayList<String>());

        StringBuilder md = new StringBuilder();
        if (targetDisplay != null) {
            md.append("要计算").append(targetDisplay).append("，还需要你补充以下成绩信息：\n\n");
        } else {
            md.append("要给出确定结果，还需要你补充以下成绩信息：\n\n");
        }
        for (String r : required) md.append("- ").append(safeInline(r)).append("\n");
        md.append("\n请补充上述成绩后重新提问；在缺少这些数值的情况下，无法给出确定结果。\n\n");
        md.append(DECL);
        return new StudyModels.EngineAnswer(StudyModels.ResultType.NEEDS_CLARIFICATION, md.toString(),
                new ArrayList<>(required), clarification, List.of(), false, analysis);
    }

    // ------------------------------------------------------------------ extractive / partial

    private StudyModels.EngineAnswer extractiveAnswer(Map<String, Object> analysis, String q,
                                                      List<StudyModels.Evidence> list,
                                                      List<Coverage> coverage) {
        List<String> coveredPoints = new ArrayList<>();
        List<String> missingPoints = new ArrayList<>();
        for (Coverage c : coverage) {
            if (c.covered()) coveredPoints.add(c.point());
            else missingPoints.add(c.cleaned());
        }
        boolean partial = !missingPoints.isEmpty();

        String focusText = q + " " + String.join(" ", coveredPoints);
        Set<String> focus = TextTerms.contentTerms(focusText);
        Set<String> coverTerms = new LinkedHashSet<>();
        for (String p : coveredPoints) coverTerms.addAll(coverageTerms(p));

        List<ScoredEvidence> candidates = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            StudyModels.Evidence e = list.get(i);
            String hay = e.text() + " " + e.materialTitle();
            int score = TextTerms.matchedCountSet(focus, TextTerms.contentTerms(hay));
            int coverScore = coverTerms.isEmpty() ? 1 : TextTerms.matchedCountSet(coverTerms, TextTerms.contentTerms(hay));
            if (score > 0 && coverScore > 0) candidates.add(new ScoredEvidence(i, e, score));
        }
        candidates.sort(Comparator.comparingInt(ScoredEvidence::score).reversed()
                .thenComparing(Comparator.comparingDouble((ScoredEvidence s) -> s.evidence().score()).reversed())
                .thenComparingInt(s -> s.evidence().chunkNo())
                .thenComparingInt(ScoredEvidence::index));
        if (candidates.isEmpty()) {
            // Fallback: any evidence that covers at least one covered point.
            for (int i = 0; i < list.size(); i++) {
                StudyModels.Evidence e = list.get(i);
                if (TextTerms.matchedCountSet(coverTerms, TextTerms.contentTerms(e.text() + " " + e.materialTitle())) > 0) {
                    candidates.add(new ScoredEvidence(i, e, 1));
                }
            }
        }
        if (candidates.isEmpty()) {
            return insufficient(analysis, List.of("课程资料中未找到与该问题直接相关的依据"), "NO_CANDIDATE", q);
        }

        Citations citations = new Citations();
        StringBuilder body = new StringBuilder();
        int used = 0;
        for (ScoredEvidence c : candidates) {
            if (used >= MAX_CITATIONS) break;
            String excerpt = pickExcerpt(c.evidence(), focus);
            if (excerpt.isEmpty()) continue;
            int ref = citations.refFor(c.evidence());
            appendBullet(body, c.evidence(), excerpt, ref);
            used++;
        }
        if (used == 0) {
            return insufficient(analysis, List.of("课程资料中未找到与该问题直接相关的依据"), "NO_EXCERPT", q);
        }

        StringBuilder md = new StringBuilder();
        md.append(partial ? "依据课程资料，就有依据的部分回答如下：\n\n" : "依据课程资料，回答如下：\n\n");
        md.append(body);
        if (partial) {
            md.append("\n**资料未覆盖的部分**：\n");
            for (String mp : missingPoints) {
                md.append("- 关于「").append(safeInline(mp)).append("」：现有课程资料未提供充分依据。\n");
            }
        }
        md.append("\n").append(DECL);

        StudyModels.ResultType type = partial ? StudyModels.ResultType.PARTIALLY_GROUNDED
                : StudyModels.ResultType.GROUNDED;
        analysis.put("decision", type.name());
        analysis.put("mode", "EXTRACTIVE");
        analysis.put("missingPoints", new ArrayList<>(missingPoints));
        analysis.put("evidenceToUse", citations.chunkIds());
        analysis.put("claimsDraft", used);
        return new StudyModels.EngineAnswer(type, md.toString(), new ArrayList<>(missingPoints), null,
                citations.list(), false, analysis);
    }

    private void appendBullet(StringBuilder sb, StudyModels.Evidence e, String excerpt, int ref) {
        sb.append("- 【《").append(safeInline(e.materialTitle())).append("》");
        if (e.locatorLabel() != null && !e.locatorLabel().isBlank()) {
            sb.append("·").append(safeInline(e.locatorLabel()));
        }
        sb.append("】").append(excerpt).append(" [").append(ref).append("]\n");
    }

    private String pickExcerpt(StudyModels.Evidence e, Set<String> focus) {
        // Chunks preserve Markdown section headings for retrieval/preview, e.g.
        // "## 三次握手的序列号示例\n正文……". Headings must not leak into an extractive claim:
        // a heading has no sentence-final punctuation and would be glued to the next sentence,
        // making the deterministic verbatim-support check impossible. The bullet prefix already
        // carries the material title and locator, so drop heading lines here.
        String text = e.text() == null ? "" : e.text().strip();
        text = text.replaceAll("(?m)^#{1,6}\\s+.*$", "").strip();
        if (text.isEmpty()) return "";
        List<String> sents = TextTerms.sentences(text);
        if (sents.isEmpty()) sents = List.of(text);
        List<Integer> order = new ArrayList<>();
        int[] scores = new int[sents.size()];
        for (int i = 0; i < sents.size(); i++) {
            scores[i] = TextTerms.matchedCountSet(focus, TextTerms.contentTerms(sents.get(i)));
            order.add(i);
        }
        order.sort((a, b) -> {
            int c = Integer.compare(scores[b], scores[a]);
            return c != 0 ? c : Integer.compare(a, b);
        });
        List<Integer> chosen = new ArrayList<>();
        for (Integer idx : order) {
            if (chosen.size() >= 2) break;
            if (scores[idx] > 0) chosen.add(idx);
        }
        if (chosen.isEmpty()) chosen.add(0);
        chosen.sort(Integer::compareTo);
        StringBuilder sb = new StringBuilder();
        for (Integer idx : chosen) {
            if (TextTerms.cpLength(sb.toString()) >= 300) break;
            sb.append(sents.get(idx));
        }
        String excerpt = sb.toString().strip();
        if (TextTerms.cpLength(excerpt) > 300) excerpt = TextTerms.truncateCp(excerpt, 300) + "…";
        return safeInline(excerpt);
    }

    // ------------------------------------------------------------------ conflict answer

    private StudyModels.EngineAnswer conflictAnswer(Map<String, Object> analysis,
                                                    List<WeightConflictDetector.Group> groups) {
        Citations citations = new Citations();
        List<Map<String, Object>> groupMaps = new ArrayList<>();
        List<WeightConflictDetector.Side> ordered = new ArrayList<>();
        for (WeightConflictDetector.Group g : groups) {
            for (WeightConflictDetector.Side s : List.of(g.left(), g.right())) {
                boolean seen = ordered.stream().anyMatch(o -> o.evidence().chunkId().equals(s.evidence().chunkId())
                        && Objects.equals(o.quote(), s.quote()));
                if (!seen) ordered.add(s);
            }
        }
        for (WeightConflictDetector.Side s : ordered) citations.refFor(s.evidence());

        for (WeightConflictDetector.Group g : groups) {
            Map<String, Object> gm = new LinkedHashMap<>();
            gm.put("topic", g.topic());
            gm.put("left", sideMap(g.left(), citations));
            gm.put("right", sideMap(g.right(), citations));
            groupMaps.add(gm);
        }

        StringBuilder body = new StringBuilder();
        for (WeightConflictDetector.Side s : ordered) {
            int ref = citations.refFor(s.evidence());
            appendBullet(body, s.evidence(), safeInline(s.quote()), ref);
        }

        StringBuilder md = new StringBuilder();
        md.append("**资料之间存在不一致**：不同课程资料对同一考核项的权重表述不同。以下并列各方原文，本回答不作裁决。\n\n");
        md.append(body);
        md.append("\n**差异**：上述资料对同一考核项的权重表述不一致（原文见上列引用）。\n\n");
        md.append("请以任课教师确认的正式口径为准，本回答不擅自选择其中一方。\n\n");
        md.append(DECL);

        analysis.put("decision", StudyModels.ResultType.CONFLICTING_SOURCES.name());
        analysis.put("mode", "CONFLICT");
        analysis.put("missingPoints", new ArrayList<String>());
        analysis.put("conflictGroups", groupMaps);
        analysis.put("evidenceToUse", citations.chunkIds());
        return new StudyModels.EngineAnswer(StudyModels.ResultType.CONFLICTING_SOURCES, md.toString(),
                new ArrayList<>(), null, citations.list(), false, analysis);
    }

    private Map<String, Object> sideMap(WeightConflictDetector.Side s, Citations citations) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("chunkId", s.evidence().chunkId());
        m.put("materialId", s.evidence().materialId());
        m.put("title", s.evidence().materialTitle());
        m.put("locatorLabel", s.evidence().locatorLabel());
        m.put("quote", s.quote());
        m.put("weights", s.weights());
        m.put("labels", s.labelText());
        m.put("refNo", citations.refFor(s.evidence()));
        return m;
    }

    // ------------------------------------------------------------------ calculation

    private record BoundFormula(FormulaParser.Equation eq, StudyModels.Evidence evidence) {}

    private record CalcStep(String targetKey, BoundFormula formula, List<BigDecimal> termValues, BigDecimal result) {}

    private record CalcSolution(boolean success, String targetKey, BigDecimal result,
                                List<String> usedInputs, List<CalcStep> steps, List<String> missingInputs) {}

    private static final class CalcSolver {
        private final Map<String, BigDecimal> inputs;
        private final List<BoundFormula> formulas;
        private final Map<String, BigDecimal> values = new LinkedHashMap<>();
        private final List<String> usedInputs = new ArrayList<>();
        private final List<CalcStep> steps = new ArrayList<>();
        private final List<String> missingInputs = new ArrayList<>();
        private final Set<String> visiting = new HashSet<>();

        CalcSolver(Map<String, BigDecimal> inputs, List<BoundFormula> formulas) {
            this.inputs = inputs;
            this.formulas = formulas;
        }

        BoundFormula formulaFor(String key) {
            for (BoundFormula f : formulas) if (key.equals(f.eq().targetKey())) return f;
            return null;
        }

        BigDecimal eval(String key) {
            if (values.containsKey(key)) return values.get(key);
            if (inputs.containsKey(key)) {
                BigDecimal v = inputs.get(key);
                if (!usedInputs.contains(key)) usedInputs.add(key);
                values.put(key, v);
                return v;
            }
            if (!visiting.add(key)) return null; // circular definition -> fall back
            BoundFormula f = formulaFor(key);
            if (f == null) {
                visiting.remove(key);
                if (!missingInputs.contains(key)) missingInputs.add(key);
                return null;
            }
            List<BigDecimal> vals = new ArrayList<>();
            for (FormulaParser.Term term : f.eq().terms()) {
                BigDecimal v = eval(term.key());
                if (v == null) {
                    visiting.remove(key);
                    return null;
                }
                vals.add(v);
            }
            visiting.remove(key);
            BigDecimal total = BigDecimal.ZERO;
            for (int i = 0; i < f.eq().terms().size(); i++) {
                total = total.add(f.eq().terms().get(i).weight().multiply(vals.get(i)));
            }
            total = total.divide(HUNDRED, 4, RoundingMode.HALF_UP).stripTrailingZeros();
            values.put(key, total);
            steps.add(new CalcStep(key, f, vals, total));
            return total;
        }
    }

    private CalcSolution solve(String target, Map<String, BigDecimal> inputs, List<BoundFormula> formulas) {
        CalcSolver solver = new CalcSolver(inputs, formulas);
        BigDecimal result = solver.eval(target);
        if (result != null) {
            return new CalcSolution(true, target, result, new ArrayList<>(solver.usedInputs),
                    new ArrayList<>(solver.steps), List.of());
        }
        return new CalcSolution(false, target, null, new ArrayList<>(solver.usedInputs),
                List.of(), new ArrayList<>(solver.missingInputs));
    }

    private StudyModels.EngineAnswer calculationAnswer(Map<String, Object> analysis, String target,
                                                       Map<String, BigDecimal> inputs, CalcSolution solution) {
        Citations citations = new Citations();
        BigDecimal result = solution.result();
        String targetDisplay = FormulaParser.display(target);

        StringBuilder md = new StringBuilder();
        md.append("**输入**：");
        List<Map<String, Object>> inputMaps = new ArrayList<>();
        for (int i = 0; i < solution.usedInputs().size(); i++) {
            String key = solution.usedInputs().get(i);
            BigDecimal value = inputs.get(key);
            if (i > 0) md.append("；");
            md.append(key).append(" ").append(FormulaParser.fmt(value)).append(" 分（来自提问）");
            Map<String, Object> im = new LinkedHashMap<>();
            im.put("key", key);
            im.put("display", FormulaParser.display(key));
            im.put("value", FormulaParser.fmt(value));
            inputMaps.add(im);
        }
        md.append("\n\n**计算步骤**：\n");

        List<Map<String, Object>> stepMaps = new ArrayList<>();
        int no = 1;
        for (CalcStep step : solution.steps()) {
            BoundFormula bf = step.formula();
            int ref = citations.refFor(bf.evidence());
            md.append(no++).append(". ").append(FormulaParser.display(step.targetKey())).append(" = ");
            for (int i = 0; i < bf.eq().terms().size(); i++) {
                if (i > 0) md.append(" + ");
                md.append(FormulaParser.display(bf.eq().terms().get(i).key()))
                        .append(" × ").append(FormulaParser.fmt(bf.eq().terms().get(i).weight())).append("%");
            }
            md.append(" = ");
            for (int i = 0; i < bf.eq().terms().size(); i++) {
                if (i > 0) md.append(" + ");
                md.append(FormulaParser.fmt(step.termValues().get(i)))
                        .append(" × ").append(FormulaParser.fmt(bf.eq().terms().get(i).weight())).append("%");
            }
            md.append(" = ").append(FormulaParser.fmt(step.result())).append(" 分 [").append(ref).append("]\n");

            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("targetKey", step.targetKey());
            sm.put("targetDisplay", FormulaParser.display(step.targetKey()));
            sm.put("result", FormulaParser.fmt(step.result()));
            sm.put("evidenceChunkId", bf.evidence().chunkId());
            sm.put("refNo", ref);
            sm.put("quote", bf.eq().quote());
            List<Map<String, Object>> termMaps = new ArrayList<>();
            List<String> termValues = new ArrayList<>();
            for (int i = 0; i < bf.eq().terms().size(); i++) {
                FormulaParser.Term term = bf.eq().terms().get(i);
                Map<String, Object> tm = new LinkedHashMap<>();
                tm.put("key", term.key());
                tm.put("display", term.display());
                tm.put("weight", FormulaParser.fmt(term.weight()));
                termMaps.add(tm);
                termValues.add(FormulaParser.fmt(step.termValues().get(i)));
            }
            sm.put("terms", termMaps);
            sm.put("termValues", termValues);
            stepMaps.add(sm);
        }
        md.append("\n**结果**：").append(targetDisplay).append("为 ").append(FormulaParser.fmt(result)).append(" 分。\n\n");
        md.append(DECL);

        Map<String, Object> calc = new LinkedHashMap<>();
        calc.put("targetKey", target);
        calc.put("targetDisplay", targetDisplay);
        calc.put("result", FormulaParser.fmt(result));
        calc.put("inputs", inputMaps);
        calc.put("steps", stepMaps);
        calc.put("verified", true);

        analysis.put("decision", StudyModels.ResultType.GROUNDED.name());
        analysis.put("mode", "CALCULATION");
        analysis.put("calculation", calc);
        analysis.put("missingPoints", new ArrayList<String>());
        analysis.put("evidenceToUse", citations.chunkIds());
        return new StudyModels.EngineAnswer(StudyModels.ResultType.GROUNDED, md.toString(),
                new ArrayList<>(), null, citations.list(), true, analysis);
    }

    /** Base inputs the user would need to supply for the target, following nested formulas. */
    private List<String> requiredInputs(String target, List<BoundFormula> formulas) {
        List<String> defaults = List.of("实验", "作业", "期末");
        if (target == null) return new ArrayList<>(defaults);
        boolean has = formulas.stream().anyMatch(f -> target.equals(f.eq().targetKey()));
        if (!has) return new ArrayList<>(defaults);
        LinkedHashSet<String> required = new LinkedHashSet<>();
        Set<String> visited = new HashSet<>();
        collectRequired(target, formulas, required, visited);
        if (required.isEmpty()) return new ArrayList<>(defaults);
        List<String> out = new ArrayList<>();
        for (String key : required) out.add(FormulaParser.display(key));
        return out;
    }

    private void collectRequired(String key, List<BoundFormula> formulas, Set<String> required, Set<String> visited) {
        if (!visited.add(key)) return;
        BoundFormula f = null;
        for (BoundFormula bf : formulas) if (key.equals(bf.eq().targetKey())) { f = bf; break; }
        if (f == null) {
            required.add(key);
            return;
        }
        for (FormulaParser.Term t : f.eq().terms()) collectRequired(t.key(), formulas, required, visited);
    }

    // ------------------------------------------------------------------ coverage helpers

    private record Coverage(String point, String cleaned, boolean covered, List<String> matchedTerms) {}

    private List<Coverage> cover(String q, List<StudyModels.Evidence> list) {
        List<String> points = splitPoints(q);
        Set<String> evTerms = new LinkedHashSet<>();
        for (StudyModels.Evidence e : list) {
            evTerms.addAll(TextTerms.contentTerms(e.text() + " " + e.materialTitle()));
        }
        List<Coverage> out = new ArrayList<>();
        for (String p : points) {
            String cleaned = cleanPoint(p);
            Set<String> ct = coverageTerms(p);
            if (ct.isEmpty()) {
                out.add(new Coverage(p, cleaned, true, List.of()));
                continue;
            }
            List<String> matched = new ArrayList<>();
            for (String t : ct) if (evTerms.contains(t)) matched.add(t);
            out.add(new Coverage(p, cleaned, !matched.isEmpty(), matched));
        }
        return out;
    }

    private List<Map<String, Object>> coverageMaps(List<Coverage> coverage) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Coverage c : coverage) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("point", c.cleaned());
            m.put("covered", c.covered());
            m.put("matchedTerms", c.matchedTerms());
            out.add(m);
        }
        return out;
    }

    /** Content terms used to decide coverage: multi-character terms when available (single CJK chars for 1-char points). */
    static Set<String> coverageTerms(String s) {
        Set<String> all = TextTerms.contentTerms(s);
        Set<String> strong = new LinkedHashSet<>();
        for (String t : all) if (TextTerms.cpLength(t) >= 2) strong.add(t);
        return strong.isEmpty() ? all : strong;
    }

    public static List<String> splitPoints(String q) {
        if (q == null || q.isBlank()) return List.of(q == null ? "" : q);
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        String noHePrev = "总温缓柔平调饱暖附唱应随共";
        String noYuPrev = "参赠给赋授相与交融待等";
        for (int i = 0; i < q.length(); i++) {
            char c = q.charAt(i);
            char prev = i > 0 ? q.charAt(i - 1) : ' ';
            char next = i + 1 < q.length() ? q.charAt(i + 1) : ' ';
            boolean delim = false;
            if (c == '、') {
                delim = true;
            } else if (c == '和') {
                if (noHePrev.indexOf(prev) < 0 && "平解尚谐蔼好".indexOf(next) < 0) delim = true;
            } else if (c == '与') {
                if (noYuPrev.indexOf(prev) < 0 && "其否会".indexOf(next) < 0) delim = true;
            } else if (c == '以' && next == '及') {
                delim = true;
                i++;
            }
            if (delim) {
                addPoint(parts, cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        addPoint(parts, cur.toString());
        return parts.size() >= 2 ? parts : List.of(q);
    }

    private static void addPoint(List<String> parts, String raw) {
        String s = raw == null ? "" : raw.strip();
        s = s.replaceAll("^[，,。.？?！!；;：:\\s]+", "").replaceAll("[，,。.？?！!；;：:\\s]+$", "");
        if (!s.isEmpty()) parts.add(s);
    }

    public static String cleanPoint(String point) {
        String s = point == null ? "" : point.strip();
        s = s.replaceAll("[，,。.？?！!；;：:\\s]+$", "");
        String[] suffixes = {"分别是怎么算的", "分别如何计算", "分别怎么算", "分别如何算", "分别是多少", "分别占多少",
                "分别是什么", "分别有哪些", "分别各占多少", "怎么算", "如何算", "是多少", "占多少", "是什么",
                "有哪些", "怎么样", "分别是", "分别占", "分别", "各占", "的区别", "的异同", "的差别", "的不同"};
        boolean changed = true;
        int guard = 0;
        while (changed && guard++ < 6) {
            changed = false;
            for (String suf : suffixes) {
                if (s.length() > suf.length() && s.endsWith(suf)) {
                    s = s.substring(0, s.length() - suf.length()).strip();
                    s = s.replaceAll("[，,。.？?！!；;：:\\s]+$", "");
                    changed = true;
                    break;
                }
            }
        }
        if (s.endsWith("呢") || s.endsWith("吗")) s = s.substring(0, s.length() - 1).strip();
        return s.isEmpty() ? (point == null ? "" : point.strip()) : s;
    }

    // ------------------------------------------------------------------ misc

    private List<BoundFormula> boundFormulas(List<StudyModels.Evidence> list) {
        List<BoundFormula> out = new ArrayList<>();
        for (StudyModels.Evidence e : list) {
            for (FormulaParser.Equation eq : FormulaParser.completeEquations(e.text())) {
                out.add(new BoundFormula(eq, e));
            }
        }
        return out;
    }

    private static Map<String, Object> planMap(StudyModels.StudyPlan plan) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (plan == null) return m;
        m.put("mode", plan.mode());
        m.put("queries", plan.queries());
        m.put("historyUsed", plan.historyUsed());
        return m;
    }

    /** Escapes characters that could break controlled Markdown or be mistaken for citation markers. */
    static String safeInline(String s) {
        if (s == null) return "";
        String out = s.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        out = out.replace('<', '＜').replace('>', '＞');
        out = out.replace('[', '［').replace(']', '］');
        out = out.replace('【', '［').replace('】', '］');
        out = out.replaceAll("\\s+", " ").strip();
        return out;
    }

    private record ScoredEvidence(int index, StudyModels.Evidence evidence, int score) {}

    private static final class Citations {
        private final Map<String, Integer> refs = new LinkedHashMap<>();
        private final List<StudyModels.CitationDraft> drafts = new ArrayList<>();

        int refFor(StudyModels.Evidence e) {
            Integer existing = refs.get(e.chunkId());
            if (existing != null) return existing;
            int n = drafts.size() + 1;
            refs.put(e.chunkId(), n);
            drafts.add(new StudyModels.CitationDraft(n, e, e.text(), false));
            return n;
        }

        List<StudyModels.CitationDraft> list() {
            return drafts;
        }

        List<String> chunkIds() {
            return new ArrayList<>(refs.keySet());
        }
    }
}
