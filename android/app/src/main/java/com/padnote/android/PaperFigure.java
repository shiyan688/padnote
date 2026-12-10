package com.padnote.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Immutable, validated data model for interactive paper figures. */
public final class PaperFigure {
    public final String type;
    public final String title;
    public final String selected;
    public final double a;
    public final double min;
    public final double max;
    public final double step;
    public final List<Branch> branches;
    public final String expression;

    public static final class Branch {
        public final String id;
        public final String label;
        public final String condition;
        public final String explanation;

        public Branch(String id, String label, String condition, String explanation) {
            this.id = requiredText(id, "branch.id", 80);
            this.label = requiredText(label, "branch.label", 36);
            this.condition = requiredText(condition, "branch.condition", 80);
            this.explanation = requiredText(explanation, "branch.explanation", 160);
        }
    }

    private PaperFigure(String type, String title, String selected, double a,
                        double min, double max, double step, List<Branch> branches) {
        this(type,title,selected,a,min,max,step,branches,null);
    }
    private PaperFigure(String type, String title, String selected, double a,
                        double min, double max, double step, List<Branch> branches, String expression) {
        this.type = type;
        this.title = title;
        this.selected = selected;
        this.a = a;
        this.min = min;
        this.max = max;
        this.step = step;
        this.branches = Collections.unmodifiableList(new ArrayList<>(branches));
        this.expression = expression;
    }

    public static PaperFigure quadratic(String title, double a, double min, double max, double step) {
        validateRange(a, min, max, step);
        return new PaperFigure("quadratic", requiredText(title, "title", 64), null,
                a, min, max, step, Collections.<Branch>emptyList());
    }
    public static PaperFigure function(String title, String expression) {
        return function(title,expression,-10,10);
    }
    public static PaperFigure function(String title, String expression, double min, double max) {
        SafeFunction.parse(expression);
        validateRange(0,min,max,Math.max(0.01,(max-min)/10));
        return new PaperFigure("function", requiredText(title,"title",64), null,0,min,max,0,
                Collections.<Branch>emptyList(), expression.trim());
    }

    public static PaperFigure branches(String title, List<Branch> branches, String selected) {
        String cleanTitle = requiredText(title, "title", 64);
        if (branches == null || branches.size() < 2 || branches.size() > 4) {
            throw new IllegalArgumentException("branches must contain 2 to 4 items");
        }
        List<Branch> copy = new ArrayList<>(branches);
        Set<String> ids = new HashSet<>();
        for (Branch branch : copy) {
            if (branch == null) throw new IllegalArgumentException("branch must not be null");
            if (!ids.add(branch.id)) throw new IllegalArgumentException("branch ids must be unique");
        }
        String cleanSelected = null;
        if (selected != null && !selected.trim().isEmpty()) {
            cleanSelected = requiredText(selected, "selected", 80);
            if (!ids.contains(cleanSelected)) throw new IllegalArgumentException("selected must match a branch id");
        }
        return new PaperFigure("branches", cleanTitle, cleanSelected, 0, 0, 0, 0, copy);
    }

    public PaperFigure withA(double value) {
        if (!"quadratic".equals(type)) throw new IllegalStateException("withA is only valid for quadratic figures");
        return quadratic(title, value, min, max, step);
    }

    public PaperFigure withSelected(String value) {
        if (!"branches".equals(type)) throw new IllegalStateException("withSelected is only valid for branch figures");
        return branches(title, branches, value);
    }

    public String toBlock() {
        return "```padnote-figure\n" + toJson() + "\n```";
    }

