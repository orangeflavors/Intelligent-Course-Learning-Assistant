package cn.icla.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Runtime configuration for the P0 reference implementation. Local defaults require no
 * external service; production values are supplied through environment variables.
 *
 * <p>Fields are public for concise consumption across the codebase, while explicit JavaBean
 * accessors are required for Spring Boot's {@code JavaBeanBinder} to bind YAML/environment
 * values. Do not remove the accessors.</p>
 */
@ConfigurationProperties(prefix = "icla")
public class IclaProperties {
    public String dataDir = "./data";
    public boolean cookieSecure = false;
    public List<String> allowedOrigins = new ArrayList<>();
    public Jwt jwt = new Jwt();
    public Security security = new Security();
    public Upload upload = new Upload();
    public Retrieval retrieval = new Retrieval();
    public Ai ai = new Ai();
    public Demo demo = new Demo();
    public Http http = new Http();

    public String getDataDir() { return dataDir; }
    public void setDataDir(String dataDir) { this.dataDir = dataDir; }
    public boolean isCookieSecure() { return cookieSecure; }
    public void setCookieSecure(boolean cookieSecure) { this.cookieSecure = cookieSecure; }
    public List<String> getAllowedOrigins() { return allowedOrigins; }
    public void setAllowedOrigins(List<String> allowedOrigins) { this.allowedOrigins = allowedOrigins == null ? new ArrayList<>() : allowedOrigins; }
    public Jwt getJwt() { return jwt; }
    public void setJwt(Jwt jwt) { this.jwt = jwt; }
    public Security getSecurity() { return security; }
    public void setSecurity(Security security) { this.security = security; }
    public Upload getUpload() { return upload; }
    public void setUpload(Upload upload) { this.upload = upload; }
    public Retrieval getRetrieval() { return retrieval; }
    public void setRetrieval(Retrieval retrieval) { this.retrieval = retrieval; }
    public Ai getAi() { return ai; }
    public void setAi(Ai ai) { this.ai = ai; }
    public Demo getDemo() { return demo; }
    public void setDemo(Demo demo) { this.demo = demo; }
    public Http getHttp() { return http; }
    public void setHttp(Http http) { this.http = http; }

    public static class Jwt {
        public String issuer = "icla";
        public String audience = "icla-web";
        public long accessTtlSeconds = 900;
        public int refreshTtlDays = 7;

        public String getIssuer() { return issuer; }
        public void setIssuer(String issuer) { this.issuer = issuer; }
        public String getAudience() { return audience; }
        public void setAudience(String audience) { this.audience = audience; }
        public long getAccessTtlSeconds() { return accessTtlSeconds; }
        public void setAccessTtlSeconds(long accessTtlSeconds) { this.accessTtlSeconds = accessTtlSeconds; }
        public int getRefreshTtlDays() { return refreshTtlDays; }
        public void setRefreshTtlDays(int refreshTtlDays) { this.refreshTtlDays = refreshTtlDays; }
    }

    public static class Security {
        /** HMAC secret for invite-code digests. Override in production. */
        public String hmacSecret = "icla-local-development-hmac-secret-change-in-production";
        public int refreshGraceSeconds = 30;
        public int loginAccountLimit = 5;
        public int loginIpLimit = 30;
        public int loginWindowSeconds = 900;
        public int registerLimitPerHour = 5;

        public String getHmacSecret() { return hmacSecret; }
        public void setHmacSecret(String hmacSecret) { this.hmacSecret = hmacSecret; }
        public int getRefreshGraceSeconds() { return refreshGraceSeconds; }
        public void setRefreshGraceSeconds(int refreshGraceSeconds) { this.refreshGraceSeconds = refreshGraceSeconds; }
        public int getLoginAccountLimit() { return loginAccountLimit; }
        public void setLoginAccountLimit(int loginAccountLimit) { this.loginAccountLimit = loginAccountLimit; }
        public int getLoginIpLimit() { return loginIpLimit; }
        public void setLoginIpLimit(int loginIpLimit) { this.loginIpLimit = loginIpLimit; }
        public int getLoginWindowSeconds() { return loginWindowSeconds; }
        public void setLoginWindowSeconds(int loginWindowSeconds) { this.loginWindowSeconds = loginWindowSeconds; }
        public int getRegisterLimitPerHour() { return registerLimitPerHour; }
        public void setRegisterLimitPerHour(int registerLimitPerHour) { this.registerLimitPerHour = registerLimitPerHour; }
    }

    public static class Upload {
        public long maxBytes = 50L * 1024 * 1024;
        public int maxPages = 200;
        public int maxChars = 2_000_000;
        public int maxChunks = 20_000;
        public int targetChunkChars = 520;
        public int maxChunkChars = 800;
        /** E2/E6 uploads per user per hour. Configurable so seeded demo builds can import a whole corpus. */
        public int limitPerHour = 20;

        public long getMaxBytes() { return maxBytes; }
        public void setMaxBytes(long maxBytes) { this.maxBytes = maxBytes; }
        public int getMaxPages() { return maxPages; }
        public void setMaxPages(int maxPages) { this.maxPages = maxPages; }
        public int getMaxChars() { return maxChars; }
        public void setMaxChars(int maxChars) { this.maxChars = maxChars; }
        public int getMaxChunks() { return maxChunks; }
        public void setMaxChunks(int maxChunks) { this.maxChunks = maxChunks; }
        public int getTargetChunkChars() { return targetChunkChars; }
        public void setTargetChunkChars(int targetChunkChars) { this.targetChunkChars = targetChunkChars; }
        public int getMaxChunkChars() { return maxChunkChars; }
        public void setMaxChunkChars(int maxChunkChars) { this.maxChunkChars = maxChunkChars; }
        public int getLimitPerHour() { return limitPerHour; }
        public void setLimitPerHour(int limitPerHour) { this.limitPerHour = limitPerHour; }
    }

