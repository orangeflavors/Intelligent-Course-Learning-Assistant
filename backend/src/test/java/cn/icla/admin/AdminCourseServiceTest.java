package cn.icla.admin;

import cn.icla.admin.AdminDtos.AdminCourseDetail;
import cn.icla.admin.AdminDtos.AdminCourseSummary;
import cn.icla.admin.AdminDtos.KnowledgeBaseRef;
import cn.icla.admin.AdminDtos.TaskSummary;
import cn.icla.common.ApiException;
import cn.icla.common.Db;
import cn.icla.common.Json;
import cn.icla.common.PageResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** H2-backed service tests for B6-B8 (admin course metadata and status governance). */
class AdminCourseServiceTest {
    private AdminTestSupport h;

    @BeforeEach
    void setUp() {
        h = new AdminTestSupport();
        AdminTestSupport.adminLogin();
    }

    @AfterEach
    void tearDown() {
        AdminTestSupport.clearContext();
    }

    private void seedAdminAndTeacher() {
        h.seedUser(AdminTestSupport.ADMIN_ID, "admin", "平台管理员", "ADMIN", "ACTIVE", 1, false,
                "2026-01-01T00:00:00.000Z", null, null);
        h.seedUser(AdminTestSupport.TEACHER_ID, "teacher_li", "李老师", "TEACHER", "ACTIVE", 1, false,
                "2026-01-01T00:00:00.000Z", null, null);
    }

    private void seedStudents() {
        h.seedUser(AdminTestSupport.STUDENT_ID, "student_zhang", "张同学", "STUDENT", "ACTIVE", 1, false,
                "2026-01-01T00:00:00.000Z", null, null);
        h.seedUser(AdminTestSupport.STUDENT2_ID, "student_chen", "陈同学", "STUDENT", "ACTIVE", 1, false,
                "2026-01-01T00:00:00.000Z", null, null);
        h.seedUser("00000000-0000-7000-8000-000000000203", "student_removed", "已移除同学", "STUDENT", "ACTIVE",
                1, false, "2026-01-01T00:00:00.000Z", null, null);
    }

    private static List<String> ids(List<AdminCourseSummary> items) {
        List<String> out = new ArrayList<>();
        for (AdminCourseSummary s : items) out.add(s.id());
        return out;
    }

    private static ApiException apiError(int status, String code, Executable call) {
        ApiException ex = assertThrows(ApiException.class, call);
        assertEquals(status, ex.status().value(), "HTTP status for " + code);
        assertEquals(code, ex.code());
        return ex;
    }

    // ================================================================== B6

