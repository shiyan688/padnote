package com.padnote.android;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.view.animation.DecelerateInterpolator;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class NoteCanvasView extends View {
    enum Tool {
        PEN,
        HIGHLIGHTER,
        SHAPE,
        ERASER,
        LASSO,
        TEXT
    }

    interface Listener {
        void onInkStatsChanged(int strokes, int points, float pressure, String inputStatus);


        void onDocumentChanged();

        void onSelectionChanged(int selectedStrokes, boolean canUndo, boolean canRedo);

        void onViewportChanged(int currentPage, int pageCount, int zoomPercent, String status);


        void onTextBoxesChanged(List<NoteTextBox> textBoxes);

        void onTextBoxSelectionChanged(String textBoxId);

        void onTextInsertRequested(float worldX, float worldY);
    }

    enum AiSelectionKind {
        TEXT, INK, REGION;

        static AiSelectionKind fromObjects(boolean text, boolean ink, boolean image) {
            if (text && !ink && !image) return TEXT;
            if (ink && !text && !image) return INK;
            return REGION;
        }

        static AiSelectionKind fromSaved(String value) {
            if (TEXT.name().equals(value)) return TEXT;
            if (INK.name().equals(value)) return INK;
            return REGION;
        }
    }

    static final class AiSelectionSnapshot {
        PaperSource paperSource;
        final AiSelectionKind kind;
        final Bitmap bitmap;
        final byte[] pngBytes;
        final RectF sourceBounds;
        final int strokeCount;
        final int pointCount;
        final boolean lassoMaskApplied;

        AiSelectionSnapshot(Bitmap bitmap, byte[] pngBytes, RectF sourceBounds, int strokeCount,
                            int pointCount, boolean lassoMaskApplied) {
            this(bitmap, pngBytes, sourceBounds, strokeCount, pointCount, lassoMaskApplied,
                    AiSelectionKind.REGION);
        }

        AiSelectionSnapshot(Bitmap bitmap, byte[] pngBytes, RectF sourceBounds, int strokeCount,
                            int pointCount, boolean lassoMaskApplied, AiSelectionKind kind) {
            this.kind = kind;
            this.bitmap = bitmap;
            this.pngBytes = pngBytes;
            this.sourceBounds = sourceBounds;
            this.strokeCount = strokeCount;
            this.pointCount = pointCount;
            this.lassoMaskApplied = lassoMaskApplied;
        }
    }

    /** Frozen, single-page input for asynchronous rendering of an AI selection. */
    static final class AiSelectionRenderRequest implements AutoCloseable {
        final AiSelectionKind kind;
        final PdfExportSnapshot snapshot;
        final int pageIndex;
        final RectF sourceBounds;
        final RectF cropBounds;
        final List<PointF> maskPoints;
        final List<String> textFragmentIds;
        final long selectionRevision;
        final int maxDimensionPx;
        final int strokeCount;
        final int pointCount;
        final boolean lassoMaskApplied;

        AiSelectionRenderRequest(PdfExportSnapshot snapshot, int pageIndex,
                                 RectF sourceBounds, RectF cropBounds,
                                 List<PointF> maskPoints, List<String> textFragmentIds,
                                 long selectionRevision,
                                 int maxDimensionPx, int strokeCount, int pointCount,
                                 boolean lassoMaskApplied, AiSelectionKind kind) {
            this.kind = kind;
            this.snapshot = snapshot;
            this.pageIndex = pageIndex;
            this.sourceBounds = new RectF(sourceBounds);
            this.cropBounds = new RectF(cropBounds);
            List<PointF> copied = new ArrayList<>(maskPoints.size());
            for (PointF point : maskPoints) copied.add(new PointF(point.x, point.y));
            this.maskPoints = Collections.unmodifiableList(copied);
            this.textFragmentIds = Collections.unmodifiableList(
                    new ArrayList<>(textFragmentIds));
            this.selectionRevision = selectionRevision;
            this.maxDimensionPx = maxDimensionPx;
            this.strokeCount = strokeCount;
            this.pointCount = pointCount;
            this.lassoMaskApplied = lassoMaskApplied;
        }

        @Override public void close() { snapshot.close(); }
    }

    /** Immutable document state used by the final PDF exporter. */
    static final class PdfExportSnapshot implements AutoCloseable {
        interface PageCallback {
            void onRendered(Bitmap page);

            void onFailure(Exception error);
        }
        interface PageSequenceCallback {
            /** Bitmap ownership transfers to caller; validation callers should recycle it before returning. */
            void onPageRendered(int pageIndex, Bitmap page);
            void onComplete();
            void onFailure(Exception error);
        }

        private final NoteCanvasView owner;
        private final int pageCount;
        private final float pageWidth;
        private final float pageHeight;
        private final float pageGap;
        private final float density;
        private final PageStyle pageStyle;
        private final PdfPageGeometry pdfPageGeometry;
        private final List<InkStroke> strokes;
        private final List<NoteImage> images;
        private final List<NoteTextBox> textBoxes;
        private final PdfBackground pdfBackground;
        private final String candidateFlowId;
        /** Canvas-world/native height values, directly comparable to NoteTextBox.height. */
        private final Map<String, Float> candidateMeasuredWorldHeights = new LinkedHashMap<>();
        private final Set<String> candidateFragmentsSkippedFromRaster = new LinkedHashSet<>();
        private final Handler mainHandler = new Handler(Looper.getMainLooper());
        private final ExecutorService pageRenderExecutor = Executors.newSingleThreadExecutor();
        private volatile boolean closed;
        private boolean resourcesClosed;
        private CompiledTextWebView activeTextView;
        private FrameLayout activeHost;
        private PageCallback activePageCallback;

        PdfExportSnapshot(NoteCanvasView owner, int pageCount, float pageWidth,
                          float pageHeight, float pageGap, float density,
                          PageStyle pageStyle, PdfPageGeometry pdfPageGeometry,
                          List<InkStroke> strokes,
                          List<NoteImage> images, List<NoteTextBox> textBoxes,
                          PdfBackground pdfBackground, String candidateFlowId) {
            this.owner = owner;
            this.pageCount = pageCount;
            this.pageWidth = pageWidth;
            this.pageHeight = pageHeight;
            this.pageGap = pageGap;
            this.density = density;
            this.pageStyle = pageStyle;
            this.pdfPageGeometry = pdfPageGeometry;
            this.strokes = strokes;
            this.images = images;
            this.textBoxes = textBoxes;
            this.pdfBackground = pdfBackground;
            this.candidateFlowId = candidateFlowId;
        }

        Map<String, Float> candidateMeasuredWorldHeights() {
            synchronized (candidateMeasuredWorldHeights) {
                return new LinkedHashMap<>(candidateMeasuredWorldHeights);
            }
        }
        boolean wasCandidateFragmentSkipped(String fragmentId) {
            synchronized (candidateMeasuredWorldHeights) {
                return candidateFragmentsSkippedFromRaster.contains(fragmentId);
            }
        }

        int getPageCount() {
            return pageCount;
        }
        boolean isClosed() { return closed; }

        float getPageWidth() { return pageWidth; }

        float getPageHeight() { return pageHeight; }

        PdfPageGeometry getPdfPageGeometry() throws IOException {
            if (pdfPageGeometry == null) {
                throw new IOException(owner.getContext().getString(
                        R.string.canvas_pdf_page_size_invalid));
            }
            return pdfPageGeometry;
        }

        /** Sequentially renders a bounded page range; never retains a multi-page bitmap set. */
        void renderPagesWithTextAsync(int firstPage, int lastPage, int maxDimensionPx,
                                      FrameLayout attachedHost, PageSequenceCallback callback) {
            if (callback == null) throw new IllegalArgumentException("callback required");
            if (firstPage < 0 || lastPage < firstPage || lastPage >= pageCount) {
                mainHandler.post(() -> callback.onFailure(new IOException("预览页范围无效")));
                return;
            }
            renderNextPage(firstPage,lastPage,maxDimensionPx,attachedHost,callback);
        }

        private void renderNextPage(int pageIndex, int lastPage, int maxDimensionPx,
                                    FrameLayout attachedHost, PageSequenceCallback callback) {
            if (closed) {
                mainHandler.post(() -> callback.onFailure(new IOException(owner.getContext().getString(R.string.canvas_pdf_cancelled))));
                return;
            }
            renderPageWithTextAsync(pageIndex,maxDimensionPx,attachedHost,new PageCallback() {
                @Override public void onRendered(Bitmap page) {
                    try { callback.onPageRendered(pageIndex,page); }
                    catch (RuntimeException failure) {
                        if (!page.isRecycled()) page.recycle();
                        callback.onFailure(new IOException("预览页处理失败",failure));
                        return;
                    }
                    if (!page.isRecycled()) page.recycle();
                    if (pageIndex >= lastPage) callback.onComplete();
                    else renderNextPage(pageIndex+1,lastPage,maxDimensionPx,attachedHost,callback);
                }
                @Override public void onFailure(Exception failure) { callback.onFailure(failure); }
            });
        }

        /** Renders base layers off-thread, then compiles/composites every saved text fragment on UI. */
        void renderPageWithTextAsync(int pageIndex, int maxDimensionPx, FrameLayout attachedHost,
                                     PageCallback callback) {
            if (callback == null) throw new IllegalArgumentException("callback required");
            if (closed) {
                mainHandler.post(() -> callback.onFailure(new IOException(owner.getContext().getString(R.string.canvas_pdf_cancelled))));
                return;
            }
            try { pageRenderExecutor.execute(() -> {
                final Bitmap page;
                try { page=renderBasePage(pageIndex,maxDimensionPx); }
                catch (Exception failure) {
                    mainHandler.post(() -> callback.onFailure(failure));
                    return;
                }
                mainHandler.post(() -> {
                    if (closed || page.isRecycled()) {
                        if (!page.isRecycled()) page.recycle();
                        callback.onFailure(new IOException(owner.getContext().getString(R.string.canvas_pdf_cancelled)));
                        return;
                    }
                    renderTextForPage(pageIndex,page,attachedHost,new PageCallback() {
                        @Override public void onRendered(Bitmap rendered) { callback.onRendered(rendered); }
                        @Override public void onFailure(Exception failure) {
                            if (!page.isRecycled()) page.recycle();
                            callback.onFailure(failure);
                        }
                    });
                });
            }); } catch (java.util.concurrent.RejectedExecutionException closedExecutor) {
                mainHandler.post(() -> callback.onFailure(new IOException(
                        owner.getContext().getString(R.string.canvas_pdf_cancelled), closedExecutor)));
            }
        }

        /** Draws everything except compiled text. Called by the export worker. */
        Bitmap renderBasePage(int pageIndex, int maxDimensionPx) throws IOException {
            if (closed || pageIndex < 0 || pageIndex >= pageCount) {
                throw new IOException(owner.getContext().getString(R.string.canvas_pdf_snapshot_invalid));
            }
            float longest = Math.max(pageWidth, pageHeight);
            float scale = Math.min(2f, Math.max(1f / longest,
                    Math.max(1, maxDimensionPx) / longest));
            int width = Math.max(1, Math.round(pageWidth * scale));
            int height = Math.max(1, Math.round(pageHeight * scale));
            Bitmap bitmap;
            try {
                bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            } catch (RuntimeException | OutOfMemoryError error) {
                throw new IOException(owner.getContext().getString(R.string.canvas_pdf_bitmap_fail, pageIndex + 1), error);
            }
            Canvas canvas = new Canvas(bitmap);
            try {
                canvas.drawColor(PAPER_COLOR);
                canvas.save();
                canvas.scale(scale, scale);
                drawSnapshotPage(canvas, pageIndex);
                canvas.restore();
            } catch (RuntimeException | OutOfMemoryError error) {
                bitmap.recycle();
                throw new IOException(owner.getContext().getString(R.string.canvas_pdf_render_fail, pageIndex + 1), error);
            }
            return bitmap;
        }

        private void drawSnapshotPage(Canvas canvas, int pageIndex) {
            float top = pageIndex * (pageHeight + pageGap);
            canvas.save();
            canvas.clipRect(0, 0, pageWidth, pageHeight);
            if (pdfBackground == null || !pdfBackground.hasPage(pageIndex)) {
                drawRuling(canvas);
            }
            if (pdfBackground != null) {
                pdfBackground.draw(canvas, pageIndex,
                        new RectF(0, 0, pageWidth, pageHeight), true);
            }
            Paint imagePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            for (NoteImage image : images) {
                if (image.page != pageIndex) continue;
                canvas.drawBitmap(image.bitmap, null,
                        new RectF(image.x, image.y, image.x + image.width,
                                image.y + image.height), imagePaint);
            }
            canvas.translate(0, -top);
            Paint inkPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            for (InkStroke stroke : strokes) {
                drawSnapshotStroke(canvas, inkPaint, stroke);
            }
            canvas.restore();
        }

        private void drawRuling(Canvas canvas) {
            if (pageStyle.paper == PageStyle.Paper.BLANK) return;
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(GUIDE_COLOR);
            paint.setStrokeWidth(Math.max(1f, density * 0.6f));
            float gap = Math.max(density * 18f,
                    Math.min(density * 44f, pageHeight / 26f));
            if (pageStyle.paper == PageStyle.Paper.DOTTED) {
                paint.setStyle(Paint.Style.FILL);
                float radius = Math.max(density * 0.7f, gap * 0.035f);
                for (float y = gap; y < pageHeight; y += gap) {
                    for (float x = gap; x < pageWidth; x += gap) {
                        canvas.drawCircle(x, y, radius, paint);
                    }
                }
                return;
            }
            for (float y = gap; y < pageHeight; y += gap) {
                canvas.drawLine(0, y, pageWidth, y, paint);
            }
            if (pageStyle.paper == PageStyle.Paper.GRID) {
                for (float x = gap; x < pageWidth; x += gap) {
                    canvas.drawLine(x, 0, x, pageHeight, paint);
                }
            }
        }

        private static void drawSnapshotStroke(Canvas canvas, Paint paint, InkStroke stroke) {
            if (stroke.points.isEmpty()) return;
            paint.setColor(stroke.color);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            if (stroke.highlighter) {
                Path path = new Path();
                InkPoint first = stroke.points.get(0);
                path.moveTo(first.x, first.y);
                if (stroke.points.size() == 1) path.lineTo(first.x + 0.01f, first.y);
                for (int index = 1; index < stroke.points.size(); index++) {
                    InkPoint point = stroke.points.get(index);
                    path.lineTo(point.x, point.y);
                }
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke.baseWidth);
                canvas.drawPath(path, paint);
                return;
            }
            if (stroke.points.size() == 1) {
                InkPoint point = stroke.points.get(0);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(point.x, point.y,
                        pressureWidth(point, stroke.baseWidth) / 2f, paint);
                return;
            }
            paint.setStyle(Paint.Style.STROKE);
            for (int index = 1; index < stroke.points.size(); index++) {
                InkPoint from = stroke.points.get(index - 1);
                InkPoint to = stroke.points.get(index);
                paint.setStrokeWidth((pressureWidth(from, stroke.baseWidth) +
                        pressureWidth(to, stroke.baseWidth)) / 2f);
                canvas.drawLine(from.x, from.y, to.x, to.y, paint);
            }
        }

        private static float pressureWidth(InkPoint point, float baseWidth) {
            float pressure = point.pressure > 0 ? Math.min(point.pressure, 1f) : 0.5f;
            return baseWidth * (0.45f + pressure * 0.95f);
        }

        static float containScaleForExport(float reservedNativeHeight,
                                           float visualCssHeight, float density) {
            float visualNativeHeight = visualCssHeight * density;
            if (!Float.isFinite(visualNativeHeight) || visualNativeHeight <= 0f) return 0f;
            return Math.min(1f, Math.max(1f, reservedNativeHeight) / visualNativeHeight);
        }

        /** Adds compiled fragments to a base bitmap. Must be called on the UI thread. */
        void renderTextForPage(int pageIndex, Bitmap page, FrameLayout attachedHost,
                               PageCallback callback) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                callback.onFailure(new IllegalStateException(owner.getContext().getString(R.string.canvas_pdf_main_thread)));
                return;
            }
            if (closed || page == null || page.isRecycled() ||
                    attachedHost == null || !attachedHost.isAttachedToWindow()) {
                callback.onFailure(new IOException(owner.getContext().getString(R.string.canvas_pdf_container_missing)));
                return;
            }
            List<NoteTextBox> pageText = new ArrayList<>();
            for (NoteTextBox box : textBoxes) {
                if (box.pageIndex == pageIndex) pageText.add(box);
            }
            activePageCallback = callback;
            startTextFragment(pageIndex, page, attachedHost, pageText, 0, callback);
        }

        private void startTextFragment(int pageIndex, Bitmap page, FrameLayout host,
                                       List<NoteTextBox> pageText, int index,
                                       PageCallback callback) {
            try {
                renderTextFragment(pageIndex, page, host, pageText, index, callback);
            } catch (RuntimeException | OutOfMemoryError error) {
                if (activeTextView != null && activeHost != null) {
                    disposeTextView(activeHost, activeTextView);
                }
                activePageCallback = null;
                callback.onFailure(new IOException(owner.getContext().getString(R.string.canvas_pdf_text_start_fail, pageIndex + 1), error));
            }
        }

        private void renderTextFragment(int pageIndex, Bitmap page, FrameLayout host,
                                        List<NoteTextBox> pageText, int index,
                                        PageCallback callback) {
            if (closed) {
                activePageCallback = null;
                callback.onFailure(new IOException(owner.getContext().getString(R.string.canvas_pdf_cancelled)));
                return;
            }
            if (index >= pageText.size()) {
                activePageCallback = null;
                callback.onRendered(page);
                return;
            }
            NoteTextBox box = pageText.get(index);
            float outputScale = page.getWidth() / pageWidth;
            // Match the live overlay's native geometry. WebView reports document
            // height in CSS px, which is converted with density below; scaling
            // the WebView itself would leave fixed CSS padding at a different
            // proportion and could change wrapping in the exported page.
            int viewWidth = Math.max(1, Math.round(box.width));
            PaperFigure figure = box.format == NoteTextBox.Format.MARKDOWN
                    ? PaperFigure.parseBlock(box.displaySource()) : null;
            if (figure != null) {
                int height = Math.max(1, Math.round(box.height));
                PaperFigureView view = new PaperFigureView(owner.getContext());
                view.bind(figure, false, null);
                view.measure(View.MeasureSpec.makeMeasureSpec(viewWidth, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                view.layout(0, 0, viewWidth, height);
                Canvas canvas = new Canvas(page);
                int checkpoint = canvas.save();
                try {
                    canvas.scale(outputScale, outputScale);
                    canvas.translate(box.x, box.y - pageIndex * (pageHeight + pageGap));
                    canvas.clipRect(0, 0, box.width, box.height);
                    view.draw(canvas);
                } finally {
                    canvas.restoreToCount(checkpoint);
                }
                host.post(() -> startTextFragment(pageIndex, page, host, pageText, index + 1, callback));
                return;
            }
            // A non-visible fragment may still have an estimated reservation.
            // Give it two paper heights to lay out its complete DOM; if it still
            // overflows, fail rather than silently drawing a clipped export.
            int viewHeight = Math.max(1, Math.round(pageHeight * 2f));
            CompiledTextWebView view = new CompiledTextWebView(owner.getContext());
            view.setVisibility(View.VISIBLE);
            view.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            view.getSettings().setOffscreenPreRaster(true);
            activeTextView = view;
            activeHost = host;
            host.addView(view, new FrameLayout.LayoutParams(viewWidth, viewHeight));
            int widthSpec = View.MeasureSpec.makeMeasureSpec(viewWidth, View.MeasureSpec.EXACTLY);
            int heightSpec = View.MeasureSpec.makeMeasureSpec(viewHeight, View.MeasureSpec.EXACTLY);
            view.measure(widthSpec, heightSpec);
            view.layout(0, 0, viewWidth, viewHeight);
            view.renderForExport(box.format, box.displaySource(), box.fontSizeSp,
                    box.lineHeight, box.effectiveMarkdownProfileVersion(), new CompiledTextWebView.ExportReadyListener() {
                        @Override
                        public void onReady(float measuredHeightPx, float visualHeightPx) {
                            if (closed || activeTextView != view) {
                                disposeTextView(host, view);
                                if (closed && activePageCallback == callback) {
                                    activePageCallback = null;
                                    callback.onFailure(new IOException(owner.getContext().getString(R.string.canvas_pdf_cancelled)));
                                }
                                return;
                            }
                            float visualNativeHeight = visualHeightPx * density;
                            if (!Float.isFinite(visualNativeHeight) || visualNativeHeight <= 0f ||
                                    visualNativeHeight > viewHeight + density) {
                                disposeTextView(host, view);
                                activePageCallback = null;
                                callback.onFailure(new IOException(owner.getContext().getString(R.string.canvas_pdf_text_too_tall, pageIndex + 1)));
                                return;
                            }
                            try {
                                float localY = box.y - pageIndex * (pageHeight + pageGap);
                                float reservedHeight = Math.max(1f, box.height);
                                if (candidateFlowId != null && candidateFlowId.equals(box.flowId)) {
                                    // Export validation compares this native canvas-space value directly
                                    // with box.height; do not divide by display density here.
                                    synchronized (candidateMeasuredWorldHeights) {
                                        candidateMeasuredWorldHeights.put(box.id, visualNativeHeight);
                                    }
                                    if (!exportFragmentMayScale(box)
                                            && visualNativeHeight > reservedHeight + 2f) {
                                        synchronized (candidateMeasuredWorldHeights) {
                                            candidateFragmentsSkippedFromRaster.add(box.id);
                                        }
                                        disposeTextView(host, view);
                                        startTextFragment(pageIndex, page, host, pageText,
                                                index + 1, callback);
                                        return;
                                    }
                                }
                                boolean atomic = exportFragmentMayScale(box);
                                if (!atomic && visualNativeHeight > reservedHeight + density * 2f) {
                                    disposeTextView(host, view);
                                    activePageCallback = null;
                                    callback.onFailure(new IOException(owner.getContext().getString(R.string.canvas_pdf_reserved_overflow, pageIndex + 1)));
                                    return;
                                }
                                // Whole-fragment containment is reserved for truly
                                // indivisible content. Scaling ordinary prose per
                                // page makes one flow change type size at every
                                // fragment and hides bad pagination estimates.
                                float contain = atomic ? containScaleForExport(
                                        reservedHeight, visualHeightPx, density) : 1f;
                                Canvas canvas = new Canvas(page);
                                canvas.save();
                                canvas.clipRect(box.x * outputScale, localY * outputScale,
                                        (box.x + box.width) * outputScale,
                                        (localY + box.height) * outputScale);
                                canvas.translate(box.x * outputScale, localY * outputScale);
                                canvas.scale(outputScale * contain, outputScale * contain);
                                view.draw(canvas);
                                canvas.restore();
                            } catch (RuntimeException | OutOfMemoryError error) {
                                disposeTextView(host, view);
                                activePageCallback = null;
                                callback.onFailure(new IOException(owner.getContext().getString(R.string.canvas_pdf_composite_fail, pageIndex + 1), error));
                                return;
                            }
                            disposeTextView(host, view);
                            startTextFragment(pageIndex, page, host, pageText,
                                    index + 1, callback);
                        }

                        @Override
                        public void onFailure(String message) {
                            disposeTextView(host, view);
                            activePageCallback = null;
                            callback.onFailure(new IOException(owner.getContext().getString(R.string.canvas_pdf_page_error, pageIndex + 1, message)));
                        }
                    });
        }

        private void disposeTextView(FrameLayout host, CompiledTextWebView view) {
            view.cancelPendingRendering();
            if (view.getParent() == host) host.removeView(view);
            view.destroy();
            if (activeTextView == view) {
                activeTextView = null;
                activeHost = null;
            }
        }

        static boolean exportFragmentMayScale(NoteTextBox box) {
            if (box == null || box.format == NoteTextBox.Format.LATEX) return true;
            String source = box.displaySource() == null ? "" : box.displaySource().trim();
            return source.startsWith("```") || source.startsWith("\\[") ||
                    source.startsWith("$$") || source.contains("\n|");
        }

        @Override
        public void close() {
            closed = true;
            pageRenderExecutor.shutdownNow();
            if (Looper.myLooper() != Looper.getMainLooper()) {
                mainHandler.post(this::disposeResources);
            } else {
                disposeResources();
            }
        }

        private void disposeResources() {
            if (resourcesClosed) return;
            resourcesClosed = true;
            if (activeTextView != null && activeHost != null) {
                disposeTextView(activeHost, activeTextView);
            }
            if (activePageCallback != null) {
                PageCallback callback = activePageCallback;
                activePageCallback = null;
                callback.onFailure(new IOException(owner.getContext().getString(R.string.canvas_pdf_cancelled)));
            }
            if (pdfBackground != null) pdfBackground.close();
        }
    }

    /**
     * Undo state. Flows are the fact source, so a snapshot stores flows and
     * rebuilds fragments on restore; keeping fragments here would let undo
     * resurrect geometry that disagrees with its own flow.
     */
    private static final class DocumentSnapshot {
        final List<InkStroke> strokes;
        final List<TextFlow> flows;
        final int pageCount;
        List<NoteImage> images = new ArrayList<>();

        DocumentSnapshot(List<InkStroke> strokes, List<TextFlow> flows, int pageCount) {
            this.strokes = strokes;
            this.flows = flows;
            this.pageCount = pageCount;
        }
    }

    enum AiEditState { EMPTY, APPLIED, UNDONE, MIXED, CONFLICT, BUSY }

    static final class AiEditSnapshot {
        final Map<String, TextFlow> flows;
        final List<NoteTextBox> fragments;
        final int pageCount;
        final long pageEditSerial;
        final long pageTopologySerial;

        AiEditSnapshot(Map<String, TextFlow> flows, List<NoteTextBox> fragments,
                       int pageCount, long pageEditSerial, long pageTopologySerial) {
            this.flows = flows;
            this.fragments = fragments;
            this.pageCount = pageCount;
            this.pageEditSerial = pageEditSerial;
            this.pageTopologySerial = pageTopologySerial;
        }
    }

    private static final class AiFlowChange {
        final TextFlow before;
        TextFlow after;

        AiFlowChange(TextFlow before, TextFlow after) {
            this.before = before == null ? null : before.copy();
            this.after = after == null ? null : after.copy();
        }
    }

    static final class AiEditRecord {
        final String ownerId;
        private final Map<String, AiFlowChange> changes = new LinkedHashMap<>();
        private int beforePageCount = -1;
        private int afterPageCount = -1;
        private AiEditSnapshot afterSnapshot;
        private long pageEditSerialAtCapture;
        private long pageTopologySerialAtCapture;
        private final Map<String, InkStroke> baselineStrokes = new LinkedHashMap<>();
        private final Map<String, String> baselineImages = new LinkedHashMap<>();

        AiEditRecord(String ownerId) {
            this.ownerId = ownerId == null ? "" : ownerId;
        }

        boolean hasChanges() { return !changes.isEmpty(); }

        int changedFlowCount() { return changes.size(); }

        List<String> changedFlowIds() {
            return Collections.unmodifiableList(new ArrayList<>(changes.keySet()));
        }
    }

    static final class AiEditApplyResult {
        final AiEditState state;
        final int changedFlows;
        final int conflictFlows;

        AiEditApplyResult(AiEditState state, int changedFlows, int conflictFlows) {
            this.state = state;
            this.changedFlows = changedFlows;
            this.conflictFlows = conflictFlows;
        }
    }

    static final class TextFragmentLayout {
        final String source;
        final int pageIndex;
        final float x;
        final float y;
        final float width;
        final float height;

        TextFragmentLayout(String source, int pageIndex, float x, float y,
                           float width, float height) {
            this.source = source;
            this.pageIndex = pageIndex;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }
    }

    /** Result of a manual flow edit. A NONE failure is only valid on commit. */
    static final class TextEditResult {
        final boolean committed;
        final TextFlowCapacity.Failure failure;

        private TextEditResult(boolean committed, TextFlowCapacity.Failure failure) {
            this.committed = committed;
            this.failure = failure;
        }

        static TextEditResult committed() {
            return new TextEditResult(true, TextFlowCapacity.Failure.NONE);
        }

        static TextEditResult rejected(TextFlowCapacity.Failure failure) {
            if (failure == null || failure == TextFlowCapacity.Failure.NONE) {
                throw new IllegalArgumentException("a rejected text edit needs a failure reason");
            }
            return new TextEditResult(false, failure);
        }
    }

    static final class AgentResultAppendCandidate {
        final JSONObject document;
        final String flowId;
        final boolean alreadyApplied;
        final AgentResultPlacement placement;
        final TextFlow candidateFlow;
        List<TextFragmentLayout> layouts;
        int firstPageIndex;
        int lastPageIndex;
        int measuredPasses;
        boolean previewLayoutStable;
        AgentResultAppendCandidate(JSONObject document, String flowId, boolean alreadyApplied) {
            this(document, flowId, alreadyApplied, AgentResultPlacement.append(),
                    null, Collections.emptyList(), -1, -1);
        }
        AgentResultAppendCandidate(JSONObject document, String flowId, boolean alreadyApplied,
                                   AgentResultPlacement placement, TextFlow candidateFlow,
                                   List<TextFragmentLayout> layouts, int firstPageIndex, int lastPageIndex) {
            this.document=document; this.flowId=flowId; this.alreadyApplied=alreadyApplied;
            this.placement=placement;
            this.candidateFlow=candidateFlow;
            this.layouts=new ArrayList<>(layouts);
            this.firstPageIndex=firstPageIndex; this.lastPageIndex=lastPageIndex;
        }
    }

    /** Detached image placement; the live paper is not changed until a durable CAS succeeds. */
    static final class AgentImagePlacementCandidate {
        final JSONObject document;
        final NoteImage image;
        final long documentGeneration;
        final int pageIndex;
        final boolean overlap;
        final boolean newNote;
        final String noteId,title;
        AgentImagePlacementCandidate(JSONObject document,NoteImage image,long generation,
                                     int pageIndex,boolean overlap,boolean newNote,String noteId,String title){
            this.document=document;this.image=image;this.documentGeneration=generation;
            this.pageIndex=pageIndex;this.overlap=overlap;this.newNote=newNote;this.noteId=noteId;this.title=title;
        }
    }

    /** Detached, rendered-before-commit candidate for a per-flow typography switch. */
    static final class TypographySwitchCandidate {
        final String flowId;
        final String source;
        final NoteTextBox.Format format;
        final int baseProfile;
        final int targetProfile;
        final long baseDocumentGeneration;
        final int baseSchemaVersion;
        int candidatePageCount;
        final TextFlow baselineFlow;
        List<TextFragmentLayout> baselineLayouts;
        int baselinePageCount;
        final TextFlow candidateFlow;
        List<TextFragmentLayout> layouts;
        PdfExportSnapshot before;
        PdfExportSnapshot after;
        boolean measured;
        boolean accepted;

        TypographySwitchCandidate(String flowId, String source, NoteTextBox.Format format,
                int baseProfile, int targetProfile, long baseDocumentGeneration,
                int baseSchemaVersion, int candidatePageCount, TextFlow baselineFlow,
                List<TextFragmentLayout> baselineLayouts, int baselinePageCount,
                TextFlow candidateFlow, List<TextFragmentLayout> layouts,
                PdfExportSnapshot before, PdfExportSnapshot after) {
            this.flowId = flowId; this.source = source; this.format = format;
            this.baseProfile = baseProfile; this.targetProfile = targetProfile;
            this.baseDocumentGeneration = baseDocumentGeneration;
            this.baseSchemaVersion = baseSchemaVersion;
            this.candidatePageCount = candidatePageCount;
            this.baselineFlow = baselineFlow;
            this.baselineLayouts = new ArrayList<>(baselineLayouts);
            this.baselinePageCount = baselinePageCount;
            this.candidateFlow = candidateFlow; this.layouts = layouts;
            this.before = before; this.after = after;
        }
    }

    private static final class DeferredTypographyHeight {
        final String fragmentId;
        final String flowId;
        final int renderLayoutEpoch;
        final String flowSource;
        final String fragmentSource;
        final NoteTextBox.Format format;
        final int markdownProfileVersion;
        final float flowWidth;
        final float fragmentWidth;
        final float fontSizeSp;
        final float lineHeight;
        final float measuredHeightDp;

        DeferredTypographyHeight(NoteTextBox fragment, TextFlow flow, float measuredHeightDp) {
            fragmentId = fragment.id;
            flowId = flow.id;
            renderLayoutEpoch = fragment.renderLayoutEpoch;
            flowSource = flow.source;
            fragmentSource = fragment.fragmentSource;
            format = flow.format;
            markdownProfileVersion = flow.effectiveMarkdownProfileVersion();
            flowWidth = flow.width;
            fragmentWidth = fragment.width;
            fontSizeSp = flow.fontSizeSp;
            lineHeight = flow.lineHeight;
            this.measuredHeightDp = measuredHeightDp;
        }
    }

    static final class TypographyPreviewHandle {
        private final TypographySwitchCandidate candidate;
        private volatile boolean cancelled;
        private boolean finished;
        private volatile PdfExportSnapshot activeSnapshot;
        TypographyPreviewHandle(TypographySwitchCandidate candidate) {
            this.candidate = candidate;
        }
        void cancel() {
            PdfExportSnapshot active;
            synchronized (this) {
                cancelled = true;
                active = activeSnapshot;
                activeSnapshot = null;
            }
            if (candidate != null) {
                candidate.measured = false;
                closeDistinct(candidate.before, candidate.after, active);
            } else if (active != null) active.close();
        }
        boolean isCancelled() { return cancelled; }
        synchronized boolean owns(PdfExportSnapshot snapshot) {
            return !cancelled && !finished && activeSnapshot == snapshot;
        }
        synchronized boolean setActive(PdfExportSnapshot snapshot) {
            if (cancelled || finished) return false;
            activeSnapshot = snapshot;
            return true;
        }
        synchronized boolean finish() {
            if (cancelled || finished) return false;
            finished = true;
            activeSnapshot = null;
            return true;
        }
        synchronized boolean completeReady(TypographySwitchCandidate value,
                TypographyPreparationCallback callback) {
            if (cancelled || finished) return false;
            finished = true;
            activeSnapshot = null;
            value.measured = true;
            callback.onReady(value);
            return true;
        }
        synchronized void deliverFailure(TypographyPreparationCallback callback, Exception error) {
            if (!cancelled) callback.onFailure(error);
        }
        private static void closeDistinct(PdfExportSnapshot first, PdfExportSnapshot second,
                PdfExportSnapshot third) {
            if (first != null) first.close();
            if (second != null && second != first) second.close();
            if (third != null && third != first && third != second) third.close();
        }
    }

    interface TypographyPreparationCallback {
        void onReady(TypographySwitchCandidate candidate);
        void onFailure(Exception error);
    }

    /**
     * Applied to estimated block heights. Reserving slightly more than the
     * measured height keeps content from being clipped when device font metrics
     * differ from the calibration baseline; the cost of overshooting is only a
     * little unused space at the bottom of a fragment.
     */
    private static final float BLOCK_HEIGHT_SAFETY = 1.06f;

    /** How far measured height may exceed the reservation before correcting. */
    private static final float MEASURED_HEIGHT_TOLERANCE = 1.01f;
    /** Ceiling on the learned correction, so one odd fragment cannot balloon a flow. */
    private static final float MAX_HEIGHT_CORRECTION = 2.0f;
    /** Bounds the measure-reflow loop; without it a fragment could reflow forever. */
    private static final int MAX_HEIGHT_CORRECTION_PASSES = 3;

    private static final int PAPER_COLOR = Color.rgb(251, 250, 246);
    private static final int GUIDE_COLOR = Color.rgb(220, 227, 232);
    private static final int DEFAULT_INK_COLOR = Color.rgb(23, 33, 43);
    private static final int SELECTION_COLOR = Color.rgb(40, 94, 168);
    private static final int WORKSPACE_COLOR = Color.rgb(225, 229, 232);
    private static final int MAX_HISTORY = 30;
    private static final float MIN_VIEWPORT_SCALE = 0.45f;
    private static final float MAX_VIEWPORT_SCALE = 4f;

    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint renderPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint selectionPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selectionFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint eraserCursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pagePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pageShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pageNumberPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotGuidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dragPreviewFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dragPreviewStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dragPreviewLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint previewPageBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint previewPageLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pullIndicatorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pullIndicatorTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pullTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<InkStroke> strokes = new ArrayList<>();
    private final List<NoteImage> images = new ArrayList<>();
    private final List<NoteImage> selectedImages = new ArrayList<>();
    private final Paint imagePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF imageBounds = new RectF();
    private NoteImage resizingImage;
    /**
     * Authoring state for page text, keyed by flow id. This is the fact source;
     * {@link #textBoxes} holds only what the layout pass derived from it.
     */
    /** Paper style. Defaults to the pre-styles appearance for older notes. */
    private PageStyle pageStyle = PageStyle.legacyDefault();
    private PdfBackground pdfBackground;
    private final RectF pdfPageBounds = new RectF();
    private int pdfPageCount;

    private final Map<String, TextFlow> textFlows = new LinkedHashMap<>();
    private final List<NoteTextBox> textBoxes = new ArrayList<>();

    /**
     * Nesting depth of {@link #beginUndoTransaction()}. Above zero, individual
     * mutations stop pushing their own snapshots so a multi-step action stays one
     * undo step.
     */
    private int undoTransactionDepth;
    private long explicitPageEditSerial;
    private long pageTopologySerial;
    private String continuousAiUndoOwner;
    private String aiUndoTransactionOwner;
    private DocumentSnapshot pendingAiUndoSnapshot;

    /** Where the flow being dragged would land; empty when no drag is active. */
    private final List<RectF> dragPreviewRects = new ArrayList<>();
    private String dragPreviewFlowId;
    private int dragPreviewPageLabel;
    /** How long a drag must rest against a viewport edge before turning the page. */
    private static final long EDGE_HOLD_MS = 500L;
    private int edgeHoldDirection;
    private long edgeHoldStartedAt;
    private final List<InkStroke> selectedStrokes = new ArrayList<>();
    private final List<PointF> lassoPoints = new ArrayList<>();
    private final List<PointF> selectionMaskPoints = new ArrayList<>();
    private final Deque<DocumentSnapshot> undoStack = new ArrayDeque<>();
    private final Deque<DocumentSnapshot> redoStack = new ArrayDeque<>();
    /** Exact pre-insertion undo snapshot owned by each in-session empty text draft. */
    private final Map<String, DocumentSnapshot> placeholderUndoOwners = new LinkedHashMap<>();
    private String selectedTextBoxId;
    private final Set<String> aiSelectedTextFragmentIds = new LinkedHashSet<>();
    private final List<PointF> aiSelectionMaskPoints = new ArrayList<>();
    private long aiSelectionRevision;
    private boolean aiLassoCrossedPage;

    private InkStroke currentStroke;

    /**
     * Offscreen cache of every finished stroke, in screen space.
     *
     * <p>Without it {@code onDraw} redrew all ink every frame, and because line
     * width follows pen pressure each stroke costs one {@code drawLine} per
     * sample. A page of notes is tens of thousands of draw calls per frame, so
     * latency grew with everything previously written. Finished ink now goes here
     * once and only the stroke under the pen is drawn live, making frame cost
     * independent of how much the page already holds.
     *
     * <p>The cache holds the viewport transform it was built with; any pan, zoom
     * or page change invalidates it.
     */
    private Bitmap inkCache;
    private Canvas inkCacheCanvas;
    private boolean inkCacheDirty = true;
    private float inkCacheScale = Float.NaN;
    private float inkCachePanX = Float.NaN;
    private float inkCachePanY = Float.NaN;
    private final Paint inkCachePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    /** Cached display density; resolving it per frame showed up in the hot path. */
    private float cachedDensity;
    private Listener listener;
    private Tool selectedTool = Tool.PEN;
    private Tool activeGestureTool = Tool.PEN;
    private int selectedColor = DEFAULT_INK_COLOR;
    private float selectedWidth;
    private float highlighterWidth;
    private int highlighterColor = Color.rgb(255, 205, 45);
    private int shapeType = 0; // 0 rectangle, 1 line, 2 ellipse
    private final Path highlighterPath = new Path();
    private float eraserRadius;
    private boolean penOnly = true;
    private boolean movingSelection = false;
    private boolean documentChangedInGesture = false;
    private boolean showEraserCursor = false;
    private final TextPlacementPolicy textPlacementPolicy = new TextPlacementPolicy();
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private int activeToolType = MotionEvent.TOOL_TYPE_UNKNOWN;
    private int activeGesturePageIndex = 0;
    private int pointCount = 0;
    private long strokeSerial = 0;
    /** Persisted note-level schema remains stable for legacy notes until an explicit upgrade. */
    private int noteSchemaVersion = 10;
    private long documentGeneration;
    private boolean typographyCasInFlight;
    private final Map<String, DeferredTypographyHeight> deferredTypographyHeights =
            new LinkedHashMap<>();
    private int deferredTypographyHeightLimit;
    private boolean deferredTypographyHeightOverflow;
    private boolean deferredTypographyRemeasureRequired;
    private float lastGestureX = 0;
    private float lastGestureY = 0;
    private int pageCount = 1;
    private double pageWidth64 = 0d;
    private double pageHeight64 = 0d;
    private double pageGap64 = 0d;
    private boolean pageGapInitialized;
    private double viewportScale64 = 1d;
    private double viewportCenterX64 = 0d;
    private double viewportCenterY64 = 0d;
    private boolean viewportCenterDirty;
    /** Changes only when the user or a real resize changes the visible viewport. */
    private long viewportRevision;
    private boolean sidecarViewportRestorePending;
    private double sidecarExpectedZoom, sidecarExpectedCenterX, sidecarExpectedCenterY;
    private float pageWidth = 0;
    private float pageHeight = 0;
    private float pageGap = 0;
    private float viewportScale = 1f;
    private float viewportPanX = 0;
    private float viewportPanY = 0;
    private boolean viewportInitialized = false;
    private boolean restoreViewportCenter = false;
    private float restoredViewportZoom = 0;
    private float restoredViewportCenterX = 0;
    private float restoredViewportCenterY = 0;
    private boolean navigationGesture = false;
    private float navigationLastFocusX = 0;
    private float navigationLastFocusY = 0;
    private float navigationLastSpan = 0;
    private float navigationRawPanY = 0;
    private float bottomPullDistance = 0;
    private ValueAnimator viewportReturnAnimator;

    public NoteCanvasView(Context context) {
        this(context, null);
    }

    public NoteCanvasView(Context context, AttributeSet attrs) {
        super(context, attrs);
        selectedWidth = dp(2);
        highlighterWidth = dp(12);
        eraserRadius = dp(15);

        guidePaint.setColor(GUIDE_COLOR);
        guidePaint.setStrokeWidth(dp(0.6f));

        renderPaint.setStrokeCap(Paint.Cap.ROUND);
        renderPaint.setStrokeJoin(Paint.Join.ROUND);

        selectionPaint.setColor(SELECTION_COLOR);
        selectionPaint.setStyle(Paint.Style.STROKE);
        selectionPaint.setStrokeWidth(dp(1.8f));
        selectionPaint.setPathEffect(new DashPathEffect(new float[]{dp(7), dp(5)}, 0));

        selectionFillPaint.setColor(Color.argb(22, 40, 94, 168));
        selectionFillPaint.setStyle(Paint.Style.FILL);

        eraserCursorPaint.setColor(Color.argb(190, 182, 74, 59));
        eraserCursorPaint.setStyle(Paint.Style.STROKE);
        eraserCursorPaint.setStrokeWidth(dp(1.5f));

        pagePaint.setColor(PAPER_COLOR);
        pagePaint.setStyle(Paint.Style.FILL);
        pageShadowPaint.setColor(Color.argb(42, 45, 57, 66));
        pageShadowPaint.setStyle(Paint.Style.FILL);
        pageNumberPaint.setColor(Color.rgb(132, 143, 151));
        pageNumberPaint.setTextSize(dp(11));
        pageNumberPaint.setTextAlign(Paint.Align.RIGHT);
        dotGuidePaint.setStyle(Paint.Style.FILL);
        dotGuidePaint.setColor(GUIDE_COLOR);
        dragPreviewFillPaint.setStyle(Paint.Style.FILL);
        dragPreviewFillPaint.setColor(Color.argb(38, 40, 94, 168));
        dragPreviewStrokePaint.setStyle(Paint.Style.STROKE);
        dragPreviewStrokePaint.setStrokeWidth(dp(1.5f));
        dragPreviewStrokePaint.setColor(Color.argb(150, 40, 94, 168));
        dragPreviewStrokePaint.setPathEffect(
                new DashPathEffect(new float[]{dp(7), dp(5)}, 0));
        dragPreviewLabelPaint.setColor(Color.argb(200, 40, 94, 168));
        dragPreviewLabelPaint.setTextSize(dp(11));
        previewPageBorderPaint.setColor(Color.argb(180, 40, 94, 168));
        previewPageBorderPaint.setStyle(Paint.Style.STROKE);
        previewPageBorderPaint.setStrokeWidth(dp(1.5f));
        previewPageLabelPaint.setColor(Color.rgb(57, 91, 132));
        previewPageLabelPaint.setTextSize(dp(12));
        previewPageLabelPaint.setTextAlign(Paint.Align.CENTER);
        pullIndicatorPaint.setColor(SELECTION_COLOR);
        pullIndicatorPaint.setStyle(Paint.Style.STROKE);
        pullIndicatorPaint.setStrokeCap(Paint.Cap.ROUND);
        pullIndicatorPaint.setStrokeWidth(dp(4));
        pullIndicatorTrackPaint.setColor(Color.argb(65, 40, 94, 168));
        pullIndicatorTrackPaint.setStyle(Paint.Style.STROKE);
        pullIndicatorTrackPaint.setStrokeWidth(dp(4));
        pullTextPaint.setTextSize(dp(12));
        pullTextPaint.setTextAlign(Paint.Align.CENTER);

        setBackgroundColor(WORKSPACE_COLOR);
        setFocusable(true);
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setTool(Tool tool) {
        if (textPlacementPolicy.current() != null) {
            cancelPendingTextPlacement();
        }
        if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
            return;
        }
        selectedTool = tool;
        lassoPoints.clear();
        showEraserCursor = false;
        if (tool != Tool.LASSO) {
            clearSelectionInternal();
        }
        invalidate();
        dispatchSelectionState();
        dispatchStats(0, toolStatus(tool));
    }

    Tool getTool() {
        return selectedTool;
    }

    void clearTextBoxSelection() {
        if (selectedTextBoxId == null && aiSelectedTextFragmentIds.isEmpty()) {
            return;
        }
        selectedTextBoxId = null;
        aiSelectedTextFragmentIds.clear();
        bumpAiSelectionRevision();
        dispatchSelectionState();
    }

    void setSelectedColor(int color) {
        selectedColor = color;
    }

    void setSelectedWidthDp(float widthDp) {
        selectedWidth = dp(widthDp);
    }

    void setHighlighterStyle(int color, float widthDp) {
        highlighterColor = color;
        highlighterWidth = dp(Math.max(4, Math.min(32, widthDp)));
    }

    void setShapeType(int type) { shapeType = Math.max(0, Math.min(2, type)); }

    void setEraserSizeDp(float diameterDp) {
        eraserRadius = dp(diameterDp) / 2f;
        invalidate();
    }

    void setPenOnly(boolean enabled) {
        if (penOnly != enabled) cancelPendingTextPlacement();
        penOnly = enabled;
    }

    boolean isPenOnly() {
        return penOnly;
    }

    int getStrokeCount() {
        return strokes.size();
    }

    int getPointCount() {
        return pointCount;
    }

    int getSelectionCount() {
        return selectedStrokes.size() + selectedImages.size() + (hasPdfSelection() ? 1 : 0);
    }

    /** AI-only predicate; deliberately does not change delete/copy selection semantics. */
    boolean hasAiSelection() {
        if (aiLassoCrossedPage) return true;
        if (getSelectionCount() > 0) return true;
        for (String id : aiSelectedTextFragmentIds) {
            if (findTextBox(id) != null) return true;
        }
        return false;
    }

    long getAiSelectionRevision() {
        return aiSelectionRevision;
    }

    /** Selects one exact visible fragment for AI without promoting its whole flow. */
    boolean selectAiTextFragment(String fragmentId) {
        if (Looper.myLooper() != Looper.getMainLooper()) return false;
        NoteTextBox fragment = findTextBox(fragmentId);
        if (fragment == null || fragmentId.trim().isEmpty()) return false;
        clearSelectionInternal();
        aiSelectedTextFragmentIds.clear();
        aiSelectedTextFragmentIds.add(fragment.id);
        selectedTextBoxId = fragment.flowId;
        bumpAiSelectionRevision();
        invalidate();
        dispatchSelectionState();
        return true;
    }

    private void bumpAiSelectionRevision() {
        aiSelectionRevision = aiSelectionRevision == Long.MAX_VALUE
                ? 1L : aiSelectionRevision + 1L;
    }

    private boolean hasMovableSelection() {
        return !selectedStrokes.isEmpty() || !selectedImages.isEmpty();
    }

    void insertImage(NoteImage image, int page) {
        ensurePageGeometry();
        checkImageBudget(image);
        pushUndoSnapshot();
        image.page = Math.max(0, Math.min(pageCount - 1, page));
        float scale = Math.min((pageWidth - dp(32)) * 0.65f / image.bitmap.getWidth(),
                (pageHeight - dp(32)) * 0.65f / image.bitmap.getHeight());
        double imageWidth = image.bitmap.getWidth() * (double) scale;
        double imageHeight = image.bitmap.getHeight() * (double) scale;
        image.setGeometry((pageWidth - imageWidth) / 2d, (pageHeight - imageHeight) / 2d,
                imageWidth, imageHeight);
        images.add(image);
        clearSelectionInternal();
        selectedImages.add(image);
        selectedTool = Tool.LASSO;
        invalidate();
        dispatchSelectionState();
        dispatchStats(0, getContext().getString(R.string.canvas_insert_image));
        notifyDocumentChanged();
    }

    private void checkImageBudget(NoteImage extra) {
        long pixels = extra == null ? 0 : (long) extra.bitmap.getWidth() * extra.bitmap.getHeight();
        long encoded = extra == null ? 0 : extra.png.length();
        for (NoteImage image : images) {
            pixels += (long) image.bitmap.getWidth() * image.bitmap.getHeight();
            encoded += image.png.length();
        }
        if (pixels > NoteImage.MAX_DOCUMENT_PIXELS || encoded > NoteImage.MAX_DOCUMENT_ENCODED) {
            throw new IllegalArgumentException(getContext().getString(R.string.canvas_image_limit));
        }
    }

    private void drawImages(Canvas canvas, int pageIndex) {
        for (NoteImage image : images) {
            if (image.page != pageIndex) continue;
            imageBounds.set(image.x, pageTop(image.page) + image.y,
                    image.x + image.width, pageTop(image.page) + image.y + image.height);
            canvas.drawBitmap(image.bitmap, null, imageBounds, imagePaint);
        }
    }

    private boolean hasPdfSelection() {
        return pdfBackground != null && selectionMaskPoints.size() >= 3
                && pageIndexForWorldY(pointBounds(selectionMaskPoints).centerY()) < pdfPageCount;
    }

    int getPageCount() {
        return pageCount;
    }

    int getCurrentPage() {
        return currentPageIndex() + 1;
    }

    private RectF paperSourceHighlight;
    private final Paint paperSourcePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable finishPaperSourceHighlight = () -> {
        paperSourceHighlight = null;
        invalidate();
    };

    List<String> selectedPaperStrokeIds() {
        List<String> ids = new ArrayList<>();
        for (InkStroke stroke : selectedStrokes) ids.add(stroke.id);
        return ids;
    }

    boolean focusPaperStrokes(List<String> ids) {
        if (ids.isEmpty() || getWidth() <= 0 || getHeight() <= 0 || isUserInteractionActive()) return false;
        java.util.Set<String> wanted = new java.util.HashSet<>(ids);
        RectF bounds = null;
        int page = -1;
        for (InkStroke stroke : strokes) {
            if (!wanted.remove(stroke.id)) continue;
            int current = pageForStroke(stroke);
            if (current < 0 || (page >= 0 && current != page)) return false;
            page = current;
            bounds = unionBounds(bounds, strokeBounds(stroke, true));
        }
        if (!wanted.isEmpty() || bounds == null || bounds.isEmpty()) return false;
        viewportPanX = getWidth() / 2f - bounds.centerX() * viewportScale;
        viewportPanY = getHeight() / 2f - bounds.centerY() * viewportScale;
        clampViewport(false);
        noteViewportMutation();
        paperSourceHighlight = new RectF(bounds);
        removeCallbacks(finishPaperSourceHighlight);
        postDelayed(finishPaperSourceHighlight, 1800);
        dispatchViewportState(getContext().getString(R.string.paper_source_jump));
        invalidate();
        return true;
    }

    void returnToPaperViewport(PersistedViewport previous) {
        if (previous == null || getWidth() <= 0 || getHeight() <= 0) return;
        viewportScale = clamp((float) (fittedPageScale() * previous.relativeZoom),
                MIN_VIEWPORT_SCALE, MAX_VIEWPORT_SCALE);
        viewportScale64 = viewportScale;
        viewportPanX = (float) (getWidth() * 0.5 - previous.centerX * viewportScale);
        viewportPanY = (float) (getHeight() * 0.5 - previous.centerY * viewportScale);
        clampViewport(false);
        noteViewportMutation();
        removeCallbacks(finishPaperSourceHighlight);
        paperSourceHighlight = null;
        dispatchViewportState(getContext().getString(R.string.paper_back_position));
        invalidate();
    }

    void goToPage(int pageIndex) {
        ensurePageGeometry();
        scrollViewportToPage(Math.max(0, Math.min(pageCount - 1, pageIndex)));
        invalidate();
    }

    int getZoomPercent() {
        return Math.round(viewportScale * 100f);
    }

    float getViewportScale() {
        return viewportScale;
    }

    float getViewportPanX() {
        return viewportPanX;
    }

    float getViewportPanY() {
        return viewportPanY;
    }

    static final class PersistedViewport {
        final double relativeZoom;
        final double centerX;
        final double centerY;

        PersistedViewport(double relativeZoom, double centerX, double centerY) {
            this.relativeZoom = relativeZoom;
            this.centerX = centerX;
            this.centerY = centerY;
        }
    }

    long getViewportRevision() { return viewportRevision; }

    PersistedViewport capturePersistedViewport() {
        if (getWidth() <= 0 || getHeight() <= 0 || pageWidth <= 0 || pageHeight <= 0) return null;
        double centerX = viewportCenterDirty ? screenToWorldX(getWidth() / 2f) : viewportCenterX64;
        double centerY = viewportCenterDirty ? screenToWorldY(getHeight() / 2f) : viewportCenterY64;
        double relativeZoom = viewportScale / Math.max(0.001f, fittedPageScale());
        NoteViewportStore.State state = new NoteViewportStore.State(relativeZoom, centerX, centerY);
        if (!state.isValid()) return null;
        return new PersistedViewport(relativeZoom, centerX, centerY);
    }

    boolean applyPersistedViewport(NoteViewportStore.State state) {
        if (state == null || !state.isValid()) return false;
        viewportRevision = 0;
        long previousRevision = viewportRevision;
        sidecarExpectedZoom = state.relativeZoom;
        sidecarExpectedCenterX = state.centerX;
        sidecarExpectedCenterY = state.centerY;
        sidecarViewportRestorePending = true;
        restoredViewportZoom = (float) state.relativeZoom;
        restoredViewportCenterX = (float) state.centerX;
        restoredViewportCenterY = (float) state.centerY;
        restoreViewportCenter = true;
        viewportInitialized = false;
        initializeViewportIfReady(false);
        invalidate();
        return viewportRevision != previousRevision;
    }

    List<NoteTextBox> getTextBoxes() {
        return copyTextBoxes(textBoxes);
    }

    String singleSelectedMathFormula() {
        if (selectedTextBoxId == null) return null;
        String found = null;
        for (NoteTextBox box : textBoxes) if (selectedTextBoxId.equals(box.flowId)) {
            String s = box.displaySource().trim();
            if (box.format == NoteTextBox.Format.MARKDOWN) {
                if (s.startsWith("$$") && s.endsWith("$$")) s=s.substring(2,s.length()-2).trim();
                else if (s.startsWith("$") && s.endsWith("$") && s.length()>1) s=s.substring(1,s.length()-1).trim();
                else if (s.startsWith("\\(") && s.endsWith("\\)")) s=s.substring(2,s.length()-2).trim();
                else return null;
            }
            if (found != null) return null;
            try { SafeFunction.parse(s); found=s; } catch(RuntimeException ignored) { return null; }
        }
        return found;
    }

    android.graphics.RectF getSelectionBoundsForUi() { return selectionBounds(false); }

    NoteTextBox addTextBox(NoteTextBox.Format format, String source) {
        if (activePointerId != MotionEvent.INVALID_POINTER_ID || navigationGesture) {
            return null;
        }
        float centerWorldX = screenToWorldX(getWidth() / 2f);
        float centerWorldY = screenToWorldY(getHeight() / 2f);
        return addTextBoxAt(format, source, centerWorldX, centerWorldY);
    }

    NoteTextBox addTextBoxAt(NoteTextBox.Format format, String source,
                             float requestedX, float requestedY) {
        if (activePointerId != MotionEvent.INVALID_POINTER_ID || navigationGesture) {
            return null;
        }
        ensurePageGeometry();
        if (!pointInsideAnyPage(requestedX, requestedY)) {
            dispatchStats(0, getContext().getString(R.string.canvas_insert_text_tap));
            return null;
        }
        float margin = dp(16);
        float minimumWidth = Math.min(dp(180), pageWidth - margin * 2f);
        int pageIndex = pageIndexForWorldY(requestedY);
        float top = pageTop(pageIndex);
        float x = clamp(requestedX, margin,
                Math.max(margin, pageWidth - margin - minimumWidth));
        // A newly authored flow uses the paper remaining to the right of the
        // insertion point. Existing saved widths remain untouched in fromJson().
        float width = Math.max(minimumWidth, pageWidth - margin - x);
        float y = clamp(requestedY, top + margin,
                Math.max(top + margin, top + pageHeight - margin - dp(72)));
        TextFlow flow = new TextFlow(
                "flow-" + UUID.randomUUID().toString().replace("-", ""),
                format, source, 16f, TextFlow.DEFAULT_LINE_HEIGHT, width,
                pageIndex, x, y - top, null, newMarkdownProfileVersion(format));
        TextFlowCapacity.Failure sourceFailure = TextFlowCapacity.checkSource(flow.source);
        if (sourceFailure != TextFlowCapacity.Failure.NONE) {
            throw new TextFlowCapacity.Rejection(sourceFailure);
        }
        String normalizedSource = flow.source;
        if (!normalizedSource.isEmpty()) {
            List<TextFragmentLayout> preparedLayouts = prepareTextFlowLayouts(flow);
            pushUndoSnapshot();
            textFlows.put(flow.id, flow);
            pageCount = Math.max(pageCount, flow.lastLayoutPageCount);
            NoteTextBox first = reflowFlow(flow, preparedLayouts);
            dispatchTextBoxesChanged();
            dispatchSelectionState();
            dispatchStats(0, getContext().getString(R.string.canvas_flow_inserted,
                    flow.format.displayName()));
            notifyDocumentChanged();
            return first;
        }
        DocumentSnapshot previousUndoTop = undoStack.peek();
        pushUndoSnapshot();
        DocumentSnapshot placeholderUndo = undoStack.peek();
        if (placeholderUndo != null && placeholderUndo != previousUndoTop) {
            placeholderUndoOwners.put(flow.id, placeholderUndo);
        }
        textFlows.put(flow.id, flow);
        NoteTextBox first = reflowFlow(flow);
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        dispatchStats(0, getContext().getString(R.string.canvas_flow_inserted, flow.format.displayName()));
        notifyDocumentChanged();
        return first;
    }

    NoteTextBox addAiResultTextBox(NoteTextBox.Format format, String source, RectF anchorBounds) {
        if (activePointerId != MotionEvent.INVALID_POINTER_ID || navigationGesture) {
            return null;
        }
        ensurePageGeometry();
        String normalizedSource = source == null ? "" : source;
        if (normalizedSource.trim().isEmpty()) {
            return null;
        }
        TextFlowCapacity.Failure sourceFailure = TextFlowCapacity.checkSource(normalizedSource);
        if (sourceFailure != TextFlowCapacity.Failure.NONE) {
            throw new TextFlowCapacity.Rejection(sourceFailure);
        }
        RectF anchor = anchorBounds == null || anchorBounds.isEmpty()
                ? new RectF(pageWidth * 0.35f, screenToWorldY(getHeight() * 0.42f),
                pageWidth * 0.65f, screenToWorldY(getHeight() * 0.58f))
                : new RectF(anchorBounds);
        int pageIndex = Math.max(0, Math.min(pageCount - 1,
                pageIndexForWorldY(anchor.centerY())));
        float top = pageTop(pageIndex);
        float margin = dp(16);
        float gap = dp(22);
        float pageRight = pageWidth - margin;
        float pageBottom = top + pageHeight - margin;
        anchor.left = clamp(anchor.left, margin, pageRight);
        anchor.right = clamp(anchor.right, anchor.left, pageRight);
        anchor.top = clamp(anchor.top, top + margin, pageBottom);
        anchor.bottom = clamp(anchor.bottom, anchor.top, pageBottom);

        float width = pageWidth - margin * 2f;
        float x = margin;
        float y;

        // Automatic answers never cover handwriting or an existing text flow.
        // Use a genuinely empty band only when the whole answer fits there;
        // otherwise start after the current document so every overflow page is
        // blank too. The selection remains the page preference, not an obstacle
        // the layout is allowed to paint over.
        RectF freeRegion = pageIndex < pdfPageCount ? null : largestFreeRegion(pageIndex);
        float neededHeight = estimateUnfragmentedFlowHeight(
                format == null ? NoteTextBox.Format.MARKDOWN : format,
                normalizedSource, width, 16f, TextFlow.DEFAULT_LINE_HEIGHT,
                newMarkdownProfileVersion(format));
        if (freeRegion != null && freeRegion.height() >= neededHeight + gap) {
            y = Math.max(freeRegion.top, anchor.bottom + gap);
            if (y + neededHeight > freeRegion.bottom) {
                y = freeRegion.top;
            }
        } else {
            pageIndex = pageCount;
            top = pageTop(pageIndex);
            y = top + margin;
        }

        TextFlow flow = new TextFlow(
                "flow-ai-" + UUID.randomUUID().toString().replace("-", ""),
                format == null ? NoteTextBox.Format.MARKDOWN : format,
                normalizedSource, 16f, TextFlow.DEFAULT_LINE_HEIGHT, width,
                pageIndex, x, y - top, null, newMarkdownProfileVersion(format));
        int pageCountBeforePreview = pageCount;
        List<TextFragmentLayout> preparedLayouts;
        try {
            preparedLayouts = layoutFlow(flow);
            TextFlowCapacity.Failure layoutFailure = TextFlowCapacity.checkLayout(
                    flow.source, flow.lastLayoutPageCount, flow.lastLayoutComplete,
                    flow.lastLayoutFailureReason);
            if (layoutFailure != TextFlowCapacity.Failure.NONE) {
                throw new TextFlowCapacity.Rejection(layoutFailure,
                        localizedLayoutFailureMessage(layoutFailure));
            }
        } finally {
            pageCount = pageCountBeforePreview;
        }
        pushUndoSnapshot();
        textFlows.put(flow.id, flow);
        pageCount = Math.max(pageCount, flow.lastLayoutPageCount);
        NoteTextBox firstFragment = reflowFlow(flow, preparedLayouts);
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        dispatchViewportState(getContext().getString(R.string.canvas_ai_flow_done));
        dispatchStats(0, getContext().getString(R.string.canvas_ai_flow_hint));
        notifyDocumentChanged();
        List<NoteTextBox> laidOutFlow = findTextFlow(flow.id);
        return laidOutFlow.isEmpty() ? firstFragment
                : laidOutFlow.get(laidOutFlow.size() - 1).copy();
    }

    boolean hasAgentResultApplication(AgentResultProvenance provenance) throws java.io.IOException {
        if(provenance==null)return false;
        String flowId="flow-agent-"+provenance.applicationId;
        for(TextFlow existing:textFlows.values()) {
            if(existing.agentResult!=null
                    &&existing.agentResult.applicationId.equals(provenance.applicationId)
                    &&existing.agentResult.sameMetadata(provenance))return true;
            if(flowId.equals(existing.id))throw new java.io.IOException("AGENT_RESULT_IDENTITY_COLLISION");
        }
        return false;
    }

    /** Builds and layout-checks a new result flow at the document end without mutating live state. */
    AgentResultAppendCandidate prepareAgentResultAppend(String noteId, String title,
                                                        String result, AgentResultProvenance provenance)
            throws Exception {
        return prepareAgentResultAppend(noteId, title, result, provenance,
                AgentResultPlacement.append());
    }

    AgentResultAppendCandidate prepareAgentResultAppend(String noteId, String title,
                                                        String result, AgentResultProvenance provenance,
                                                        AgentResultPlacement placement)
            throws Exception {
        if (placement == null) throw new IllegalArgumentException("placement required");
        if (provenance == null || result == null || result.trim().isEmpty()
                || result.length() > AgentResultProvenance.MAX_UTF16_UNITS
                || !AgentResultProvenance.wellFormedUtf16(result)
                || result.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                    > AgentResultProvenance.MAX_UTF8_BYTES)
            throw new TextFlowCapacity.Rejection(TextFlowCapacity.Failure.SOURCE_TOO_LONG,
                    TextFlowCapacity.message(TextFlowCapacity.Failure.SOURCE_TOO_LONG));
        String flowId = "flow-agent-" + provenance.applicationId;
        for (TextFlow existing : textFlows.values()) {
            if (existing.agentResult != null
                    && existing.agentResult.applicationId.equals(provenance.applicationId)
                    && existing.agentResult.sameMetadata(provenance))
                return new AgentResultAppendCandidate(toJsonDocument(noteId,title),flowId,true);
            if (flowId.equals(existing.id))
                throw new java.io.IOException("AGENT_RESULT_IDENTITY_COLLISION");
        }
        ensurePageGeometry();
        int originalPageCount=pageCount;
        boolean emptyFirstPaperPage=pageCount==1&&pdfPageCount==0&&strokes.isEmpty()
                &&images.isEmpty()&&textBoxes.isEmpty()&&textFlows.isEmpty();
        int anchorPage=placement.mode == AgentResultPlacement.Mode.APPEND
                ? (emptyFirstPaperPage?0:Math.max(pageCount,pdfPageCount)) : placement.pageIndex;
        if(anchorPage>=500)throw new TextFlowCapacity.Rejection(TextFlowCapacity.Failure.PAGE_LIMIT,
                localizedLayoutFailureMessage(TextFlowCapacity.Failure.PAGE_LIMIT));
        if (placement.mode == AgentResultPlacement.Mode.POINT && anchorPage >= pageCount)
            throw new IllegalArgumentException("选择页已不存在");
        float margin=dp(16);
        float requestedX = placement.mode == AgentResultPlacement.Mode.POINT
                ? (float) placement.xInPage : margin;
        float requestedY = placement.mode == AgentResultPlacement.Mode.POINT
                ? (float) placement.yInPage : margin;
        float width = placement.mode == AgentResultPlacement.Mode.POINT
                ? (float) placement.width : Math.max(dp(180), pageWidth-margin*2f);
        if (width < dp(180) || requestedX < margin || requestedY < margin
                || requestedX + width > pageWidth - margin || requestedY >= pageHeight - margin)
            throw new IllegalArgumentException("落点或文字宽度超出纸面安全边距");
        int resultProfile = newMarkdownProfileVersion(NoteTextBox.Format.MARKDOWN);
        TextFlow flow=new TextFlow(flowId,NoteTextBox.Format.MARKDOWN,result,16f,
                TextFlow.DEFAULT_LINE_HEIGHT,width,anchorPage,requestedX,requestedY,provenance,
                resultProfile);
        List<TextFragmentLayout> layouts;
        try {
            layouts=layoutFlow(flow);
        } finally {
            pageCount=originalPageCount;
        }
        TextFlowCapacity.Failure failure=TextFlowCapacity.checkLayout(flow.source,
                flow.lastLayoutPageCount,flow.lastLayoutComplete,flow.lastLayoutFailureReason);
        if(failure!=TextFlowCapacity.Failure.NONE)
            throw new TextFlowCapacity.Rejection(failure,localizedLayoutFailureMessage(failure));
        if(layouts.isEmpty()||flow.lastLayoutPageCount>500)
            throw new TextFlowCapacity.Rejection(TextFlowCapacity.Failure.PAGE_LIMIT,
                    localizedLayoutFailureMessage(TextFlowCapacity.Failure.PAGE_LIMIT));
        if (placement.mode == AgentResultPlacement.Mode.POINT) {
            if (layouts.get(0).pageIndex != placement.pageIndex
                    || Math.abs(layouts.get(0).x - requestedX) > 0.5f
                    || Math.abs((layouts.get(0).y - pageTop(placement.pageIndex)) - requestedY) > 0.5f)
                throw new IllegalArgumentException("所选位置无法容纳首段，请选择其他位置");
            checkAgentPlacementCollisions(layouts, flow.id);
        }
        JSONObject document=toJsonDocument(noteId,title);
        JSONArray flows=document.optJSONArray("textFlows");
        if(flows==null)flows=new JSONArray();
        flows.put(flow.toJson());
        document.put("textFlows",flows).put("schemaVersion",Math.max(noteSchemaVersion,
                        provenance == null ? 8 : 9))
                .put("pageCount",Math.max(originalPageCount,flow.lastLayoutPageCount));
        NoteStore.validateDocument(document);
        return new AgentResultAppendCandidate(document,flowId,false,placement,flow,layouts,
                layouts.get(0).pageIndex,layouts.get(layouts.size()-1).pageIndex);
    }

    private void checkAgentPlacementCollisions(List<TextFragmentLayout> layouts, String incomingFlowId)
            throws java.io.IOException {
        final float safety = dp(4f);
        for (TextFragmentLayout layout : layouts) {
            RectF candidate = new RectF(layout.x, layout.y, layout.x + layout.width,
                    layout.y + layout.height);
            for (NoteTextBox old : textBoxes) {
                if (incomingFlowId.equals(old.flowId) || old.pageIndex != layout.pageIndex) continue;
                RectF occupied = new RectF(old.x, old.y, old.x + old.width, old.y + old.height);
                if (AgentResultPlacement.intersects(candidate, occupied, safety))
                    throw new java.io.IOException("回答与第" + (layout.pageIndex + 1) + "页已有文字重叠");
            }
            for (InkStroke stroke : strokes) {
                if (stroke.points.isEmpty()) continue;
                float top = pageTop(layout.pageIndex), minX=Float.POSITIVE_INFINITY,
                        minY=Float.POSITIVE_INFINITY, maxX=Float.NEGATIVE_INFINITY,
                        maxY=Float.NEGATIVE_INFINITY;
                for (InkPoint point : stroke.points) {
                    float px=point.x, py=point.y;
                    if (py < top || py > top + pageHeight) continue;
                    minX=Math.min(minX,px); maxX=Math.max(maxX,px);
                    minY=Math.min(minY,py); maxY=Math.max(maxY,py);
                }
                if (minX != Float.POSITIVE_INFINITY) {
                    float half=Math.max(dp(1), stroke.baseWidth * 0.5f);
                    RectF occupied=new RectF(minX-half,minY-half,maxX+half,maxY+half);
                    if (AgentResultPlacement.intersects(candidate,occupied,safety))
                        throw new java.io.IOException("回答与第"+(layout.pageIndex+1)+"页手写内容重叠");
                }
            }
            for (NoteImage image : images) {
                if (image.page != layout.pageIndex) continue;
                RectF occupied=new RectF(image.x,pageTop(layout.pageIndex)+image.y,
                        image.x+image.width,pageTop(layout.pageIndex)+image.y+image.height);
                if (AgentResultPlacement.intersects(candidate,occupied,safety))
                    throw new java.io.IOException("回答与第"+(layout.pageIndex+1)+"页图片重叠");
            }
            if (layout.pageIndex < pdfPageCount) checkPdfPlacementRoi(candidate, layout.pageIndex, safety);
        }
    }

    private void checkPdfPlacementRoi(RectF candidate, int pageIndex, float safety)
            throws java.io.IOException {
        if (pdfBackground == null || !pdfBackground.hasPage(pageIndex)
                || pageWidth <= 0f || pageHeight <= 0f)
            throw new java.io.IOException("PDF页面资源不可用，无法安全检查落点");
        int scale=1;
        int width=Math.max(1, (int)Math.ceil(pageWidth*scale));
        int height=Math.max(1, (int)Math.ceil(pageHeight*scale));
        Bitmap bitmap=null;
        try {
            bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);
            canvas.drawColor(Color.WHITE);
            pdfBackground.draw(canvas,pageIndex,new RectF(0,0,pageWidth,pageHeight),true);
            RectF roi=new RectF(candidate);
            roi.inset(-safety,-safety);
            int left=Math.max(0,(int)Math.floor(roi.left)), top=Math.max(0,(int)Math.floor(roi.top));
            int right=Math.min(width,(int)Math.ceil(roi.right)), bottom=Math.min(height,(int)Math.ceil(roi.bottom));
            if (right<=left || bottom<=top) throw new java.io.IOException("PDF落点ROI无效");
            int[] row=new int[right-left];
            for(int y=top;y<bottom;y++) {
                bitmap.getPixels(row,0,row.length,left,y,row.length,1);
                for(int pixel:row) {
                    int r=Color.red(pixel),g=Color.green(pixel),b=Color.blue(pixel),a=Color.alpha(pixel);
                    if(a<250 || r<245 || g<245 || b<245)
                        throw new java.io.IOException("回答与第"+(pageIndex+1)+"页PDF内容重叠");
                }
            }
        } catch (RuntimeException | OutOfMemoryError error) {
            throw new java.io.IOException("无法渲染PDF页面以检查落点",error);
        } finally { if(bitmap!=null&&!bitmap.isRecycled())bitmap.recycle(); }
    }

    /** Applies a candidate only after its durable note write has been verified. */
    NoteTextBox commitAgentResultAppend(AgentResultAppendCandidate candidate) {
        if (typographyCasInFlight) return null;
        if(candidate==null||candidate.alreadyApplied)return null;
        JSONObject document=candidate.document;
        JSONArray flows=document.optJSONArray("textFlows");
        if(flows==null)return null;
        try {
            TextFlow persisted=null;
            for(int i=0;i<flows.length();i++){
                TextFlow parsed=TextFlow.fromJson(flows.getJSONObject(i));
                if(candidate.flowId.equals(parsed.id)){persisted=parsed;break;}
            }
            if(persisted==null||textFlows.containsKey(persisted.id))return null;
            boolean measured=candidate.previewLayoutStable && candidate.candidateFlow!=null
                    && !candidate.layouts.isEmpty();
            if(candidate.placement.mode==AgentResultPlacement.Mode.POINT && !measured)return null;
            TextFlow incoming=measured?candidate.candidateFlow.copy():persisted;
            if(!incoming.id.equals(persisted.id)||!incoming.source.equals(persisted.source)
                    ||incoming.format!=persisted.format
                    ||incoming.anchorPageIndex!=persisted.anchorPageIndex
                    ||Math.abs(incoming.anchorXInPage64-persisted.anchorXInPage64)>0.01d
                    ||Math.abs(incoming.anchorYInPage64-persisted.anchorYInPage64)>0.01d
                    ||Math.abs(incoming.width64-persisted.width64)>0.01d
                    ||Math.abs(incoming.fontSizeSp64-persisted.fontSizeSp64)>0.01d
                    ||Math.abs(incoming.lineHeight64-persisted.lineHeight64)>0.01d
                    ||(incoming.agentResult==null?persisted.agentResult!=null
                        :persisted.agentResult==null||!incoming.agentResult.sameMetadata(persisted.agentResult)))return null;
            int oldPageCount=pageCount;
            List<TextFragmentLayout> layouts;
            if(measured) {
                layouts=new ArrayList<>(candidate.layouts);
                incoming.lastLayoutPageCount=Math.max(pageCount,document.optInt("pageCount",candidate.lastPageIndex+1));
                incoming.lastLayoutComplete=true;
                if(candidate.placement.mode==AgentResultPlacement.Mode.POINT)
                    checkAgentPlacementCollisions(layouts,incoming.id);
            } else {
                layouts=layoutFlow(incoming);
                TextFlowCapacity.Failure failure=TextFlowCapacity.checkLayout(incoming.source,
                        incoming.lastLayoutPageCount,incoming.lastLayoutComplete,incoming.lastLayoutFailureReason);
                if(failure!=TextFlowCapacity.Failure.NONE){pageCount=oldPageCount;return null;}
            }
            pageCount=oldPageCount;
            pushUndoSnapshot();
            textFlows.put(incoming.id,incoming);
            NoteTextBox result=reflowFlow(incoming,layouts);
            pageCount=Math.max(pageCount,incoming.lastLayoutPageCount);
            dispatchTextBoxesChanged();dispatchSelectionState();
            notifyDocumentChanged();
            return result;
        } catch(Exception failure) { return null; }
    }

    TextEditResult commitNewTextBox(String id, NoteTextBox.Format format, String source) {
        NoteTextBox existing = findTextBox(id);
        return commitNewTextBox(id, format, source,
                existing == null ? 16f : existing.fontSizeSp,
                existing == null ? TextFlow.DEFAULT_LINE_HEIGHT : existing.lineHeight);
    }

    TextEditResult commitNewTextBox(String id, NoteTextBox.Format format, String source,
                                    float fontSizeSp, float lineHeight) {
        NoteTextBox textBox = findTextBox(id);
        if (textBox == null) {
            throw new IllegalArgumentException("text flow fragment no longer exists");
        }
        TextFlow flow = textFlows.get(textBox.flowId);
        if (flow == null) {
            throw new IllegalArgumentException("text flow no longer exists");
        }
        NoteTextBox.Format normalizedFormat = format == null
                ? NoteTextBox.Format.LATEX : format;
        String normalizedSource = source == null ? "" : source;
        TextFlow candidate = flow.copy();
        candidate.format = normalizedFormat;
        if (flow.format != normalizedFormat) candidate.setMarkdownProfileVersion(
                normalizedFormat == NoteTextBox.Format.MARKDOWN
                        ? newMarkdownProfileVersion(normalizedFormat) : 1);
        candidate.source = normalizedSource;
        candidate.setStyle(TextFlow.clampFontSize(fontSizeSp),
                TextFlow.clampLineHeight(lineHeight), candidate.width64);
        boolean contentChanged = flow.format != normalizedFormat
                || !flow.source.equals(normalizedSource)
                || Math.abs(flow.fontSizeSp - candidate.fontSizeSp) >= 0.01f
                || Math.abs(flow.lineHeight - candidate.lineHeight) >= 0.001f;
        if (contentChanged) {
            candidate.clearRenderHeightFailure();
            candidate.heightCorrection = 1f;
            candidate.heightCorrectionPasses = 0;
            candidate.clearMeasuredMermaidHeights();
        }
        boolean unchanged = flow.format == candidate.format
                && flow.source.equals(candidate.source)
                && Math.abs(flow.fontSizeSp - candidate.fontSizeSp) < 0.01f
                && Math.abs(flow.lineHeight - candidate.lineHeight) < 0.001f;
        if (unchanged) {
            TextEditResult result = validateCurrentTextFlow(flow);
            if (result.committed) placeholderUndoOwners.remove(flow.id);
            return result;
        }
        DocumentSnapshot ownedUndo = placeholderUndoOwners.get(flow.id);
        boolean reusePlaceholderUndo = ownedUndo != null && undoStack.peek() == ownedUndo;
        TextEditResult result = prepareAndCommitTextFlowEdit(flow, candidate,
                !reusePlaceholderUndo);
        if (!result.committed) return result;
        placeholderUndoOwners.remove(flow.id);
        List<NoteTextBox> committedFragments = findTextFlow(flow.id);
        NoteTextBox firstFragment = committedFragments.isEmpty()
                ? null : committedFragments.get(0);
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        dispatchViewportState(getContext().getString(R.string.canvas_flow_done));
        dispatchStats(0, getContext().getString(R.string.canvas_flow_inserted_format,
                normalizedFormat.displayName(), getContext().getString(firstFragment != null
                        && firstFragment.flowCount > 1 ? R.string.canvas_cross_page_flow
                        : R.string.canvas_text_object)));
        notifyDocumentChanged();
        return result;
    }

    void discardNewTextBox(String id) {
        NoteTextBox textBox = findTextBox(id);
        if (textBox == null) {
            return;
        }
        DocumentSnapshot ownedUndo = placeholderUndoOwners.remove(textBox.flowId);
        boolean canRemoveOwnedUndo = ownedUndo != null && undoStack.peek() == ownedUndo;
        if (!canRemoveOwnedUndo) {
            // A restored draft has no insertion snapshot. If intervening edits
            // pushed history, preserve every unrelated snapshot and make deleting
            // the restored placeholder itself a normal undoable action.
            pushUndoSnapshot();
        }
        textBoxes.removeAll(findTextFlow(textBox.flowId));
        textFlows.remove(textBox.flowId);
        if (canRemoveOwnedUndo) undoStack.pop();
        redoStack.clear();
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        dispatchStats(0, toolStatus(selectedTool));
        notifyDocumentChanged();
    }

    TextEditResult updatePaperFigure(NoteTextBox frozen, PaperFigure next) {
        NoteTextBox live = findTextBox(frozen.id);
        if (live == null || !live.source.equals(frozen.source) ||
                !live.displaySource().equals(frozen.displaySource())) return null;
        int ordinal = -1;
        int total = 0;
        String target = live.displaySource().trim();
        for (NoteTextBox fragment : findTextFlow(live.flowId)) {
            if (!fragment.displaySource().trim().equals(target)) continue;
            if (fragment.id.equals(live.id)) ordinal = total;
            total++;
        }
        String updated = PaperFigure.replaceFragment(live.source,target,ordinal,total,next);
        if (updated == null) return null;
        return updateTextBox(live.id, live.format, updated, live.fontSizeSp, live.lineHeight);
    }

    TextEditResult updateTextBox(String id, NoteTextBox.Format format, String source) {
        NoteTextBox existing = findTextBox(id);
        return updateTextBox(id, format, source,
                existing == null ? 16f : existing.fontSizeSp,
                existing == null ? TextFlow.DEFAULT_LINE_HEIGHT : existing.lineHeight);
    }

    TextEditResult updateTextBox(String id, NoteTextBox.Format format, String source,
                                 float fontSizeSp, float lineHeight) {
        NoteTextBox textBox = findTextBox(id);
        if (textBox == null) {
            throw new IllegalArgumentException("text flow fragment no longer exists");
        }
        TextFlow flow = textFlows.get(textBox.flowId);
        if (flow == null) {
            throw new IllegalArgumentException("text flow no longer exists");
        }
        String normalizedSource = source == null ? "" : source;
        NoteTextBox.Format normalizedFormat = format == null ? NoteTextBox.Format.LATEX : format;
        float normalizedFont = TextFlow.clampFontSize(fontSizeSp);
        float normalizedLeading = TextFlow.clampLineHeight(lineHeight);
        if (flow.format == normalizedFormat && flow.source.equals(normalizedSource) &&
                Math.abs(flow.fontSizeSp - normalizedFont) < 0.01f &&
                Math.abs(flow.lineHeight - normalizedLeading) < 0.001f) {
            return validateCurrentTextFlow(flow);
        }
        TextFlow candidate = flow.copy();
        candidate.format = normalizedFormat;
        if (flow.format != normalizedFormat) candidate.setMarkdownProfileVersion(
                normalizedFormat == NoteTextBox.Format.MARKDOWN
                        ? newMarkdownProfileVersion(normalizedFormat) : 1);
        candidate.source = normalizedSource;
        candidate.setStyle(normalizedFont, normalizedLeading, candidate.width64);
        candidate.clearRenderHeightFailure();
        // The correction was learned from the previous content, so keeping it would
        // over-reserve space for simpler text. Relearn from the new render.
        candidate.heightCorrection = 1f;
        candidate.heightCorrectionPasses = 0;
        candidate.clearMeasuredMermaidHeights();
        TextEditResult result = prepareAndCommitTextFlowEdit(flow, candidate,
                true);
        if (!result.committed) return result;
        List<NoteTextBox> committedFragments = findTextFlow(flow.id);
        NoteTextBox firstFragment = committedFragments.isEmpty()
                ? null : committedFragments.get(0);
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        dispatchViewportState(getContext().getString(R.string.canvas_flow_relayout));
        dispatchStats(0, getContext().getString(R.string.canvas_flow_updated,
                normalizedFormat.displayName(), getContext().getString(firstFragment != null
                        && firstFragment.flowCount > 1 ? R.string.canvas_cross_page_flow
                        : R.string.canvas_text_object)));
        notifyDocumentChanged();
        return result;
    }

    /**
     * Preflights a detached flow copy, then atomically installs the already-laid-out
     * candidate. Placeholder-owned edits deliberately do not add another undo item.
     */
    private TextEditResult prepareAndCommitTextFlowEdit(TextFlow current,
                                                         TextFlow candidate,
                                                         boolean pushUndo) {
        List<TextFragmentLayout> preparedLayouts;
        try {
            preparedLayouts = prepareTextFlowLayouts(candidate);
        } catch (TextFlowCapacity.Rejection rejected) {
            return TextEditResult.rejected(rejected.failure);
        }
        if (pushUndo) pushUndoSnapshot();
        textFlows.put(current.id, candidate);
        pageCount = Math.max(pageCount, candidate.lastLayoutPageCount);
        reflowFlow(candidate, preparedLayouts);
        return TextEditResult.committed();
    }

    private List<TextFragmentLayout> prepareTextFlowLayouts(TextFlow candidate) {
        TextFlowCapacity.Failure sourceFailure = TextFlowCapacity.checkSource(candidate.source);
        if (sourceFailure != TextFlowCapacity.Failure.NONE) {
            throw new TextFlowCapacity.Rejection(sourceFailure);
        }
        int pageCountBeforePreview = pageCount;
        try {
            List<TextFragmentLayout> preparedLayouts = layoutFlow(candidate);
            TextFlowCapacity.Failure layoutFailure = TextFlowCapacity.checkLayout(
                    candidate.source, candidate.lastLayoutPageCount,
                    candidate.lastLayoutComplete, candidate.lastLayoutFailureReason);
            if (layoutFailure != TextFlowCapacity.Failure.NONE) {
                throw new TextFlowCapacity.Rejection(layoutFailure);
            }
            return preparedLayouts;
        } finally {
            // layoutFlow uses the canvas page count as an existing-document floor.
            // Previewing must never extend the committed document on failure.
            pageCount = pageCountBeforePreview;
        }
    }

    private TextEditResult validateCurrentTextFlow(TextFlow flow) {
        TextFlowCapacity.Failure failure = TextFlowCapacity.checkSource(flow.source);
        if (failure == TextFlowCapacity.Failure.NONE) {
            failure = TextFlowCapacity.checkLayout(flow.source, flow.lastLayoutPageCount,
                    flow.lastLayoutComplete, flow.lastLayoutFailureReason);
        }
        return failure == TextFlowCapacity.Failure.NONE
                ? TextEditResult.committed() : TextEditResult.rejected(failure);
    }

    private void dispatchManualChangeRejected() {
        // Overlay gestures may have moved/resized a child optimistically. Rebind it
        // from the unchanged canonical flow before reporting the rejected edit.
        dispatchTextBoxesChanged();
        dispatchStats(0, getContext().getString(R.string.canvas_manual_change_rejected));
    }

    /**
     * Moves a whole flow by dragging any one of its fragments.
     *
     * <p>The gesture reports where the dragged fragment now sits. That is
     * translated into a shift of the flow's anchor, so dragging the third
     * fragment moves the entire run rather than detaching that page's slice.
     * Because the anchor is page relative, dragging across a page boundary is
     * expressed as a page index change and cannot land "between" pages.
     */
    TextEditResult moveTextBox(String id, float requestedX, float requestedY) {
        NoteTextBox fragment = findTextBox(id);
        if (fragment == null) {
            throw new IllegalArgumentException("text flow fragment no longer exists");
        }
        TextFlow flow = textFlows.get(fragment.flowId);
        if (flow == null) {
            throw new IllegalArgumentException("text flow no longer exists");
        }
        TextFlowAnchor target = anchorForDraggedFragment(flow, fragment,
                requestedX, requestedY);
        if (target.pageIndex == flow.anchorPageIndex &&
                Math.abs(target.xInPage - flow.anchorXInPage) < 0.5f &&
                Math.abs(target.yInPage - flow.anchorYInPage) < 0.5f) {
            TextEditResult unchanged = validateCurrentTextFlow(flow);
            if (unchanged.committed) dispatchTextBoxesChanged();
            else dispatchManualChangeRejected();
            return unchanged;
        }
        TextFlow candidate = flow.copy();
        candidate.anchorPageIndex = target.pageIndex;
        candidate.setAnchor(target.xInPage, target.yInPage);
        TextEditResult result = prepareAndCommitTextFlowEdit(flow, candidate, true);
        if (!result.committed) {
            dispatchManualChangeRejected();
            return result;
        }
        int fragmentCount = findTextFlow(flow.id).size();
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        dispatchViewportState(getContext().getString(R.string.canvas_flow_relayout));
        dispatchStats(0, fragmentCount > 1
                ? getContext().getString(R.string.canvas_flow_reflow_pages, fragmentCount)
                : getContext().getString(R.string.canvas_flow_moved_object));
        notifyDocumentChanged();
        return result;
    }

    /** A candidate flow anchor, in page-relative coordinates. */
    private static final class TextFlowAnchor {
        final int pageIndex;
        final float xInPage;
        final float yInPage;

        TextFlowAnchor(int pageIndex, float xInPage, float yInPage) {
            this.pageIndex = pageIndex;
            this.xInPage = xInPage;
            this.yInPage = yInPage;
        }
    }

    /**
     * Converts "this fragment was dropped here" into "the flow starts there".
     *
     * <p>The dragged fragment keeps its offset within the flow, so the fragment
     * under the finger is the one that ends up at the drop point.
     */
    private TextFlowAnchor anchorForDraggedFragment(TextFlow flow, NoteTextBox fragment,
                                                    float requestedX, float requestedY) {
        float margin = dp(16);
        int droppedPage = clampPageIndex(pageIndexForWorldY(
                requestedY + Math.min(fragment.height, pageHeight) / 2f));
        float yInDroppedPage = requestedY - pageTop(droppedPage);
        // Shift the anchor by however many pages the dragged fragment sits after
        // the flow start, so the flow head moves the same number of pages.
        int anchorPage = clampPageIndex(droppedPage - fragment.flowIndex);
        float yInPage = fragment.flowIndex == 0 ? yInDroppedPage : margin;
        return new TextFlowAnchor(
                anchorPage,
                clamp(requestedX, margin, Math.max(margin, pageWidth - flow.width - margin)),
                clamp(yInPage, margin, Math.max(margin, pageHeight - margin)));
    }

    private int clampPageIndex(int value) {
        return Math.max(0, Math.min(499, value));
    }

    /**
     * Shows where a flow would land if the in-progress drag were released.
     *
     * <p>Runs the layout on a copy, so the document is untouched until release.
     * Also arms the edge-hold timer that scrolls to the neighbouring page when the
     * dragged fragment is parked against the top or bottom of the viewport.
     */
    void previewTextBoxDrag(String id, float requestedX, float requestedY) {
        NoteTextBox fragment = findTextBox(id);
        if (fragment == null) {
            return;
        }
        TextFlow flow = textFlows.get(fragment.flowId);
        if (flow == null) {
            return;
        }
        TextFlowAnchor target = anchorForDraggedFragment(flow, fragment,
                requestedX, requestedY);
        int savedPageCount = pageCount;
        TextFlow candidate = flow.copy();
        candidate.anchorPageIndex = target.pageIndex;
        candidate.setAnchor(target.xInPage, target.yInPage);
        dragPreviewRects.clear();
        try {
            for (TextFragmentLayout layout : layoutFlow(candidate)) {
                dragPreviewRects.add(new RectF(layout.x, layout.y,
                        layout.x + layout.width, layout.y + layout.height));
            }
        } finally {
            // layoutFlow grows pageCount during pagination; preview must remain read-only.
            pageCount = savedPageCount;
        }
        dragPreviewFlowId = flow.id;
        dragPreviewPageLabel = target.pageIndex + 1;
        updateEdgeHoldScroll(requestedY);
        invalidate();
    }

    void endTextBoxDragPreview() {
        dragPreviewRects.clear();
        dragPreviewFlowId = null;
        cancelEdgeHoldScroll();
        invalidate();
    }

    /**
     * Scrolls to the adjacent page when a drag is held against a viewport edge,
     * so a flow can be moved to a page that is not currently visible.
     */
    private void updateEdgeHoldScroll(float worldY) {
        if (getHeight() <= 0) {
            return;
        }
        float screenY = worldY * viewportScale + viewportPanY;
        float threshold = dp(56);
        int direction = 0;
        if (screenY < threshold) {
            direction = -1;
        } else if (screenY > getHeight() - threshold) {
            direction = 1;
        }
        if (direction == 0) {
            cancelEdgeHoldScroll();
            return;
        }
        if (direction != edgeHoldDirection) {
            edgeHoldDirection = direction;
            edgeHoldStartedAt = System.currentTimeMillis();
            return;
        }
        if (System.currentTimeMillis() - edgeHoldStartedAt < EDGE_HOLD_MS) {
            return;
        }
        edgeHoldStartedAt = System.currentTimeMillis();
        int currentPage = clampPageIndex(pageIndexForWorldY(worldY));
        int nextPage = clampPageIndex(currentPage + edgeHoldDirection);
        if (nextPage == currentPage) {
            return;
        }
        if (nextPage >= pageCount) {
            return;
        }
        scrollViewportToPage(nextPage);
    }

    /** First page touching the viewport; used to virtualise fragment views. */
    int getFirstVisiblePageIndex() {
        if (pageHeight <= 0) {
            return 0;
        }
        return clampPageIndex(pageIndexForWorldY(screenToWorldY(0)));
    }

    /** Last page touching the viewport; used to virtualise fragment views. */
    int getLastVisiblePageIndex() {
        if (pageHeight <= 0) {
            return 0;
        }
        return clampPageIndex(pageIndexForWorldY(screenToWorldY(getHeight())));
    }

    private void cancelEdgeHoldScroll() {
        edgeHoldDirection = 0;
        edgeHoldStartedAt = 0L;
    }

    private void scrollViewportToPage(int pageIndex) {
        float oldPanX = viewportPanX;
        float oldPanY = viewportPanY;
        float oldViewportScale = viewportScale;
        viewportCenterDirty = true;
        viewportPanY = dp(18) - pageTop(clampPageIndex(pageIndex)) * viewportScale;
        navigationRawPanY = viewportPanY;
        clampViewport(false);
        if (Float.compare(oldPanX, viewportPanX) != 0 || Float.compare(oldPanY, viewportPanY) != 0 ||
                Float.compare(oldViewportScale, viewportScale) != 0) noteViewportMutation();
        dispatchViewportState(getContext().getString(R.string.canvas_scrolled_page, pageIndex + 1));
    }

    private void noteViewportMutation() {
        if (viewportRevision < Long.MAX_VALUE) viewportRevision++;
        viewportCenterDirty = true;
    }

    /** Moves a flow to an adjacent page, keeping its position within the page. */
    boolean moveTextFlowByPages(String flowId, int pageDelta) {
        TextFlow flow = textFlows.get(flowId);
        if (flow == null || pageDelta == 0) {
            return false;
        }
        int target = flow.anchorPageIndex + pageDelta;
        if (target < 0) {
            return false;
        }
        TextFlow candidate = flow.copy();
        candidate.anchorPageIndex = clampPageIndex(target);
        if (candidate.anchorPageIndex == flow.anchorPageIndex) {
            TextEditResult unchanged = validateCurrentTextFlow(flow);
            if (!unchanged.committed) dispatchManualChangeRejected();
            return false;
        }
        TextEditResult result = prepareAndCommitTextFlowEdit(flow, candidate, true);
        if (!result.committed) {
            dispatchManualChangeRejected();
            return false;
        }
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        dispatchViewportState(getContext().getString(R.string.canvas_flow_moved_page,
                candidate.anchorPageIndex + 1));
        dispatchStats(0, getContext().getString(R.string.canvas_moved_to_page,
                candidate.anchorPageIndex + 1));
        notifyDocumentChanged();
        return true;
    }

    /**
     * Sets the font size for a whole flow and re-paginates it.
     *
     * <p>Separate from {@link #updateTextBox} so restyling does not require an
     * editing session; this is also the shape a {@code set_text_flow_style} tool
     * call will use.
     */
    TextEditResult setTextFlowFontSize(String id, float fontSizeSp) {
        NoteTextBox fragment = findTextBox(id);
        if (fragment == null) {
            throw new IllegalArgumentException("text flow fragment no longer exists");
        }
        TextFlow flow = textFlows.get(fragment.flowId);
        if (flow == null) {
            throw new IllegalArgumentException("text flow no longer exists");
        }
        float normalized = TextFlow.clampFontSize(fontSizeSp);
        if (Math.abs(flow.fontSizeSp - normalized) < 0.01f) {
            TextEditResult unchanged = validateCurrentTextFlow(flow);
            if (!unchanged.committed) dispatchManualChangeRejected();
            return unchanged;
        }
        TextFlow candidate = flow.copy();
        candidate.setStyle(normalized, candidate.lineHeight64, candidate.width64);
        candidate.clearRenderHeightFailure();
        // Height scales with size, so the old correction no longer describes this
        // content; relearn it from the next render.
        candidate.heightCorrection = 1f;
        candidate.heightCorrectionPasses = 0;
        candidate.clearMeasuredMermaidHeights();
        TextEditResult result = prepareAndCommitTextFlowEdit(flow, candidate, true);
        if (!result.committed) {
            dispatchManualChangeRejected();
            return result;
        }
        int fragmentCount = findTextFlow(flow.id).size();
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        dispatchViewportState(getContext().getString(R.string.canvas_font_size, Math.round(normalized)));
        dispatchStats(0, fragmentCount > 1
                ? getContext().getString(R.string.canvas_font_reflow_pages, Math.round(normalized), fragmentCount)
                : getContext().getString(R.string.canvas_font_single, Math.round(normalized)));
        notifyDocumentChanged();
        return result;
    }

    /**
     * Fits the type to the box the user drew with the corner handle.
     *
     * <p>Font size is searched for rather than computed. Height is not a clean
     * quadratic function of size: line counts are integers, and headings, block gaps
     * and formulas each round differently. Measured across 10-32sp and three widths,
     * {@code size / sqrt(area per character)} varied by a factor of 1.4, so a closed
     * form would be wrong precisely in the mixed content that matters. A short
     * binary search over the estimator — pure and cheap — finds the largest size
     * that still fits.
     *
     * <p>The result lands in the same {@code fontSizeSp} that {@code A−/A+} and
     * {@code set_text_flow_style} write, so dragging and tapping are two inputs to
     * one value rather than competing sources of truth.
     */
    TextEditResult scaleTextFlowToArea(String id, float requestedWidth, float requestedHeight) {
        NoteTextBox fragment = findTextBox(id);
        if (fragment == null) {
            throw new IllegalArgumentException("text flow fragment no longer exists");
        }
        TextFlow flow = textFlows.get(fragment.flowId);
        if (flow == null) {
            throw new IllegalArgumentException("text flow no longer exists");
        }
        TextFlowCapacity.Failure sourceFailure = TextFlowCapacity.checkSource(flow.source);
        if (sourceFailure != TextFlowCapacity.Failure.NONE) {
            TextEditResult rejected = TextEditResult.rejected(sourceFailure);
            dispatchManualChangeRejected();
            return rejected;
        }
        ensurePageGeometry();
        float margin = dp(16);
        float width = clamp(requestedWidth, dp(180), Math.max(dp(180), pageWidth - dp(32)));
        float targetHeight = Math.max(dp(72), requestedHeight);

        float low = 10f;
        float high = 32f;
        float best = low;
        for (int pass = 0; pass < 8; pass++) {
            float candidate = (low + high) / 2f;
            if (measuredFlowHeight(flow, width, candidate) <= targetHeight) {
                best = candidate;
                low = candidate;
            } else {
                high = candidate;
            }
        }
        // Floor, not round: the search guarantees `best` fits, and rounding up can
        // land on the next whole size that does not, reintroducing the overflow the
        // search just avoided.
        float chosen = TextFlow.clampFontSize((float) Math.floor(best));
        // Line height rides along proportionally, so tightening the box tightens
        // leading too instead of leaving the old spacing around smaller type.
        float leadingRatio = chosen / Math.max(1f, flow.fontSizeSp);
        float chosenLeading = TextFlow.clampLineHeight(
                1f + (flow.lineHeight - 1f) * leadingRatio);
        if (Math.abs(chosen - flow.fontSizeSp) < 0.01f &&
                Math.abs(width - flow.width) < 0.5f) {
            TextEditResult unchanged = validateCurrentTextFlow(flow);
            if (unchanged.committed) dispatchTextBoxesChanged();
            else dispatchManualChangeRejected();
            return unchanged;
        }

        TextFlow candidate = flow.copy();
        candidate.setStyle(chosen, chosenLeading, width);
        candidate.setAnchor(Math.max(margin, Math.min(pageWidth - width - margin,
                candidate.anchorXInPage64)), candidate.anchorYInPage64);
        candidate.clearRenderHeightFailure();
        // Learned at the previous size, so it no longer describes this content.
        candidate.heightCorrection = 1f;
        candidate.heightCorrectionPasses = 0;
        candidate.clearMeasuredMermaidHeights();
        TextEditResult result = prepareAndCommitTextFlowEdit(flow, candidate, true);
        if (!result.committed) {
            dispatchManualChangeRejected();
            return result;
        }
        int fragmentCount = findTextFlow(flow.id).size();
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        dispatchViewportState(getContext().getString(R.string.canvas_font_box_size, Math.round(chosen)));
        dispatchStats(0, fragmentCount > 1
                ? getContext().getString(R.string.canvas_font_across_pages, Math.round(chosen), fragmentCount)
                : getContext().getString(R.string.canvas_font_single, Math.round(chosen)));
        notifyDocumentChanged();
        return result;
    }

    /** Total laid-out height of a flow at a candidate width and size, in world px. */
    private float measuredFlowHeight(TextFlow flow, float width, float fontSizeSp) {
        TextFlow probe = flow.copy();
        probe.setStyle(fontSizeSp, probe.lineHeight64, width);
        probe.heightCorrection = 1f;
        probe.clearMeasuredMermaidHeights();
        int savedPageCount = pageCount;
        float total = 0f;
        try {
            for (TextFragmentLayout layout : layoutFlow(probe)) {
                total += layout.height;
            }
        } finally {
            pageCount = savedPageCount;
        }
        return total;
    }

    TextEditResult resizeTextBox(String id, float requestedWidth, float requestedHeight) {
        NoteTextBox textBox = findTextBox(id);
        if (textBox == null) {
            throw new IllegalArgumentException("text flow fragment no longer exists");
        }
        TextFlow flow = textFlows.get(textBox.flowId);
        if (flow == null) {
            throw new IllegalArgumentException("text flow no longer exists");
        }
        float margin = dp(16);
        float width = clamp(requestedWidth, dp(180), Math.max(dp(180), pageWidth - dp(16)));
        if (Math.abs(flow.width - width) < 0.5f) {
            TextEditResult unchanged = validateCurrentTextFlow(flow);
            if (unchanged.committed) dispatchTextBoxesChanged();
            else dispatchManualChangeRejected();
            return unchanged;
        }
        TextFlow candidate = flow.copy();
        candidate.setWidth(width);
        candidate.setAnchor(Math.max(margin, Math.min(pageWidth - width - margin,
                candidate.anchorXInPage64)), candidate.anchorYInPage64);
        candidate.clearRenderHeightFailure();
        candidate.heightCorrection = 1f;
        candidate.heightCorrectionPasses = 0;
        candidate.clearMeasuredMermaidHeights();
        TextEditResult result = prepareAndCommitTextFlowEdit(flow, candidate, true);
        if (!result.committed) {
            dispatchManualChangeRejected();
            return result;
        }
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        dispatchViewportState(getContext().getString(R.string.canvas_width_relayout));
        dispatchStats(0, getContext().getString(R.string.canvas_width_relayout_hint));
        notifyDocumentChanged();
        return result;
    }

    void deleteTextBox(String id) {
        NoteTextBox textBox = findTextBox(id);
        if (textBox == null) {
            return;
        }
        pushUndoSnapshot();
        List<NoteTextBox> flow = findTextFlow(textBox.flowId);
        invalidateAiTextSelectionForFlow(textBox.flowId);
        textBoxes.removeAll(flow);
        textFlows.remove(textBox.flowId);
        placeholderUndoOwners.remove(textBox.flowId);
        if (textBox.flowId.equals(selectedTextBoxId)) {
            selectedTextBoxId = null;
        }
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        dispatchStats(0, flow.size() > 1 ? getContext().getString(R.string.canvas_flow_deleted_multi) : getContext().getString(R.string.canvas_flow_deleted));
        notifyDocumentChanged();
    }

    /**
     * Rebuilds every fragment of one flow from the flow's own state.
     *
     * <p>This is the only path that creates {@link NoteTextBox} instances for a
     * flow, so callers mutate the {@link TextFlow} and then reflow; they never
     * edit fragment geometry directly.
     */
    private NoteTextBox reflowFlow(TextFlow flow) {
        if (flow == null) {
            return null;
        }
        List<TextFragmentLayout> layouts = layoutFlow(flow);
        NoteTextBox first = reflowFlow(flow, layouts);
        if (!flow.lastLayoutComplete) {
            int message = isFlowPageLimitFailure(flow)
                    ? R.string.canvas_too_many_pages
                    : flow.lastLayoutFailureReason == TextFlow.LayoutFailureReason.UNSUPPORTED_TABLE
                    ? R.string.canvas_table_unsupported
                    : flow.lastLayoutFailureReason == TextFlow.LayoutFailureReason.TABLE_EXPANSION_LIMIT
                    ? R.string.canvas_table_expansion_limit
                    : R.string.canvas_layout_unplaceable;
            dispatchStats(0, getContext().getString(message));
        }
        return first;
    }

    private NoteTextBox reflowFlow(TextFlow flow, List<TextFragmentLayout> layouts) {
        if (flow == null) {
            return null;
        }
        invalidateAiTextSelectionForFlow(flow.id);
        List<NoteTextBox> existing = findTextFlow(flow.id);
        flow.beginRenderLayout();
        int insertionIndex = textBoxes.size();
        for (NoteTextBox fragment : existing) {
            int at = textBoxes.indexOf(fragment);
            if (at >= 0) {
                insertionIndex = Math.min(insertionIndex, at);
            }
        }

        int count = Math.max(1, layouts.size());
        flow.setRenderLayoutFragmentCount(count);
        textBoxes.removeAll(existing);
        List<NoteTextBox> replacements = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            TextFragmentLayout layout = layouts.get(index);
            String fragmentId = index < existing.size() ? existing.get(index).id
                    : "text-flow-" + UUID.randomUUID().toString().replace("-", "");
            replacements.add(new NoteTextBox(fragmentId, flow.id, index, count,
                    flow.format, flow.source, layout.source, flow.fontSizeSp,
                    flow.lineHeight, layout.pageIndex, layout.x, layout.y,
                    layout.width, layout.height, flow.effectiveMarkdownProfileVersion()));
            replacements.get(replacements.size() - 1).renderLayoutEpoch = flow.renderLayoutEpoch;
        }
        textBoxes.addAll(Math.max(0, Math.min(insertionIndex, textBoxes.size())),
                replacements);
        return replacements.get(0).copy();
    }

    private void invalidateAiTextSelectionForFlow(String flowId) {
        boolean removed = false;
        for (String id : new ArrayList<>(aiSelectedTextFragmentIds)) {
            NoteTextBox selected = findTextBox(id);
            if (selected == null || selected.flowId.equals(flowId)) {
                aiSelectedTextFragmentIds.remove(id);
                removed = true;
            }
        }
        if (removed) {
            if (flowId.equals(selectedTextBoxId)) selectedTextBoxId = null;
            bumpAiSelectionRevision();
            dispatchSelectionState();
        }
    }

    /**
     * Pure layout: given a flow and the current page geometry, returns where each
     * fragment lands. Adds pages when content overflows the document, but has no
     * other side effects — callers can run it on a candidate anchor to preview a
     * drag without committing anything.
     */
    private List<TextFragmentLayout> layoutFlow(TextFlow flow) {
        flow.lastLayoutComplete = true;
        flow.lastLayoutFailureReason = TextFlow.LayoutFailureReason.NONE;
        float margin = dp(16);
        float width = clamp(flow.width, dp(180), Math.max(dp(180), pageWidth - margin * 2f));
        int markdownProfileVersion = flow.effectiveMarkdownProfileVersion();
        List<String> rawBlocks = splitTextFlowBlocks(flow.format, flow.source.trim(), markdownProfileVersion);
        List<String> sourceBlocks = rawBlocks.isEmpty()
                ? Collections.singletonList("") : rawBlocks;
        List<PaginationBlock> blocks = expandOversizedTextBlocks(flow.format, sourceBlocks, width,
                flow.fontSizeSp, flow.lineHeight,
                (pageHeight - margin * 2f) / Math.max(1f, flow.heightCorrection),
                markdownProfileVersion);
        List<TextFragmentLayout> layouts = new ArrayList<>();

        int pageIndex = Math.max(0, flow.anchorPageIndex);
        float x = clamp(flow.anchorXInPage, margin,
                Math.max(margin, pageWidth - width - margin));
        // Anchor Y is page relative, so a flow keeps its position on the page it
        // was placed on instead of drifting when pages are added above it.
        float yInPage = clamp(flow.anchorYInPage, margin,
                Math.max(margin, pageHeight - margin));
        float y = pageTop(pageIndex) + yInPage;
        // Starting a flow in the last sliver of a page produced an empty-looking
        // first fragment, so push it to the next page — but only if that will not
        // strand the anchor, which is what previously fought the move clamp.
        float remaining = pageHeight - margin - yInPage;
        if (remaining < dp(96) && pageIndex < 499) {
            pageIndex += 1;
            y = pageTop(pageIndex) + margin;
        }

        int blockIndex = 0;
        pages: while (blockIndex < blocks.size() && pageIndex < 500) {
            float pageBottom = pageTop(pageIndex) + pageHeight - margin;
            float capacity = Math.max(dp(72), pageBottom - y);
            boolean finalAllowedPage = pageIndex == 499;
            boolean continueOnSamePage = false;
            StringBuilder fragment = new StringBuilder();
            // Each fragment renders in its own WebView, so it pays the
            // .content padding (10px top + 10px bottom) exactly once.
            float usedHeight = dp(20);
            BlockKind previousKind = null;
            while (blockIndex < blocks.size()) {
                PaginationBlock paginationBlock = blocks.get(blockIndex);
                String block = paginationBlock.source;
                boolean mermaid = flow.format == NoteTextBox.Format.MARKDOWN
                        && block.trim().matches("(?is)^```mermaid\\s.*");
                float blockHeight = estimatePaginationBlockHeight(flow.format,
                        paginationBlock, width, flow.fontSizeSp, flow.lineHeight,
                        previousKind, markdownProfileVersion)
                        * flow.heightCorrection;
                float measuredMermaid = mermaid ? flow.measuredMermaidHeight(block) : 0f;
                if (measuredMermaid > 0f) {
                    // The measured value excludes the 20dp .content padding that
                    // usedHeight already carries, so it can replace the estimate.
                    blockHeight = measuredMermaid;
                }
                // Mermaid needs its own WebView measurement fragment, but a
                // fragment boundary is not necessarily a physical page break.
                boolean isolatedFigure = flow.format == NoteTextBox.Format.MARKDOWN
                        && PaperFigure.parseBlock(block) != null;
                if ((mermaid || isolatedFigure) && fragment.length() > 0 && !finalAllowedPage) {
                    continueOnSamePage = canPlaceIsolatedFragmentOnSamePage(usedHeight,
                            blockHeight, capacity, dp(20), dp(72));
                    break;
                }
                // A heading is part of the section it introduces. If the first
                // paragraph/formula cannot follow it, move both to the next page.
                if (blockKindOf(flow.format, paginationBlock.classificationSource,
                        markdownProfileVersion) == BlockKind.HEADING
                        && blockIndex + 1 < blocks.size()) {
                    PaginationBlock followingBlock = blocks.get(blockIndex + 1);
                    float followingHeight = estimatePaginationBlockHeight(flow.format,
                            followingBlock, width, flow.fontSizeSp, flow.lineHeight,
                            BlockKind.HEADING, markdownProfileVersion) * flow.heightCorrection;
                    if (isMermaidBlock(flow.format, followingBlock.source)) {
                        float measuredFollowing = flow.measuredMermaidHeight(
                                followingBlock.source);
                        if (measuredFollowing > 0f) {
                            followingHeight = measuredFollowing;
                        }
                        followingHeight = isolatedFragmentHeight(followingHeight,
                                dp(20), dp(72));
                        // The heading and diagram use separate WebViews. Include
                        // the minimum height of the heading fragment in the keep
                        // decision, otherwise a short heading can appear to fit
                        // here and then be stranded when the 72dp minimum applies.
                        blockHeight = Math.max(blockHeight, dp(72) - usedHeight);
                    }
                    boolean beginsAtPageTop = y <= pageTop(pageIndex) + margin + 1f;
                    if (shouldKeepHeadingWithNext(finalAllowedPage,
                            fragment.length() > 0, beginsAtPageTop, usedHeight,
                            blockHeight, followingHeight, capacity)) {
                        if (fragment.length() > 0) {
                            break;
                        }
                        pageIndex += 1;
                        y = pageTop(pageIndex) + margin;
                        continue pages;
                    }
                }
                if (fragment.length() == 0 && usedHeight + blockHeight > capacity) {
                    if (!finalAllowedPage && y > pageTop(pageIndex) + margin + 1f) {
                        // Blocks are expanded against a full printable page. When a
                        // same-page fragment boundary leaves a smaller tail, move an
                        // otherwise indivisible first block instead of clipping it.
                        pageIndex += 1;
                        y = pageTop(pageIndex) + margin;
                        continue pages;
                    }
                    // The full block does not fit even on a fresh printable page.
                    // Stop; callers that commit a flow must reject this incomplete
                    // layout rather than accepting a clipped fragment.
                    flow.lastLayoutFailureReason = classifyNoFitBlockFailure(
                            finalAllowedPage, y, pageTop(pageIndex), margin,
                            usedHeight, blockHeight,
                            Math.max(dp(72), pageHeight - margin * 2f),
                            paginationBlock.failureReason);
                    break pages;
                }
                if (!finalAllowedPage && fragment.length() > 0 &&
                        blockIndex + 1 < blocks.size()) {
                    PaginationBlock nextBlock = blocks.get(blockIndex + 1);
                    boolean nextEndsSourceBlock = blockIndex + 2 >= blocks.size() ||
                            blocks.get(blockIndex + 2).sourceBlock != paginationBlock.sourceBlock;
                    if (paginationBlock.sourceBlock == nextBlock.sourceBlock &&
                            nextEndsSourceBlock) {
                        float nextHeight = estimatePaginationBlockHeight(flow.format,
                                nextBlock, width, flow.fontSizeSp, flow.lineHeight,
                                blockKindOf(flow.format, paginationBlock.classificationSource,
                                        markdownProfileVersion), markdownProfileVersion)
                                * flow.heightCorrection;
                        if (shouldMovePenultimateForWidow(true, usedHeight, blockHeight,
                                nextHeight, capacity)) {
                            // Move the final two readable units together instead
                            // of leaving one line alone on the following paper.
                            // This is skipped on an empty page so layout progresses
                            // even when the pair itself cannot fit one sheet.
                            break;
                        }
                    }
                }
                if (fragment.length() > 0 && usedHeight + blockHeight > capacity) {
                    break;
                }
                if (fragment.length() > 0) {
                    // Pieces cut from one oversized source block keep its original
                    // single-newline separation. Independent authored blocks retain
                    // their blank-line separation.
                    fragment.append(paginationBlock.softContinuation ? "\n" : "\n\n");
                }
                fragment.append(block);
                usedHeight += blockHeight;
                previousKind = blockKindOf(flow.format, paginationBlock.classificationSource,
                        markdownProfileVersion);
                blockIndex += 1;
                if ((mermaid || isolatedFigure) && blockIndex < blocks.size() && !finalAllowedPage) {
                    // End immediately after the diagram so its ready measurement
                    // cannot include following prose. Continue below on the same
                    // paper when there is room for another minimum fragment.
                    continueOnSamePage = true;
                    break;
                }
                if (usedHeight >= capacity) {
                    break;
                }
            }
            float height = Math.min(capacity, Math.max(dp(72), usedHeight));
            layouts.add(new TextFragmentLayout(fragment.toString(), pageIndex,
                    x, y, width, height));
            pageCount = Math.max(pageCount, pageIndex + 1);
            if (blockIndex >= blocks.size()) {
                break;
            }
            FragmentContinuation continuation = nextFragmentPlacement(pageIndex, y,
                    height, pageBottom, pageTop(Math.min(499, pageIndex + 1)) + margin,
                    dp(72), continueOnSamePage);
            if (continuation.pageIndex == pageIndex) {
                y = continuation.y;
                continue;
            }
            pageIndex = continuation.pageIndex;
            if (pageIndex >= 500) {
                flow.lastLayoutFailureReason = TextFlow.LayoutFailureReason.PAGE_LIMIT;
                break;
            }
            pageCount = Math.max(pageCount, pageIndex + 1);
            y = pageTop(pageIndex) + margin;
        }
        flow.lastLayoutComplete = blockIndex >= blocks.size();
        flow.lastLayoutPageCount = Math.max(1, pageCount);
        if (!flow.lastLayoutComplete && flow.lastLayoutFailureReason ==
                TextFlow.LayoutFailureReason.NONE) {
            flow.lastLayoutFailureReason = pageIndex >= 500
                    ? TextFlow.LayoutFailureReason.PAGE_LIMIT
                    : TextFlow.LayoutFailureReason.UNPLACEABLE_BLOCK;
        }
        if (layouts.isEmpty()) {
            layouts.add(new TextFragmentLayout("", pageIndex, x, y, width, dp(72)));
        }
        return layouts;
    }

    /** Placement after an isolated renderer fragment; pure for pagination tests. */
    static FragmentContinuation nextFragmentPlacement(int pageIndex, float currentY,
                                                       float currentHeight, float pageBottom,
                                                       float nextPageY, float minimumHeight,
                                                       boolean samePageRequested) {
        float nextY = currentY + currentHeight;
        if (samePageRequested && pageBottom - nextY >= minimumHeight) {
            return new FragmentContinuation(pageIndex, nextY);
        }
        return new FragmentContinuation(pageIndex + 1, nextPageY);
    }

    /** Prevents a final readable unit from becoming the sole item on a new page. */
    static boolean shouldMovePenultimateForWidow(boolean fragmentHasContent,
                                                  float usedHeight,
                                                  float penultimateHeight,
                                                  float finalHeight,
                                                  float capacity) {
        return fragmentHasContent && usedHeight + penultimateHeight <= capacity &&
                usedHeight + penultimateHeight + finalHeight > capacity;
    }

    /** Full height of a standalone renderer fragment around one block. */
    static float isolatedFragmentHeight(float blockHeight, float contentPadding,
                                        float minimumHeight) {
        return Math.max(minimumHeight, contentPadding + blockHeight);
    }

    /** Whether the current fragment and a following isolated block share a page. */
    static boolean canPlaceIsolatedFragmentOnSamePage(float currentUsedHeight,
                                                      float nextBlockHeight,
                                                      float capacity,
                                                      float contentPadding,
                                                      float minimumHeight) {
        float current = Math.max(minimumHeight, currentUsedHeight);
        float next = isolatedFragmentHeight(nextBlockHeight, contentPadding, minimumHeight);
        return current + next <= capacity;
    }

    static final class FragmentContinuation {
        final int pageIndex;
        final float y;

        FragmentContinuation(int pageIndex, float y) {
            this.pageIndex = pageIndex;
            this.y = y;
        }
    }

    private static boolean isMermaidBlock(NoteTextBox.Format format, String source) {
        return format == NoteTextBox.Format.MARKDOWN && source != null
                && source.trim().matches("(?is)^```mermaid\\s.*");
    }

    static List<String> splitTextFlowBlocks(NoteTextBox.Format format, String source) {
        return splitTextFlowBlocks(format, source, 1);
    }

    static List<String> splitTextFlowBlocks(NoteTextBox.Format format, String source,
                                            int markdownProfileVersion) {
        List<String> blocks = new ArrayList<>();
        String normalized = source == null ? ""
                : source.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (normalized.isEmpty()) {
            blocks.add(normalized);
            return blocks;
        }
        if (format == NoteTextBox.Format.LATEX) {
            for (String block : normalized.split("\\n\\s*\\n")) {
                if (!block.trim().isEmpty()) {
                    blocks.add(block.trim());
                }
            }
            if (blocks.isEmpty()) {
                blocks.add(normalized);
            }
            return blocks;
        }
        StringBuilder current = new StringBuilder();
        boolean fencedCode = false;
        String mathClose = null;
        int tableColumns = 0;
        String[] lines = normalized.split("\n", -1);
        for (int lineIndex = 0; lineIndex < lines.length; lineIndex++) {
            String line = lines[lineIndex];
            String trimmed = line.trim();
            if (fencedCode) {
                appendBlockLine(current, line);
                if (trimmed.startsWith("```")) {
                    fencedCode = false;
                    flushTextFlowBlock(blocks, current);
                }
                continue;
            }
            if (mathClose != null) {
                appendBlockLine(current, line);
                if (trimmed.contains(mathClose)) {
                    mathClose = null;
                    flushTextFlowBlock(blocks, current);
                }
                continue;
            }
            if (trimmed.startsWith("```")) {
                tableColumns = 0;
                flushTextFlowBlock(blocks, current);
                appendBlockLine(current, line);
                fencedCode = true;
                continue;
            }
            if ((trimmed.startsWith("\\[") && !trimmed.contains("\\]")) ||
                    (trimmed.startsWith("$$") && trimmed.indexOf("$$", 2) < 0)) {
                tableColumns = 0;
                flushTextFlowBlock(blocks, current);
                appendBlockLine(current, line);
                mathClose = trimmed.startsWith("\\[") ? "\\]" : "$$";
                continue;
            }
            if (tableColumns > 0) {
                if (trimmed.isEmpty()) {
                    flushTextFlowBlock(blocks, current);
                    tableColumns = 0;
                    continue;
                }
                if (MarkdownTablePagination.isTableRow(line, tableColumns)) {
                    appendBlockLine(current, line);
                    continue;
                }
                // A non-row ends the table; process the same line again as
                // prose/heading/list so following authored text is retained.
                flushTextFlowBlock(blocks, current);
                tableColumns = 0;
            }
            if (format == NoteTextBox.Format.MARKDOWN && lineIndex + 1 < lines.length &&
                    MarkdownTablePagination.isTableStart(line, lines[lineIndex + 1])) {
                flushTextFlowBlock(blocks, current);
                appendBlockLine(current, line);
                appendBlockLine(current, lines[++lineIndex]);
                tableColumns = MarkdownTablePagination.columnCount(line);
                continue;
            }
            if (trimmed.isEmpty()) {
                flushTextFlowBlock(blocks, current);
                continue;
            }
            boolean independentLine = trimmed.startsWith("#") || trimmed.startsWith(">") ||
                    trimmed.matches("[-*+]\\s+.*") || trimmed.matches("\\d+[.)]\\s+.*") ||
                    markdownProfileVersion == 2 && CompiledTextWebView.isThematicBreak(line);
            if (independentLine) {
                flushTextFlowBlock(blocks, current);
                blocks.add(line);
            } else {
                appendBlockLine(current, line);
            }
        }
        flushTextFlowBlock(blocks, current);
        if (blocks.isEmpty()) {
            blocks.add(normalized);
        }
        return blocks;
    }

    /** Height needed when deciding whether an automatic answer fits a free band. */
    private float estimateUnfragmentedFlowHeight(NoteTextBox.Format format, String source,
                                                  float width, float fontSizeSp,
                                                  float lineHeight) {
        return estimateUnfragmentedFlowHeight(format, source, width, fontSizeSp, lineHeight, 1);
    }

    private float estimateUnfragmentedFlowHeight(NoteTextBox.Format format, String source,
                                                  float width, float fontSizeSp,
                                                  float lineHeight, int markdownProfileVersion) {
        List<PaginationBlock> blocks = expandOversizedTextBlocks(format,
                splitTextFlowBlocks(format, source, markdownProfileVersion), width, fontSizeSp,
                lineHeight, pageHeight - dp(32), markdownProfileVersion);
        float height = dp(20);
        BlockKind previous = null;
        for (PaginationBlock block : blocks) {
            height += estimatePaginationBlockHeight(format, block, width, fontSizeSp,
                    lineHeight, previous, markdownProfileVersion);
            previous = blockKindOf(format, block.classificationSource, markdownProfileVersion);
        }
        return Math.max(dp(72), height);
    }

    private static void appendBlockLine(StringBuilder block, String line) {
        if (block.length() > 0) {
            block.append('\n');
        }
        block.append(line);
    }

    private static void flushTextFlowBlock(List<String> blocks, StringBuilder block) {
        if (block.length() == 0) {
            return;
        }
        blocks.add(block.toString());
        block.setLength(0);
    }

    /** Pure policy seam used by pagination tests. */
    static boolean shouldKeepHeadingWithNext(boolean finalAllowedPage,
                                             boolean fragmentHasContent,
                                             boolean beginsAtPageTop,
                                             float usedHeight,
                                             float headingHeight,
                                             float followingHeight,
                                             float capacity) {
        if (finalAllowedPage || usedHeight + headingHeight + followingHeight <= capacity) {
            return false;
        }
        // At a fresh page top an oversized pair must make progress; otherwise a
        // heading at the tail of a page moves together with its first content.
        return fragmentHasContent || !beginsAtPageTop;
    }

    /**
     * Block kinds recognised by the paginator. Each maps to the CSS box that
     * {@link CompiledTextWebView} actually emits, so estimated and rendered
     * heights stay in agreement.
     */
    private enum BlockKind {
        PARAGRAPH, LIST_ITEM, HEADING, QUOTE, CODE, MATH, THEMATIC_BREAK
    }

    private static BlockKind blockKindOf(NoteTextBox.Format format, String source) {
        return blockKindOf(format, source, 1);
    }

    private static BlockKind blockKindOf(NoteTextBox.Format format, String source,
                                         int markdownProfileVersion) {
        String trimmed = source == null ? "" : source.trim();
        if (format == NoteTextBox.Format.LATEX) {
            return BlockKind.MATH;
        }
        if (trimmed.startsWith("```")) {
            return BlockKind.CODE;
        }
        if (trimmed.startsWith("\\[") || trimmed.startsWith("$$")) {
            return BlockKind.MATH;
        }
        if (trimmed.matches("#{1,6}\\s+.*")) {
            return BlockKind.HEADING;
        }
        if (trimmed.startsWith(">")) {
            return BlockKind.QUOTE;
        }
        if (trimmed.matches("[-*+]\\s+.*") || trimmed.matches("\\d+[.)]\\s+.*")) {
            return BlockKind.LIST_ITEM;
        }
        if (markdownProfileVersion == 2 && CompiledTextWebView.isThematicBreak(trimmed)) {
            return BlockKind.THEMATIC_BREAK;
        }
        return BlockKind.PARAGRAPH;
    }

    /**
     * Estimated height of one rendered block, in device pixels.
     *
     * <p>The numbers below mirror the stylesheet in {@link CompiledTextWebView}:
     * paragraphs use the flow line height, headings {@code 1.2} with explicit
     * font scale, {@code blockquote} adds 5px padding top and bottom, {@code pre}
     * adds 9px, and KaTeX display math contributes its own {@code margin:1em 0}
     * on top of {@code .math-display}. Heights were calibrated against real DOM
     * measurements of the bundled KaTeX assets across 10-32sp; a small safety
     * factor is applied because under-reserving clips content while
     * over-reserving only wastes a little space.
     *
     * @param previous kind of the preceding block, or {@code null} for the first
     *                 block in a fragment, used to collapse adjacent margins the
     *                 way CSS does.
     */
    private float estimateTextBlockHeight(NoteTextBox.Format format, String source,
                                          float width, float fontSizeSp,
                                          float flowLineHeight, BlockKind previous) {
        return estimateTextBlockHeight(format, source, width, fontSizeSp, flowLineHeight, previous, 1);
    }

    private float estimateTextBlockHeight(NoteTextBox.Format format, String source,
                                          float width, float fontSizeSp,
                                          float flowLineHeight, BlockKind previous,
                                          int markdownProfileVersion) {
        String normalized = source == null ? "" : source;
        String trimmed = normalized.trim();
        BlockKind kind = blockKindOf(format, normalized, markdownProfileVersion);
        // Mirrors CompiledTextWebView.buildHtml: block gaps scale with leading.
        float blockGap = Math.max(2f, Math.round(fontSizeSp * (flowLineHeight - 1f) * 0.55f));

        if (format == NoteTextBox.Format.MARKDOWN && trimmed.matches("(?is)^```mermaid\\s.*")) {
            return estimateMermaidHeight(trimmed, width, blockGap);
        }

        if (format == NoteTextBox.Format.MARKDOWN && trimmed.startsWith("```padnote-figure")) {
            PaperFigure figure = PaperFigure.parseBlock(trimmed);
            if (figure != null) return PaperFigureView.heightForWidth(figure, width);
        }

        if (kind == BlockKind.THEMATIC_BREAK) {
            // Mirrors the v2 <hr>: a one-pixel rule with explicit vertical margins.
            return collapsedTopMargin(kind, previous, blockGap) + dp(1f);
        }

        if (kind == BlockKind.MATH) {
            String tex = stripMathDelimiters(trimmed);
            float usable = Math.max(dp(48), width - dp(32));
            float renderedWidth = dp(MarkdownV2Parser.mathWidthProxy(tex).length()
                    * fontSizeSp * 0.58f);
            int wrappedLines = Math.max(1, (int) Math.ceil(renderedWidth / usable));
            float em = Math.max(displayMathEm(tex), wrappedLines * 1.35f);
            return dp(em * fontSizeSp + 2f * fontSizeSp + (blockGap + 2f) * 2f);
        }

        float fontSize = fontSizeSp;
        float lineHeightRatio = flowLineHeight;
        float extra = 0f;
        float indent = 0f;
        String body = trimmed;

        switch (kind) {
            case HEADING:
                int level = 1;
                while (level < trimmed.length() && trimmed.charAt(level) == '#' && level < 6) {
                    level += 1;
                }
                fontSize = fontSizeSp * headingScale(level);
                // Headings keep their own tight leading regardless of body leading.
                lineHeightRatio = 1.2f;
                body = trimmed.replaceFirst("^#{1,6}\\s+", "");
                break;
            case LIST_ITEM:
                indent = dp(Math.round(fontSizeSp * 1.5f));
                body = trimmed.replaceFirst("^([-*+]|\\d+[.)])\\s+", "");
                break;
            case QUOTE:
                extra = dp(blockGap * 2f);
                body = trimmed.replaceFirst("^>\\s*", "");
                break;
            case CODE:
                extra = dp(16);
                fontSize = fontSizeSp * 1.2f;
                lineHeightRatio = Math.min(flowLineHeight, 1.35f);
                body = normalized.replaceAll("(?m)^```.*$", "");
                break;
            default:
                body = normalized;
                break;
        }

        int visualLines = countVisualLines(body, width - dp(24) - indent, fontSize);
        float height = (visualLines * fontSize * lineHeightRatio) * BLOCK_HEIGHT_SAFETY;
        height = dp(height) + extra * BLOCK_HEIGHT_SAFETY;
        if (kind == BlockKind.LIST_ITEM) {
            height += dp(4);
        }
        return collapsedTopMargin(kind, previous, blockGap) + height;
    }

    private float estimateVisibleMarkdownFragmentHeight(String visibleSource,
                                                         String classificationSource,
                                                         float width, float fontSizeSp,
                                                         float flowLineHeight, BlockKind previous,
                                                         int markdownProfileVersion) {
        BlockKind kind = blockKindOf(NoteTextBox.Format.MARKDOWN,
                classificationSource, markdownProfileVersion);
        if (kind == BlockKind.THEMATIC_BREAK || kind == BlockKind.MATH
                || (kind == BlockKind.CODE && classificationSource.trim().startsWith("```"))) {
            return estimateTextBlockHeight(NoteTextBox.Format.MARKDOWN, classificationSource,
                    width, fontSizeSp, flowLineHeight, previous, markdownProfileVersion);
        }
        float blockGap = Math.max(2f,
                Math.round(fontSizeSp * (flowLineHeight - 1f) * 0.55f));
        float fontSize = fontSizeSp;
        float lineHeightRatio = flowLineHeight;
        float extra = 0f;
        float indent = 0f;
        String classification = classificationSource == null ? "" : classificationSource.trim();
        String body = visibleSource == null ? "" : visibleSource;
        switch (kind) {
            case HEADING:
                int level = 1;
                while (level < classification.length() && classification.charAt(level) == '#'
                        && level < 6) level++;
                fontSize = fontSizeSp * headingScale(level);
                lineHeightRatio = 1.2f;
                body = body.replaceFirst("^#{1,6}\\s+", "");
                break;
            case LIST_ITEM:
                indent = dp(Math.round(fontSizeSp * 1.5f));
                body = body.replaceFirst("^([-*+]|\\d+[.)])\\s+", "");
                break;
            case QUOTE:
                extra = dp(blockGap * 2f);
                body = body.replaceFirst("^>\\s*", "");
                break;
            case CODE:
                extra = dp(16);
                fontSize = fontSizeSp * 1.2f;
                lineHeightRatio = Math.min(flowLineHeight, 1.35f);
                break;
            default:
                break;
        }
        int visualLines = countVisualLines(body,
                width - dp(24) - indent, fontSize, false);
        float height = visualLines * fontSize * lineHeightRatio * BLOCK_HEIGHT_SAFETY;
        height = dp(height) + extra * BLOCK_HEIGHT_SAFETY;
        if (kind == BlockKind.LIST_ITEM) height += dp(4);
        return collapsedTopMargin(kind, previous, blockGap) + height;
    }

    /** Bootstrap reservation; the ready SVG measurement supplies the exact value. */
    private float estimateMermaidHeight(String source, float width, float blockGap) {
        int structuralLines = 0;
        for (String line : (source == null ? "" : source).split("\\n", -1)) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("```")
                    && !trimmed.matches("(?i)^(flowchart|graph)\\s+(tb|td|bt|lr|rl)\\s*$")) {
                structuralLines += 1;
            }
        }
        float usableWidth = Math.max(dp(120), width - dp(24));
        float paperCapacity = Math.max(dp(72), pageHeight - dp(32));
        // Source rows are a better lower bound for tall flowcharts, sequences,
        // state diagrams and mindmaps than counting one particular arrow syntax.
        float structuralHeight = dp(32 + Math.max(2, structuralLines) * 54f);
        return Math.min(paperCapacity, Math.max(usableWidth * 0.48f,
                structuralHeight) + dp(blockGap * 2f + 16f));
    }

    private static float headingScale(int level) {
        switch (level) {
            case 1: return 1.55f;
            case 2: return 1.32f;
            case 3: return 1.16f;
            case 5:
            case 6: return 0.92f;
            default: return 1.0f;
        }
    }

    /** Collapses the gap between two adjacent blocks the way CSS margins do. */
    private float collapsedTopMargin(BlockKind kind, BlockKind previous, float blockGap) {
        float own = ownTopMargin(kind, blockGap);
        if (previous == null) {
            return dp(own);
        }
        if (kind == BlockKind.LIST_ITEM && previous == BlockKind.LIST_ITEM) {
            return 0f;
        }
        return dp(Math.max(ownTopMargin(previous, blockGap), own));
    }

    /** Mirrors the margins emitted by {@link CompiledTextWebView#buildHtml}. */
    private static float ownTopMargin(BlockKind kind, float blockGap) {
        switch (kind) {
            case HEADING: return blockGap + 2f;
            case QUOTE: return blockGap + 2f;
            case MATH: return blockGap + 2f;
            default: return blockGap;
        }
    }

    private static String stripMathDelimiters(String trimmed) {
        String value = trimmed;
        if (value.startsWith("\\[")) {
            value = value.substring(2);
        } else if (value.startsWith("$$")) {
            value = value.substring(2);
        }
        if (value.endsWith("\\]")) {
            value = value.substring(0, value.length() - 2);
        } else if (value.endsWith("$$")) {
            value = value.substring(0, Math.max(0, value.length() - 2));
        }
        return value.trim();
    }

    /** Rendered height of a display formula, expressed in em of the base font. */
    private static float displayMathEm(String tex) {
        String value = tex == null ? "" : tex;
        float em = 1.3f;
        if (value.contains("\\frac") || value.contains("\\dfrac") ||
                value.contains("\\binom")) {
            em += 0.5f;
        }
        if (value.contains("\\int") || value.contains("\\sum") ||
                value.contains("\\prod") || value.contains("\\oint")) {
            em += 0.6f;
        }
        if (value.contains("\\lim") || value.contains("\\max") ||
                value.contains("\\min") || value.contains("\\sup") ||
                value.contains("\\inf")) {
            em += 0.5f;
        }
        if (value.contains("matrix")) {
            int rows = 1;
            int cursor = value.indexOf("\\\\");
            while (cursor >= 0) {
                rows += 1;
                cursor = value.indexOf("\\\\", cursor + 2);
            }
            em += rows * 1.2f;
        }
        if (value.contains("\\sqrt")) {
            em += 0.2f;
        }
        if (value.indexOf('_') >= 0 || value.indexOf('^') >= 0) {
            em += 0.3f;
        }
        return em;
    }

    /**
     * Counts wrapped visual lines using real advance widths: CJK glyphs occupy
     * roughly a full em, Latin about half. Inline formulas are compressed first
     * because rendered KaTeX is far narrower than its LaTeX source.
     */
    private int countVisualLines(String block, float usableWidthPx, float fontSizeSp) {
        return countVisualLines(block, usableWidthPx, fontSizeSp, true);
    }

    private int countVisualLines(String block, float usableWidthPx, float fontSizeSp,
                                 boolean compressInlineMath) {
        float usable = Math.max(dp(24), usableWidthPx);
        int lines = 0;
        for (String raw : (block == null ? "" : block).split("\n", -1)) {
            String line = compressInlineMath ? compressInlineMath(raw) : raw;
            float used = 0f;
            for (int index = 0; index < line.length(); ) {
                int codePoint = line.codePointAt(index);
                index += Character.charCount(codePoint);
                used += isWideGlyph(codePoint) ? fontSizeSp : fontSizeSp * 0.5f;
            }
            lines += Math.max(1, (int) Math.ceil(dp(used) / usable));
        }
        return Math.max(1, lines);
    }

    private static boolean isWideGlyph(int codePoint) {
        return (codePoint >= 0x1100 && codePoint <= 0x115F) ||
                (codePoint >= 0x2E80 && codePoint <= 0xA4CF) ||
                (codePoint >= 0xAC00 && codePoint <= 0xD7A3) ||
                (codePoint >= 0xF900 && codePoint <= 0xFAFF) ||
                (codePoint >= 0xFE30 && codePoint <= 0xFE6F) ||
                (codePoint >= 0xFF00 && codePoint <= 0xFF60) ||
                (codePoint >= 0xFFE0 && codePoint <= 0xFFE6) ||
                (codePoint >= 0x20000 && codePoint <= 0x3FFFD);
    }

    /**
     * Replaces inline {@code $...$} and {@code \(...\)} spans with a proxy of
     * comparable rendered width, so wrapping estimates are not inflated by
     * LaTeX control sequences that collapse into single glyphs.
     */
    private static String compressInlineMath(String line) {
        if (line == null || line.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(line.length());
        int cursor = 0;
        while (cursor < line.length()) {
            int open = -1;
            String closeToken = null;
            int parenIndex = line.indexOf("\\(", cursor);
            int dollarIndex = line.indexOf('$', cursor);
            if (parenIndex >= 0 && (dollarIndex < 0 || parenIndex < dollarIndex)) {
                open = parenIndex;
                closeToken = "\\)";
            } else if (dollarIndex >= 0) {
                open = dollarIndex;
                closeToken = "$";
            }
            if (open < 0) {
                out.append(line, cursor, line.length());
                break;
            }
            int contentStart = open + (closeToken.equals("$") ? 1 : 2);
            int close = line.indexOf(closeToken, contentStart);
            if (close < 0) {
                out.append(line, cursor, line.length());
                break;
            }
            out.append(line, cursor, open);
            out.append(MarkdownV2Parser.mathWidthProxy(line.substring(contentStart, close)));
            cursor = close + closeToken.length();
        }
        return out.toString();
    }

    /** Mean glyph advance of a block, in em, weighting CJK as full width. */
    private static float averageGlyphEm(String block) {
        if (block == null || block.isEmpty()) {
            return 0.5f;
        }
        int wide = 0;
        int narrow = 0;
        for (int index = 0; index < block.length(); ) {
            int codePoint = block.codePointAt(index);
            index += Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint)) {
                continue;
            }
            if (isWideGlyph(codePoint)) {
                wide += 1;
            } else {
                narrow += 1;
            }
        }
        int total = wide + narrow;
        if (total == 0) {
            return 0.5f;
        }
        return (wide * 1.0f + narrow * 0.5f) / total;
    }

    private static final class PaginationBlock {
        final String source;
        final String measurementSource;
        final String classificationSource;
        final boolean visibleMarkdownProxy;
        final boolean softContinuation;
        final int sourceBlock;
        final TextFlow.LayoutFailureReason failureReason;

        PaginationBlock(String source, boolean softContinuation, int sourceBlock) {
            this(source, source, softContinuation, sourceBlock,
                    TextFlow.LayoutFailureReason.NONE);
        }

        PaginationBlock(String source, boolean softContinuation, int sourceBlock,
                        TextFlow.LayoutFailureReason failureReason) {
            this(source, source, softContinuation, sourceBlock, failureReason);
        }

        PaginationBlock(String source, String measurementSource, boolean softContinuation,
                        int sourceBlock, TextFlow.LayoutFailureReason failureReason) {
            this(source, measurementSource, source, false, softContinuation, sourceBlock,
                    failureReason);
        }

        PaginationBlock(String source, String measurementSource, String classificationSource,
                        boolean visibleMarkdownProxy, boolean softContinuation, int sourceBlock,
                        TextFlow.LayoutFailureReason failureReason) {
            this.source = source;
            this.measurementSource = measurementSource == null ? source : measurementSource;
            this.classificationSource = classificationSource == null ? source : classificationSource;
            this.visibleMarkdownProxy = visibleMarkdownProxy;
            this.softContinuation = softContinuation;
            this.sourceBlock = sourceBlock;
            this.failureReason = failureReason == null
                    ? TextFlow.LayoutFailureReason.NONE : failureReason;
        }
    }

    private float estimatePaginationBlockHeight(NoteTextBox.Format format,
                                                PaginationBlock block,
                                                float width, float fontSizeSp,
                                                float flowLineHeight, BlockKind previous,
                                                int markdownProfileVersion) {
        if (block.visibleMarkdownProxy && format == NoteTextBox.Format.MARKDOWN
                && markdownProfileVersion == 2) {
            return estimateVisibleMarkdownFragmentHeight(block.measurementSource,
                    block.classificationSource, width, fontSizeSp, flowLineHeight, previous,
                    markdownProfileVersion);
        }
        return estimateTextBlockHeight(format, block.measurementSource, width, fontSizeSp,
                flowLineHeight, previous, markdownProfileVersion);
    }

    private List<PaginationBlock> expandOversizedTextBlocks(NoteTextBox.Format format,
                                                             List<String> blocks, float width,
                                                             float fontSizeSp, float lineHeight,
                                                             float capacity) {
        return expandOversizedTextBlocks(format, blocks, width, fontSizeSp, lineHeight, capacity, 1);
    }

    private List<PaginationBlock> expandOversizedTextBlocks(NoteTextBox.Format format,
                                                             List<String> blocks, float width,
                                                             float fontSizeSp, float lineHeight,
                                                             float capacity, int markdownProfileVersion) {
        List<PaginationBlock> expanded = new ArrayList<>();
        int nextSyntheticSourceBlock = blocks.size();
        for (int sourceBlock = 0; sourceBlock < blocks.size(); sourceBlock++) {
            String block = blocks.get(sourceBlock);
            String trimmed = block.trim();
            boolean tableEligible = format == NoteTextBox.Format.MARKDOWN &&
                    !trimmed.startsWith("```") && !trimmed.startsWith("\\[") &&
                    !trimmed.startsWith("$$");
            if (tableEligible) {
                float tableCapacity = Math.max(0f, capacity - dp(20));
                MarkdownTablePagination.Result table = MarkdownTablePagination.paginate(
                        block, tableCapacity,
                        markdown -> estimateTextBlockHeight(NoteTextBox.Format.MARKDOWN,
                                markdown, width, fontSizeSp, lineHeight, null, markdownProfileVersion));
                if (table.status == MarkdownTablePagination.Status.FITS) {
                    expanded.add(new PaginationBlock(block, false, sourceBlock));
                    continue;
                }
                if (table.status == MarkdownTablePagination.Status.PAGINATED) {
                    for (int index = 0; index < table.fragments.size(); index++) {
                        // Each repeated-header group is a complete independent
                        // Markdown table. Keep a blank line if two groups share
                        // one rendered page so the repeated header is not parsed
                        // as a body row in the preceding table.
                        expanded.add(new PaginationBlock(table.fragments.get(index),
                                false, nextSyntheticSourceBlock++));
                    }
                    continue;
                }
                if (table.status == MarkdownTablePagination.Status.UNSUPPORTED) {
                    expanded.add(new PaginationBlock(block, false, sourceBlock,
                            TextFlow.LayoutFailureReason.UNSUPPORTED_TABLE));
                    continue;
                }
                if (table.status == MarkdownTablePagination.Status.PAGE_LIMIT) {
                    TextFlow.LayoutFailureReason reason =
                            MarkdownTablePagination.EXPANSION_LIMIT_REASON.equals(table.reason)
                                    ? TextFlow.LayoutFailureReason.TABLE_EXPANSION_LIMIT
                                    : TextFlow.LayoutFailureReason.PAGE_LIMIT;
                    expanded.add(new PaginationBlock(block, false, sourceBlock,
                            reason));
                    continue;
                }
            }
            boolean atomic = format == NoteTextBox.Format.LATEX ||
                    trimmed.startsWith("\\[") || trimmed.startsWith("$$") ||
                    trimmed.startsWith("```") || trimmed.contains("\n|");
            PaginationBlock fullBlock = atomic
                    ? new PaginationBlock(block, false, sourceBlock)
                    : paginationBlockForSource(block, false, sourceBlock,
                            TextFlow.LayoutFailureReason.NONE, format, markdownProfileVersion);
            if (atomic || estimatePaginationBlockHeight(format, fullBlock, width, fontSizeSp,
                    lineHeight, null, markdownProfileVersion) <= capacity) {
                expanded.add(fullBlock);
                continue;
            }
            // A long Markdown paragraph may contain authored line or sentence
            // boundaries. Expose those boundaries to the paginator instead of
            // estimating one near-page-sized character slice and later shrinking
            // the entire WebView when that estimate is low.
            boolean continuation = false;
            for (String line : block.split("\n", -1)) {
                String readable = line.trim();
                if (readable.isEmpty()) continue;
                List<MarkdownInlineFragmenter.Fragment> pieces = splitReadableLineToFit(readable,
                        block, width, fontSizeSp, lineHeight, capacity,
                        markdownProfileVersion);
                for (MarkdownInlineFragmenter.Fragment piece : pieces) {
                    expanded.add(new PaginationBlock(piece.renderedSource, piece.measurementSource,
                            block, markdownProfileVersion == 2, continuation, sourceBlock,
                            TextFlow.LayoutFailureReason.NONE));
                    continuation = true;
                }
            }
        }
        if (expanded.isEmpty()) {
            for (int sourceBlock = 0; sourceBlock < blocks.size(); sourceBlock++) {
                expanded.add(new PaginationBlock(blocks.get(sourceBlock), false, sourceBlock));
            }
        }
        return expanded;
    }

    private PaginationBlock paginationBlockForSource(String source, boolean softContinuation,
                                                       int sourceBlock,
                                                       TextFlow.LayoutFailureReason failureReason,
                                                       NoteTextBox.Format format,
                                                       int markdownProfileVersion) {
        if (format == NoteTextBox.Format.MARKDOWN && markdownProfileVersion == 2) {
            MarkdownInlineFragmenter.Plan plan = MarkdownInlineFragmenter.plan(source,
                    markdownProfileVersion);
            MarkdownInlineFragmenter.Fragment full = MarkdownInlineFragmenter.fragment(plan,
                    0, source.length());
            return new PaginationBlock(full.renderedSource, full.measurementSource, source,
                    true, softContinuation, sourceBlock, failureReason);
        }
        return new PaginationBlock(source, softContinuation, sourceBlock, failureReason);
    }

    private List<MarkdownInlineFragmenter.Fragment> splitReadableLineToFit(
            String line, String classificationSource, float width, float fontSizeSp,
            float lineHeight, float capacity,
            int markdownProfileVersion) {
        List<MarkdownInlineFragmenter.Fragment> pieces = new ArrayList<>();
        MarkdownInlineFragmenter.Plan fragmentPlan = MarkdownInlineFragmenter.plan(
                line, markdownProfileVersion);
        String fullMeasurement = MarkdownInlineFragmenter.fragment(fragmentPlan, 0,
                line.length()).measurementSource;
        float wholeHeight = markdownProfileVersion == 2
                ? estimateVisibleMarkdownFragmentHeight(fullMeasurement, classificationSource,
                        width, fontSizeSp, lineHeight, null, markdownProfileVersion)
                : estimateTextBlockHeight(NoteTextBox.Format.MARKDOWN, line, width,
                        fontSizeSp, lineHeight, null, markdownProfileVersion);
        if (wholeHeight <= capacity) {
            pieces.add(new MarkdownInlineFragmenter.Fragment(line, line, fullMeasurement));
            return pieces;
        }
        // Leave enough room for a heading before the first piece. Subsequent
        // pieces are packed together by layoutFlow, so this does not reserve a
        // fixed empty quarter-page on every sheet.
        float pieceCapacity = Math.max(dp(72), capacity * 0.74f);
        // A line may produce many paper fragments. Build its syntax/opaque-span
        // index once, then reuse it while slicing; never retain authored text in
        // a process-wide cache.
        int cursor = 0;
        while (cursor < line.length()) {
            int maximum = largestFittingTextEnd(line, cursor, width, fontSizeSp,
                    lineHeight, pieceCapacity, markdownProfileVersion, fragmentPlan,
                    classificationSource);
            int end = MarkdownInlineFragmenter.preferredReadableBoundary(fragmentPlan,
                    cursor, maximum);
            if (end <= cursor) end = maximum;
            if (end <= cursor) end = cursor + Character.charCount(line.codePointAt(cursor));
            int boundedEnd = Math.min(end, line.length());
            MarkdownInlineFragmenter.Fragment fragment =
                    MarkdownInlineFragmenter.fragment(fragmentPlan, cursor, boundedEnd);
            String raw = fragment.source.trim();
            String rendered = fragment.renderedSource.trim();
            String measurement = fragment.measurementSource.trim();
            if (!raw.isEmpty()) pieces.add(new MarkdownInlineFragmenter.Fragment(raw,
                    rendered, measurement));
            cursor = boundedEnd;
            while (cursor < line.length() && Character.isWhitespace(line.charAt(cursor))) cursor++;
        }
        return pieces;
    }

    private int largestFittingTextEnd(String source, int start, float width, float fontSizeSp,
                                      float lineHeight, float capacity, int markdownProfileVersion,
                                      MarkdownInlineFragmenter.Plan fragmentPlan,
                                      String classificationSource) {
        int low = start + 1;
        int high = source.length();
        int best = start;
        while (low <= high) {
            int probed = (low + high) >>> 1;
            int boundary = probed;
            if (boundary < source.length() && Character.isLowSurrogate(source.charAt(boundary)) &&
                    boundary > start) boundary--;
            MarkdownInlineFragmenter.Fragment candidate = MarkdownInlineFragmenter.fragment(
                    fragmentPlan, start, boundary);
            float height = markdownProfileVersion == 2
                    ? estimateVisibleMarkdownFragmentHeight(candidate.measurementSource,
                            classificationSource, width, fontSizeSp, lineHeight, null,
                            markdownProfileVersion)
                    : estimateTextBlockHeight(NoteTextBox.Format.MARKDOWN,
                            candidate.measurementSource, width, fontSizeSp, lineHeight,
                            null, markdownProfileVersion);
            if (height <= capacity) {
                best = boundary;
                low = probed + 1;
            } else {
                high = probed - 1;
            }
        }
        return best;
    }

    void addPage() {
        if (activePointerId != MotionEvent.INVALID_POINTER_ID || navigationGesture) {
            return;
        }
        addPageInternal(true, true);
    }

    AiSelectionSnapshot renderAiSelection(int maxDimensionPx) {
        if (getSelectionCount() == 0 || getWidth() <= 0 || getHeight() <= 0) {
            return null;
        }
        boolean useLassoMask = selectionMaskPoints.size() >= 3;
        RectF cropBounds = useLassoMask
                ? pointBounds(selectionMaskPoints)
                : selectionBounds(false);
        cropBounds.inset(-dp(12), -dp(12));
        int pageIndex = pageIndexForWorldY(cropBounds.centerY());
        float pageTop = pageTop(pageIndex);
        cropBounds.left = Math.max(0, cropBounds.left);
        cropBounds.top = Math.max(pageTop, cropBounds.top);
        cropBounds.right = Math.min(pageWidth, cropBounds.right);
        cropBounds.bottom = Math.min(pageTop + pageHeight, cropBounds.bottom);
        if (cropBounds.width() < 1 || cropBounds.height() < 1) {
            return null;
        }

        float longestSide = Math.max(cropBounds.width(), cropBounds.height());
        float scale = Math.min(1f, Math.max(1, maxDimensionPx) / longestSide);
        int bitmapWidth = Math.max(1, Math.round(cropBounds.width() * scale));
        int bitmapHeight = Math.max(1, Math.round(cropBounds.height() * scale));
        Bitmap bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888);
        Canvas exportCanvas = new Canvas(bitmap);
        exportCanvas.drawColor(PAPER_COLOR);
        exportCanvas.save();
        exportCanvas.scale(scale, scale);
        exportCanvas.translate(-cropBounds.left, -cropBounds.top);
        if (useLassoMask) {
            Path maskPath = new Path();
            maskPath.moveTo(selectionMaskPoints.get(0).x, selectionMaskPoints.get(0).y);
            for (int index = 1; index < selectionMaskPoints.size(); index++) {
                maskPath.lineTo(selectionMaskPoints.get(index).x, selectionMaskPoints.get(index).y);
            }
            maskPath.close();
            exportCanvas.clipPath(maskPath);
        }

        if (pdfBackground != null) {
            pdfBackground.draw(exportCanvas, pageIndex,
                    new RectF(0, pageTop, pageWidth, pageTop + pageHeight), true);
        }
        Paint exportPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        exportPaint.setStrokeCap(Paint.Cap.ROUND);
        exportPaint.setStrokeJoin(Paint.Join.ROUND);
        for (NoteImage image : selectedImages) {
            RectF rect = new RectF(image.x, pageTop(image.page),
                    image.x + image.width, pageTop(image.page) + image.height);
            exportCanvas.drawBitmap(image.bitmap, null, rect, imagePaint);
        }
        int selectedPointCount = 0;
        for (InkStroke stroke : selectedStrokes) {
            selectedPointCount += stroke.points.size();
            drawStrokeOnCanvas(exportCanvas, exportPaint, stroke);
        }
        exportCanvas.restore();
        ByteArrayOutputStream pngOutput = new ByteArrayOutputStream();
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, pngOutput)) {
            bitmap.recycle();
            return null;
        }
        return new AiSelectionSnapshot(bitmap, pngOutput.toByteArray(), new RectF(cropBounds),
                selectedStrokes.size(), selectedPointCount, useLassoMask,
                AiSelectionKind.fromObjects(false, !selectedStrokes.isEmpty(), !selectedImages.isEmpty()));
    }

    /**
     * Renders one full page — paper ruling plus every ink stroke on it — to PNG
     * for offline digitization.
     *
     * <p>Must be called on the UI thread: it iterates the live stroke list, and
     * the digitization flow guarantees exclusivity with a modal progress dialog.
     * Unlike {@link #renderAiSelection}, upscaling past world size is allowed
     * (capped at 2x, device-pixel parity) because recognition quality depends on
     * giving the model dense pixels of small handwriting.
     *
     * <p>Text flows are deliberately absent: they are already Markdown/LaTeX and
     * are embedded verbatim during assembly instead of being sent through OCR.
     */
    byte[] renderPagePng(int pageIndex, int maxDimensionPx) {
        if (pageIndex < 0 || pageIndex >= pageCount || pageWidth <= 0 || pageHeight <= 0) {
            return null;
        }
        float top = pageTop(pageIndex);
        float longestSide = Math.max(pageWidth, pageHeight);
        float scale = Math.min(2f, Math.max(1f,
                Math.max(1, maxDimensionPx) / longestSide));
        int bitmapWidth = Math.max(1, Math.round(pageWidth * scale));
        int bitmapHeight = Math.max(1, Math.round(pageHeight * scale));
        Bitmap bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888);
        Canvas exportCanvas = new Canvas(bitmap);
        exportCanvas.drawColor(PAPER_COLOR);
        exportCanvas.scale(scale, scale);
        exportCanvas.translate(0, -top);
        exportCanvas.clipRect(0, top, pageWidth, top + pageHeight);
        drawPaperRuling(exportCanvas, top, dp(32));
        if (pdfBackground != null) {
            pdfBackground.draw(exportCanvas, pageIndex,
                    new RectF(0, top, pageWidth, top + pageHeight), true);
        }
        drawImages(exportCanvas, pageIndex);

        Paint exportPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        exportPaint.setStrokeCap(Paint.Cap.ROUND);
        exportPaint.setStrokeJoin(Paint.Join.ROUND);
        for (InkStroke stroke : strokes) {
            drawStrokeOnCanvas(exportCanvas, exportPaint, stroke);
        }
        ByteArrayOutputStream pngOutput = new ByteArrayOutputStream();
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, pngOutput)) {
            bitmap.recycle();
            return null;
        }
        bitmap.recycle();
        return pngOutput.toByteArray();
    }

    /** Freezes final-export state without changing the OCR-only PNG path above. */
    PdfExportSnapshot createPdfExportSnapshot() throws IOException {
        return createPaperSnapshot(true);
    }

    /** Freezes the same validated paper inputs for raster-only consumers such as OCR. */
    PdfExportSnapshot createPaperRasterSnapshot() throws IOException {
        return createPaperSnapshot(false);
    }

    private PdfExportSnapshot createPaperSnapshot(boolean requirePhysicalPdfGeometry)
            throws IOException {
        return createPaperSnapshot(requirePhysicalPdfGeometry, null);
    }

    /** Freezes live paper plus the candidate Agent flow without mutating the editor canvas. */
    PdfExportSnapshot createAgentResultPreviewSnapshot(AgentResultAppendCandidate candidate)
            throws IOException {
        if (candidate == null || candidate.alreadyApplied || candidate.layouts.isEmpty())
            throw new IOException("Agent预览候选不可用");
        return createPaperSnapshot(true, candidate);
    }

    static final class AgentPreviewHandle {
        private volatile boolean cancelled;
        private volatile PdfExportSnapshot activeSnapshot;
        void cancel() {
            cancelled=true;
            PdfExportSnapshot snapshot=activeSnapshot;
            if(snapshot!=null)snapshot.close();
        }
        boolean isCancelled() { return cancelled; }
    }

    interface AgentPreviewPreparationCallback {
        void onReady(AgentResultAppendCandidate candidate, PdfExportSnapshot snapshot);
        void onFailure(Exception error);
    }

    /** Candidate-owned measure/reflow loop; no live flow or pageCount is changed. */
    AgentPreviewHandle prepareAgentResultPreviewAsync(AgentResultAppendCandidate candidate, FrameLayout host,
                                        AgentPreviewPreparationCallback callback) {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("Agent预览准备必须从主线程启动");
        if (candidate == null || candidate.alreadyApplied || candidate.candidateFlow == null
                || host == null || callback == null) {
            if (callback != null) callback.onFailure(new IOException("Agent预览候选不可用"));
            return new AgentPreviewHandle();
        }
        AgentPreviewHandle handle=new AgentPreviewHandle();
        prepareAgentResultPreviewPass(candidate,host,callback,handle,0);
        return handle;
    }

    private void prepareAgentResultPreviewPass(AgentResultAppendCandidate candidate, FrameLayout host,
                                               AgentPreviewPreparationCallback callback,
                                               AgentPreviewHandle handle, int pass) {
        if(handle.isCancelled())return;
        final PdfExportSnapshot snapshot;
        try { snapshot=createAgentResultPreviewSnapshot(candidate); handle.activeSnapshot=snapshot; }
        catch (Exception error) { if(!handle.isCancelled())callback.onFailure(error); return; }
        snapshot.renderPagesWithTextAsync(candidate.firstPageIndex,candidate.lastPageIndex,1200,host,
                new PdfExportSnapshot.PageSequenceCallback() {
                    @Override public void onPageRendered(int pageIndex, Bitmap bitmap) { /* validation pass */ }
                    @Override public void onFailure(Exception error) {
                        snapshot.close();handle.activeSnapshot=null;
                        if(!handle.isCancelled())callback.onFailure(error);
                    }
                    @Override public void onComplete() {
                        if(handle.isCancelled()){snapshot.close();handle.activeSnapshot=null;return;}
                        Map<String,Float> measured=snapshot.candidateMeasuredWorldHeights();
                        boolean needsReflow=false;
                        float requiredMultiplier=1f;
                        for(int i=0;i<candidate.layouts.size();i++) {
                            TextFragmentLayout layout=candidate.layouts.get(i);
                            Float actual=measured.get(candidate.flowId+"-preview-"+i);
                            if(actual==null||!Float.isFinite(actual)||actual<=0f) {
                                snapshot.close();handle.activeSnapshot=null;
                                callback.onFailure(new IOException("Agent回答第"+(layout.pageIndex+1)+"页未完成实测"));
                                return;
                            }
                            if(PdfExportSnapshot.exportFragmentMayScale(new NoteTextBox("x",candidate.flowId,
                                    i,candidate.layouts.size(),candidate.candidateFlow.format,
                                    candidate.candidateFlow.source,layout.source,candidate.candidateFlow.fontSizeSp,
                                    candidate.candidateFlow.lineHeight,layout.pageIndex,layout.x,layout.y,
                                    layout.width,layout.height,candidate.candidateFlow.effectiveMarkdownProfileVersion()))) continue;
                            boolean skipped=snapshot.wasCandidateFragmentSkipped(
                                    candidate.flowId+"-preview-"+i);
                            if(skipped || actual > layout.height * 1.01f) {
                                needsReflow=true;
                                requiredMultiplier=Math.max(requiredMultiplier,actual/layout.height*1.04f);
                            }
                        }
                        if(!needsReflow) {
                            candidate.previewLayoutStable=true;
                            candidate.measuredPasses=pass;
                            handle.activeSnapshot=null;
                            callback.onReady(candidate,snapshot);
                            return;
                        }
                        snapshot.close();handle.activeSnapshot=null;
                        if(pass>=3) {
                            callback.onFailure(new IOException("回答排版测高未能稳定，请缩短内容或重选位置"));
                            return;
                        }
                        TextFlow flow=candidate.candidateFlow;
                        flow.heightCorrection=Math.min(MAX_HEIGHT_CORRECTION,
                                flow.heightCorrection*Math.max(1.02f,requiredMultiplier));
                        flow.heightCorrectionPasses=pass+1;
                        flow.clearMeasuredMermaidHeights();
                        try {
                            int savedPageCount=pageCount;
                            List<TextFragmentLayout> relaid;
                            try { relaid=layoutFlow(flow); }
                            finally { pageCount=savedPageCount; }
                            TextFlowCapacity.Failure failure=TextFlowCapacity.checkLayout(flow.source,
                                    flow.lastLayoutPageCount,flow.lastLayoutComplete,flow.lastLayoutFailureReason);
                            if(failure!=TextFlowCapacity.Failure.NONE||relaid.isEmpty()
                                    ||flow.lastLayoutPageCount>500)
                                throw new IOException("测高重排超过纸面容量");
                            if(candidate.placement.mode==AgentResultPlacement.Mode.POINT
                                    && (relaid.get(0).pageIndex!=candidate.placement.pageIndex
                                    ||Math.abs(relaid.get(0).x-(float)candidate.placement.xInPage)>0.5f
                                    ||Math.abs((relaid.get(0).y-pageTop(candidate.placement.pageIndex))
                                        -(float)candidate.placement.yInPage)>0.5f))
                                throw new IOException("测高重排后无法从所选位置开始，请重选落点");
                            if(candidate.placement.mode==AgentResultPlacement.Mode.POINT)
                                checkAgentPlacementCollisions(relaid,flow.id);
                            candidate.layouts=new ArrayList<>(relaid);
                            candidate.firstPageIndex=relaid.get(0).pageIndex;
                            candidate.lastPageIndex=relaid.get(relaid.size()-1).pageIndex;
                            candidate.previewLayoutStable=false;
                            candidate.document.put("pageCount",Math.max(pageCount,flow.lastLayoutPageCount));
                            NoteStore.validateDocument(candidate.document);
                        } catch(Exception error) { if(!handle.isCancelled())callback.onFailure(error); return; }
                        prepareAgentResultPreviewPass(candidate,host,callback,handle,pass+1);
                    }
                });
    }

    private PdfExportSnapshot createPaperSnapshot(boolean requirePhysicalPdfGeometry,
                                                   AgentResultAppendCandidate candidate)
            throws IOException {
        return createPaperSnapshot(requirePhysicalPdfGeometry,candidate,null);
    }

    private PdfExportSnapshot createPaperSnapshot(boolean requirePhysicalPdfGeometry,
                                                   AgentResultAppendCandidate candidate,
                                                   AgentImagePlacementCandidate imageCandidate)
            throws IOException {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            throw new IllegalStateException("PDF 导出快照必须在主线程创建");
        }
        ensurePageGeometry();
        if (pageWidth <= 0f || pageHeight <= 0f) {
            throw new IOException(getContext().getString(R.string.canvas_paper_not_ready));
        }
        for (TextFlow flow : textFlows.values()) {
            if (!flow.lastLayoutComplete) {
                if (isFlowPageLimitFailure(flow)) {
                    throw new IOException(getContext().getString(R.string.canvas_pdf_flow_too_long));
                }
                if (flow.lastLayoutFailureReason == TextFlow.LayoutFailureReason.UNSUPPORTED_TABLE) {
                    throw new IOException(getContext().getString(R.string.canvas_pdf_unsupported_table));
                }
                if (flow.lastLayoutFailureReason == TextFlow.LayoutFailureReason.TABLE_EXPANSION_LIMIT) {
                    throw new IOException(getContext().getString(R.string.canvas_pdf_table_expansion_limit));
                }
                throw new IOException(getContext().getString(R.string.canvas_pdf_unplaceable_block));
            }
            if (flow.lastRenderHeightUnresolved) {
                throw new IOException(getContext().getString(R.string.canvas_pdf_height_unknown));
            }
        }
        List<InkStroke> strokeCopies = new ArrayList<>(strokes.size());
        for (InkStroke stroke : strokes) strokeCopies.add(stroke.copy());
        List<NoteImage> imageCopies = new ArrayList<>(images.size());
        for (NoteImage image : images) imageCopies.add(image.copy(false));
        List<NoteTextBox> textCopies = copyTextBoxes(textBoxes);
        int snapshotPageCount = pageCount;
        if (candidate != null) {
            JSONArray candidateFlows = candidate.document.optJSONArray("textFlows");
            TextFlow incoming = candidate.candidateFlow;
            if (incoming == null) {
                if (candidateFlows != null) for (int i=0;i<candidateFlows.length();i++) {
                    JSONObject value=candidateFlows.optJSONObject(i);
                    if (value!=null && candidate.flowId.equals(value.optString("id"))) {
                        try { incoming=TextFlow.fromJson(value); }
                        catch (org.json.JSONException invalid) { throw new IOException("Agent预览文字流无效",invalid); }
                        break;
                    }
                }
            }
            if (incoming == null) throw new IOException("Agent预览缺少候选文字流");
            for (int i=0;i<candidate.layouts.size();i++) {
                TextFragmentLayout layout=candidate.layouts.get(i);
                textCopies.add(new NoteTextBox(incoming.id+"-preview-"+i, incoming.id, i,
                        candidate.layouts.size(), incoming.format, incoming.source, layout.source,
                        incoming.fontSizeSp, incoming.lineHeight, layout.pageIndex, layout.x,
                        layout.y, layout.width, layout.height, incoming.effectiveMarkdownProfileVersion()));
            }
            snapshotPageCount=Math.max(snapshotPageCount,candidate.lastPageIndex+1);
            if (candidate.lastPageIndex >= 500) throw new IOException("Agent预览超过最大页数");
        }
        if(imageCandidate!=null){
            imageCopies.add(imageCandidate.image.copy(false));
            snapshotPageCount=Math.max(snapshotPageCount,imageCandidate.pageIndex+1);
            if(imageCandidate.pageIndex<0||imageCandidate.pageIndex>=500)
                throw new IOException("Agent image preview exceeds paper page limit");
        }
        PdfBackground backgroundCopy = pdfBackground == null
                ? null : pdfBackground.copyFor(this);
        try {
            PdfPageGeometry physicalGeometry = requirePhysicalPdfGeometry
                    ? resolvePdfPageGeometry(backgroundCopy) : null;
            return new PdfExportSnapshot(this, snapshotPageCount, pageWidth, pageHeight, pageGap,
                    getResources().getDisplayMetrics().density, pageStyle,
                    physicalGeometry, strokeCopies, imageCopies, textCopies, backgroundCopy,
                    candidate == null ? null : candidate.flowId);
        } catch (IOException | RuntimeException failure) {
            if (backgroundCopy != null) backgroundCopy.close();
            throw failure;
        }
    }

    AgentImagePlacementCandidate prepareAgentImagePlacement(String noteId,String title,NoteImage image,
            int pageIndex,double x,double y,double width,double height)throws Exception{
        if(image==null||image.agentImage==null)throw new IllegalArgumentException("AGENT_IMAGE_RECEIPT_REQUIRED");
        ensurePageGeometry();
        if(pageIndex<0||pageIndex>=500||width<=0||height<=0||x<0||y<0
                ||x+width>pageWidth||y+height>pageHeight)throw new IllegalArgumentException("AGENT_IMAGE_PLACEMENT_INVALID");
        image.page=pageIndex;image.setGeometry(x,y,width,height);
        checkImageBudget(image);
        JSONObject document=toJsonDocument(noteId,title);
        JSONArray values=document.optJSONArray("images");if(values==null)values=new JSONArray();
        String app=image.agentImage.applicationId;
        for(int i=0;i<values.length();i++){
            JSONObject existing=values.getJSONObject(i);
            if(existing.optString("id").equals(image.id))throw new java.io.IOException("AGENT_IMAGE_IDENTITY_COLLISION");
            JSONObject receipt=existing.optJSONObject("agentImage");
            if(receipt!=null&&app.equals(receipt.optString("applicationId")))
                throw new java.io.IOException("AGENT_IMAGE_ALREADY_APPLIED");
        }
        values.put(image.toJson());document.put("images",values)
                .put("schemaVersion",11).put("pageCount",Math.max(pageCount,pageIndex+1));
        NoteStore.validateDocument(document);
        boolean overlap=false;
        RectF candidateBounds=new RectF((float)x,(float)y,(float)(x+width),(float)(y+height));
        for(NoteTextBox box:textBoxes)if(box.pageIndex==pageIndex&&RectF.intersects(candidateBounds,
                new RectF(box.x,box.y-pageTop(pageIndex),box.x+box.width,box.y-pageTop(pageIndex)+box.height))){overlap=true;break;}
        if(!overlap)for(NoteImage old:images)if(old.page==pageIndex&&RectF.intersects(candidateBounds,
                new RectF(old.x,old.y,old.x+old.width,old.y+old.height))){overlap=true;break;}
        if(!overlap&&pageIndex<pdfPageCount)overlap=true; // PDF pixels are opaque to geometry; require visual review.
        if(!overlap){RectF worldBounds=new RectF(candidateBounds.left,pageTop(pageIndex)+candidateBounds.top,
                candidateBounds.right,pageTop(pageIndex)+candidateBounds.bottom);
            for(InkStroke stroke:strokes)if(strokeTouchesRect(stroke,worldBounds)){overlap=true;break;}}
        return new AgentImagePlacementCandidate(document,image,documentGeneration,pageIndex,overlap,false,noteId,title);
    }

    AgentImagePlacementCandidate prepareNewAgentImagePlacement(String noteId,String title,NoteImage image,
            int pageIndex,double x,double y,double width,double height)throws Exception{
        if(image==null||image.agentImage==null||noteId==null||!noteId.matches("note-[0-9a-f]{32}"))
            throw new IllegalArgumentException("AGENT_IMAGE_NEW_TARGET_INVALID");
        ensurePageGeometry();
        if(pageIndex<0||pageIndex>=500||width<=0||height<=0||x<0||y<0
                ||x+width>pageWidth||y+height>pageHeight)throw new IllegalArgumentException("AGENT_IMAGE_PLACEMENT_INVALID");
        image.page=pageIndex;image.setGeometry(x,y,width,height);
        JSONObject document=NoteStore.emptyDocumentForAgentImage(noteId,title,System.currentTimeMillis());
        document.put("pageWidth",pageWidth64).put("pageHeight",pageHeight64)
                .put("canvasWidth",pageWidth64).put("canvasHeight",pageHeight64).put("pageGap",pageGap64)
                .put("pageCount",pageIndex+1).put("schemaVersion",11);
        JSONArray values=new JSONArray().put(image.toJson());document.put("images",values);
        NoteStore.validateDocument(document);
        return new AgentImagePlacementCandidate(document,image,documentGeneration,pageIndex,false,true,noteId,title);
    }

    PdfExportSnapshot createAgentImagePreviewSnapshot(AgentImagePlacementCandidate candidate)throws IOException{
        if(candidate==null||candidate.documentGeneration!=documentGeneration)
            throw new IOException("AGENT_IMAGE_DOCUMENT_CHANGED");
        if(candidate.newNote){
            List<NoteImage> previewImages=Collections.singletonList(candidate.image.copy(false));
            PdfPageGeometry geometry=resolvePdfPageGeometry(null);
            return new PdfExportSnapshot(this,candidate.pageIndex+1,pageWidth,pageHeight,pageGap,
                    getResources().getDisplayMetrics().density,PageStyle.legacyDefault(),geometry,
                    Collections.emptyList(),new ArrayList<>(previewImages),Collections.emptyList(),null,null);
        }
        return createPaperSnapshot(true,null,candidate);
    }

    private static boolean strokeTouchesRect(InkStroke stroke,RectF rect){
        InkPoint previous=null;
        for(InkPoint p:stroke.points){
            float x=(float)p.x64,y=(float)p.y64;
            if(rect.contains(x,y))return true;
            if(previous!=null){float radius=Math.max(0.5f,stroke.baseWidth/2f);
                float left=Math.min(x,(float)previous.x64)-radius,right=Math.max(x,(float)previous.x64)+radius;
                float top=Math.min(y,(float)previous.y64)-radius,bottom=Math.max(y,(float)previous.y64)+radius;
                if(RectF.intersects(rect,new RectF(left,top,right,bottom)))return true;}
            previous=p;
        }
        return false;
    }

    private PdfPageGeometry resolvePdfPageGeometry(PdfBackground backgroundCopy)
            throws IOException {
        int sourceWidthPt = 0;
        int sourceHeightPt = 0;
        try {
            if (backgroundCopy != null) {
                int[] sourceSize = backgroundCopy.firstPageSizePoints();
                if (sourceSize == null || sourceSize.length != 2) {
                    throw new IllegalArgumentException("Missing source PDF dimensions");
                }
                sourceWidthPt = sourceSize[0];
                sourceHeightPt = sourceSize[1];
            }
            return PdfPageGeometry.resolve(pageWidth, pageHeight,
                    pageStyle.ratio == PageStyle.Ratio.A4,
                    sourceWidthPt, sourceHeightPt);
        } catch (IOException | IllegalArgumentException failure) {
            throw new IOException(getContext().getString(R.string.canvas_pdf_page_size_invalid),
                    failure);
        }
    }

    static boolean isFlowPageLimitFailure(TextFlow flow) {
        return flow != null && flow.lastLayoutFailureReason ==
                TextFlow.LayoutFailureReason.PAGE_LIMIT;
    }

    static TextFlow.LayoutFailureReason classifyNoFitBlockFailure(
            boolean finalAllowedPage, float currentY, float pageTop, float margin,
            float usedHeight, float blockHeight, float fullPageCapacity,
            TextFlow.LayoutFailureReason blockFailure) {
        if (finalAllowedPage && currentY > pageTop + margin + 1f &&
                usedHeight + blockHeight <= fullPageCapacity) {
            return TextFlow.LayoutFailureReason.PAGE_LIMIT;
        }
        return blockFailure == null || blockFailure == TextFlow.LayoutFailureReason.NONE
                ? TextFlow.LayoutFailureReason.UNPLACEABLE_BLOCK : blockFailure;
    }

    String localizedLayoutFailureMessage(TextFlowCapacity.Failure failure) {
        int resource;
        switch (failure) {
            case UNPLACEABLE_BLOCK:
                resource = R.string.canvas_layout_unplaceable;
                break;
            case UNSUPPORTED_TABLE:
                resource = R.string.canvas_table_unsupported;
                break;
            case TABLE_EXPANSION_LIMIT:
                resource = R.string.canvas_table_expansion_limit;
                break;
            case PAGE_LIMIT:
            default:
                resource = R.string.canvas_ai_page_limit;
                break;
        }
        return getContext().getString(resource);
    }

    /** Freezes only the selected page's crop inputs for AI paper rendering. */
    AiSelectionRenderRequest captureAiSelectionRenderRequest(int maxDimensionPx)
            throws IOException {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            throw new IllegalStateException("AI 选区快照必须在主线程创建");
        }
        ensurePageGeometry();
        if (maxDimensionPx <= 0 || pageWidth <= 0f || pageHeight <= 0f ||
                !hasAiSelection()) {
            if (aiLassoCrossedPage) {
                throw new IOException("纸面 AI 选区跨越多页，请在单页内重新圈选");
            }
            throw new IOException("没有可用的纸面 AI 选区");
        }
        if (aiLassoCrossedPage) {
            throw new IOException("纸面 AI 选区跨越多页，请在单页内重新圈选");
        }

        List<NoteTextBox> selectedText = new ArrayList<>();
        for (String id : aiSelectedTextFragmentIds) {
            NoteTextBox box = findTextBox(id);
            if (box == null) throw new IOException("文字选区已失效，请重新选择");
            selectedText.add(box);
        }

        boolean useMask = aiSelectionMaskPoints.size() >= 3;
        int pageIndex = -1;
        if (useMask) {
            pageIndex = pageForSelectionPoints(aiSelectionMaskPoints);
            if (pageIndex < 0) throw new IOException("请在单页内重新圈选纸面内容");
        }
        for (NoteTextBox box : selectedText) {
            pageIndex = mergeSelectionPage(pageIndex, box.pageIndex);
        }
        for (NoteImage image : selectedImages) {
            pageIndex = mergeSelectionPage(pageIndex, image.page);
        }
        for (InkStroke stroke : selectedStrokes) {
            int strokePage = pageForStroke(stroke);
            if (strokePage < 0) throw new IOException("请在单页内重新圈选纸面内容");
            pageIndex = mergeSelectionPage(pageIndex, strokePage);
        }
        if (pageIndex < 0 || pageIndex >= pageCount) {
            throw new IOException("纸面 AI 选区已失效，请重新选择");
        }

        RectF sourceBounds = useMask ? pointBounds(aiSelectionMaskPoints) : null;
        float pageTop = pageTop(pageIndex);
        if (!useMask) {
            for (NoteTextBox box : selectedText) {
                sourceBounds = unionBounds(sourceBounds, new RectF(box.x, box.y,
                        box.x + box.width, box.y + box.height));
            }
            for (NoteImage image : selectedImages) {
                if (image.page == pageIndex) sourceBounds = unionBounds(sourceBounds,
                        new RectF(image.x, pageTop + image.y,
                                image.x + image.width, pageTop + image.y + image.height));
            }
            for (InkStroke stroke : selectedStrokes) {
                sourceBounds = unionBounds(sourceBounds, strokeBounds(stroke, true));
            }
        }
        if (sourceBounds == null || sourceBounds.isEmpty()) {
            throw new IOException("纸面 AI 选区范围无效，请重新选择");
        }
        RectF cropWorld = new RectF(sourceBounds);
        cropWorld.inset(-dp(12), -dp(12));
        cropWorld.left = Math.max(0f, cropWorld.left);
        cropWorld.right = Math.min(pageWidth, cropWorld.right);
        cropWorld.top = Math.max(pageTop, cropWorld.top);
        cropWorld.bottom = Math.min(pageTop + pageHeight, cropWorld.bottom);
        if (cropWorld.width() < 1f || cropWorld.height() < 1f) {
            throw new IOException("纸面 AI 选区范围无效，请重新选择");
        }
        RectF cropLocal = new RectF(cropWorld.left, cropWorld.top - pageTop,
                cropWorld.right, cropWorld.bottom - pageTop);
        RectF sourceCopy = new RectF(cropWorld);
        List<PointF> localMask = new ArrayList<>();
        if (useMask) {
            for (PointF point : aiSelectionMaskPoints) {
                localMask.add(new PointF(point.x, point.y - pageTop));
            }
        }

        List<InkStroke> strokeCopies = new ArrayList<>();
        int selectedPointCount = 0;
        for (InkStroke stroke : strokes) {
            if (pageForStroke(stroke) != pageIndex ||
                    !RectF.intersects(cropWorld, strokeBounds(stroke, true))) continue;
            strokeCopies.add(stroke.copy());
            selectedPointCount += stroke.points.size();
        }
        List<NoteImage> imageCopies = new ArrayList<>();
        for (NoteImage image : images) {
            if (image.page != pageIndex) continue;
            RectF bounds = new RectF(image.x, pageTop + image.y,
                    image.x + image.width, pageTop + image.y + image.height);
            if (RectF.intersects(cropWorld, bounds)) imageCopies.add(image.copy(false));
        }
        List<NoteTextBox> textCopies = new ArrayList<>();
        RectF cropWorldCopy = new RectF(cropWorld);
        for (NoteTextBox box : textBoxes) {
            if (box.pageIndex != pageIndex) continue;
            RectF bounds = new RectF(box.x, box.y, box.x + box.width,
                    box.y + box.height);
            if (!RectF.intersects(cropWorldCopy, bounds)) continue;
            TextFlow flow = textFlows.get(box.flowId);
            if (flow != null && (!flow.lastLayoutComplete || flow.lastRenderHeightUnresolved)) {
                throw new IOException("选区中的文字尚未完成排版，请稍后重试");
            }
            textCopies.add(box.copy());
        }
        if (!selectedText.isEmpty() && textCopies.isEmpty()) {
            throw new IOException("文字选区已失效，请重新选择");
        }
        PdfBackground backgroundCopy = pdfBackground == null
                ? null : pdfBackground.copyFor(this);
        // AI selection rendering consumes only the canonical raster geometry;
        // physical-page export limits must not restrict this unrelated renderer.
        PdfExportSnapshot snapshot = new PdfExportSnapshot(this, pageCount, pageWidth,
                pageHeight, pageGap, getResources().getDisplayMetrics().density,
                pageStyle, null, strokeCopies, imageCopies, textCopies, backgroundCopy, null);
        return new AiSelectionRenderRequest(snapshot, pageIndex, sourceCopy, cropLocal,
                localMask, new ArrayList<>(aiSelectedTextFragmentIds), aiSelectionRevision,
                Math.min(1600, maxDimensionPx), strokeCopies.size(),
                selectedPointCount, useMask, AiSelectionKind.fromObjects(!selectedText.isEmpty(),
                        !selectedStrokes.isEmpty(), !selectedImages.isEmpty()));
    }

    private int mergeSelectionPage(int currentPage, int candidatePage) throws IOException {
        if (candidatePage < 0 || candidatePage >= pageCount ||
                (currentPage >= 0 && currentPage != candidatePage)) {
            throw new IOException("请在单页内重新圈选纸面内容");
        }
        return candidatePage;
    }

    private int pageForSelectionPoints(List<PointF> points) {
        if (points.size() < 3) return -1;
        int selectedPage = -1;
        for (PointF point : points) {
            int candidate = pageIndexForWorldY(point.y);
            float localY = point.y - pageTop(candidate);
            if (localY < 0f || localY > pageHeight || point.x < 0f || point.x > pageWidth ||
                    (selectedPage >= 0 && selectedPage != candidate)) return -1;
            selectedPage = candidate;
        }
        return selectedPage;
    }

    private int pageForStroke(InkStroke stroke) {
        if (stroke == null || stroke.points.isEmpty()) return -1;
        int selectedPage = -1;
        for (InkPoint point : stroke.points) {
            int candidate = pageIndexForWorldY(point.y);
            float localY = point.y - pageTop(candidate);
            if (localY < 0f || localY > pageHeight ||
                    (selectedPage >= 0 && selectedPage != candidate)) return -1;
            selectedPage = candidate;
        }
        return selectedPage;
    }

    private static RectF unionBounds(RectF existing, RectF addition) {
        if (existing == null) return new RectF(addition);
        existing.union(addition);
        return existing;
    }

    /** Snapshot of the fact-source flows for vault assembly; call on UI thread. */
    public List<TextFlow> getTextFlows() {
        return new ArrayList<>(textFlows.values());
    }

    /** Builds a value-only outline snapshot from the persisted text-flow anchors and page objects. */
    ContentOutlineSnapshot createContentOutlineSnapshot(String title) {
        List<ContentOutlineSnapshot.Flow> flowValues = new ArrayList<>();
        for (TextFlow flow : textFlows.values()) {
            flowValues.add(new ContentOutlineSnapshot.Flow(flow.id, flow.format.storageValue(),
                    flow.source, flow.anchorPageIndex));
        }
        List<ContentOutlineSnapshot.Image> imageValues = new ArrayList<>();
        for (NoteImage image : images) imageValues.add(new ContentOutlineSnapshot.Image(image.id, image.page));
        // This adapter is consumed synchronously by create() on the UI thread;
        // it does not allocate or retain a second copy of the canvas point arrays.
        ContentOutlineSnapshot.InkSource inkSource = new ContentOutlineSnapshot.InkSource() {
            @Override public int strokeCount() { return strokes.size(); }
            @Override public int pointCount(int strokeIndex) { return strokes.get(strokeIndex).points.size(); }
            @Override public double x(int strokeIndex, int pointIndex) {
                return strokes.get(strokeIndex).points.get(pointIndex).x;
            }
            @Override public double y(int strokeIndex, int pointIndex) {
                return strokes.get(strokeIndex).points.get(pointIndex).y;
            }
        };
        return ContentOutlineSnapshot.create(title, pageCount, pdfPageCount, pageWidth, pageHeight,
                pageGap, flowValues, imageValues, inkSource);
    }

    AiEditRecord newAiEditRecord(String ownerId) {
        return new AiEditRecord(ownerId);
    }

    AiEditSnapshot captureAiEditSnapshot() {
        Map<String, TextFlow> copies = new LinkedHashMap<>();
        for (Map.Entry<String, TextFlow> entry : textFlows.entrySet()) {
            copies.put(entry.getKey(), entry.getValue().copy());
        }
        return new AiEditSnapshot(copies, copyTextBoxes(textBoxes), pageCount,
                explicitPageEditSerial, pageTopologySerial);
    }

    /** Adds the actual flow changes since {@code before} to one request-owned record. */
    boolean recordAiEditDelta(AiEditRecord record, AiEditSnapshot before) {
        if (record == null || before == null) return false;
        AiEditSnapshot after = captureAiEditSnapshot();
        boolean changed = false;
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
        ids.addAll(before.flows.keySet());
        ids.addAll(after.flows.keySet());
        for (String id : ids) {
            TextFlow oldValue = before.flows.get(id);
            TextFlow newValue = after.flows.get(id);
            if (sameFlow(oldValue, newValue)) continue;
            changed = true;
            AiFlowChange existing = record.changes.get(id);
            if (existing == null) {
                record.changes.put(id, new AiFlowChange(oldValue, newValue));
            } else {
                existing.after = newValue == null ? null : newValue.copy();
                if (sameFlow(existing.before, existing.after)) record.changes.remove(id);
            }
        }
        if (changed) {
            if (record.beforePageCount < 0) {
                record.beforePageCount = before.pageCount;
                record.pageEditSerialAtCapture = before.pageEditSerial;
                record.pageTopologySerialAtCapture = before.pageTopologySerial;
            }
            record.afterPageCount = after.pageCount;
            record.afterSnapshot = after;
            refreshAiObstacleBaseline(record);
        }
        return changed;
    }

    AiEditState aiEditState(AiEditRecord record) {
        if (record == null || !record.hasChanges()) return AiEditState.EMPTY;
        int applied = 0;
        int undone = 0;
        for (Map.Entry<String, AiFlowChange> entry : record.changes.entrySet()) {
            TextFlow live = textFlows.get(entry.getKey());
            AiFlowChange change = entry.getValue();
            if (sameFlow(live, change.after)) applied++;
            else if (sameFlow(live, change.before)) undone++;
            else return AiEditState.CONFLICT;
        }
        if (applied == record.changes.size()) return AiEditState.APPLIED;
        if (undone == record.changes.size()) {
            return record.pageTopologySerialAtCapture != pageTopologySerial
                    || hasNewObstacleInAiTarget(record)
                    ? AiEditState.CONFLICT : AiEditState.UNDONE;
        }
        return AiEditState.MIXED;
    }

    /**
     * Selectively reverses or reapplies AI-owned flows. A full preflight runs
     * before mutation: one user-edited target makes the operation a no-op.
     */
    AiEditApplyResult applyAiEdit(AiEditRecord record, boolean reapply) {
        if (activePointerId != MotionEvent.INVALID_POINTER_ID || navigationGesture) {
            return new AiEditApplyResult(AiEditState.BUSY, 0, 0);
        }
        ensurePageGeometry();
        if (!reapply) refreshAiEditFootprint(record);
        AiEditState beforeState = aiEditState(record);
        if (beforeState == AiEditState.EMPTY) {
            return new AiEditApplyResult(beforeState, 0, 0);
        }
        if (beforeState == AiEditState.CONFLICT) {
            return new AiEditApplyResult(beforeState, 0, 1);
        }
        if (reapply && hasNewObstacleInAiTarget(record)) {
            return new AiEditApplyResult(AiEditState.CONFLICT, 0, 1);
        }
        if (reapply && record.pageTopologySerialAtCapture != pageTopologySerial) {
            return new AiEditApplyResult(AiEditState.CONFLICT, 0, 1);
        }
        int toChange = 0;
        for (Map.Entry<String, AiFlowChange> entry : record.changes.entrySet()) {
            TextFlow live = textFlows.get(entry.getKey());
            AiFlowChange change = entry.getValue();
            TextFlow expected = reapply ? change.before : change.after;
            TextFlow target = reapply ? change.after : change.before;
            if (sameFlow(live, target)) continue;
            if (!sameFlow(live, expected)) {
                return new AiEditApplyResult(AiEditState.CONFLICT, 0, 1);
            }
            toChange++;
        }
        if (toChange == 0) {
            return new AiEditApplyResult(aiEditState(record), 0, 0);
        }

        pushUndoSnapshot();
        for (Map.Entry<String, AiFlowChange> entry : record.changes.entrySet()) {
            AiFlowChange change = entry.getValue();
            TextFlow target = reapply ? change.after : change.before;
            if (target == null) textFlows.remove(entry.getKey());
            else textFlows.put(entry.getKey(), target.copy());
        }
        rebuildAllFlows();
        if (reapply) {
            if (record.afterPageCount > pageCount) pageCount = record.afterPageCount;
        } else {
            retractUnusedAiTailPages(record);
        }
        clearSelectionInternal();
        clampViewport(false);
        invalidate();
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        dispatchViewportState(reapply ? getContext().getString(R.string.canvas_undo_ai) : getContext().getString(R.string.canvas_undo_ai_reverted));
        notifyDocumentChanged();
        return new AiEditApplyResult(aiEditState(record), toChange, 0);
    }

    private void retractUnusedAiTailPages(AiEditRecord record) {
        if (record.beforePageCount < 1 || record.afterPageCount <= record.beforePageCount
                || pageCount != record.afterPageCount
                || record.pageEditSerialAtCapture != explicitPageEditSerial) return;
        int minimum = Math.max(Math.max(1, pdfPageCount), record.beforePageCount);
        while (pageCount > minimum && pageIsEmpty(pageCount - 1)) pageCount--;
    }

    private boolean pageIsEmpty(int pageIndex) {
        float top = pageTop(pageIndex);
        float bottom = top + pageHeight;
        for (InkStroke stroke : strokes) {
            if (stroke.points.isEmpty()) continue;
            RectF bounds = strokeBounds(stroke, true);
            if (bounds.bottom >= top && bounds.top <= bottom) return false;
        }
        for (NoteImage image : images) if (image.page == pageIndex) return false;
        for (NoteTextBox box : textBoxes) if (box.pageIndex == pageIndex) return false;
        return true;
    }

    private static boolean sameFlow(TextFlow left, TextFlow right) {
        if (left == right) return true;
        if (left == null || right == null) return false;
        return left.id.equals(right.id) && left.format == right.format
                && left.source.equals(right.source)
                && Double.compare(left.fontSizeSp64, right.fontSizeSp64) == 0
                && Double.compare(left.lineHeight64, right.lineHeight64) == 0
                && Double.compare(left.width64, right.width64) == 0
                && left.anchorPageIndex == right.anchorPageIndex
                && Double.compare(left.anchorXInPage64, right.anchorXInPage64) == 0
                && Double.compare(left.anchorYInPage64, right.anchorYInPage64) == 0
                && (left.agentResult == null ? right.agentResult == null
                    : left.agentResult.sameMetadata(right.agentResult));
    }

    private boolean hasNewObstacleInAiTarget(AiEditRecord record) {
        if (record.afterSnapshot == null) return false;
        List<RectF> targets = new ArrayList<>();
        for (NoteTextBox fragment : record.afterSnapshot.fragments) {
            AiFlowChange change = record.changes.get(fragment.flowId);
            if (change != null && change.after != null) {
                targets.add(new RectF(fragment.x, fragment.y,
                        fragment.x + fragment.width, fragment.y + fragment.height));
            }
        }
        if (targets.isEmpty()) return false;
        for (InkStroke stroke : strokes) {
            if (!intersectsAny(strokeBounds(stroke, true), targets)) continue;
            InkStroke baseline = record.baselineStrokes.get(stroke.id);
            if (baseline != stroke && !sameStrokeGeometry(baseline, stroke)) return true;
        }
        for (NoteImage image : images) {
            RectF bounds = new RectF(image.x, pageTop(image.page) + image.y,
                    image.x + image.width, pageTop(image.page) + image.y + image.height);
            if (!intersectsAny(bounds, targets)) continue;
            if (!imageGeometry(image).equals(
                    record.baselineImages.get(image.id))) return true;
        }
        for (NoteTextBox fragment : textBoxes) {
            if (record.changes.containsKey(fragment.flowId)) continue;
            RectF bounds = new RectF(fragment.x, fragment.y,
                    fragment.x + fragment.width, fragment.y + fragment.height);
            if (!intersectsAny(bounds, targets)) continue;
            if (!sameFlow(textFlows.get(fragment.flowId),
                    record.afterSnapshot.flows.get(fragment.flowId))) return true;
        }
        return false;
    }

    private void refreshAiObstacleBaseline(AiEditRecord record) {
        record.baselineStrokes.clear();
        record.baselineImages.clear();
        for (InkStroke stroke : strokes) {
            // Completed strokes use copy-on-write for every geometry mutation,
            // so object identity is a compact immutable version marker. This
            // avoids serialising every point twice for each model tool round.
            record.baselineStrokes.put(stroke.id, stroke);
        }
        for (NoteImage image : images) {
            record.baselineImages.put(image.id, imageGeometry(image));
        }
    }

    void refreshAiEditFootprint(AiEditRecord record) {
        if (record == null || record.afterSnapshot == null || !authorsMatchAfter(record)) return;
        List<NoteTextBox> current = new ArrayList<>();
        for (NoteTextBox fragment : textBoxes) {
            if (record.changes.containsKey(fragment.flowId)) current.add(fragment.copy());
        }
        if (record.pageEditSerialAtCapture == explicitPageEditSerial) {
            int targetPages = record.beforePageCount;
            for (NoteTextBox fragment : current) {
                targetPages = Math.max(targetPages, fragment.pageIndex + 1);
            }
            record.afterPageCount = Math.max(record.afterPageCount, targetPages);
        }
        record.afterSnapshot = new AiEditSnapshot(record.afterSnapshot.flows,
                current, record.afterPageCount, record.pageEditSerialAtCapture,
                record.pageTopologySerialAtCapture);
    }

    private boolean authorsMatchAfter(AiEditRecord record) {
        for (Map.Entry<String, AiFlowChange> entry : record.changes.entrySet()) {
            if (!sameFlow(textFlows.get(entry.getKey()), entry.getValue().after)) return false;
        }
        return true;
    }

    private List<RectF> aiTargetRegions(AiEditRecord record) {
        List<RectF> targets = new ArrayList<>();
        if (record == null || record.afterSnapshot == null) return targets;
        for (NoteTextBox fragment : record.afterSnapshot.fragments) {
            AiFlowChange change = record.changes.get(fragment.flowId);
            if (change != null && change.after != null) {
                targets.add(new RectF(fragment.x, fragment.y,
                        fragment.x + fragment.width, fragment.y + fragment.height));
            }
        }
        return targets;
    }

    private static boolean intersectsAny(RectF bounds, List<RectF> targets) {
        if (bounds == null || bounds.isEmpty()) return false;
        for (RectF target : targets) if (RectF.intersects(bounds, target)) return true;
        return false;
    }

    private static String imageGeometry(NoteImage image) {
        return image.id + ':' + image.page + ':' + Double.toString(image.x64) + ':'
                + Double.toString(image.y64) + ':' + Double.toString(image.width64) + ':'
                + Double.toString(image.height64);
    }

    private static boolean sameStrokeGeometry(InkStroke left, InkStroke right) {
        if (left == null || right == null || left.color != right.color
                || Double.compare(left.baseWidth64, right.baseWidth64) != 0
                || left.highlighter != right.highlighter
                || left.points.size() != right.points.size()) return false;
        for (int index = 0; index < left.points.size(); index++) {
            InkPoint a = left.points.get(index);
            InkPoint b = right.points.get(index);
            if (Double.compare(a.x64, b.x64) != 0 || Double.compare(a.y64, b.y64) != 0
                    || Double.compare(a.pressure64, b.pressure64) != 0) return false;
        }
        return true;
    }

    boolean locateAiEdit(AiEditRecord record) {
        if (record == null) return false;
        for (String flowId : record.changes.keySet()) {
            for (NoteTextBox fragment : textBoxes) {
                if (flowId.equals(fragment.flowId)) {
                    ensurePageGeometry();
                    viewportPanX = getWidth() / 2f
                            - (fragment.x + fragment.width / 2f) * viewportScale;
                    viewportPanY = dp(72) - fragment.y * viewportScale;
                    navigationRawPanY = viewportPanY;
                    clampViewport(false);
                    invalidate();
                    dispatchViewportState(getContext().getString(R.string.canvas_ai_change_page, fragment.pageIndex + 1));
                    return true;
                }
            }
        }
        return false;
    }

    boolean hasAiEditTarget(AiEditRecord record) {
        if (record == null) return false;
        for (NoteTextBox fragment : textBoxes) {
            if (record.changes.containsKey(fragment.flowId)) return true;
        }
        return false;
    }

    int undoDepthForTest() { return undoStack.size(); }

    boolean isUserInteractionActive() {
        return activePointerId != MotionEvent.INVALID_POINTER_ID || navigationGesture;
    }

    boolean canUndo() {
        return !undoStack.isEmpty();
    }

    boolean canRedo() {
        return !redoStack.isEmpty();
    }

    void undo() {
        if (activePointerId != MotionEvent.INVALID_POINTER_ID || undoStack.isEmpty()) {
            return;
        }
        pushBounded(redoStack, snapshotDocument());
        continuousAiUndoOwner = null;
        explicitPageEditSerial += 1;
        restoreSnapshot(undoStack.pop());
        clearSelectionInternal();
        rebuildInkBitmap();
        clampViewport(false);
        dispatchStats(0, getContext().getString(R.string.canvas_undo));
        dispatchSelectionState();
        dispatchTextBoxesChanged();
        dispatchViewportState(getContext().getString(R.string.canvas_undo));
        notifyDocumentChanged();
    }

    void redo() {
        if (activePointerId != MotionEvent.INVALID_POINTER_ID || redoStack.isEmpty()) {
            return;
        }
        pushBounded(undoStack, snapshotDocument());
        continuousAiUndoOwner = null;
        explicitPageEditSerial += 1;
        restoreSnapshot(redoStack.pop());
        clearSelectionInternal();
        rebuildInkBitmap();
        clampViewport(false);
        dispatchStats(0, getContext().getString(R.string.canvas_redo));
        dispatchSelectionState();
        dispatchTextBoxesChanged();
        dispatchViewportState(getContext().getString(R.string.canvas_redo));
        notifyDocumentChanged();
    }

    void clearAll() {
        if (activePointerId != MotionEvent.INVALID_POINTER_ID ||
                (strokes.isEmpty() && textBoxes.isEmpty() && images.isEmpty())) {
            return;
        }
        pushUndoSnapshot();
        strokes.clear();
        textBoxes.clear();
        textFlows.clear();
        pointCount = 0;
        images.clear();
        clearSelectionInternal();
        clearInkBitmap();
        invalidate();
        dispatchStats(0, getContext().getString(R.string.canvas_clear));
        dispatchSelectionState();
        dispatchTextBoxesChanged();
        notifyDocumentChanged();
    }

    void deleteSelection() {
        if (activePointerId != MotionEvent.INVALID_POINTER_ID || !hasMovableSelection()) {
            return;
        }
        pushUndoSnapshot();
        strokes.removeAll(selectedStrokes);
        images.removeAll(selectedImages);
        recountPoints();
        clearSelectionInternal();
        rebuildInkBitmap();
        dispatchStats(0, getContext().getString(R.string.canvas_delete_strokes));
        dispatchSelectionState();
        notifyDocumentChanged();
    }

    void duplicateSelection() {
        if (activePointerId != MotionEvent.INVALID_POINTER_ID || !hasMovableSelection()) {
            return;
        }
        pushUndoSnapshot();
        float offset = dp(18);
        RectF bounds = selectionBounds(false);
        int pageIndex = pageIndexForWorldY(bounds.centerY());
        float pageTop = pageTop(pageIndex);
        if (bounds.right + offset > pageWidth || bounds.bottom + offset > pageTop + pageHeight) {
            offset = -dp(18);
        }
        List<InkStroke> copies = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (InkStroke stroke : selectedStrokes) {
            strokeSerial += 1;
            InkStroke copy = stroke.copyWithId("stroke-copy-" + now + '-' + strokeSerial);
            copy.translate(offset, offset);
            copies.add(copy);
        }
        strokes.addAll(copies);
        selectedStrokes.clear();
        selectedStrokes.addAll(copies);
        List<NoteImage> imageCopies = new ArrayList<>();
        for (NoteImage image : selectedImages) {
            NoteImage copy = image.copy(true);
            copy.setGeometry(Math.max(0d, Math.min(pageWidth64 - copy.width64,
                            copy.x64 + offset)),
                    Math.max(0d, Math.min(pageHeight64 - copy.height64,
                            copy.y64 + offset)), copy.width64, copy.height64);
            imageCopies.add(copy);
        }
        images.addAll(imageCopies);
        selectedImages.clear();
        selectedImages.addAll(imageCopies);
        for (PointF point : selectionMaskPoints) {
            point.offset(offset, offset);
        }
        for (PointF point : aiSelectionMaskPoints) {
            point.offset(offset, offset);
        }
        bumpAiSelectionRevision();
        recountPoints();
        rebuildInkBitmap();
        dispatchStats(0, getContext().getString(R.string.canvas_copy_selection));
        dispatchSelectionState();
        notifyDocumentChanged();
    }

    void cancelSelection() {
        lassoPoints.clear();
        movingSelection = false;
        clearSelectionInternal();
        invalidate();
        dispatchStats(0, toolStatus(selectedTool));
        dispatchSelectionState();
    }

    private int newMarkdownProfileVersion(NoteTextBox.Format format) {
        NoteTextBox.Format effective = format == null ? NoteTextBox.Format.MARKDOWN : format;
        return effective == NoteTextBox.Format.MARKDOWN && noteSchemaVersion >= 10 ? 2 : 1;
    }

    int defaultMarkdownProfileVersion() { return noteSchemaVersion >= 10 ? 2 : 1; }

    JSONObject toJsonDocument() throws JSONException {
        return toJsonDocument("note-current", "未命名笔记");
    }

    JSONObject toJsonDocument(String noteId, String title) throws JSONException {
        ensurePageGeometry();
        JSONObject document = new JSONObject();
        boolean hasAgentResult = false;
        for (TextFlow flow : textFlows.values()) if (flow.agentResult != null) { hasAgentResult = true; break; }
        int schemaVersion = noteSchemaVersion;
        if (hasAgentResult) schemaVersion = Math.max(schemaVersion, 9);
        for (TextFlow flow : textFlows.values()) {
            if (flow.effectiveMarkdownProfileVersion() == 2) schemaVersion = Math.max(schemaVersion,10);
        }
        noteSchemaVersion = schemaVersion;
        document.put("schemaVersion", schemaVersion);
        if (pdfPageCount > 0) document.put("pdfPageCount", pdfPageCount);
        document.put("id", noteId);
        document.put("title", title);
        document.put("updatedAt", System.currentTimeMillis());
        if (viewportCenterDirty) {
            viewportCenterX64 = screenToWorldX(getWidth() / 2f);
            viewportCenterY64 = screenToWorldY(getHeight() / 2f);
            viewportCenterDirty = false;
        }
        document.put("canvasWidth", pageWidth64);
        document.put("canvasHeight", pageHeight64);
        document.put("pageWidth", pageWidth64);
        document.put("pageHeight", pageHeight64);
        document.put("pageGap", pageGap64);
        document.put("pageCount", pageCount);
        document.put("authorPageEditSerial", explicitPageEditSerial);
        document.put("authorPageTopologySerial", pageTopologySerial);
        document.put("viewportScale", viewportScale64);
        document.put("viewportZoom", viewportScale64 / Math.max(0.001f, fittedPageScale()));
        document.put("viewportCenterX", viewportCenterX64);
        document.put("viewportCenterY", viewportCenterY64);
        JSONArray strokeArray = new JSONArray();
        for (InkStroke stroke : strokes) {
            strokeArray.put(stroke.toJson());
        }
        document.put("strokes", strokeArray);
        // schemaVersion 5 stores flows only. Fragments are derived, so writing
        // them would duplicate the full source once per page — the file-size and
        // memory blowup that schemaVersion 4 had on long answers.
        JSONArray flowArray = new JSONArray();
        for (TextFlow flow : textFlows.values()) {
            flowArray.put(flow.toJson());
        }
        document.put("textFlows", flowArray);
        document.put("pageStyle", pageStyle.toJson());
        JSONArray imageArray = new JSONArray();
        for (NoteImage image : images) imageArray.put(image.toJson());
        document.put("images", imageArray);
        // Kept as an empty array so a reader expecting schema 3/4 fails its own
        // validation cleanly rather than hitting a missing key.
        document.put("textBoxes", new JSONArray());
        return document;
    }

    /**
     * Digest of author-controlled note content used to bind resumable AI context.
     * Viewport, save time, derived fragments and derived overflow page count are
     * deliberately absent. Explicit page edits have their own persisted serial.
     * This is called only at load/send/AI-commit boundaries, never per ink point.
     */
    String aiConversationFingerprint() {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digestPart(digest, "padnote-author-v1");
            digestPart(digest, Double.toString(pageWidth64));
            digestPart(digest, Double.toString(pageHeight64));
            digestPart(digest, Double.toString(pageGap64));
            digestPart(digest, Long.toString(explicitPageEditSerial));
            digestPart(digest, pageStyle.paper.storageValue());
            digestPart(digest, pageStyle.ratio.storageValue());
            digestPart(digest, Boolean.toString(pageStyle.landscape));
            for (InkStroke stroke : strokes) {
                digestPart(digest, stroke.id);
                digestPart(digest, Integer.toString(stroke.color));
                digestPart(digest, Double.toString(stroke.baseWidth64));
                digestPart(digest, stroke.createdAtValue.toString());
                digestPart(digest, Boolean.toString(stroke.highlighter));
                for (InkPoint point : stroke.points) {
                    digestPart(digest, Double.toString(point.x64));
                    digestPart(digest, Double.toString(point.y64));
                    digestPart(digest, point.timestampValue.toString());
                    digestPart(digest, Double.toString(point.pressure64));
                }
            }
            for (TextFlow flow : textFlows.values()) {
                digestPart(digest, flow.id);
                digestPart(digest, flow.format.storageValue());
                digestPart(digest, flow.source);
                digestPart(digest, Double.toString(flow.fontSizeSp64));
                digestPart(digest, Double.toString(flow.lineHeight64));
                digestPart(digest, Double.toString(flow.width64));
                digestPart(digest, Integer.toString(flow.anchorPageIndex));
                digestPart(digest, Double.toString(flow.anchorXInPage64));
                digestPart(digest, Double.toString(flow.anchorYInPage64));
            }
            for (NoteImage image : images) {
                digestPart(digest, image.id);
                digestPart(digest, image.png);
                digestPart(digest, Integer.toString(image.page));
                digestPart(digest, Double.toString(image.x64));
                digestPart(digest, Double.toString(image.y64));
                digestPart(digest, Double.toString(image.width64));
                digestPart(digest, Double.toString(image.height64));
            }
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest.digest()) {
                result.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
            }
            return result.toString();
        } catch (Exception impossible) {
            throw new IllegalStateException("无法计算笔记内容摘要", impossible);
        }
    }

    String aiEditReceiptDigest(AiEditRecord record) {
        if (record == null || !record.hasChanges()) return "";
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digestPart(digest, "padnote-ai-edit-receipt-v1");
            List<String> ids = new ArrayList<>(record.changes.keySet());
            Collections.sort(ids);
            for (String id : ids) {
                AiFlowChange change = record.changes.get(id);
                digestPart(digest, id);
                digestPart(digest, change == null || change.before == null
                        ? "absent" : change.before.toJson().toString());
                digestPart(digest, change == null || change.after == null
                        ? "absent" : change.after.toJson().toString());
            }
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest.digest()) {
                result.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
            }
            return result.toString();
        } catch (Exception error) {
            return "";
        }
    }

    JSONObject serializeAiEditRecord(AiEditRecord record) throws JSONException {
        if (record == null || !record.hasChanges() || record.afterSnapshot == null) {
            throw new JSONException("AI 修改凭据为空");
        }
        refreshAiEditFootprint(record);
        JSONObject receipt = new JSONObject().put("schemaVersion", 1)
                .put("ownerId", record.ownerId)
                .put("beforePageCount", record.beforePageCount)
                .put("afterPageCount", record.afterPageCount)
                .put("authorPageEditSerial", record.pageEditSerialAtCapture)
                .put("authorPageTopologySerial", record.pageTopologySerialAtCapture)
                .put("pageWidth", pageWidth).put("pageHeight", pageHeight)
                .put("pageGap", pageGap);
        JSONArray changes = new JSONArray();
        for (Map.Entry<String, AiFlowChange> entry : record.changes.entrySet()) {
            AiFlowChange change = entry.getValue();
            JSONObject value = new JSONObject().put("id", entry.getKey());
            if (change.before != null) value.put("before", change.before.toJson());
            if (change.after != null) value.put("after", change.after.toJson());
            changes.put(value);
        }
        receipt.put("changes", changes);
        JSONArray fragments = new JSONArray();
        for (NoteTextBox fragment : record.afterSnapshot.fragments) {
            if (!record.changes.containsKey(fragment.flowId)) continue;
            fragments.put(new JSONObject().put("flowId", fragment.flowId)
                    .put("pageIndex", fragment.pageIndex).put("x", fragment.x)
                    .put("y", fragment.y).put("width", fragment.width)
                    .put("height", fragment.height));
        }
        receipt.put("fragments", fragments);
        List<RectF> targets = aiTargetRegions(record);
        JSONArray baselineStrokes = new JSONArray();
        for (InkStroke stroke : record.baselineStrokes.values()) {
            if (intersectsAny(strokeBounds(stroke, true), targets)) {
                baselineStrokes.put(stroke.toJson());
            }
        }
        receipt.put("baselineStrokes", baselineStrokes);
        JSONObject baselineImages = new JSONObject();
        for (Map.Entry<String, String> entry : record.baselineImages.entrySet()) {
            baselineImages.put(entry.getKey(), entry.getValue());
        }
        receipt.put("baselineImages", baselineImages);
        JSONArray baselineFlows = new JSONArray();
        for (Map.Entry<String, TextFlow> entry : record.afterSnapshot.flows.entrySet()) {
            if (record.changes.containsKey(entry.getKey())) continue;
            boolean intersects = false;
            for (NoteTextBox fragment : record.afterSnapshot.fragments) {
                if (entry.getKey().equals(fragment.flowId)
                        && intersectsAny(new RectF(fragment.x, fragment.y,
                        fragment.x + fragment.width, fragment.y + fragment.height), targets)) {
                    intersects = true;
                    break;
                }
            }
            if (intersects) baselineFlows.put(entry.getValue().toJson());
        }
        receipt.put("baselineFlows", baselineFlows);
        return AiConversationStore.sealEditReceipt(receipt);
    }

    AiEditRecord restoreAiEditRecord(JSONObject receipt) throws JSONException {
        if (receipt == null || receipt.optInt("schemaVersion", 0) != 1) return null;
        if (!AiConversationStore.hasValidEditReceiptDigest(receipt)) return null;
        AiEditRecord record = new AiEditRecord(receipt.getString("ownerId"));
        record.beforePageCount = receipt.getInt("beforePageCount");
        record.afterPageCount = receipt.getInt("afterPageCount");
        record.pageEditSerialAtCapture = receipt.getLong("authorPageEditSerial");
        record.pageTopologySerialAtCapture = receipt.getLong("authorPageTopologySerial");
        if (record.beforePageCount < 1 || record.afterPageCount < record.beforePageCount
                || record.afterPageCount > 500
                || record.pageTopologySerialAtCapture != pageTopologySerial
                || Float.compare(finiteReceipt(receipt, "pageWidth"), pageWidth) != 0
                || Float.compare(finiteReceipt(receipt, "pageHeight"), pageHeight) != 0
                || Float.compare(finiteReceipt(receipt, "pageGap"), pageGap) != 0) return null;
        JSONArray changes = receipt.getJSONArray("changes");
        if (changes.length() == 0 || changes.length() > 64) return null;
        Map<String, TextFlow> baselineFlows = new LinkedHashMap<>();
        for (int index = 0; index < changes.length(); index++) {
            JSONObject value = changes.getJSONObject(index);
            String id = value.getString("id");
            TextFlow before = value.has("before")
                    ? TextFlow.fromJson(value.getJSONObject("before")) : null;
            TextFlow after = value.has("after")
                    ? TextFlow.fromJson(value.getJSONObject("after")) : null;
            if (before == null && after == null) return null;
            if ((before != null && !id.equals(before.id))
                    || (after != null && !id.equals(after.id))
                    || record.changes.put(id, new AiFlowChange(before, after)) != null) return null;
            if (after != null) baselineFlows.put(id, after.copy());
        }
        JSONArray otherFlows = receipt.optJSONArray("baselineFlows");
        if (otherFlows != null) {
            for (int index = 0; index < otherFlows.length(); index++) {
                TextFlow flow = TextFlow.fromJson(otherFlows.getJSONObject(index));
                if (baselineFlows.put(flow.id, flow) != null) return null;
            }
        }
        List<NoteTextBox> fragments = new ArrayList<>();
        JSONArray fragmentValues = receipt.getJSONArray("fragments");
        for (int index = 0; index < fragmentValues.length(); index++) {
            JSONObject value = fragmentValues.getJSONObject(index);
            String flowId = value.getString("flowId");
            TextFlow flow = baselineFlows.get(flowId);
            if (flow == null) return null;
            int receiptPage = value.getInt("pageIndex");
            float receiptX = finiteReceipt(value, "x");
            float receiptY = finiteReceipt(value, "y");
            float receiptWidth = finiteReceipt(value, "width");
            float receiptHeight = finiteReceipt(value, "height");
            if (receiptPage < 0 || receiptPage >= record.afterPageCount
                    || receiptWidth <= 0 || receiptHeight <= 0
                    || receiptX + receiptWidth > pageWidth + 1
                    || receiptY < pageTop(receiptPage)
                    || receiptY + receiptHeight > pageTop(receiptPage) + pageHeight + 1) return null;
            fragments.add(new NoteTextBox("receipt-" + index, flowId, index,
                    fragmentValues.length(), flow.format, flow.source, flow.source,
                    flow.fontSizeSp, flow.lineHeight, receiptPage, receiptX, receiptY,
                    receiptWidth, receiptHeight, flow.effectiveMarkdownProfileVersion()));
        }
        record.afterSnapshot = new AiEditSnapshot(baselineFlows, fragments,
                record.afterPageCount, record.pageEditSerialAtCapture,
                record.pageTopologySerialAtCapture);
        JSONArray strokeValues = receipt.optJSONArray("baselineStrokes");
        if (strokeValues != null) {
            for (int index = 0; index < strokeValues.length(); index++) {
                InkStroke stroke = InkStroke.fromJson(strokeValues.getJSONObject(index));
                record.baselineStrokes.put(stroke.id, stroke);
            }
        }
        JSONObject imageValues = receipt.optJSONObject("baselineImages");
        if (imageValues != null) {
            java.util.Iterator<String> keys = imageValues.keys();
            while (keys.hasNext()) {
                String id = keys.next();
                record.baselineImages.put(id, imageValues.getString(id));
            }
        }
        AiEditState state = aiEditState(record);
        return state == AiEditState.APPLIED || state == AiEditState.UNDONE ? record : null;
    }

    private static float finiteReceipt(JSONObject json, String key) throws JSONException {
        float value = (float) json.getDouble(key);
        if (!Float.isFinite(value) || value < 0) throw new JSONException("AI 修改凭据位置无效");
        return value;
    }

    private static String sha256Text(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte item : bytes) {
                result.append(String.format(java.util.Locale.ROOT, "%02x", item & 0xff));
            }
            return result.toString();
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void digestPart(MessageDigest digest, String value) {
        digest.update((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
    }

    /** Fully parsed state which is not made visible until every object is valid. */
    private static final class ParsedDocument {
        int schemaVersion;
        int pdfPageCount;
        PdfBackground pdfBackground;
        double pageWidth64;
        double pageHeight64;
        double pageGap64;
        double viewportScale64;
        double viewportCenterX64;
        double viewportCenterY64;
        float pageWidth;
        float pageHeight;
        float pageGap;
        boolean pageGapInitialized;
        int pageCount;
        long authorPageEditSerial;
        long authorPageTopologySerial;
        float viewportScale;
        float viewportZoom;
        boolean restoreViewportCenter;
        float viewportCenterX;
        float viewportCenterY;
        PageStyle pageStyle;
        final List<InkStroke> strokes = new ArrayList<>();
        final List<NoteImage> images = new ArrayList<>();
        final Map<String, TextFlow> flows = new LinkedHashMap<>();

        void closeOnFailure() {
            if (pdfBackground != null) pdfBackground.close();
            for (NoteImage image : images) {
                if (image.bitmap != null && !image.bitmap.isRecycled()) image.bitmap.recycle();
            }
        }
    }

    void loadJsonDocument(JSONObject document) throws JSONException {
        finishPaperSourceHighlight.run();
        ParsedDocument parsed = new ParsedDocument();
        parsed.schemaVersion = NoteStore.schemaVersion(document);
        if (parsed.schemaVersion < 1 || parsed.schemaVersion > 11) {
            throw new JSONException("Unsupported PadNote schema version");
        }
        parsed.pdfPageCount = document.optInt("pdfPageCount", 0);
        parsed.pageWidth64 = positiveDocumentDouble(document.optDouble("pageWidth",
                document.optDouble("canvasWidth", 0)));
        parsed.pageHeight64 = positiveDocumentDouble(document.optDouble("pageHeight",
                document.optDouble("canvasHeight", 0)));
        parsed.pageGapInitialized = document.has("pageGap");
        parsed.pageGap64 = parsed.pageGapInitialized
                ? nonnegativeDocumentDouble(document.getDouble("pageGap")) : 0d;
        parsed.pageWidth = renderDocumentFloat(parsed.pageWidth64, "pageWidth");
        parsed.pageHeight = renderDocumentFloat(parsed.pageHeight64, "pageHeight");
        parsed.pageGap = renderDocumentFloat(parsed.pageGap64, "pageGap");
        parsed.pageCount = Math.max(1, Math.min(500, document.optInt("pageCount", 1)));
        parsed.authorPageEditSerial = document.optLong("authorPageEditSerial", 0);
        parsed.authorPageTopologySerial = document.optLong("authorPageTopologySerial", 0);
        if (parsed.authorPageEditSerial < 0
                || parsed.authorPageEditSerial > Long.MAX_VALUE - 1024
                || parsed.authorPageTopologySerial < 0
                || parsed.authorPageTopologySerial > Long.MAX_VALUE - 1024) {
            throw new JSONException("页面修订计数无效");
        }
        parsed.viewportScale64 = clampDocumentDouble(document.optDouble("viewportScale", 1),
                MIN_VIEWPORT_SCALE, MAX_VIEWPORT_SCALE);
        parsed.viewportScale = renderDocumentFloat(parsed.viewportScale64, "viewportScale");
        parsed.viewportZoom = positiveFloat(document.optDouble("viewportZoom", 0));
        parsed.restoreViewportCenter = document.has("viewportCenterX") &&
                document.has("viewportCenterY");
        parsed.viewportCenterX64 = finiteDocumentDouble(document.optDouble(
                "viewportCenterX", parsed.pageWidth64 / 2d), "视图位置无效");
        parsed.viewportCenterY64 = finiteDocumentDouble(document.optDouble(
                "viewportCenterY", parsed.pageHeight64 / 2d), "视图位置无效");
        parsed.viewportCenterX = renderDocumentFloat(parsed.viewportCenterX64, "viewportCenterX");
        parsed.viewportCenterY = renderDocumentFloat(parsed.viewportCenterY64, "viewportCenterY");
        parsed.pageStyle = parsed.schemaVersion >= 6
                ? PageStyle.fromJson(document.optJSONObject("pageStyle"))
                : PageStyle.legacyDefault();
        if (parsed.pdfPageCount < 0 || parsed.pdfPageCount > parsed.pageCount) {
            throw new JSONException("PDF 页数无效");
        }
        if (parsed.pdfPageCount > 0) {
            try {
                parsed.pdfBackground = new PdfBackground(
                        NoteStore.pdfFile(getContext(), document.getString("id")), this);
            } catch (Exception error) {
                throw new JSONException("无法打开 PDF 原文：" + error.getMessage());
            }
        }
        try {
            JSONArray imageArray = document.optJSONArray("images");
            if (imageArray != null) {
                long pixels = 0;
                long encoded = 0;
                for (int index = 0; index < imageArray.length(); index++) {
                    NoteImage image = NoteImage.fromJson(imageArray.getJSONObject(index));
                    if (image.page < 0 || image.page >= parsed.pageCount ||
                            image.width64 <= 0 || image.height64 <= 0 ||
                            image.x64 + image.width64 > parsed.pageWidth64 + 1d ||
                            image.y64 + image.height64 > parsed.pageHeight64 + 1d) {
                        if (!image.bitmap.isRecycled()) image.bitmap.recycle();
                        throw new JSONException("图片超出页面范围");
                    }
                    pixels += (long) image.bitmap.getWidth() * image.bitmap.getHeight();
                    encoded += image.png.length();
                    if (pixels > NoteImage.MAX_DOCUMENT_PIXELS ||
                            encoded > NoteImage.MAX_DOCUMENT_ENCODED) {
                        if (!image.bitmap.isRecycled()) image.bitmap.recycle();
                        throw new JSONException("本笔记图片已达容量上限");
                    }
                    parsed.images.add(image);
                }
            }
            JSONArray strokeArray = document.getJSONArray("strokes");
            for (int index = 0; index < strokeArray.length(); index++) {
                parsed.strokes.add(InkStroke.fromJson(strokeArray.getJSONObject(index)));
            }
            if (parsed.schemaVersion >= 5) {
                JSONArray flowArray = document.optJSONArray("textFlows");
                if (flowArray != null) {
                    boolean hasAgentResult = false;
                    for (int index = 0; index < flowArray.length(); index++) {
                        TextFlow flow = TextFlow.fromJson(flowArray.getJSONObject(index));
                        hasAgentResult |= flow.agentResult != null;
                        if (flow.anchorPageIndex >= parsed.pageCount ||
                                parsed.flows.put(flow.id, flow) != null) {
                            throw new JSONException("文字流页码或 ID 无效");
                        }
                    }
                    if (hasAgentResult && parsed.schemaVersion != 9 && parsed.schemaVersion != 10
                            && parsed.schemaVersion != 11) {
                        throw new JSONException("Agent provenance schema mismatch");
                    }
                    if (parsed.schemaVersion < 10) {
                        for (int i = 0; i < flowArray.length(); i++) {
                            if (flowArray.getJSONObject(i).has("markdownProfileVersion"))
                                throw new JSONException("Markdown profile requires schema 10");
                        }
                    }
                } else if (parsed.schemaVersion == 9 || parsed.schemaVersion == 10 || parsed.schemaVersion == 11) {
                    throw new JSONException("Agent provenance schema mismatch");
                }
            } else {
                migrateLegacyTextBoxes(document.optJSONArray("textBoxes"), parsed.flows,
                        parsed.pageHeight, parsed.pageGap);
            }
        } catch (JSONException | RuntimeException error) {
            parsed.closeOnFailure();
            if (error instanceof JSONException) throw (JSONException) error;
            throw new JSONException("笔记对象无效：" + error.getMessage());
        }

        // Commit only after the complete document and its PDF resource are readable.
        PdfBackground oldBackground = pdfBackground;
        pdfBackground = parsed.pdfBackground;
        pdfPageCount = parsed.pdfPageCount;
        pageWidth64 = parsed.pageWidth64;
        pageHeight64 = parsed.pageHeight64;
        pageGap64 = parsed.pageGap64;
        pageGapInitialized = parsed.pageGapInitialized;
        viewportScale64 = parsed.viewportScale64;
        viewportCenterX64 = parsed.viewportCenterX64;
        viewportCenterY64 = parsed.viewportCenterY64;
        viewportCenterDirty = false;
        pageWidth = parsed.pageWidth;
        pageHeight = parsed.pageHeight;
        pageGap = parsed.pageGap;
        pageCount = parsed.pageCount;
        documentGeneration++;
        noteSchemaVersion = parsed.schemaVersion;
        viewportScale = parsed.viewportScale;
        restoredViewportZoom = parsed.viewportZoom;
        restoreViewportCenter = parsed.restoreViewportCenter;
        restoredViewportCenterX = parsed.viewportCenterX;
        restoredViewportCenterY = parsed.viewportCenterY;
        pageStyle = parsed.pageStyle;
        strokes.clear();
        strokes.addAll(parsed.strokes);
        images.clear();
        images.addAll(parsed.images);
        textBoxes.clear();
        textFlows.clear();
        textFlows.putAll(parsed.flows);
        aiSelectedTextFragmentIds.clear();
        aiSelectionMaskPoints.clear();
        bumpAiSelectionRevision();
        selectedStrokes.clear();
        selectedImages.clear();
        lassoPoints.clear();
        selectionMaskPoints.clear();
        undoStack.clear();
        redoStack.clear();
        placeholderUndoOwners.clear();
        continuousAiUndoOwner = null;
        aiUndoTransactionOwner = null;
        pendingAiUndoSnapshot = null;
        undoTransactionDepth = 0;
        explicitPageEditSerial = parsed.authorPageEditSerial;
        pageTopologySerial = parsed.authorPageTopologySerial;
        viewportInitialized = false;
        viewportRevision = 0;
        sidecarViewportRestorePending = false;
        if (oldBackground != null) oldBackground.close();

        recountPoints();
        ensurePageGeometry();
        initializeViewportIfReady(parsed.schemaVersion == 1);
        rebuildAllFlows();
        rebuildInkBitmap();
        dispatchStats(0, getContext().getString(R.string.canvas_restored));
        dispatchSelectionState();
        dispatchTextBoxesChanged();
        dispatchViewportState(getContext().getString(parsed.schemaVersion == 1 ? R.string.canvas_legacy_upgraded : R.string.canvas_position_restored));
    }

    private static double finiteDocumentDouble(double value, String message) throws JSONException {
        if (!Double.isFinite(value)) throw new JSONException(message);
        return value;
    }

    private static double positiveDocumentDouble(double value) throws JSONException {
        return Double.isFinite(value) && value > 0d ? value : 0d;
    }

    private static double nonnegativeDocumentDouble(double value) throws JSONException {
        if (!Double.isFinite(value) || value < 0d) return 0d;
        return value; // preserves the sign bit of an explicit -0.0
    }

    private static double clampDocumentDouble(double value, double minimum, double maximum) throws JSONException {
        if (!Double.isFinite(value)) throw new JSONException("视图缩放无效");
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static float renderDocumentFloat(double value, String field) throws JSONException {
        try { return PersistedGeometry.renderFloat(value); }
        catch (IllegalArgumentException error) { throw new JSONException(field + " 超出渲染范围"); }
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (width <= 0 || height <= 0) {
            return;
        }
        boolean hadViewport = viewportInitialized && oldWidth > 0 && oldHeight > 0;
        ensurePageGeometry();
        initializeViewportIfReady(false);
        clampViewport(false);
        if (hadViewport && (width != oldWidth || height != oldHeight)) {
            noteViewportMutation();
        }
        invalidate();
        dispatchViewportState(getContext().getString(R.string.canvas_pan_zoom));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        ensurePageGeometry();
        refreshInkCacheIfNeeded();
        canvas.drawColor(WORKSPACE_COLOR);
        canvas.save();
        canvas.translate(viewportPanX, viewportPanY);
        canvas.scale(viewportScale, viewportScale);

        float shadowOffset = dp(3) / viewportScale;
        float guideGap = dp(32);
        int firstVisiblePage = pageIndexForWorldY(screenToWorldY(0));
        int lastVisiblePage = pageIndexForWorldY(screenToWorldY(getHeight()));
        for (int pageIndex = firstVisiblePage; pageIndex <= lastVisiblePage; pageIndex++) {
            float top = pageTop(pageIndex);
            canvas.drawRect(shadowOffset, top + shadowOffset,
                    pageWidth + shadowOffset, top + pageHeight + shadowOffset, pageShadowPaint);
            canvas.drawRect(0, top, pageWidth, top + pageHeight, pagePaint);
            drawPaperRuling(canvas, top, guideGap);
            if (pdfBackground != null) {
                pdfPageBounds.set(0, top, pageWidth, top + pageHeight);
                pdfBackground.draw(canvas, pageIndex, pdfPageBounds, false);
            }
            canvas.drawText((pageIndex + 1) + " / " + pageCount,
                    pageWidth - dp(14), top + pageHeight - dp(12), pageNumberPaint);
            drawImages(canvas, pageIndex);
        }

        if (bottomPullDistance > 0) {
            float previewTop = pageTop(pageCount);
            canvas.drawRect(shadowOffset, previewTop + shadowOffset,
                    pageWidth + shadowOffset, previewTop + pageHeight + shadowOffset,
                    pageShadowPaint);
            canvas.drawRect(0, previewTop, pageWidth, previewTop + pageHeight, pagePaint);
            drawPaperRuling(canvas, previewTop, guideGap);
            float borderInset = dp(1.5f) / Math.max(0.001f, viewportScale);
            previewPageBorderPaint.setStrokeWidth(dp(1.5f) /
                    Math.max(0.001f, viewportScale));
            canvas.drawRect(borderInset, previewTop + borderInset,
                    pageWidth - borderInset, previewTop + pageHeight - borderInset,
                    previewPageBorderPaint);
            canvas.drawText(getContext().getString(R.string.canvas_preview_page, pageCount + 1),
                    pageWidth / 2f, previewTop + dp(22), previewPageLabelPaint);
        }

        // Finished ink and the current stroke are appended to the screen-space
        // cache. A frame therefore costs one bitmap blit instead of replaying the
        // entire current stroke from its first sample.
        if (inkCache != null) {
            // The cache holds screen-space pixels, so drop the world transform to
            // blit it 1:1, then restore it for the live stroke and overlays.
            canvas.restore();
            canvas.drawBitmap(inkCache, 0f, 0f, inkCachePaint);
            canvas.save();
            canvas.translate(viewportPanX, viewportPanY);
            canvas.scale(viewportScale, viewportScale);
        } else {
            // No cache (allocation failed): correctness over speed.
            for (InkStroke stroke : strokes) {
                if (stroke.points.isEmpty()) {
                    continue;
                }
                int strokePage = pageIndexForWorldY(stroke.points.get(0).y);
                if (strokePage < firstVisiblePage || strokePage > lastVisiblePage) {
                    continue;
                }
                float strokePageTop = pageTop(strokePage);
                canvas.save();
                canvas.clipRect(0, strokePageTop, pageWidth, strokePageTop + pageHeight);
                drawStrokeOnCanvas(canvas, renderPaint, stroke);
                canvas.restore();
            }
        }
        if (inkCache != null && currentStroke != null
                && (currentStroke.highlighter || activeGestureTool == Tool.SHAPE)) {
            canvas.save();
            float top = pageTop(activeGesturePageIndex);
            canvas.clipRect(0, top, pageWidth, top + pageHeight);
            drawStrokeOnCanvas(canvas, renderPaint, currentStroke);
            canvas.restore();
        }
        if (paperSourceHighlight != null) {
            RectF highlight = new RectF(paperSourceHighlight);
            float pad = dp(6) / viewportScale;
            highlight.inset(-pad, -pad);
            paperSourcePaint.setStyle(Paint.Style.FILL);
            paperSourcePaint.setColor(0x2246a48d);
            canvas.drawRoundRect(highlight, pad, pad, paperSourcePaint);
            paperSourcePaint.setStyle(Paint.Style.STROKE);
            paperSourcePaint.setStrokeWidth(dp(2) / viewportScale);
            paperSourcePaint.setColor(0xff287d6b);
            canvas.drawRoundRect(highlight, pad, pad, paperSourcePaint);
        }
        drawSelectionOverlay(canvas);
        drawLassoOverlay(canvas);
        drawDragPreview(canvas);
        if (showEraserCursor) {
            canvas.drawCircle(lastGestureX, lastGestureY, eraserRadius, eraserCursorPaint);
        }
        canvas.restore();
        drawBottomPullIndicator(canvas);
    }

    /**
     * Draws the translucent outline of where each fragment will land once the
     * drag is released. The fragment under the finger keeps following the touch,
     * so this is what tells the user the content will be re-flowed elsewhere.
     */
    private void drawDragPreview(Canvas canvas) {
        if (dragPreviewFlowId == null || dragPreviewRects.isEmpty()) {
            return;
        }
        float radius = dp(10);
        for (RectF rect : dragPreviewRects) {
            canvas.drawRoundRect(rect, radius, radius, dragPreviewFillPaint);
            canvas.drawRoundRect(rect, radius, radius, dragPreviewStrokePaint);
        }
        RectF first = dragPreviewRects.get(0);
        String label = dragPreviewRects.size() > 1
                ? getContext().getString(R.string.canvas_preview_page_start, dragPreviewPageLabel, dragPreviewRects.size())
                : getContext().getString(R.string.canvas_page_number, dragPreviewPageLabel);
        canvas.drawText(label, first.left + dp(8), first.top - dp(6), dragPreviewLabelPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        final int action = event.getActionMasked();
        final int actionIndex = event.getActionIndex();

        if (action == MotionEvent.ACTION_DOWN && textPlacementPolicy.current() != null) {
            cancelPendingTextPlacement();
        }

        TextPlacementPolicy.Placement pendingPlacement = textPlacementPolicy.current();
        if (pendingPlacement != null) {
            if (action == MotionEvent.ACTION_MOVE) {
                int pointerIndex = event.findPointerIndex(pendingPlacement.pointerId);
                if (pointerIndex < 0) {
                    cancelPendingTextPlacement();
                    return true;
                }
                float slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                for (int historyIndex = 0; historyIndex < event.getHistorySize(); historyIndex++) {
                    if (textPlacementPolicy.cancelIfMoved(pendingPlacement.pointerId,
                            event.getHistoricalX(pointerIndex, historyIndex),
                            event.getHistoricalY(pointerIndex, historyIndex), slop)) {
                        resetPendingPointerState(pendingPlacement.pointerId);
                        return true;
                    }
                }
                if (textPlacementPolicy.cancelIfMoved(pendingPlacement.pointerId,
                        event.getX(pointerIndex), event.getY(pointerIndex), slop)) {
                    resetPendingPointerState(pendingPlacement.pointerId);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                cancelPendingTextPlacement();
                return true;
            }
            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                TextPlacementPolicy.Placement canceled = textPlacementPolicy.cancel();
                if (canceled != null) resetPendingPointerState(canceled.pointerId);
                if (canceled != null && canceled.toolType == MotionEvent.TOOL_TYPE_FINGER &&
                        isPureFingerNavigationEvent(event)) {
                    beginNavigation(event, -1);
                } else if (selectedTool == Tool.TEXT &&
                        event.getToolType(actionIndex) == MotionEvent.TOOL_TYPE_ERASER) {
                    // Preserve the physical eraser's existing priority in mixed streams.
                    beginEditingPointer(event, actionIndex);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_POINTER_UP) {
                cancelPendingTextPlacement();
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                float slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                boolean moved = textPlacementPolicy.cancelIfMoved(pendingPlacement.pointerId,
                        event.getX(actionIndex), event.getY(actionIndex), slop);
                TextPlacementPolicy.Placement placement = moved ? null :
                        textPlacementPolicy.takeForUp(event.getPointerId(actionIndex));
                if (moved) textPlacementPolicy.cancel();
                resetPendingPointerState(pendingPlacement.pointerId);
                if (placement != null) {
                    // Clear state before the callback: it may synchronously create
                    // the inline editor or change the active tool.
                    if (listener != null) {
                        listener.onTextInsertRequested(placement.worldX, placement.worldY);
                    }
                    dispatchStats(0, getContext().getString(R.string.canvas_text_placement));
                }
                return true;
            }
        }

        if (action == MotionEvent.ACTION_DOWN) {
            requestUnbufferedDispatch(event);
            int toolType = event.getToolType(actionIndex);
            if (toolType == MotionEvent.TOOL_TYPE_FINGER && isLikelyPalm(event, actionIndex)) {
                dispatchStats(0, getContext().getString(R.string.canvas_palm_block));
                return true;
            }
            if (toolType == MotionEvent.TOOL_TYPE_FINGER && shouldNavigateWithFinger(event, actionIndex)) {
                beginNavigation(event, -1);
                return true;
            }
            if (!acceptsInput(event, actionIndex)) {
                dispatchStats(0, getContext().getString(R.string.canvas_input_blocked, toolLabel(event.getToolType(actionIndex))));
                return true;
            }
            if (selectedTool == Tool.TEXT && toolType != MotionEvent.TOOL_TYPE_ERASER) {
                beginPendingTextPlacement(event, actionIndex);
                return true;
            }
            beginEditingPointer(event, actionIndex);
            return true;
        }

        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            int toolType = event.getToolType(actionIndex);
            if (toolType == MotionEvent.TOOL_TYPE_STYLUS ||
                    toolType == MotionEvent.TOOL_TYPE_ERASER) {
                if (navigationGesture) {
                    finishNavigation(true);
                }
                if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    cancelActiveEditingGesture();
                }
                if (selectedTool == Tool.TEXT && toolType == MotionEvent.TOOL_TYPE_STYLUS) {
                    return true;
                }
                beginEditingPointer(event, actionIndex);
                return true;
            }
            if (toolType == MotionEvent.TOOL_TYPE_FINGER && !isLikelyPalm(event, actionIndex) &&
                    activeToolType != MotionEvent.TOOL_TYPE_STYLUS &&
                    activeToolType != MotionEvent.TOOL_TYPE_ERASER) {
                if (!navigationGesture) {
                    cancelActiveEditingGesture();
                    beginNavigation(event, -1);
                } else {
                    resetNavigationReference(event, -1);
                }
            }
            return true;
        }

        if (navigationGesture) {
            if (action == MotionEvent.ACTION_MOVE) {
                updateNavigation(event);
                return true;
            }
            if (action == MotionEvent.ACTION_POINTER_UP) {
                int remainingFingers = countFingerPointers(event, actionIndex);
                if (remainingFingers == 0) {
                    finishNavigation(false);
                } else {
                    resetNavigationReference(event, actionIndex);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                finishNavigation(action == MotionEvent.ACTION_CANCEL);
                if (action == MotionEvent.ACTION_UP) {
                    performClick();
                }
                return true;
            }
            return true;
        }

        if (activePointerId == MotionEvent.INVALID_POINTER_ID) {
            return true;
        }

        int pointerIndex = event.findPointerIndex(activePointerId);
        if (pointerIndex < 0) {
            finishGesture(true);
            return true;
        }

        if (action == MotionEvent.ACTION_MOVE) {
            for (int historyIndex = 0; historyIndex < event.getHistorySize(); historyIndex++) {
                appendGesturePoint(pointFromEvent(event, pointerIndex, true, historyIndex));
            }
            appendGesturePoint(pointFromEvent(event, pointerIndex, false, 0));
            return true;
        }

        if (action == MotionEvent.ACTION_POINTER_UP &&
                event.getPointerId(actionIndex) == activePointerId) {
            appendGesturePoint(pointFromEvent(event, actionIndex, false, 0));
            finishGesture(false);
            performClick();
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (action == MotionEvent.ACTION_UP) {
                appendGesturePoint(pointFromEvent(event, pointerIndex, false, 0));
            }
            finishGesture(action == MotionEvent.ACTION_CANCEL);
            if (action == MotionEvent.ACTION_UP) {
                performClick();
            }
            return true;
        }

        return true;
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    private void beginPendingTextPlacement(MotionEvent event, int pointerIndex) {
        int pointerId = event.getPointerId(pointerIndex);
        InkPoint point = pointFromEvent(event, pointerIndex, false, 0);
        if (!pointInsideAnyPage(point.x, point.y)) {
            dispatchStats(0, getContext().getString(R.string.canvas_write_inside));
            return;
        }
        activePointerId = pointerId;
        activeToolType = event.getToolType(pointerIndex);
        activeGestureTool = Tool.TEXT;
        activeGesturePageIndex = pageIndexForWorldY(point.y);
        textPlacementPolicy.begin(pointerId, activeToolType,
                event.getX(pointerIndex), event.getY(pointerIndex), point.x, point.y);
    }

    private void cancelPendingTextPlacement() {
        TextPlacementPolicy.Placement canceled = textPlacementPolicy.cancel();
        if (canceled != null) resetPendingPointerState(canceled.pointerId);
    }

    private void resetPendingPointerState(int pointerId) {
        if (activePointerId == pointerId) {
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            activeToolType = MotionEvent.TOOL_TYPE_UNKNOWN;
            activeGesturePageIndex = 0;
        }
    }

    private boolean isPureFingerNavigationEvent(MotionEvent event) {
        if (event.getPointerCount() < 2) return false;
        for (int index = 0; index < event.getPointerCount(); index++) {
            if (event.getToolType(index) != MotionEvent.TOOL_TYPE_FINGER ||
                    isLikelyPalm(event, index)) {
                return false;
            }
        }
        return true;
    }

    private void beginEditingPointer(MotionEvent event, int pointerIndex) {
        activePointerId = event.getPointerId(pointerIndex);
        activeToolType = event.getToolType(pointerIndex);
        activeGestureTool = activeToolType == MotionEvent.TOOL_TYPE_ERASER
                ? Tool.ERASER : selectedTool;
        InkPoint point = pointFromEvent(event, pointerIndex, false, 0);
        if (!pointInsideAnyPage(point.x, point.y)) {
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            activeToolType = MotionEvent.TOOL_TYPE_UNKNOWN;
            dispatchStats(0, getContext().getString(R.string.canvas_write_inside));
            return;
        }
        activeGesturePageIndex = pageIndexForWorldY(point.y);
        if (activeGestureTool == Tool.TEXT) {
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            activeToolType = MotionEvent.TOOL_TYPE_UNKNOWN;
            if (listener != null) {
                listener.onTextInsertRequested(point.x, point.y);
            }
            dispatchStats(0, getContext().getString(R.string.canvas_text_placement));
            return;
        }
        beginGesture(point);
    }

    private boolean shouldNavigateWithFinger(MotionEvent event, int pointerIndex) {
        if (selectedTool == Tool.TEXT) {
            return false;
        }
        if (!penOnly) {
            return false;
        }
        if (selectedTool == Tool.LASSO && hasMovableSelection()) {
            float worldX = screenToWorldX(event.getX(pointerIndex));
            float worldY = screenToWorldY(event.getY(pointerIndex));
            if (selectionBounds(true).contains(worldX, worldY)) {
                return false;
            }
        }
        return true;
    }

    private void beginNavigation(MotionEvent event, int excludedPointerIndex) {
        cancelViewportReturnAnimation();
        navigationGesture = true;
        activePointerId = MotionEvent.INVALID_POINTER_ID;
        activeToolType = MotionEvent.TOOL_TYPE_UNKNOWN;
        showEraserCursor = false;
        resetNavigationReference(event, excludedPointerIndex);
        navigationRawPanY = viewportPanY;
        bottomPullDistance = Math.max(0, minimumViewportPanY() - viewportPanY);
        dispatchViewportState(countFingerPointers(event, excludedPointerIndex) >= 2
                ? getContext().getString(R.string.core_status_pinch)
                : getContext().getString(R.string.core_status_finger_pan));
    }

    private void resetNavigationReference(MotionEvent event, int excludedPointerIndex) {
        float[] focus = fingerFocus(event, excludedPointerIndex);
        navigationLastFocusX = focus[0];
        navigationLastFocusY = focus[1];
        navigationLastSpan = fingerSpan(event, excludedPointerIndex);
        navigationRawPanY = viewportPanY;
    }

    private void updateNavigation(MotionEvent event) {
        int fingerCount = countFingerPointers(event, -1);
        if (fingerCount <= 0) {
            return;
        }
        float[] focus = fingerFocus(event, -1);
        float focusX = focus[0];
        float focusY = focus[1];
        float span = fingerSpan(event, -1);
        float oldPanX = viewportPanX;
        float oldPanY = viewportPanY;
        float oldViewportScale = viewportScale;
        if (fingerCount >= 2 && span > 1 && navigationLastSpan > 1) {
            float oldScale = viewportScale;
            float requestedScale = clamp(oldScale * span / navigationLastSpan,
                    MIN_VIEWPORT_SCALE, MAX_VIEWPORT_SCALE);
            float anchorWorldX = (navigationLastFocusX - viewportPanX) / oldScale;
            float anchorWorldY = (navigationLastFocusY - viewportPanY) / oldScale;
            viewportScale = requestedScale;
            viewportScale64 = requestedScale;
            viewportPanX = focusX - anchorWorldX * requestedScale;
            viewportPanY = focusY - anchorWorldY * requestedScale;
            navigationRawPanY = viewportPanY;
            bottomPullDistance = 0;
            clampViewport(false);
            dispatchViewportState(getContext().getString(R.string.core_status_zoom, getZoomPercent()));
        } else if (fingerCount == 1) {
            float dx = focusX - navigationLastFocusX;
            float dy = focusY - navigationLastFocusY;
            viewportPanX += dx;
            float minimum = minimumViewportPanY();
            boolean turningTowardEarlierPages = dy > 0;
            if (turningTowardEarlierPages) {
                // Global direction rule: moving toward any earlier page is always 1:1 from the
                // currently visible position. It must never enter (or repay) new-page resistance,
                // regardless of page number, interrupted rebound, or stale raw pull distance.
                viewportPanY = Math.min(maximumViewportPanY(), viewportPanY + dy);
                navigationRawPanY = viewportPanY;
                bottomPullDistance = Math.max(0, minimum - viewportPanY);
            } else {
                navigationRawPanY += dy;
                applyNavigationPanY();
            }
            clampViewportX();
            dispatchViewportState(turningTowardEarlierPages
                    ? getContext().getString(R.string.canvas_turn_earlier)
                    : (bottomPullDistance > 0 ? bottomPullStatus() : getContext().getString(R.string.canvas_finger_pan)));
        }
        navigationLastFocusX = focusX;
        navigationLastFocusY = focusY;
        navigationLastSpan = span;
        if (Float.compare(oldPanX, viewportPanX) != 0 || Float.compare(oldPanY, viewportPanY) != 0 ||
                Float.compare(oldViewportScale, viewportScale) != 0) noteViewportMutation();
        invalidate();
    }

    private void finishNavigation(boolean canceled) {
        if (!navigationGesture) {
            return;
        }
        navigationGesture = false;
        boolean newPageCreationPull = isNewPageCreationPullActive();
        boolean shouldAddPage = !canceled && newPageCreationPull && pageCount < 500 &&
                nextPageRevealFraction() >= nextPageCommitFraction();
        if (shouldAddPage) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            // The provisional paper becomes the real page at the same viewport position.
            // Keeping the current pan prevents a visible jump at the moment of commitment.
            addPageInternal(true, false);
            navigationRawPanY = viewportPanY;
        } else if (canceled) {
            bottomPullDistance = 0;
            clampViewport(false);
            dispatchViewportState(getContext().getString(R.string.core_status_nav_cancelled));
            invalidate();
        } else if (newPageCreationPull) {
            animateViewportBackToDocument();
        } else {
            // Normal navigation ends exactly where the user releases. Spring-back is reserved
            // exclusively for a provisional new page that did not reach its commit threshold.
            bottomPullDistance = 0;
            clampViewport(false);
            dispatchViewportState(getContext().getString(R.string.core_status_finger_pan));
            invalidate();
        }
    }

    private void cancelActiveEditingGesture() {
        if (activePointerId == MotionEvent.INVALID_POINTER_ID) {
            return;
        }
        finishGesture(true);
    }

    private void beginGesture(InkPoint point) {
        documentChangedInGesture = false;
        lastGestureX = point.x;
        lastGestureY = point.y;
        if (activeGestureTool == Tool.PEN || activeGestureTool == Tool.HIGHLIGHTER || activeGestureTool == Tool.SHAPE) {
            beginStroke(point);
            return;
        }
        if (activeGestureTool == Tool.ERASER) {
            showEraserCursor = true;
            eraseAt(point.x, point.y);
            invalidate();
            dispatchStats(point.pressure, getContext().getString(R.string.canvas_erasing));
            return;
        }
        beginLasso(point.x, point.y);
    }

    private void appendGesturePoint(InkPoint point) {
        if (activeGestureTool == Tool.LASSO) {
            int candidatePage = pageIndexForWorldY(point.y);
            float localY = point.y - pageTop(candidatePage);
            if (candidatePage != activeGesturePageIndex || localY < 0f ||
                    localY > pageHeight) {
                aiLassoCrossedPage = true;
            }
        }
        if (!pointInsideAnyPage(point.x, point.y)) {
            return;
        }
        if (pageIndexForWorldY(point.y) != activeGesturePageIndex) {
            return;
        }
        if (activeGestureTool == Tool.PEN || activeGestureTool == Tool.HIGHLIGHTER || activeGestureTool == Tool.SHAPE) {
            appendStrokePoint(point);
            return;
        }
        if (activeGestureTool == Tool.ERASER) {
            float fromX = lastGestureX;
            float fromY = lastGestureY;
            lastGestureX = point.x;
            lastGestureY = point.y;
            eraseAlongPath(fromX, fromY, point.x, point.y);
            invalidate();
            dispatchStats(point.pressure, getContext().getString(R.string.canvas_erasing));
            return;
        }
        appendLassoPoint(point.x, point.y);
    }

    private void finishGesture(boolean canceled) {
        if (canceled) {
            if (documentChangedInGesture && !undoStack.isEmpty()) {
                restoreSnapshot(undoStack.pop());
            }
            currentStroke = null;
            showEraserCursor = false;
            lassoPoints.clear();
            clearSelectionInternal();
            movingSelection = false;
            documentChangedInGesture = false;
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            activeToolType = MotionEvent.TOOL_TYPE_UNKNOWN;
            activeGesturePageIndex = 0;
            rebuildInkBitmap();
            dispatchStats(0, toolStatus(selectedTool));
            dispatchSelectionState();
            return;
        }
        if (activeGestureTool == Tool.PEN || activeGestureTool == Tool.HIGHLIGHTER || activeGestureTool == Tool.SHAPE) {
            if (activeGestureTool == Tool.SHAPE && currentStroke != null) {
                normalizeShape(currentStroke);
                inkCacheDirty = true;
            }
            if (currentStroke != null && currentStroke.highlighter && inkCacheCanvas != null
                    && !inkCacheDirty) {
                inkCacheCanvas.save();
                inkCacheCanvas.translate(viewportPanX, viewportPanY);
                inkCacheCanvas.scale(viewportScale, viewportScale);
                float top = pageTop(activeGesturePageIndex);
                inkCacheCanvas.clipRect(0, top, pageWidth, top + pageHeight);
                drawStrokeOnCanvas(inkCacheCanvas, renderPaint, currentStroke);
                inkCacheCanvas.restore();
            }
            currentStroke = null;
            if (inkCacheCanvas == null || inkCacheDirty) {
                rebuildInkBitmap();
            }
        } else if (activeGestureTool == Tool.ERASER) {
            showEraserCursor = false;
        } else {
            finishLasso(canceled);
        }

        activePointerId = MotionEvent.INVALID_POINTER_ID;
        activeToolType = MotionEvent.TOOL_TYPE_UNKNOWN;
        activeGesturePageIndex = 0;
        movingSelection = false;
        resizingImage = null;
        invalidate();

        if (documentChangedInGesture) {
            dispatchStats(0, getContext().getString(R.string.canvas_autosave));
            notifyDocumentChanged();
        } else if (activeGestureTool != Tool.LASSO) {
            dispatchStats(0, toolStatus(selectedTool));
        }
        dispatchSelectionState();
        documentChangedInGesture = false;
    }

    private void beginStroke(InkPoint point) {
        pushUndoSnapshot();
        clearSelectionInternal();
        refreshInkCacheIfNeeded();
        strokeSerial += 1;
        long now = System.currentTimeMillis();
        boolean highlight = activeGestureTool == Tool.HIGHLIGHTER;
        currentStroke = new InkStroke("stroke-" + now + '-' + strokeSerial,
                highlight ? (0x69000000 | (highlighterColor & 0xffffff)) : selectedColor,
                highlight ? highlighterWidth : selectedWidth, now, highlight);
        currentStroke.points.add(point);
        strokes.add(currentStroke);
        pointCount += 1;
        appendLivePointToInkCache(null, point, currentStroke);
        documentChangedInGesture = true;
        postInvalidateOnAnimation();
        dispatchStats(point.pressure, getContext().getString(R.string.canvas_writing, toolLabel(activeToolType)));
    }

    private void normalizeShape(InkStroke stroke) {
        if (stroke.points.size() < 2) return;
        InkPoint first = stroke.points.get(0), last = stroke.points.get(stroke.points.size() - 1);
        float left = Math.min(first.x, last.x), right = Math.max(first.x, last.x);
        float top = Math.min(first.y, last.y), bottom = Math.max(first.y, last.y);
        List<InkPoint> points = new ArrayList<>();
        if (shapeType == 1) { points.add(first); points.add(last); }
        else if (shapeType == 2) {
            float cx = (left + right) / 2f, cy = (top + bottom) / 2f;
            for (int i = 0; i <= 24; i++) { double a = Math.PI * 2 * i / 24; points.add(new InkPoint(cx + (right-left)/2d*Math.cos(a), cy + (bottom-top)/2d*Math.sin(a), last.timestampValue, last.pressure64)); }
        } else {
            points.add(new InkPoint(left, top, first.timestampValue, first.pressure64));
            points.add(new InkPoint(right, top, last.timestampValue, last.pressure64));
            points.add(new InkPoint(right, bottom, last.timestampValue, last.pressure64));
            points.add(new InkPoint(left, bottom, last.timestampValue, last.pressure64));
            points.add(new InkPoint(left, top, last.timestampValue, last.pressure64));
        }
        stroke.points.clear(); stroke.points.addAll(points);
    }

    private void appendStrokePoint(InkPoint point) {
        if (currentStroke == null) {
            return;
        }
        InkPoint previous = currentStroke.points.get(currentStroke.points.size() - 1);
        float dx = point.x - previous.x;
        float dy = point.y - previous.y;
        float threshold = dp(0.35f) / viewportScale;
        if (dx * dx + dy * dy < threshold * threshold) {
            return;
        }
        currentStroke.points.add(point);
        pointCount += 1;
        appendLivePointToInkCache(previous, point, currentStroke);
        postInvalidateOnAnimation();
    }

    private void appendLivePointToInkCache(InkPoint from, InkPoint to, InkStroke stroke) {
        // A marker is one translucent path; overlapping per-sample segments would darken it.
        if (stroke.highlighter || activeGestureTool == Tool.SHAPE) return;
        if (inkCacheCanvas == null || inkCacheDirty) {
            return;
        }
        int pageIndex = pageIndexForWorldY(to.y);
        float top = pageTop(pageIndex);
        inkCacheCanvas.save();
        inkCacheCanvas.translate(viewportPanX, viewportPanY);
        inkCacheCanvas.scale(viewportScale, viewportScale);
        inkCacheCanvas.clipRect(0, top, pageWidth, top + pageHeight);
        renderPaint.setColor(stroke.color);
        if (from == null) {
            renderPaint.setStyle(Paint.Style.FILL);
            inkCacheCanvas.drawCircle(to.x, to.y,
                    pressureWidth(to, stroke.baseWidth) / 2f, renderPaint);
        } else {
            renderPaint.setStyle(Paint.Style.STROKE);
            renderPaint.setStrokeWidth((pressureWidth(from, stroke.baseWidth) +
                    pressureWidth(to, stroke.baseWidth)) / 2f);
            inkCacheCanvas.drawLine(from.x, from.y, to.x, to.y, renderPaint);
        }
        inkCacheCanvas.restore();
    }

    private void eraseAlongPath(float fromX, float fromY, float toX, float toY) {
        float distance = (float) Math.sqrt(squaredDistance(fromX, fromY, toX, toY));
        float stepLength = Math.max(dp(1.5f), eraserRadius * 0.35f);
        int steps = Math.max(1, (int) Math.ceil(distance / stepLength));
        for (int step = 1; step <= steps; step++) {
            float ratio = step / (float) steps;
            eraseAt(fromX + (toX - fromX) * ratio, fromY + (toY - fromY) * ratio);
        }
    }

    private void eraseAt(float x, float y) {
        boolean changed = false;
        List<InkStroke> replacement = new ArrayList<>();
        for (InkStroke stroke : strokes) {
            float effectiveRadius = eraserRadius + stroke.baseWidth * 0.7f;
            if (!strokeNearPoint(stroke, x, y, effectiveRadius * effectiveRadius)) {
                replacement.add(stroke);
                continue;
            }
            changed = true;
            replacement.addAll(clipStrokeOutsideCircle(stroke, x, y, effectiveRadius));
        }
        if (!changed) {
            return;
        }
        if (!documentChangedInGesture) {
            pushUndoSnapshot();
            documentChangedInGesture = true;
        }
        strokes.clear();
        strokes.addAll(replacement);
        clearSelectionInternal();
        recountPoints();
        rebuildInkBitmap();
        dispatchSelectionState();
    }

    private List<InkStroke> clipStrokeOutsideCircle(InkStroke stroke, float centerX,
                                                     float centerY, float radius) {
        List<InkStroke> fragments = new ArrayList<>();
        if (stroke.points.isEmpty()) {
            return fragments;
        }
        float radiusSquared = radius * radius;
        if (stroke.points.size() == 1) {
            InkPoint point = stroke.points.get(0);
            if (squaredDistance(point.x, point.y, centerX, centerY) > radiusSquared) {
                fragments.add(stroke);
            }
            return fragments;
        }

        List<List<InkPoint>> pointFragments = new ArrayList<>();
        List<InkPoint> currentFragment = null;
        for (int index = 1; index < stroke.points.size(); index++) {
            InkPoint from = stroke.points.get(index - 1);
            InkPoint to = stroke.points.get(index);
            List<Float> breaks = segmentCircleBreaks(from, to, centerX, centerY, radius);
            for (int interval = 1; interval < breaks.size(); interval++) {
                float startRatio = breaks.get(interval - 1);
                float endRatio = breaks.get(interval);
                if (endRatio - startRatio < 0.00001f) {
                    continue;
                }
                float middleRatio = (startRatio + endRatio) / 2f;
                InkPoint middle = interpolatePoint(from, to, middleRatio);
                boolean outside = squaredDistance(middle.x, middle.y, centerX, centerY) >= radiusSquared;
                if (!outside) {
                    if (currentFragment != null && currentFragment.size() > 1) {
                        pointFragments.add(currentFragment);
                    }
                    currentFragment = null;
                    continue;
                }

                InkPoint start = interpolatePoint(from, to, startRatio);
                InkPoint end = interpolatePoint(from, to, endRatio);
                if (currentFragment == null) {
                    currentFragment = new ArrayList<>();
                    currentFragment.add(start);
                } else if (!samePosition(currentFragment.get(currentFragment.size() - 1), start)) {
                    if (currentFragment.size() > 1) {
                        pointFragments.add(currentFragment);
                    }
                    currentFragment = new ArrayList<>();
                    currentFragment.add(start);
                }
                if (!samePosition(currentFragment.get(currentFragment.size() - 1), end)) {
                    currentFragment.add(end);
                }
            }
        }
        if (currentFragment != null && currentFragment.size() > 1) {
            pointFragments.add(currentFragment);
        }

        boolean firstFragment = true;
        for (List<InkPoint> points : pointFragments) {
            String id;
            if (firstFragment) {
                id = stroke.id;
                firstFragment = false;
            } else {
                strokeSerial += 1;
                id = "stroke-erase-" + System.currentTimeMillis() + '-' + strokeSerial;
            }
            InkStroke fragment = new InkStroke(id, stroke.color, stroke.baseWidth64,
                    stroke.createdAtValue, stroke.highlighter);
            fragment.points.addAll(points);
            fragments.add(fragment);
        }
        return fragments;
    }

    private List<Float> segmentCircleBreaks(InkPoint from, InkPoint to, float centerX,
                                             float centerY, float radius) {
        List<Float> breaks = new ArrayList<>();
        breaks.add(0f);
        float dx = to.x - from.x;
        float dy = to.y - from.y;
        float offsetX = from.x - centerX;
        float offsetY = from.y - centerY;
        float a = dx * dx + dy * dy;
        if (a > 0.000001f) {
            float b = 2f * (offsetX * dx + offsetY * dy);
            float c = offsetX * offsetX + offsetY * offsetY - radius * radius;
            float discriminant = b * b - 4f * a * c;
            if (discriminant > 0f) {
                float root = (float) Math.sqrt(discriminant);
                addInteriorBreak(breaks, (-b - root) / (2f * a));
                addInteriorBreak(breaks, (-b + root) / (2f * a));
            }
        }
        breaks.add(1f);
        Collections.sort(breaks);
        return breaks;
    }

    private void addInteriorBreak(List<Float> breaks, float ratio) {
        if (ratio > 0.00001f && ratio < 0.99999f) {
            for (float existing : breaks) {
                if (Math.abs(existing - ratio) < 0.00001f) {
                    return;
                }
            }
            breaks.add(ratio);
        }
    }

    private InkPoint interpolatePoint(InkPoint from, InkPoint to, float ratio) {
        if (ratio <= 0f) return from.copy();
        if (ratio >= 1f) return to.copy();
        return new InkPoint(
                from.x64 + (to.x64 - from.x64) * (double) ratio,
                from.y64 + (to.y64 - from.y64) * (double) ratio,
                from.timestampValue.doubleValue()
                        + (to.timestampValue.doubleValue() - from.timestampValue.doubleValue()) * (double) ratio,
                from.pressure64 + (to.pressure64 - from.pressure64) * (double) ratio
        );
    }

    private boolean samePosition(InkPoint first, InkPoint second) {
        return squaredDistance(first.x, first.y, second.x, second.y) < 0.0001f;
    }

    private boolean strokeNearPoint(InkStroke stroke, float x, float y, float radiusSquared) {
        if (stroke.points.isEmpty()) {
            return false;
        }
        if (stroke.points.size() == 1) {
            InkPoint point = stroke.points.get(0);
            return squaredDistance(point.x, point.y, x, y) <= radiusSquared;
        }
        for (int index = 1; index < stroke.points.size(); index++) {
            InkPoint from = stroke.points.get(index - 1);
            InkPoint to = stroke.points.get(index);
            if (pointToSegmentDistanceSquared(x, y, from.x, from.y, to.x, to.y) <= radiusSquared) {
                return true;
            }
        }
        return false;
    }

    private void beginLasso(float x, float y) {
        RectF bounds = selectionBounds(true);
        if (hasMovableSelection() && bounds.contains(x, y)) {
            if (selectedImages.size() == 1 && selectedStrokes.isEmpty()) {
                NoteImage image = selectedImages.get(0);
                float radius = dp(18) / viewportScale;
                if (Math.abs(x - image.x - image.width) <= radius
                        && Math.abs(y - pageTop(image.page) - image.y - image.height) <= radius) {
                    pushUndoSnapshot();
                    resizingImage = image;
                    documentChangedInGesture = true;
                }
            }
            movingSelection = true;
            lastGestureX = x;
            lastGestureY = y;
            dispatchStats(0, getContext().getString(R.string.canvas_drag_selection));
            return;
        }
        clearSelectionInternal();
        aiLassoCrossedPage = false;
        lassoPoints.clear();
        lassoPoints.add(new PointF(x, y));
        dispatchSelectionState();
        dispatchStats(0, getContext().getString(R.string.canvas_lasso_prompt));
        invalidate();
    }

    private void appendLassoPoint(float x, float y) {
        if (movingSelection) {
            moveSelection(x, y);
            return;
        }
        if (lassoPoints.isEmpty()) {
            lassoPoints.add(new PointF(x, y));
            return;
        }
        PointF previous = lassoPoints.get(lassoPoints.size() - 1);
        float threshold = dp(2.5f) / viewportScale;
        if (squaredDistance(previous.x, previous.y, x, y) < threshold * threshold) {
            return;
        }
        lassoPoints.add(new PointF(x, y));
        invalidate();
    }

    private void moveSelection(float x, float y) {
        if (resizingImage != null) {
            float ratio = resizingImage.bitmap.getHeight() / (float) resizingImage.bitmap.getWidth();
            float max = Math.min(pageWidth - resizingImage.x, (pageHeight - resizingImage.y) / ratio);
            double nextWidth = clamp(x - resizingImage.x, Math.min(dp(32), max), max);
            resizingImage.setGeometry(resizingImage.x64, resizingImage.y64,
                    nextWidth, nextWidth * ratio);
            invalidate();
            return;
        }
        float dx = x - lastGestureX;
        float dy = y - lastGestureY;
        lastGestureX = x;
        lastGestureY = y;
        if (Math.abs(dx) < 0.01f && Math.abs(dy) < 0.01f) {
            return;
        }
        RectF bounds = selectionBounds(false);
        int pageIndex = pageIndexForWorldY(bounds.centerY());
        float pageTop = pageTop(pageIndex);
        dx = Math.max(-bounds.left, Math.min(dx, pageWidth - bounds.right));
        dy = Math.max(pageTop - bounds.top,
                Math.min(dy, pageTop + pageHeight - bounds.bottom));
        if (Math.abs(dx) < 0.01f && Math.abs(dy) < 0.01f) {
            return;
        }
        if (!documentChangedInGesture) {
            pushUndoSnapshot();
            List<InkStroke> movableCopies = new ArrayList<>();
            for (InkStroke selected : selectedStrokes) {
                InkStroke copy = selected.copy();
                strokes.set(strokes.indexOf(selected), copy);
                movableCopies.add(copy);
            }
            selectedStrokes.clear();
            selectedStrokes.addAll(movableCopies);
            documentChangedInGesture = true;
        }
        for (InkStroke stroke : selectedStrokes) {
            stroke.translate(dx, dy);
        }
        for (NoteImage image : selectedImages) {
            image.setGeometry(image.x64 + dx, image.y64 + dy, image.width64, image.height64);
        }
        for (PointF point : selectionMaskPoints) {
            point.offset(dx, dy);
        }
        if (!aiSelectedTextFragmentIds.isEmpty() || !aiSelectionMaskPoints.isEmpty()) {
            aiSelectedTextFragmentIds.clear();
            aiSelectionMaskPoints.clear();
        }
        bumpAiSelectionRevision();
        rebuildInkBitmap();
        dispatchStats(0, getContext().getString(R.string.canvas_moving_selection));
    }

    private void finishLasso(boolean canceled) {
        if (movingSelection) {
            dispatchStats(0, documentChangedInGesture ? getContext().getString(R.string.canvas_selection_moved) : getContext().getString(R.string.canvas_selection_unchanged));
            return;
        }
        if (canceled || lassoPoints.size() < 3) {
            lassoPoints.clear();
            if (aiLassoCrossedPage) {
                aiLassoCrossedPage = false;
                bumpAiSelectionRevision();
            }
            dispatchStats(0, getContext().getString(R.string.canvas_lasso_cancelled));
            return;
        }
        selectStrokesInsideLasso();
        selectedImages.clear();
        for (NoteImage image : images) {
            RectF bounds = new RectF(image.x, pageTop(image.page) + image.y,
                    image.x + image.width, pageTop(image.page) + image.y + image.height);
            if (textBoxIntersectsLasso(bounds)) selectedImages.add(image);
        }
        if (!selectedImages.isEmpty() && selectionMaskPoints.isEmpty()) {
            for (PointF point : lassoPoints) selectionMaskPoints.add(new PointF(point.x, point.y));
        }
        selectTextBoxInsideLasso();
        aiSelectionMaskPoints.clear();
        for (PointF point : lassoPoints) {
            aiSelectionMaskPoints.add(new PointF(point.x, point.y));
        }
        bumpAiSelectionRevision();
        lassoPoints.clear();
        if (!selectedImages.isEmpty()) {
            dispatchStats(0, getContext().getString(R.string.canvas_image_selected));
        } else if (hasPdfSelection()) {
            dispatchStats(0, getContext().getString(R.string.canvas_pdf_selected));
        } else if (selectedStrokes.isEmpty() && selectedTextBoxId == null) {
            dispatchStats(0, getContext().getString(R.string.canvas_selection_empty));
        } else if (selectedTextBoxId != null && selectedStrokes.isEmpty()) {
            dispatchStats(0, getContext().getString(R.string.canvas_text_selected));
        } else if (selectedTextBoxId != null) {
            dispatchStats(0, getContext().getString(R.string.canvas_strokes_and_text, selectedStrokes.size()));
        } else {
            dispatchStats(0, getContext().getString(R.string.canvas_strokes_selected, selectedStrokes.size()));
        }
    }

    private void selectStrokesInsideLasso() {
        selectedStrokes.clear();
        selectionMaskPoints.clear();
        RectF lassoBounds = pointBounds(lassoPoints);
        for (InkStroke stroke : strokes) {
            RectF strokeBounds = strokeBounds(stroke, true);
            if (!rectanglesOverlap(lassoBounds, strokeBounds)) {
                continue;
            }
            if (strokeIntersectsLasso(stroke)) {
                selectedStrokes.add(stroke);
            }
        }
        if (!selectedStrokes.isEmpty() || (pdfBackground != null
                && pageIndexForWorldY(lassoBounds.centerY()) < pdfPageCount)) {
            for (PointF point : lassoPoints) {
                selectionMaskPoints.add(new PointF(point.x, point.y));
            }
        }
    }

    private void selectTextBoxInsideLasso() {
        selectedTextBoxId = null;
        aiSelectedTextFragmentIds.clear();
        RectF lassoBounds = pointBounds(lassoPoints);
        for (int index = textBoxes.size() - 1; index >= 0; index--) {
            NoteTextBox textBox = textBoxes.get(index);
            RectF bounds = new RectF(textBox.x, textBox.y,
                    textBox.x + textBox.width, textBox.y + textBox.height);
            if (rectanglesOverlap(lassoBounds, bounds) && textBoxIntersectsLasso(bounds)) {
                if (selectedTextBoxId == null) selectedTextBoxId = textBox.flowId;
                aiSelectedTextFragmentIds.add(textBox.id);
            }
        }
    }

    private boolean textBoxIntersectsLasso(RectF bounds) {
        float[][] samples = new float[][]{
                {bounds.centerX(), bounds.centerY()},
                {bounds.left, bounds.top}, {bounds.right, bounds.top},
                {bounds.right, bounds.bottom}, {bounds.left, bounds.bottom}
        };
        for (float[] sample : samples) {
            if (pointInsidePolygon(sample[0], sample[1], lassoPoints)) {
                return true;
            }
        }
        for (PointF point : lassoPoints) {
            if (bounds.contains(point.x, point.y)) {
                return true;
            }
        }
        float[][] edges = new float[][]{
                {bounds.left, bounds.top, bounds.right, bounds.top},
                {bounds.right, bounds.top, bounds.right, bounds.bottom},
                {bounds.right, bounds.bottom, bounds.left, bounds.bottom},
                {bounds.left, bounds.bottom, bounds.left, bounds.top}
        };
        for (int lassoIndex = 0; lassoIndex < lassoPoints.size(); lassoIndex++) {
            PointF from = lassoPoints.get(lassoIndex);
            PointF to = lassoPoints.get((lassoIndex + 1) % lassoPoints.size());
            for (float[] edge : edges) {
                if (segmentsIntersect(from.x, from.y, to.x, to.y,
                        edge[0], edge[1], edge[2], edge[3])) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean strokeIntersectsLasso(InkStroke stroke) {
        for (InkPoint point : stroke.points) {
            if (pointInsidePolygon(point.x, point.y, lassoPoints)) {
                return true;
            }
        }
        if (stroke.points.size() < 2) {
            return false;
        }
        for (int strokeIndex = 1; strokeIndex < stroke.points.size(); strokeIndex++) {
            InkPoint strokeFrom = stroke.points.get(strokeIndex - 1);
            InkPoint strokeTo = stroke.points.get(strokeIndex);
            for (int lassoIndex = 0; lassoIndex < lassoPoints.size(); lassoIndex++) {
                PointF lassoFrom = lassoPoints.get(lassoIndex);
                PointF lassoTo = lassoPoints.get((lassoIndex + 1) % lassoPoints.size());
                if (segmentsIntersect(
                        strokeFrom.x, strokeFrom.y, strokeTo.x, strokeTo.y,
                        lassoFrom.x, lassoFrom.y, lassoTo.x, lassoTo.y)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void drawSelectionOverlay(Canvas canvas) {
        if (hasPdfSelection()) {
            canvas.drawRoundRect(pointBounds(selectionMaskPoints), dp(6), dp(6), selectionPaint);
        }
        if (!hasMovableSelection()) {
            return;
        }
        RectF bounds = selectionBounds(true);
        canvas.drawRoundRect(bounds, dp(6), dp(6), selectionFillPaint);
        canvas.drawRoundRect(bounds, dp(6), dp(6), selectionPaint);
        if (selectedImages.size() == 1 && selectedStrokes.isEmpty()) {
            NoteImage image = selectedImages.get(0);
            canvas.drawCircle(image.x + image.width, pageTop(image.page) + image.y + image.height,
                    dp(7) / viewportScale, selectionPaint);
        }
    }

    private void drawLassoOverlay(Canvas canvas) {
        if (lassoPoints.isEmpty()) {
            return;
        }
        Path path = new Path();
        path.moveTo(lassoPoints.get(0).x, lassoPoints.get(0).y);
        for (int index = 1; index < lassoPoints.size(); index++) {
            path.lineTo(lassoPoints.get(index).x, lassoPoints.get(index).y);
        }
        if (lassoPoints.size() > 2) {
            path.close();
        }
        canvas.drawPath(path, selectionPaint);
    }

    private RectF selectionBounds(boolean padded) {
        if (!hasMovableSelection()) {
            return new RectF();
        }
        RectF bounds = new RectF();
        boolean initialized = false;
        for (InkStroke stroke : selectedStrokes) {
            RectF strokeBounds = strokeBounds(stroke, false);
            if (!initialized) {
                bounds.set(strokeBounds);
                initialized = true;
            } else {
                bounds.left = Math.min(bounds.left, strokeBounds.left);
                bounds.top = Math.min(bounds.top, strokeBounds.top);
                bounds.right = Math.max(bounds.right, strokeBounds.right);
                bounds.bottom = Math.max(bounds.bottom, strokeBounds.bottom);
            }
        }
        for (NoteImage image : selectedImages) {
            RectF rect = new RectF(image.x, pageTop(image.page) + image.y,
                    image.x + image.width, pageTop(image.page) + image.y + image.height);
            if (!initialized) { bounds.set(rect); initialized = true; }
            else bounds.union(rect);
        }
        if (padded) {
            bounds.inset(-dp(10), -dp(10));
        }
        return bounds;
    }

    private RectF strokeBounds(InkStroke stroke, boolean padded) {
        if (stroke.points.isEmpty()) {
            return new RectF();
        }
        float left = Float.MAX_VALUE;
        float top = Float.MAX_VALUE;
        float right = -Float.MAX_VALUE;
        float bottom = -Float.MAX_VALUE;
        for (InkPoint point : stroke.points) {
            left = Math.min(left, point.x);
            top = Math.min(top, point.y);
            right = Math.max(right, point.x);
            bottom = Math.max(bottom, point.y);
        }
        float padding = padded ? Math.max(stroke.baseWidth, dp(2)) : 0;
        return new RectF(left - padding, top - padding, right + padding, bottom + padding);
    }

    private RectF pointBounds(List<PointF> points) {
        float left = Float.MAX_VALUE;
        float top = Float.MAX_VALUE;
        float right = -Float.MAX_VALUE;
        float bottom = -Float.MAX_VALUE;
        for (PointF point : points) {
            left = Math.min(left, point.x);
            top = Math.min(top, point.y);
            right = Math.max(right, point.x);
            bottom = Math.max(bottom, point.y);
        }
        return new RectF(left, top, right, bottom);
    }

    private boolean rectanglesOverlap(RectF first, RectF second) {
        return first.left <= second.right && first.right >= second.left &&
                first.top <= second.bottom && first.bottom >= second.top;
    }

    private boolean pointInsidePolygon(float x, float y, List<PointF> polygon) {
        boolean inside = false;
        for (int current = 0, previous = polygon.size() - 1;
             current < polygon.size(); previous = current++) {
            PointF currentPoint = polygon.get(current);
            PointF previousPoint = polygon.get(previous);
            boolean crosses = (currentPoint.y > y) != (previousPoint.y > y) &&
                    x < (previousPoint.x - currentPoint.x) * (y - currentPoint.y) /
                            (previousPoint.y - currentPoint.y) + currentPoint.x;
            if (crosses) {
                inside = !inside;
            }
        }
        return inside;
    }

    private boolean segmentsIntersect(float ax, float ay, float bx, float by,
                                      float cx, float cy, float dx, float dy) {
        float direction1 = direction(cx, cy, dx, dy, ax, ay);
        float direction2 = direction(cx, cy, dx, dy, bx, by);
        float direction3 = direction(ax, ay, bx, by, cx, cy);
        float direction4 = direction(ax, ay, bx, by, dx, dy);
        boolean crosses = ((direction1 > 0 && direction2 < 0) || (direction1 < 0 && direction2 > 0)) &&
                ((direction3 > 0 && direction4 < 0) || (direction3 < 0 && direction4 > 0));
        if (crosses) {
            return true;
        }
        float epsilon = 0.001f;
        return (Math.abs(direction1) <= epsilon && pointOnSegment(ax, ay, cx, cy, dx, dy)) ||
                (Math.abs(direction2) <= epsilon && pointOnSegment(bx, by, cx, cy, dx, dy)) ||
                (Math.abs(direction3) <= epsilon && pointOnSegment(cx, cy, ax, ay, bx, by)) ||
                (Math.abs(direction4) <= epsilon && pointOnSegment(dx, dy, ax, ay, bx, by));
    }

    private float direction(float ax, float ay, float bx, float by, float cx, float cy) {
        return (cx - ax) * (by - ay) - (cy - ay) * (bx - ax);
    }

    private boolean pointOnSegment(float px, float py, float ax, float ay, float bx, float by) {
        float epsilon = 0.001f;
        return px >= Math.min(ax, bx) - epsilon && px <= Math.max(ax, bx) + epsilon &&
                py >= Math.min(ay, by) - epsilon && py <= Math.max(ay, by) + epsilon;
    }

    private float pointToSegmentDistanceSquared(float px, float py, float ax, float ay, float bx, float by) {
        float dx = bx - ax;
        float dy = by - ay;
        if (dx == 0 && dy == 0) {
            return squaredDistance(px, py, ax, ay);
        }
        float position = ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy);
        position = Math.max(0, Math.min(1, position));
        float closestX = ax + position * dx;
        float closestY = ay + position * dy;
        return squaredDistance(px, py, closestX, closestY);
    }

    private float squaredDistance(float firstX, float firstY, float secondX, float secondY) {
        float dx = firstX - secondX;
        float dy = firstY - secondY;
        return dx * dx + dy * dy;
    }

    private void ensurePageGeometry() {
        if (!pageGapInitialized) {
            pageGap = dp(28);
            pageGap64 = pageGap;
            pageGapInitialized = true;
        }
        if ((pageWidth <= 0 || pageHeight <= 0) && getWidth() > 0 && getHeight() > 0) {
            // Size comes from the page style, so an A4 note keeps its proportion
            // instead of stretching to whatever the device happens to be.
            float[] size = pageStyle.resolveSize(getWidth() - dp(40),
                    getHeight() - dp(40), dp(320));
            if (pageWidth <= 0) {
                pageWidth = size[0];
                pageWidth64 = size[0];
            }
            if (pageHeight <= 0) {
                pageHeight = size[1];
                pageHeight64 = size[1];
            }
        }
    }

    /**
     * Draws the ruling for one page.
     *
     * <p>Spacing is derived from the page height rather than fixed in dp, so an A4
     * landscape page does not end up with denser lines than a portrait one.
     */
    private void drawPaperRuling(Canvas canvas, float top, float preferredGap) {
        if (pdfBackground != null && pageIndexForWorldY(top) < pdfPageCount) return;
        if (pageStyle.paper == PageStyle.Paper.BLANK) {
            return;
        }
        float gap = rulingGap(preferredGap);
        switch (pageStyle.paper) {
            case GRID:
                for (float y = top + gap; y < top + pageHeight; y += gap) {
                    canvas.drawLine(0, y, pageWidth, y, guidePaint);
                }
                for (float x = gap; x < pageWidth; x += gap) {
                    canvas.drawLine(x, top, x, top + pageHeight, guidePaint);
                }
                break;
            case DOTTED:
                float radius = Math.max(dp(0.7f), gap * 0.035f);
                for (float y = top + gap; y < top + pageHeight; y += gap) {
                    for (float x = gap; x < pageWidth; x += gap) {
                        canvas.drawCircle(x, y, radius, dotGuidePaint);
                    }
                }
                break;
            default:
                for (float y = top + gap; y < top + pageHeight; y += gap) {
                    canvas.drawLine(0, y, pageWidth, y, guidePaint);
                }
                break;
        }
    }

    /** Ruling spacing: proportional to page height, bounded to stay legible. */
    private float rulingGap(float preferredGap) {
        if (pageHeight <= 0) {
            return preferredGap;
        }
        float proportional = pageHeight / 26f;
        return clamp(proportional, dp(18), dp(44));
    }

    /** Paper style for this note; fixed at creation. */
    PageStyle getPageStyle() {
        return pageStyle;
    }

    /**
     * Applies a style to a note that has no content yet.
     *
     * <p>Only safe before anything is drawn: strokes live in world coordinates and
     * do not reflow, so changing the page ratio afterwards would shift every stroke
     * relative to its page while text flows re-paginated independently.
     */
    void applyPageStyleForNewNote(PageStyle style) {
        if (style == null) {
            return;
        }
        pageStyle = style;
        pageWidth = 0;
        pageHeight = 0;
        pageWidth64 = 0d;
        pageHeight64 = 0d;
        ensurePageGeometry();
        rebuildInkBitmap();
        rebuildAllFlows();
        dispatchTextBoxesChanged();
        invalidate();
    }

    private void initializeViewportIfReady(boolean forceFit) {
        if (viewportInitialized || getWidth() <= 0 || getHeight() <= 0 ||
                pageWidth <= 0 || pageHeight <= 0) {
            return;
        }
        boolean restoreDocumentCenter = restoreViewportCenter && !forceFit && !sidecarViewportRestorePending;
        double expectedDocumentZoom = restoredViewportZoom;
        double expectedDocumentX = restoredViewportCenterX;
        double expectedDocumentY = restoredViewportCenterY;
        if (restoredViewportZoom > 0) {
            viewportScale = clamp(fittedPageScale() * restoredViewportZoom,
                    MIN_VIEWPORT_SCALE, MAX_VIEWPORT_SCALE);
            viewportScale64 = viewportScale;
        }
        if (restoreViewportCenter && !forceFit) {
            viewportPanX = getWidth() / 2f - restoredViewportCenterX * viewportScale;
            viewportPanY = getHeight() / 2f - restoredViewportCenterY * viewportScale;
        } else {
            viewportScale = fittedPageScale();
            viewportScale64 = viewportScale;
            viewportPanX = (getWidth() - pageWidth * viewportScale) / 2f;
            viewportPanY = (getHeight() - pageHeight * viewportScale) / 2f;
        }
        restoreViewportCenter = false;
        restoredViewportZoom = 0;
        viewportInitialized = true;
        clampViewport(false);
        if (sidecarViewportRestorePending) {
            double actualX = screenToWorldX(getWidth() / 2f);
            double actualY = screenToWorldY(getHeight() / 2f);
            double actualZoom = viewportScale / Math.max(0.001f, fittedPageScale());
            viewportCenterX64 = actualX;
            viewportCenterY64 = actualY;
            viewportCenterDirty = false;
            boolean clamped = Math.abs(actualX - sidecarExpectedCenterX) > 0.01d ||
                    Math.abs(actualY - sidecarExpectedCenterY) > 0.01d ||
                    Math.abs(actualZoom - sidecarExpectedZoom) > 0.001d;
            sidecarViewportRestorePending = false;
            if (clamped) noteViewportMutation();
        } else if (restoreDocumentCenter) {
            double actualX = screenToWorldX(getWidth() / 2f);
            double actualY = screenToWorldY(getHeight() / 2f);
            double actualZoom = viewportScale / Math.max(0.001f, fittedPageScale());
            viewportCenterX64 = actualX;
            viewportCenterY64 = actualY;
            viewportCenterDirty = false;
            if (Math.abs(actualX - expectedDocumentX) > 0.01d ||
                    Math.abs(actualY - expectedDocumentY) > 0.01d ||
                    Math.abs(actualZoom - expectedDocumentZoom) > 0.001d) noteViewportMutation();
        }
    }

    private void addPageInternal(boolean addToHistory, boolean navigateToNewPage) {
        ensurePageGeometry();
        if (pageCount >= 500) {
        dispatchViewportState(getContext().getString(R.string.core_status_page_limit));
            return;
        }
        if (addToHistory) {
            pushUndoSnapshot();
        }
        pageCount += 1;
        explicitPageEditSerial += 1;
        bumpAiSelectionRevision();
        bottomPullDistance = 0;
        if (navigateToNewPage) {
            float targetTop = pageTop(pageCount - 1);
            viewportPanY = dp(18) - targetTop * viewportScale;
            navigationRawPanY = viewportPanY;
            clampViewport(false);
        }
        invalidate();
        dispatchStats(0, getContext().getString(R.string.canvas_inserted_page, pageCount));
        dispatchViewportState(getContext().getString(R.string.canvas_inserted_page, pageCount));
        notifyDocumentChanged();
    }

    /** Removes a page and its content, shifting later pages upward. */
    boolean deletePage(int pageIndex) {
        ensurePageGeometry();
        if (pageCount <= 1 || pageIndex < 0 || pageIndex >= pageCount) return false;
        pushUndoSnapshot();
        double stride = pageHeight64 + pageGap64;
        for (int i = strokes.size() - 1; i >= 0; i--) {
            InkStroke stroke = strokes.get(i);
            int strokePage = pageIndexForPersistedY(
                    stroke.points.isEmpty() ? 0d : stroke.points.get(0).y64);
            if (strokePage == pageIndex) strokes.remove(i);
            else if (strokePage > pageIndex) {
                InkStroke moved = stroke.copy();
                moved.translate(0, -stride);
                strokes.set(i, moved);
            }
        }
        List<String> removeFlows = new ArrayList<>();
        for (TextFlow flow : textFlows.values()) {
            if (flow.anchorPageIndex == pageIndex) removeFlows.add(flow.id);
            else if (flow.anchorPageIndex > pageIndex) flow.anchorPageIndex -= 1;
        }
        for (int i = images.size() - 1; i >= 0; i--) {
            NoteImage image = images.get(i);
            if (image.page == pageIndex) images.remove(i);
            else if (image.page > pageIndex) image.page -= 1;
        }
        for (String id : removeFlows) textFlows.remove(id);
        pageCount -= 1;
        explicitPageEditSerial += 1;
        pageTopologySerial += 1;
        clearSelectionInternal();
        inkCacheDirty = true;
        clampViewport(false);
        invalidate();
        notifyDocumentChanged();
        dispatchViewportState(getContext().getString(R.string.canvas_deleted_page, pageIndex + 1));
        return true;
    }

    /** Inserts a copy immediately after the requested page. */
    boolean duplicatePage(int pageIndex) {
        ensurePageGeometry();
        if (pageIndex < 0 || pageIndex >= pageCount || pageCount >= 500) return false;
        pushUndoSnapshot();
        double stride = pageHeight64 + pageGap64;
        for (int index = 0; index < strokes.size(); index++) {
            InkStroke stroke = strokes.get(index);
            int strokePage = pageIndexForPersistedY(
                    stroke.points.isEmpty() ? 0d : stroke.points.get(0).y64);
            if (strokePage > pageIndex) {
                InkStroke moved = stroke.copy();
                moved.translate(0, stride);
                strokes.set(index, moved);
            }
        }
        for (TextFlow flow : textFlows.values()) {
            if (flow.anchorPageIndex > pageIndex) flow.anchorPageIndex += 1;
        }
        for (NoteImage image : images) if (image.page > pageIndex) image.page += 1;
        List<InkStroke> copies = new ArrayList<>();
        for (InkStroke stroke : strokes) {
            int strokePage = pageIndexForPersistedY(
                    stroke.points.isEmpty() ? 0d : stroke.points.get(0).y64);
            if (strokePage == pageIndex) {
                InkStroke copy = stroke.copyWithId(UUID.randomUUID().toString());
                copy.translate(0, stride);
                copies.add(copy);
            }
        }
        strokes.addAll(copies);
        List<TextFlow> flowCopies = new ArrayList<>();
        for (TextFlow flow : textFlows.values()) {
            if (flow.anchorPageIndex == pageIndex) {
                TextFlow copy = flow.copy();
                copy.anchorPageIndex = pageIndex + 1;
                flowCopies.add(copy);
            }
        }
        for (TextFlow copy : flowCopies) {
            TextFlow unique = new TextFlow(UUID.randomUUID().toString(), copy.format, copy.source,
                    copy.fontSizeSp64, copy.lineHeight64, copy.width64, copy.anchorPageIndex,
                    copy.anchorXInPage64, copy.anchorYInPage64, copy.agentResult,
                    copy.markdownProfileVersion);
            textFlows.put(unique.id, unique);
        }
        pageCount += 1;
        explicitPageEditSerial += 1;
        pageTopologySerial += 1;
        clearSelectionInternal();
        inkCacheDirty = true;
        invalidate();
        notifyDocumentChanged();
        dispatchViewportState(getContext().getString(R.string.canvas_copied_page, pageIndex + 1));
        return true;
    }

    /** Reorders a page while preserving all page-relative content. */
    boolean movePage(int fromPage, int toPage) {
        ensurePageGeometry();
        if (fromPage < 0 || toPage < 0 || fromPage >= pageCount || toPage >= pageCount
                || fromPage == toPage) return false;
        pushUndoSnapshot();
        explicitPageEditSerial += 1;
        pageTopologySerial += 1;
        clearSelectionInternal();
        int[] mapping = new int[pageCount];
        for (int old = 0; old < pageCount; old++) {
            if (old == fromPage) mapping[old] = toPage;
            else if (fromPage < toPage && old > fromPage && old <= toPage) mapping[old] = old - 1;
            else if (toPage < fromPage && old >= toPage && old < fromPage) mapping[old] = old + 1;
            else mapping[old] = old;
        }
        double stride = pageHeight64 + pageGap64;
        for (int index = 0; index < strokes.size(); index++) {
            InkStroke stroke = strokes.get(index);
            int oldPage = pageIndexForPersistedY(
                    stroke.points.isEmpty() ? 0d : stroke.points.get(0).y64);
            int newPage = mapping[Math.max(0, Math.min(pageCount - 1, oldPage))];
            if (newPage != oldPage) {
                InkStroke moved = stroke.copy();
                moved.translate(0, (newPage - oldPage) * stride);
                strokes.set(index, moved);
            }
        }
        for (TextFlow flow : textFlows.values()) {
            flow.anchorPageIndex = mapping[Math.max(0, Math.min(pageCount - 1, flow.anchorPageIndex))];
        }
        for (NoteImage image : images) image.page = mapping[Math.max(0,
                Math.min(pageCount - 1, image.page))];
        inkCacheDirty = true;
        invalidate();
        notifyDocumentChanged();
        dispatchViewportState(getContext().getString(R.string.canvas_moved_page));
        return true;
    }

    private float fittedPageScale() {
        if (getWidth() <= 0 || getHeight() <= 0 || pageWidth <= 0 || pageHeight <= 0) {
            return 1f;
        }
        float margin = dp(18);
        float fitX = (getWidth() - margin * 2f) / pageWidth;
        float fitY = (getHeight() - margin * 2f) / pageHeight;
        return clamp(Math.min(1f, Math.min(fitX, fitY)),
                MIN_VIEWPORT_SCALE, MAX_VIEWPORT_SCALE);
    }

    private float pageTop(int pageIndex) {
        return Math.max(0, pageIndex) * (pageHeight + pageGap);
    }

    private float totalDocumentHeight() {
        return pageCount * pageHeight + Math.max(0, pageCount - 1) * pageGap;
    }

    private int pageIndexForWorldY(float worldY) {
        if (pageHeight <= 0) {
            return 0;
        }
        int index = (int) Math.floor(Math.max(0, worldY) / (pageHeight + pageGap));
        return Math.max(0, Math.min(pageCount - 1, index));
    }

    /** Page ownership for persisted coordinates; render hit tests continue using float. */
    private int pageIndexForPersistedY(double worldY) {
        if (pageHeight64 <= 0d) return 0;
        int index = (int) Math.floor(Math.max(0d, worldY) / (pageHeight64 + pageGap64));
        return Math.max(0, Math.min(pageCount - 1, index));
    }

    private boolean pointInsideAnyPage(float worldX, float worldY) {
        if (worldX < 0 || worldX > pageWidth || worldY < 0) {
            return false;
        }
        int index = pageIndexForWorldY(worldY);
        float localY = worldY - pageTop(index);
        return index >= 0 && index < pageCount && localY >= 0 && localY <= pageHeight;
    }

    private int currentPageIndex() {
        if (getHeight() <= 0) {
            return 0;
        }
        return pageIndexForWorldY(screenToWorldY(getHeight() / 2f));
    }

    int getCurrentPageIndexForUi() { return currentPageIndex(); }
    float paperWidthForPlacement(){ensurePageGeometry();return pageWidth;}
    float paperHeightForPlacement(){ensurePageGeometry();return pageHeight;}

    private float screenToWorldX(float screenX) {
        return (screenX - viewportPanX) / Math.max(0.001f, viewportScale);
    }

    private float screenToWorldY(float screenY) {
        return (screenY - viewportPanY) / Math.max(0.001f, viewportScale);
    }

    private void clampViewport(boolean retainBottomPull) {
        if (getWidth() <= 0 || getHeight() <= 0 || pageWidth <= 0 || pageHeight <= 0) {
            return;
        }
        clampViewportX();
        float minimum = minimumViewportPanY();
        float maximum = maximumViewportPanY();
        if (minimum > maximum) {
            viewportPanY = (getHeight() - totalDocumentHeight() * viewportScale) / 2f;
        } else if (!retainBottomPull || bottomPullDistance <= 0) {
            viewportPanY = clamp(viewportPanY, minimum, maximum);
        }
        navigationRawPanY = viewportPanY;
    }

    private void clampViewportX() {
        if (getWidth() <= 0 || pageWidth <= 0) {
            return;
        }
        float margin = dp(18);
        float scaledWidth = pageWidth * viewportScale;
        if (scaledWidth + margin * 2f <= getWidth()) {
            viewportPanX = (getWidth() - scaledWidth) / 2f;
            return;
        }
        float minimum = getWidth() - scaledWidth - margin;
        viewportPanX = clamp(viewportPanX, minimum, margin);
    }

    private float minimumViewportPanY() {
        float margin = dp(18);
        float scaledHeight = totalDocumentHeight() * viewportScale;
        if (scaledHeight + margin * 2f <= getHeight()) {
            return (getHeight() - scaledHeight) / 2f;
        }
        return getHeight() - scaledHeight - margin;
    }

    private float maximumViewportPanY() {
        float margin = dp(18);
        return maximumViewportPanYForGeometry(getHeight(), pageHeight,
                totalDocumentHeight(), viewportScale, margin);
    }

    /**
     * Keeps a fitting document centered. When a longer document is zoomed out,
     * allow the first sheet to center in the viewport so a pinch at that sheet
     * can keep its world anchor instead of being forced against the top margin.
     */
    static float maximumViewportPanYForGeometry(float viewportHeight,
                                                 float firstPageHeight,
                                                 float documentHeight,
                                                 float scale,
                                                 float minimumMargin) {
        if (!Float.isFinite(viewportHeight) || !Float.isFinite(firstPageHeight) ||
                !Float.isFinite(documentHeight) || !Float.isFinite(scale) ||
                !Float.isFinite(minimumMargin) || viewportHeight <= 0f ||
                firstPageHeight <= 0f || documentHeight <= 0f || scale <= 0f ||
                minimumMargin < 0f) {
            throw new IllegalArgumentException("viewport geometry must be finite and positive");
        }
        float scaledDocumentHeight = documentHeight * scale;
        float scaledFirstPageHeight = firstPageHeight * scale;
        if (!Float.isFinite(scaledDocumentHeight) || !Float.isFinite(scaledFirstPageHeight)) {
            throw new IllegalArgumentException("scaled viewport geometry is not finite");
        }
        if (scaledDocumentHeight + minimumMargin * 2f <= viewportHeight) {
            return (viewportHeight - scaledDocumentHeight) / 2f;
        }
        return Math.max(minimumMargin,
                (viewportHeight - scaledFirstPageHeight) / 2f);
    }

    private void applyNavigationPanY() {
        float minimum = minimumViewportPanY();
        float maximum = maximumViewportPanY();
        if (navigationRawPanY < minimum) {
            if (pageCount >= 500) {
                bottomPullDistance = 0;
                viewportPanY = minimum;
                dispatchViewportState(getContext().getString(R.string.canvas_page_limit));
                return;
            }
            float rawOverscroll = minimum - navigationRawPanY;
            float pageScreenHeight = Math.max(dp(240), pageHeight * viewportScale);
            float freeNavigationDistance = nextPageRevealStartDistance(minimum);
            float creationPull = Math.max(0, rawOverscroll - freeNavigationDistance);
            float resistedCreationPull = creationPull * 0.82f /
                    (1f + creationPull / (pageScreenHeight * 1.8f));
            float maximumPreviewTravel = freeNavigationDistance + pageScreenHeight + dp(96);
            // Moving through existing content and up to the next paper is 1:1. Rubber-band
            // resistance starts only after the provisional paper is actually being created.
            bottomPullDistance = Math.min(maximumPreviewTravel,
                    Math.min(rawOverscroll, freeNavigationDistance) + resistedCreationPull);
            viewportPanY = minimum - bottomPullDistance;
            return;
        }
        bottomPullDistance = 0;
        viewportPanY = Math.min(navigationRawPanY, maximum);
    }

    private boolean isNewPageCreationPullActive() {
        return pageCount < 500 && bottomPullDistance > 0 &&
                viewportPanY < minimumViewportPanY();
    }

    private float nextPageCommitFraction() {
        return 1f / 3f;
    }

    private float nextPageRevealStartDistance(float minimumPanY) {
        float previewTopAtDocumentBottom = pageTop(pageCount) * viewportScale + minimumPanY;
        return Math.max(0, previewTopAtDocumentBottom - getHeight());
    }

    private float nextPageRevealFraction() {
        if (bottomPullDistance <= 0 || pageHeight <= 0 || viewportScale <= 0) {
            return 0;
        }
        float previewTopOnScreen = pageTop(pageCount) * viewportScale + viewportPanY;
        float revealedPixels = clamp(getHeight() - previewTopOnScreen,
                0, pageHeight * viewportScale);
        return revealedPixels / Math.max(1f, pageHeight * viewportScale);
    }

    private float bottomPullCommitProgress() {
        return Math.min(1f, nextPageRevealFraction() / nextPageCommitFraction());
    }

    private String bottomPullStatus() {
        int revealPercent = Math.round(nextPageRevealFraction() * 100f);
        if (nextPageRevealFraction() >= nextPageCommitFraction()) {
            return getContext().getString(R.string.canvas_pull_ready, revealPercent, pageCount + 1);
        }
        return getContext().getString(R.string.canvas_pull_progress, revealPercent);
    }

    private void drawBottomPullIndicator(Canvas canvas) {
        if (bottomPullDistance <= 0 || nextPageRevealFraction() <= 0 ||
                getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        float progress = bottomPullCommitProgress();
        float width = Math.min(dp(190), getWidth() * 0.42f);
        float fromX = (getWidth() - width) / 2f;
        float toX = fromX + width;
        float lineY = getHeight() - dp(18);
        canvas.drawLine(fromX, lineY, toX, lineY, pullIndicatorTrackPaint);
        canvas.drawLine(fromX, lineY, fromX + width * progress, lineY, pullIndicatorPaint);
        pullTextPaint.setColor(progress >= 1f ? SELECTION_COLOR : Color.rgb(92, 107, 118));
        canvas.drawText(getContext().getString(progress >= 1f ? R.string.canvas_pull_commit : R.string.canvas_pull_continue),
                getWidth() / 2f, lineY - dp(9), pullTextPaint);
    }

    private void animateViewportBackToDocument() {
        cancelViewportReturnAnimation();
        final float startPanY = viewportPanY;
        final float targetPanY = minimumViewportPanY();
        if (Math.abs(startPanY - targetPanY) < 0.5f) {
            viewportPanY = targetPanY;
            navigationRawPanY = targetPanY;
            bottomPullDistance = 0;
            invalidate();
                dispatchViewportState(getContext().getString(R.string.core_status_finger_pan));
            return;
        }
        ValueAnimator animator = ValueAnimator.ofFloat(startPanY, targetPanY);
        viewportReturnAnimator = animator;
        animator.setDuration(240);
        animator.setInterpolator(new DecelerateInterpolator(1.45f));
        animator.addUpdateListener(valueAnimator -> {
            viewportPanY = (float) valueAnimator.getAnimatedValue();
            bottomPullDistance = Math.max(0, targetPanY - viewportPanY);
            navigationRawPanY = viewportPanY;
            invalidate();
            dispatchViewportState(bottomPullDistance > 0
                    ? bottomPullStatus() : getContext().getString(R.string.canvas_pan_zoom));
        });
        animator.addListener(new AnimatorListenerAdapter() {
            private boolean canceled;

            @Override
            public void onAnimationCancel(Animator animation) {
                canceled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (viewportReturnAnimator == animation) {
                    viewportReturnAnimator = null;
                }
                if (!canceled) {
                    viewportPanY = targetPanY;
                    navigationRawPanY = targetPanY;
                    bottomPullDistance = 0;
                    invalidate();
                    dispatchViewportState(getContext().getString(R.string.canvas_pan_zoom));
                }
            }
        });
        animator.start();
    }

    private void cancelViewportReturnAnimation() {
        if (viewportReturnAnimator != null) {
            ValueAnimator animator = viewportReturnAnimator;
            viewportReturnAnimator = null;
            animator.cancel();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelPendingTextPlacement();
        cancelViewportReturnAnimation();
        if (pdfBackground != null) { pdfBackground.close(); pdfBackground = null; }
        super.onDetachedFromWindow();
    }

    private int countFingerPointers(MotionEvent event, int excludedPointerIndex) {
        int count = 0;
        for (int index = 0; index < event.getPointerCount(); index++) {
            if (index != excludedPointerIndex &&
                    event.getToolType(index) == MotionEvent.TOOL_TYPE_FINGER &&
                    !isLikelyPalm(event, index)) {
                count += 1;
            }
        }
        return count;
    }

    private float[] fingerFocus(MotionEvent event, int excludedPointerIndex) {
        float x = 0;
        float y = 0;
        int count = 0;
        for (int index = 0; index < event.getPointerCount(); index++) {
            if (index == excludedPointerIndex ||
                    event.getToolType(index) != MotionEvent.TOOL_TYPE_FINGER ||
                    isLikelyPalm(event, index)) {
                continue;
            }
            x += event.getX(index);
            y += event.getY(index);
            count += 1;
        }
        if (count == 0) {
            return new float[]{navigationLastFocusX, navigationLastFocusY};
        }
        return new float[]{x / count, y / count};
    }

    private float fingerSpan(MotionEvent event, int excludedPointerIndex) {
        int first = -1;
        int second = -1;
        for (int index = 0; index < event.getPointerCount(); index++) {
            if (index == excludedPointerIndex ||
                    event.getToolType(index) != MotionEvent.TOOL_TYPE_FINGER ||
                    isLikelyPalm(event, index)) {
                continue;
            }
            if (first < 0) {
                first = index;
            } else {
                second = index;
                break;
            }
        }
        if (first < 0 || second < 0) {
            return 0;
        }
        return (float) Math.sqrt(squaredDistance(
                event.getX(first), event.getY(first), event.getX(second), event.getY(second)));
    }

    private boolean isLikelyPalm(MotionEvent event, int pointerIndex) {
        float touchMajor = event.getTouchMajor(pointerIndex);
        return touchMajor > 0 && touchMajor > dp(54);
    }

    private float positiveFloat(double value) {
        float converted = (float) value;
        return Float.isFinite(converted) && converted > 0 ? converted : 0;
    }

    private float clamp(float value, float minimum, float maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private boolean acceptsInput(MotionEvent event, int pointerIndex) {
        int toolType = event.getToolType(pointerIndex);
        if (selectedTool == Tool.TEXT && toolType == MotionEvent.TOOL_TYPE_FINGER) {
            return !isLikelyPalm(event, pointerIndex);
        }
        if (!penOnly) {
            return true;
        }
        if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) {
            return true;
        }
        if (toolType != MotionEvent.TOOL_TYPE_FINGER || selectedTool != Tool.LASSO ||
                !hasMovableSelection()) {
            return false;
        }
        return !isLikelyPalm(event, pointerIndex) && selectionBounds(true).contains(
                screenToWorldX(event.getX(pointerIndex)),
                screenToWorldY(event.getY(pointerIndex)));
    }

    private String toolLabel(int toolType) {
        if (toolType == MotionEvent.TOOL_TYPE_STYLUS) {
            return getContext().getString(R.string.core_input_stylus);
        }
        if (toolType == MotionEvent.TOOL_TYPE_ERASER) {
            return getContext().getString(R.string.core_input_eraser);
        }
        if (toolType == MotionEvent.TOOL_TYPE_FINGER) {
            return getContext().getString(R.string.core_input_finger);
        }
        if (toolType == MotionEvent.TOOL_TYPE_MOUSE) {
            return getContext().getString(R.string.core_input_mouse);
        }
        return getContext().getString(R.string.core_input_unknown);
    }

    private String toolStatus(Tool tool) {
        if (tool == Tool.HIGHLIGHTER) {
            return getContext().getString(R.string.core_status_highlighter);
        }
        if (tool == Tool.SHAPE) return getContext().getString(R.string.core_status_shape);
        if (tool == Tool.ERASER) {
            return getContext().getString(R.string.core_status_eraser);
        }
        if (tool == Tool.LASSO) {
            return getContext().getString(R.string.core_status_lasso);
        }
        if (tool == Tool.TEXT) {
            return getContext().getString(R.string.core_status_text);
        }
        return getContext().getString(R.string.core_status_ready);
    }

    private InkPoint pointFromEvent(MotionEvent event, int pointerIndex, boolean historical, int historyIndex) {
        if (historical) {
            return new InkPoint(
                    screenToWorldX(event.getHistoricalX(pointerIndex, historyIndex)),
                    screenToWorldY(event.getHistoricalY(pointerIndex, historyIndex)),
                    event.getHistoricalEventTime(historyIndex),
                    event.getHistoricalPressure(pointerIndex, historyIndex)
            );
        }
        return new InkPoint(
                screenToWorldX(event.getX(pointerIndex)),
                screenToWorldY(event.getY(pointerIndex)),
                event.getEventTime(),
                event.getPressure(pointerIndex)
        );
    }

    private float pressureWidth(InkPoint point, float baseWidth) {
        float pressure = point.pressure > 0 ? Math.min(point.pressure, 1f) : 0.5f;
        return baseWidth * (0.45f + pressure * 0.95f);
    }

    private void drawStrokeOnCanvas(Canvas canvas, Paint paint, InkStroke stroke) {
        if (stroke.points.isEmpty()) {
            return;
        }
        paint.setColor(stroke.color);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        if (stroke.highlighter) {
            InkPoint first = stroke.points.get(0);
            highlighterPath.rewind();
            highlighterPath.moveTo(first.x, first.y);
            if (stroke.points.size() == 1) highlighterPath.lineTo(first.x + 0.01f, first.y);
            for (int index = 1; index < stroke.points.size(); index++) {
                InkPoint point = stroke.points.get(index);
                highlighterPath.lineTo(point.x, point.y);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke.baseWidth);
            canvas.drawPath(highlighterPath, paint);
            return;
        }
        if (stroke.points.size() == 1) {
            InkPoint point = stroke.points.get(0);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(point.x, point.y,
                    pressureWidth(point, stroke.baseWidth) / 2f, paint);
            return;
        }
        paint.setStyle(Paint.Style.STROKE);
        for (int index = 1; index < stroke.points.size(); index++) {
            InkPoint from = stroke.points.get(index - 1);
            InkPoint to = stroke.points.get(index);
            paint.setStrokeWidth((pressureWidth(from, stroke.baseWidth) +
                    pressureWidth(to, stroke.baseWidth)) / 2f);
            canvas.drawLine(from.x, from.y, to.x, to.y, paint);
        }
    }

    /** Marks the ink cache stale; it is rebuilt on the next frame. */
    private void rebuildInkBitmap() {
        inkCacheDirty = true;
        invalidate();
    }

    private void clearInkBitmap() {
        inkCacheDirty = true;
        if (inkCacheCanvas != null) {
            inkCacheCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        }
        invalidate();
    }

    /**
     * Redraws finished strokes into the offscreen cache.
     *
     * <p>Runs at most once per frame and only when something actually changed:
     * strokes added or removed, an erase, an undo, or a viewport move. The stroke
     * currently under the pen is excluded so it can be drawn live at full
     * responsiveness.
     */
    private void refreshInkCacheIfNeeded() {
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        boolean viewportMoved = inkCacheScale != viewportScale ||
                inkCachePanX != viewportPanX || inkCachePanY != viewportPanY;
        boolean sizeChanged = inkCache == null ||
                inkCache.getWidth() != width || inkCache.getHeight() != height;
        if (!inkCacheDirty && !viewportMoved && !sizeChanged) {
            return;
        }
        if (sizeChanged) {
            if (inkCache != null) {
                inkCache.recycle();
            }
            try {
                inkCache = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            } catch (OutOfMemoryError exhausted) {
                // Fall back to drawing every stroke directly; slower but correct.
                inkCache = null;
                inkCacheCanvas = null;
                inkCacheDirty = false;
                return;
            }
            inkCacheCanvas = new Canvas(inkCache);
        }
        inkCacheCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        inkCacheCanvas.save();
        inkCacheCanvas.translate(viewportPanX, viewportPanY);
        inkCacheCanvas.scale(viewportScale, viewportScale);
        int firstVisiblePage = pageIndexForWorldY(screenToWorldY(0));
        int lastVisiblePage = pageIndexForWorldY(screenToWorldY(height));
        for (InkStroke stroke : strokes) {
            if (stroke == currentStroke || stroke.points.isEmpty()) {
                continue;
            }
            int strokePage = pageIndexForWorldY(stroke.points.get(0).y);
            if (strokePage < firstVisiblePage || strokePage > lastVisiblePage) {
                continue;
            }
            float strokePageTop = pageTop(strokePage);
            inkCacheCanvas.save();
            inkCacheCanvas.clipRect(0, strokePageTop, pageWidth, strokePageTop + pageHeight);
            drawStrokeOnCanvas(inkCacheCanvas, renderPaint, stroke);
            inkCacheCanvas.restore();
        }
        inkCacheCanvas.restore();
        inkCacheScale = viewportScale;
        inkCachePanX = viewportPanX;
        inkCachePanY = viewportPanY;
        inkCacheDirty = false;
    }

    private void pushUndoSnapshot() {
        if (undoTransactionDepth > 0) {
            // Inside a transaction the opening snapshot already captured the state
            // before the change; pushing more would make one logical action need
            // several undos to reverse.
            return;
        }
        continuousAiUndoOwner = null;
        pushBounded(undoStack, snapshotDocument());
        redoStack.clear();
        dispatchSelectionState();
    }

    /**
     * Groups every change until {@link #endUndoTransaction()} into one undo step.
     *
     * <p>Needed for model-driven edits: a single AI action may write more than one
     * flow, and a user pressing undo expects that whole action reversed rather than
     * one write peeled off at a time, leaving the note half-changed.
     */
    void beginUndoTransaction() {
        if (undoTransactionDepth == 0) {
            continuousAiUndoOwner = null;
            pushBounded(undoStack, snapshotDocument());
            redoStack.clear();
            dispatchSelectionState();
        }
        undoTransactionDepth += 1;
    }

    void endUndoTransaction() {
        undoTransactionDepth = Math.max(0, undoTransactionDepth - 1);
    }

    /**
     * Opens a short, synchronous tool batch. Consecutive batches owned by the
     * same request share one toolbar undo entry; any intervening user mutation
     * clears that ownership in {@link #pushUndoSnapshot()}.
     */
    void beginAiUndoTransaction(String ownerId) {
        if (undoTransactionDepth != 0) {
            undoTransactionDepth += 1;
            return;
        }
        aiUndoTransactionOwner = ownerId == null ? "" : ownerId;
        pendingAiUndoSnapshot = aiUndoTransactionOwner.equals(continuousAiUndoOwner)
                ? null : snapshotDocument();
        undoTransactionDepth = 1;
    }

    void endAiUndoTransaction(String ownerId, boolean mutated) {
        if (undoTransactionDepth <= 0) return;
        undoTransactionDepth -= 1;
        if (undoTransactionDepth > 0) return;
        String normalized = ownerId == null ? "" : ownerId;
        if (!normalized.equals(aiUndoTransactionOwner)) {
            continuousAiUndoOwner = null;
        } else if (mutated) {
            if (pendingAiUndoSnapshot != null) {
                pushBounded(undoStack, pendingAiUndoSnapshot);
                dispatchSelectionState();
            }
            continuousAiUndoOwner = normalized;
            redoStack.clear();
        }
        aiUndoTransactionOwner = null;
        pendingAiUndoSnapshot = null;
    }

    private void pushBounded(Deque<DocumentSnapshot> stack, DocumentSnapshot snapshot) {
        if (stack.size() >= MAX_HISTORY) {
            stack.removeLast();
        }
        stack.push(snapshot);
        if (stack == undoStack && !placeholderUndoOwners.isEmpty()) {
            for (String flowId : new ArrayList<>(placeholderUndoOwners.keySet())) {
                if (!undoStack.contains(placeholderUndoOwners.get(flowId))) {
                    placeholderUndoOwners.remove(flowId);
                }
            }
        }
    }

    /**
     * Converts schemaVersion 1-4 text boxes into flows.
     *
     * <p>Those versions stored one entry per rendered fragment, each repeating the
     * whole unified source, with geometry in world coordinates. Fragments of one
     * flow are grouped by {@code flowId}; the lowest {@code flowIndex} supplies
     * the source and the anchor, whose world Y becomes a page-relative offset.
     * Anything derived is discarded and recomputed, so a note saved by an older
     * build also picks up later paginator fixes.
     */
    private static void migrateLegacyTextBoxes(JSONArray textBoxArray,
                                               Map<String, TextFlow> destination,
                                               float loadedPageHeight,
                                               float loadedPageGap) throws JSONException {
        if (textBoxArray == null) {
            return;
        }
        Map<String, JSONObject> heads = new LinkedHashMap<>();
        for (int index = 0; index < textBoxArray.length(); index++) {
            JSONObject entry = textBoxArray.getJSONObject(index);
            String id = entry.optString("id", "").trim();
            if (id.isEmpty()) {
                continue;
            }
            String flowId = entry.optString("flowId", id).trim();
            if (flowId.isEmpty()) {
                flowId = id;
            }
            JSONObject known = heads.get(flowId);
            if (known == null ||
                    entry.optInt("flowIndex", 0) < known.optInt("flowIndex", 0)) {
                heads.put(flowId, entry);
            }
        }
        for (Map.Entry<String, JSONObject> entry : heads.entrySet()) {
            JSONObject head = entry.getValue();
            String source = head.optString("source", "");
            if (source.length() > TextFlow.MAX_SOURCE_LENGTH) {
                throw new JSONException("Text flow source is too large");
            }
            double worldY = head.optDouble("y", 0);
            double worldX = head.optDouble("x", 0);
            if (Double.isNaN(worldY) || Double.isInfinite(worldY) ||
                    Double.isNaN(worldX) || Double.isInfinite(worldX)) {
                throw new JSONException("Text box geometry must be finite");
            }
            int pageIndex = 0;
            double yInPage = worldY;
            if (loadedPageHeight > 0) {
                double stride = loadedPageHeight + Math.max(0d, loadedPageGap);
                if (stride > 0) {
                    pageIndex = Math.max(0, Math.min(499, (int) (worldY / stride)));
                    yInPage = worldY - pageIndex * stride;
                }
            }
            destination.put(entry.getKey(), new TextFlow(
                    entry.getKey(),
                    NoteTextBox.Format.fromStorage(head.optString("format", "latex")),
                    source,
                    TextFlow.clampFontSize64(head.optDouble("fontSizeSp", 16)),
                    // Pre-0.10.1 notes had no stored leading; they pick up the
                    // tighter default, which is also what the estimator now assumes.
                    TextFlow.DEFAULT_LINE_HEIGHT,
                    Math.max(80d, head.optDouble("width", 360)),
                    pageIndex, worldX, yInPage));
        }
    }

    /** Recomputes fragments for every flow, e.g. after load or a size change. */
    private void rebuildAllFlows() {
        textBoxes.clear();
        for (TextFlow flow : textFlows.values()) {
            reflowFlow(flow);
        }
    }

    private DocumentSnapshot snapshotDocument() {
        // Completed strokes are immutable except while moving a selection. That
        // path copies the selected strokes before translating them, so undo can
        // share every untouched stroke instead of cloning every sampled point on
        // each pen-down. Restore still copies the snapshot before making it live.
        DocumentSnapshot snapshot = new DocumentSnapshot(new ArrayList<>(strokes), copyFlows(), pageCount);
        for (NoteImage image : images) snapshot.images.add(image.copy(false));
        return snapshot;
    }

    private List<TextFlow> copyFlows() {
        List<TextFlow> copy = new ArrayList<>();
        for (TextFlow flow : textFlows.values()) {
            copy.add(flow.copy());
        }
        return copy;
    }

    /** Replaces all flows and rebuilds every fragment from them. */
    private void replaceFlows(List<TextFlow> replacement) {
        textFlows.clear();
        textBoxes.clear();
        if (replacement == null) {
            return;
        }
        for (TextFlow flow : replacement) {
            textFlows.put(flow.id, flow.copy());
        }
        for (TextFlow flow : textFlows.values()) {
            reflowFlow(flow);
        }
    }

    private List<InkStroke> copyStrokes(List<InkStroke> source) {
        List<InkStroke> copy = new ArrayList<>();
        for (InkStroke stroke : source) {
            copy.add(stroke.copy());
        }
        return copy;
    }

    private List<NoteTextBox> copyTextBoxes(List<NoteTextBox> source) {
        List<NoteTextBox> copy = new ArrayList<>();
        for (NoteTextBox textBox : source) {
            copy.add(textBox.copy());
        }
        return copy;
    }

    private NoteTextBox findTextBox(String id) {
        if (id == null) {
            return null;
        }
        for (NoteTextBox textBox : textBoxes) {
            if (id.equals(textBox.id)) {
                return textBox;
            }
        }
        return null;
    }

    private List<NoteTextBox> findTextFlow(String flowId) {
        List<NoteTextBox> flow = new ArrayList<>();
        if (flowId == null) {
            return flow;
        }
        for (NoteTextBox textBox : textBoxes) {
            if (flowId.equals(textBox.flowId)) {
                flow.add(textBox);
            }
        }
        flow.sort((first, second) -> Integer.compare(first.flowIndex, second.flowIndex));
        return flow;
    }

    private void restoreSnapshot(DocumentSnapshot replacement) {
        placeholderUndoOwners.clear();
        strokes.clear();
        strokes.addAll(copyStrokes(replacement.strokes));
        pageCount = Math.max(1, replacement.pageCount);
        images.clear();
        for (NoteImage image : replacement.images) images.add(image.copy(false));
        replaceFlows(replacement.flows);
        recountPoints();
        // Invalidated here rather than trusting every caller to remember:
        // restoring replaces all strokes, so a stale cache would keep painting ink
        // the document no longer contains.
        inkCacheDirty = true;
    }

    private void recountPoints() {
        pointCount = 0;
        for (InkStroke stroke : strokes) {
            pointCount += stroke.points.size();
        }
    }

    private void clearSelectionInternal() {
        boolean hadSelection = !selectedStrokes.isEmpty() || !selectedImages.isEmpty() ||
                !selectionMaskPoints.isEmpty() || !aiSelectedTextFragmentIds.isEmpty() ||
                !aiSelectionMaskPoints.isEmpty() || selectedTextBoxId != null;
        selectedStrokes.clear();
        selectedImages.clear();
        resizingImage = null;
        lassoPoints.clear();
        selectionMaskPoints.clear();
        aiSelectedTextFragmentIds.clear();
        aiSelectionMaskPoints.clear();
        aiLassoCrossedPage = false;
        selectedTextBoxId = null;
        if (hadSelection) bumpAiSelectionRevision();
    }

    private void dispatchStats(float pressure, String inputStatus) {
        if (listener != null) {
            listener.onInkStatsChanged(strokes.size(), pointCount, pressure, inputStatus);
        }
    }

    private void dispatchSelectionState() {
        if (listener != null) {
            listener.onSelectionChanged(getSelectionCount(), canUndo(), canRedo());
            listener.onTextBoxSelectionChanged(selectedTextBoxId);
        }
    }

    private void dispatchViewportState(String status) {
        if (listener != null) {
            listener.onViewportChanged(getCurrentPage(), pageCount, getZoomPercent(), status);
        }
    }

    private void dispatchTextBoxesChanged() {
        if (listener != null) {
            listener.onTextBoxesChanged(copyTextBoxes(textBoxes));
        }
    }

    private void notifyDocumentChanged() {
        documentGeneration++;
        if (listener != null) {
            listener.onDocumentChanged();
        }
    }

    long documentGeneration() { return documentGeneration; }
    void setTypographyCasInFlight(boolean value) {
        boolean wasInFlight = typographyCasInFlight;
        if (value) {
            if (!wasInFlight) {
                deferredTypographyHeights.clear();
                deferredTypographyHeightLimit = Math.max(128, textBoxes.size() + 128);
                deferredTypographyHeightOverflow = false;
            }
            typographyCasInFlight = true;
            return;
        }
        typographyCasInFlight = false;
        if (!wasInFlight) return;
        List<DeferredTypographyHeight> deferred =
                new ArrayList<>(deferredTypographyHeights.values());
        boolean overflowed = deferredTypographyHeightOverflow;
        deferredTypographyHeights.clear();
        deferredTypographyHeightLimit = 0;
        deferredTypographyHeightOverflow = false;
        for (DeferredTypographyHeight measurement : deferred) {
            if (isDeferredTypographyHeightCurrent(measurement)) {
                applyMeasuredFragmentHeight(measurement.fragmentId,
                        measurement.renderLayoutEpoch, measurement.measuredHeightDp);
            }
        }
        if (overflowed) {
            deferredTypographyRemeasureRequired = true;
            dispatchTextBoxesChanged();
        }
    }

    boolean consumeDeferredTypographyRemeasureRequired() {
        boolean required = deferredTypographyRemeasureRequired;
        deferredTypographyRemeasureRequired = false;
        return required;
    }

    private boolean isDeferredTypographyHeightCurrent(DeferredTypographyHeight measurement) {
        if (measurement == null) return false;
        TextFlow flow = textFlows.get(measurement.flowId);
        NoteTextBox fragment = findTextBox(measurement.fragmentId);
        return flow != null && fragment != null && flow.id.equals(fragment.flowId) &&
                flow.renderLayoutEpoch == measurement.renderLayoutEpoch &&
                fragment.renderLayoutEpoch == measurement.renderLayoutEpoch &&
                flow.format == measurement.format && fragment.format == measurement.format &&
                measurement.flowSource.equals(flow.source) &&
                measurement.fragmentSource.equals(fragment.fragmentSource) &&
                flow.effectiveMarkdownProfileVersion() == measurement.markdownProfileVersion &&
                fragment.effectiveMarkdownProfileVersion() == measurement.markdownProfileVersion &&
                Float.compare(flow.width, measurement.flowWidth) == 0 &&
                Float.compare(fragment.width, measurement.fragmentWidth) == 0 &&
                Float.compare(flow.fontSizeSp, measurement.fontSizeSp) == 0 &&
                Float.compare(flow.lineHeight, measurement.lineHeight) == 0;
    }

    TypographySwitchCandidate prepareTypographySwitch(String flowId, int targetProfile)
            throws IOException {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("排版预览必须从主线程准备");
        ensurePageGeometry();
        if (isUserInteractionActive() || (targetProfile != 1 && targetProfile != 2))
            throw new IOException("当前纸面正在编辑，请稍后重试");
        TextFlow current = textFlows.get(flowId);
        if (current == null || current.format != NoteTextBox.Format.MARKDOWN)
            throw new IOException("请选择 Markdown 文字流");
        int baseProfile = current.effectiveMarkdownProfileVersion();
        if (targetProfile == baseProfile) throw new IOException("当前已是所选排版");
        TextFlow candidateFlow = current.copy();
        candidateFlow.setMarkdownProfileVersion(targetProfile);
        candidateFlow.clearRenderHeightFailure();
        candidateFlow.heightCorrection = 1f;
        candidateFlow.heightCorrectionPasses = 0;
        candidateFlow.clearMeasuredMermaidHeights();
        int oldPageCount = pageCount;
        TextFlow baselineFlow = current.copy();
        List<TextFragmentLayout> baselineLayouts;
        List<TextFragmentLayout> layouts;
        try {
            baselineLayouts = prepareTextFlowLayouts(baselineFlow);
            layouts = prepareTextFlowLayouts(candidateFlow);
        } catch (TextFlowCapacity.Rejection failure) {
            throw new IOException(localizedLayoutFailureMessage(failure.failure), failure);
        } finally { pageCount = oldPageCount; }
        int baselinePageCount = Math.max(oldPageCount, baselineFlow.lastLayoutPageCount);
        int candidatePageCount = Math.max(oldPageCount, candidateFlow.lastLayoutPageCount);
        if (baselinePageCount > 500 || candidatePageCount > 500 ||
                baselineLayouts.isEmpty() || layouts.isEmpty())
            throw new IOException(getContext().getString(R.string.canvas_typography_measurement_failed));
        // Safety remains based on the original live paper boxes. Refining this
        // detached before-layout never expands the collision baseline.
        validateTypographyLayoutDelta(current.id, findTextFlow(current.id), layouts);

        PdfExportSnapshot before = createTypographyCandidateSnapshot(
                baselineFlow, baselineLayouts, baselinePageCount);
        final PdfExportSnapshot after;
        try { after = createTypographyCandidateSnapshot(candidateFlow, layouts, candidatePageCount); }
        catch (IOException | RuntimeException failure) {
            before.close();
            throw failure;
        }
        return new TypographySwitchCandidate(flowId, current.source, current.format,
                baseProfile, targetProfile, documentGeneration, noteSchemaVersion,
                candidatePageCount, baselineFlow, baselineLayouts, baselinePageCount,
                candidateFlow, layouts, before, after);
    }

    /**
     * Measures and refines a detached typography candidate before the UI may
     * enable confirmation. Each refinement lays out the candidate copy again,
     * rechecks the new footprint against live paper, and rebuilds the complete
     * candidate snapshot. Live source, anchors, page count, and revision remain
     * untouched until {@link #commitTypographySwitch(TypographySwitchCandidate)}.
     */
    TypographyPreviewHandle prepareTypographySwitchPreviewAsync(
            TypographySwitchCandidate candidate, FrameLayout host,
            TypographyPreparationCallback callback) {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("排版预览准备必须从主线程启动");
        if (candidate == null || host == null || callback == null) {
            if (candidate != null) candidate.measured = false;
            if (callback != null) callback.onFailure(new IOException(
                    getContext().getString(R.string.canvas_typography_measurement_failed)));
            return new TypographyPreviewHandle(candidate);
        }
        TypographyPreviewHandle handle = new TypographyPreviewHandle(candidate);
        candidate.measured = false;
        prepareTypographyBaselinePass(candidate, host, callback, handle,
                candidate.before, 0);
        return handle;
    }

    private void prepareTypographyBaselinePass(
            TypographySwitchCandidate candidate, FrameLayout host,
            TypographyPreparationCallback callback, TypographyPreviewHandle handle,
            PdfExportSnapshot snapshot, int pass) {
        if (handle.isCancelled()) return;
        if (!isTypographyCandidateCurrent(candidate)) {
            finishTypographyPreparationFailure(candidate, handle, callback,
                    new IOException(getContext().getString(R.string.canvas_typography_stale)));
            return;
        }
        if (snapshot == null || snapshot.isClosed()) {
            finishTypographyPreparationFailure(candidate, handle, callback,
                    new IOException(getContext().getString(
                            R.string.canvas_typography_measurement_failed)));
            return;
        }
        if (!handle.setActive(snapshot)) return;
        snapshot.renderPagesWithTextAsync(0, snapshot.getPageCount() - 1, 1000, host,
                new PdfExportSnapshot.PageSequenceCallback() {
                    @Override public void onPageRendered(int page, Bitmap bitmap) {
                        if (!bitmap.isRecycled()) bitmap.recycle();
                    }
                    @Override public void onFailure(Exception error) {
                        if (handle.owns(snapshot))
                            finishTypographyPreparationFailure(candidate, handle, callback, error);
                    }
                    @Override public void onComplete() {
                        if (!handle.owns(snapshot)) return;
                        if (!isTypographyCandidateCurrent(candidate)) {
                            finishTypographyPreparationFailure(candidate, handle, callback,
                                    new IOException(getContext().getString(
                                            R.string.canvas_typography_stale)));
                            return;
                        }
                        Map<String, Float> measured = snapshot.candidateMeasuredWorldHeights();
                        boolean needsRefinement = false;
                        float requiredMultiplier = 1f;
                        for (int i = 0; i < candidate.baselineLayouts.size(); i++) {
                            TextFragmentLayout layout = candidate.baselineLayouts.get(i);
                            String id = candidate.flowId + "-typography-preview-" + i;
                            Float actual = measured.get(id);
                            if (actual == null || !Float.isFinite(actual) || actual <= 0f ||
                                    layout.height <= 0f) {
                                finishTypographyPreparationFailure(candidate, handle, callback,
                                        new IOException(getContext().getString(
                                                R.string.canvas_typography_measurement_failed)));
                                return;
                            }
                            boolean skipped = snapshot.wasCandidateFragmentSkipped(id);
                            if (skipped || actual > layout.height * MEASURED_HEIGHT_TOLERANCE) {
                                needsRefinement = true;
                                requiredMultiplier = Math.max(requiredMultiplier,
                                        actual / layout.height * 1.04f);
                            }
                        }
                        if (!needsRefinement) {
                            if (!isTypographyCandidateCurrent(candidate)) {
                                finishTypographyPreparationFailure(candidate, handle, callback,
                                        new IOException(getContext().getString(
                                                R.string.canvas_typography_stale)));
                                return;
                            }
                            // Keep this final measured baseline snapshot for the
                            // comparison preview. It is detached and does not alter
                            // the live collision/source/CAS baseline.
                            prepareTypographySwitchPreviewPass(candidate, host, callback,
                                    handle, candidate.after, 0);
                            return;
                        }
                        if (pass >= MAX_HEIGHT_CORRECTION_PASSES) {
                            finishTypographyPreparationFailure(candidate, handle, callback,
                                    new IOException(getContext().getString(
                                            R.string.canvas_typography_measurement_failed)));
                            return;
                        }
                        TextFlow flow = candidate.baselineFlow;
                        flow.heightCorrection = Math.min(MAX_HEIGHT_CORRECTION,
                                flow.heightCorrection * Math.max(1.02f, requiredMultiplier));
                        flow.heightCorrectionPasses = pass + 1;
                        flow.clearMeasuredMermaidHeights();
                        final List<TextFragmentLayout> relaid;
                        try {
                            int savedPageCount = pageCount;
                            try { relaid = layoutFlow(flow); }
                            finally { pageCount = savedPageCount; }
                            TextFlowCapacity.Failure failure = TextFlowCapacity.checkLayout(
                                    flow.source, flow.lastLayoutPageCount,
                                    flow.lastLayoutComplete, flow.lastLayoutFailureReason);
                            if (failure != TextFlowCapacity.Failure.NONE || relaid.isEmpty() ||
                                    flow.lastLayoutPageCount > 500)
                                throw new IOException(getContext().getString(
                                        R.string.canvas_typography_measurement_failed));
                            if (!isTypographyCandidateCurrent(candidate))
                                throw new IOException(getContext().getString(
                                        R.string.canvas_typography_stale));
                            candidate.baselineLayouts = new ArrayList<>(relaid);
                            candidate.baselinePageCount = Math.max(pageCount, flow.lastLayoutPageCount);
                            if (candidate.baselinePageCount > 500)
                                throw new IOException(getContext().getString(
                                        R.string.canvas_typography_measurement_failed));
                            PdfExportSnapshot next = createTypographyCandidateSnapshot(flow,
                                    candidate.baselineLayouts, candidate.baselinePageCount);
                            PdfExportSnapshot previous = candidate.before;
                            candidate.before = next;
                            if (!handle.setActive(next)) {
                                next.close();
                                return;
                            }
                            previous.close();
                            prepareTypographyBaselinePass(candidate, host, callback,
                                    handle, next, pass + 1);
                        } catch (Exception error) {
                            String message = isTypographyCandidateCurrent(candidate)
                                    ? getContext().getString(
                                            R.string.canvas_typography_measurement_failed)
                                    : getContext().getString(R.string.canvas_typography_stale);
                            finishTypographyPreparationFailure(candidate, handle, callback,
                                    new IOException(message, error));
                        }
                    }
                });
    }

    private void prepareTypographySwitchPreviewPass(
            TypographySwitchCandidate candidate, FrameLayout host,
            TypographyPreparationCallback callback, TypographyPreviewHandle handle,
            PdfExportSnapshot snapshot, int pass) {
        if (handle.isCancelled()) return;
        if (!isTypographyCandidateCurrent(candidate)) {
            finishTypographyPreparationFailure(candidate, handle, callback,
                    new IOException(getContext().getString(R.string.canvas_typography_stale)));
            return;
        }
        if (snapshot == null || snapshot.isClosed()) {
            finishTypographyPreparationFailure(candidate, handle, callback,
                    new IOException(getContext().getString(
                            R.string.canvas_typography_measurement_failed)));
            return;
        }
        if (!handle.setActive(snapshot)) return;
        snapshot.renderPagesWithTextAsync(0, snapshot.getPageCount() - 1, 1000, host,
                new PdfExportSnapshot.PageSequenceCallback() {
                    @Override public void onPageRendered(int page, Bitmap bitmap) {
                        if (!bitmap.isRecycled()) bitmap.recycle();
                    }

                    @Override public void onFailure(Exception error) {
                        if (handle.owns(snapshot))
                            finishTypographyPreparationFailure(candidate, handle, callback, error);
                    }

                    @Override public void onComplete() {
                        if (!handle.owns(snapshot)) return;
                        if (!isTypographyCandidateCurrent(candidate)) {
                            finishTypographyPreparationFailure(candidate, handle, callback,
                                    new IOException(getContext().getString(
                                            R.string.canvas_typography_stale)));
                            return;
                        }
                        Map<String, Float> measured = snapshot.candidateMeasuredWorldHeights();
                        boolean needsRefinement = false;
                        float requiredMultiplier = 1f;
                        for (int i = 0; i < candidate.layouts.size(); i++) {
                            TextFragmentLayout layout = candidate.layouts.get(i);
                            String id = candidate.flowId + "-typography-preview-" + i;
                            Float actual = measured.get(id);
                            if (actual == null || !Float.isFinite(actual) || actual <= 0f ||
                                    layout.height <= 0f) {
                                finishTypographyPreparationFailure(candidate, handle, callback,
                                        new IOException(getContext().getString(
                                                R.string.canvas_typography_measurement_failed)));
                                return;
                            }
                            boolean skipped = snapshot.wasCandidateFragmentSkipped(id);
                            if (skipped || actual > layout.height * MEASURED_HEIGHT_TOLERANCE) {
                                needsRefinement = true;
                                requiredMultiplier = Math.max(requiredMultiplier,
                                        actual / layout.height * 1.04f);
                            }
                        }
                        if (!needsRefinement) {
                            try {
                                // The final measured pass always repeats all live-paper
                                // footprint, collision, crop and PDF ROI checks.
                                validateTypographyLayoutDelta(candidate.flowId,
                                        findTextFlow(candidate.flowId), candidate.layouts);
                            } catch (Exception error) {
                                finishTypographyPreparationFailure(candidate, handle, callback,
                                        new IOException(getContext().getString(
                                                R.string.canvas_typography_measurement_failed), error));
                                return;
                            }
                            if (!isTypographyCandidateCurrent(candidate)) {
                                finishTypographyPreparationFailure(candidate, handle, callback,
                                        new IOException(getContext().getString(
                                                R.string.canvas_typography_stale)));
                                return;
                            }
                            handle.completeReady(candidate, callback);
                            return;
                        }
                        candidate.measured = false;
                        if (pass >= MAX_HEIGHT_CORRECTION_PASSES) {
                            finishTypographyPreparationFailure(candidate, handle, callback,
                                    new IOException(getContext().getString(
                                            R.string.canvas_typography_measurement_failed)));
                            return;
                        }

                        TextFlow flow = candidate.candidateFlow;
                        flow.heightCorrection = Math.min(MAX_HEIGHT_CORRECTION,
                                flow.heightCorrection * Math.max(1.02f, requiredMultiplier));
                        flow.heightCorrectionPasses = pass + 1;
                        flow.clearMeasuredMermaidHeights();
                        final List<TextFragmentLayout> relaid;
                        try {
                            int savedPageCount = pageCount;
                            try { relaid = layoutFlow(flow); }
                            finally { pageCount = savedPageCount; }
                            TextFlowCapacity.Failure failure = TextFlowCapacity.checkLayout(
                                    flow.source, flow.lastLayoutPageCount,
                                    flow.lastLayoutComplete, flow.lastLayoutFailureReason);
                            if (failure != TextFlowCapacity.Failure.NONE || relaid.isEmpty() ||
                                    flow.lastLayoutPageCount > 500)
                                throw new IOException(getContext().getString(
                                        R.string.canvas_typography_measurement_failed));
                            validateTypographyLayoutDelta(candidate.flowId,
                                    findTextFlow(candidate.flowId), relaid);
                            if (!isTypographyCandidateCurrent(candidate))
                                throw new IOException(getContext().getString(
                                        R.string.canvas_typography_stale));
                            int relaidPageCount = Math.max(pageCount, flow.lastLayoutPageCount);
                            if (relaidPageCount > 500)
                                throw new IOException(getContext().getString(
                                        R.string.canvas_typography_measurement_failed));
                            candidate.layouts = new ArrayList<>(relaid);
                            candidate.candidatePageCount = relaidPageCount;
                            PdfExportSnapshot next = createTypographyCandidateSnapshot(flow,
                                    candidate.layouts, candidate.candidatePageCount);
                            PdfExportSnapshot previous = candidate.after;
                            candidate.after = next;
                            if (!handle.setActive(next)) {
                                next.close();
                                return;
                            }
                            previous.close();
                            prepareTypographySwitchPreviewPass(candidate, host, callback,
                                    handle, next, pass + 1);
                        } catch (Exception error) {
                            String message = isTypographyCandidateCurrent(candidate)
                                    ? getContext().getString(
                                            R.string.canvas_typography_measurement_failed)
                                    : getContext().getString(R.string.canvas_typography_stale);
                            finishTypographyPreparationFailure(candidate, handle, callback,
                                    new IOException(message, error));
                        }
                    }
                });
    }

    private void finishTypographyPreparationFailure(TypographySwitchCandidate candidate,
            TypographyPreviewHandle handle, TypographyPreparationCallback callback,
            Exception error) {
        if (!handle.finish()) return;
        candidate.measured = false;
        candidate.before.close();
        if (candidate.after != candidate.before) candidate.after.close();
        handle.deliverFailure(callback, error);
    }

    private boolean isTypographyCandidateCurrent(TypographySwitchCandidate candidate) {
        if (candidate == null || documentGeneration != candidate.baseDocumentGeneration) return false;
        TextFlow current = textFlows.get(candidate.flowId);
        return current != null && current.format == candidate.format &&
                candidate.source.equals(current.source) &&
                current.effectiveMarkdownProfileVersion() == candidate.baseProfile &&
                candidate.candidateFlow.effectiveMarkdownProfileVersion() == candidate.targetProfile;
    }

    private PdfExportSnapshot createTypographyCandidateSnapshot(TextFlow replacement,
            List<TextFragmentLayout> layouts, int replacementPageCount) throws IOException {
        List<InkStroke> strokeCopies = new ArrayList<>(strokes.size());
        for (InkStroke stroke : strokes) strokeCopies.add(stroke.copy());
        List<NoteImage> imageCopies = new ArrayList<>(images.size());
        for (NoteImage image : images) imageCopies.add(image.copy(false));
        List<NoteTextBox> textCopies = new ArrayList<>();
        for (NoteTextBox box : textBoxes) if (!replacement.id.equals(box.flowId)) textCopies.add(box.copy());
        for (int i = 0; i < layouts.size(); i++) {
            TextFragmentLayout layout = layouts.get(i);
            textCopies.add(new NoteTextBox(replacement.id + "-typography-preview-" + i,
                    replacement.id, i, layouts.size(), replacement.format, replacement.source,
                    layout.source, replacement.fontSizeSp, replacement.lineHeight,
                    layout.pageIndex, layout.x, layout.y, layout.width, layout.height,
                    replacement.effectiveMarkdownProfileVersion()));
        }
        PdfBackground backgroundCopy = pdfBackground == null ? null : pdfBackground.copyFor(this);
        try {
            PdfPageGeometry geometry = resolvePdfPageGeometry(backgroundCopy);
            return new PdfExportSnapshot(this, replacementPageCount, pageWidth, pageHeight,
                    pageGap, getResources().getDisplayMetrics().density, pageStyle, geometry,
                    strokeCopies, imageCopies, textCopies, backgroundCopy, replacement.id);
        } catch (IOException | RuntimeException failure) {
            if (backgroundCopy != null) backgroundCopy.close();
            throw failure;
        }
    }

    private void validateTypographyLayoutDelta(String flowId, List<NoteTextBox> oldBoxes,
                                              List<TextFragmentLayout> candidateLayouts)
            throws IOException {
        final float safety = dp(4f);
        Map<Integer, List<RectF>> oldByPage = new LinkedHashMap<>();
        for (NoteTextBox box : oldBoxes) {
            oldByPage.computeIfAbsent(box.pageIndex, ignored -> new ArrayList<>())
                    .add(new RectF(box.x, box.y, box.x + box.width, box.y + box.height));
        }
        Map<Integer, List<RectF>> candidateByPage = new LinkedHashMap<>();
        for (TextFragmentLayout layout : candidateLayouts) {
            candidateByPage.computeIfAbsent(layout.pageIndex, ignored -> new ArrayList<>())
                    .add(new RectF(layout.x, layout.y, layout.x + layout.width, layout.y + layout.height));
        }
        Map<Integer, List<RectF>> newFootprints = new LinkedHashMap<>();
        for (Map.Entry<Integer, List<RectF>> entry : candidateByPage.entrySet()) {
            int page = entry.getKey();
            List<RectF> oldRects = oldByPage.getOrDefault(page, Collections.emptyList());
            ArrayList<RectF> delta = new ArrayList<>();
            for (RectF candidate : entry.getValue()) {
                delta.addAll(newFootprintRegions(candidate, oldRects, safety));
            }
            newFootprints.put(page, delta);
        }

        for (Map.Entry<Integer, List<RectF>> entry : candidateByPage.entrySet()) {
            int page = entry.getKey();
            RectF pageBounds = new RectF(0f, pageTop(page), pageWidth, pageTop(page) + pageHeight);
            List<RectF> oldRects = oldByPage.getOrDefault(page, Collections.emptyList());
            for (RectF candidate : entry.getValue()) {
                if (hasNewOutsideArea(candidate, oldRects, pageBounds))
                    throw new IOException("新版排版会增加纸面裁切，请先调整文字宽度或内容");
            }

            if (page < pdfPageCount) {
                if (pdfBackground == null || !pdfBackground.hasPage(page))
                    throw new IOException("PDF页面资源不可用，无法安全检查排版");
                // Force a real PDF ROI decode even when the old typography already
                // occupied all of the candidate footprint; do not reject old ink.
                RectF probe = new RectF(entry.getValue().get(0));
                pdfBackground.hasInkInPageRect(page, toPageLocal(probe, page), pageWidth, pageHeight);
            }
            List<RectF> newAreas = newFootprints.getOrDefault(page, Collections.emptyList());
            if (newAreas.isEmpty()) continue;
            for (NoteTextBox other : textBoxes) {
                if (flowId.equals(other.flowId) || other.pageIndex != page) continue;
                RectF obstacle = new RectF(other.x, other.y, other.x + other.width, other.y + other.height);
                if (anyIntersects(newAreas, obstacle))
                    throw new IOException("新版排版会与纸面文字重叠，请先调整落点");
            }
            RectF pageWorld = new RectF(0f, pageBounds.top, pageWidth, pageBounds.bottom);
            for (InkStroke stroke : strokes) {
                if (stroke.points.isEmpty()) continue;
                RectF bounds = strokeBounds(stroke, true);
                if (RectF.intersects(bounds, pageWorld) && anyIntersects(newAreas, bounds))
                    throw new IOException("新版排版会与手写内容重叠，请先调整落点");
            }
            for (NoteImage image : images) {
                if (image.page != page) continue;
                RectF obstacle = new RectF(image.x, pageTop(page) + image.y,
                        image.x + image.width, pageTop(page) + image.y + image.height);
                if (anyIntersects(newAreas, obstacle))
                    throw new IOException("新版排版会与图片重叠，请先调整落点");
            }
            if (page < pdfPageCount) {
                for (RectF area : newAreas) {
                    RectF local = toPageLocal(area, page);
                    if (pdfBackground.hasInkInPageRect(page, local, pageWidth, pageHeight))
                        throw new IOException("新版排版会与第" + (page + 1) + "页PDF内容重叠");
                }
            }
        }
    }

    static List<RectF> newFootprintRegions(RectF candidate, List<RectF> before, float safety) {
        RectF expanded = new RectF(candidate);
        expanded.inset(-safety, -safety);
        ArrayList<RectF> covered = new ArrayList<>(before.size());
        for (RectF rect : before) { RectF copy = new RectF(rect); copy.inset(-safety, -safety); covered.add(copy); }
        return uncoveredRects(expanded, covered);
    }

    static boolean hasNewOutsideArea(RectF candidate, List<RectF> before, RectF pageBounds) {
        for (RectF delta : uncoveredRects(candidate, before)) {
            if (delta.left < pageBounds.left || delta.top < pageBounds.top ||
                    delta.right > pageBounds.right || delta.bottom > pageBounds.bottom) return true;
        }
        return false;
    }

    static List<RectF> uncoveredRects(RectF source, List<RectF> covers) {
        ArrayList<RectF> pieces = new ArrayList<>();
        if (source == null || source.isEmpty()) return pieces;
        pieces.add(new RectF(source));
        for (RectF cover : covers) {
            ArrayList<RectF> next = new ArrayList<>();
            for (RectF piece : pieces) {
                if (!RectF.intersects(piece, cover)) { next.add(piece); continue; }
                float left = Math.max(piece.left, cover.left), top = Math.max(piece.top, cover.top);
                float right = Math.min(piece.right, cover.right), bottom = Math.min(piece.bottom, cover.bottom);
                if (piece.top < top) next.add(new RectF(piece.left, piece.top, piece.right, top));
                if (bottom < piece.bottom) next.add(new RectF(piece.left, bottom, piece.right, piece.bottom));
                if (piece.left < left) next.add(new RectF(piece.left, top, left, bottom));
                if (right < piece.right) next.add(new RectF(right, top, piece.right, bottom));
            }
            pieces = next;
            if (pieces.isEmpty()) break;
        }
        return pieces;
    }

    private static boolean anyIntersects(List<RectF> regions, RectF obstacle) {
        if (obstacle == null || !finiteRect(obstacle)) throw new IllegalArgumentException("Invalid collision bounds");
        for (RectF region : regions) if (RectF.intersects(region, obstacle)) return true;
        return false;
    }

    private static boolean finiteRect(RectF rect) {
        return Float.isFinite(rect.left) && Float.isFinite(rect.top) &&
                Float.isFinite(rect.right) && Float.isFinite(rect.bottom) && !rect.isEmpty();
    }

    private RectF toPageLocal(RectF world, int page) {
        return new RectF(world.left, world.top - pageTop(page), world.right, world.bottom - pageTop(page));
    }

    boolean validateTypographyMeasurements(TypographySwitchCandidate candidate,
                                           PdfExportSnapshot snapshot) {
        if (candidate != null) candidate.measured = false;
        if (candidate == null || snapshot == null || !candidate.flowId.equals(snapshot.candidateFlowId)
                || !isTypographyCandidateCurrent(candidate))
            return false;
        Map<String, Float> measured = snapshot.candidateMeasuredWorldHeights();
        for (int i = 0; i < candidate.layouts.size(); i++) {
            TextFragmentLayout layout = candidate.layouts.get(i);
            String id = candidate.flowId + "-typography-preview-" + i;
            Float height = measured.get(id);
            if (height == null || !Float.isFinite(height) || height <= 0f ||
                    snapshot.wasCandidateFragmentSkipped(id) ||
                    height > layout.height * MEASURED_HEIGHT_TOLERANCE)
                return false;
        }
        candidate.measured = true;
        return true;
    }

    private void ensureTypographyCandidateSafe(TypographySwitchCandidate candidate)
            throws IOException {
        if (candidate == null || !candidate.measured || candidate.accepted ||
                candidate.after == null || candidate.after.isClosed() ||
                !isTypographyCandidateCurrent(candidate) || candidate.candidatePageCount < pageCount ||
                candidate.candidatePageCount > 500 ||
                !validateTypographyMeasurements(candidate, candidate.after)) {
            throw new IOException(getContext().getString(R.string.canvas_typography_stale));
        }
        try {
            validateTypographyLayoutDelta(candidate.flowId,
                    findTextFlow(candidate.flowId), candidate.layouts);
        } catch (IOException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new IOException(getContext().getString(
                    R.string.canvas_typography_measurement_failed), error);
        }
        if (!isTypographyCandidateCurrent(candidate))
            throw new IOException(getContext().getString(R.string.canvas_typography_stale));
    }

    String typographyCandidateJson(TypographySwitchCandidate candidate, String noteId, String title)
            throws IOException {
        ensureTypographyCandidateSafe(candidate);
        try {
            JSONObject document = new JSONObject(toJsonDocument(noteId, title).toString());
            JSONArray flows = document.optJSONArray("textFlows");
            boolean found = false;
            for (int i = 0; flows != null && i < flows.length(); i++) {
                JSONObject flow = flows.getJSONObject(i);
                if (!candidate.flowId.equals(flow.optString("id"))) continue;
                if (!candidate.source.equals(flow.optString("source")) ||
                        !"markdown".equals(flow.optString("format")))
                    throw new IOException(getContext().getString(R.string.canvas_typography_stale));
                if (candidate.targetProfile == 2) flow.put("markdownProfileVersion", 2);
                else flow.remove("markdownProfileVersion");
                found = true;
                break;
            }
            if (!found) throw new IOException(getContext().getString(R.string.canvas_typography_stale));
            if (candidate.targetProfile == 2) document.put("schemaVersion", Math.max(10,noteSchemaVersion));
            document.put("pageCount", candidate.candidatePageCount);
            NoteStore.validateDocument(document);
            return NoteJsonCodec.stringify(document);
        } catch (IOException error) { throw error; }
        catch (Exception error) {
            throw new IOException(getContext().getString(
                    R.string.canvas_typography_measurement_failed), error);
        }
    }

    TextEditResult commitTypographySwitch(TypographySwitchCandidate candidate) {
        if (candidate == null || !candidate.measured || candidate.accepted ||
                documentGeneration != candidate.baseDocumentGeneration ||
                isUserInteractionActive()) return TextEditResult.rejected(
                TextFlowCapacity.Failure.UNPLACEABLE_BLOCK);
        try { ensureTypographyCandidateSafe(candidate); }
        catch (IOException | RuntimeException unsafe) {
            candidate.measured = false;
            return TextEditResult.rejected(TextFlowCapacity.Failure.UNPLACEABLE_BLOCK);
        }
        TextFlow current = textFlows.get(candidate.flowId);
        if (current == null || current.format != candidate.format ||
                !current.source.equals(candidate.source) ||
                current.effectiveMarkdownProfileVersion() != candidate.baseProfile)
            return TextEditResult.rejected(TextFlowCapacity.Failure.UNPLACEABLE_BLOCK);
        candidate.accepted = true;
        typographyCasInFlight = false;
        deferredTypographyHeights.clear();
        deferredTypographyHeightLimit = 0;
        deferredTypographyHeightOverflow = false;
        deferredTypographyRemeasureRequired = false;
        pushUndoSnapshot();
        textFlows.put(candidate.flowId, candidate.candidateFlow);
        noteSchemaVersion = candidate.targetProfile == 2 ? Math.max(10,candidate.baseSchemaVersion) : candidate.baseSchemaVersion;
        pageCount = candidate.candidatePageCount;
        reflowFlow(candidate.candidateFlow, candidate.layouts);
        dispatchTextBoxesChanged();
        dispatchSelectionState();
        notifyDocumentChanged();
        return TextEditResult.committed();
    }

    private float dp(float value) {
        if (cachedDensity <= 0f) {
            cachedDensity = getResources().getDisplayMetrics().density;
        }
        return value * cachedDensity;
    }

    private float densityScale() {
        return Math.max(0.1f, dp(1f));
    }

    /**
     * Exposes the canvas to model tools through a deliberately narrow surface.
     *
     * <p>Handwriting is readable (as clustered bounding boxes) but never writable:
     * strokes carry spatial relationships the user drew by hand, and without
     * recognition a model has no basis for deciding where they belong.
     *
     * @param taskSelection selection this task refers to, captured when the
     *                      request was sent so later edits cannot move the anchor
     *                      midway through a task
     */
    NoteToolContext createToolContext(RectF taskSelection) {
        return new CanvasToolContext(taskSelection);
    }

    private final class CanvasToolContext implements NoteToolContext {
        private final RectF selection;

        CanvasToolContext(RectF selection) {
            this.selection = selection == null ? null : new RectF(selection);
        }

        @Override
        public JSONObject readPageMap(int focusPageIndex, boolean fullDetail) {
            ensurePageGeometry();
            try {
                return PageMap.build(strokes, textBoxes, copyFlows(), pageCount,
                        pageWidth, pageHeight, pageGap, densityScale(),
                        focusPageIndex, selection, fullDetail);
            } catch (JSONException failure) {
                return new JSONObject();
            }
        }

        @Override
        public PlacementResolver.Placement resolvePlacement(JSONObject placement) {
            ensurePageGeometry();
            PlacementResolver resolver = new PlacementResolver(pageWidth, pageHeight,
                    pageGap, densityScale(), pageCount);
            try {
                PlacementResolver.Placement resolved = resolver.resolve(placement, new PlacementResolver.AnchorLookup() {
                    @Override
                    public RectF boundsOf(String name) {
                        return resolveAnchorBounds(name, selection);
                    }

                    @Override
                    public RectF freeRegionOf(int pageIndex, String slot) {
                        return largestFreeRegion(pageIndex);
                    }
                });
                if (resolved.pageIndex < pdfPageCount) {
                    if (pageCount >= 500) throw new PlacementResolver.Failure("笔记已达 500 页，请在已有空白页放置解释");
                    return new PlacementResolver.Placement(pageCount, dp(16), dp(16), resolved.width,
                            "PDF 原文不覆盖；已改为第 " + (pageCount + 1) + " 页空白附注页");
                }
                return resolved;
            } catch (JSONException failure) {
                throw new PlacementResolver.Failure("placement 解析失败");
            }
        }

        @Override
        public int selectionPageIndex() {
            return selection == null ? -1
                    : clampPageIndex(pageIndexForWorldY(selection.centerY()));
        }

        @Override
        public RectF selectionBounds() {
            return selection == null ? null : new RectF(selection);
        }

        @Override
        public int pageCount() {
            return pageCount;
        }

        @Override
        public JSONObject createTextFlow(String content, NoteTextBox.Format format,
                                         PlacementResolver.Placement placement) {
            if (isUserInteractionActive()) {
                return null;
            }
            ensurePageGeometry();
            PaperFigure figure = format == NoteTextBox.Format.MARKDOWN ? PaperFigure.parseBlock(content) : null;
            if (format == NoteTextBox.Format.MARKDOWN && (figure != null || content.trim().startsWith("```mermaid\n"))) {
                // Only automatic insertion avoids obstacles. A later manual drag
                // remains under the user's control, just like other note objects.
                float margin = dp(16);
                float width = clamp(placement.width, dp(180), pageWidth - margin * 2f);
                if (figure != null) {
                    float available = pageHeight - 2 * margin - dp(24);
                    float figureHeight = PaperFigureView.heightForWidth(figure, width);
                    if (figureHeight > available) width *= available / figureHeight;
                }
                float x = clamp(placement.xInPage, margin, pageWidth - width - margin);
                float height = Math.max(dp(72), dp(20) + estimateTextBlockHeight(format,
                        content, width, 16f, TextFlow.DEFAULT_LINE_HEIGHT, null));
                List<RectF> obstacles = new ArrayList<>();
                for (InkStroke stroke : strokes) {
                    if (!stroke.points.isEmpty()) obstacles.add(strokeBounds(stroke, true));
                }
                for (NoteTextBox box : textBoxes) {
                    obstacles.add(new RectF(box.x, box.y, box.x + box.width, box.y + box.height));
                }
                if (figure != null) {
                    for (NoteImage image : images) {
                        float imageTop = pageTop(image.page) + image.y;
                        obstacles.add(new RectF(image.x, imageTop, image.x + image.width, imageTop + image.height));
                    }
                }
                int page = placement.pageIndex;
                float localY = Math.max(margin, placement.yInPage);
                boolean found = false;
                while (page < 500) {
                    if (localY + height > pageHeight - margin) {
                        page++;
                        localY = margin;
                        continue;
                    }
                    float y = pageTop(page) + localY;
                    RectF candidate = new RectF(x, y, x + width, y + height);
                    float nextY = y;
                    for (RectF obstacle : obstacles) {
                        if (RectF.intersects(candidate, obstacle)) {
                            nextY = Math.max(nextY, obstacle.bottom + dp(12));
                        }
                    }
                    if (nextY == y) {
                        found = true;
                        break;
                    }
                    localY = nextY - pageTop(page);
                }
                if (!found) throw new PlacementResolver.Failure("没有可容纳整张示意图的空间，请缩小宽度或精简图表");
                placement = new PlacementResolver.Placement(page, x, localY, width,
                        placement.interpretation + "；避让后放在第 " + (page + 1) + " 页空白处");
            }
            int pagesBefore = pageCount;
            Map<String, Integer> anchorsBefore = flowAnchorPages();
            TextFlow flow = new TextFlow(
                    "flow-ai-" + UUID.randomUUID().toString().replace("-", ""),
                    format, content, 16f, TextFlow.DEFAULT_LINE_HEIGHT,
                    placement.width, placement.pageIndex, placement.xInPage,
                    placement.yInPage, null, newMarkdownProfileVersion(format));
            TextFlowCapacity.Failure sourceFailure = TextFlowCapacity.checkSource(content);
            if (sourceFailure != TextFlowCapacity.Failure.NONE) {
                throw new PlacementResolver.Failure(TextFlowCapacity.message(sourceFailure));
            }
            int pageCountBeforePreview = pageCount;
            List<TextFragmentLayout> preparedLayouts;
            try {
                preparedLayouts = layoutFlow(flow);
                TextFlowCapacity.Failure layoutFailure = TextFlowCapacity.checkLayout(
                        flow.source, flow.lastLayoutPageCount, flow.lastLayoutComplete,
                        flow.lastLayoutFailureReason);
                if (layoutFailure != TextFlowCapacity.Failure.NONE) {
                    throw new PlacementResolver.Failure(
                            localizedLayoutFailureMessage(layoutFailure));
                }
            } finally {
                pageCount = pageCountBeforePreview;
            }
            pushUndoSnapshot();
            textFlows.put(flow.id, flow);
            pageCount = Math.max(pageCount, flow.lastLayoutPageCount);
            reflowFlow(flow, preparedLayouts);
            dispatchTextBoxesChanged();
            dispatchSelectionState();
            notifyDocumentChanged();
            JSONObject report = landingReport(flow.id, pagesBefore, anchorsBefore);
            try {
                report.put("interpretedPlacement", placement.interpretation);
            } catch (JSONException ignored) {
                // The measured part of the report still stands.
            }
            return report;
        }

        @Override
        public JSONObject styleTextFlow(String flowId, Float fontSizeSp, Float lineHeight,
                                        Float width) {
            if (isUserInteractionActive()) {
                return null;
            }
            TextFlow flow = textFlows.get(flowId);
            if (flow == null) {
                return null;
            }
            ensurePageGeometry();
            int pagesBefore = pageCount;
            Map<String, Integer> anchorsBefore = flowAnchorPages();
            double nextFont = fontSizeSp == null ? flow.fontSizeSp64
                    : TextFlow.clampFontSize(fontSizeSp);
            double nextLeading = lineHeight == null ? flow.lineHeight64
                    : TextFlow.clampLineHeight(lineHeight);
            double nextWidth = width == null ? flow.width64
                    : clamp(width * densityScale(), dp(180),
                    Math.max(dp(180), pageWidth - dp(32)));
            if (Double.compare(flow.fontSizeSp64, nextFont) == 0
                    && Double.compare(flow.lineHeight64, nextLeading) == 0
                    && Double.compare(flow.width64, nextWidth) == 0) {
                TextEditResult validation = validateCurrentTextFlow(flow);
                if (!validation.committed) {
                    throw new TextFlowCapacity.Rejection(validation.failure);
                }
                JSONObject unchanged = landingReport(flowId, pagesBefore, anchorsBefore);
                try { unchanged.put("unchanged", true); }
                catch (JSONException ignored) { }
                return unchanged;
            }
            TextFlow candidate = flow.copy();
            candidate.setStyle(nextFont, nextLeading, nextWidth);
            if (fontSizeSp != null || lineHeight != null || width != null) {
                candidate.clearRenderHeightFailure();
                candidate.heightCorrection = 1f;
                candidate.heightCorrectionPasses = 0;
                candidate.clearMeasuredMermaidHeights();
            }
            TextEditResult result = prepareAndCommitTextFlowEdit(flow, candidate, true);
            if (!result.committed) {
                throw new TextFlowCapacity.Rejection(result.failure);
            }
            dispatchTextBoxesChanged();
            dispatchSelectionState();
            notifyDocumentChanged();
            return landingReport(flowId, pagesBefore, anchorsBefore);
        }

        @Override
        public JSONObject moveTextFlow(String flowId,
                                       PlacementResolver.Placement placement) {
            if (isUserInteractionActive()) {
                return null;
            }
            TextFlow flow = textFlows.get(flowId);
            if (flow == null) {
                return null;
            }
            ensurePageGeometry();
            int pagesBefore = pageCount;
            Map<String, Integer> anchorsBefore = flowAnchorPages();
            TextFlow candidate = flow.copy();
            candidate.anchorPageIndex = clampPageIndex(placement.pageIndex);
            candidate.setAnchor(placement.xInPage, placement.yInPage);
            if (candidate.anchorPageIndex == flow.anchorPageIndex
                    && Math.abs(candidate.anchorXInPage - flow.anchorXInPage) < 0.5f
                    && Math.abs(candidate.anchorYInPage - flow.anchorYInPage) < 0.5f) {
                TextEditResult validation = validateCurrentTextFlow(flow);
                if (!validation.committed) {
                    throw new TextFlowCapacity.Rejection(validation.failure);
                }
                JSONObject unchanged = landingReport(flowId, pagesBefore, anchorsBefore);
                try { unchanged.put("unchanged", true); }
                catch (JSONException ignored) { }
                return unchanged;
            }
            TextEditResult result = prepareAndCommitTextFlowEdit(flow, candidate, true);
            if (!result.committed) {
                throw new TextFlowCapacity.Rejection(result.failure);
            }
            dispatchTextBoxesChanged();
            dispatchSelectionState();
            notifyDocumentChanged();
            return landingReport(flowId, pagesBefore, anchorsBefore);
        }

        @Override
        public float measureContentHeight(String content, NoteTextBox.Format format,
                                          float widthDp, float fontSizeSp,
                                          float lineHeight) {
            ensurePageGeometry();
            TextFlow probe = new TextFlow("probe", format, content, fontSizeSp,
                    lineHeight, widthDp * densityScale(), 0, dp(16), dp(16), null,
                    newMarkdownProfileVersion(format));
            int savedPageCount = pageCount;
            float total = 0f;
            try {
                for (TextFragmentLayout layout : layoutFlow(probe)) {
                    total += layout.height;
                }
            } finally {
                pageCount = savedPageCount;
            }
            return total / densityScale();
        }

        @Override
        public float pageWidthDp() {
            ensurePageGeometry();
            return pageWidth / densityScale();
        }

        @Override
        public float pageHeightDp() {
            ensurePageGeometry();
            return pageHeight / densityScale();
        }
    }

    /**
     * Corrects a fragment whose real height exceeded the estimate.
     *
     * <p>The paginator sizes fragments from {@code estimateTextBlockHeight}, which
     * is calibrated but cannot be exact: a dense matrix, an unbreakable token or
     * unusual device font metrics can all render taller than predicted, and the
     * fragment then clips its own tail with no indication. The rendered WebView
     * reports what it actually needed, and the flow records a correction factor so
     * the next layout reserves enough room.
     *
     * <p>Ordinary text corrections only grow the reservation. A Mermaid fragment
     * is measured independently and can also shrink an overestimate; its settled
     * height is keyed by source block and updated only outside a tolerance band.
     */
    void applyMeasuredFragmentHeight(String fragmentId, float measuredHeightDp) {
        NoteTextBox fragment = findTextBox(fragmentId);
        if (fragment != null) {
            applyMeasuredFragmentHeight(fragmentId, fragment.renderLayoutEpoch, measuredHeightDp);
        }
    }

    void applyMeasuredFragmentHeight(String fragmentId, int renderLayoutEpoch,
                                     float measuredHeightDp) {
        NoteTextBox fragment = findTextBox(fragmentId);
        if (fragment == null) {
            return;
        }
        TextFlow flow = textFlows.get(fragment.flowId);
        if (flow == null || renderLayoutEpoch != flow.renderLayoutEpoch
                || renderLayoutEpoch != fragment.renderLayoutEpoch) {
            return;
        }
        if (typographyCasInFlight) {
            if (!Float.isFinite(measuredHeightDp) || measuredHeightDp <= 0f) return;
            DeferredTypographyHeight deferred = new DeferredTypographyHeight(
                    fragment, flow, measuredHeightDp);
            if (deferredTypographyHeights.containsKey(fragmentId) ||
                    deferredTypographyHeights.size() < deferredTypographyHeightLimit) {
                deferredTypographyHeights.put(fragmentId, deferred);
            } else {
                // Existing fragments fit within the initial bound. This overflow
                // can only be newly-created identities during the save; force an
                // overlay refresh after the failed CAS instead of losing them.
                deferredTypographyHeightOverflow = true;
            }
            return;
        }
        float measured = dp(measuredHeightDp);
        float reserved = fragment.height;
        boolean mermaid = isMermaidBlock(fragment.format, fragment.fragmentSource);
        if (mermaid) {
            // The renderer reports the width-fitted natural SVG height even when
            // it had to visually contain it in the current viewport. Grow to that
            // size up to one printable page; beyond that the SVG stays scaled to
            // the page while preserving its complete viewBox.
            float printableBlockHeight = Math.max(dp(52), pageHeight - dp(52));
            // __padnoteHeight includes .content's 10px top and bottom padding;
            // layoutFlow accounts for those once per fragment via usedHeight.
            float corrected = Math.min(Math.max(dp(1), measured - dp(20)),
                    printableBlockHeight);
            float previous = flow.measuredMermaidHeight(fragment.fragmentSource);
            float comparison = previous > 0f ? previous : Math.max(dp(1), reserved - dp(20));
            float tolerance = Math.max(dp(2), comparison * (MEASURED_HEIGHT_TOLERANCE - 1f));
            flow.recordMeasuredMermaidHeight(fragment.fragmentSource, corrected);
            if (Math.abs(corrected - comparison) <= tolerance) {
                flow.recordRenderFragmentHeight(fragment.id, false);
                return;
            }
            reflowFlow(flow);
            dispatchTextBoxesChanged();
            dispatchStats(0, corrected > comparison
                    ? getContext().getString(R.string.canvas_font_reflow_adjusted)
                    : getContext().getString(R.string.canvas_font_space_tightened));
            return;
        }
        // A live fragment is settled only when it fits both the existing 1% UI
        // tolerance and the same absolute 2dp allowance enforced by PDF export.
        // Keep the stricter boundary so a settled overlay cannot later fail export.
        float ordinaryAcceptedHeight = Math.min(
                reserved * MEASURED_HEIGHT_TOLERANCE,
                Math.max(1f, reserved) + dp(2f));
        if (measured <= ordinaryAcceptedHeight) {
            flow.recordRenderFragmentHeight(fragment.id, false);
            return;
        }
        if (flow.heightCorrectionPasses >= MAX_HEIGHT_CORRECTION_PASSES) {
            // Keep the canonical source, but make possible viewport clipping explicit.
            flow.recordRenderFragmentHeight(fragment.id, true);
            dispatchStats(0, getContext().getString(R.string.canvas_height_overflow));
            return;
        }
        float needed = measured / Math.max(1f, reserved);
        float correction = Math.min(MAX_HEIGHT_CORRECTION,
                flow.heightCorrection * Math.max(1.02f, needed));
        if (Math.abs(correction - flow.heightCorrection) < 0.01f) {
            // We cannot make another useful correction (usually MAX_HEIGHT_CORRECTION).
            // Keep this fragment unresolved even before the pass counter is exhausted.
            flow.recordRenderFragmentHeight(fragment.id, true);
            dispatchStats(0, getContext().getString(R.string.canvas_height_limit));
            return;
        }
        flow.heightCorrection = correction;
        flow.heightCorrectionPasses += 1;
        reflowFlow(flow);
        dispatchTextBoxesChanged();
        dispatchStats(0, getContext().getString(R.string.canvas_height_adjusted));
    }

    /** Anchor page of every flow, for detecting what a write pushed around. */
    private Map<String, Integer> flowAnchorPages() {
        Map<String, Integer> anchors = new LinkedHashMap<>();
        for (NoteTextBox fragment : textBoxes) {
            Integer known = anchors.get(fragment.flowId);
            if (known == null || fragment.pageIndex < known) {
                anchors.put(fragment.flowId, fragment.pageIndex);
            }
        }
        return anchors;
    }

    /**
     * Reports what a write actually did.
     *
     * <p>This is the half of the loop that lets the model stop guessing. Instead of
     * predicting whether a page will overflow, it writes and then reads back which
     * pages were used, whether a page was created, and which existing flows moved.
     */
    private JSONObject landingReport(String flowId, int pagesBefore,
                                     Map<String, Integer> anchorsBefore) {
        JSONObject report = new JSONObject();
        try {
            report.put("flowId", flowId);
            JSONArray occupied = new JSONArray();
            int fragmentCount = 0;
            for (NoteTextBox fragment : findTextFlow(flowId)) {
                fragmentCount += 1;
                int pageNumber = fragment.pageIndex + 1;
                boolean seen = false;
                for (int index = 0; index < occupied.length(); index++) {
                    if (occupied.optInt(index) == pageNumber) {
                        seen = true;
                        break;
                    }
                }
                if (!seen) {
                    occupied.put(pageNumber);
                }
            }
            report.put("occupiedPages", occupied);
            report.put("fragmentCount", fragmentCount);
            report.put("addedPage", pageCount > pagesBefore);
            report.put("pageCount", pageCount);
            // Existing flows whose starting page moved are content the user
            // arranged, so the model is told and can decide whether to react.
            JSONArray shifted = new JSONArray();
            Map<String, Integer> anchorsAfter = flowAnchorPages();
            for (Map.Entry<String, Integer> entry : anchorsBefore.entrySet()) {
                if (entry.getKey().equals(flowId)) {
                    continue;
                }
                Integer after = anchorsAfter.get(entry.getKey());
                if (after != null && !after.equals(entry.getValue())) {
                    shifted.put(new JSONObject()
                            .put("flowId", entry.getKey())
                            .put("fromPage", entry.getValue() + 1)
                            .put("toPage", after + 1));
                }
            }
            report.put("shiftedFlows", shifted);
        } catch (JSONException ignored) {
            // A partial report beats none.
        }
        return report;
    }

    /** Resolves the anchor names a model may reference in a placement. */
    private RectF resolveAnchorBounds(String name, RectF selection) {
        if (name == null) {
            return null;
        }
        if ("selection".equals(name)) {
            return selection;
        }
        List<NoteTextBox> flow = findTextFlow(name);
        if (!flow.isEmpty()) {
            NoteTextBox last = flow.get(flow.size() - 1);
            return new RectF(last.x, last.y, last.x + last.width, last.y + last.height);
        }
        return inkClusterBounds(name);
    }

    /**
     * Finds an ink cluster by the id {@link PageMap} generated. Recomputed rather
     * than cached, because ids are positional and the map is rebuilt per request.
     */
    private RectF inkClusterBounds(String clusterId) {
        try {
            JSONObject map = PageMap.build(strokes, textBoxes, copyFlows(), pageCount,
                    pageWidth, pageHeight, pageGap, densityScale(), 0, null, true);
            JSONArray pages = map.optJSONArray("pages");
            if (pages == null) {
                return null;
            }
            for (int index = 0; index < pages.length(); index++) {
                JSONObject page = pages.getJSONObject(index);
                JSONArray clusters = page.optJSONArray("inkClusters");
                if (clusters == null) {
                    continue;
                }
                for (int inner = 0; inner < clusters.length(); inner++) {
                    JSONObject cluster = clusters.getJSONObject(inner);
                    if (clusterId.equals(cluster.optString("clusterId"))) {
                        return bandsToBounds(page.optInt("pageIndex"),
                                cluster.optString("bands"));
                    }
                }
            }
        } catch (JSONException ignored) {
            // Falls through to an unknown anchor.
        }
        return null;
    }

    private RectF bandsToBounds(int pageIndex, String bands) {
        if (bands == null || bands.isEmpty()) {
            return null;
        }
        String[] parts = bands.split("-");
        try {
            int first = Integer.parseInt(parts[0].trim()) - 1;
            int last = parts.length > 1 ? Integer.parseInt(parts[1].trim()) - 1 : first;
            float bandHeight = pageHeight / PageMap.BAND_COUNT;
            float top = pageTop(pageIndex) + first * bandHeight;
            return new RectF(dp(16), top, pageWidth - dp(16),
                    top + (last - first + 1) * bandHeight);
        } catch (NumberFormatException malformed) {
            return null;
        }
    }

    /** Largest run of unoccupied bands on a page, as world bounds. */
    private RectF largestFreeRegion(int pageIndex) {
        ensurePageGeometry();
        boolean[] occupied = new boolean[PageMap.BAND_COUNT];
        float bandHeight = pageHeight / PageMap.BAND_COUNT;
        float top = pageTop(pageIndex);
        for (NoteTextBox fragment : textBoxes) {
            if (fragment.pageIndex == pageIndex) {
                markOccupiedBands(occupied, fragment.y - top,
                        fragment.y + fragment.height - top, bandHeight);
            }
        }
        for (InkStroke stroke : strokes) {
            RectF bounds = strokeWorldBounds(stroke);
            if (bounds == null || pageIndexForWorldY(bounds.centerY()) != pageIndex) {
                continue;
            }
            markOccupiedBands(occupied, bounds.top - top, bounds.bottom - top, bandHeight);
        }
        int bestStart = -1;
        int bestLength = 0;
        int start = -1;
        for (int index = 0; index <= PageMap.BAND_COUNT; index++) {
            boolean free = index < PageMap.BAND_COUNT && !occupied[index];
            if (free && start < 0) {
                start = index;
            } else if (!free && start >= 0) {
                if (index - start > bestLength) {
                    bestLength = index - start;
                    bestStart = start;
                }
                start = -1;
            }
        }
        if (bestStart < 0) {
            return null;
        }
        return new RectF(dp(16), top + bestStart * bandHeight, pageWidth - dp(16),
                top + (bestStart + bestLength) * bandHeight);
    }

    private void markOccupiedBands(boolean[] occupied, float topInPage,
                                   float bottomInPage, float bandHeight) {
        int first = (int) Math.floor(topInPage / Math.max(1f, bandHeight));
        int last = (int) Math.floor(bottomInPage / Math.max(1f, bandHeight));
        first = Math.max(0, Math.min(PageMap.BAND_COUNT - 1, first));
        last = Math.max(first, Math.min(PageMap.BAND_COUNT - 1, last));
        for (int index = first; index <= last; index++) {
            occupied[index] = true;
        }
    }

    private RectF strokeWorldBounds(InkStroke stroke) {
        if (stroke == null || stroke.points.isEmpty()) {
            return null;
        }
        RectF bounds = null;
        for (InkPoint point : stroke.points) {
            if (bounds == null) {
                bounds = new RectF(point.x, point.y, point.x, point.y);
            } else {
                bounds.union(point.x, point.y);
            }
        }
        return bounds;
    }
}
