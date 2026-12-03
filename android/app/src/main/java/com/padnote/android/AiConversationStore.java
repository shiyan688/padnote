package com.padnote.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.RectF;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.security.MessageDigest;

/** Bounded, credential-free, per-note persistence for the ordinary AI card. */
final class AiConversationStore {

    /** Encodes an edit receipt with the same exact-number JSON path used by note saves. */
    static String encodeEditReceipt(JSONObject receipt) throws JSONException {
        return NoteJsonCodec.stringify(receipt);
    }
    private static final String EDIT_RECEIPT_DIGEST_FORMAT = "binary64-dual-v2";

    /** Adds the paired exact and platform-normalization digests to a new receipt. */
    static JSONObject sealEditReceipt(JSONObject receipt) throws JSONException {
        if (receipt == null) throw new JSONException("AI 修改凭据为空");
        receipt.remove("digest");
        receipt.remove("legacyDigest");
        receipt.remove("digestFormat");
        receipt.remove("negativeZeroPaths");
        receipt.put("digestFormat", EDIT_RECEIPT_DIGEST_FORMAT);
        receipt.put("negativeZeroPaths", NoteJsonCodec.signedZeroPaths(receipt));
        String payload = NoteJsonCodec.stringifyWithout(receipt, "digest", "legacyDigest");
        String exactDigest = sha256("padnote-ai-edit-receipt-exact-v2\n" + payload);
        receipt.put("digest", exactDigest);
        String normalizedPayload = NoteJsonCodec.stringifyLegacyWithout(
                receipt, "digest", "legacyDigest");
        receipt.put("legacyDigest", sha256("padnote-ai-edit-receipt-compat-v2\n"
                + exactDigest + "\n" + normalizedPayload));
        return receipt;
    }

    /** Validates the new paired digest contract or the pre-binary64 schema-1 digest. */
    static boolean hasValidEditReceiptDigest(JSONObject receipt) throws JSONException {
        if (receipt == null || !receipt.has("digest")) return false;
        String storedDigest = receipt.optString("digest", "");
        if (storedDigest.isEmpty()) return false;
        boolean hasModernField = receipt.has("digestFormat") || receipt.has("legacyDigest")
                || receipt.has("negativeZeroPaths");
        if (hasModernField) {
            if (!EDIT_RECEIPT_DIGEST_FORMAT.equals(receipt.optString("digestFormat", ""))
                    || !receipt.has("legacyDigest") || !receipt.has("negativeZeroPaths")
                    || receipt.optString("legacyDigest", "").isEmpty()
                    || !NoteJsonCodec.signedZeroPathsMatch(receipt)) return false;
            String normalizedPayload = NoteJsonCodec.stringifyLegacyWithout(
                    receipt, "digest", "legacyDigest");
            String expectedCompat = sha256("padnote-ai-edit-receipt-compat-v2\n"
                    + storedDigest + "\n" + normalizedPayload);
            String storedCompat = receipt.optString("legacyDigest", "");
            // The compatibility digest commits to both the original exact digest and the
            // normalized payload, so a JSON number normalization remains verifiable.
            return isSha256(storedDigest) && isSha256(storedCompat)
                    && storedCompat.equals(expectedCompat);
        }
        String exactLegacy = sha256(NoteJsonCodec.stringifyWithout(receipt, "digest"));
        String normalizedLegacy = sha256(
                NoteJsonCodec.stringifyLegacyWithout(receipt, "digest"));
        return storedDigest.equals(exactLegacy) || storedDigest.equals(normalizedLegacy);
    }

    static final int SCHEMA_VERSION = 1;
    static final int MAX_FILE_BYTES = 8 * 1024 * 1024;
    static final int MAX_SELECTION_BYTES = 4 * 1024 * 1024;
    static final int MAX_TIMELINE_ENTRIES = 200;
    static final int MAX_WIRE_MESSAGES = 200;
    static final int MAX_TEXT_BYTES = 2 * 1024 * 1024;
    private static final long MAX_COUNTER = Long.MAX_VALUE - 1024;
    private static final Object GLOBAL_LOCK = new Object();

    static final class VisibleEntry {
        final String kind;
        final String role;
        final String text;
        final String executorLabel;
        final boolean error;
        final List<String> receiptObjectIds;
        final String receiptDigest;
        final String receiptJson;
        final String adoptionId;
        final String adoptionSourceDigest;
        final String adoptionPdfDigest;
        final String adoptionPermission;
        final RectF adoptionAnchor;
        final boolean adopted;
        private PaperSource paperSource;
        private int hintReveal = -1; // -1 denotes an ordinary reply, 0 denotes a closed fallback.