    @Test
    void b6_listComputesCountsFiltersSortsAndPaginationWithMetadataOnly() {
        seedAdminAndTeacher();
        seedStudents();

        h.seedCourse(AdminTestSupport.COURSE_ID, "数据库系统原理", "数据库课程说明", AdminTestSupport.TEACHER_ID,
                "ACTIVE", null, null, null, "2026-01-01T00:00:00.000Z", "2026-01-10T00:00:00.000Z");
        h.seedCourse(AdminTestSupport.COURSE2_ID, "操作系统", "操作系统课程说明", AdminTestSupport.TEACHER_ID,
                "DISABLED", "2026-01-04T00:00:00.000Z", AdminTestSupport.ADMIN_ID, "违规内容",
                "2026-01-03T00:00:00.000Z", "2026-01-04T00:00:00.000Z");
        h.seedCourse(AdminTestSupport.COURSE3_ID, "算法设计", "算法课程说明", AdminTestSupport.TEACHER_ID,
                "ACTIVE", null, null, null, "2026-01-02T00:00:00.000Z", "2026-01-02T00:00:00.000Z");

        // c1: 2 ACTIVE students + 1 REMOVED + 1 TEACHER -> memberCount 2
        h.seedMember("cm-1", AdminTestSupport.COURSE_ID, AdminTestSupport.STUDENT_ID, "STUDENT", "ACTIVE",
                "2026-01-05T00:00:00.000Z", null);
        h.seedMember("cm-2", AdminTestSupport.COURSE_ID, AdminTestSupport.STUDENT2_ID, "STUDENT", "ACTIVE",
                "2026-01-06T00:00:00.000Z", null);
        h.seedMember("cm-3", AdminTestSupport.COURSE_ID, "00000000-0000-7000-8000-000000000203", "STUDENT",
                "REMOVED", "2026-01-07T00:00:00.000Z", "2026-01-08T00:00:00.000Z");
        h.seedMember("cm-4", AdminTestSupport.COURSE_ID, AdminTestSupport.TEACHER_ID, "TEACHER", "ACTIVE",
                "2026-01-01T00:00:00.000Z", null);
        // c2: 1 ACTIVE student + 1 TEACHER -> memberCount 1; c3: only TEACHER -> 0
        h.seedMember("cm-5", AdminTestSupport.COURSE2_ID, AdminTestSupport.STUDENT_ID, "STUDENT", "ACTIVE",
                "2026-01-05T00:00:00.000Z", null);
        h.seedMember("cm-6", AdminTestSupport.COURSE2_ID, AdminTestSupport.TEACHER_ID, "TEACHER", "ACTIVE",
                "2026-01-03T00:00:00.000Z", null);
        h.seedMember("cm-7", AdminTestSupport.COURSE3_ID, AdminTestSupport.TEACHER_ID, "TEACHER", "ACTIVE",
                "2026-01-02T00:00:00.000Z", null);

        // c1 KBs: one non-deleted + one deleted -> knowledgeBaseCount 1
        h.seedKb(AdminTestSupport.KB_ID, AdminTestSupport.COURSE_ID, "考核资料", null, "2026-01-05T00:00:00.000Z");
        h.seedKb(AdminTestSupport.KB2_ID, AdminTestSupport.COURSE_ID, "已删知识库", "2026-01-06T00:00:00.000Z",
                "2026-01-05T00:00:00.000Z");
        h.seedKb("00000000-0000-7000-8000-000000000403", AdminTestSupport.COURSE2_ID, "操作系统资料", null,
                "2026-01-05T00:00:00.000Z");
        h.seedKb("00000000-0000-7000-8000-000000000404", AdminTestSupport.COURSE3_ID, "算法资料", null,
                "2026-01-05T00:00:00.000Z");

        // c1 materials: 2 non-deleted (one under a deleted KB) + 1 deleted -> materialCount 2
        h.seedMaterial(AdminTestSupport.MATERIAL_ID, AdminTestSupport.COURSE_ID, AdminTestSupport.KB_ID,
                "内部资料标题不可外泄", "UNPUBLISHED", null, "2026-01-07T00:00:00.000Z");
        h.seedMaterial(AdminTestSupport.MATERIAL2_ID, AdminTestSupport.COURSE_ID, AdminTestSupport.KB_ID,
                "已删资料标题不可外泄", "DELETED", "2026-01-08T00:00:00.000Z", "2026-01-07T00:00:00.000Z");
        h.seedMaterial(AdminTestSupport.MATERIAL3_ID, AdminTestSupport.COURSE_ID, AdminTestSupport.KB2_ID,
                "已删知识库下的资料标题", "UNPUBLISHED", null, "2026-01-07T00:00:00.000Z");
        h.seedMaterial("00000000-0000-7000-8000-000000000504", AdminTestSupport.COURSE2_ID,
                "00000000-0000-7000-8000-000000000403", "操作系统资料标题不可外泄", "PUBLISHED", null,
                "2026-01-07T00:00:00.000Z");

        PageResult<AdminCourseSummary> all = h.courseService.list(Map.of());
        assertEquals(3, all.total());
        assertEquals(1, all.page());
        assertEquals(20, all.pageSize());
        assertEquals(1, all.totalPages());
        assertEquals(List.of(AdminTestSupport.COURSE2_ID, AdminTestSupport.COURSE3_ID, AdminTestSupport.COURSE_ID),
                ids(all.items()), "createdAt DESC, id DESC");

        AdminCourseSummary c1 = all.items().get(2);
        assertEquals("数据库系统原理", c1.name());
        assertEquals("数据库课程说明", c1.description());
        assertEquals("ACTIVE", c1.status());
        assertEquals(AdminTestSupport.TEACHER_ID, c1.teacher().id());
        assertEquals("李老师", c1.teacher().displayName());
        assertEquals(2L, c1.memberCount());
        assertEquals(1L, c1.knowledgeBaseCount());
        assertEquals(2L, c1.materialCount());
        assertEquals("2026-01-01T00:00:00.000Z", c1.createdAt());
        assertEquals("2026-01-10T00:00:00.000Z", c1.updatedAt());
        assertNull(c1.disabledAt());
        assertNull(c1.disabledReason());

        AdminCourseSummary c2 = all.items().get(0);
        assertEquals("DISABLED", c2.status());
        assertEquals(1L, c2.memberCount());
        assertEquals(1L, c2.knowledgeBaseCount());
        assertEquals(1L, c2.materialCount());
        assertEquals("2026-01-04T00:00:00.000Z", c2.disabledAt());
        assertEquals("违规内容", c2.disabledReason());
        assertEquals(0L, all.items().get(1).memberCount());
        assertEquals(0L, all.items().get(1).materialCount());

        // status filter
        assertEquals(List.of(AdminTestSupport.COURSE2_ID),
                ids(h.courseService.list(Map.of("status", "DISABLED")).items()));
        assertEquals(List.of(AdminTestSupport.COURSE3_ID, AdminTestSupport.COURSE_ID),
                ids(h.courseService.list(Map.of("status", "ACTIVE")).items()));
        assertEquals(0, h.courseService.list(Map.of("status", "ACTIVE", "keyword", "操作系统")).total());

        // keyword matches course name only (not description, not teacher name, not KB/material names)
        assertEquals(List.of(AdminTestSupport.COURSE2_ID, AdminTestSupport.COURSE_ID),
                ids(h.courseService.list(Map.of("keyword", "系统")).items()));
        assertEquals(List.of(AdminTestSupport.COURSE_ID),
                ids(h.courseService.list(Map.of("keyword", "  数据库  ")).items()));
        assertEquals(0, h.courseService.list(Map.of("keyword", "数据库课程说明")).total());
        assertEquals(0, h.courseService.list(Map.of("keyword", "李老师")).total());
        PageResult<AdminCourseSummary> none = h.courseService.list(Map.of("keyword", "不存在"));
        assertEquals(0, none.total());
        assertEquals(0, none.totalPages());
        assertTrue(none.items().isEmpty());

        // pagination
        PageResult<AdminCourseSummary> p1 = h.courseService.list(Map.of("pageSize", "2"));
        assertEquals(List.of(AdminTestSupport.COURSE2_ID, AdminTestSupport.COURSE3_ID), ids(p1.items()));
        assertEquals(2, p1.totalPages());
        assertEquals(3, p1.total());
        PageResult<AdminCourseSummary> p2 = h.courseService.list(Map.of("page", "2", "pageSize", "2"));
        assertEquals(List.of(AdminTestSupport.COURSE_ID), ids(p2.items()));
        PageResult<AdminCourseSummary> beyond = h.courseService.list(Map.of("page", "3", "pageSize", "2"));
        assertTrue(beyond.items().isEmpty());
        assertEquals(3, beyond.total());
        assertEquals(2, beyond.totalPages());

        // Metadata-only: no material titles, KB names, bodies or credentials in the list response.
        String json = Json.write(all);
        assertFalse(json.contains("内部资料标题不可外泄"));
        assertFalse(json.contains("已删资料标题不可外泄"));
        assertFalse(json.contains("操作系统资料标题不可外泄"));
        assertFalse(json.contains("考核资料"));
        assertFalse(json.contains("materialTitle"));
        assertFalse(json.contains("materialId"));
        assertFalse(json.contains("originalFilename"));
        assertFalse(json.contains("password"));
        assertFalse(json.contains("token"));
        assertFalse(json.contains("chunk"));

        apiError(422, "VALIDATION_FAILED", () -> h.courseService.list(Map.of("status", "BANNED")));
        apiError(422, "VALIDATION_FAILED", () -> h.courseService.list(Map.of("status", "disabled")));
        apiError(422, "VALIDATION_FAILED", () -> h.courseService.list(Map.of("pageSize", "101")));
        apiError(422, "VALIDATION_FAILED", () -> h.courseService.list(Map.of("page", "0")));
        apiError(422, "VALIDATION_FAILED", () -> h.courseService.list(Map.of("keyword", "k".repeat(101))));

        AdminTestSupport.loginAs(AdminTestSupport.TEACHER_ID, "teacher_li", "TEACHER");
        apiError(403, "FORBIDDEN", () -> h.courseService.list(Map.of()));
    }

