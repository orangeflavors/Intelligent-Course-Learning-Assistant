package cn.icla.qa;

import cn.icla.ai.CitationValidator;
import cn.icla.ai.LocalStudyEngine;
import cn.icla.audit.AuditService;
import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.Json;
import cn.icla.common.RequestContext;
import cn.icla.common.Times;
import cn.icla.config.IclaProperties;
import cn.icla.search.RetrievalPort;
import cn.icla.security.RateLimiter;
import cn.icla.service.AccessService;
import org.flywaydb.core.Flyway;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import javax.sql.DataSource;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Service-level integration test on a real H2 schema (Flyway V1/V2) with a stubbed RetrievalPort.
 * It exercises G1 -> G7 -> worker -> G8/G4/G12, SSE replay, stop/retry, failure retry,
 * dynamic visibility, and G6 deletion without relying on any seed data or other modules' services.
 */
class QaServiceIntegrationTest {
    private static final String SPACE = "local-hash-1024";
    private static final String PROCESS_TEXT = "过程考核成绩 = 实验成绩 × 50% + 作业成绩 × 50%。";
    private static final String GRADING_TEXT = "课程总评成绩 = 过程考核成绩 × 40% + 期末考试成绩 × 60%。";
    private static final String CONFLICT_TEXT = "总评成绩由过程考核（50%）和期末考试（50%）构成。";
    private static final String CALC_Q = "实验 85 分、作业 90 分、期末 88 分，总评是多少？";

    private static DataSource dataSource;
    private static Db db;
    private static TransactionTemplate tx;
    private static IclaProperties props;
    private static RateLimiter rateLimiter;
    private static AuditService audit;
    private static QaAccess access;
    private static QaState state;
    private static QaViews views;
    private static QaEvents events;
    private static QaCursor cursor;
    private static QaWorker worker;
    private static QaSessionService sessions;
    private static QaAttemptService attempts;
    private static QaStreamService stream;
    private static final StubRetrieval STUB = new StubRetrieval();
    private static final AtomicInteger SEQ = new AtomicInteger();

