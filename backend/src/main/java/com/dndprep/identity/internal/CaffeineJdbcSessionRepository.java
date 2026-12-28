package com.dndprep.identity.internal;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.core.serializer.support.DeserializingConverter;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.MapSession;
import org.springframework.session.Session;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Thread-safe Caffeine read-through cache backed by PostgreSQL SPRING_SESSION tables.
 *
 * <p>Every {@link #findById(String)} returns an isolated {@link MapSession} copy to prevent
 * concurrent requests from mutating shared session state. Note: this assumes single-node
 * deployment (or sticky routing) for cache freshness across the 30-second cache window.
 */
public class CaffeineJdbcSessionRepository implements FindByIndexNameSessionRepository<MapSession> {

    private static final Duration DEFAULT_MAX_INACTIVE_INTERVAL = Duration.ofDays(7);

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final SerializingConverter serializer = new SerializingConverter();
    private final DeserializingConverter deserializer = new DeserializingConverter();

    private final Cache<String, SessionSnapshot> cache = Caffeine.newBuilder()
        .maximumSize(1_000)
        .expireAfterWrite(Duration.ofSeconds(30))
        .build();

    public CaffeineJdbcSessionRepository(
        JdbcTemplate jdbcTemplate,
        TransactionTemplate transactionTemplate
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public MapSession createSession() {
        MapSession session = new MapSession();
        session.setMaxInactiveInterval(DEFAULT_MAX_INACTIVE_INTERVAL);
        return session;
    }

    @Override
    public void save(MapSession session) {
        String originalId = session.getOriginalId();
        String currentId = session.getId();
        String principalName = resolvePrincipalName(session);

        long creationTime = session.getCreationTime().toEpochMilli();
        long lastAccessTime = session.getLastAccessedTime().toEpochMilli();
        int maxInactiveSeconds = Math.toIntExact(session.getMaxInactiveInterval().getSeconds());
        long expiryTime = maxInactiveSeconds < 0
            ? Long.MAX_VALUE
            : session.getLastAccessedTime().plusSeconds(maxInactiveSeconds).toEpochMilli();

        Map<String, byte[]> serializedAttributes = new HashMap<>();
        for (String attrName : session.getAttributeNames()) {
            Object value = session.getAttribute(attrName);
            if (value != null) {
                serializedAttributes.put(attrName, serializer.convert(value));
            }
        }

        transactionTemplate.executeWithoutResult(status -> {
            if (!originalId.equals(currentId)) {
                jdbcTemplate.update(
                    "UPDATE public.spring_session SET session_id = ? WHERE session_id = ?",
                    currentId,
                    originalId
                );
                cache.invalidate(originalId);
            }

            String primaryId = jdbcTemplate.queryForObject(
                """
                INSERT INTO public.spring_session (
                    primary_id, session_id, creation_time, last_access_time,
                    max_inactive_interval, expiry_time, principal_name
                )
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (session_id) DO UPDATE SET
                    last_access_time = EXCLUDED.last_access_time,
                    max_inactive_interval = EXCLUDED.max_inactive_interval,
                    expiry_time = EXCLUDED.expiry_time,
                    principal_name = EXCLUDED.principal_name
                RETURNING primary_id
                """,
                String.class,
                UUID.randomUUID().toString(),
                currentId,
                creationTime,
                lastAccessTime,
                maxInactiveSeconds,
                expiryTime,
                principalName
            );

            jdbcTemplate.update(
                "DELETE FROM public.spring_session_attributes WHERE session_primary_id = ?",
                primaryId
            );

            if (!serializedAttributes.isEmpty()) {
                List<Object[]> batch = serializedAttributes.entrySet().stream()
                    .map(entry -> new Object[]{primaryId, entry.getKey(), entry.getValue()})
                    .toList();
                jdbcTemplate.batchUpdate(
                    """
                    INSERT INTO public.spring_session_attributes (
                        session_primary_id, attribute_name, attribute_bytes
                    ) VALUES (?, ?, ?)
                    """,
                    batch
                );
            }
        });

        SessionSnapshot snapshot = new SessionSnapshot(
            currentId,
            session.getCreationTime(),
            session.getLastAccessedTime(),
            session.getMaxInactiveInterval(),
            Map.copyOf(serializedAttributes)
        );
        cache.put(currentId, snapshot);
    }

    @Override
    public @Nullable MapSession findById(String id) {
        SessionSnapshot snapshot = cache.get(id, this::loadFromJdbc);
        if (snapshot == null) {
            return null;
        }
        if (snapshot.isExpired(Instant.now())) {
            deleteById(id);
            return null;
        }
        return toMapSession(snapshot);
    }

    @Override
    public void deleteById(String id) {
        cache.invalidate(id);
        jdbcTemplate.update("DELETE FROM public.spring_session WHERE session_id = ?", id);
    }

    @Override
    public Map<String, MapSession> findByIndexNameAndIndexValue(String indexName, String indexValue) {
        if (!PRINCIPAL_NAME_INDEX_NAME.equals(indexName)) {
            return Map.of();
        }
        List<String> sessionIds = jdbcTemplate.queryForList(
            "SELECT session_id FROM public.spring_session WHERE principal_name = ?",
            String.class,
            indexValue
        );
        Map<String, MapSession> result = new HashMap<>();
        for (String sessionId : sessionIds) {
            MapSession found = findById(sessionId);
            if (found != null) {
                result.put(sessionId, found);
            }
        }
        return result;
    }

    @Scheduled(fixedDelay = 300_000)
    public void purgeExpiredSessions() {
        long now = Instant.now().toEpochMilli();
        jdbcTemplate.update("DELETE FROM public.spring_session WHERE expiry_time < ?", now);
    }

    private @Nullable SessionSnapshot loadFromJdbc(String sessionId) {
        List<SessionRow> rows = jdbcTemplate.query(
            """
            SELECT primary_id, session_id, creation_time, last_access_time, max_inactive_interval
            FROM public.spring_session
            WHERE session_id = ?
            """,
            (rs, rowNum) -> mapSessionRow(rs),
            sessionId
        );
        if (rows.isEmpty()) {
            return null;
        }
        SessionRow row = rows.getFirst();
        Map<String, byte[]> attrs = new HashMap<>();
        jdbcTemplate.query(
            """
            SELECT attribute_name, attribute_bytes
            FROM public.spring_session_attributes
            WHERE session_primary_id = ?
            """,
            rs -> {
                attrs.put(rs.getString("attribute_name"), rs.getBytes("attribute_bytes"));
            },
            row.primaryId()
        );
        return new SessionSnapshot(
            row.sessionId(),
            Instant.ofEpochMilli(row.creationTime()),
            Instant.ofEpochMilli(row.lastAccessTime()),
            Duration.ofSeconds(row.maxInactiveInterval()),
            Map.copyOf(attrs)
        );
    }

    private MapSession toMapSession(SessionSnapshot snapshot) {
        MapSession copy = new MapSession(snapshot.sessionId());
        copy.setCreationTime(snapshot.creationTime());
        copy.setLastAccessedTime(snapshot.lastAccessedTime());
        copy.setMaxInactiveInterval(snapshot.maxInactiveInterval());
        for (Map.Entry<String, byte[]> entry : snapshot.serializedAttributes().entrySet()) {
            Object deserialized = deserializer.convert(entry.getValue());
            copy.setAttribute(entry.getKey(), deserialized);
        }
        return copy;
    }

    private static SessionRow mapSessionRow(ResultSet rs) throws SQLException {
        return new SessionRow(
            rs.getString("primary_id"),
            rs.getString("session_id"),
            rs.getLong("creation_time"),
            rs.getLong("last_access_time"),
            rs.getInt("max_inactive_interval")
        );
    }

    private static @Nullable String resolvePrincipalName(Session session) {
        Object direct = session.getAttribute(PRINCIPAL_NAME_INDEX_NAME);
        if (direct instanceof String s) {
            return s;
        }
        Object securityContext = session.getAttribute("SPRING_SECURITY_CONTEXT");
        if (securityContext instanceof org.springframework.security.core.context.SecurityContext ctx
            && ctx.getAuthentication() != null) {
            return ctx.getAuthentication().getName();
        }
        return null;
    }

    private record SessionRow(
        String primaryId,
        String sessionId,
        long creationTime,
        long lastAccessTime,
        int maxInactiveInterval
    ) {
    }

    private record SessionSnapshot(
        String sessionId,
        Instant creationTime,
        Instant lastAccessedTime,
        Duration maxInactiveInterval,
        Map<String, byte[]> serializedAttributes
    ) {
        boolean isExpired(Instant now) {
            if (maxInactiveInterval.isNegative()) {
                return false;
            }
            return now.isAfter(lastAccessedTime.plus(maxInactiveInterval));
        }
    }
}
