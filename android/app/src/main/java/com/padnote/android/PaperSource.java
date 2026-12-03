package com.padnote.android;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** A local source for one ink selection. Only the existing frozen, masked image is sampled. */
final class PaperSource {
    static final int MAX_IDS = 128;
    static final int MAX_PREVIEW = 24000;
    final String key, noteId, thumbnail;
    final List<String> ids;

    PaperSource(String key, String noteId, List<String> ids, String thumbnail) {
        this.key = key;
        this.noteId = noteId;
        this.ids = Collections.unmodifiableList(new ArrayList<>(ids));
        this.thumbnail = thumbnail;
    }

    static PaperSource capture(String noteId, List<String> selected, Bitmap frozen) {
        if (noteId == null || selected.isEmpty() || frozen == null) return null;
        String preview = "";
        for (int edge : new int[]{320, 200, 128}) {
            float scale = Math.min(1f, edge / (float)Math.max(frozen.getWidth(), frozen.getHeight()));
            Bitmap small = Bitmap.createScaledBitmap(frozen, Math.max(1, Math.round(frozen.getWidth()*scale)),
                    Math.max(1, Math.round(frozen.getHeight()*scale)), true);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try { small.compress(Bitmap.CompressFormat.PNG, 100, bytes); }
            finally { if (small != frozen) small.recycle(); }
            if (bytes.size() > 0 && bytes.size() <= MAX_PREVIEW * 3 / 4) {
                preview = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP);
                break;
            }
        }
        List<String> ids = selected.size() <= MAX_IDS ? selected : Collections.emptyList();
        return new PaperSource(UUID.randomUUID().toString(), noteId, ids, preview);
    }

    Bitmap preview() {
        if (thumbnail.isEmpty()) return null;
        try {
            byte[] bytes = Base64.decode(thumbnail, Base64.DEFAULT);
            BitmapFactory.Options size = new BitmapFactory.Options();
            size.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, size);
            if (size.outWidth < 1 || size.outHeight < 1 || size.outWidth > 320 || size.outHeight > 320) return null;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (IllegalArgumentException invalid) { return null; }
    }

    JSONObject json(boolean withPreview) throws JSONException {
        return new JSONObject().put("id", key).put("note", noteId).put("strokes", new JSONArray(ids))
                .put("preview", withPreview ? thumbnail : "");
    }

    static PaperSource read(JSONObject obj) {
        if (obj == null || !(obj.opt("id") instanceof String) || !(obj.opt("note") instanceof String)
                || (obj.has("preview") && !(obj.opt("preview") instanceof String))) return null;
        String key = obj.optString("id"), note = obj.optString("note"), preview = obj.optString("preview");
        JSONArray array = obj.optJSONArray("strokes");
        if (key.isEmpty() || key.length()>64 || note.isEmpty() || note.length()>160 ||
                array==null || array.length()>MAX_IDS || preview.length()>MAX_PREVIEW) return null;
        List<String> ids = new ArrayList<>();
        for (int i=0; i<array.length(); i++) {
            if (!(array.opt(i) instanceof String)) return null;
            String id = array.optString(i);
            if (id.isEmpty() || id.length()>160 || ids.contains(id)) return null;
            ids.add(id);
        }
        return new PaperSource(key,note,ids,preview);
    }
}