    @Test
    void b6_keywordIsCaseInsensitiveAndWildcardsAreLiteral() {
        seedAdminAndTeacher();
        h.seedCourse(AdminTestSupport.COURSE_ID, "Database Basics", AdminTestSupport.TEACHER_ID, "ACTIVE",
                "2026-01-01T00:00:00.000Z");
        h.seedCourse(AdminTestSupport.COURSE2_ID, "100%通过指南", AdminTestSupport.TEACHER_ID, "ACTIVE",
                "2026-01-02T00:00:00.000Z");
        h.seedCourse(AdminTestSupport.COURSE3_ID, "100_通过指南", AdminTestSupport.TEACHER_ID, "ACTIVE",
                "2026-01-03T00:00:00.000Z");
        h.seedCourse("00000000-0000-7000-8000-000000000304", "Wow! 课程", AdminTestSupport.TEACHER_ID, "ACTIVE",
                "2026-01-04T00:00:00.000Z");

        assertEquals(List.of(AdminTestSupport.COURSE_ID),
                ids(h.courseService.list(Map.of("keyword", "database")).items()));
        assertEquals(List.of(AdminTestSupport.COURSE_ID),
                ids(h.courseService.list(Map.of("keyword", "BASICS")).items()));
        assertEquals(List.of(AdminTestSupport.COURSE2_ID),
                ids(h.courseService.list(Map.of("keyword", "%")).items()), "% must be literal");
        assertEquals(List.of(AdminTestSupport.COURSE3_ID),
                ids(h.courseService.list(Map.of("keyword", "_")).items()), "_ must be literal");
        assertEquals(List.of("00000000-0000-7000-8000-000000000304"),
                ids(h.courseService.list(Map.of("keyword", "!")).items()), "! must be literal");
        assertEquals(List.of(AdminTestSupport.COURSE3_ID, AdminTestSupport.COURSE2_ID),
                ids(h.courseService.list(Map.of("keyword", "100")).items()));
        assertEquals(4, h.courseService.list(Map.of("keyword", "  ")).total(), "blank keyword is ignored");
    }