        PaperSource paperSource() { return paperSource; }
        private java.util.Set<String> createdFlows;
        boolean createdFlow(String flowId) {
            if (!receiptObjectIds.contains(flowId) || receiptJson.isEmpty()) return false;
            if (createdFlows == null) {
                createdFlows = new java.util.HashSet<>();
                try {
                    JSONArray changes = new JSONObject(receiptJson).getJSONArray("changes");
                    for (int i = 0; i < changes.length(); i++) {
                        JSONObject change = changes.getJSONObject(i);
                        if (!change.has("before") && change.has("after")) createdFlows.add(change.optString("id"));
                    }
                } catch (JSONException ignored) { }
            }
            return createdFlows.contains(flowId);
        }

        int hintReveal() { return hintReveal; }

        VisibleEntry withPaper(PaperSource source, int reveal) {
            VisibleEntry copy = new VisibleEntry(kind, role, text, executorLabel, error,
                    receiptObjectIds, receiptDigest, receiptJson, adoptionId, adoptionSourceDigest,
                    adoptionPdfDigest, adoptionPermission, adoptionAnchor, adopted);
            copy.paperSource = source;
            copy.hintReveal = Math.max(-1, Math.min(5, reveal));
            return copy;
        }


        VisibleEntry(String kind, String role, String text, String executorLabel, boolean error) {
            this(kind, role, text, executorLabel, error,
                    Collections.emptyList(), "", "", "", "", "", "", null, false);
        }

        VisibleEntry(String kind, String role, String text, String executorLabel, boolean error,
                     List<String> receiptObjectIds, String receiptDigest, String receiptJson) {
            this(kind, role, text, executorLabel, error, receiptObjectIds, receiptDigest,
                    receiptJson, "", "", "", "", null, false);
        }

        VisibleEntry(String kind, String role, String text, String executorLabel, boolean error,
                     List<String> receiptObjectIds, String receiptDigest, String receiptJson,
                     String adoptionId, String adoptionSourceDigest, String adoptionPdfDigest,
                     String adoptionPermission, RectF adoptionAnchor, boolean adopted) {
            this.kind = kind == null ? "message" : kind;
            this.role = role == null ? "assistant" : role;
            this.text = text == null ? "" : text;
            this.executorLabel = executorLabel == null ? "" : executorLabel;
            this.error = error;
            this.receiptObjectIds = immutableCopy(receiptObjectIds);
            this.receiptDigest = receiptDigest == null ? "" : receiptDigest;
            this.receiptJson = receiptJson == null ? "" : receiptJson;
            this.adoptionId = safe(adoptionId);
            this.adoptionSourceDigest = safe(adoptionSourceDigest);
            this.adoptionPdfDigest = safe(adoptionPdfDigest);
            this.adoptionPermission = safe(adoptionPermission);
            this.adoptionAnchor = adoptionAnchor == null ? null : new RectF(adoptionAnchor);
            this.adopted = adopted;
        }

        JSONObject toJson() throws JSONException {
            JSONObject json = new JSONObject().put("kind", kind).put("role", role).put("text", text)
                    .put("executorLabel", executorLabel).put("error", error)
                    .put("receiptDigest", receiptDigest)
                    .put("receipt", receiptJson)
                    .put("receiptObjectIds", new JSONArray(receiptObjectIds));
            if (paperSource != null) json.put("paperSource", paperSource.key);
            if (hintReveal >= 0) json.put("hintReveal", hintReveal);
            if (!adoptionId.isEmpty() && adoptionAnchor != null) {
                json.put("adoption", new JSONObject().put("id", adoptionId)
                        .put("sourceDigest", adoptionSourceDigest)
                        .put("pdfDigest", adoptionPdfDigest)
                        .put("permission", adoptionPermission).put("adopted", adopted)
                        .put("left", adoptionAnchor.left).put("top", adoptionAnchor.top)
                        .put("right", adoptionAnchor.right).put("bottom", adoptionAnchor.bottom));
            }
            return json;
        }

