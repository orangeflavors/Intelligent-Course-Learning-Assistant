package cn.icla.ai;

import java.util.List;

/**
 * Replaceable local study engine. The default implementation is deterministic, extractive and
 * never calls an external model: it only produces a draft that the worker must validate before
 * it can become the authoritative answer.
 */
public interface StudyEngine {

    StudyModels.StudyPlan plan(String question, List<String> priorVisibleQuestions, int maxSubqueries);

    StudyModels.EngineAnswer answer(String question, List<StudyModels.Evidence> evidence,
                                    StudyModels.StudyPlan plan);
}