    // ================================================================== B7

    @Test
    void b7_detailReturnsKbNamesCountsTaskSummaryAndNoContent() {
        seedAdminAndTeacher();
        seedStudents();

        h.seedCourse(AdminTestSupport.COURSE_ID, "数据库系统原理", "数据库课程说明", AdminTestSupport.TEACHER_ID,
                "ACTIVE", null, null, null, "2026-01-01T00:00:00.000Z", "2026-01-10T00:00:00.000Z");
        h.seedCourse(AdminTestSupport.COURSE2_ID, "操作系统", "操作系统课程说明", AdminTestSupport.TEACHER_ID,
                "ACTIVE", null, null, null, "2026-01-02T00:00:00.000Z", "2026-01-02T00:00:00.000Z");
        h.seedCourse(AdminTestSupport.COURSE3_ID, "算法设计", "算法课程说明", AdminTestSupport.TEACHER_ID,
                "ACTIVE", null, null, null, "2026-01-03T00:00:00.000Z", "2026-01-03T00:00:00.000Z");
        h.seedMember("dm-1", AdminTestSupport.COURSE_ID, AdminTestSupport.STUDENT_ID, "STUDENT", "ACTIVE",
                "2026-01-05T00:00:00.000Z", null);
        h.seedMember("dm-2", AdminTestSupport.COURSE_ID, AdminTestSupport.TEACHER_ID, "TEACHER", "ACTIVE",
                "2026-01-01T00:00:00.000Z", null);

        h.seedKb(AdminTestSupport.KB_ID, AdminTestSupport.COURSE_ID, "考核资料", null, "2026-01-05T00:00:00.000Z");
        h.seedKb(AdminTestSupport.KB2_ID, AdminTestSupport.COURSE_ID, "实验资料", null, "2026-01-06T00:00:00.000Z");
        h.seedKb("00000000-0000-7000-8000-000000000403", AdminTestSupport.COURSE_ID, "已删知识库",
                "2026-01-07T00:00:00.000Z", "2026-01-05T00:00:00.000Z");
        h.seedKb("00000000-0000-7000-8000-000000000404", AdminTestSupport.COURSE2_ID, "别的课程知识库", null,
                "2026-01-05T00:00:00.000Z");

        h.seedMaterial(AdminTestSupport.MATERIAL_ID, AdminTestSupport.COURSE_ID, AdminTestSupport.KB_ID,
                "内部资料标题不可外泄", "PUBLISHED", null, "2026-01-07T00:00:00.000Z");
        h.seedMaterial(AdminTestSupport.MATERIAL2_ID, AdminTestSupport.COURSE_ID, AdminTestSupport.KB_ID,
                "已删资料标题不可外泄", "DELETED", "2026-01-08T00:00:00.000Z", "2026-01-07T00:00:00.000Z");
        h.seedMaterial(AdminTestSupport.MATERIAL3_ID, AdminTestSupport.COURSE_ID, AdminTestSupport.KB2_ID,
                "实验资料标题不可外泄", "UNPUBLISHED", null, "2026-01-07T00:00:00.000Z");
        h.seedMaterial("00000000-0000-7000-8000-000000000504", AdminTestSupport.COURSE_ID,
                "00000000-0000-7000-8000-000000000403", "已删知识库资料标题", "UNPUBLISHED", null,
                "2026-01-07T00:00:00.000Z");
        h.seedMaterial("00000000-0000-7000-8000-000000000505", AdminTestSupport.COURSE2_ID,
                "00000000-0000-7000-8000-000000000404", "别的课程资料", "PUBLISHED", null,
                "2026-01-07T00:00:00.000Z");

        h.seedVersion(AdminTestSupport.VERSION_ID, AdminTestSupport.MATERIAL_ID, 1, "PUBLISHED",
                "2026-01-07T00:00:00.000Z");
        h.seedVersion(AdminTestSupport.VERSION2_ID, AdminTestSupport.MATERIAL3_ID, 1, "PENDING_PUBLISH",
                "2026-01-07T00:00:00.000Z");
        h.seedVersion("00000000-0000-7000-8000-000000000605", "00000000-0000-7000-8000-000000000505", 1,
                "PUBLISHED", "2026-01-07T00:00:00.000Z");

        // This course: QUEUED x2, RUNNING x1, FAILED x1, SUCCEEDED x1, CANCELLED x1.
        h.seedTask(AdminTestSupport.TASK_ID, AdminTestSupport.VERSION_ID, 1, "QUEUED", "QUEUED", 0,
                null, null, false, "req-task-1", "2026-01-08T00:00:00.000Z", null, null);
        h.seedTask(AdminTestSupport.TASK2_ID, AdminTestSupport.VERSION_ID, 2, "QUEUED", "QUEUED", 0,
                null, null, true, "req-task-2", "2026-01-08T00:01:00.000Z", null, null);
        h.seedTask(AdminTestSupport.TASK3_ID, AdminTestSupport.VERSION_ID, 3, "RUNNING", "EMBEDDING", 40,
                null, null, true, "req-task-3", "2026-01-08T00:02:00.000Z", "2026-01-08T00:02:01.000Z", null);
        h.seedTask(AdminTestSupport.TASK4_ID, AdminTestSupport.VERSION2_ID, 1, "FAILED", "PARSING", 100,
                "NO_EXTRACTABLE_TEXT", "未提取到可解析文本", false, "req-task-4", "2026-01-08T00:03:00.000Z",
                "2026-01-08T00:03:01.000Z", "2026-01-08T00:03:02.500Z");
        h.seedTask("00000000-0000-7000-8000-000000000705", AdminTestSupport.VERSION_ID, 4, "SUCCEEDED", "DONE",
                100, null, null, false, "req-task-5", "2026-01-08T00:04:00.000Z", "2026-01-08T00:04:01.000Z",
                "2026-01-08T00:04:05.000Z");
        h.seedTask("00000000-0000-7000-8000-000000000706", AdminTestSupport.VERSION2_ID, 2, "CANCELLED", "QUEUED",
                0, null, null, false, "req-task-6", "2026-01-08T00:05:00.000Z", null, null);
        // Another course's FAILED task must not leak into this course's summary.
        h.seedTask("00000000-0000-7000-8000-000000000707", "00000000-0000-7000-8000-000000000605", 1, "FAILED",
                "PARSING", 100, "DOCUMENT_PARSE_FAILED", "文档解析失败", false, "req-task-7",
                "2026-01-08T00:06:00.000Z", "2026-01-08T00:06:01.000Z", "2026-01-08T00:06:02.000Z");

        AdminCourseDetail detail = h.courseService.detail(AdminTestSupport.COURSE_ID);
        assertEquals(AdminTestSupport.COURSE_ID, detail.id());
        assertEquals("数据库系统原理", detail.name());
        assertEquals("数据库课程说明", detail.description());
        assertEquals("ACTIVE", detail.status());
        assertEquals(AdminTestSupport.TEACHER_ID, detail.teacher().id());
        assertEquals("李老师", detail.teacher().displayName());
        assertEquals(1L, detail.memberCount());
        assertEquals(2L, detail.knowledgeBaseCount());
        assertEquals(3L, detail.materialCount(), "non-deleted materials, including the one in the deleted KB");
        assertEquals("2026-01-01T00:00:00.000Z", detail.createdAt());
        assertEquals("2026-01-10T00:00:00.000Z", detail.updatedAt());
        assertNull(detail.disabledAt());
        assertNull(detail.disabledReason());

        assertEquals(2, detail.knowledgeBases().size());
        KnowledgeBaseRef kb1 = detail.knowledgeBases().get(0);
        assertEquals(AdminTestSupport.KB_ID, kb1.id());
        assertEquals("考核资料", kb1.name());
        assertEquals(1L, kb1.materialCount(), "deleted material is not counted");
        KnowledgeBaseRef kb2 = detail.knowledgeBases().get(1);
        assertEquals(AdminTestSupport.KB2_ID, kb2.id());
        assertEquals("实验资料", kb2.name());
        assertEquals(1L, kb2.materialCount());

        TaskSummary tasks = detail.taskSummary();
        assertEquals(2L, tasks.queued());
        assertEquals(1L, tasks.running());
        assertEquals(1L, tasks.failed());

        // No material titles, bodies, version/chunk details or questions in the detail response.
        String json = Json.write(detail);
        assertFalse(json.contains("内部资料标题不可外泄"));
        assertFalse(json.contains("已删资料标题不可外泄"));
        assertFalse(json.contains("实验资料标题不可外泄"));
        assertFalse(json.contains("已删知识库资料标题"));
        assertFalse(json.contains("别的课程资料"));
        assertFalse(json.contains("materialId"));
        assertFalse(json.contains("materialTitle"));
        assertFalse(json.contains("versionNo"));
        assertFalse(json.contains("originalFilename"));
        assertFalse(json.contains("chunk"));
        assertFalse(json.contains("question"));
        assertFalse(json.contains("answer"));
        assertFalse(json.contains("password"));
        assertFalse(json.contains("token"));

        // A course with no KBs/tasks yields empty lists and zero counts.
        AdminCourseDetail empty = h.courseService.detail(AdminTestSupport.COURSE3_ID);
        assertTrue(empty.knowledgeBases().isEmpty());
        assertEquals(0L, empty.taskSummary().queued());
        assertEquals(0L, empty.taskSummary().running());
        assertEquals(0L, empty.taskSummary().failed());

        apiError(404, "COURSE_NOT_FOUND", () -> h.courseService.detail("00000000-0000-7000-8000-0000000009ff"));
        apiError(404, "COURSE_NOT_FOUND", () -> h.courseService.detail("not-a-uuid"));
        AdminTestSupport.loginAs(AdminTestSupport.TEACHER_ID, "teacher_li", "TEACHER");
        apiError(403, "FORBIDDEN", () -> h.courseService.detail(AdminTestSupport.COURSE_ID));
    }

