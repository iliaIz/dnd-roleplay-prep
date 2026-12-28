-- ==============================================================================
-- D&D Roleplay Prep — V1 Initial PostgreSQL 18 + pgvector 0.8.7 Schema
-- Module ownership enforced via dedicated schemas:
--   public    -> extensions, Flyway, Spring Session JDBC, Spring Modulith Outbox
--   identity  -> users & OAuth2 links
--   campaign  -> settings/campaigns & atomic lore with hybrid search (FTS+trgm+vector)
--   character -> character core identity, voice profile, session state
--   prep      -> prep sessions, coach feedback, anchors, roleplay challenges
--   ai        -> token/audio usage ledger & prompt telemetry
-- ==============================================================================

CREATE EXTENSION IF NOT EXISTS vector SCHEMA public;
CREATE EXTENSION IF NOT EXISTS pg_trgm SCHEMA public;

CREATE SCHEMA IF NOT EXISTS identity;
CREATE SCHEMA IF NOT EXISTS campaign;
CREATE SCHEMA IF NOT EXISTS character;
CREATE SCHEMA IF NOT EXISTS prep;
CREATE SCHEMA IF NOT EXISTS ai;

-- ------------------------------------------------------------------------------
-- Infrastructure: Spring Session JDBC (PostgreSQL)
-- ------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.spring_session (
    primary_id            CHAR(36)     NOT NULL,
    session_id            CHAR(36)     NOT NULL,
    creation_time         BIGINT       NOT NULL,
    last_access_time      BIGINT       NOT NULL,
    max_inactive_interval INT          NOT NULL,
    expiry_time           BIGINT       NOT NULL,
    principal_name        VARCHAR(100),
    CONSTRAINT spring_session_pk PRIMARY KEY (primary_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS spring_session_ix1 ON public.spring_session (session_id);
CREATE INDEX IF NOT EXISTS spring_session_ix2 ON public.spring_session (expiry_time);
CREATE INDEX IF NOT EXISTS spring_session_ix3 ON public.spring_session (principal_name);

CREATE TABLE IF NOT EXISTS public.spring_session_attributes (
    session_primary_id CHAR(36)     NOT NULL,
    attribute_name     VARCHAR(200) NOT NULL,
    attribute_bytes    BYTEA        NOT NULL,
    CONSTRAINT spring_session_attributes_pk PRIMARY KEY (session_primary_id, attribute_name),
    CONSTRAINT spring_session_attributes_fk FOREIGN KEY (session_primary_id)
        REFERENCES public.spring_session (primary_id) ON DELETE CASCADE
);

-- ------------------------------------------------------------------------------
-- Infrastructure: Spring Modulith 2.1 Event Publication Registry (Transactional Outbox)
-- ------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.event_publication (
    id                     UUID                     NOT NULL,
    listener_id            TEXT                     NOT NULL,
    event_type             TEXT                     NOT NULL,
    serialized_event       TEXT                     NOT NULL,
    publication_date       TIMESTAMP WITH TIME ZONE NOT NULL,
    completion_date        TIMESTAMP WITH TIME ZONE,
    status                 TEXT,
    completion_attempts    INT,
    last_resubmission_date TIMESTAMP WITH TIME ZONE,
    CONSTRAINT event_publication_pk PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS event_publication_serialized_event_hash_idx
    ON public.event_publication USING hash (serialized_event);

CREATE INDEX IF NOT EXISTS event_publication_by_completion_date_idx
    ON public.event_publication (completion_date);

CREATE TABLE IF NOT EXISTS public.event_publication_archive (
    id                     UUID                     NOT NULL,
    listener_id            TEXT                     NOT NULL,
    event_type             TEXT                     NOT NULL,
    serialized_event       TEXT                     NOT NULL,
    publication_date       TIMESTAMP WITH TIME ZONE NOT NULL,
    completion_date        TIMESTAMP WITH TIME ZONE,
    status                 TEXT,
    completion_attempts    INT,
    last_resubmission_date TIMESTAMP WITH TIME ZONE,
    CONSTRAINT event_publication_archive_pk PRIMARY KEY (id)
);

-- ------------------------------------------------------------------------------
-- Module: identity
-- ------------------------------------------------------------------------------
CREATE TABLE identity.users (
    id           UUID        NOT NULL,
    display_name TEXT        NOT NULL CHECK (char_length(trim(display_name)) > 0),
    avatar_url   TEXT,
    role         VARCHAR(20) NOT NULL DEFAULT 'USER' CHECK (role IN ('USER', 'ADMIN')),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT users_pk PRIMARY KEY (id)
);

CREATE TABLE identity.oauth_accounts (
    id               UUID        NOT NULL,
    user_id          UUID        NOT NULL REFERENCES identity.users (id) ON DELETE CASCADE,
    provider         VARCHAR(32) NOT NULL CHECK (provider IN ('GOOGLE', 'DISCORD', 'DEV')),
    provider_subject TEXT        NOT NULL CHECK (char_length(trim(provider_subject)) > 0),
    email            TEXT,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT oauth_accounts_pk PRIMARY KEY (id),
    CONSTRAINT oauth_accounts_provider_subject_uq UNIQUE (provider, provider_subject)
);

CREATE INDEX oauth_accounts_user_id_idx ON identity.oauth_accounts (user_id);

-- ------------------------------------------------------------------------------
-- Module: campaign (Settings/Campaigns & Atomic Lore)
-- ------------------------------------------------------------------------------
CREATE TABLE campaign.campaigns (
    id          UUID        NOT NULL,
    owner_id    UUID        NOT NULL REFERENCES identity.users (id) ON DELETE CASCADE,
    title       TEXT        NOT NULL CHECK (char_length(trim(title)) > 0),
    tone        TEXT        NOT NULL DEFAULT '',
    world_laws  JSONB       NOT NULL DEFAULT '{"schema_version":1,"laws":[],"taboos":[],"atmosphere":""}',
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT campaigns_pk PRIMARY KEY (id),
    CONSTRAINT campaigns_world_laws_contract_chk CHECK (
        jsonb_typeof(world_laws) = 'object'
        AND jsonb_typeof(world_laws -> 'schema_version') = 'number'
        AND jsonb_typeof(world_laws -> 'laws') = 'array'
        AND jsonb_typeof(world_laws -> 'taboos') = 'array'
        AND jsonb_typeof(world_laws -> 'atmosphere') = 'string'
    )
);

CREATE INDEX campaigns_owner_id_idx ON campaign.campaigns (owner_id);

CREATE TABLE campaign.lore_entries (
    id                 UUID               NOT NULL,
    campaign_id        UUID               NOT NULL REFERENCES campaign.campaigns (id) ON DELETE CASCADE,
    entry_type         VARCHAR(16)        NOT NULL CHECK (entry_type IN ('NPC', 'LOCATION', 'FACTION', 'EVENT', 'SECRET')),
    title              TEXT               NOT NULL CHECK (char_length(trim(title)) > 0),
    content            TEXT               NOT NULL DEFAULT '',
    tags               TEXT[]             NOT NULL DEFAULT '{}',
    pinned             BOOLEAN            NOT NULL DEFAULT FALSE,
    metadata           JSONB              NOT NULL DEFAULT '{"schema_version":1}',
    search_vector      TSVECTOR           GENERATED ALWAYS AS (
        setweight(to_tsvector('russian'::regconfig, coalesce(title, '')), 'A')
        || setweight(to_tsvector('russian'::regconfig, coalesce(content, '')), 'B')
    ) STORED,
    embedding          public.vector(768),
    embedding_model    VARCHAR(64),
    embedding_updated_at TIMESTAMPTZ,
    created_at         TIMESTAMPTZ        NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ        NOT NULL DEFAULT now(),
    CONSTRAINT lore_entries_pk PRIMARY KEY (id),
    CONSTRAINT lore_entries_metadata_contract_chk CHECK (
        jsonb_typeof(metadata) = 'object'
        AND jsonb_typeof(metadata -> 'schema_version') = 'number'
    ),
    CONSTRAINT lore_entries_embedding_model_chk CHECK (
        embedding IS NULL OR (embedding_model IS NOT NULL AND char_length(trim(embedding_model)) > 0)
    )
);

CREATE INDEX lore_entries_campaign_id_idx ON campaign.lore_entries (campaign_id);
CREATE INDEX lore_entries_pinned_idx ON campaign.lore_entries (campaign_id) WHERE pinned = TRUE;
CREATE INDEX lore_entries_tags_gin_idx ON campaign.lore_entries USING gin (tags);
CREATE INDEX lore_entries_search_vector_gin_idx ON campaign.lore_entries USING gin (search_vector);
CREATE INDEX lore_entries_title_trgm_gin_idx ON campaign.lore_entries USING gin (title public.gin_trgm_ops);
CREATE INDEX lore_entries_embedding_hnsw_idx
    ON campaign.lore_entries USING hnsw (embedding public.vector_cosine_ops)
    WITH (m = 16, ef_construction = 64)
    WHERE embedding IS NOT NULL;

-- ------------------------------------------------------------------------------
-- Module: character
-- ------------------------------------------------------------------------------
CREATE TABLE character.characters (
    id            UUID        NOT NULL,
    campaign_id   UUID        NOT NULL REFERENCES campaign.campaigns (id) ON DELETE CASCADE,
    owner_id      UUID        NOT NULL REFERENCES identity.users (id) ON DELETE CASCADE,
    name          TEXT        NOT NULL CHECK (char_length(trim(name)) > 0),
    archetype     TEXT        NOT NULL DEFAULT '',
    core_identity JSONB       NOT NULL,
    voice_profile JSONB       NOT NULL,
    session_state JSONB       NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT characters_pk PRIMARY KEY (id),
    CONSTRAINT characters_core_identity_contract_chk CHECK (
        jsonb_typeof(core_identity) = 'object'
        AND jsonb_typeof(core_identity -> 'schema_version') = 'number'
        AND jsonb_typeof(core_identity -> 'goal') = 'string'
        AND jsonb_typeof(core_identity -> 'wound') = 'string'
        AND jsonb_typeof(core_identity -> 'principles') = 'array'
        AND jsonb_typeof(core_identity -> 'fears') = 'array'
        AND jsonb_typeof(core_identity -> 'anti_patterns') = 'array'
    ),
    CONSTRAINT characters_voice_profile_contract_chk CHECK (
        jsonb_typeof(voice_profile) = 'object'
        AND jsonb_typeof(voice_profile -> 'schema_version') = 'number'
        AND jsonb_typeof(voice_profile -> 'pace') = 'string'
        AND jsonb_typeof(voice_profile -> 'favorite_phrases') = 'array'
        AND jsonb_typeof(voice_profile -> 'verbal_tics') = 'array'
        AND jsonb_typeof(voice_profile -> 'physical_habits') = 'array'
    ),
    CONSTRAINT characters_session_state_contract_chk CHECK (
        jsonb_typeof(session_state) = 'object'
        AND jsonb_typeof(session_state -> 'schema_version') = 'number'
        AND jsonb_typeof(session_state -> 'emotional_tone') = 'string'
        AND jsonb_typeof(session_state -> 'active_hooks') = 'array'
    )
);

CREATE INDEX characters_owner_id_idx ON character.characters (owner_id);
CREATE INDEX characters_campaign_id_idx ON character.characters (campaign_id);

-- ------------------------------------------------------------------------------
-- Module: prep
-- ------------------------------------------------------------------------------
CREATE TABLE prep.prep_sessions (
    id                UUID        NOT NULL,
    character_id      UUID        NOT NULL REFERENCES character.characters (id) ON DELETE CASCADE,
    owner_id          UUID        NOT NULL REFERENCES identity.users (id) ON DELETE CASCADE,
    mode              VARCHAR(24) NOT NULL CHECK (mode IN ('CHEAT_SHEET', 'BLITZ', 'LIVE_SCENE', 'CHALLENGES')),
    status            VARCHAR(24) NOT NULL CHECK (status IN ('ACTIVE', 'PAUSED', 'COMPLETED', 'ANALYZING', 'FAILED')),
    attached_lore_ids UUID[]      NOT NULL DEFAULT '{}',
    prompt_version    VARCHAR(64) NOT NULL CHECK (char_length(trim(prompt_version)) > 0),
    transcript        JSONB       NOT NULL DEFAULT '{"schema_version":1,"turns":[]}',
    coach_feedback    JSONB,
    session_anchors   JSONB       NOT NULL DEFAULT '{"schema_version":1,"anchors":[]}',
    started_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at      TIMESTAMPTZ,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT prep_sessions_pk PRIMARY KEY (id),
    CONSTRAINT prep_sessions_transcript_contract_chk CHECK (
        jsonb_typeof(transcript) = 'object'
        AND jsonb_typeof(transcript -> 'schema_version') = 'number'
        AND jsonb_typeof(transcript -> 'turns') = 'array'
    ),
    CONSTRAINT prep_sessions_coach_feedback_contract_chk CHECK (
        coach_feedback IS NULL OR (
            jsonb_typeof(coach_feedback) = 'object'
            AND jsonb_typeof(coach_feedback -> 'schema_version') = 'number'
            AND jsonb_typeof(coach_feedback -> 'in_character_hits') = 'array'
            AND jsonb_typeof(coach_feedback -> 'out_of_character_breaks') = 'array'
            AND jsonb_typeof(coach_feedback -> 'suggested_state_updates') = 'object'
        )
    ),
    CONSTRAINT prep_sessions_anchors_contract_chk CHECK (
        jsonb_typeof(session_anchors) = 'object'
        AND jsonb_typeof(session_anchors -> 'schema_version') = 'number'
        AND jsonb_typeof(session_anchors -> 'anchors') = 'array'
    )
);

CREATE INDEX prep_sessions_character_id_idx ON prep.prep_sessions (character_id);
CREATE INDEX prep_sessions_owner_id_idx ON prep.prep_sessions (owner_id);

CREATE TABLE prep.roleplay_challenges (
    id                UUID        NOT NULL,
    character_id      UUID        NOT NULL REFERENCES character.characters (id) ON DELETE CASCADE,
    source_session_id UUID        REFERENCES prep.prep_sessions (id) ON DELETE SET NULL,
    title             TEXT        NOT NULL CHECK (char_length(trim(title)) > 0),
    trigger_cue       TEXT        NOT NULL DEFAULT '',
    status            VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'COMPLETED', 'SKIPPED')),
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT roleplay_challenges_pk PRIMARY KEY (id)
);

CREATE INDEX roleplay_challenges_character_status_idx ON prep.roleplay_challenges (character_id, status);

-- ------------------------------------------------------------------------------
-- Module: ai
-- ------------------------------------------------------------------------------
CREATE TABLE ai.ai_usage_ledger (
    id              UUID           NOT NULL,
    user_id         UUID           REFERENCES identity.users (id) ON DELETE SET NULL,
    prep_session_id UUID           REFERENCES prep.prep_sessions (id) ON DELETE SET NULL,
    operation_type  VARCHAR(32)    NOT NULL CHECK (operation_type IN ('BLITZ', 'LIVE_SCENE', 'POST_SCENE_ANALYSIS', 'CHALLENGES', 'EMBEDDING', 'LORE_LOOKUP')),
    model           VARCHAR(64)    NOT NULL CHECK (char_length(trim(model)) > 0),
    prompt_version  VARCHAR(64)    NOT NULL CHECK (char_length(trim(prompt_version)) > 0),
    input_tokens    INT            NOT NULL DEFAULT 0 CHECK (input_tokens >= 0),
    output_tokens   INT            NOT NULL DEFAULT 0 CHECK (output_tokens >= 0),
    audio_seconds   NUMERIC(10, 2) NOT NULL DEFAULT 0 CHECK (audio_seconds >= 0),
    latency_ms      INT            NOT NULL DEFAULT 0 CHECK (latency_ms >= 0),
    status          VARCHAR(16)    NOT NULL CHECK (status IN ('SUCCESS', 'ERROR', 'CANCELLED')),
    metadata        JSONB          NOT NULL DEFAULT '{"schema_version":1}',
    created_at      TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT ai_usage_ledger_pk PRIMARY KEY (id),
    CONSTRAINT ai_usage_ledger_metadata_contract_chk CHECK (
        jsonb_typeof(metadata) = 'object'
        AND jsonb_typeof(metadata -> 'schema_version') = 'number'
    )
);

CREATE INDEX ai_usage_ledger_user_created_idx ON ai.ai_usage_ledger (user_id, created_at DESC);
CREATE INDEX ai_usage_ledger_session_idx ON ai.ai_usage_ledger (prep_session_id);
