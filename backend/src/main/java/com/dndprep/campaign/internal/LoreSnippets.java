package com.dndprep.campaign.internal;

import java.util.regex.Pattern;

/**
 * Builds a plain-text search snippet (no HTML tags, no line breaks, at most 240 characters):
 * a window around the first occurrence of the query in the content, else in the title, else the
 * beginning of the content.
 */
final class LoreSnippets {

    static final int MAX_LENGTH = 240;
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]*>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private LoreSnippets() {}

    static String of(String query, String title, String content) {
        String cleanContent = plain(content);
        String cleanTitle = plain(title);
        String needle = WHITESPACE.matcher(query).replaceAll(" ").strip();

        if (!needle.isEmpty()) {
            int inContent = indexOfIgnoreCase(cleanContent, needle);
            if (inContent >= 0) {
                return window(cleanContent, inContent, needle.length());
            }
            int inTitle = indexOfIgnoreCase(cleanTitle, needle);
            if (inTitle >= 0) {
                return window(cleanTitle, inTitle, needle.length());
            }
        }
        String source = cleanContent.isEmpty() ? cleanTitle : cleanContent;
        return window(source, 0, 0);
    }

    static String plain(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String withoutTags = HTML_TAG.matcher(value).replaceAll(" ");
        return WHITESPACE.matcher(withoutTags).replaceAll(" ").strip();
    }

    private static int indexOfIgnoreCase(String source, String needle) {
        int last = source.length() - needle.length();
        for (int i = 0; i <= last; i++) {
            if (source.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }

    private static String window(String source, int matchStart, int matchLength) {
        if (source.length() <= MAX_LENGTH) {
            return source;
        }
        int start;
        if (matchLength <= 0) {
            start = 0;
        } else {
            int boundedMatchLength = Math.min(matchLength, MAX_LENGTH);
            int padding = (MAX_LENGTH - boundedMatchLength) / 2;
            start = matchStart - padding;
        }
        if (start < 0) {
            start = 0;
        }
        if (start + MAX_LENGTH > source.length()) {
            start = source.length() - MAX_LENGTH;
        }
        String snippet = source.substring(start, start + MAX_LENGTH).strip();
        return snippet.length() <= MAX_LENGTH ? snippet : snippet.substring(0, MAX_LENGTH);
    }
}