    // ================================================================== B8

    @Test
    void b8_disableAndEnableTouchOnlyTheCourseRowAndAuditGovernance() {
        seedAdminAndTeacher();
        seedStudents();
        h.seedCourse(AdminTestSupport.COURSE_ID, "数据库系统原理", "数据库课程说明", AdminTestSupport.TEACHER_ID,
                "ACTIVE", null, null, null, "2026-01-01T00:00:00.000Z", "2026-01-01T00:00:00.000Z");
        h.seedMember("gm-1", AdminTestSupport.COURSE_ID, AdminTestSupport.STUDENT_ID, "STUDENT", "ACTIVE",
                "2026-01-05T00:00:00.000Z", null);
        h.seedKb(AdminTestSupport.KB_ID, AdminTestSupport.COURSE_ID, "考核资料", null, "2026-01-05T00:00:00.000Z");
        h.seedMaterial(AdminTestSupport.MATERIAL_ID, AdminTestSupport.COURSE_ID, AdminTestSupport.KB_ID,
                "内部资料标题不可外泄", "PUBLISHED", null, "2026-01-07T00:00:00.000Z");
        h.seedVersion(AdminTestSupport.VERSION_ID, AdminTestSupport.MATERIAL_ID, 1, "PUBLISHED",
                "2026-01-07T00:00:00.000Z");
        h.seedTask(AdminTestSupport.TASK_ID, AdminTestSupport.VERSION_ID, 1, "QUEUED", "QUEUED", 0, null, null,
                true, "req-task-1", "2026-01-08T00:00:00.000Z", null, null);
        h.seedInvite("00000000-0000-7000-8000-000000000801", AdminTestSupport.COURSE_ID,
                "2026-01-09T00:00:00.000Z");
        h.seedQaAttempt("00000000-0000-7000-8000-000000000901", "GENERATING", "GENERATING",
                "2026-01-10T00:00:00.000Z");

        // Snapshots of rows that B8 must NOT touch (D-11: no data deletion, no invite revocation,
        // no task cancellation; QA attempts are stopped by the QA module's own status check).
        Map<String, Object> materialBefore = h.db.one("SELECT * FROM material WHERE id = ?",
                AdminTestSupport.MATERIAL_ID);
        Map<String, Object> kbBefore = h.db.one("SELECT * FROM knowledge_base WHERE id = ?", AdminTestSupport.KB_ID);
        Map<String, Object> taskBefore = h.db.one("SELECT * FROM ingest_task WHERE id = ?",
                AdminTestSupport.TASK_ID);
        Map<String, Object> inviteBefore = h.db.one("SELECT * FROM course_invite WHERE id = ?",
                "00000000-0000-7000-8000-000000000801");
        Map<String, Object> qaBefore = h.db.one("SELECT * FROM qa_attempt WHERE id = ?",
                "00000000-0000-7000-8000-000000000901");
        long qaSessionCountBefore = h.db.count("SELECT COUNT(*) FROM qa_session");

        Map<String, Object> disable = new LinkedHashMap<>();
        disable.put("status", "DISABLED");
        disable.put("reason", "  违规内容  ");
        AdminCourseSummary disabled = h.courseService.setStatus(AdminTestSupport.COURSE_ID, disable);

        assertEquals("DISABLED", disabled.status());
        assertEquals("违规内容", disabled.disabledReason());
        assertNotNull(disabled.disabledAt());
        assertEquals(AdminTestSupport.TEACHER_ID, disabled.teacher().id());
        assertEquals("李老师", disabled.teacher().displayName());
        assertEquals(1L, disabled.memberCount());
        assertEquals(1L, disabled.knowledgeBaseCount());
        assertEquals(1L, disabled.materialCount());
        assertEquals("2026-01-01T00:00:00.000Z", disabled.createdAt());

        Map<String, Object> courseRow = h.db.one("SELECT * FROM course WHERE id = ?", AdminTestSupport.COURSE_ID);
        assertEquals("DISABLED", Db.str(courseRow, "status"));
        assertEquals(disabled.disabledAt(), Db.str(courseRow, "disabled_at"));
        assertEquals(AdminTestSupport.ADMIN_ID, Db.str(courseRow, "disabled_by"));
        assertEquals("违规内容", Db.str(courseRow, "disabled_reason"));
        assertEquals(2, Db.integer(courseRow, "row_version", 0));
        assertEquals("2026-01-01T00:00:00.000Z", Db.str(courseRow, "created_at"));

        List<Map<String, Object>> disabledAudits = h.auditRows("COURSE_DISABLED");
        assertEquals(1, disabledAudits.size());
        Map<String, Object> da = disabledAudits.get(0);
        assertEquals("COURSE", Db.str(da, "audience"), "COURSE audit audience (visible to B9 and E17)");
        assertEquals("COURSE", Db.str(da, "object_type"));
        assertEquals(AdminTestSupport.COURSE_ID, Db.str(da, "object_id"));
        assertEquals(AdminTestSupport.COURSE_ID, Db.str(da, "course_id"));
        assertEquals("SUCCESS", Db.str(da, "result"));
        assertEquals(AdminTestSupport.ADMIN_ID, Db.str(da, "actor_user_id"));
        assertEquals("ADMIN", Db.str(da, "actor_role"));
        Map<String, Object> dm = h.metadata(da);
        assertEquals("ACTIVE", dm.get("fromStatus"));
        assertEquals("DISABLED", dm.get("toStatus"));
        assertEquals("违规内容", dm.get("reason"));
        assertFalse(Db.str(da, "metadata_json").contains("内部资料标题"));

        // Only the course row changed.
        assertEquals(materialBefore, h.db.one("SELECT * FROM material WHERE id = ?", AdminTestSupport.MATERIAL_ID));
        assertEquals(kbBefore, h.db.one("SELECT * FROM knowledge_base WHERE id = ?", AdminTestSupport.KB_ID));
        assertEquals(taskBefore, h.db.one("SELECT * FROM ingest_task WHERE id = ?", AdminTestSupport.TASK_ID));
        assertEquals(inviteBefore, h.db.one("SELECT * FROM course_invite WHERE id = ?",
                "00000000-0000-7000-8000-000000000801"));
        assertEquals(qaBefore, h.db.one("SELECT * FROM qa_attempt WHERE id = ?",
                "00000000-0000-7000-8000-000000000901"), "B8 must not write qa_attempt directly");
        assertEquals(qaSessionCountBefore, h.db.count("SELECT COUNT(*) FROM qa_session"));

        // Repeat same state: 200 current metadata, no second audit, no row_version/time churn.
        String firstDisabledAt = disabled.disabledAt();
        String firstUpdatedAt = disabled.updatedAt();
        AdminCourseSummary repeat = h.courseService.setStatus(AdminTestSupport.COURSE_ID,
                Map.of("status", "DISABLED", "reason", "重复请求"));
        assertEquals("DISABLED", repeat.status());
        assertEquals(firstDisabledAt, repeat.disabledAt());
        assertEquals(1, h.auditCount("COURSE_DISABLED"));
        Map<String, Object> afterRepeat = h.db.one("SELECT * FROM course WHERE id = ?", AdminTestSupport.COURSE_ID);
        assertEquals(2, Db.integer(afterRepeat, "row_version", 0));
        assertEquals(firstUpdatedAt, Db.str(afterRepeat, "updated_at"));
        assertEquals(firstDisabledAt, Db.str(afterRepeat, "disabled_at"));

        // Restore: only ACTIVE (disabled markers cleared) + COURSE_ENABLED audit.
        AdminCourseSummary enabled = h.courseService.setStatus(AdminTestSupport.COURSE_ID,
                Map.of("status", "ACTIVE", "reason", "整改完成"));
        assertEquals("ACTIVE", enabled.status());
        assertNull(enabled.disabledAt());
        assertNull(enabled.disabledReason());
        Map<String, Object> restored = h.db.one("SELECT * FROM course WHERE id = ?", AdminTestSupport.COURSE_ID);
        assertEquals("ACTIVE", Db.str(restored, "status"));
        assertNull(Db.str(restored, "disabled_at"));
        assertNull(Db.str(restored, "disabled_by"));
        assertNull(Db.str(restored, "disabled_reason"));
        assertEquals(3, Db.integer(restored, "row_version", 0));
        assertEquals("2026-01-01T00:00:00.000Z", Db.str(restored, "created_at"));

        List<Map<String, Object>> enabledAudits = h.auditRows("COURSE_ENABLED");
        assertEquals(1, enabledAudits.size());
        Map<String, Object> ea = enabledAudits.get(0);
        assertEquals("COURSE", Db.str(ea, "audience"));
        assertEquals(AdminTestSupport.COURSE_ID, Db.str(ea, "course_id"));
        assertEquals(AdminTestSupport.COURSE_ID, Db.str(ea, "object_id"));
        assertEquals("COURSE", Db.str(ea, "object_type"));
        Map<String, Object> em = h.metadata(ea);
        assertEquals("DISABLED", em.get("fromStatus"));
        assertEquals("ACTIVE", em.get("toStatus"));
        assertEquals("整改完成", em.get("reason"));

        assertEquals(materialBefore, h.db.one("SELECT * FROM material WHERE id = ?", AdminTestSupport.MATERIAL_ID));
        assertEquals(taskBefore, h.db.one("SELECT * FROM ingest_task WHERE id = ?", AdminTestSupport.TASK_ID));
        assertEquals(inviteBefore, h.db.one("SELECT * FROM course_invite WHERE id = ?",
                "00000000-0000-7000-8000-000000000801"));
        assertEquals(qaBefore, h.db.one("SELECT * FROM qa_attempt WHERE id = ?",
                "00000000-0000-7000-8000-000000000901"));

        // Repeat restore: no extra audit.
        AdminCourseSummary repeatEnable = h.courseService.setStatus(AdminTestSupport.COURSE_ID,
                Map.of("status", "ACTIVE"));
        assertEquals("ACTIVE", repeatEnable.status());
        assertEquals(1, h.auditCount("COURSE_ENABLED"));
        assertEquals(3, Db.integer(h.db.one("SELECT * FROM course WHERE id = ?", AdminTestSupport.COURSE_ID),
                "row_version", 0));
    }

