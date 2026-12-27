package cn.icla.ai;

import java.util.List;
import java.util.Map;

/**
 * Value objects shared by the local deterministic study engine and the QA worker.
 * The engine never touches persistence or authorization: the worker passes the evidence
 * selected by retrieval and persists/validates the answer.
 */
public final class StudyModels {
    private StudyModels() {}

    public enum ResultType {
        GROUNDED,
        PARTIALLY_GROUNDED,
        INSUFFICIENT_EVIDENCE,
        NEEDS_CLARIFICATION,
        CONFLICTING_SOURCES
    }

    /** Enriched evidence used by the local engine (snapshot title, DB-built locator, chunk text). */
    public record Evidence(
            String chunkId,
            String versionId,
            String materialId,
            String materialTitle,
            int versionNo,
            String fileType,
            String kbId,
            String kbName,
            int chunkNo,
            String text,
            Map<String, Object> locator,
            String locatorLabel,
            double score
    ) {}

    public record HistoryTurn(String question, String answerMarkdown) {}

    public record StudyPlan(String mode, List<String> queries, int historyUsed) {}

    public record CitationDraft(int refNo, Evidence evidence, String quoteText, boolean truncated) {}

    public record EngineAnswer(
            ResultType resultType,
            String markdown,
            List<String> missingPoints,
            String clarification,
            List<CitationDraft> citations,
            boolean calculation,
            Map<String, Object> analysis
    ) {}

    public record ValidationResult(boolean passed, List<String> errors, Map<String, Object> summary) {}

    public static final String AI_DECLARATION = "> AI 依据课程资料生成，请核对引用原文。";
}
