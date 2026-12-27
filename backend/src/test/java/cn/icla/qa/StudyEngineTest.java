package cn.icla.qa;

import cn.icla.ai.CitationValidator;
import cn.icla.ai.LocalStudyEngine;
import cn.icla.ai.QueryPlanner;
import cn.icla.ai.StudyModels;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure unit tests for the local deterministic StudyEngine and the deterministic CitationValidator. */
class StudyEngineTest {
    private final LocalStudyEngine engine = new LocalStudyEngine();
    private final CitationValidator validator = new CitationValidator();

    // ---------- fixtures ----------

    private static StudyModels.Evidence ev(String chunkId, String materialId, String title, int chunkNo, String text) {
        Map<String, Object> locator = new LinkedHashMap<>();
        locator.put("type", "PDF");
        locator.put("pageStart", chunkNo);
        locator.put("pageEnd", chunkNo);
        return new StudyModels.Evidence(chunkId, "ver-" + materialId, materialId, title, 1, "PDF",
                "kb-1", "课程资料", chunkNo, text, locator, "第 " + chunkNo + " 页", 0.05);
    }

    private static StudyModels.Evidence stackChunk() {
        return ev("chunk-stack", "mat-stack", "数据结构讲义", 2,
                "栈是一种后进先出的线性表。栈只允许在表的一端进行插入和删除操作。");
    }

    private static StudyModels.Evidence queueChunk() {
        return ev("chunk-queue", "mat-queue", "数据结构讲义", 3,
                "队列是一种先进先出的线性表。队列在表的一端插入元素，在另一端删除元素。");
    }

    private static StudyModels.Evidence gradingA() {
        return ev("chunk-a", "mat-a", "课程考核办法", 3,
                "课程总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%。");
    }

    private static StudyModels.Evidence processA() {
        return ev("chunk-b", "mat-a", "课程考核办法", 4,
                "过程考核成绩 = 实验成绩 × 50% + 作业成绩 × 50%。");
    }

    private static StudyModels.Evidence conflictB() {
        return ev("chunk-c", "mat-b", "成绩评定补充说明", 1,
                "总评成绩由过程考核（50%）和期末考试（50%）构成。");
    }

    private static StudyModels.Evidence unrelated() {
        return ev("chunk-u", "mat-u", "校园生活指南", 1,
                "图书馆开放时间为每天八点到二十二点。食堂提供多种风味的餐食。");
    }

    private StudyModels.EngineAnswer run(String question, List<StudyModels.Evidence> evidence) {
        StudyModels.StudyPlan plan = engine.plan(question, List.of(), 3);
        return engine.answer(question, evidence, plan);
    }

    private void assertValid(StudyModels.EngineAnswer answer, List<StudyModels.Evidence> evidence) {
        StudyModels.ValidationResult vr = validator.validate(answer, evidence);
        assertTrue(vr.passed(), () -> "validator errors: " + vr.errors());
        assertEquals(Boolean.TRUE, vr.summary().get("passed"));
        assertEquals(Boolean.TRUE, vr.summary().get("structurePassed"));
        assertEquals(Boolean.TRUE, vr.summary().get("semanticPassed"));
    }

    // ---------- query planning ----------

    @Test
    void firstTurnIsDirectAndFollowUpMergesRecentQuestions() {
        QueryPlanner planner = new QueryPlanner();
        StudyModels.StudyPlan p1 = planner.plan("总评怎么算？", List.of(), 3);
        assertEquals("DIRECT", p1.mode());
        assertEquals(List.of("总评怎么算？"), p1.queries());
        assertEquals(0, p1.historyUsed());

        StudyModels.StudyPlan p2 = planner.plan("那期末呢？", List.of("总评怎么算？", "过程考核怎么算？", "更早的问题"), 3);
        assertEquals("FOLLOW_UP", p2.mode());
        assertEquals(List.of("那期末呢？", "总评怎么算？", "过程考核怎么算？"), p2.queries());
        assertEquals(2, p2.historyUsed());
        assertEquals("DIRECT", planner.plan("那期末呢？", List.of("那期末呢？"), 3).mode());
        assertEquals(2, planner.plan("x", List.of("a", "b", "c"), 2).queries().size());
    }

    // ---------- five result types ----------

    @Test
    void groundedComparisonCitesBothEvidenceChunks() {
        List<StudyModels.Evidence> evidence = List.of(stackChunk(), queueChunk());
        StudyModels.EngineAnswer a = run("栈和队列的区别", evidence);
        assertEquals(StudyModels.ResultType.GROUNDED, a.resultType());
        assertEquals(2, a.citations().size());
        assertTrue(a.markdown().contains("[1]"));
        assertTrue(a.markdown().contains("[2]"));
        assertTrue(a.markdown().endsWith(StudyModels.AI_DECLARATION));
        assertEquals(java.util.Set.of("chunk-stack", "chunk-queue"),
                new java.util.HashSet<>((List<String>) a.analysis().get("evidenceToUse")));
        assertValid(a, evidence);
    }