    @Test
    void b8_reasonIsOptionalAndOmittedFromMetadataWhenAbsent() {
        seedAdminAndTeacher();
        h.seedCourse(AdminTestSupport.COURSE_ID, "数据库系统原理", AdminTestSupport.TEACHER_ID, "ACTIVE",
                "2026-01-01T00:00:00.000Z");

        AdminCourseSummary disabled = h.courseService.setStatus(AdminTestSupport.COURSE_ID,
                Map.of("status", "DISABLED"));
        assertEquals("DISABLED", disabled.status());
        assertNull(disabled.disabledReason());
        assertNotNull(disabled.disabledAt());
        Map<String, Object> row = h.db.one("SELECT * FROM course WHERE id = ?", AdminTestSupport.COURSE_ID);
        assertNull(Db.str(row, "disabled_reason"));
        assertEquals(AdminTestSupport.ADMIN_ID, Db.str(row, "disabled_by"));

        Map<String, Object> meta = h.metadata(h.auditRows("COURSE_DISABLED").get(0));
        assertFalse(meta.containsKey("reason"), "no reason provided -> no reason metadata key");

        // Enabling also accepts an optional reason; blank reason is normalised away.
        AdminCourseSummary enabled = h.courseService.setStatus(AdminTestSupport.COURSE_ID,
                Map.of("status", "ACTIVE", "reason", "   "));
        assertEquals("ACTIVE", enabled.status());
        assertNull(enabled.disabledAt());
        assertFalse(h.metadata(h.auditRows("COURSE_ENABLED").get(0)).containsKey("reason"));
    }

