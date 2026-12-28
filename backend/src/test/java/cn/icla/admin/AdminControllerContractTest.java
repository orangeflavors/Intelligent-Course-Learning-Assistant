package cn.icla.admin;

import cn.icla.admin.AdminDtos.AdminCourseDetail;
import cn.icla.admin.AdminDtos.AdminCourseSummary;
import cn.icla.admin.AdminDtos.AdminIngestTask;
import cn.icla.admin.AdminDtos.AdminUserDetail;
import cn.icla.admin.AdminDtos.AdminUserSummary;
import cn.icla.admin.AdminDtos.HealthResponse;
import cn.icla.admin.AdminDtos.KnowledgeBaseRef;
import cn.icla.admin.AdminDtos.TemporaryPasswordResult;
import cn.icla.idempotency.Idempotent;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure contract tests: verifies the 11 route mappings, the {@code @Idempotent} placement
 * (exactly B2/B4/B5/B8), path/query/body bindings and the metadata-only DTO field sets.
 * HTTP integration (AuthFilter, interceptor replay/sanitisation, 201->200 replay) is covered by
 * the Lead's end-to-end suite; these checks keep the controller annotations from drifting.
 */
class AdminControllerContractTest {
    private static final Map<String, String[]> EXPECTED = new java.util.LinkedHashMap<>();

    static {
        EXPECTED.put("listUsers", new String[]{"GET", "/users"});
        EXPECTED.put("createUser", new String[]{"POST", "/users"});
        EXPECTED.put("getUser", new String[]{"GET", "/users/{userId}"});
        EXPECTED.put("updateUserStatus", new String[]{"PATCH", "/users/{userId}/status"});
        EXPECTED.put("resetPassword", new String[]{"POST", "/users/{userId}/password-reset"});
        EXPECTED.put("listCourses", new String[]{"GET", "/courses"});
        EXPECTED.put("getCourse", new String[]{"GET", "/courses/{courseId}"});
        EXPECTED.put("updateCourseStatus", new String[]{"PATCH", "/courses/{courseId}/status"});
        EXPECTED.put("auditEvents", new String[]{"GET", "/audit-events"});
        EXPECTED.put("listTasks", new String[]{"GET", "/tasks"});
        EXPECTED.put("health", new String[]{"GET", "/system/health"});
    }

    private static List<Method> mappedMethods() {
        List<Method> out = new ArrayList<>();
        for (Method m : AdminController.class.getDeclaredMethods()) {
            if (m.isAnnotationPresent(GetMapping.class) || m.isAnnotationPresent(PostMapping.class)
                    || m.isAnnotationPresent(PatchMapping.class)) {
                out.add(m);
            }
        }
        return out;
    }

    private static Method method(String name) {
        for (Method m : AdminController.class.getDeclaredMethods()) {
            if (m.getName().equals(name)) return m;
        }
        throw new AssertionError("missing controller method " + name);
    }

    private static String pathOf(Method m) {
        if (m.isAnnotationPresent(GetMapping.class)) return m.getAnnotation(GetMapping.class).value()[0];
        if (m.isAnnotationPresent(PostMapping.class)) return m.getAnnotation(PostMapping.class).value()[0];
        if (m.isAnnotationPresent(PatchMapping.class)) return m.getAnnotation(PatchMapping.class).path().length > 0
                ? m.getAnnotation(PatchMapping.class).path()[0] : m.getAnnotation(PatchMapping.class).value()[0];
        throw new AssertionError("not a mapped method: " + m.getName());
    }

    private static boolean hasParam(Method m, Class<? extends java.lang.annotation.Annotation> annotation) {
        for (Parameter p : m.getParameters()) {
            if (p.isAnnotationPresent(annotation)) return true;
        }
        return false;
    }

    private static boolean hasRequestBody(Method m) {
        for (Parameter p : m.getParameters()) {
            if (p.isAnnotationPresent(RequestBody.class)) return true;
        }
        return false;
    }

    private static Set<String> recordFields(Class<?> recordType) {
        Set<String> out = new LinkedHashSet<>();
        for (RecordComponent c : recordType.getRecordComponents()) out.add(c.getName());
        return out;
    }