    @Test
    void partiallyGroundedWhenOnlyOnePointIsCovered() {
        List<StudyModels.Evidence> evidence = List.of(stackChunk());
        StudyModels.EngineAnswer a = run("栈和队列的区别", evidence);
        assertEquals(StudyModels.ResultType.PARTIALLY_GROUNDED, a.resultType());
        assertFalse(a.missingPoints().isEmpty());
        assertEquals(1, a.citations().size());
        assertEquals("chunk-stack", a.citations().get(0).evidence().chunkId());
        assertTrue(a.markdown().contains("资料未覆盖的部分"));
        assertTrue(a.markdown().contains("队列"));
        assertValid(a, evidence);
    }

    @Test
    void insufficientWhenEvidenceIsEmptyOrUnrelated() {
        StudyModels.EngineAnswer empty = run("总评怎么算", List.of());
        assertEquals(StudyModels.ResultType.INSUFFICIENT_EVIDENCE, empty.resultType());
        assertTrue(empty.citations().isEmpty());
        assertFalse(empty.missingPoints().isEmpty());
        assertValid(empty, List.of());

        List<StudyModels.Evidence> unrelatedEvidence = List.of(unrelated());
        StudyModels.EngineAnswer a = run("量子力学的薛定谔方程是什么？", unrelatedEvidence);
        assertEquals(StudyModels.ResultType.INSUFFICIENT_EVIDENCE, a.resultType());
        assertTrue(a.citations().isEmpty());
        assertFalse(a.markdown().contains("[1]"));
        assertValid(a, unrelatedEvidence);
    }

    @Test
    void clarificationWhenPersonalScoreQuestionLacksInputs() {
        List<StudyModels.Evidence> evidence = List.of(gradingA(), processA());
        StudyModels.EngineAnswer a = run("我的总评是多少？", evidence);
        assertEquals(StudyModels.ResultType.NEEDS_CLARIFICATION, a.resultType());
        assertNotNull(a.clarification());
        assertTrue(a.clarification().contains("实验成绩"));
        assertTrue(a.clarification().contains("作业成绩"));
        assertTrue(a.clarification().contains("期末成绩"));
        assertTrue(a.citations().isEmpty());
        assertTrue(a.missingPoints().containsAll(List.of("实验成绩", "作业成绩", "期末成绩")));
        assertFalse(a.markdown().contains("[1]"));
        assertValid(a, evidence);
    }

    @Test
    void conflictingSourcesAreListedSideBySideWithoutAdjudication() {
        List<StudyModels.Evidence> evidence = List.of(gradingA(), conflictB());
        StudyModels.EngineAnswer a = run("总评成绩怎么算？", evidence);
        assertEquals(StudyModels.ResultType.CONFLICTING_SOURCES, a.resultType());
        assertEquals(2, a.citations().size());
        assertTrue(a.markdown().contains("40%"));
        assertTrue(a.markdown().contains("50%"));
        assertTrue(a.markdown().contains("任课教师"));
        assertTrue(a.markdown().contains("不作裁决"));
        assertFalse(a.calculation());
        assertEquals(2, new java.util.HashSet<>(a.citations().stream().map(c -> c.evidence().materialId()).toList()).size());
        assertValid(a, evidence);
    }

    @Test
    void calculationUsesNestedFormulasAndShowsInputsStepsResult() {
        List<StudyModels.Evidence> evidence = List.of(processA(), gradingA());
        StudyModels.EngineAnswer a = run("实验 85 分、作业 90 分、期末 88 分，总评是多少？", evidence);
        assertEquals(StudyModels.ResultType.GROUNDED, a.resultType());
        assertTrue(a.calculation());
        assertTrue(a.markdown().contains("**输入**"));
        assertTrue(a.markdown().contains("**计算步骤**"));
        assertTrue(a.markdown().contains("**结果**"));
        assertTrue(a.markdown().contains("87.8"), a.markdown());
        assertTrue(a.markdown().contains("87.5"), a.markdown());
        assertEquals(2, a.citations().size());
        assertTrue(a.markdown().endsWith(StudyModels.AI_DECLARATION));
        assertValid(a, evidence);
    }

    @Test
    void calculationWithOneMissingInputAsksClarification() {
        List<StudyModels.Evidence> evidence = List.of(processA(), gradingA());
        StudyModels.EngineAnswer a = run("实验 85 分、作业 90 分，总评是多少？", evidence);
        assertEquals(StudyModels.ResultType.NEEDS_CLARIFICATION, a.resultType());
        assertTrue(a.clarification().contains("期末成绩"));
        assertTrue(a.citations().isEmpty());
        assertValid(a, evidence);
    }

    @Test
    void formulaRuleQuestionIsGroundedWithoutCalculation() {
        List<StudyModels.Evidence> evidence = List.of(gradingA(), processA());
        StudyModels.EngineAnswer a = run("总评怎么算？", evidence);
        assertEquals(StudyModels.ResultType.GROUNDED, a.resultType());
        assertFalse(a.calculation());
        assertTrue(a.citations().size() >= 1);
        assertTrue(a.markdown().contains("40%"));
        assertValid(a, evidence);
    }

