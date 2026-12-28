package com.dndprep.campaign;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

public record LoreEntryContentChanged(
    int eventVersion,
    UUID loreEntryId,
    UUID campaignId,
    UUID ownerId,
    int entryVersion,
    String contentHash,
    Instant occurredAt
) {
    public static String contentHash(String title, String content) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] text = (title.strip() + "\n" + content).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(digest.digest(text));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