    @BeforeAll
    static void beforeAll() {
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:qa_it;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE");
        h2.setUser("sa");
        h2.setPassword("");
        dataSource = h2;
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        db = new Db(new JdbcTemplate(dataSource));
        tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));

        props = new IclaProperties();
        props.security.hmacSecret = "qa-integration-secret";
        props.ai.streamDelayMs = 0;
        props.ai.streamChunkChars = 22;
        props.ai.totalBudgetSeconds = 60;
        props.ai.promptVersion = "icla-p0-v1";

        rateLimiter = new RateLimiter();
        audit = new AuditService(db);
        access = new QaAccess(db);
        state = new QaState(db);
        views = new QaViews(db, state);
        events = new QaEvents(db, views);
        cursor = new QaCursor(props);
        LocalStudyEngine engine = new LocalStudyEngine();
        CitationValidator validator = new CitationValidator();
        worker = new QaWorker(db, tx, access, state, views, events, STUB, engine, validator, props);
        sessions = new QaSessionService(db, tx, new AccessService(db), access, state, views, events, worker, cursor,
                rateLimiter, audit, props);
        attempts = new QaAttemptService(db, tx, access, state, views, events);
        stream = new QaStreamService(access, state, events);
    }

    @AfterAll
    static void afterAll() {
        if (worker != null) worker.shutdown();
    }

    @BeforeEach
    void beforeEach() {
        STUB.reset();
        props.ai.streamDelayMs = 0;
        AuthContext.clear();
        RequestContext.clear();
    }

    @AfterEach
    void afterEach() {
        props.ai.streamDelayMs = 0;
        AuthContext.clear();
        RequestContext.clear();
    }

    // ================================================================== tests

    @Test
    void fullFlowAskCompleteReplayAndCitation() throws Exception {
        Fx fx = newFixture("flow");
        MaterialFx mat = addMaterial(fx, "课程考核办法", List.of(PROCESS_TEXT, GRADING_TEXT));
        STUB.chunks = allRetrieved(fx);

        as(fx.student);
        Map<String, Object> session = sessions.createSession(fx.course,
                Map.of("knowledgeBaseIds", List.of(fx.kb, fx.kb)));
        String sid = str(session, "id");
        assertNotNull(sid);
        assertEquals("新会话", session.get("title"));
        assertEquals("AUTO", session.get("titleSource"));
        assertEquals(List.of(fx.kb), session.get("knowledgeBaseIds"));
        assertEquals(1, list(session.get("knowledgeBases")).size());
        assertEquals("考核资料", map(list(session.get("knowledgeBases")).get(0)).get("name"));
        assertEquals("VALID", session.get("scopeStatus"));
        assertEquals(0, session.get("turnCount"));
        assertNull(session.get("activeAttempt"));
        assertEquals(fx.course, session.get("courseId"));

        Map<String, Object> emptyList = sessions.listSessions(fx.course, Map.of());
        assertEquals(1, list(emptyList.get("items")).size());
        assertNull(map(list(emptyList.get("items")).get(0)).get("lastTurn"));
        assertNull(emptyList.get("nextCursor"));

        as(fx.student);
        Map<String, Object> accepted = sessions.ask(sid, Map.of("question", CALC_Q));
        String attemptId = str(accepted, "attemptId");
        assertEquals(sid, accepted.get("sessionId"));
        assertEquals(1, accepted.get("turnNo"));
        assertEquals(1, accepted.get("attemptNo"));
        assertEquals("ACCEPTED", accepted.get("status"));
        assertEquals("QUEUED", accepted.get("stage"));
        assertNull(accepted.get("retryOfAttemptId"));
        assertEquals("/api/v1/qa/attempts/" + attemptId + "/stream", accepted.get("streamUrl"));
        assertNotNull(accepted.get("requestId"));

        Map<String, Object> detail = awaitTerminal(attemptId, fx.student);
        assertEquals("COMPLETED", detail.get("status"));
        assertEquals("DONE", detail.get("stage"));
        assertEquals("GROUNDED", detail.get("resultType"));
        assertEquals("VISIBLE", detail.get("visibility"));
        assertNull(detail.get("hiddenReason"));
        assertEquals(false, detail.get("retryable"));
        assertNull(detail.get("draft"));
        assertNotNull(detail.get("startedAt"));
        assertNotNull(detail.get("firstTokenAt"));
        assertNotNull(detail.get("completedAt"));
        assertEquals(accepted.get("requestId"), detail.get("requestId"));
        Map<String, Object> answer = map(detail.get("answer"));
        assertNotNull(answer);
        String markdown = str(answer, "markdown");
        assertTrue(markdown.contains("**输入**"));
        assertTrue(markdown.contains("**计算步骤**"));
        assertTrue(markdown.contains("**结果**"));
        assertTrue(markdown.contains("87.8"), markdown);
        assertTrue(markdown.endsWith("> AI 依据课程资料生成，请核对引用原文。"));
        assertEquals(2, list(answer.get("citations")).size());
        assertNull(answer.get("versionNotice"));
        assertNull(answer.get("clarification"));
        assertEquals(List.of(), answer.get("missingPoints"));
        Map<String, Object> cit0 = map(list(answer.get("citations")).get(0));
        assertEquals("CURRENT", cit0.get("versionRelation"));
        assertEquals("课程考核办法", cit0.get("title"));
        String citationId = str(cit0, "citationId");

        Map<String, Object> sessionAfter = sessions.getSession(sid);
        assertEquals(QaConstants.newTitle(CALC_Q), sessionAfter.get("title"));
        assertEquals("AUTO", sessionAfter.get("titleSource"));
        assertEquals(1, sessionAfter.get("turnCount"));
        assertNull(sessionAfter.get("activeAttempt"));
        assertTrue(str(sessionAfter, "updatedAt").compareTo(str(session, "updatedAt")) >= 0);

        Map<String, Object> turns = sessions.listTurns(sid, Map.of());
        assertEquals(1, list(turns.get("items")).size());
        Map<String, Object> turnItem = map(list(turns.get("items")).get(0));
        assertEquals(1, turnItem.get("turnNo"));
        assertEquals(CALC_Q, turnItem.get("question"));
        assertEquals(1, turnItem.get("attemptsCount"));
        Map<String, Object> latestSummary = map(turnItem.get("latestAttempt"));
        assertEquals("COMPLETED", latestSummary.get("status"));
        assertEquals("GROUNDED", latestSummary.get("resultType"));
        assertFalse(latestSummary.containsKey("answer"));
        assertFalse(latestSummary.containsKey("question"));
        assertEquals(1, list(turnItem.get("attempts")).size());
        assertNull(turns.get("nextBeforeTurnNo"));
        assertEquals(List.of(), list(sessions.listTurns(sid, Map.of("beforeTurnNo", "1")).get("items")));

        // G2 list item includes all QaSession fields + lastTurn/latestAttempt but no content.
        Map<String, Object> page = sessions.listSessions(fx.course, Map.of());
        Map<String, Object> listItem = map(list(page.get("items")).get(0));
        assertEquals(sid, listItem.get("id"));
        assertEquals("VALID", listItem.get("scopeStatus"));
        Map<String, Object> lastTurn = map(listItem.get("lastTurn"));
        assertEquals(attemptId, map(lastTurn.get("latestAttempt")).get("id"));
        assertFalse(map(lastTurn.get("latestAttempt")).containsKey("answer"));
        assertFalse(listItem.containsKey("answer"));

        // G12 citation detail.
        as(fx.student);
        Map<String, Object> citation = attempts.citation(citationId);
        assertEquals(citationId, citation.get("citationId"));
        assertEquals(1, citation.get("refNo"));
        assertEquals(attemptId, citation.get("attemptId"));
        assertEquals("AVAILABLE", citation.get("availability"));
        Map<String, Object> material = map(citation.get("material"));
        assertEquals("课程考核办法", material.get("title"));
        assertEquals("PDF", material.get("fileType"));
        assertEquals(fx.kb, material.get("kbId"));
        assertEquals("考核资料", material.get("kbName"));
        Map<String, Object> version = map(citation.get("version"));
        assertEquals("CURRENT", version.get("relation"));
        assertEquals(1, version.get("versionNo"));
        assertEquals("第 1 页", citation.get("locatorLabel"));
        assertEquals(1, map(citation.get("locator")).get("pageStart"));
        assertEquals(PROCESS_TEXT, map(citation.get("quote")).get("text"));
        assertEquals(false, map(citation.get("quote")).get("truncated"));
        Map<String, Object> context = map(citation.get("context"));
        assertNull(context.get("before"));
        assertEquals(GRADING_TEXT, context.get("after"));
        assertNotNull(citation.get("notice"));

        // SSE replay from 0 for a visible completed attempt: everything, ending with completed.
        String sse = sse(fx.student, attemptId, "0", null);
        List<Frame> frames = parseSse(sse);
        assertTrue(frames.size() >= 7, "frames=" + frames.size() + "\n" + sse);
        long expected = 1;
        StringBuilder deltas = new StringBuilder();
        for (Frame f : frames) {
            assertEquals(String.valueOf(expected), f.id);
            assertEquals(expected, ((Number) f.data.get("seq")).longValue());
            assertEquals(f.event, f.data.get("type"));
            assertEquals(attemptId, f.data.get("attemptId"));
            assertEquals(accepted.get("requestId"), f.data.get("requestId"));
            assertNotNull(f.data.get("occurredAt"));
            expected++;
            if ("answer.delta".equals(f.event)) deltas.append(f.data.get("text"));
        }
        assertEquals("attempt.accepted", frames.get(0).event);
        assertEquals("attempt.completed", frames.get(frames.size() - 1).event);
        assertEquals("attempt.completed", frames.get(frames.size() - 1).data.get("type"));
        assertEquals(markdown, deltas.toString());
        assertEquals(answer, map(frames.get(frames.size() - 1).data.get("attempt")).get("answer"));
        assertEquals("COMPLETED", map(frames.get(frames.size() - 1).data.get("attempt")).get("status"));
        long terminalSeq = ((Number) frames.get(frames.size() - 1).data.get("seq")).longValue();
        assertTrue(frames.stream().anyMatch(f -> "sources.provisional".equals(f.event)));
        assertTrue(frames.stream().anyMatch(f -> "stage.changed".equals(f.event) && "RETRIEVING".equals(f.data.get("stage"))));
        assertTrue(frames.stream().anyMatch(f -> "stage.changed".equals(f.event) && "GENERATING".equals(f.data.get("stage"))));
        assertTrue(frames.stream().anyMatch(f -> "stage.changed".equals(f.event) && "VERIFYING".equals(f.data.get("stage"))));

        // afterSeq == terminalSeq -> single stream.reset ALREADY_TERMINAL (no business frame).
        String resetSse = sse(fx.student, attemptId, String.valueOf(terminalSeq), null);
        List<Frame> resetFrames = parseSse(resetSse);
        assertEquals(1, resetFrames.size());
        assertEquals("stream.reset", resetFrames.get(0).event);
        assertEquals("ALREADY_TERMINAL", resetFrames.get(0).data.get("reason"));
        assertNull(resetFrames.get(0).id);
        assertFalse(resetSse.contains("id: "));
        assertFalse(resetSse.contains("attempt.completed"));

        // Last-Event-ID is max()'d with afterSeq, so a terminal id wins over afterSeq=0.
        List<Frame> leidFrames = parseSse(sse(fx.student, attemptId, "0", String.valueOf(terminalSeq)));
        assertEquals(1, leidFrames.size());
        assertEquals("ALREADY_TERMINAL", leidFrames.get(0).data.get("reason"));

        // Invalid afterSeq -> 422 VALIDATION_FAILED, before any stream is opened.
        as(fx.student);
        ApiException badAfter = assertThrows(ApiException.class, () -> stream.open(attemptId, "-1", null));
        assertEquals(422, badAfter.status().value());
        assertEquals("VALIDATION_FAILED", badAfter.code());
        ApiException badAfter2 = assertThrows(ApiException.class, () -> stream.open(attemptId, "abc", null));
        assertEquals(422, badAfter2.status().value());
        // Invalid Last-Event-ID is ignored (not a valid cursor).
        assertTrue(parseSse(sse(fx.student, attemptId, "0", "not-a-number")).size() > 1);

        // G4 / G2 validation.
        as(fx.student);
        assertEquals(422, assertThrows(ApiException.class, () -> sessions.listTurns(sid, Map.of("limit", "0"))).status().value());
        assertEquals(422, assertThrows(ApiException.class, () -> sessions.listTurns(sid, Map.of("beforeTurnNo", "0"))).status().value());
        assertEquals(422, assertThrows(ApiException.class, () -> sessions.listSessions(fx.course, Map.of("limit", "51"))).status().value());
        assertEquals(422, assertThrows(ApiException.class, () -> sessions.listSessions(fx.course, Map.of("limit", "x"))).status().value());
    }

    @Test
    void cursorPaginationIsStableAndTamperEvident() {
        Fx fx = newFixture("page");
        addMaterial(fx, "课程考核办法", List.of(PROCESS_TEXT, GRADING_TEXT));
        as(fx.student);
        String s1 = str(sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(fx.kb))), "id");
        String s2 = str(sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(fx.kb))), "id");
        String s3 = str(sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(fx.kb))), "id");
        // deterministic ordering: (updatedAt DESC, id DESC)
        db.update("UPDATE qa_session SET updated_at = ? WHERE id = ?", "2026-01-01T00:00:00.000Z", s1);
        db.update("UPDATE qa_session SET updated_at = ? WHERE id = ?", "2026-01-01T00:00:01.000Z", s2);
        db.update("UPDATE qa_session SET updated_at = ? WHERE id = ?", "2026-01-01T00:00:02.000Z", s3);
        Map<String, String> p1 = new LinkedHashMap<>();
        p1.put("limit", "2");
        Map<String, Object> page1 = sessions.listSessions(fx.course, p1);
        assertEquals(List.of(s3, s2), list(page1.get("items")).stream().map(o -> str(map(o), "id")).toList());
        assertNotNull(page1.get("nextCursor"));
        Map<String, String> p2 = new LinkedHashMap<>();
        p2.put("limit", "2");
        p2.put("cursor", str(page1, "nextCursor"));
        Map<String, Object> page2 = sessions.listSessions(fx.course, p2);
        assertEquals(List.of(s1), list(page2.get("items")).stream().map(o -> str(map(o), "id")).toList());
        assertNull(page2.get("nextCursor"));

        // another member's session never appears in my list
        as(fx.other);
        String otherSession = str(sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(fx.kb))), "id");
        assertEquals(1, list(sessions.listSessions(fx.course, Map.of()).get("items")).size());
        as(fx.student);
        assertFalse(list(sessions.listSessions(fx.course, Map.of()).get("items")).stream()
                .anyMatch(o -> otherSession.equals(map(o).get("id"))));

        // tampered cursor -> 422 with field cursor; limit still 1..50
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("cursor", str(page1, "nextCursor") + "x");
        ApiException ex = assertThrows(ApiException.class, () -> sessions.listSessions(fx.course, bad));
        assertEquals(422, ex.status().value());
        assertTrue(Json.write(ex.details()).contains("\"field\":\"cursor\""));
        assertEquals(422, assertThrows(ApiException.class,
                () -> sessions.listSessions(fx.course, Map.of("cursor", "not-a-cursor"))).status().value());
    }

    @Test
    void createSessionValidatesScopeAndValidation() {
        Fx fx = newFixture("scope");
        addMaterial(fx, "课程考核办法", List.of(PROCESS_TEXT, GRADING_TEXT));
        String emptyKb = insertKb(fx.course, fx.teacher, "空知识库");
        as(fx.student);

        ApiException empty = assertThrows(ApiException.class,
                () -> sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of())));
        assertEquals(409, empty.status().value());
        assertEquals("QA_SCOPE_EMPTY", empty.code());

        ApiException invalid = assertThrows(ApiException.class,
                () -> sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(fx.kb, Ids.newId()))));
        assertEquals(409, invalid.status().value());
        assertEquals("QA_SCOPE_INVALID", invalid.code());
        assertTrue(Json.write(invalid.details()).contains("invalidKnowledgeBaseIds"));

        ApiException emptyScope = assertThrows(ApiException.class,
                () -> sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(emptyKb))));
        assertEquals("QA_SCOPE_EMPTY", emptyScope.code());

        assertEquals(422, assertThrows(ApiException.class,
                () -> sessions.createSession(fx.course, Map.of("knowledgeBaseIds", "x"))).status().value());
        assertEquals(422, assertThrows(ApiException.class,
                () -> sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of("not-a-uuid")))).status().value());
        assertEquals(422, assertThrows(ApiException.class,
                () -> sessions.createSession(fx.course, Map.of())).status().value());
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 21; i++) tooMany.add(Ids.newId());
        assertEquals(422, assertThrows(ApiException.class,
                () -> sessions.createSession(fx.course, Map.of("knowledgeBaseIds", tooMany))).status().value());

        // non-member cannot use G1/G2
        String outsider = insertUser("outsider_scope", "STUDENT");
        as(outsider);
        assertEquals(404, assertThrows(ApiException.class,
                () -> sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(fx.kb)))).status().value());
        assertEquals(404, assertThrows(ApiException.class,
                () -> sessions.listSessions(fx.course, Map.of())).status().value());

        // member but course disabled -> 403 COURSE_DISABLED for G1/G2
        as(fx.student);
        db.update("UPDATE course SET status = 'DISABLED' WHERE id = ?", fx.course);
        assertEquals("COURSE_DISABLED", assertThrows(ApiException.class,
                () -> sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(fx.kb)))).code());
        assertEquals("COURSE_DISABLED", assertThrows(ApiException.class,
                () -> sessions.listSessions(fx.course, Map.of())).code());
        db.update("UPDATE course SET status = 'ACTIVE' WHERE id = ?", fx.course);
    }

    @Test
    void renameAndFollowUpUsesQuestionOnlyHistory() throws Exception {
        Fx fx = newFixture("follow");
        addMaterial(fx, "课程考核办法", List.of(PROCESS_TEXT, GRADING_TEXT));
        STUB.chunks = allRetrieved(fx);
        as(fx.student);
        String sid = str(sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(fx.kb))), "id");

        as(fx.student);
        Map<String, Object> renamed = sessions.updateTitle(sid, Map.of("title", "  我的总评  "));
        assertEquals("我的总评", renamed.get("title"));
        assertEquals("USER", renamed.get("titleSource"));
        assertEquals("USER", sessions.getSession(sid).get("titleSource"));
        assertEquals(422, assertThrows(ApiException.class, () -> sessions.updateTitle(sid, Map.of("title", "a".repeat(61)))).status().value());
        assertEquals(422, assertThrows(ApiException.class, () -> sessions.updateTitle(sid, Map.of("title", "a\nb"))).status().value());
        assertEquals(422, assertThrows(ApiException.class, () -> sessions.updateTitle(sid, Map.of("title", "   "))).status().value());

        as(fx.student);
        String a1 = str(sessions.ask(sid, Map.of("question", CALC_Q)), "attemptId");
        Map<String, Object> d1 = awaitTerminal(a1, fx.student);
        assertEquals("COMPLETED", d1.get("status"));
        assertEquals("我的总评", sessions.getSession(sid).get("title"));

        as(fx.student);
        String a2 = str(sessions.ask(sid, Map.of("question", "总评怎么算？")), "attemptId");
        Map<String, Object> d2 = awaitTerminal(a2, fx.student);
        assertEquals("COMPLETED", d2.get("status"));
        assertEquals("GROUNDED", d2.get("resultType"));
        assertEquals("我的总评", sessions.getSession(sid).get("title"));
        assertEquals("USER", sessions.getSession(sid).get("titleSource"));

        // turn 2 planner merged the previous visible completed turn's question into the queries
        Map<String, Object> record = db.one("SELECT * FROM qa_retrieval_record WHERE attempt_id = ?", a2);
        assertNotNull(record);
        Map<String, Object> plan = Json.readMap(str(record, "plan_json"));
        assertEquals("FOLLOW_UP", plan.get("mode"));
        List<Object> queries = list(plan.get("queries"));
        assertEquals("总评怎么算？", queries.get(0));
        assertEquals(CALC_Q, queries.get(1));
        assertEquals(1, plan.get("historyUsed"));
        assertEquals("local-extractive", record.get("model_id"));
        assertEquals("local-validator", record.get("verifier_model_id"));
        assertEquals(SPACE, record.get("embedding_space_id"));
        assertEquals("icla-p0-v1", record.get("prompt_version"));
        assertNotNull(record.get("verification_json"));
        assertNotNull(record.get("candidates_json"));
        assertNotNull(record.get("provided_evidence_json"));
        assertNotNull(record.get("cited_json"));
        assertNotNull(record.get("params_json"));
        assertNotNull(record.get("timings_json"));

        Map<String, Object> turns = sessions.listTurns(sid, Map.of());
        List<Object> items = list(turns.get("items"));
        assertEquals(2, items.size());
        assertEquals(2, map(items.get(0)).get("turnNo"));
        assertEquals(1, map(items.get(1)).get("turnNo"));
        Map<String, String> before = new LinkedHashMap<>();
        before.put("beforeTurnNo", "2");
        Map<String, Object> older = sessions.listTurns(sid, before);
        assertEquals(1, list(older.get("items")).size());
        assertEquals(1, map(list(older.get("items")).get(0)).get("turnNo"));
        assertNull(older.get("nextBeforeTurnNo"));
        assertEquals(2, sessions.getSession(sid).get("turnCount"));
    }

    @Test
    void stopMidStreamThenRetryReusesSnapshot() throws Exception {
        Fx fx = newFixture("stop");
        MaterialFx mat = addMaterial(fx, "课程考核办法", List.of(PROCESS_TEXT, GRADING_TEXT));
        STUB.chunks = allRetrieved(fx);
        as(fx.student);
        String sid = str(sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(fx.kb))), "id");

        props.ai.streamDelayMs = 80;
        as(fx.student);
        Map<String, Object> accepted = sessions.ask(sid, Map.of("question", CALC_Q));
        String attempt1 = str(accepted, "attemptId");
        String turnId = str(accepted, "turnId");

        // wait until GENERATING and at least one delta has been persisted
        long deadline = System.currentTimeMillis() + 8000;
        Map<String, Object> row = null;
        while (System.currentTimeMillis() < deadline) {
            row = db.one("SELECT status, stage, draft_markdown FROM qa_attempt WHERE id = ?", attempt1);
            if (row != null && "GENERATING".equals(row.get("status")) && row.get("draft_markdown") != null
                    && !String.valueOf(row.get("draft_markdown")).isEmpty()) break;
            Thread.sleep(15);
        }
        assertNotNull(row);
        assertEquals("GENERATING", row.get("status"));

        // second ask while active -> QA_BUSY with actionable details + Retry-After 1
        as(fx.student);
        ApiException busy = assertThrows(ApiException.class, () -> sessions.ask(sid, Map.of("question", "总评怎么算？")));
        assertEquals(409, busy.status().value());
        assertEquals("QA_BUSY", busy.code());
        assertTrue(busy.retryable());
        assertEquals(1, busy.retryAfterSeconds());
        Map<String, Object> busyDetails = map(busy.details());
        assertEquals(attempt1, busyDetails.get("activeAttemptId"));
        assertEquals(turnId, busyDetails.get("activeTurnId"));
        assertEquals("/api/v1/qa/attempts/" + attempt1 + "/stream", busyDetails.get("streamUrl"));
        Map<String, Object> busyRef = map(sessions.getSession(sid).get("activeAttempt"));
        assertEquals(attempt1, busyRef.get("attemptId"));

        // G10 stop: STOPPED / USER_STOPPED with the already-shown draft, no resultType/answer.
        as(fx.student);
        Map<String, Object> stopped = attempts.stop(attempt1);
        assertEquals("STOPPED", stopped.get("status"));
        assertEquals("USER_STOPPED", stopped.get("stopReason"));
        assertEquals("VISIBLE", stopped.get("visibility"));
        assertEquals(true, stopped.get("retryable"));
        assertNull(stopped.get("resultType"));
        assertNull(stopped.get("answer"));
        Map<String, Object> draft = map(stopped.get("draft"));
        assertNotNull(draft);
        assertEquals("UNVERIFIED_DRAFT", draft.get("notice"));
        assertFalse(str(draft, "markdown").isEmpty());
        String completedAt = str(stopped, "completedAt");
        assertNotNull(completedAt);
        assertNull(sessions.getSession(sid).get("activeAttempt"));

        // natural idempotence: a second stop returns the same state and writes no second event.
        Map<String, Object> stoppedAgain = attempts.stop(attempt1);
        assertEquals("STOPPED", stoppedAgain.get("status"));
        assertEquals("USER_STOPPED", stoppedAgain.get("stopReason"));
        assertEquals(completedAt, stoppedAgain.get("completedAt"));
        Thread.sleep(160); // let the old worker notice the terminal state and exit
        long stopEvents = db.count("SELECT COUNT(*) FROM qa_attempt_event WHERE attempt_id = ? AND event_type = 'attempt.stopped'", attempt1);
        assertEquals(1, stopEvents);
        long deltaEvents = db.count("SELECT COUNT(*) FROM qa_attempt_event WHERE attempt_id = ? AND event_type = 'answer.delta'", attempt1);
        assertTrue(deltaEvents > 0);
        assertEquals(0, db.count("SELECT COUNT(*) FROM qa_attempt_event WHERE attempt_id = ? AND event_type = 'attempt.completed'", attempt1));

        // SSE replay for USER_STOPPED includes deltas then the stopped terminal with the draft.
        List<Frame> stopFrames = parseSse(sse(fx.student, attempt1, "0", null));
        assertEquals("attempt.stopped", stopFrames.get(stopFrames.size() - 1).event);
        Map<String, Object> terminalAttempt = map(stopFrames.get(stopFrames.size() - 1).data.get("attempt"));
        assertEquals("STOPPED", terminalAttempt.get("status"));
        assertEquals("USER_STOPPED", terminalAttempt.get("stopReason"));
        assertEquals("UNVERIFIED_DRAFT", map(terminalAttempt.get("draft")).get("notice"));
        StringBuilder draftConcat = new StringBuilder();
        for (Frame f : stopFrames) {
            if ("answer.delta".equals(f.event)) draftConcat.append(f.data.get("text"));
            if ("attempt.stopped".equals(f.event)) break;
        }
        assertEquals(str(draft, "markdown"), draftConcat.toString());

        // Withdrawing the source invalidates STOPPED retry and hides the attempt/draft; restore -> retry allowed.
        as(fx.student);
        db.update("UPDATE material SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", Times.now(), mat.materialId);
        ApiException invalid = assertThrows(ApiException.class,
                () -> sessions.retry(turnId, Map.of("previousAttemptId", attempt1)));
        assertEquals(409, invalid.status().value());
        assertEquals("RETRY_SNAPSHOT_INVALID", invalid.code());
        Map<String, Object> hidden = attempts.attempt(attempt1);
        assertEquals("HIDDEN", hidden.get("visibility"));
        assertEquals("SOURCE_WITHDRAWN", hidden.get("hiddenReason"));
        assertNull(hidden.get("draft"));
        db.update("UPDATE material SET status = 'PUBLISHED', withdrawn_at = NULL WHERE id = ?", mat.materialId);
        Map<String, Object> visibleAgain = attempts.attempt(attempt1);
        assertEquals("VISIBLE", visibleAgain.get("visibility"));
        assertNotNull(visibleAgain.get("draft"));

        // G11 retry: same turn / question / snapshot, new attempt_no, retryOfAttemptId set.
        props.ai.streamDelayMs = 0;
        as(fx.student);
        Map<String, Object> retried = sessions.retry(turnId, Map.of("previousAttemptId", attempt1));
        String attempt2 = str(retried, "attemptId");
        assertNotEquals(attempt1, attempt2);
        assertEquals(2, retried.get("attemptNo"));
        assertEquals(1, retried.get("turnNo"));
        assertEquals(turnId, retried.get("turnId"));
        assertEquals(attempt1, retried.get("retryOfAttemptId"));
        assertEquals("ACCEPTED", retried.get("status"));
        assertEquals("QUEUED", retried.get("stage"));
        assertEquals(1, db.count("SELECT COUNT(*) FROM qa_turn WHERE session_id = ?", sid));
        assertEquals(1, sessions.getSession(sid).get("turnCount"));
        String snap1 = str(db.one("SELECT snapshot_id FROM qa_attempt WHERE id = ?", attempt1), "snapshot_id");
        String snap2 = str(db.one("SELECT snapshot_id FROM qa_attempt WHERE id = ?", attempt2), "snapshot_id");
        assertEquals(snap1, snap2);
        assertEquals(1, db.count("SELECT COUNT(*) FROM qa_snapshot WHERE id = ?", snap2));

        Map<String, Object> done2 = awaitTerminal(attempt2, fx.student);
        assertEquals("COMPLETED", done2.get("status"));
        assertEquals("GROUNDED", done2.get("resultType"));
        assertEquals(2, done2.get("attemptNo"));
        assertEquals(attempt1, done2.get("retryOfAttemptId"));
        assertTrue(str(map(done2.get("answer")), "markdown").contains("87.8"));

        // old attempt remains readable (STOPPED) but no longer retryable/latest; its draft is kept for USER_STOPPED.
        Map<String, Object> old = attempts.attempt(attempt1);
        assertEquals("STOPPED", old.get("status"));
        assertEquals("USER_STOPPED", old.get("stopReason"));
        assertEquals(false, old.get("retryable"));
        assertNotNull(old.get("draft"));
        Map<String, Object> turns = sessions.listTurns(sid, Map.of());
        Map<String, Object> item = map(list(turns.get("items")).get(0));
        assertEquals(2, item.get("attemptsCount"));
        List<Object> summaries = list(item.get("attempts"));
        assertEquals(2, summaries.size());
        assertEquals("STOPPED", map(summaries.get(0)).get("status"));
        assertEquals(false, map(summaries.get(0)).get("retryable"));
        assertEquals("COMPLETED", map(summaries.get(1)).get("status"));
        assertEquals(attempt2, map(item.get("latestAttempt")).get("id"));
        assertEquals(1, db.count("SELECT COUNT(*) FROM qa_attempt_event WHERE attempt_id = ? AND event_type = 'attempt.stopped'", attempt1));
        assertEquals(1, db.count("SELECT COUNT(*) FROM qa_attempt_event WHERE attempt_id = ? AND event_type = 'attempt.completed'", attempt2));
    }

    @Test
    void failedAttemptIsRetryableAndRetrySucceeds() throws Exception {
        Fx fx = newFixture("failed");
        addMaterial(fx, "课程考核办法", List.of(PROCESS_TEXT, GRADING_TEXT));
        STUB.chunks = allRetrieved(fx);
        STUB.failure = new IllegalStateException("simulated retrieval outage");
        as(fx.student);
        String sid = str(sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(fx.kb))), "id");
        as(fx.student);
        Map<String, Object> accepted = sessions.ask(sid, Map.of("question", CALC_Q));
        String attempt1 = str(accepted, "attemptId");
        String turnId = str(accepted, "turnId");
        Map<String, Object> failed = awaitTerminal(attempt1, fx.student);
        assertEquals("FAILED", failed.get("status"));
        assertEquals("RETRIEVING", failed.get("stage"));
        assertEquals("VISIBLE", failed.get("visibility"));
        assertNull(failed.get("resultType"));
        assertNull(failed.get("answer"));
        assertNull(failed.get("draft"));
        Map<String, Object> failure = map(failed.get("failure"));
        assertEquals("RETRIEVAL_SERVICE_UNAVAILABLE", failure.get("code"));
        assertEquals(true, failure.get("retryable"));
        assertNotNull(failure.get("message"));
        assertEquals(true, failed.get("retryable"));
        assertFalse(str(failure, "message").contains("simulated"));
        assertFalse(str(failure, "message").contains("Exception"));
        assertNull(sessions.getSession(sid).get("activeAttempt"));
        Map<String, Object> turnItem = map(list(sessions.listTurns(sid, Map.of()).get("items")).get(0));
        assertEquals("FAILED", map(turnItem.get("latestAttempt")).get("status"));
        assertEquals("RETRIEVAL_SERVICE_UNAVAILABLE", map(turnItem.get("latestAttempt")).get("failureCode"));
        assertFalse(map(turnItem.get("latestAttempt")).containsKey("answer"));

        // SSE replay for FAILED never exposes deltas (there are none here) and terminal has no draft.
        List<Frame> failedFrames = parseSse(sse(fx.student, attempt1, "0", null));
        assertEquals("attempt.failed", failedFrames.get(failedFrames.size() - 1).event);
        Map<String, Object> failedAttempt = map(failedFrames.get(failedFrames.size() - 1).data.get("attempt"));
        assertEquals("FAILED", failedAttempt.get("status"));
        assertNull(failedAttempt.get("draft"));

        STUB.failure = null;
        as(fx.student);
        Map<String, Object> retried = sessions.retry(turnId, Map.of("previousAttemptId", attempt1));
        String attempt2 = str(retried, "attemptId");
        assertEquals(2, retried.get("attemptNo"));
        assertEquals(attempt1, retried.get("retryOfAttemptId"));
        Map<String, Object> done = awaitTerminal(attempt2, fx.student);
        assertEquals("COMPLETED", done.get("status"));
        assertEquals("GROUNDED", done.get("resultType"));
        assertEquals(false, done.get("retryable"));
        // COMPLETED is not retryable
        as(fx.student);
        ApiException notRetryable = assertThrows(ApiException.class,
                () -> sessions.retry(turnId, Map.of("previousAttemptId", attempt2)));
        assertEquals(409, notRetryable.status().value());
        assertEquals("QA_NOT_RETRYABLE", notRetryable.code());
        // stale previousAttemptId -> ATTEMPT_STATE_CONFLICT
        ApiException conflict = assertThrows(ApiException.class,
                () -> sessions.retry(turnId, Map.of("previousAttemptId", attempt1)));
        assertEquals("ATTEMPT_STATE_CONFLICT", conflict.code());
        // unknown previousAttemptId -> ATTEMPT_STATE_CONFLICT (not a leak)
        assertEquals("ATTEMPT_STATE_CONFLICT", assertThrows(ApiException.class,
                () -> sessions.retry(turnId, Map.of("previousAttemptId", Ids.newId()))).code());
        assertEquals(422, assertThrows(ApiException.class,
                () -> sessions.retry(turnId, Map.of("previousAttemptId", "bad"))).status().value());
        assertEquals(404, assertThrows(ApiException.class,
                () -> sessions.retry(Ids.newId(), Map.of("previousAttemptId", attempt2))).status().value());
    }

    @Test
    void visibilityPermissionsAndCitation410() throws Exception {
        Fx fx = newFixture("vis");
        MaterialFx mat = addMaterial(fx, "课程考核办法", List.of(PROCESS_TEXT, GRADING_TEXT));
        STUB.chunks = allRetrieved(fx);
        as(fx.student);
        String sid = str(sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(fx.kb))), "id");
        as(fx.student);
        String attemptId = str(sessions.ask(sid, Map.of("question", CALC_Q)), "attemptId");
        Map<String, Object> detail = awaitTerminal(attemptId, fx.student);
        assertEquals("COMPLETED", detail.get("status"));
        String citationId = str(map(list(map(detail.get("answer")).get("citations")).get(0)), "citationId");

        // non-owner (still an active member) sees nothing: domain 404s, never the title/answer.
        as(fx.other);
        ApiException nonOwnerSession = assertThrows(ApiException.class, () -> sessions.getSession(sid));
        assertEquals(404, nonOwnerSession.status().value());
        assertEquals("QA_SESSION_NOT_FOUND", nonOwnerSession.code());
        ApiException nonOwnerAttempt = assertThrows(ApiException.class, () -> attempts.attempt(attemptId));
        assertEquals("QA_ATTEMPT_NOT_FOUND", nonOwnerAttempt.code());
        ApiException nonOwnerCitation = assertThrows(ApiException.class, () -> attempts.citation(citationId));
        assertEquals("CITATION_NOT_FOUND", nonOwnerCitation.code());
        assertFalse(String.valueOf(nonOwnerAttempt.details()).contains("课程考核办法"));
        assertEquals(404, assertThrows(ApiException.class, () -> sessions.listTurns(sid, Map.of())).status().value());

        // removed member -> 404 even with the session id, and every entry point.
        as(fx.student);
        db.update("UPDATE course_member SET status = 'REMOVED', removed_at = ? WHERE course_id = ? AND user_id = ?",
                Times.now(), fx.course, fx.student);
        assertEquals("QA_SESSION_NOT_FOUND", assertThrows(ApiException.class, () -> sessions.getSession(sid)).code());
        assertEquals("QA_ATTEMPT_NOT_FOUND", assertThrows(ApiException.class, () -> attempts.attempt(attemptId)).code());
        assertEquals("CITATION_NOT_FOUND", assertThrows(ApiException.class, () -> attempts.citation(citationId)).code());
        db.update("UPDATE course_member SET status = 'ACTIVE', removed_at = NULL WHERE course_id = ? AND user_id = ?",
                fx.course, fx.student);

        // course disabled while still a member -> 403 COURSE_DISABLED through all G3/G8/G12 entries.
        as(fx.student);
        db.update("UPDATE course SET status = 'DISABLED' WHERE id = ?", fx.course);
        assertEquals("COURSE_DISABLED", assertThrows(ApiException.class, () -> sessions.getSession(sid)).code());
        assertEquals("COURSE_DISABLED", assertThrows(ApiException.class, () -> attempts.attempt(attemptId)).code());
        assertEquals("COURSE_DISABLED", assertThrows(ApiException.class, () -> attempts.citation(citationId)).code());
        // non-owner in disabled course still gets 404 (owner check precedes course state).
        as(fx.other);
        assertEquals("QA_SESSION_NOT_FOUND", assertThrows(ApiException.class, () -> sessions.getSession(sid)).code());
        db.update("UPDATE course SET status = 'ACTIVE' WHERE id = ?", fx.course);

        // withdraw source -> attempt HIDDEN and all citations 410 (no content in the error envelope).
        as(fx.student);
        db.update("UPDATE material SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", Times.now(), mat.materialId);
        Map<String, Object> hidden = attempts.attempt(attemptId);
        assertEquals("HIDDEN", hidden.get("visibility"));
        assertEquals("SOURCE_WITHDRAWN", hidden.get("hiddenReason"));
        assertEquals("COMPLETED", hidden.get("status"));
        assertNull(hidden.get("answer"));
        assertNull(hidden.get("resultType"));
        assertNull(hidden.get("draft"));
        assertEquals(false, hidden.get("retryable"));
        ApiException goneWithdraw = assertThrows(ApiException.class, () -> attempts.citation(citationId));
        assertEquals(410, goneWithdraw.status().value());
        assertEquals("CITATION_SOURCE_WITHDRAWN", goneWithdraw.code());
        String goneBody = String.valueOf(goneWithdraw.details());
        assertFalse(goneBody.contains("课程考核办法"));
        assertFalse(goneBody.contains("过程考核"));
        Map<String, Object> hiddenTurn = map(list(sessions.listTurns(sid, Map.of()).get("items")).get(0));
        Map<String, Object> hiddenSummary = map(hiddenTurn.get("latestAttempt"));
        assertEquals("HIDDEN", hiddenSummary.get("visibility"));
        assertEquals("SOURCE_WITHDRAWN", hiddenSummary.get("hiddenReason"));
        assertFalse(hiddenSummary.containsKey("resultType"));
        assertFalse(hiddenSummary.containsKey("answer"));

        // SSE replay from 0 must NOT replay old deltas / old terminal content when hidden.
        as(fx.student);
        List<Frame> hiddenFrames = parseSse(sse(fx.student, attemptId, "0", null));
        assertEquals(1, hiddenFrames.size());
        assertEquals("attempt.completed", hiddenFrames.get(0).event);
        Map<String, Object> hiddenTerminal = map(hiddenFrames.get(0).data.get("attempt"));
        assertEquals("HIDDEN", hiddenTerminal.get("visibility"));
        assertEquals("SOURCE_WITHDRAWN", hiddenTerminal.get("hiddenReason"));
        assertNull(hiddenTerminal.get("answer"));
        assertNull(hiddenTerminal.get("draft"));
        assertFalse(sse(fx.student, attemptId, "0", null).contains("87.8"));
        assertFalse(sse(fx.student, attemptId, "0", null).contains("answer.delta"));
        assertFalse(sse(fx.student, attemptId, "0", null).contains("课程总评成绩"));

        // restore: visibility and citation come back with the same historical snapshot.
        db.update("UPDATE material SET status = 'PUBLISHED', withdrawn_at = NULL WHERE id = ?", mat.materialId);
        Map<String, Object> restored = attempts.attempt(attemptId);
        assertEquals("VISIBLE", restored.get("visibility"));
        assertEquals("COMPLETED", restored.get("status"));
        assertNotNull(restored.get("answer"));
        Map<String, Object> restoredCitation = attempts.citation(citationId);
        assertEquals("AVAILABLE", restoredCitation.get("availability"));
        assertTrue(parseSse(sse(fx.student, attemptId, "0", null)).stream()
                .anyMatch(f -> "answer.delta".equals(f.event)));

        // delete permanently -> HIDDEN/SOURCE_DELETED and 410 CITATION_SOURCE_DELETED.
        db.update("UPDATE material SET status = 'DELETED', deleted_at = ? WHERE id = ?", Times.now(), mat.materialId);
        Map<String, Object> deleted = attempts.attempt(attemptId);
        assertEquals("HIDDEN", deleted.get("visibility"));
        assertEquals("SOURCE_DELETED", deleted.get("hiddenReason"));
        assertNull(deleted.get("answer"));
        ApiException goneDeleted = assertThrows(ApiException.class, () -> attempts.citation(citationId));
        assertEquals(410, goneDeleted.status().value());
        assertEquals("CITATION_SOURCE_DELETED", goneDeleted.code());

        // unknown ids and malformed ids are the same domain 404s.
        assertEquals("QA_ATTEMPT_NOT_FOUND", assertThrows(ApiException.class, () -> attempts.attempt(Ids.newId())).code());
        assertEquals("QA_ATTEMPT_NOT_FOUND", assertThrows(ApiException.class, () -> attempts.attempt("bad")).code());
        assertEquals("QA_SESSION_NOT_FOUND", assertThrows(ApiException.class, () -> sessions.getSession("bad")).code());
        assertEquals("CITATION_NOT_FOUND", assertThrows(ApiException.class, () -> attempts.citation("bad")).code());
    }

    @Test
    void deleteSessionStopsActiveAttemptSilentlyAndWritesMinimalAudit() throws Exception {
        Fx fx = newFixture("delete");
        addMaterial(fx, "课程考核办法", List.of(PROCESS_TEXT, GRADING_TEXT));
        STUB.chunks = allRetrieved(fx);
        as(fx.student);
        String sid = str(sessions.createSession(fx.course, Map.of("knowledgeBaseIds", List.of(fx.kb))), "id");

        props.ai.streamDelayMs = 80;
        as(fx.student);
        Map<String, Object> accepted = sessions.ask(sid, Map.of("question", CALC_Q));
        String attemptId = str(accepted, "attemptId");
        long deadline = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < deadline) {
            Map<String, Object> row = db.one("SELECT status FROM qa_attempt WHERE id = ?", attemptId);
            if (row != null && "GENERATING".equals(row.get("status"))) break;
            Thread.sleep(15);
        }

        as(fx.student);
        assertEquals(400, assertThrows(ApiException.class, () -> sessions.deleteSession(sid, "wrong")).status().value());
        assertEquals(400, assertThrows(ApiException.class, () -> sessions.deleteSession(sid, null)).status().value());
        assertEquals(0, db.count("SELECT COUNT(*) FROM purge_job WHERE target_id = ?", sid));

        as(fx.student);
        sessions.deleteSession(sid, sid);
        Map<String, Object> deletedSession = db.one("SELECT * FROM qa_session WHERE id = ?", sid);
        assertEquals("DELETED", deletedSession.get("status"));
        assertNotNull(deletedSession.get("deleted_at"));
        assertNull(deletedSession.get("active_attempt_id"));
        Map<String, Object> stoppedAttempt = db.one("SELECT * FROM qa_attempt WHERE id = ?", attemptId);
        assertEquals("STOPPED", stoppedAttempt.get("status"));
        assertEquals("ACCESS_REVOKED", stoppedAttempt.get("stop_reason"));
        assertNotNull(stoppedAttempt.get("completed_at"));
        assertNull(stoppedAttempt.get("draft_markdown"));
        assertNull(stoppedAttempt.get("answer_markdown"));
        Thread.sleep(200); // old worker must not write after deletion
        assertEquals(0, db.count("SELECT COUNT(*) FROM qa_attempt_event WHERE attempt_id = ? AND event_type IN ('attempt.stopped','attempt.completed','attempt.failed')", attemptId));
        assertEquals("STOPPED", db.one("SELECT status FROM qa_attempt WHERE id = ?", attemptId).get("status"));

        Map<String, Object> purge = db.one("SELECT * FROM purge_job WHERE target_type = 'SESSION' AND target_id = ?", sid);
        assertNotNull(purge);
        assertEquals("SESSION", purge.get("target_type"));
        assertEquals(sid, purge.get("target_id"));
        Map<String, Object> auditRow = db.one("SELECT * FROM audit_event WHERE action = 'QA_SESSION_DELETED' AND object_id = ?", sid);
        assertNotNull(auditRow);
        assertEquals("PLATFORM", auditRow.get("audience"));
        assertEquals("SUCCESS", auditRow.get("result"));
        assertEquals(fx.student, auditRow.get("actor_user_id"));
        assertEquals(fx.course, auditRow.get("course_id"));
        String metadata = str(auditRow, "metadata_json");
        assertTrue(metadata.contains(sid));
        assertTrue(metadata.contains(fx.student));
        assertFalse(metadata.contains("实验"));
        assertFalse(metadata.contains("总评"));
        assertFalse(metadata.contains("新会话"));
        assertEquals(1, db.count("SELECT COUNT(*) FROM audit_event WHERE action = 'QA_SESSION_DELETED' AND object_id = ?", sid));

        // all entry points are 404 after deletion; other students cannot probe either.
        as(fx.student);
        assertEquals("QA_SESSION_NOT_FOUND", assertThrows(ApiException.class, () -> sessions.getSession(sid)).code());
        assertEquals("QA_SESSION_NOT_FOUND", assertThrows(ApiException.class, () -> sessions.getSession(sid)).code());
        assertEquals("QA_SESSION_NOT_FOUND", assertThrows(ApiException.class, () -> sessions.listTurns(sid, Map.of())).code());
        assertEquals("QA_ATTEMPT_NOT_FOUND", assertThrows(ApiException.class, () -> attempts.attempt(attemptId)).code());
        assertEquals("QA_ATTEMPT_NOT_FOUND", assertThrows(ApiException.class, () -> attempts.stop(attemptId)).code());
        assertEquals(0, list(sessions.listSessions(fx.course, Map.of()).get("items")).size());
        assertEquals(404, assertThrows(ApiException.class, () -> sessions.deleteSession(sid, sid)).status().value());
        as(fx.other);
        assertEquals("QA_SESSION_NOT_FOUND", assertThrows(ApiException.class, () -> sessions.getSession(sid)).code());
        props.ai.streamDelayMs = 0;
    }

    // ================================================================== helpers: HTTP-like context

    private static void as(String userId) {
        AuthContext.set(new AuthContext.AuthUser(userId, "u_" + userId.substring(0, Math.min(8, userId.length())),
                "测试用户", "STUDENT", "sid-" + userId, 1, false));
        RequestContext.set(new RequestContext.Data("req-" + Ids.newId(), "POST", "/api/v1/qa", "127.0.0.1", null));
    }

    private static String str(Map<String, Object> m, String key) {
        if (m == null) return null;
        Object v = m.get(key);
        return v == null ? null : String.valueOf(v);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        return o instanceof List<?> l ? (List<Object>) l : List.of();
    }

    // ================================================================== helpers: await & SSE

    private static Map<String, Object> awaitTerminal(String attemptId, String userId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        Map<String, Object> last = null;
        while (System.currentTimeMillis() < deadline) {
            as(userId);
            last = attempts.attempt(attemptId);
            String status = str(last, "status");
            if ("COMPLETED".equals(status) || "STOPPED".equals(status) || "FAILED".equals(status)) return last;
            Thread.sleep(20);
        }
        throw new AssertionError("timeout waiting terminal for " + attemptId + ", last=" + last);
    }

    private static String sse(String userId, String attemptId, String afterSeq, String lastEventId) throws Exception {
        as(userId);
        ResponseEntity<StreamingResponseBody> resp = stream.open(attemptId, afterSeq, lastEventId);
        assertEquals(200, resp.getStatusCode().value());
        String ct = String.valueOf(resp.getHeaders().getContentType());
        assertTrue(ct.startsWith("text/event-stream"), ct);
        assertTrue(ct.contains("charset=utf-8") || ct.contains("charset=UTF-8"), ct);
        assertTrue(String.valueOf(resp.getHeaders().getCacheControl()).contains("no-cache"));
        assertEquals("no", resp.getHeaders().getFirst("X-Accel-Buffering"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        resp.getBody().writeTo(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    private record Frame(String id, String event, Map<String, Object> data) {}

    private static List<Frame> parseSse(String sse) {
        List<Frame> out = new ArrayList<>();
        for (String block : sse.split("\n\n")) {
            if (block.isBlank()) continue;
            String id = null;
            String event = null;
            String data = null;
            for (String line : block.split("\n")) {
                if (line.startsWith("id: ")) id = line.substring(4);
                else if (line.startsWith("event: ")) event = line.substring(7);
                else if (line.startsWith("data: ")) data = line.substring(6);
            }
            if (event != null && data != null) out.add(new Frame(id, event, Json.readMap(data)));
        }
        return out;
    }

    // ================================================================== helpers: fixtures

    private static final class MaterialFx {
        String materialId;
        String versionId;
        String title;
        List<String> chunkIds = new ArrayList<>();
    }

    private static final class Fx {
        String teacher;
        String student;
        String other;
        String course;
        String kb;
        List<MaterialFx> materials = new ArrayList<>();
    }

    private static Fx newFixture(String tag) {
        String key = tag + SEQ.incrementAndGet();
        Fx fx = new Fx();
        fx.teacher = insertUser("t_" + key, "TEACHER");
        fx.student = insertUser("s_" + key, "STUDENT");
        fx.other = insertUser("o_" + key, "STUDENT");
        String now = Times.now();
        fx.course = Ids.newId();
        db.insert("INSERT INTO course (id, name, description, teacher_id, status, row_version, created_at, updated_at) "
                + "VALUES (?,?,?,?,?,?,?,?)", fx.course, "测试课程-" + key, "", fx.teacher, "ACTIVE", 1, now, now);
        insertMember(fx.course, fx.teacher, "TEACHER");
        insertMember(fx.course, fx.student, "STUDENT");
        insertMember(fx.course, fx.other, "STUDENT");
        fx.kb = insertKb(fx.course, fx.teacher, "考核资料");
        return fx;
    }

    private static String insertUser(String username, String role) {
        String id = Ids.newId();
        String now = Times.now();
        db.insert("INSERT INTO app_user (id, username, username_normalized, display_name, password_hash, platform_role, status, "
                        + "auth_version, must_change_password, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                id, username, username.toLowerCase(), username, "x", role, "ACTIVE", 1, 0, now, now);
        return id;
    }

    private static void insertMember(String courseId, String userId, String role) {
        String now = Times.now();
        db.insert("INSERT INTO course_member (id, course_id, user_id, member_role, status, joined_at, created_at, updated_at) "
                + "VALUES (?,?,?,?,?,?,?,?)", Ids.newId(), courseId, userId, role, "ACTIVE", now, now, now);
    }

    private static String insertKb(String courseId, String createdBy, String name) {
        String id = Ids.newId();
        String now = Times.now();
        db.insert("INSERT INTO knowledge_base (id, course_id, name, description, created_by, created_at, updated_at) "
                + "VALUES (?,?,?,?,?,?,?)", id, courseId, name, "", createdBy, now, now);
        return id;
    }

    private static MaterialFx addMaterial(Fx fx, String title, List<String> texts) {
        String now = Times.now();
        String buildId = Ids.newId();
        String materialId = Ids.newId();
        String versionId = Ids.newId();
        StringBuilder joined = new StringBuilder();
        for (String t : texts) joined.append(t).append('\n');
        String sha = Json.sha256Hex(joined.toString());
        db.insert("INSERT INTO material (id, course_id, kb_id, title, status, effective_version_id, row_version, created_at, updated_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?)",
                materialId, fx.course, fx.kb, title, "PUBLISHED", versionId, 1, now, now);
        db.insert("INSERT INTO material_version (id, material_id, version_no, original_filename, file_type, mime_type, size_bytes, "
                        + "sha256, page_count, slide_count, extracted_char_count, status, index_build_id, embedding_space_id, chunk_count, "
                        + "warning_count, warnings_json, warning_digest, preview_revision, failure_code, failure_stage, retryable, "
                        + "retry_count, storage_key, created_by, processing_started_at, processed_at, published_by, published_at, "
                        + "superseded_at, cancelled_at, deleted_at, row_version, created_at, updated_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                versionId, materialId, 1, title + ".pdf", "PDF", "application/pdf", 1000L, sha, 10, null,
                joined.length(), "PUBLISHED", buildId, SPACE, texts.size(), 0, "[]", Json.sha256Hex("[]"), 1,
                null, null, 0, 0, null, fx.teacher, now, now, fx.teacher, now, null, null, null, 1, now, now);
        MaterialFx m = new MaterialFx();
        m.materialId = materialId;
        m.versionId = versionId;
        m.title = title;
        for (int i = 0; i < texts.size(); i++) {
            String text = texts.get(i);
            String chunkId = Ids.newId();
            int no = i + 1;
            db.insert("INSERT INTO version_chunk (id, version_id, chunk_no, text, search_text, locator_type, page_start, page_end, "
                            + "char_start, char_end, content_hash, index_build_id, embedding_space_id, token_count, locator_label, created_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    chunkId, versionId, no, text, text, "PDF", no, no, 0, text.length(), Json.sha256Hex(text),
                    buildId, SPACE, text.codePointCount(0, text.length()), "第 " + no + " 页", now);
            m.chunkIds.add(chunkId);
        }
        fx.materials.add(m);
        return m;
    }

    private static List<RetrievalPort.RetrievedChunk> allRetrieved(Fx fx) {
        List<RetrievalPort.RetrievedChunk> out = new ArrayList<>();
        for (MaterialFx m : fx.materials) {
            List<Map<String, Object>> rows = db.list("SELECT * FROM version_chunk WHERE version_id = ? ORDER BY chunk_no", m.versionId);
            for (Map<String, Object> row : rows) {
                int no = QaConstants.integer(row, "chunk_no", 1);
                Map<String, Object> locator = new LinkedHashMap<>();
                locator.put("type", "PDF");
                locator.put("pageStart", no);
                locator.put("pageEnd", no);
                out.add(new RetrievalPort.RetrievedChunk(
                        str(row, "id"), m.versionId, m.materialId, m.title, 1, "PDF", fx.kb, "考核资料",
                        no, str(row, "text"), locator, str(row, "locator_label"), 0.05));
            }
        }
        return out;
    }

    private static final class StubRetrieval implements RetrievalPort {
        volatile List<RetrievedChunk> chunks = List.of();
        volatile RuntimeException failure;

        void reset() {
            chunks = List.of();
            failure = null;
        }

        @Override
        public RetrievalOutcome retrieveForQa(List<String> allowedVersionIds, List<String> queries) {
            RuntimeException f = failure;
            if (f != null) throw f;
            List<RetrievedChunk> out = new ArrayList<>();
            for (RetrievedChunk c : chunks) {
                if (allowedVersionIds.contains(c.versionId())) out.add(c);
            }
            return new RetrievalOutcome(out, List.of(), false, List.of());
        }
    }
}