    public static class Retrieval {
        public int denseTopK = 30;
        public int keywordTopK = 30;
        public int rrfK = 60;
        public double denseMinSimilarity = 0.16;
        public double keywordRelativeFloor = 0.30;
        public int maxResults = 100;
        public int maxEvidence = 8;
        public int maxEvidenceChars = 6000;
        public int maxSubqueries = 3;
        public int snippetChars = 240;
        public boolean vectorEnabled = true;
        public boolean keywordEnabled = true;
        public boolean qaKeywordOnlyDegradationEnabled = false;

        public int getDenseTopK() { return denseTopK; }
        public void setDenseTopK(int denseTopK) { this.denseTopK = denseTopK; }
        public int getKeywordTopK() { return keywordTopK; }
        public void setKeywordTopK(int keywordTopK) { this.keywordTopK = keywordTopK; }
        public int getRrfK() { return rrfK; }
        public void setRrfK(int rrfK) { this.rrfK = rrfK; }
        public double getDenseMinSimilarity() { return denseMinSimilarity; }
        public void setDenseMinSimilarity(double denseMinSimilarity) { this.denseMinSimilarity = denseMinSimilarity; }
        public double getKeywordRelativeFloor() { return keywordRelativeFloor; }
        public void setKeywordRelativeFloor(double keywordRelativeFloor) { this.keywordRelativeFloor = keywordRelativeFloor; }
        public int getMaxResults() { return maxResults; }
        public void setMaxResults(int maxResults) { this.maxResults = maxResults; }
        public int getMaxEvidence() { return maxEvidence; }
        public void setMaxEvidence(int maxEvidence) { this.maxEvidence = maxEvidence; }
        public int getMaxEvidenceChars() { return maxEvidenceChars; }
        public void setMaxEvidenceChars(int maxEvidenceChars) { this.maxEvidenceChars = maxEvidenceChars; }
        public int getMaxSubqueries() { return maxSubqueries; }
        public void setMaxSubqueries(int maxSubqueries) { this.maxSubqueries = maxSubqueries; }
        public int getSnippetChars() { return snippetChars; }
        public void setSnippetChars(int snippetChars) { this.snippetChars = snippetChars; }
        public boolean isVectorEnabled() { return vectorEnabled; }
        public void setVectorEnabled(boolean vectorEnabled) { this.vectorEnabled = vectorEnabled; }
        public boolean isKeywordEnabled() { return keywordEnabled; }
        public void setKeywordEnabled(boolean keywordEnabled) { this.keywordEnabled = keywordEnabled; }
        public boolean isQaKeywordOnlyDegradationEnabled() { return qaKeywordOnlyDegradationEnabled; }
        public void setQaKeywordOnlyDegradationEnabled(boolean qaKeywordOnlyDegradationEnabled) { this.qaKeywordOnlyDegradationEnabled = qaKeywordOnlyDegradationEnabled; }
    }

    public static class Ai {
        /** local = deterministic extractive study engine; openai = optional OpenAI-compatible endpoint. */
        public String mode = "local";
        public boolean chatEnabled = false;
        public String chatBaseUrl = "";
        public String chatModel = "local-extractive";
        public String chatApiKey = "";
        public int chatTimeoutMs = 20000;
        public int totalBudgetSeconds = 60;
        public String promptVersion = "icla-p0-v1";
        public int streamChunkChars = 22;
        public int streamDelayMs = 35;
        public int stageDelayMs = 180;

        public String getMode() { return mode; }
        public void setMode(String mode) { this.mode = mode; }
        public boolean isChatEnabled() { return chatEnabled; }
        public void setChatEnabled(boolean chatEnabled) { this.chatEnabled = chatEnabled; }
        public String getChatBaseUrl() { return chatBaseUrl; }
        public void setChatBaseUrl(String chatBaseUrl) { this.chatBaseUrl = chatBaseUrl; }
        public String getChatModel() { return chatModel; }
        public void setChatModel(String chatModel) { this.chatModel = chatModel; }
        public String getChatApiKey() { return chatApiKey; }
        public void setChatApiKey(String chatApiKey) { this.chatApiKey = chatApiKey; }
        public int getChatTimeoutMs() { return chatTimeoutMs; }
        public void setChatTimeoutMs(int chatTimeoutMs) { this.chatTimeoutMs = chatTimeoutMs; }
        public int getTotalBudgetSeconds() { return totalBudgetSeconds; }
        public void setTotalBudgetSeconds(int totalBudgetSeconds) { this.totalBudgetSeconds = totalBudgetSeconds; }
        public String getPromptVersion() { return promptVersion; }
        public void setPromptVersion(String promptVersion) { this.promptVersion = promptVersion; }
        public int getStreamChunkChars() { return streamChunkChars; }
        public void setStreamChunkChars(int streamChunkChars) { this.streamChunkChars = streamChunkChars; }
        public int getStreamDelayMs() { return streamDelayMs; }
        public void setStreamDelayMs(int streamDelayMs) { this.streamDelayMs = streamDelayMs; }
        public int getStageDelayMs() { return stageDelayMs; }
        public void setStageDelayMs(int stageDelayMs) { this.stageDelayMs = stageDelayMs; }
    }

    public static class Demo {
        public boolean enabled = true;
        public String password = "Study123!";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
    }

    public static class Http {
        public int maxJsonBytes = 2 * 1024 * 1024;

        public int getMaxJsonBytes() { return maxJsonBytes; }
        public void setMaxJsonBytes(int maxJsonBytes) { this.maxJsonBytes = maxJsonBytes; }
    }
}
