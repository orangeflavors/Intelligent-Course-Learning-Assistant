package cn.icla.ai;

import org.springframework.stereotype.Component;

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
 * Deterministic structural + local semantic validation for generated answers.
 *
 * <p>This is the local replacement for an external LLM verifier. It checks citation markers and
 * numbering, citation/evidence consistency, result-type thresholds, conflict coverage, calculation
 * steps and arithmetic, AI declaration, and that cited claims are actually supported by their
 * evidence (substring or strong term overlap) with no unreferenced numbers outside calculation
 * and the declared missing-points section. Any failure means the attempt must end as
 * FAILED / CITATION_VALIDATION_FAILED and no answer is persisted.</p>
 */
@Component
public class CitationValidator {
    private static final Pattern MARKER = Pattern.compile("\\[(\\d{1,3})\\]");
    private static final Pattern C_LABEL = Pattern.compile("\\[\\[\\s*C\\d+\\s*\\]\\]");
    private static final Pattern CALC_STEP_LINE = Pattern.compile("^\\d+\\.\\s+.*$");
    private static final Pattern HAS_DIGIT = Pattern.compile("\\d");
    private static final String DECL = StudyModels.AI_DECLARATION;
    private static final String MISSING_HEADING = "**资料未覆盖的部分**";
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    public StudyModels.ValidationResult validate(StudyModels.EngineAnswer answer,
                                                 List<StudyModels.Evidence> providedEvidence) {
        List<String> structure = new ArrayList<>();
        List<String> semantic = new ArrayList<>();
        List<String> numberErrors = new ArrayList<>();
        List<Map<String, Object>> claims = new ArrayList<>();
        List<String> uncitedNumbers = new ArrayList<>();
        boolean calculationVerified = false;

        if (answer == null || answer.resultType() == null) {
            structure.add("ANSWER_MISSING");
            return finish(null, structure, semantic, numberErrors, claims, uncitedNumbers, false,
                    0, 0, 0);
        }
        StudyModels.ResultType rt = answer.resultType();
        String md = answer.markdown() == null ? "" : answer.markdown();
        String mdStrip = md.stripTrailing();
        List<StudyModels.CitationDraft> cits = answer.citations() == null ? List.of() : answer.citations();
        List<String> missing = answer.missingPoints() == null ? List.of() : answer.missingPoints();
        String clarification = answer.clarification();
        Map<String, Object> analysis = answer.analysis() == null ? Map.of() : answer.analysis();
        boolean calc = answer.calculation();
        int m = cits.size();

        Map<String, StudyModels.Evidence> provided = new LinkedHashMap<>();
        if (providedEvidence != null) {
            for (StudyModels.Evidence e : providedEvidence) if (e != null) provided.putIfAbsent(e.chunkId(), e);
        }

        // ---- basic structure ------------------------------------------------------------
        if (!mdStrip.endsWith(DECL)) structure.add("MISSING_AI_DECLARATION");
        if (C_LABEL.matcher(md).find()) structure.add("UNRESOLVED_EVIDENCE_LABEL");

        Set<String> seenChunks = new LinkedHashSet<>();
        List<String> citChunks = new ArrayList<>();
        Set<String> distinctMaterials = new LinkedHashSet<>();
        for (int i = 0; i < cits.size(); i++) {
            StudyModels.CitationDraft c = cits.get(i);
            if (c == null || c.evidence() == null) {
                structure.add("CITATION_MISSING_EVIDENCE");
                continue;
            }
            citChunks.add(c.evidence().chunkId());
            if (c.refNo() != i + 1) structure.add("CITATION_REF_NOT_SEQUENTIAL");
            if (!seenChunks.add(c.evidence().chunkId())) structure.add("DUPLICATE_CITATION_CHUNK");
            distinctMaterials.add(c.evidence().materialId());
            StudyModels.Evidence ev = provided.get(c.evidence().chunkId());
            if (ev == null) {
                structure.add("CITATION_NOT_IN_EVIDENCE");
            } else {
                if (!ev.materialId().equals(c.evidence().materialId())
                        || !ev.versionId().equals(c.evidence().versionId())
                        || !ev.text().equals(c.evidence().text())) {
                    structure.add("CITATION_EVIDENCE_MISMATCH");
                }
                if (c.quoteText() == null || !c.quoteText().equals(ev.text())) structure.add("QUOTE_NOT_ORIGINAL_TEXT");
            }
        }

        List<Integer> markerOrder = new ArrayList<>();
        Matcher mm = MARKER.matcher(md);
        while (mm.find()) {
            try {
                markerOrder.add(Integer.parseInt(mm.group(1)));
            } catch (NumberFormatException e) {
                structure.add("BAD_CITATION_MARKER");
            }
        }
        LinkedHashSet<Integer> firstOrder = new LinkedHashSet<>(markerOrder);
        Set<Integer> markerSet = new LinkedHashSet<>(markerOrder);
        for (Integer n : markerSet) {
            if (n < 1 || n > m) structure.add("UNKNOWN_CITATION_MARKER");
        }
        List<Integer> expectedOrder = new ArrayList<>();
        for (int i = 1; i <= m; i++) expectedOrder.add(i);
        if (!new ArrayList<>(firstOrder).equals(expectedOrder)) structure.add("CITATION_ORDER_INVALID");
        if (!markerSet.equals(new LinkedHashSet<>(expectedOrder))) structure.add("CITATION_NOT_USED");

        // evidenceToUse must be exactly the cited chunks (in order) or empty for short results.
        Object etuObj = analysis.get("evidenceToUse");
        List<String> etu = new ArrayList<>();
        if (etuObj instanceof List<?> l) for (Object o : l) if (o != null) etu.add(String.valueOf(o));
        if (!etu.equals(citChunks)) structure.add("EVIDENCE_TO_USE_MISMATCH");

        // ---- result-type thresholds ------------------------------------------------------
        switch (rt) {
            case GROUNDED -> {
                if (m < 1) structure.add("GROUNDED_REQUIRES_CITATION");
                if (!missing.isEmpty()) structure.add("GROUNDED_HAS_MISSING_POINTS");
            }
            case PARTIALLY_GROUNDED -> {
                if (m < 1) structure.add("PARTIAL_REQUIRES_CITATION");
                if (missing.isEmpty()) structure.add("PARTIAL_REQUIRES_MISSING_POINTS");
                if (!md.contains(MISSING_HEADING)) structure.add("PARTIAL_MISSING_SECTION_ABSENT");
                if (calc) structure.add("PARTIAL_CANNOT_BE_CALCULATION");
            }
            case INSUFFICIENT_EVIDENCE -> {
                if (m > 0 || !markerSet.isEmpty()) structure.add("INSUFFICIENT_MUST_NOT_CITE");
                if (missing.isEmpty()) structure.add("INSUFFICIENT_REQUIRES_MISSING_POINTS");
                if (clarification != null && !clarification.isBlank()) structure.add("INSUFFICIENT_MUST_NOT_CLARIFY");
                if (calc) structure.add("INSUFFICIENT_CANNOT_BE_CALCULATION");
            }
            case NEEDS_CLARIFICATION -> {
                if (m > 0 || !markerSet.isEmpty()) structure.add("CLARIFICATION_MUST_NOT_CITE");
                if (clarification == null || clarification.isBlank()) structure.add("CLARIFICATION_REQUIRED");
                if (calc) structure.add("CLARIFICATION_CANNOT_BE_CALCULATION");
            }
            case CONFLICTING_SOURCES -> {
                if (m < 2 || distinctMaterials.size() < 2) structure.add("CONFLICT_REQUIRES_TWO_MATERIALS");
                if (missing != null && !missing.isEmpty()) structure.add("CONFLICT_MISSING_POINTS_SHOULD_BE_EMPTY");
                if (calc) structure.add("CONFLICT_CANNOT_BE_CALCULATION");
            }
            default -> structure.add("UNKNOWN_RESULT_TYPE");
        }

        // ---- calculation branch ----------------------------------------------------------
        if (calc) {
            MathCheck mc = verifyCalculation(md, cits, analysis, provided, claims);
            calculationVerified = mc.ok;
            structure.addAll(mc.structureErrors);
            semantic.addAll(mc.semanticErrors);
            if (rt != StudyModels.ResultType.GROUNDED) structure.add("CALCULATION_REQUIRES_GROUNDED");
        }

        // ---- conflict coverage -----------------------------------------------------------
        if (rt == StudyModels.ResultType.CONFLICTING_SOURCES) {
            verifyConflict(md, cits, analysis, claims, structure, semantic);
        }

        // ---- claims & unreferenced numbers (non-calculation) -----------------------------
        if (!calc) {
            Set<String> claimChunks = new LinkedHashSet<>();
            boolean inMissing = false;
            for (String rawLine : md.split("\\n", -1)) {
                String line = rawLine.strip();
                if (line.contains(MISSING_HEADING)) {
                    inMissing = true;
                    continue;
                }
                if (line.isEmpty() || line.equals(DECL) || line.startsWith("> AI 依据")) continue;
                boolean hasMarker = MARKER.matcher(line).find();
                if (inMissing) {
                    if (hasMarker) structure.add("CITATION_IN_MISSING_SECTION");
                    continue;
                }
                if (hasMarker) {
                    List<Integer> refs = new ArrayList<>();
                    Matcher rm = MARKER.matcher(line);
                    while (rm.find()) {
                        try {
                            refs.add(Integer.parseInt(rm.group(1)));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    String claimText = claimFromLine(line);
                    boolean supported = false;
                    List<String> supporting = new ArrayList<>();
                    for (Integer ref : refs) {
                        if (ref == null || ref < 1 || ref > m) continue;
                        StudyModels.CitationDraft c = cits.get(ref - 1);
                        StudyModels.Evidence ev = provided.get(c.evidence().chunkId());
                        if (ev == null) continue;
                        if (supports(claimText, ev)) {
                            supported = true;
                            supporting.add(ev.chunkId());
                            claimChunks.add(ev.chunkId());
                        }
                    }
                    Map<String, Object> cm = new LinkedHashMap<>();
                    cm.put("text", TextTerms.truncateCp(claimText, 120));
                    cm.put("refs", refs);
                    cm.put("supported", supported);
                    cm.put("supportingChunkIds", supporting);
                    claims.add(cm);
                    if (!supported) semantic.add("CLAIM_NOT_SUPPORTED");
                } else if (HAS_DIGIT.matcher(line).find()) {
                    numberErrors.add("UNCITED_NUMBER");
                    uncitedNumbers.add(TextTerms.truncateCp(line, 80));
                }
            }
            if (rt == StudyModels.ResultType.CONFLICTING_SOURCES) {
                Object groupsObj = analysis.get("conflictGroups");
                if (groupsObj instanceof List<?> gl) {
                    for (Object o : gl) {
                        if (!(o instanceof Map<?, ?> gm)) continue;
                        for (String side : List.of("left", "right")) {
                            Object so = gm.get(side);
                            if (so instanceof Map<?, ?> sm) {
                                String chunkId = String.valueOf(sm.get("chunkId"));
                                if (!claimChunks.contains(chunkId)) semantic.add("CONFLICT_SIDE_NOT_CITED");
                            }
                        }
                    }
                }
            }
        }

        int conflictGroups = 0;
        Object groupsObj = analysis.get("conflictGroups");
        if (groupsObj instanceof List<?> gl) conflictGroups = gl.size();
        List<String> all = new ArrayList<>();
        addUnique(all, structure);
        addUnique(all, semantic);
        addUnique(all, numberErrors);

        boolean passed = all.isEmpty();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("resultType", rt.name());
        summary.put("passed", passed);
        summary.put("structurePassed", structure.isEmpty());
        summary.put("semanticPassed", semantic.isEmpty() && numberErrors.isEmpty());
        summary.put("errors", all);
        summary.put("claims", claims);
        summary.put("uncitedNumbers", uncitedNumbers);
        summary.put("citationCount", m);
        summary.put("distinctMaterials", distinctMaterials.size());
        summary.put("calculationVerified", calculationVerified);
        summary.put("conflictGroupCount", conflictGroups);
        List<String> checks = new ArrayList<>(List.of("ai_declaration", "citation_markers", "citation_numbering"));
        if (calc) checks.add("calculation");
        if (rt == StudyModels.ResultType.CONFLICTING_SOURCES) checks.add("conflict_both_sides");
        checks.add("claim_support");
        checks.add("uncited_numbers");
        summary.put("checks", checks);
        return new StudyModels.ValidationResult(passed, all, summary);
    }

    // ------------------------------------------------------------------ calculation

    private record MathCheck(boolean ok, List<String> structureErrors, List<String> semanticErrors) {}

    @SuppressWarnings("unchecked")
    private MathCheck verifyCalculation(String md, List<StudyModels.CitationDraft> cits,
                                        Map<String, Object> analysis,
                                        Map<String, StudyModels.Evidence> provided,
                                        List<Map<String, Object>> claims) {
        List<String> se = new ArrayList<>();
        List<String> me = new ArrayList<>();
        Object calcObj = analysis.get("calculation");
        if (!(calcObj instanceof Map<?, ?> calcRaw)) {
            se.add("CALCULATION_PLAN_MISSING");
            return new MathCheck(false, se, me);
        }
        Map<String, Object> calc = (Map<String, Object>) calcRaw;
        if (!md.contains("**输入**")) se.add("CALCULATION_INPUT_SECTION_MISSING");
        if (!md.contains("**计算步骤**")) se.add("CALCULATION_STEPS_SECTION_MISSING");
        if (!md.contains("**结果**")) se.add("CALCULATION_RESULT_SECTION_MISSING");

        String targetKey = str(calc.get("targetKey"));
        String targetDisplay = str(calc.get("targetDisplay"));
        String expectedResult = str(calc.get("result"));
        List<Map<String, Object>> steps = new ArrayList<>();
        if (calc.get("steps") instanceof List<?> sl) {
            for (Object o : sl) if (o instanceof Map<?, ?> mm) steps.add((Map<String, Object>) mm);
        }
        if (steps.isEmpty()) {
            se.add("CALCULATION_STEPS_MISSING");
            return new MathCheck(false, se, me);
        }

        // Step lines in the markdown must mirror the calculation plan and cite the formula chunk.
        List<String> stepLines = new ArrayList<>();
        for (String raw : md.split("\\n", -1)) {
            String line = raw.strip();
            if (CALC_STEP_LINE.matcher(line).matches()) stepLines.add(line);
        }
        if (stepLines.size() != steps.size()) se.add("CALCULATION_STEP_COUNT_MISMATCH");

        Set<Integer> stepRefs = new LinkedHashSet<>();
        String lastTarget = null;
        String lastResult = null;
        for (int i = 0; i < steps.size(); i++) {
            Map<String, Object> step = steps.get(i);
            String sTarget = str(step.get("targetKey"));
            String sDisplay = str(step.get("targetDisplay"));
            String sResult = str(step.get("result"));
            String chunkId = str(step.get("evidenceChunkId"));
            int refNo = asInt(step.get("refNo"), -1);
            lastTarget = sTarget;
            lastResult = sResult;

            if (i < stepLines.size()) {
                List<Integer> lineRefs = new ArrayList<>();
                Matcher lm = MARKER.matcher(stepLines.get(i));
                while (lm.find()) {
                    try {
                        lineRefs.add(Integer.parseInt(lm.group(1)));
                    } catch (NumberFormatException ignored) {
                    }
                }
                if (lineRefs.isEmpty() || !lineRefs.contains(refNo)) se.add("CALCULATION_STEP_CITATION_MISSING");
                for (Integer lr : lineRefs) stepRefs.add(lr);
            }

            if (refNo < 1 || refNo > cits.size()) {
                se.add("CALCULATION_STEP_REF_INVALID");
                continue;
            }
            StudyModels.CitationDraft cit = cits.get(refNo - 1);
            if (!cit.evidence().chunkId().equals(chunkId)) se.add("CALCULATION_STEP_EVIDENCE_MISMATCH");
            StudyModels.Evidence ev = provided.get(chunkId);
            if (ev == null) {
                se.add("CALCULATION_EVIDENCE_MISSING");
            } else {
                String quote = str(step.get("quote"));
                if (quote.isBlank() || !squash(ev.text()).contains(squash(quote))) {
                    se.add("CALCULATION_FORMULA_NOT_IN_EVIDENCE");
                }
            }

            // Recompute the step from its displayed weights and substituted values.
            List<Map<String, Object>> terms = new ArrayList<>();
            if (step.get("terms") instanceof List<?> tl) {
                for (Object o : tl) if (o instanceof Map<?, ?> tm) terms.add((Map<String, Object>) tm);
            }
            List<String> termValues = new ArrayList<>();
            if (step.get("termValues") instanceof List<?> tv) {
                for (Object o : tv) if (o != null) termValues.add(String.valueOf(o));
            }
            if (terms.isEmpty() || terms.size() != termValues.size()) {
                se.add("CALCULATION_TERMS_INVALID");
                continue;
            }
            try {
                BigDecimal total = BigDecimal.ZERO;
                BigDecimal weightTotal = BigDecimal.ZERO;
                for (int t = 0; t < terms.size(); t++) {
                    BigDecimal weight = new BigDecimal(str(terms.get(t).get("weight")));
                    BigDecimal value = new BigDecimal(termValues.get(t));
                    weightTotal = weightTotal.add(weight);
                    total = total.add(weight.multiply(value));
                }
                if (weightTotal.subtract(HUNDRED).abs().compareTo(BigDecimal.ONE) > 0) {
                    se.add("CALCULATION_WEIGHTS_NOT_100");
                }
                BigDecimal recomputed = total.divide(HUNDRED, 4, RoundingMode.HALF_UP).stripTrailingZeros();
                BigDecimal declared = new BigDecimal(sResult);
                if (recomputed.compareTo(declared) != 0) se.add("CALCULATION_ARITHMETIC_MISMATCH");
                // Step line in markdown must contain this step's target, substituted values and result.
                if (i < stepLines.size()) {
                    String line = stepLines.get(i);
                    if (!line.contains(sDisplay) || !line.contains(sResult)) se.add("CALCULATION_STEP_TEXT_MISMATCH");
                }
            } catch (NumberFormatException e) {
                se.add("CALCULATION_NUMBER_INVALID");
            }
        }

        if (targetKey == null || !targetKey.equals(lastTarget)) se.add("CALCULATION_FINAL_TARGET_MISMATCH");
        if (expectedResult == null || !expectedResult.equals(lastResult)) se.add("CALCULATION_FINAL_RESULT_MISMATCH");
        if (targetDisplay != null && expectedResult != null
                && !md.contains("**结果**：" + targetDisplay + "为 " + expectedResult + " 分")) {
            se.add("CALCULATION_RESULT_TEXT_MISSING");
        }
        if (!stepRefs.equals(new LinkedHashSet<>(range(1, cits.size())))) {
            se.add("CALCULATION_CITATIONS_NOT_ALL_USED_BY_STEPS");
        }
        boolean ok = se.isEmpty() && me.isEmpty();
        if (ok) {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("text", "计算步骤 " + steps.size() + " 步；结果 " + expectedResult);
            cm.put("refs", new ArrayList<>(stepRefs));
            cm.put("supported", true);
            cm.put("calculation", true);
            claims.add(cm);
        }
        return new MathCheck(ok, se, me);
    }

    // ------------------------------------------------------------------ conflict

    @SuppressWarnings("unchecked")
    private void verifyConflict(String md, List<StudyModels.CitationDraft> cits,
                                Map<String, Object> analysis, List<Map<String, Object>> claims,
                                List<String> structure, List<String> semantic) {
        Object groupsObj = analysis.get("conflictGroups");
        if (!(groupsObj instanceof List<?> groups) || groups.isEmpty()) {
            structure.add("CONFLICT_GROUPS_MISSING");
            return;
        }
        Set<String> citedChunks = new LinkedHashSet<>();
        for (StudyModels.CitationDraft c : cits) citedChunks.add(c.evidence().chunkId());
        String mdPlain = squash(md);
        boolean any = false;
        for (Object o : groups) {
            if (!(o instanceof Map<?, ?> gm)) continue;
            Object lo = gm.get("left");
            Object ro = gm.get("right");
            if (!(lo instanceof Map<?, ?> left) || !(ro instanceof Map<?, ?> right)) {
                structure.add("CONFLICT_GROUP_INVALID");
                continue;
            }
            String lc = String.valueOf(left.get("chunkId"));
            String rc = String.valueOf(right.get("chunkId"));
            String lm = String.valueOf(left.get("materialId"));
            String rm = String.valueOf(right.get("materialId"));
            if (lc.equals(rc) || lm.equals(rm)) structure.add("CONFLICT_SIDES_SAME_MATERIAL");
            if (!citedChunks.contains(lc) || !citedChunks.contains(rc)) structure.add("CONFLICT_SIDES_NOT_CITED");
            String lq = str(left.get("quote"));
            String rq = str(right.get("quote"));
            if (!lq.isBlank() && !mdPlain.contains(squash(lq))) semantic.add("CONFLICT_LEFT_QUOTE_ABSENT");
            if (!rq.isBlank() && !mdPlain.contains(squash(rq))) semantic.add("CONFLICT_RIGHT_QUOTE_ABSENT");
            any = true;
        }
        if (!any) structure.add("CONFLICT_GROUPS_EMPTY");
        if (!md.contains("任课教师") || (!md.contains("不作裁决") && !md.contains("不擅自"))) {
            semantic.add("CONFLICT_ADJUDICATION_NOT_DISCLAIMED");
        }
        if (!md.contains("**差异**")) semantic.add("CONFLICT_DIFFERENCE_SECTION_MISSING");
    }

    // ------------------------------------------------------------------ helpers

    private static String claimFromLine(String line) {
        String t = line.strip();
        if (t.startsWith("- ")) t = t.substring(2).strip();
        if (t.startsWith("【")) {
            int idx = t.indexOf('】');
            if (idx >= 0) t = t.substring(idx + 1).strip();
        }
        return MARKER.matcher(t).replaceAll("").strip();
    }

    private static boolean supports(String claim, StudyModels.Evidence ev) {
        String core = claim == null ? "" : claim.strip();
        while (core.endsWith("…") || core.endsWith("...")) core = core.substring(0, core.length() - 1).strip();
        if (core.isEmpty() || ev == null || ev.text() == null) return false;
        String ep = TextTerms.plain(ev.text());
        // Every excerpted sentence must be a verbatim (whitespace/bracket-normalised) substring of
        // the cited evidence. Extractive bullets may join non-adjacent evidence sentences, so the
        // check is per sentence rather than over the whole bullet. A truncated sentence keeps its
        // leading text (we append "…" at the cut), which must still be a substring.
        List<String> pieces = TextTerms.sentences(core);
        if (pieces.isEmpty()) pieces = List.of(core);
        int checked = 0;
        for (String piece : pieces) {
            String p = piece.strip();
            while (p.endsWith("…") || p.endsWith("...")) p = p.substring(0, p.length() - 1).strip();
            if (p.isEmpty()) continue;
            String cp = TextTerms.plain(p);
            if (cp.length() < 2) continue;
            checked++;
            if (!ep.contains(cp)) return false;
        }
        return checked > 0;
    }

    private static String squash(String s) {
        if (s == null) return "";
        return TextTerms.normalize(s).replaceAll("\\s+", "");
    }

    private static List<Integer> range(int from, int to) {
        List<Integer> out = new ArrayList<>();
        for (int i = from; i <= to; i++) out.add(i);
        return out;
    }

    private static void addUnique(List<String> target, List<String> source) {
        for (String s : source) if (!target.contains(s)) target.add(s);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static int asInt(Object o, int def) {
        if (o instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(o));
        } catch (Exception e) {
            return def;
        }
    }

    private static StudyModels.ValidationResult finish(StudyModels.ResultType rt, List<String> structure,
                                                       List<String> semantic, List<String> numberErrors,
                                                       List<Map<String, Object>> claims, List<String> uncitedNumbers,
                                                       boolean calc, int m, int distinct, int groups) {
        List<String> all = new ArrayList<>();
        addUnique(all, structure);
        addUnique(all, semantic);
        addUnique(all, numberErrors);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("passed", all.isEmpty());
        summary.put("structurePassed", structure.isEmpty());
        summary.put("semanticPassed", semantic.isEmpty() && numberErrors.isEmpty());
        summary.put("errors", all);
        summary.put("claims", claims);
        summary.put("uncitedNumbers", uncitedNumbers);
        summary.put("citationCount", m);
        summary.put("distinctMaterials", distinct);
        summary.put("calculationVerified", calc);
        summary.put("conflictGroupCount", groups);
        return new StudyModels.ValidationResult(all.isEmpty(), all, summary);
    }
}
