package com.padnote.android;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** An explicit tutoring turn. Stored normal replies are never retroactively reclassified. */
final class PaperHints {
    static final String INSTRUCTION = "\n\n[PadNote response format for this turn only] Reply in the user's language. "
            + "Give one or two short hints without disclosing the result, then the full solution. "
            + "Put [[hint]] on its own line before EACH hint, and [[answer]] on its own line before the solution. "
            + "Use plain section markers, without outer fences or preamble. If you need clarification, ask a normal question. "
            + "Use only authorized read-only material if needed. Do not change the note.";
    final List<String> sections;
    private PaperHints(List<String> sections) { this.sections = Collections.unmodifiableList(sections); }

    static boolean requested(String prompt, String suggestion) {
        if (prompt == null) return false;
        String s = prompt.trim().toLowerCase(Locale.ROOT);
        String negatives = "不要提示|不用提示|别给.{0,2}提示|no hints?|don['’]t give me (a |any )?hints?"
                + "|just (the )?answer|sin pistas|pas d.indice|keinen hinweis|ヒントは(?:不要|いらない)|힌트 없이";
        if (s.matches("(?s).*(?:" + negatives + ").*")) return false;
        if (suggestion != null && !suggestion.isEmpty()
                && s.endsWith(suggestion.toLowerCase(Locale.ROOT))) return true;
        if (s.contains("别直接告诉我答案") || s.contains("不要直接告诉我答案")) return true;
        if (s.matches("(?s).*直接(?:给我|给出|说出|告诉我|给)?(?:答案|解答).*")) return false;
        String invitations = "(?:先给|给我|只给|给)我?(?:一个|一点|一些|点|个)?提示(?!词|语|符)"
                + "|give me (?:a |one |some )?hints?\\b|just a hint\\b|ヒントをください|힌트를 주세요"
                + "|dame una pista|donne-moi un indice|gib mir einen hinweis";
        return s.equals("提示") || s.equals("hint") || s.matches("(?s).*(?:" + invitations + ").*");
    }

    static PaperHints parse(String raw) {
        if (raw == null || raw.length() > 65536) return null;
        List<String> parts = new ArrayList<>();
        StringBuilder part = null;
        boolean answer = false;
        for (String line : raw.split("\\r?\\n", -1)) {
            String mark = line.trim();
            boolean hint = "[[hint]]".equalsIgnoreCase(mark);
            boolean solution = "[[answer]]".equalsIgnoreCase(mark);
            if (hint || solution) {
                if (answer || (solution && part == null)) return null;
                if (part != null) {
                    if (part.toString().trim().isEmpty() || parts.size() >= 4) return null;
                    parts.add(part.toString().trim());
                }
                part = new StringBuilder();
                answer = solution;
            } else if (part != null) {
                part.append(line).append('\n');
            } else if (!mark.isEmpty()) return null;
        }
        if (!answer || parts.isEmpty() || part == null || part.toString().trim().isEmpty()) return null;
        parts.add(part.toString().trim());
        return new PaperHints(parts);
    }

    String visible(int count) {
        StringBuilder text = new StringBuilder();
        int end = Math.min(sections.size(), Math.max(1, count));
        for (int i = 0; i < end; i++) {
            if (i > 0) text.append("\n\n");
            text.append(sections.get(i));
        }
        return text.toString();
    }
}