        static VisibleEntry fromJson(JSONObject json) throws JSONException {
            JSONArray ids = json.optJSONArray("receiptObjectIds");
            List<String> objectIds = new ArrayList<>();
            if (ids != null) {
                if (ids.length() > 64) throw new JSONException("AI 修改凭据对象过多");
                for (int index = 0; index < ids.length(); index++) {
                    objectIds.add(bounded(ids.getString(index), 160));
                }
            }
            String receiptJson = bounded(json.optString("receipt"), MAX_TEXT_BYTES);
            String receiptDigest = bounded(json.optString("receiptDigest"), 128);
            if (!receiptJson.isEmpty()) {
                JSONObject receipt = new JSONObject(receiptJson);
                String embedded = receipt.optString("digest");
                if (!embedded.equals(receiptDigest) || !hasValidEditReceiptDigest(receipt)) {
                    throw new JSONException("AI 修改凭据摘要不匹配");
                }
                JSONArray changes = receipt.optJSONArray("changes");
                if (changes == null || changes.length() != objectIds.size()) {
                    throw new JSONException("AI 修改凭据对象不匹配");
                }
                java.util.LinkedHashSet<String> receiptIds = new java.util.LinkedHashSet<>();
                for (int index = 0; index < changes.length(); index++) {
                    receiptIds.add(changes.getJSONObject(index).getString("id"));
                }
                if (receiptIds.size() != changes.length()
                        || !receiptIds.equals(new java.util.LinkedHashSet<>(objectIds))) {
                    throw new JSONException("AI 修改凭据对象不匹配");
                }
            }
            JSONObject adoption = json.optJSONObject("adoption");
            RectF anchor = null;
            String adoptionId = "";
            String sourceDigest = "";
            String pdfDigest = "";
            String permission = "";
            boolean adopted = false;
            if (adoption != null) {
                adoptionId = bounded(adoption.getString("id"), 160);
                sourceDigest = bounded(adoption.getString("sourceDigest"), 128);
                pdfDigest = bounded(adoption.optString("pdfDigest"), 128);
                permission = bounded(adoption.getString("permission"), 64);
                anchor = new RectF(finite(adoption, "left"), finite(adoption, "top"),
                        finite(adoption, "right"), finite(adoption, "bottom"));
                if (anchor.isEmpty()) throw new JSONException("AI 回答采用位置无效");
                adopted = adoption.optBoolean("adopted", false);
            }
            return new VisibleEntry(bounded(json.optString("kind", "message"), 32),
                    bounded(json.optString("role", "assistant"), 32),
                    bounded(json.getString("text"), 512 * 1024),
                    bounded(json.optString("executorLabel"), 512),
                    json.optBoolean("error", false), objectIds,
                    receiptDigest, receiptJson, adoptionId, sourceDigest, pdfDigest,
                    permission, anchor, adopted);
        }

        VisibleEntry withAdoption(String id, String sourceDigest, String pdfDigest,
                                  String permission, RectF anchor) {
            return new VisibleEntry(kind, role, text, executorLabel, error,
                    receiptObjectIds, receiptDigest, receiptJson, id, sourceDigest,
                    pdfDigest, permission, anchor, false).withPaper(paperSource, hintReveal);
        }

        VisibleEntry asAdopted() {
            return new VisibleEntry(kind, role, text, executorLabel, error,
                    receiptObjectIds, receiptDigest, receiptJson, adoptionId,
                    adoptionSourceDigest, adoptionPdfDigest, adoptionPermission,
                    adoptionAnchor, true).withPaper(paperSource, hintReveal);
        }

        VisibleEntry withoutAdoption() {
            return new VisibleEntry(kind, role, text, executorLabel, error,
                    receiptObjectIds, receiptDigest, receiptJson).withPaper(paperSource, hintReveal);
        }
    }

    static final class Selection {
        PaperSource paperSource;
        final NoteCanvasView.AiSelectionKind kind;
        final byte[] pngBytes;
        final RectF sourceBounds;
        final int strokeCount;
        final int pointCount;
        final boolean lassoMaskApplied;

        Selection(byte[] pngBytes, RectF sourceBounds, int strokeCount, int pointCount,
                  boolean lassoMaskApplied) {
            this(pngBytes, sourceBounds, strokeCount, pointCount, lassoMaskApplied,
                    NoteCanvasView.AiSelectionKind.REGION);
        }

        private Selection(byte[] pngBytes, RectF sourceBounds, int strokeCount, int pointCount,
                          boolean lassoMaskApplied, NoteCanvasView.AiSelectionKind kind) {
            this.kind = kind;
            this.pngBytes = pngBytes == null ? new byte[0] : pngBytes.clone();
            this.sourceBounds = sourceBounds == null ? new RectF() : new RectF(sourceBounds);
            this.strokeCount = strokeCount;
            this.pointCount = pointCount;
            this.lassoMaskApplied = lassoMaskApplied;
        }

        static Selection fromCanvas(NoteCanvasView.AiSelectionSnapshot value) {
            if (value == null) return null;
            Selection selection = new Selection(value.pngBytes, value.sourceBounds,
                    value.strokeCount, value.pointCount, value.lassoMaskApplied, value.kind);
            selection.paperSource = value.paperSource;
            return selection;
        }