    public JSONObject toJson() {
        JSONObject object = new JSONObject();
        try {
            object.put("type", type);
            object.put("title", title);
            if ("quadratic".equals(type)) {
                object.put("a", a);
                object.put("min", min);
                object.put("max", max);
                object.put("step", step);
            } else if ("function".equals(type)) {
                object.put("expression", expression); object.put("min",min); object.put("max",max);
            } else {
                JSONArray array = new JSONArray();
                for (Branch branch : branches) {
                    JSONObject item = new JSONObject();
                    item.put("id", branch.id);
                    item.put("label", branch.label);
                    item.put("condition", branch.condition);
                    item.put("explanation", branch.explanation);
                    array.put(item);
                }
                object.put("branches", array);
                if (selected != null) object.put("selected", selected);
            }
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        return object;
    }

    public static PaperFigure fromJson(JSONObject object) {
        if (object == null) throw new IllegalArgumentException("figure JSON must not be null");
        String type = jsonText(object, "type");
        String title = jsonText(object, "title");
        if ("quadratic".equals(type)) {
            rejectUnknown(object, "type", "title", "a", "min", "max", "step");
            return quadratic(title, jsonNumber(object, "a"), jsonNumber(object, "min"),
                    jsonNumber(object, "max"), jsonNumber(object, "step"));
        }
        if ("function".equals(type)) { rejectUnknown(object,"type","title","expression","min","max"); return function(title,jsonText(object,"expression"),jsonNumber(object,"min"),jsonNumber(object,"max")); }
        if ("branches".equals(type)) {
            rejectUnknown(object, "type", "title", "branches", "selected");
            JSONArray array = object.optJSONArray("branches");
            if (array == null || array.length() < 2 || array.length() > 4) throw new IllegalArgumentException("branches must be an array");
            List<Branch> branches = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) throw new IllegalArgumentException("branch must be an object");
                rejectUnknown(item, "id", "label", "condition", "explanation");
                branches.add(new Branch(jsonText(item, "id"), jsonText(item, "label"),
                        jsonText(item, "condition"), jsonText(item, "explanation")));
            }
            return branches(title, branches, object.has("selected") ? jsonText(object, "selected") : null);
        }
        throw new IllegalArgumentException("type must be quadratic or branches");
    }

    /** Parses exactly one complete padnote-figure fenced block; malformed input returns null. */
    public static PaperFigure parseBlock(String source) {
        if (source == null || source.length() > 18000) return null;
        String text = source.trim().replace("\r\n", "\n");
        String prefix = "```padnote-figure\n";
        if (!text.startsWith(prefix) || !text.endsWith("\n```")) return null;
        String body = text.substring(prefix.length(), text.length() - 4).trim();
        if (!body.startsWith("{") || !body.endsWith("}") || body.contains("```")) return null;
        try {
            org.json.JSONTokener reader = new org.json.JSONTokener(body);
            Object value = reader.nextValue();
            return value instanceof JSONObject && reader.nextClean() == 0 ? fromJson((JSONObject)value) : null;
        } catch (RuntimeException | JSONException invalid) {
            return null;
        }
    }

    /** Replace one complete markdown fence, retaining the bytes of the surrounding lesson. */
    static String replaceFragment(String source, String shown, int ordinal, int expected, PaperFigure next) {
        if (source == null || ordinal < 0 || expected <= ordinal || parseBlock(shown) == null) return null;
        String target = shown.trim().replace("\r\n","\n");
        int start = -1, end = -1, matches = 0, opener = -1, fenceSize = 0;
        for (int pos = 0; pos < source.length();) {
            int eol = source.indexOf('\n', pos);
            if (eol < 0) eol = source.length();
            String line = source.substring(pos, eol).trim();
            int ticks = 0;
            while (ticks < line.length() && line.charAt(ticks) == '`') ticks++;
            if (opener < 0 && ticks >= 3) {
                opener = pos;
                fenceSize = ticks;
            } else if (opener >= 0 && ticks >= fenceSize && line.length() == ticks) {
                int last = eol > pos && source.charAt(eol - 1) == '\r' ? eol - 1 : eol;
                String block = source.substring(opener,last).trim().replace("\r\n","\n");
                if (target.equals(block) && matches++ == ordinal) { start = opener; end = last; }
                opener = -1;
            }
            pos = eol + 1;
        }
        if (matches != expected || start < 0) return null;
        String replacement = next.toBlock();
        if (source.substring(start, end).contains("\r\n")) replacement = replacement.replace("\n", "\r\n");
        return source.substring(0,start) + replacement + source.substring(end);
    }

    private static void validateRange(double a, double min, double max, double step) {
        finite(a, "a"); finite(min, "min"); finite(max, "max"); finite(step, "step");
        if (a < min || a > max || Math.abs(a) > 10000 || min < -10000 || max > 10000 || min >= max) {
            throw new IllegalArgumentException("quadratic range must satisfy -10000 <= min < max <= 10000 and |a| <= 10000");
        }
        if (step > max - min || step < 0.01 || step > 1000) throw new IllegalArgumentException("step must be between 0.01 and 1000");
        double count = (max - min) / step;
        if (!Double.isFinite(count) || count > 2000) throw new IllegalArgumentException("range may contain at most 2000 steps");
    }

    private static void finite(double value, String name) {
        if (Double.isNaN(value) || Double.isInfinite(value)) throw new IllegalArgumentException(name + " must be finite");
    }

    private static String requiredText(String value, String name, int limit) {
        if (value == null || value.trim().isEmpty()) throw new IllegalArgumentException(name + " must not be empty");
        String clean = value.trim().replaceAll("\\s+", " ");
        if (clean.contains("```") || clean.length() > limit) throw new IllegalArgumentException(name + " is too long");
        return clean;
    }

    private static String jsonText(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof String)) throw new IllegalArgumentException(key + " must be a string");
        return (String) value;
    }

    private static double jsonNumber(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof Number)) throw new IllegalArgumentException(key + " must be a number");
        return ((Number) value).doubleValue();
    }

    private static void rejectUnknown(JSONObject object, String... allowed) {
        Set<String> keys = new HashSet<>();
        Collections.addAll(keys, allowed);
        java.util.Iterator<String> iterator = object.keys();
        while (iterator.hasNext()) {
            String key = iterator.next();
            if (!keys.contains(key)) throw new IllegalArgumentException("unknown field: " + key);
        }
    }
}
