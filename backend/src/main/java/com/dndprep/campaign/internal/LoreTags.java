package com.dndprep.campaign.internal;

import java.util.List;
import java.util.Locale;

final class LoreTags {

    private LoreTags() {}

    static String normalize(String tag) {
        return tag.strip().toLowerCase(Locale.ROOT);
    }

    static List<String> normalize(List<String> tags) {
        return tags.stream().map(LoreTags::normalize).filter(tag -> !tag.isEmpty()).distinct().toList();
    }
}
