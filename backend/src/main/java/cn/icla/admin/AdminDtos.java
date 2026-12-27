package cn.icla.admin;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * Admin read-model responses. These are metadata-only views: no password hash, token, session,
 * material content, chunk, question, answer or citation ever appears here.
 *
 * <p>Records are serialised as lowerCamelCase JSON by Jackson directly; there is no wrapper
 * envelope. Optional fields are kept in the JSON as {@code null} (except health components
 * where absent diagnostics are omitted).</p>
 */
public final class AdminDtos {
    private AdminDtos() {}

    /** B1/B2/B4/B5/B3 account metadata. {@code disabledBy} is the admin user id that disabled it. */
    public record AdminUserSummary(
            String id,
            String username,
            String displayName,
            String platformRole,
            String status,
            boolean mustChangePassword,
            String createdAt,
            long courseCount,
            String disabledAt,
            String disabledBy) {}

    /** Course membership metadata for B3; status is the member-relation state (ACTIVE/REMOVED). */
    public record CourseRelation(
            String courseId,
            String courseName,
            String memberRole,
            String status,
            String joinedAt,
            String removedAt) {}

    /** B3: AdminUserSummary plus course membership metadata. */
    public record AdminUserDetail(
            String id,
            String username,
            String displayName,
            String platformRole,
            String status,
            boolean mustChangePassword,
            String createdAt,
            long courseCount,
            String disabledAt,
            String disabledBy,
            List<CourseRelation> courseRelations) {}

    public record TeacherRef(String id, String displayName) {}

    /** B6/B8 course metadata without any knowledge-base, material or body content. */
    public record AdminCourseSummary(
            String id,
            String name,
            String description,
            String status,
            TeacherRef teacher,
            long memberCount,
            long knowledgeBaseCount,
            long materialCount,
            String createdAt,
            String updatedAt,
            String disabledAt,
            String disabledReason) {}

    /** Knowledge-base metadata only: name plus non-deleted material count (no material titles). */
    public record KnowledgeBaseRef(String id, String name, long materialCount) {}

    public record TaskSummary(long queued, long running, long failed) {}

    /** B7: B6 metadata plus knowledge-base names/counts and a compact ingest task summary. */
    public record AdminCourseDetail(
            String id,
            String name,
            String description,
            String status,
            TeacherRef teacher,
            long memberCount,
            long knowledgeBaseCount,
            long materialCount,
            String createdAt,
            String updatedAt,
            String disabledAt,
            String disabledReason,
            List<KnowledgeBaseRef> knowledgeBases,
            TaskSummary taskSummary) {}

    /**
     * B10 task run metadata. Deliberately omits materialId, materialTitle, versionNo and every
     * other content relation; {@code versionId} and {@code courseId} are the only identifiers.
     */
    public record AdminIngestTask(
            String id,
            String courseId,
            String versionId,
            int attemptNo,
            String status,
            String stage,
            int progress,
            String errorCode,
            String errorMessage,
            boolean retryable,
            String requestId,
            String createdAt,
            String startedAt,
            String finishedAt,
            Long durationMs) {}

    /** B2/B5 first response: one-time secret returned exactly once, never stored or replayed. */
    public record TemporaryPasswordResult(AdminUserSummary user, String temporaryPassword) {}

    /** B11 component diagnostic; latency/message are omitted when not applicable. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ComponentHealth(String name, String status, Long latencyMs, String message) {}

    public record QueueSummary(long ingestQueued, long ingestRunning, long qaActive, long cleanupPending) {}

    /** B11 health summary: statuses, measured DB latency, queue counts and safe threshold summary. */
    public record HealthResponse(
            String status,
            String checkedAt,
            List<ComponentHealth> components,
            QueueSummary queue,
            Map<String, Object> limits) {}
}
