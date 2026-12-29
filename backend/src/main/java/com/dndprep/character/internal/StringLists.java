package com.dndprep.character.internal;

import java.util.List;

final class StringLists {
    static final int MAX_ITEMS = 20;
    static final int MAX_LENGTH = 500;

    private StringLists() {}

    static List<String> withoutEmptyStrings(List<String> values) {
        return values.stream().filter(value -> !value.isEmpty()).toList();
    }
}
