package cn.icla.security;

import cn.icla.common.ApiException;
import cn.icla.common.Crypto;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sliding-window limiter. The design permits an in-process fallback when Redis is unavailable;
 * this single-node P0 reference implementation always uses that fallback and applies the same
 * thresholds and Retry-After semantics.
 */
@Component
public class RateLimiter {
    private static final class Bucket {
        final ArrayDeque<Long> hits = new ArrayDeque<>();
        long lastTouched = System.currentTimeMillis();
    }

    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    private String key(String category, String subject) {
        return category + ":" + Crypto.hmacSha256Hex("icla-rate-key", subject == null ? "anonymous" : subject).substring(0, 24);
    }

    /** Checks the quota and records one hit atomically. */
    public void acquire(String category, String subject, int limit, int windowSeconds) {
        String k = key(category, subject);
        long now = System.currentTimeMillis();
        long windowMs = windowSeconds * 1000L;
        long retryAfter;
        synchronized (buckets.computeIfAbsent(k, x -> new Bucket())) {
            Bucket b = buckets.get(k);
            prune(b, now, windowMs);
            if (b.hits.size() >= limit) {
                retryAfter = Math.max(1, (b.hits.peekFirst() + windowMs - now + 999) / 1000);
                throw ApiException.rateLimited((int) retryAfter);
            }
            b.hits.addLast(now);
            b.lastTouched = now;
        }
        if (buckets.size() > 20_000) cleanup(now);
    }

    /** Checks without consuming; used for failed-login windows. */
    public void check(String category, String subject, int limit, int windowSeconds) {
        String k = key(category, subject);
        Bucket b = buckets.get(k);
        if (b == null) return;
        long now = System.currentTimeMillis();
        long windowMs = windowSeconds * 1000L;
        synchronized (b) {
            prune(b, now, windowMs);
            if (b.hits.size() >= limit) {
                int retryAfter = (int) Math.max(1, (b.hits.peekFirst() + windowMs - now + 999) / 1000);
                throw ApiException.rateLimited(retryAfter);
            }
        }
    }

    public void record(String category, String subject, int windowSeconds) {
        String k = key(category, subject);
        long now = System.currentTimeMillis();
        Bucket b = buckets.computeIfAbsent(k, x -> new Bucket());
        synchronized (b) {
            prune(b, now, windowSeconds * 1000L);
            b.hits.addLast(now);
            b.lastTouched = now;
        }
    }

    public void reset(String category, String subject) {
        buckets.remove(key(category, subject));
    }

    private static void prune(Bucket b, long now, long windowMs) {
        while (!b.hits.isEmpty() && b.hits.peekFirst() <= now - windowMs) b.hits.pollFirst();
    }

    private void cleanup(long now) {
        buckets.entrySet().removeIf(e -> {
            Bucket b = e.getValue();
            if (now - b.lastTouched > 3_600_000L) return true;
            synchronized (b) { return b.hits.isEmpty(); }
        });
    }
}