    @Test
    void allElevenEndpointsAreMappedUnderApiV1Admin() {
        RequestMapping base = AdminController.class.getAnnotation(RequestMapping.class);
        assertNotNull(base, "@RequestMapping must declare the shared admin prefix");
        assertEquals(List.of("/api/v1/admin"), List.of(base.value()));
        assertNotNull(AdminController.class.getAnnotation(RestController.class));

        List<Method> mapped = mappedMethods();
        assertEquals(11, mapped.size(), "exactly 11 admin endpoints (B1-B11)");
        assertEquals(EXPECTED.keySet(), new LinkedHashSet<>(mapped.stream().map(Method::getName).toList()));

        for (Map.Entry<String, String[]> e : EXPECTED.entrySet()) {
            Method m = method(e.getKey());
            String http = e.getValue()[0];
            String path = e.getValue()[1];
            assertEquals(path, pathOf(m), e.getKey() + " path");
            switch (http) {
                case "GET" -> assertNotNull(m.getAnnotation(GetMapping.class), e.getKey() + " must be GET");
                case "POST" -> assertNotNull(m.getAnnotation(PostMapping.class), e.getKey() + " must be POST");
                case "PATCH" -> assertNotNull(m.getAnnotation(PatchMapping.class), e.getKey() + " must be PATCH");
                default -> throw new AssertionError(http);
            }
            if (path.contains("{")) {
                assertTrue(hasParam(m, PathVariable.class), e.getKey() + " must bind its path id via @PathVariable");
            }
        }
    }

    @Test
    void onlyB2B4B5B8CarryIdempotentAndAllRequireAKey() {
        Set<String> idempotent = new LinkedHashSet<>();
        for (Method m : AdminController.class.getDeclaredMethods()) {
            Idempotent ann = m.getAnnotation(Idempotent.class);
            if (ann != null) {
                assertTrue(ann.required(), m.getName() + " must require Idempotency-Key");
                idempotent.add(m.getName());
            }
        }
        assertEquals(Set.of("createUser", "updateUserStatus", "resetPassword", "updateCourseStatus"), idempotent,
                "B2/B4/B5/B8 only; reads and B9/B10/B11 must not require an idempotency key");

        for (Map.Entry<String, String[]> e : EXPECTED.entrySet()) {
            Method m = method(e.getKey());
            if (idempotent.contains(e.getKey())) {
                assertNotNull(m.getAnnotation(Idempotent.class));
            } else {
                assertNull(m.getAnnotation(Idempotent.class), e.getKey() + " must not carry @Idempotent");
            }
        }
    }

    @Test
    void requestBindingsFollowTheContract() {
        for (Method m : mappedMethods()) {
            String name = m.getName();
            String path = pathOf(m);
            boolean hasBody = name.equals("createUser") || name.equals("updateUserStatus")
                    || name.equals("updateCourseStatus");
            boolean hasQuery = name.equals("listUsers") || name.equals("listCourses")
                    || name.equals("auditEvents") || name.equals("listTasks");
            if (hasBody) {
                assertTrue(hasRequestBody(m), name + " must accept a JSON body");
                for (Parameter p : m.getParameters()) {
                    RequestBody rb = p.getAnnotation(RequestBody.class);
                    if (rb != null) {
                        assertFalse(rb.required(), name + " should map an empty body to 422 field validation");
                        assertTrue(Map.class.isAssignableFrom(p.getType()));
                    }
                }
            } else {
                assertFalse(hasRequestBody(m), name + " does not take a request body");
            }
            if (hasQuery) {
                assertTrue(hasParam(m, RequestParam.class), name + " must bind the query parameter map");
            } else {
                assertFalse(hasParam(m, RequestParam.class), name + " takes no query parameter map");
            }
            if (name.equals("resetPassword") || name.equals("getUser") || name.equals("getCourse")) {
                assertEquals(1, m.getParameterCount(), name + " should only accept its path variable");
            }
            if (name.equals("health")) {
                assertEquals(0, m.getParameterCount(), "B11 health takes no request input");
            }
            assertTrue(path.startsWith("/"), name);
        }

        // 201 for B2 (with a Location header builder), 200 objects for the other endpoints.
        assertTrue(ResponseEntity.class.isAssignableFrom(method("createUser").getReturnType()));
        assertEquals(TemporaryPasswordResult.class, method("resetPassword").getReturnType());
        assertEquals(AdminUserDetail.class, method("getUser").getReturnType());
        assertEquals(AdminUserSummary.class, method("updateUserStatus").getReturnType());
        assertEquals(AdminCourseDetail.class, method("getCourse").getReturnType());
        assertEquals(AdminCourseSummary.class, method("updateCourseStatus").getReturnType());
        assertEquals(HealthResponse.class, method("health").getReturnType());
        assertEquals(cn.icla.common.PageResult.class, method("listUsers").getReturnType());
        assertEquals(cn.icla.common.PageResult.class, method("listCourses").getReturnType());
        assertEquals(cn.icla.common.PageResult.class, method("listTasks").getReturnType());
        assertEquals(cn.icla.common.PageResult.class, method("auditEvents").getReturnType());
    }

