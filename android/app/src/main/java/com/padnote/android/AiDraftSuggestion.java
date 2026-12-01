package com.padnote.android;

/** Pure string merge rules for adding an AI shortcut to an editable draft. */
final class AiDraftSuggestion {
    private AiDraftSuggestion() {}

    static String merge(String draft, String suggestion) {
        String current = draft == null ? "" : draft;
        String addition = suggestion == null ? "" : suggestion;
        if (addition.trim().isEmpty()) return current;
        if (containsParagraph(current, addition)) return current;
        if (current.isEmpty()) return addition;
        String separator = current.endsWith("\n") || current.endsWith("\r") ? "" : "\n";
        return current + separator + addition;
    }

    private static boolean containsParagraph(String text, String paragraph) {
        int from = 0;
        while (from <= text.length() - paragraph.length()) {
            int index = text.indexOf(paragraph, from);
            if (index < 0) return false;
            int end = index + paragraph.length();
            boolean left = index == 0 || text.charAt(index - 1) == '\n' || text.charAt(index - 1) == '\r';
            boolean right = end == text.length() || text.charAt(end) == '\n' || text.charAt(end) == '\r';
            if (left && right) return true;
            from = index + 1;
        }
        return false;
    }
}