    @Test
    void partialCoverageWhenOneOfTwoAskedTopicsMissing() {
        List<StudyModels.Evidence> evidence = List.of(gradingA());
        StudyModels.EngineAnswer a = run("总评和奖学金分别怎么算？", evidence);
        assertEquals(StudyModels.ResultType.PARTIALLY_GROUNDED, a.resultType());
        assertTrue(a.missingPoints().stream().anyMatch(s -> s.contains("奖学金")));
        assertValid(a, evidence);
    }

    @Test
    void oneShortQuestionWithoutPersonalWordsIsNotClarification() {
        List<StudyModels.Evidence> evidence = List.of(gradingA());
        StudyModels.EngineAnswer a = run("课程总评成绩怎么算？", evidence);
        assertEquals(StudyModels.ResultType.GROUNDED, a.resultType());
        assertNull(a.clarification());
        assertValid(a, evidence);
    }

    // ---------- validator rejections ----------

    @Test
    void validatorRejectsUnknownMarkerAndMissingDeclaration() {
        List<StudyModels.Evidence> evidence = List.of(stackChunk(), queueChunk());
        StudyModels.EngineAnswer good = run("栈和队列的区别", evidence);
        StudyModels.EngineAnswer badMarker = new StudyModels.EngineAnswer(good.resultType(),
                good.markdown().replace("[1]", "[9]"), good.missingPoints(), null, good.citations(),
                false, good.analysis());
        StudyModels.ValidationResult vr = validator.validate(badMarker, evidence);
        assertFalse(vr.passed());
        assertTrue(vr.errors().toString().contains("UNKNOWN_CITATION_MARKER"));

        StudyModels.EngineAnswer noDecl = new StudyModels.EngineAnswer(good.resultType(),
                good.markdown().replace(StudyModels.AI_DECLARATION, ""), good.missingPoints(), null,
                good.citations(), false, good.analysis());
        assertFalse(validator.validate(noDecl, evidence).passed());
    }

    @Test
    void validatorRejectsUncitedNumbersAndUnsupportedClaims() {
        List<StudyModels.Evidence> evidence = List.of(stackChunk(), queueChunk());
        StudyModels.EngineAnswer good = run("栈和队列的区别", evidence);
        String withNumber = good.markdown().replace("依据课程资料，回答如下：", "依据课程资料，回答如下：\n\n共有 120 个要点。");
        StudyModels.EngineAnswer badNum = new StudyModels.EngineAnswer(good.resultType(), withNumber,
                good.missingPoints(), null, good.citations(), false, good.analysis());
        StudyModels.ValidationResult vr = validator.validate(badNum, evidence);
        assertFalse(vr.passed());
        assertTrue(vr.errors().toString().contains("UNCITED_NUMBER"));

        String fabricated = good.markdown().replaceFirst("栈是一种后进先出的线性表", "栈是一种随机存取的散列表结构");
        StudyModels.EngineAnswer badClaim = new StudyModels.EngineAnswer(good.resultType(), fabricated,
                good.missingPoints(), null, good.citations(), false, good.analysis());
        StudyModels.ValidationResult vr2 = validator.validate(badClaim, evidence);
        assertFalse(vr2.passed());
        assertTrue(vr2.errors().toString().contains("CLAIM_NOT_SUPPORTED"));
    }

    @Test
    void validatorRejectsTamperedCalculationAndConflictingSingleCitation() {
        List<StudyModels.Evidence> evidence = List.of(processA(), gradingA());
        StudyModels.EngineAnswer calc = run("实验 85 分、作业 90 分、期末 88 分，总评是多少？", evidence);
        String tampered = calc.markdown().replace("87.8", "99.9");
        StudyModels.EngineAnswer bad = new StudyModels.EngineAnswer(calc.resultType(), tampered,
                calc.missingPoints(), null, calc.citations(), true, calc.analysis());
        StudyModels.ValidationResult vr = validator.validate(bad, evidence);
        assertFalse(vr.passed());
        assertTrue(vr.errors().toString().contains("CALCULATION"), vr.errors().toString());

        List<StudyModels.Evidence> conflictEvidence = List.of(gradingA(), conflictB());
        StudyModels.EngineAnswer conflict = run("总评成绩怎么算？", conflictEvidence);
        StudyModels.EngineAnswer oneSide = new StudyModels.EngineAnswer(conflict.resultType(), conflict.markdown(),
                conflict.missingPoints(), null, List.of(conflict.citations().get(0)), false, conflict.analysis());
        assertFalse(validator.validate(oneSide, conflictEvidence).passed());
    }

    @Test
    void validatorRejectsCitationFromOutsideProvidedEvidence() {
        List<StudyModels.Evidence> evidence = new ArrayList<>(List.of(stackChunk()));
        StudyModels.EngineAnswer good = run("栈是什么？", evidence);
        StudyModels.EngineAnswer bad = new StudyModels.EngineAnswer(good.resultType(), good.markdown(),
                good.missingPoints(), null, good.citations(), false, good.analysis());
        assertFalse(validator.validate(bad, List.of(queueChunk())).passed());
    }
}