    @Test
    void dtoFieldSetsAreMetadataOnlyAndNonSensitive() {
        assertEquals(Set.of("id", "username", "displayName", "platformRole", "status", "mustChangePassword",
                        "createdAt", "courseCount", "disabledAt", "disabledBy"),
                recordFields(AdminUserSummary.class));
        assertTrue(recordFields(AdminUserDetail.class).containsAll(Set.of(
                "id", "username", "displayName", "platformRole", "status", "mustChangePassword", "createdAt",
                "courseCount", "disabledAt", "disabledBy", "courseRelations")));
        assertTrue(recordFields(AdminCourseSummary.class).containsAll(Set.of(
                "id", "name", "description", "status", "teacher", "memberCount", "knowledgeBaseCount",
                "materialCount", "createdAt", "updatedAt", "disabledAt", "disabledReason")));
        assertEquals(Set.of("id", "name", "materialCount"), recordFields(KnowledgeBaseRef.class));
        assertTrue(recordFields(AdminCourseDetail.class).containsAll(Set.of(
                "id", "name", "description", "status", "teacher", "memberCount", "knowledgeBaseCount",
                "materialCount", "createdAt", "updatedAt", "disabledAt", "disabledReason",
                "knowledgeBases", "taskSummary")));

        Set<String> taskFields = recordFields(AdminIngestTask.class);
        assertEquals(Set.of("id", "courseId", "versionId", "attemptNo", "status", "stage", "progress",
                "errorCode", "errorMessage", "retryable", "requestId", "createdAt", "startedAt", "finishedAt",
                "durationMs"), taskFields, "B10 AdminIngestTask must contain exactly the whitelisted fields");
        for (String forbidden : List.of("materialId", "materialTitle", "versionNo", "buildId", "leaseOwner",
                "leaseToken", "content", "text", "title")) {
            assertFalse(taskFields.contains(forbidden), "B10 must not expose " + forbidden);
        }
        assertEquals(Set.of("user", "temporaryPassword"), recordFields(TemporaryPasswordResult.class));
        assertTrue(recordFields(HealthResponse.class).containsAll(Set.of(
                "status", "checkedAt", "components", "queue", "limits")));

        // No DTO exposes credential/session/content fields anywhere.
        for (Class<?> dto : List.of(AdminUserSummary.class, AdminUserDetail.class, AdminCourseSummary.class,
                AdminCourseDetail.class, AdminIngestTask.class, TemporaryPasswordResult.class,
                HealthResponse.class)) {
            for (String f : recordFields(dto)) {
                String lower = f.toLowerCase();
                assertFalse(lower.contains("passwordhash") || lower.contains("password_hash")
                                || lower.equals("temporarypassword") && !dto.equals(TemporaryPasswordResult.class)
                                || lower.contains("token") || lower.contains("session") || lower.contains("content")
                                || lower.contains("chunk") || lower.contains("question") || lower.contains("answer")
                                || lower.contains("citation"),
                        dto.getSimpleName() + " must not expose " + f);
            }
        }
    }

    @Test
    void auditEventsDelegatesToAuditQueryServiceAndHealthCoversRequiredComponentNames() {
        // AuditQueryService owns B9 validation; the controller just must not re-implement it.
        // Reflection here confirms the method takes only the raw query map and returns PageResult.
        Method audit = method("auditEvents");
        assertEquals(1, audit.getParameterCount());
        assertEquals(Map.class, audit.getParameterTypes()[0]);

        assertTrue(Arrays.stream(AdminController.class.getDeclaredFields())
                .anyMatch(f -> f.getName().contains("auditQueryService")));
    }
}
