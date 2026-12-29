package com.dndprep.campaign.internal;

import static com.dndprep.shared.jooq.generated.campaign.tables.Campaigns.CAMPAIGNS;
import static org.jooq.impl.DSL.currentOffsetDateTime;
import static org.jooq.impl.DSL.select;
import static org.jooq.impl.DSL.val;
import static org.jooq.impl.DSL.when;

import com.dndprep.campaign.LoreEntry;
import com.dndprep.campaign.LoreEntryType;
import com.dndprep.shared.jooq.generated.campaign.tables.LoreEntries;
import com.dndprep.shared.web.PreconditionFailedException;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class LoreRepository {

    private static final LoreEntries L = LoreEntries.LORE_ENTRIES;
    private static final List<Field<?>> COLUMNS = List.of(
        L.ID, L.CAMPAIGN_ID, L.ENTRY_TYPE, L.TITLE, L.CONTENT, L.TAGS, L.PINNED, L.VERSION, L.CREATED_AT, L.UPDATED_AT
    );

    private final DSLContext dsl;
    private final LoreOutbox outbox;

    LoreRepository(DSLContext dsl, LoreOutbox outbox) {
        this.dsl = dsl;
        this.outbox = outbox;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    LoreEntryPage list(UUID ownerId, UUID campaignId, int page, int size, @Nullable LoreEntryType entryType,
                       @Nullable String tag, @Nullable Boolean pinned) {
        Condition campaign = ownedCampaign(ownerId, campaignId);
        if (!dsl.fetchExists(CAMPAIGNS, campaign)) {
            throw notFound();
        }
        Condition filter = L.CAMPAIGN_ID.in(select(CAMPAIGNS.ID).from(CAMPAIGNS).where(campaign));
        if (entryType != null) {
            filter = filter.and(L.ENTRY_TYPE.eq(entryType.name()));
        }
        if (tag != null) {
            filter = filter.and(L.TAGS.contains(new String[]{tag}));
        }
        if (pinned != null) {
            filter = filter.and(L.PINNED.eq(pinned));
        }
        int total = dsl.fetchCount(L, filter);
        var items = dsl.select(COLUMNS).from(L)
            .where(filter)
            .orderBy(L.PINNED.desc(), L.UPDATED_AT.desc(), L.ID)
            .limit(size)
            .offset((long) page * size)
            .fetch(LoreRepository::entry);
        return new LoreEntryPage(items, page, size, total);
    }

    List<LoreEntry> pinned(UUID ownerId, UUID campaignId) {
        return dsl.select(COLUMNS).from(L)
            .join(CAMPAIGNS).on(CAMPAIGNS.ID.eq(L.CAMPAIGN_ID))
            .where(ownedCampaign(ownerId, campaignId))
            .and(L.PINNED.isTrue())
            .orderBy(L.UPDATED_AT.desc(), L.ID.asc())
            .fetch(LoreRepository::entry);
    }

    @Transactional
    LoreEntry create(UUID ownerId, UUID campaignId, LoreEntryCreateRequest request) {
        var created = dsl.insertInto(L, L.ID, L.CAMPAIGN_ID, L.ENTRY_TYPE, L.TITLE, L.CONTENT, L.TAGS, L.PINNED)
            .select(select(val(UUID.randomUUID()), CAMPAIGNS.ID, val(request.entryType.name()), val(request.title),
                    val(request.content), val(request.tags.toArray(String[]::new), L.TAGS), val(request.pinned))
                .from(CAMPAIGNS)
                .where(ownedCampaign(ownerId, campaignId))
                .forKeyShare())
            .returningResult(COLUMNS)
            .fetchOptional(LoreRepository::entry)
            .orElseThrow(LoreRepository::notFound);
        outbox.publish(ownerId, created);
        return created;
    }

    LoreEntry get(UUID ownerId, UUID campaignId, UUID entryId) {
        return dsl.select(COLUMNS).from(L)
            .where(ownedEntry(ownerId, campaignId, entryId))
            .fetchOptional(LoreRepository::entry)
            .orElseThrow(LoreRepository::notFound);
    }

    @Transactional
    LoreEntry update(UUID ownerId, UUID campaignId, UUID entryId, LoreEntryUpdateRequest request) {
        Condition owned = ownedEntry(ownerId, campaignId, entryId);
        Condition sameText = L.TITLE.eq(request.title()).and(L.CONTENT.eq(request.content()));

        // PostgreSQL 18 exposes OLD in RETURNING. Compare the exact row this update replaced.
        var old = L.as("old");
        var textChanged = old.TITLE.ne(L.TITLE).or(old.CONTENT.ne(L.CONTENT)).as("text_changed");
        var returning = new ArrayList<>(COLUMNS);
        returning.add(textChanged);
        var row = dsl.update(L)
            .set(L.ENTRY_TYPE, request.entryType().name())
            .set(L.TITLE, request.title())
            .set(L.CONTENT, request.content())
            .set(L.TAGS, request.tags().toArray(String[]::new))
            .set(L.PINNED, request.pinned())
            .set(L.EMBEDDING, when(sameText, L.EMBEDDING))
            .set(L.EMBEDDING_MODEL, when(sameText, L.EMBEDDING_MODEL))
            .set(L.EMBEDDING_UPDATED_AT, when(sameText, L.EMBEDDING_UPDATED_AT))
            .set(L.UPDATED_AT, currentOffsetDateTime())
            .set(L.VERSION, L.VERSION.plus(1))
            .where(owned)
            .and(L.VERSION.eq(request.version()))
            .returningResult(returning)
            .fetchOne();
        if (row == null) {
            int currentVersion = dsl.select(L.VERSION).from(L)
                .where(owned)
                .fetchOptional(L.VERSION)
                .orElseThrow(LoreRepository::notFound);
            throw new PreconditionFailedException(currentVersion);
        }
        var updated = entry(row);
        if (row.get(textChanged)) {
            outbox.publish(ownerId, updated);
        }
        return updated;
    }

    void delete(UUID ownerId, UUID campaignId, UUID entryId) {
        if (dsl.deleteFrom(L).where(ownedEntry(ownerId, campaignId, entryId)).execute() == 0) {
            throw notFound();
        }
    }

    private static Condition ownedEntry(UUID ownerId, UUID campaignId, UUID entryId) {
        return L.ID.eq(entryId).and(L.CAMPAIGN_ID.in(
            select(CAMPAIGNS.ID).from(CAMPAIGNS).where(ownedCampaign(ownerId, campaignId))));
    }

    private static Condition ownedCampaign(UUID ownerId, UUID campaignId) {
        return CAMPAIGNS.ID.eq(campaignId).and(CAMPAIGNS.OWNER_ID.eq(ownerId));
    }

    private static NoSuchElementException notFound() {
        return new NoSuchElementException("Lore resource not found");
    }

    private static LoreEntry entry(Record row) {
        return new LoreEntry(
            row.get(L.ID), row.get(L.CAMPAIGN_ID), LoreEntryType.valueOf(row.get(L.ENTRY_TYPE)),
            row.get(L.TITLE), row.get(L.CONTENT), List.of(row.get(L.TAGS)), row.get(L.PINNED),
            row.get(L.VERSION), row.get(L.CREATED_AT), row.get(L.UPDATED_AT)
        );
    }
}