    @Test
    void b8_rejectsInvalidInputUnknownCourseAndNonAdmin() {
        seedAdminAndTeacher();
        h.seedCourse(AdminTestSupport.COURSE_ID, "数据库系统原理", AdminTestSupport.TEACHER_ID, "ACTIVE",
                "2026-01-01T00:00:00.000Z");

        apiError(422, "VALIDATION_FAILED", () -> h.courseService.setStatus(AdminTestSupport.COURSE_ID, null));
        apiError(422, "VALIDATION_FAILED",
                () -> h.courseService.setStatus(AdminTestSupport.COURSE_ID, Map.of("status", "DELETED")));
        apiError(422, "VALIDATION_FAILED",
                () -> h.courseService.setStatus(AdminTestSupport.COURSE_ID, Map.of("status", "disabled")));
        apiError(422, "VALIDATION_FAILED", () -> h.courseService.setStatus(AdminTestSupport.COURSE_ID,
                Map.of("status", "DISABLED", "reason", "a".repeat(201))));
        apiError(422, "VALIDATION_FAILED", () -> h.courseService.setStatus(AdminTestSupport.COURSE_ID,
                Map.of("status", "DISABLED", "reason", 7)));

        apiError(404, "COURSE_NOT_FOUND", () -> h.courseService.setStatus(
                "00000000-0000-7000-8000-0000000009ff", Map.of("status", "DISABLED")));
        apiError(404, "COURSE_NOT_FOUND", () -> h.courseService.setStatus("not-a-uuid",
                Map.of("status", "DISABLED")));

        // Rejected requests change nothing and write no audit.
        assertEquals("ACTIVE", Db.str(h.db.one("SELECT * FROM course WHERE id = ?", AdminTestSupport.COURSE_ID),
                "status"));
        assertEquals(0, h.auditCount("COURSE_DISABLED"));
        assertEquals(0, h.auditCount("COURSE_ENABLED"));

        AdminTestSupport.loginAs(AdminTestSupport.TEACHER_ID, "teacher_li", "TEACHER");
        apiError(403, "FORBIDDEN", () -> h.courseService.setStatus(AdminTestSupport.COURSE_ID,
                Map.of("status", "DISABLED")));
        assertEquals(0, h.auditCount("COURSE_DISABLED"));
    }
}
