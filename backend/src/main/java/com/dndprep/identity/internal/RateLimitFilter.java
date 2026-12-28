package com.dndprep.identity.internal;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * In-memory bounded Bucket4j rate limiter protecting auth and mutating API routes.
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private final Cache<String, Bucket> authBuckets = Caffeine.newBuilder()
        .maximumSize(10_000)
        .expireAfterAccess(Duration.ofMinutes(15))
        .build();

    private final Cache<String, Bucket> apiBuckets = Caffeine.newBuilder()
        .maximumSize(10_000)
        .expireAfterAccess(Duration.ofMinutes(15))
        .build();

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain filterChain
    ) throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path.startsWith("/api/v1/auth/")) {
            String key = "auth:" + resolveClientKey(request);
            Bucket bucket = authBuckets.get(key, k -> createAuthBucket());
            if (!tryConsume(bucket, response)) {
                return;
            }
        } else if (path.startsWith("/api/") && !HttpMethod.GET.matches(request.getMethod())) {
            String key = "api:" + resolveClientKey(request);
            Bucket bucket = apiBuckets.get(key, k -> createMutationBucket());
            if (!tryConsume(bucket, response)) {
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    private static boolean tryConsume(Bucket bucket, HttpServletResponse response) throws IOException {
        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        if (probe.isConsumed()) {
            return true;
        }
        long waitSeconds = Math.max(1L, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(waitSeconds));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write(
            "{\"title\":\"Too Many Requests\",\"status\":429,\"detail\":\"Rate limit exceeded. Retry later.\"}"
        );
        return false;
    }

    private static Bucket createAuthBucket() {
        return Bucket.builder()
            .addLimit(Bandwidth.builder()
                .capacity(20)
                .refillGreedy(20, Duration.ofMinutes(1))
                .build())
            .build();
    }

    private static Bucket createMutationBucket() {
        return Bucket.builder()
            .addLimit(Bandwidth.builder()
                .capacity(120)
                .refillGreedy(120, Duration.ofMinutes(1))
                .build())
            .build();
    }

    private static String resolveClientKey(HttpServletRequest request) {
        // Spring native forward headers strategy resolves getRemoteAddr() safely behind trusted Caddy.
        String remoteAddr = request.getRemoteAddr();
        return remoteAddr != null ? remoteAddr : "unknown";
    }
}
