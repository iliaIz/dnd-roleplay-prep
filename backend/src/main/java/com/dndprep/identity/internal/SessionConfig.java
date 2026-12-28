package com.dndprep.identity.internal;

import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.session.config.annotation.web.http.EnableSpringHttpSession;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
@EnableSpringHttpSession
@EnableScheduling
public class SessionConfig {

    @Bean
    public CaffeineJdbcSessionRepository sessionRepository(
        JdbcTemplate jdbcTemplate,
        TransactionTemplate transactionTemplate
    ) {
        return new CaffeineJdbcSessionRepository(jdbcTemplate, transactionTemplate);
    }

    /**
     * @EnableSpringHttpSession ignores server.servlet.session.cookie.* and would issue a plain
     * "SESSION" cookie, so the cookie serializer is wired explicitly from the same properties.
     */
    @Bean
    public CookieSerializer cookieSerializer(
        @Value("${server.servlet.session.cookie.name:DNDPREP_SESSION}") String name,
        @Value("${server.servlet.session.cookie.http-only:true}") boolean httpOnly,
        @Value("${server.servlet.session.cookie.secure:false}") boolean secure,
        @Value("${server.servlet.session.cookie.same-site:lax}") String sameSite,
        @Value("${server.servlet.session.cookie.path:/}") String path
    ) {
        DefaultCookieSerializer serializer = new DefaultCookieSerializer();
        serializer.setCookieName(name);
        serializer.setUseHttpOnlyCookie(httpOnly);
        serializer.setUseSecureCookie(secure);
        serializer.setSameSite(normalizeSameSite(sameSite));
        serializer.setCookiePath(path);
        return serializer;
    }

    private static String normalizeSameSite(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.equalsIgnoreCase("strict") || trimmed.equalsIgnoreCase("lax")
            || trimmed.equalsIgnoreCase("none")) {
            return trimmed.substring(0, 1).toUpperCase(Locale.ROOT)
                + trimmed.substring(1).toLowerCase(Locale.ROOT);
        }
        return trimmed.isEmpty() ? null : trimmed;
    }
}
