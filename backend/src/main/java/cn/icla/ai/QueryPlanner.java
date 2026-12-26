package cn.icla.ai;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Deterministic query planning for the local engine.
 * First turn: DIRECT (current question only). Follow-up: current question first, then the
 * user questions of the most recent one or two completed + visible turns so pronouns such as
 * "那它呢" still retrieve the right material. Only questions are merged; history is never
 * treated as evidence. Failure/stopped/hidden turns are filtered out by the caller.
 */
public final class QueryPlanner {
    public static final String MODE_DIRECT = "DIRECT";
    public static final String MODE_FOLLOW_UP = "FOLLOW_UP";

    public StudyModels.StudyPlan plan(String question, List<String> priorVisibleQuestions, int maxSubqueries) {
        String current = question == null ? "" : question.strip();
        int max = Math.max(1, Math.min(3, maxSubqueries <= 0 ? 3 : maxSubqueries));
        List<String> queries = new ArrayList<>();
        queries.add(current);
        int used = 0;
        if (priorVisibleQuestions != null && max > 1) {
            for (String prior : priorVisibleQuestions) {
                if (used >= 2) break;
                if (prior == null) continue;
                String p = prior.strip();
                if (p.isEmpty() || p.equals(current)) continue;
                if (queries.contains(p)) continue;
                queries.add(p);
                used++;
                if (queries.size() >= max) break;
            }
        }
        String mode = queries.size() > 1 ? MODE_FOLLOW_UP : MODE_DIRECT;
        return new StudyModels.StudyPlan(mode, queries, used);
    }

    /** Merge caller-provided extra sub-queries (e.g. deterministic "current + previous question") while deduping. */
    public static List<String> dedupe(List<String> queries, int max) {
        Set<String> out = new LinkedHashSet<>();
        for (String q : queries) {
            if (q == null) continue;
            String s = q.strip();
            if (!s.isEmpty()) out.add(s);
            if (out.size() >= max) break;
        }
        return new ArrayList<>(out);
    }
}