        NoteCanvasView.AiSelectionSnapshot toCanvas() throws JSONException {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.length, bounds);
            if (!validImageBounds(bounds.outWidth, bounds.outHeight)) {
                throw new JSONException("AI 圈选图片尺寸无效");
            }
            Bitmap bitmap = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.length);
            if (bitmap == null) throw new JSONException("AI 圈选图片无法解码");
            NoteCanvasView.AiSelectionSnapshot result = new NoteCanvasView.AiSelectionSnapshot(bitmap, pngBytes.clone(),
                    new RectF(sourceBounds), strokeCount, pointCount, lassoMaskApplied, kind);
            result.paperSource = paperSource;
            return result;
        }

        JSONObject toJson() throws JSONException {
            if (pngBytes.length == 0 || pngBytes.length > MAX_SELECTION_BYTES) {
                throw new JSONException("AI 圈选图片超过大小限制");
            }
            return new JSONObject()
                    .put("source", paperSource == null ? null : paperSource.json(true))
                    .put("png", Base64.encodeToString(pngBytes, Base64.NO_WRAP))
                    .put("left", sourceBounds.left).put("top", sourceBounds.top)
                    .put("right", sourceBounds.right).put("bottom", sourceBounds.bottom)
                    .put("strokeCount", strokeCount).put("pointCount", pointCount)
                    .put("lassoMaskApplied", lassoMaskApplied).put("selectionKind", kind.name());
        }

        static Selection fromJson(JSONObject json) throws JSONException {
            byte[] png;
            try { png = Base64.decode(json.getString("png"), Base64.DEFAULT); }
            catch (IllegalArgumentException invalid) { throw new JSONException("AI 圈选图片编码无效"); }
            if (png.length == 0 || png.length > MAX_SELECTION_BYTES) {
                throw new JSONException("AI 圈选图片超过大小限制");
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(png, 0, png.length, bounds);
            if (!validImageBounds(bounds.outWidth, bounds.outHeight)) {
                throw new JSONException("AI 圈选图片尺寸无效");
            }
            RectF rect = new RectF(finite(json, "left"), finite(json, "top"),
                    finite(json, "right"), finite(json, "bottom"));
            if (rect.isEmpty()) throw new JSONException("AI 圈选范围无效");
            Selection selection = new Selection(png, rect, Math.max(0, json.optInt("strokeCount")),
                    Math.max(0, json.optInt("pointCount")),
                    json.optBoolean("lassoMaskApplied", false),
                    NoteCanvasView.AiSelectionKind.fromSaved(json.optString("selectionKind")));
            selection.paperSource = PaperSource.read(json.optJSONObject("source"));
            return selection;
        }
    }

    static final class Binding {
        final String semanticDigest;
        final String pdfDigest;
        final String profileId;
        final long profileRevision;
        final String permission;
        final String materialDigest;

        Binding(String semanticDigest, String pdfDigest, String profileId,
                long profileRevision, String permission, String materialDigest) {
            this.semanticDigest = safe(semanticDigest);
            this.pdfDigest = safe(pdfDigest);
            this.profileId = safe(profileId);
            this.profileRevision = Math.max(0, profileRevision);
            this.permission = safe(permission);
            this.materialDigest = safe(materialDigest);
        }

        JSONObject toJson() throws JSONException {
            return new JSONObject().put("semanticDigest", semanticDigest)
                    .put("pdfDigest", pdfDigest).put("profileId", profileId)
                    .put("profileRevision", profileRevision).put("permission", permission)
                    .put("materialDigest", materialDigest);
        }

        static Binding fromJson(JSONObject json) throws JSONException {
            long profileRevision = json.getLong("profileRevision");
            if (profileRevision < 0 || profileRevision > MAX_COUNTER) {
                throw new JSONException("AI 配置修订无效");
            }
            return new Binding(bounded(json.getString("semanticDigest"), 128),
                    bounded(json.optString("pdfDigest"), 128),
                    bounded(json.getString("profileId"), 160),
                    profileRevision,
                    bounded(json.getString("permission"), 64),
                    bounded(json.optString("materialDigest"), 128));
        }
    }

    static final class Snapshot {
        final String noteId;
        final String conversationId;
        final long generation;
        final long revision;
        final long updatedAt;
        final List<VisibleEntry> visibleTimeline;
        final List<OpenAiCompatibleClient.Message> wireHistory;
        final Selection selection;
        final AiVaultSnapshot vault;
        final Binding binding;
        final String transcript;
        final boolean uploadConfirmed;

        Snapshot(String noteId, String conversationId, long generation, long revision,
                 long updatedAt, List<VisibleEntry> visibleTimeline,
                 List<OpenAiCompatibleClient.Message> wireHistory, Selection selection,
                 AiVaultSnapshot vault, Binding binding, String transcript,
                 boolean uploadConfirmed) {
            this.noteId = noteId;
            this.conversationId = conversationId;
            this.generation = generation;
            this.revision = revision;
            this.updatedAt = updatedAt;
            this.visibleTimeline = immutableCopy(visibleTimeline);
            this.wireHistory = immutableCopy(wireHistory);
            this.selection = selection;
            this.vault = vault;
            this.binding = binding;
            this.transcript = transcript;
            this.uploadConfirmed = uploadConfirmed;
        }

        Snapshot next(List<VisibleEntry> visible, List<OpenAiCompatibleClient.Message> wire,
                      Selection nextSelection, AiVaultSnapshot nextVault, Binding nextBinding,
                      String nextTranscript, boolean confirmed) {
            if (revision >= MAX_COUNTER) throw new IllegalStateException("AI 会话修订已达上限");
            return new Snapshot(noteId, conversationId, generation, revision + 1,
                    System.currentTimeMillis(), visible, wire, nextSelection, nextVault,
                    nextBinding, nextTranscript, confirmed);
        }

        JSONObject toJson() throws Exception {
            return toJsonInternal(true);
        }

        /** Credential-free export of an in-memory result that exceeded persistence limits. */
        JSONObject toRecoveryJson() throws Exception {
            return toJsonInternal(false).put("recoveryExport", true);
        }

        private JSONObject toJsonInternal(boolean enforceConversationBudget) throws Exception {
            if (enforceConversationBudget
                    && visibleTimeline.size() + wireHistory.size() > MAX_TIMELINE_ENTRIES) {
                throw new JSONException("AI 会话消息数量超过限制");
            }
            JSONObject json = new JSONObject().put("schemaVersion", SCHEMA_VERSION)
                    .put("noteId", noteId).put("conversationId", conversationId)
                    .put("generation", generation).put("revision", revision)
                    .put("updatedAt", updatedAt).put("binding", binding.toJson())
                    .put("uploadConfirmed", uploadConfirmed);
            JSONArray visible = new JSONArray();
            for (VisibleEntry entry : visibleTimeline) visible.put(entry.toJson());
            JSONObject sources = new JSONObject();
            int sourceBytes = 0;
            for (int i = visibleTimeline.size() - 1; i >= 0; i--) {
                PaperSource source = visibleTimeline.get(i).paperSource;
                if (source == null || !noteId.equals(source.noteId) || sources.has(source.key)) continue;
                JSONObject jsonSource = source.json(sourceBytes + source.thumbnail.length() < 320 * 1024);
                int size = jsonSource.toString().getBytes(StandardCharsets.UTF_8).length;
                if (sourceBytes + size > 448 * 1024) continue;
                sources.put(source.key, jsonSource);
                sourceBytes += size;
            }
            if (sources.length() > 0) json.put("paperSources", sources);
            JSONArray wire = new JSONArray();
            for (OpenAiCompatibleClient.Message message : wireHistory) wire.put(messageToJson(message));
            long encodedConversationBytes = (long) visible.toString()
                    .getBytes(StandardCharsets.UTF_8).length
                    + wire.toString().getBytes(StandardCharsets.UTF_8).length
                    + (transcript == null ? 0
                    : JSONObject.quote(transcript).getBytes(StandardCharsets.UTF_8).length);
            if (enforceConversationBudget && encodedConversationBytes > MAX_TEXT_BYTES) {
                throw new JSONException("AI 会话文字超过大小限制");
            }
            json.put("visibleTimeline", visible).put("wireHistory", wire);
            if (selection != null) json.put("selection", selection.toJson());
            if (vault != null && !vault.isEmpty()) json.put("vault", vault.toJson());
            if (transcript != null) json.put("transcript", transcript);
            return json;
        }

        static Snapshot fromJson(JSONObject json) throws Exception {
            if (json.getInt("schemaVersion") != SCHEMA_VERSION) {
                throw new JSONException("不支持的 AI 会话版本");
            }
            JSONArray visibleValues = json.getJSONArray("visibleTimeline");
            JSONArray wireValues = json.getJSONArray("wireHistory");
            if (visibleValues.length() + wireValues.length() > MAX_TIMELINE_ENTRIES) {
                throw new JSONException("AI 会话消息数量超过限制");
            }
            String encodedTranscript = json.has("transcript")
                    ? JSONObject.quote(json.getString("transcript")) : "";
            long encodedConversationBytes = (long) visibleValues.toString()
                    .getBytes(StandardCharsets.UTF_8).length
                    + wireValues.toString().getBytes(StandardCharsets.UTF_8).length
                    + encodedTranscript.getBytes(StandardCharsets.UTF_8).length;
            if (encodedConversationBytes > MAX_TEXT_BYTES) {
                throw new JSONException("AI 会话文字超过大小限制");
            }
            List<VisibleEntry> visible = new ArrayList<>();
            List<OpenAiCompatibleClient.Message> wire = new ArrayList<>();
            int textBytes = 0;
            JSONObject sources = json.optJSONObject("paperSources");
            java.util.Map<String,PaperSource> decoded = new java.util.HashMap<>();
            for (int index = 0; index < visibleValues.length(); index++) {
                JSONObject item = visibleValues.getJSONObject(index);
                String key = item.optString("paperSource");
                if (sources != null && !key.isEmpty() && !decoded.containsKey(key)) {
                    PaperSource source = PaperSource.read(sources.optJSONObject(key));
                    if (source != null && key.equals(source.key) && json.optString("noteId").equals(source.noteId)) decoded.put(key, source);
                }
                VisibleEntry entry = VisibleEntry.fromJson(item).withPaper(decoded.get(key),item.optInt("hintReveal", -1));
                textBytes = addBytes(textBytes, entry.text);
                visible.add(entry);
            }
            for (int index = 0; index < wireValues.length(); index++) {
                OpenAiCompatibleClient.Message message = messageFromJson(
                        wireValues.getJSONObject(index));
                textBytes = addBytes(textBytes, message.content);
                wire.add(message);
            }
            String transcript = json.has("transcript")
                    ? bounded(json.getString("transcript"), 512 * 1024) : null;
            if (transcript != null) textBytes = addBytes(textBytes, transcript);
            if (textBytes > MAX_TEXT_BYTES) throw new JSONException("AI 会话文字超过大小限制");
            long generation = json.getLong("generation");
            long revision = json.getLong("revision");
            if (generation < 1 || generation > MAX_COUNTER
                    || revision < 1 || revision > MAX_COUNTER) {
                throw new JSONException("AI 会话计数器无效");
            }
            String noteId = bounded(json.getString("noteId"), 160);
            Selection selection = json.has("selection") ? Selection.fromJson(json.getJSONObject("selection")) : null;
            if (selection != null && selection.paperSource != null && !noteId.equals(selection.paperSource.noteId)) {
                selection.paperSource = null;
            }
            return new Snapshot(noteId,
                    bounded(json.getString("conversationId"), 160),
                    generation, revision, json.optLong("updatedAt", 0),
                    visible, wire,
                    selection,
                    json.has("vault") ? AiVaultSnapshot.fromJson(json.getJSONObject("vault")) : null,
                    Binding.fromJson(json.getJSONObject("binding")), transcript,
                    json.optBoolean("uploadConfirmed", false));
        }
    }

    private final File directory;
    private final NoteStore.WriteFaultInjector faults;
    private final File noteFilesRoot;

    AiConversationStore(Context context) {
        this(new File(context.getFilesDir(), "ai-conversations"), NoteStore.NO_WRITE_FAULTS,
                context.getFilesDir());
    }

    AiConversationStore(File directory, NoteStore.WriteFaultInjector faults) {
        this(directory,faults,null);
    }

    private AiConversationStore(File directory, NoteStore.WriteFaultInjector faults,
                                File noteFilesRoot) {
        this.directory = directory;
        this.faults = faults == null ? NoteStore.NO_WRITE_FAULTS : faults;
        this.noteFilesRoot = noteFilesRoot;
    }

    Snapshot create(String noteId, List<VisibleEntry> visible,
                    List<OpenAiCompatibleClient.Message> wire, Selection selection,
                    AiVaultSnapshot vault, Binding binding, String transcript,
                    boolean uploadConfirmed) throws Exception {
        synchronized (GLOBAL_LOCK) {
            requireNoteNotDeleted(noteId);
            validateId(noteId);
            File target = sessionFile(noteId);
            if (familyExists(target)) {
                throw new IOException("已有 AI 会话或待恢复副本，拒绝覆盖");
            }
            long cleared = clearedGeneration(noteId);
            if (cleared >= MAX_COUNTER) throw new IOException("AI 会话代次已达上限");
            long generation = cleared + 1;
            Snapshot value = new Snapshot(noteId, "conversation-" + UUID.randomUUID(),
                    generation, 1, System.currentTimeMillis(), visible, wire, selection,
                    vault, binding, transcript, uploadConfirmed);
            write(value);
            return value;
        }
    }

    Snapshot save(Snapshot value) throws Exception {
        synchronized (GLOBAL_LOCK) {
            requireNoteNotDeleted(value.noteId);
            validate(value);
            if (value.generation <= clearedGeneration(value.noteId)) {
                throw new IOException("AI 会话已清空，拒绝晚到结果");
            }
            File target = sessionFile(value.noteId);
            NoteStore.recoverAtomicFile(target, AiConversationStore::validateJson);
            if (!target.isFile()) throw new IOException("AI 会话已不存在");
            Snapshot current = read(target);
            if (!current.conversationId.equals(value.conversationId)
                    || current.generation != value.generation
                    || value.revision <= current.revision) {
                throw new IOException("AI 会话修订冲突");
            }
            write(value);
            return value;
        }
    }

    Snapshot load(String noteId) throws Exception {
        synchronized (GLOBAL_LOCK) {
            requireNoteNotDeleted(noteId);
            validateId(noteId);
            File target = sessionFile(noteId);
            NoteStore.recoverAtomicFile(target, AiConversationStore::validateJson);
            if (!target.isFile()) return null;
            Snapshot value = read(target);
            if (!noteId.equals(value.noteId)) {
                throw new IOException("AI 会话笔记绑定不匹配");
            }
            if (value.generation <= clearedGeneration(noteId)) return null;
            return value;
        }
    }

    void clear(String noteId) throws Exception {
        synchronized (GLOBAL_LOCK) {
            validateId(noteId);
            long cleared;
            try { cleared = clearedGeneration(noteId); }
            catch (Exception corruptTombstone) {
                // Explicit clear is the one operation authorized to discard a
                // damaged deletion marker. The session family is still removed
                // only after the replacement marker is durable.
                deleteFamily(tombstoneFile(noteId));
                cleared = 0;
            }
            long base = Math.max(Math.max(cleared, generationOnDisk(noteId)),
                    System.currentTimeMillis());
            if (base >= MAX_COUNTER) throw new IOException("AI 会话代次已达上限");
            long generation = base + 1;
            JSONObject tombstone = new JSONObject().put("schemaVersion", 1)
                    .put("noteId", noteId).put("generation", generation)
                    .put("clearedAt", System.currentTimeMillis());
            NoteStore.writeAtomic(tombstoneFile(noteId), tombstone.toString(), value -> {
                JSONObject json = new JSONObject(value);
                long storedGeneration = json.getLong("generation");
                if (!noteId.equals(json.getString("noteId")) || storedGeneration < 1
                        || storedGeneration > MAX_COUNTER) {
                    throw new JSONException("AI 会话删除标记无效");
                }
            }, faults, 16 * 1024);
            deleteFamily(sessionFile(noteId));
        }
    }

    File recoveryFile(String noteId) throws Exception {
        synchronized (GLOBAL_LOCK) {
            validateId(noteId);
            ensureDirectory();
            File[] files = directory.listFiles();
            if (files == null) return null;
            String prefix = noteId + ".json";
            File newest = null;
            for (File file : files) {
                if (!file.isFile() || !file.getName().startsWith(prefix)) continue;
                if (newest == null || file.lastModified() > newest.lastModified()) newest = file;
            }
            return newest;
        }
    }

    void preserveUnsaved(Snapshot value) throws Exception {
        synchronized (GLOBAL_LOCK) {
            requireNoteNotDeleted(value.noteId);
            validateId(value.noteId);
            if (value.generation <= clearedGeneration(value.noteId)) {
                throw new IOException("AI 会话已清空，拒绝保留晚到副本");
            }
            String encoded = value.toJson().toString();
            NoteStore.writeAtomic(new File(sessionFile(value.noteId).getParentFile(),
                            value.noteId + ".json.unsaved"), encoded,
                    AiConversationStore::validateJson, faults, MAX_FILE_BYTES);
        }
    }

    private void write(Snapshot value) throws Exception {
        validate(value);
        String encoded = value.toJson().toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_FILE_BYTES) {
            throw new IOException("AI 会话超过 8 MiB，未覆盖上一份可读记录");
        }
        NoteStore.writeAtomic(sessionFile(value.noteId), encoded,
                AiConversationStore::validateJson, faults, MAX_FILE_BYTES);
    }

    private Snapshot read(File file) throws Exception {
        try (java.io.FileInputStream input = new java.io.FileInputStream(file)) {
            return Snapshot.fromJson(new JSONObject(readLimited(input, MAX_FILE_BYTES)));
        }
    }

    private long generationOnDisk(String noteId) {
        try {
            File file = sessionFile(noteId);
            return file.isFile() ? read(file).generation : 0;
        } catch (Exception ignored) { return 0; }
    }

    private long clearedGeneration(String noteId) throws Exception {
        try {
            File file = tombstoneFile(noteId);
            NoteStore.recoverAtomicFile(file, value -> {
                JSONObject json = new JSONObject(value);
                if (!noteId.equals(json.getString("noteId"))
                        || json.getLong("generation") < 1
                        || json.getLong("generation") > MAX_COUNTER) {
                    throw new JSONException("AI 会话删除标记无效");
                }
            });
            if (!file.isFile()) return 0;
            String value;
            try (java.io.FileInputStream input = new java.io.FileInputStream(file)) {
                value = readLimited(input, 16 * 1024);
            }
            JSONObject json = new JSONObject(value);
            long generation = json.optLong("generation", 0);
            if (!noteId.equals(json.optString("noteId")) || generation < 1
                    || generation > MAX_COUNTER) {
                throw new IOException("AI 会话删除标记无效");
            }
            return generation;
        } catch (Exception invalid) {
            throw new IOException("AI 会话删除标记损坏，原文件已保留", invalid);
        }
    }

    private File sessionFile(String noteId) throws IOException {
        ensureDirectory();
        return new File(directory, noteId + ".json");
    }

    private File tombstoneFile(String noteId) throws IOException {
        ensureDirectory();
        return new File(directory, noteId + ".cleared.json");
    }

    private void ensureDirectory() throws IOException {
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("无法创建 AI 会话目录");
        }
    }

    private void requireNoteNotDeleted(String noteId) throws Exception {
        if (noteFilesRoot != null && NoteStore.isLegacyDeleteCommitted(noteFilesRoot,noteId))
            throw new IOException("LEGACY_NOTE_DELETED");
    }

    private static void deleteFamily(File target) throws IOException {
        File[] files = target.getParentFile().listFiles();
        if (files == null) return;
        String prefix = target.getName();
        for (File file : files) {
            if ((file.getName().equals(prefix) || file.getName().startsWith(prefix + "."))
                    && !file.delete()) throw new IOException("无法清理 AI 会话文件");
        }
    }

    private static boolean familyExists(File target) {
        File[] files = target.getParentFile().listFiles();
        if (files == null) return false;
        String prefix = target.getName();
        for (File file : files) {
            if (file.isFile() && (file.getName().equals(prefix)
                    || file.getName().startsWith(prefix + "."))) return true;
        }
        return false;
    }

    private static void validateJson(String value) throws Exception {
        if (value.getBytes(StandardCharsets.UTF_8).length > MAX_FILE_BYTES) {
            throw new IOException("AI 会话超过大小限制");
        }
        validate(Snapshot.fromJson(new JSONObject(value)));
    }

    private static void validate(Snapshot value) throws Exception {
        validateId(value.noteId);
        if (value.conversationId == null || value.conversationId.length() > 160
                || !value.conversationId.startsWith("conversation-")
                || value.generation < 1 || value.generation > MAX_COUNTER
                || value.revision < 1 || value.revision > MAX_COUNTER
                || value.binding == null
                || value.visibleTimeline.size() + value.wireHistory.size()
                > MAX_TIMELINE_ENTRIES) {
            throw new JSONException("AI 会话元数据无效");
        }
        // Validate the final encoded representation, including base64 and JSON escaping.
        String encoded = value.toJson().toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_FILE_BYTES) {
            throw new IOException("AI 会话超过大小限制");
        }
    }

    private static JSONObject messageToJson(OpenAiCompatibleClient.Message message)
            throws JSONException {
        JSONObject json = new JSONObject().put("role", message.role)
                .put("content", message.content == null ? "" : message.content);
        if (message.toolCallId != null) json.put("toolCallId", message.toolCallId);
        JSONArray calls = new JSONArray();
        for (OpenAiCompatibleClient.ToolCall call : message.toolCalls) {
            calls.put(new JSONObject().put("id", call.id).put("name", call.name)
                    .put("arguments", call.arguments));
        }
        if (calls.length() > 0) json.put("toolCalls", calls);
        return json;
    }

    private static OpenAiCompatibleClient.Message messageFromJson(JSONObject json)
            throws JSONException {
        String role = bounded(json.getString("role"), 32);
        if (!role.equals("user") && !role.equals("assistant") && !role.equals("tool")) {
            throw new JSONException("AI 会话角色无效");
        }
        String content = bounded(json.optString("content"), 512 * 1024);
        JSONArray values = json.optJSONArray("toolCalls");
        List<OpenAiCompatibleClient.ToolCall> calls = new ArrayList<>();
        if (values != null) {
            if (values.length() > 8) throw new JSONException("工具调用数量无效");
            for (int index = 0; index < values.length(); index++) {
                JSONObject call = values.getJSONObject(index);
                calls.add(new OpenAiCompatibleClient.ToolCall(
                        bounded(call.getString("id"), 256),
                        bounded(call.getString("name"), 128), call.getJSONObject("arguments")));
            }
        }
        String toolCallId = json.has("toolCallId")
                ? bounded(json.getString("toolCallId"), 256) : null;
        return new OpenAiCompatibleClient.Message(role, content, calls, toolCallId);
    }

    private static int addBytes(int current, String value) throws JSONException {
        int added = value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
        if (current > MAX_TEXT_BYTES - added) throw new JSONException("AI 会话文字超过大小限制");
        return current + added;
    }

    private static String bounded(String value, int maxBytes) throws JSONException {
        String safe = value == null ? "" : value;
        if (safe.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new JSONException("AI 会话字段超过大小限制");
        }
        return safe;
    }

    private static float finite(JSONObject json, String key) throws JSONException {
        double value = json.getDouble(key);
        float result = (float) value;
        if (!Double.isFinite(value) || !Float.isFinite(result)) {
            throw new JSONException("AI 圈选范围无效");
        }
        return result;
    }

    private static boolean validImageBounds(int width, int height) {
        return width > 0 && height > 0 && width <= 2048 && height <= 2048
                && (long) width * height <= 4_000_000L;
    }

    private static String sha256(String value) throws JSONException {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte item : bytes) {
                result.append(String.format(java.util.Locale.ROOT, "%02x", item & 0xff));
            }
            return result.toString();
        } catch (Exception error) {
            throw new JSONException("无法校验 AI 修改凭据");
        }
    }

    private static boolean isSha256(String value) {
        if (value == null || value.length() != 64) return false;
        for (int index = 0; index < value.length(); index++) {
            char item = value.charAt(index);
            if (!((item >= '0' && item <= '9') || (item >= 'a' && item <= 'f'))) return false;
        }
        return true;
    }

    private static String safe(String value) { return value == null ? "" : value; }

    private static String readLimited(java.io.InputStream input, int maximumBytes)
            throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (total > maximumBytes - count) throw new IOException("AI 会话文件超过大小限制");
            output.write(buffer, 0, count);
            total += count;
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static <T> List<T> immutableCopy(List<T> values) {
        return Collections.unmodifiableList(values == null
                ? new ArrayList<>() : new ArrayList<>(values));
    }

    private static void validateId(String noteId) {
        if (noteId == null || !noteId.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("非法笔记 ID");
        }
    }
}
