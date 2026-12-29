SET lock_timeout = '2s';

ALTER TABLE campaign.campaigns
    ADD COLUMN version INT NOT NULL DEFAULT 1,
    ADD CONSTRAINT campaigns_version_chk CHECK (version >= 1);

ALTER TABLE campaign.lore_entries
    ADD COLUMN version INT NOT NULL DEFAULT 1,
    ADD CONSTRAINT lore_entries_version_chk CHECK (version >= 1);

ALTER TABLE character.characters
    ADD COLUMN version INT NOT NULL DEFAULT 1,
    ADD CONSTRAINT characters_version_chk CHECK (version >= 1);

-- Restore the pooled session default instead of leaking the migration lock timeout.
RESET lock_timeout;
