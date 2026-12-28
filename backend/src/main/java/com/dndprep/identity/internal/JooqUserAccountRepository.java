package com.dndprep.identity.internal;

import static com.dndprep.shared.jooq.generated.identity.tables.OauthAccounts.OAUTH_ACCOUNTS;
import static com.dndprep.shared.jooq.generated.identity.tables.Users.USERS;
import static org.jooq.impl.DSL.select;

import com.dndprep.identity.AuthenticatedUser;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;

/**
 * jOOQ implementation of user provisioning backed by {@code identity.users} and
 * {@code identity.oauth_accounts}.
 */
@Repository
public class JooqUserAccountRepository implements UserAccountRepository {

    private static final String DEFAULT_ROLE = "USER";

    private final DSLContext dsl;

    public JooqUserAccountRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    @Override
    public AuthenticatedUser upsertOAuthUser(
        String provider,
        String providerSubject,
        String displayName,
        @Nullable String avatarUrl,
        @Nullable String email
    ) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        Record existing = findLinkedUser(provider, providerSubject);
        if (existing != null) {
            UUID userId = existing.get(USERS.ID);
            dsl.update(USERS)
                .set(USERS.DISPLAY_NAME, displayName)
                .set(USERS.AVATAR_URL, avatarUrl)
                .set(USERS.UPDATED_AT, now)
                .where(USERS.ID.eq(userId))
                .execute();
            dsl.update(OAUTH_ACCOUNTS)
                .set(OAUTH_ACCOUNTS.EMAIL, email)
                .set(OAUTH_ACCOUNTS.UPDATED_AT, now)
                .where(OAUTH_ACCOUNTS.PROVIDER.eq(provider))
                .and(OAUTH_ACCOUNTS.PROVIDER_SUBJECT.eq(providerSubject))
                .execute();
            return new AuthenticatedUser(userId, displayName, avatarUrl, existing.get(USERS.ROLE));
        }

        UUID userId = UUID.randomUUID();
        try {
            dsl.insertInto(USERS)
                .set(USERS.ID, userId)
                .set(USERS.DISPLAY_NAME, displayName)
                .set(USERS.AVATAR_URL, avatarUrl)
                .set(USERS.ROLE, DEFAULT_ROLE)
                .set(USERS.CREATED_AT, now)
                .set(USERS.UPDATED_AT, now)
                .execute();
            dsl.insertInto(OAUTH_ACCOUNTS)
                .set(OAUTH_ACCOUNTS.ID, UUID.randomUUID())
                .set(OAUTH_ACCOUNTS.USER_ID, userId)
                .set(OAUTH_ACCOUNTS.PROVIDER, provider)
                .set(OAUTH_ACCOUNTS.PROVIDER_SUBJECT, providerSubject)
                .set(OAUTH_ACCOUNTS.EMAIL, email)
                .set(OAUTH_ACCOUNTS.CREATED_AT, now)
                .set(OAUTH_ACCOUNTS.UPDATED_AT, now)
                .execute();
            return new AuthenticatedUser(userId, displayName, avatarUrl, DEFAULT_ROLE);
        } catch (DuplicateKeyException race) {
            // Another concurrent login linked the same provider subject first; adopt that user.
            Record winner = findLinkedUser(provider, providerSubject);
            if (winner == null) {
                throw race;
            }
            UUID winnerId = winner.get(USERS.ID);
            return new AuthenticatedUser(
                winnerId,
                winner.get(USERS.DISPLAY_NAME),
                winner.get(USERS.AVATAR_URL),
                winner.get(USERS.ROLE)
            );
        }
    }

    @Override
    public @Nullable AuthenticatedUser findById(UUID userId) {
        Record row = dsl.select(USERS.ID, USERS.DISPLAY_NAME, USERS.AVATAR_URL, USERS.ROLE)
            .from(USERS)
            .where(USERS.ID.eq(userId))
            .fetchOne();
        if (row == null) {
            return null;
        }
        return new AuthenticatedUser(
            row.get(USERS.ID),
            row.get(USERS.DISPLAY_NAME),
            row.get(USERS.AVATAR_URL),
            row.get(USERS.ROLE)
        );
    }

    private @Nullable Record findLinkedUser(String provider, String providerSubject) {
        return dsl.select(USERS.ID, USERS.DISPLAY_NAME, USERS.AVATAR_URL, USERS.ROLE)
            .from(USERS)
            .where(USERS.ID.in(
                select(OAUTH_ACCOUNTS.USER_ID)
                    .from(OAUTH_ACCOUNTS)
                    .where(OAUTH_ACCOUNTS.PROVIDER.eq(provider))
                    .and(OAUTH_ACCOUNTS.PROVIDER_SUBJECT.eq(providerSubject))
            ))
            .fetchOne();
    }
}
