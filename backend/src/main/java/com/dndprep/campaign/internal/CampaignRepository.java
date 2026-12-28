package com.dndprep.campaign.internal;

import static com.dndprep.shared.jooq.generated.campaign.tables.Campaigns.CAMPAIGNS;
import static org.jooq.impl.DSL.currentOffsetDateTime;

import com.dndprep.campaign.WorldLaws;
import com.dndprep.shared.jooq.generated.campaign.tables.records.CampaignsRecord;
import com.dndprep.shared.web.PreconditionFailedException;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

@Repository
class CampaignRepository {

    private static final JsonMapper STORAGE = JsonMapper.builder()
        .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
        .build();

    private final DSLContext dsl;

    CampaignRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    CampaignPage list(UUID ownerId, int page, int size) {
        Condition owned = CAMPAIGNS.OWNER_ID.eq(ownerId);
        int total = dsl.fetchCount(CAMPAIGNS, owned);
        var items = dsl.selectFrom(CAMPAIGNS)
            .where(owned)
            .orderBy(CAMPAIGNS.UPDATED_AT.desc(), CAMPAIGNS.ID)
            .limit(size)
            .offset((long) page * size)
            .fetch(CampaignRepository::campaign);
        return new CampaignPage(items, page, size, total);
    }

    Campaign create(UUID ownerId, CampaignCreateRequest request) {
        return dsl.insertInto(CAMPAIGNS)
            .set(CAMPAIGNS.ID, UUID.randomUUID())
            .set(CAMPAIGNS.OWNER_ID, ownerId)
            .set(CAMPAIGNS.TITLE, request.title)
            .set(CAMPAIGNS.TONE, request.tone)
            .set(CAMPAIGNS.WORLD_LAWS, json(request.worldLaws))
            .returning()
            .fetchSingle(CampaignRepository::campaign);
    }

    Campaign get(UUID ownerId, UUID id) {
        return dsl.selectFrom(CAMPAIGNS)
            .where(ownedCampaign(ownerId, id))
            .fetchOptional(CampaignRepository::campaign)
            .orElseThrow(CampaignRepository::notFound);
    }

    @Transactional
    Campaign update(UUID ownerId, UUID id, CampaignUpdateRequest request) {
        Condition owned = ownedCampaign(ownerId, id);
        CampaignsRecord updated = dsl.update(CAMPAIGNS)
            .set(CAMPAIGNS.TITLE, request.title())
            .set(CAMPAIGNS.TONE, request.tone())
            .set(CAMPAIGNS.WORLD_LAWS, json(request.worldLaws()))
            .set(CAMPAIGNS.UPDATED_AT, currentOffsetDateTime())
            .set(CAMPAIGNS.VERSION, CAMPAIGNS.VERSION.plus(1))
            .where(owned)
            .and(CAMPAIGNS.VERSION.eq(request.version()))
            .returning()
            .fetchOne();
        if (updated != null) {
            return campaign(updated);
        }
        int currentVersion = dsl.select(CAMPAIGNS.VERSION)
            .from(CAMPAIGNS)
            .where(owned)
            .fetchOptional(CAMPAIGNS.VERSION)
            .orElseThrow(CampaignRepository::notFound);
        throw new PreconditionFailedException(currentVersion);
    }

    void delete(UUID ownerId, UUID id) {
        if (dsl.deleteFrom(CAMPAIGNS).where(ownedCampaign(ownerId, id)).execute() == 0) {
            throw notFound();
        }
    }

    private static Condition ownedCampaign(UUID ownerId, UUID id) {
        return CAMPAIGNS.ID.eq(id).and(CAMPAIGNS.OWNER_ID.eq(ownerId));
    }

    private static NoSuchElementException notFound() {
        return new NoSuchElementException("Campaign not found");
    }

    private static JSONB json(WorldLaws worldLaws) {
        return JSONB.valueOf(STORAGE.writeValueAsString(worldLaws));
    }

    private static Campaign campaign(CampaignsRecord row) {
        return new Campaign(
            row.getId(), row.getTitle(), row.getTone(),
            STORAGE.readValue(row.getWorldLaws().data(), WorldLaws.class),
            row.getVersion(), row.getCreatedAt(), row.getUpdatedAt()
        );
    }
}
