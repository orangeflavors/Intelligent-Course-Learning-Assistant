package cn.icla.content;

import cn.icla.common.ApiException;
import cn.icla.common.Json;
import cn.icla.common.Validate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Strong preview ETag:
 * SHA-256("ICLA-PREVIEW-V1|" + versionId + "|" + contentDigest + "|" + previewRevision + "|"
 * + warningsDigest + "|" + effectiveVersionId(-) + "|" + materialStatus), first 32 lower-case hex,
 * wrapped in double quotes.
 */
public final class PreviewEtag {
    private static final Pattern IF_MATCH = Pattern.compile("^\"pv1-[0-9a-f]{32}\"$");

    private PreviewEtag() {}

    public static String unquoted(String versionId, String contentDigest, int previewRevision,
                                  String warningsDigest, String effectiveVersionId, String materialStatus) {
        String warnings = warningsDigest == null ? "" : warningsDigest;
        String effective = effectiveVersionId == null || effectiveVersionId.isBlank() ? "-" : effectiveVersionId;
        String input = "ICLA-PREVIEW-V1|" + versionId + "|" + contentDigest + "|" + previewRevision + "|"
                + warnings + "|" + effective + "|" + materialStatus;
        return "pv1-" + Json.sha256Hex(input).substring(0, 32);
    }

    public static String quoted(String versionId, String contentDigest, int previewRevision,
                                String warningsDigest, String effectiveVersionId, String materialStatus) {
        return "\"" + unquoted(versionId, contentDigest, previewRevision, warningsDigest,
                effectiveVersionId, materialStatus) + "\"";
    }

    public static boolean validIfMatch(String header) {
        return header != null && IF_MATCH.matcher(header).matches();
    }

    public static ApiException missingIfMatch() {
        Map<String, Object> issue = Validate.issue("If-Match", "REQUIRED", "缺少 If-Match 请求头。");
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("fields", List.of(issue));
        return new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                "请求头校验失败，请检查后重试。", details, false, null);
    }

    public static ApiException invalidIfMatch() {
        Map<String, Object> issue = Validate.issue("If-Match", "INVALID",
                "If-Match 必须为 E8 返回的当前强 ETag 原值（含双引号）。");
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("fields", List.of(issue));
        return new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                "请求头校验失败，请检查后重试。", details, false, null);
    }
}
