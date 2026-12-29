package com.dndprep.campaign;

import java.util.Optional;
import java.util.UUID;

public interface LoreEmbeddingPort {

    record Snapshot(int version, String title, String content, UUID campaignId, UUID ownerId) {}

    /** Deleted and already embedded entries require no work on redelivery. */
    Optional<Snapshot> findUnembedded(UUID loreEntryId);

    /** A concurrent edit or deletion makes this write a no-op. */
    void storeIfCurrent(UUID loreEntryId, int version, float[] vector, String model);
}
