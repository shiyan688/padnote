package com.padnote.android;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Intent;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.RectF;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.VideoView;
import android.widget.Toast;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

public class MainActivity extends Activity implements NoteCanvasView.Listener {
    private static final int REQUEST_IMPORT_NOTE = 7101;
    private static final int REQUEST_EXPORT_NOTE = 7102;
    private static final int REQUEST_EXPORT_VAULT = 7103;
    private static final int REQUEST_IMPORT_COVER = 7104;
    private static final int REQUEST_IMPORT_IMAGE = 7105;
    private static final int REQUEST_EXPORT_PDF = 7106;
    private static final int REQUEST_EXPORT_VIDEO_TASK = 7107;
    private static final int REQUEST_EXPORT_AGENT_ARTIFACT = 7108;
    private static final int REQUEST_EXPORT_RECOVERY = 7109;
    private static final int REQUEST_EXPORT_VIDEO_ATTACHMENT = 7110;
    private static final int REQUEST_EXPORT_PENDING_VIDEO = 7115;
    private static final int REQUEST_EXPORT_CONTENT_OUTLINE = 7111;
    private static final int REQUEST_LIBRARY_BACKUP = 7112;
    private static final int REQUEST_LIBRARY_RESTORE = 7113;
    private static final int REQUEST_RESTORED_MATERIAL_EXPORT = 7114;
    private static final int SURFACE_COLOR = Color.rgb(244, 241, 232);
    private static final int TOOLBAR_COLOR = Color.rgb(244, 241, 232);
    private static final int INK_COLOR = Color.rgb(23, 33, 43);
    private static final float MIN_PEN_WIDTH_DP = 0.3f;
    private static final float MAX_PEN_WIDTH_DP = 8f;
    private static final float MIN_ERASER_SIZE_DP = 8f;
    private static final float MAX_ERASER_SIZE_DP = 64f;
    private static final int[] PRESET_COLORS = new int[]{
            Color.rgb(23, 33, 43),
            Color.rgb(40, 94, 168),
            Color.rgb(182, 74, 59),
            Color.rgb(47, 128, 91),
            Color.rgb(125, 79, 164)
    };
    private String presetColorName(int index) {
        switch (index) {
            case 0: return getString(R.string.core_color_navy);
            case 1: return getString(R.string.core_color_ink_blue);
            case 2: return getString(R.string.core_color_vermilion);
            case 3: return getString(R.string.core_color_forest);
            default: return getString(R.string.core_color_purple);
        }
    }

    // ---- 视觉系统：纸面工作室 ----
    // 书架与对话框共用一套令牌：暖纸底、纯白圆角卡、书写蓝主色、
    // 知识库用墨绿区分。改这里即可整体调色，不要在局部散落新颜色。
    private static final int CARD_COLOR = Color.WHITE;
    private static final int CARD_STROKE = Color.rgb(236, 233, 226);
    private static final int ACCENT_COLOR = PadNoteUi.ACCENT;
    private static final int ACCENT_TINT = PadNoteUi.ACCENT_TINT;
    private static final int SECONDARY_TEXT = Color.rgb(91, 107, 128);
    private static final int FAINT_TEXT = Color.rgb(137, 147, 155);
    private static final int VAULT_COLOR = Color.rgb(47, 128, 91);
    private static final int VAULT_TINT = Color.rgb(233, 243, 238);
    private static final int AMBER_TEXT = Color.rgb(164, 106, 42);
    private static final int AMBER_TINT = Color.rgb(250, 242, 230);
    private static final int BUTTON_PRIMARY = 0;
    private static final int BUTTON_TONAL = 1;
    private static final int BUTTON_QUIET = 2;
    private static final int BUTTON_DANGER = 3;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService storageExecutor = Executors.newSingleThreadExecutor();
    private boolean sampleOpenInFlight;
    private final ExecutorService manualDraftRecoveryExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService removedNotesExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService aiExecutor = Executors.newSingleThreadExecutor();
    private volatile LibraryBackupArchive.StagedArchive pendingLibraryRestoreStage;
    private RestorePreviewRetainedState restorePreviewState;
    interface RestoreStageValidator { LibraryBackupArchive.StagedArchive stage(File input, File parent) throws Exception; }
    volatile RestoreStageValidator restoreStageValidator = (input,parent) -> LibraryBackupArchive.stage(input,parent,null,null);
    private static final class RestorePreviewRetainedState {
        MainActivity activity;
        LibraryBackupArchive.StagedArchive staged;
        ProgressDialog progress;
        boolean loading, cancelled;
        String error;
        synchronized void bind(MainActivity next){activity=next;}
        synchronized MainActivity activity(){return activity;}
    }
    private static final class AgentImagePlacementOperation {
        final AgentTaskStore.Task task;
        final AgentTaskStore.Artifact artifact;
        final AgentConnectionStore.Config connection;
        final AgentArtifactDownloader.Cancellation cancellation=new AgentArtifactDownloader.Cancellation();
        final int generation;
        java.util.concurrent.Future<?> future;
        ProgressDialog progress;
        String targetNoteId,targetTitle;
        long targetSession,targetDocumentRevision,targetDocumentGeneration;
        long targetBookshelfGeneration;
        String targetContextNoteId;
        boolean targetEditorVisibleAtStart,targetCanvasDetached;
        NoteCanvasView targetCanvas;
        String groupLineage,groupRevision,groupDigest,legacySha;
        boolean newTarget;
        NoteImage image;
        NoteCanvasView.PdfExportSnapshot snapshot;
        AlertDialog preview;
        FrameLayout renderHost;
        PaperBitmapViewport viewport;
        Bitmap previewBitmap;
        NoteCanvasView.AgentImagePlacementCandidate candidate;
        int previewSerial,pageIndex;
        double x,y,width,height;
        boolean overlapAcknowledged,renderReady,confirmed;
        CheckBox overlapCheck;
        AgentImagePlacementOperation(AgentTaskStore.Task task,AgentTaskStore.Artifact artifact,
                                     AgentConnectionStore.Config connection,int generation){
            this.task=task;this.artifact=artifact;this.connection=connection;this.generation=generation;
        }
    }
    private volatile String pendingRestoredMaterialId;
    private volatile boolean pendingRestoredMaterialShare;
    private volatile String pendingRestoredMaterialRequestNonce;
    private final List<ColorSwatchButton> colorSwatches = new ArrayList<>();
    private final List<OpenAiCompatibleClient.Message> aiMessages = new ArrayList<>();

    private FrameLayout appFrame;
    private int lastAiFrameWidth;
    private int lastAiFrameHeight;
    private int aiKeyboardBaseFrameHeight;
    private int aiImeBottomInsetPx;
    private boolean aiImeVisible;
    private int aiKeyboardRestoreWidth;
    private int aiKeyboardRestoreHeight;
    private float aiKeyboardRestoreX;
    private float aiKeyboardRestoreY;
    private boolean aiCardTemporarilyFitForIme;
    private PaperCanvasFrame canvasFrame;
    private PaperNavigationHandoff paperNavigationHandoff;
    private boolean disposingTextBoxViews;
    private LinearLayout bookshelfList;
    /** Section heading for the note grid; renderBookshelf keeps its count current. */
    private TextView shelfSectionTitle;
    private NoteCanvasView canvasView;
    private NoteCanvasView.PdfExportSnapshot activePdfExportSnapshot;
    private FrameLayout activePdfExportHost;
    private AlertDialog activePdfExportDialog;
    private Future<?> activePdfExportFuture;
    private AtomicBoolean activePdfExportCancelled;
    private TextView statsView;
    private TextView saveStatusView;
    private TextView pressureView;
    private ToolIconButton penButton;
    private ToolIconButton textButton;
    private ToolIconButton eraserButton;
    private ToolIconButton lassoButton;
    private View aiButton;
    private Button dshSelectionAction;
    private ToolIconButton paletteButton;
    private ToolIconButton undoButton;
    private ToolIconButton redoButton;
    private ToolIconButton duplicateButton;
    private ToolIconButton plotSelectionButtonRef;
    private ToolIconButton deleteSelectionButton;
    private ToolIconButton cancelSelectionButton;
    private ToolIconButton penOnlyButton;
    private PopupWindow toolSettingsPopup;
    private LinearLayout aiCard;
    private LinearLayout aiCardBody;
    private LinearLayout aiConversationView;
    private ScrollView aiConversationScroll;
    private ImageView aiSelectionPreview;
    private TextView aiCardTitle;
    private TextView aiStatusView;
    private TextView aiMinimizeButton;
    private TextView aiSettingsButton;
    private TextView aiMaterialsSummary;
    private Button aiMaterialsButton;
    private Button aiMaterialsPreviewButton;
    private EditText aiInputView;
    private String aiInputDraftKey;
    private String pendingAiInputDraftKey;
    private Runnable pendingAiInputDraftWrite;
    private Button aiSendButton;
    private Button aiRetryButton;
    private CheckBox aiReviewTranscriptCheck;
    private TextView aiOptionsToggle;
    private LinearLayout aiOptions;
    private Button aiExplainButton;
    private Button aiMarkdownButton;
    private Button aiDiagramButton;
    private Button aiInlineOutputButton;
    private Button aiCardOutputButton;
    private TextView aiResizeHandle;
    private NoteCanvasView.AiSelectionSnapshot aiSelectionSnapshot;
    private AiSelectionRenderer aiSelectionRenderer;
    private AiSelectionRenderer.Job activeAiSelectionJob;
    private FrameLayout activeAiSelectionHost;
    private AlertDialog aiSelectionProgress;
    private int aiSelectionRenderSerial;
    private long activeAiSelectionSelectionRevision;
    private RectF aiResultAnchorBounds;
    private AiConfigStore aiConfigStore;
    private AiConversationStore aiConversationStore;
    private AiConversationStore.Snapshot aiConversationSnapshot;
    private String paperAiContextReadFailure = "";
    private final List<AiConversationStore.VisibleEntry> aiVisibleTimeline = new ArrayList<>();
    private boolean renderingAiTimeline;
    private boolean aiConversationLoading;
    private int aiConversationLoadSerial;
    private boolean aiConversationSaveFailureShown;
    private String aiPdfDigest = "";
    private boolean aiPdfDigestAvailable = true;
    private VaultStore vaultStore;
    private VideoAttachmentStore videoAttachmentStore;
    private AgentConnectionStore agentConnectionStore;
    /** Isolated task-store override used only by instrumentation exercising the real result UI. */
    private AgentTaskStore agentResultTaskStoreForTest;
    private AgentConnectionStore.Config agentImageConnectionForTest;
    private AgentArtifactDownloader agentImageDownloaderForTest;
    private AgentTaskClient.Factory videoTaskClientFactory = AgentTaskClient::new;
    private AgentArtifactDownloader videoAttachmentDownloader;
    private java.util.function.Consumer<Exception> videoAttachmentFailureForTest;
    private java.util.function.Consumer<Runnable> videoPreparedStartForTest;
    private SharedPreferences preferences;
    private String currentNoteId;
    private String currentNoteTitle;
    private String pendingImageImportNoteId;
    private long pendingImageImportSession=-1L;
    private long pendingImageImportDocumentGeneration=-1L;
    private long pendingImageImportDocumentRevision=-1L;
    private int pendingImageImportPageIndex;
    private Button noteTaskAction;
    private String noteProgressTaskId = "";
    private String noteProgressTaskNoteId = "";
    private final ArrayList<String> noteReadyResultTaskIds = new ArrayList<>();
    private String pendingContentOutlineMarkdown;
    private String pendingExportNoteId;
    private String pendingExportJson;
    private VaultStore.VaultSelection pendingExportVaultSelection;
    private java.util.function.Consumer<Intent> vaultExportLaunchForTest;
    private java.util.function.Consumer<byte[]> vaultExportBytesForTest;
    private java.util.function.Consumer<String> vaultRouteResultForTest;
    private VideoTaskBundleIO.FrozenBundle pendingVideoTaskBundle;
    private String pendingVideoTaskTitle;
    private String pendingVideoAttachmentId;
    private boolean pendingVideoAttachmentShare;
    private VideoActionSelection pendingVideoAttachmentSelection;
    private PendingVideoArtifactStore.Entry pendingVideoArtifactExport;
    private boolean pendingVideoHubAfterSave;
    private boolean pendingPaperHandoffAfterSave;
    private boolean pendingPaperHandoffAfterRestore;
    private String pendingAgentArtifactTaskId;
    private String pendingAgentArtifactId;
    private boolean pendingAgentArtifactShareAfterSave;
    private File pendingRecoveryFile;
    private AiConversationStore.Snapshot pendingAiConversationRecoverySnapshot;
    private String pendingRecoveryName;
    private DigitizationController digitizationController;
    private String pendingDigitizationNoteId;
    private boolean editorVisible = false;
    private int bookshelfLoadGeneration = 0;
    private long removedNotesRequestSerial = 0;
    private ProgressDialog removedNotesProgress;
    private AlertDialog removedNotesDialog;
    private AtomicBoolean activeRemovedNotesCancelled;
    private AtomicBoolean activeRemovedNotesCommitStarted;
    private volatile boolean bookshelfCatalogRenderedForTest;
    /** Group token frozen before an attachment action or confirmation. */
    static final class VideoActionBase {
        final String noteId,lineage,revision,digest,title; final boolean grouped;
        VideoActionBase(String noteId,String lineage,String revision,String digest,String title,boolean grouped){
            this.noteId=noteId;this.lineage=lineage;this.revision=revision;this.digest=digest;this.title=title==null?"":title;this.grouped=grouped;
        }
    }
    private static final class VideoActionList {
        final VideoActionBase base; final List<VideoAttachmentStore.Attachment> values;
        VideoActionList(VideoActionBase base,List<VideoAttachmentStore.Attachment> values){this.base=base;this.values=values;}
    }
    static final class VideoActionSelection {
        final VideoActionBase base; final VideoAttachmentStore.Attachment attachment;
        VideoActionSelection(VideoActionBase base,VideoAttachmentStore.Attachment attachment){this.base=base;this.attachment=attachment;}
    }
    private float penWidthDp = 2f;
    private float highlighterWidthDp = 12f;
    private int highlighterColor = Color.rgb(255, 205, 45);
    private ToolIconButton highlighterButton;
    private ToolIconButton shapeButton;
    private float eraserSizeDp = 30f;
    private int selectedInkColor = INK_COLOR;
    private boolean penOnlyEnabled = true;
    private boolean aiCardMinimized = false;
    private NoteCanvasView.PersistedViewport paperReturnViewport;
    private TextView paperReturnButton;
    private boolean paperReturnToChat;
    private boolean aiBusy = false;
    private boolean aiMaterialLoading = false;
    private boolean aiUploadConfirmed = false;
    private boolean aiOutputInline = true;
    /** Session diagnostic; fallback decisions use each frozen request's own marker. */
    private boolean aiToolsHonoured = false;
    private int aiSessionSerial = 0;
    private int aiRequestSerial = 0;
    private AiPendingRequest activeAiRequest;
    private AiPendingRequest retryableAiRequest;
    private AlertDialog aiTranscriptReviewDialog;
    private final List<AiEditCardBinding> aiEditCards = new ArrayList<>();
    /** Immutable material authority for the current selection/profile context. */
    private AiReadScope aiReadScope;
    /**
     * Authority for the current task. Tied to the existing page-output switch:
     * getString(R.string.core_ai_only_card) withholds write access entirely, so the toggle now means
     * "may the model touch the note" rather than "where does the answer go".
     */
    private NoteTool.Permission aiGrantedPermission = NoteTool.Permission.READ_ONLY;
    /**
     * Most rounds of tool calls allowed per task. Bounds cost without preventing
     * the read-then-write workflow; even cancellable non-streaming calls may
     * already have reached the provider, so an unbounded loop could spend money.
     */
    private static final int MAX_AI_TOOL_ROUNDS = 4;
    enum SplitResumeStep { TRANSCRIBE, REVIEW, ANSWER }
    /** Tool call ids already run, so a retried request cannot write twice. */
    private final Set<String> aiExecutedToolCallIds = new HashSet<>();
    /**
     * Transcript of the selection produced by the split route's first leg.
     * Lives for one selection session: follow-up questions reuse it instead of
     * re-sending (and re-paying for) the image, and it is dropped whenever the
     * selection or card closes.
     */
    private String aiSessionTranscript = null;

    /** Frozen authority, recipient and payload for one user turn and its retries. */
    private static final class AiPendingRequest {
        final int id;
        final int session;
        final String noteId;
        final String recipientProfileId;
        final long recipientProfileRevision;
        final String transcriptionExecutorLabel;
        final String answerExecutorLabel;
        final boolean split;
        final byte[] pngBytes;
        final AiConfigStore.Config directConfig;
        final AiConfigStore.Config transcribeConfig;
        final AiConfigStore.Config answerConfig;
        final NoteToolContext toolContext;
        final JSONObject pageMap;
        final JSONArray offeredTools;
        final NoteToolRegistry tools;
        final NoteTool.Permission permission;
        final List<OpenAiCompatibleClient.Message> messages;
        final boolean reviewTranscript;
        OpenAiCompatibleClient.Cancellation cancellation;
        String transcript;
        boolean transcriptFolded;
        boolean transcriptAccepted;
        boolean hintTurn;
        PaperSource paperSource;
        int receiptIndex = -1;
        boolean toolsStarted;
        boolean toolsHonoured;
        final Set<String> executedToolCallIds = new HashSet<>();
        final ToolCallReplayCache toolReplay = new ToolCallReplayCache();
        final NoteCanvasView.AiEditRecord edits;
        AiEditCardBinding editBinding;
        long expectedDocumentRevision;

        AiPendingRequest(int id, int session, String noteId, String recipientProfileId,
                         long recipientProfileRevision,
                         String transcriptionExecutorLabel, String answerExecutorLabel,
                         long expectedDocumentRevision,
                         boolean split, byte[] pngBytes,
                         AiConfigStore.Config directConfig,
                         AiConfigStore.Config transcribeConfig,
                         AiConfigStore.Config answerConfig,
                         NoteToolContext toolContext, JSONObject pageMap,
                         JSONArray offeredTools, NoteToolRegistry tools,
                         NoteTool.Permission permission,
                         List<OpenAiCompatibleClient.Message> messages,
                         String transcript, boolean reviewTranscript) {
            this.id = id;
            this.session = session;
            this.noteId = noteId;
            this.recipientProfileId = recipientProfileId == null ? "" : recipientProfileId;
            this.recipientProfileRevision = recipientProfileRevision;
            this.transcriptionExecutorLabel = transcriptionExecutorLabel == null
                    ? "" : transcriptionExecutorLabel;
            this.answerExecutorLabel = answerExecutorLabel == null ? "" : answerExecutorLabel;
            this.expectedDocumentRevision = expectedDocumentRevision;
            this.split = split;
            this.pngBytes = pngBytes;
            this.directConfig = directConfig;
            this.transcribeConfig = transcribeConfig;
            this.answerConfig = answerConfig;
            this.toolContext = toolContext;
            this.pageMap = pageMap;
            this.offeredTools = offeredTools;
            this.tools = tools;
            this.permission = permission;
            this.messages = messages;
            this.transcript = transcript;
            this.reviewTranscript = reviewTranscript;
            this.transcriptFolded = transcript != null;
            this.transcriptAccepted = transcript != null;
            this.edits = new NoteCanvasView.AiEditRecord(
                    "ai-request-" + session + "-" + id);
        }

        boolean canRetry() { return !toolsStarted; }
    }

    static final class CachedToolResult {
        final String signature;
        final String payload;
        final String summary;
        final boolean ok;

        CachedToolResult(String signature, NoteTool.Result result) {
            this.signature = signature;
            this.payload = result.payload.toString();
            this.summary = result.summary;
            this.ok = result.ok;
        }

        boolean matches(OpenAiCompatibleClient.ToolCall call) {
            return signature.equals(toolCallSignature(call));
        }
    }

    static final class ToolCallReplayCache {
        private final Map<String, CachedToolResult> values = new LinkedHashMap<>();

        CachedToolResult find(OpenAiCompatibleClient.ToolCall call) {
            return call == null ? null : values.get(call.id);
        }

        void record(OpenAiCompatibleClient.ToolCall call, NoteTool.Result result) {
            values.put(call.id, new CachedToolResult(toolCallSignature(call), result));
        }
    }

    private static final class AiEditCardBinding {
        final String noteId;
        final NoteCanvasView.AiEditRecord record;
        LinearLayout card;
        TextView status;
        Button action;
        Button locate;

        AiEditCardBinding(String noteId, NoteCanvasView.AiEditRecord record) {
            this.noteId = noteId;
            this.record = record;
        }
    }
    /** Paper for a note being created; null when opening an existing note. */
    private PageStyle pendingPageStyle;
    private float aiDragStartRawX;
    private float aiDragStartRawY;
    private float aiDragStartCardX;
    private float aiDragStartCardY;
    private float aiResizeStartRawX;
    private float aiResizeStartRawY;
    private int aiResizeStartWidth;
    private int aiResizeStartHeight;
    private int aiCardExpandedWidthPx;
    private int aiCardExpandedHeightPx;
    private int strokeCount = 0;
    private int pointCount = 0;
    private int selectionCount = 0;
    private int currentPageNumber = 1;
    private int totalPageCount = 1;
    private int canvasZoomPercent = 100;
    private boolean restoreCompleted = false;
    private long documentRevision;
    private long lastSavedRevision;
    private long inFlightDocumentRevision = -1L;
    private boolean saveInFlight;
    private boolean saveQueued;
    private boolean pendingLeaveAfterSave;
    private boolean leaveAfterViewportFailure;
    private boolean pendingSaveToast;
    private String pendingUnsavedJson;
    private long savedViewportRevision;
    private long observedViewportRevision;
    private boolean viewportSaveInFlight;
    private int viewportSaveInFlightCount;
    private long latestQueuedViewportRevision;
    private final Runnable delayedViewportSave = () -> saveViewportState(false);
    private final Map<String, NoteTextBoxView> textBoxViews = new LinkedHashMap<>();
    /** Bookshelf entries from the last render; vault staleness checks read it. */
    private List<NoteStore.Entry> lastShelfEntries = new ArrayList<>();
    private List<NoteStore.RecoveryEntry> lastRecoveryEntries = new ArrayList<>();
    private volatile String bookshelfStageForTest = "IDLE";
    private volatile int bookshelfCoverCountForTest,bookshelfCoverFailureCountForTest;
    private volatile long bookshelfLoadStartedForTest;
    private volatile String recoveryScanStateForTest="IDLE";
    private final java.util.Map<String, FrameLayout> shelfCoverSlots = new java.util.HashMap<>();
    private volatile String shelfRenameState = "IDLE", shelfDeleteState = "IDLE";
    private volatile String shelfRenameFailure = "NONE", shelfDeleteFailure = "NONE";
    private volatile String coverMutationResult = "IDLE", coverMutationFailure = "NONE";
    private String currentGroupLineage, currentGroupRevision, currentGroupDigest;
    private String currentLegacyBodySha256;
    private String pendingAgentResultTaskId="";
    private String pendingAgentResultTargetNoteId="";
    private boolean agentResultTargetCreationInFlight;
    private boolean agentResultAppendInFlight;
    private long agentResultAppendSerial;
    private boolean noteResultCheckInFlight;
    private int agentResultPreviewGeneration;
    private NoteCanvasView.PdfExportSnapshot activeAgentPreviewSnapshot;
    private NoteCanvasView.AgentPreviewHandle activeAgentPreviewPreparation;
    private Bitmap activeAgentPreviewBitmap;
    private PaperBitmapViewport activeAgentPreviewViewport;
    private AlertDialog activeAgentPreviewDialog;
    private FrameLayout activeAgentPreviewHost;
    private AgentImagePlacementOperation activeAgentImagePlacement;
    private int agentImageLookupGeneration;
    private boolean agentImageLookupInFlight;
    private boolean agentImageTargetChooserShowing;
    private volatile String agentImageLookupDebug="idle";
    private volatile String agentImageTaskDialogDebug="never_requested";
    private int agentImageTaskDialogGeneration;
    private AlertDialog agentImageTaskDialogForTest;
    private String groupEditorSessionId = java.util.UUID.randomUUID().toString();
    private long editorSessionGeneration;
    private long groupDraftCaptureSequence;
    /** Decoded shelf covers keyed by note id; refreshed with the entry list. */
    private java.util.Map<String, Bitmap> lastShelfCovers = new java.util.HashMap<>();
    /** Cover-pick target; null while choosing for a note that does not exist yet. */
    private String pendingCoverNoteId;
    private String pendingCoverGroupRevision,pendingCoverGroupDigest;
    private Bitmap pendingNewNoteCover;
    private String pendingNewNoteTitle = "";
    private android.app.Dialog coverPickerDialog;
    private String pendingNewNoteCoverLabel = "";
    private TextView newNoteCoverStatus;
    private final Set<String> newlyInsertedTextBoxIds = new HashSet<>();
    private final Set<String> manualCommitInProgressIds = new HashSet<>();
    private String selectedTextBoxId;
    private String selectedTextFlowId;
    private ManualTextDraftStore manualTextDraftStore;
    private final Map<String, ManualTextDraftStore.DraftToken> manualTextDraftTokens = new HashMap<>();
    private final Set<String> unresolvedManualDraftNoteIds = new HashSet<>();
    private final List<PendingManualDraftClear> pendingManualDraftClears = new ArrayList<>();
    private final Map<String, Long> manualDraftClearOperationIds = new HashMap<>();
    private final Map<String, AtomicBoolean> manualDraftClearCancellationByNote = new HashMap<>();
    private long manualDraftClearOperationSerial;
    private String pendingManualDraftRecoveryNoteId;
    private long manualDraftRecoveryRequestSerial;
    private long manualDraftCheckingStatusRequestId = -1L;
    private String manualDraftPreviousPressureStatus;
    private AtomicBoolean activeManualDraftInspectionCancelled;
    private Future<?> activeManualDraftInspectionFuture;
    private AtomicBoolean activeManualDraftDiscardCancelled;
    private android.app.Dialog activeManualDraftRecoveryDialog;
    private ManualTextDraftStore.InvalidDiscardToken pendingInvalidDraftDiscardToken;
    private String pendingInvalidDraftDiscardNoteId;
    private int manualDraftCheckpointStatusId;
    private EditText activeManualDialogSource;
    private NoteTextBox activeManualDialogTarget;
    private NoteTextBox.Format activeManualDialogFormat;
    private boolean activeManualDialogNewlyInserted;
    private String activeManualDialogSessionId;
    private long activeManualDialogGeneration;
    private String activeManualDialogBaseFingerprint;

    private static final class PendingManualDraftClear {
        final String noteId;
        final ManualTextDraftStore.DraftToken token;
        final long documentRevision;
        final long editorSessionGeneration;

        PendingManualDraftClear(String noteId, ManualTextDraftStore.DraftToken token,
                                long documentRevision, long editorSessionGeneration) {
            this.noteId = noteId;
            this.token = token;
            this.documentRevision = documentRevision;
            this.editorSessionGeneration = editorSessionGeneration;
        }
    }

    private final Runnable delayedSave = () -> saveDocument(false);

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(AppLanguage.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if(savedInstanceState!=null){
            pendingRestoredMaterialId=savedInstanceState.getString("library_material_export_id");
            pendingRestoredMaterialShare=savedInstanceState.getBoolean("library_material_export_share",false);
            pendingRestoredMaterialRequestNonce=savedInstanceState.getString("library_material_export_nonce");
        }
        preferences = getSharedPreferences("padnote-tools", MODE_PRIVATE);
        manualTextDraftStore = new ManualTextDraftStore(this);
        aiConfigStore = new AiConfigStore(this);
        aiConversationStore = new AiConversationStore(this);
        vaultStore = new VaultStore(this);
        videoAttachmentStore = new VideoAttachmentStore(this);
        agentConnectionStore = new AgentConnectionStore(this);
        videoAttachmentDownloader = new AgentArtifactDownloader();
        penWidthDp = Math.max(MIN_PEN_WIDTH_DP, Math.min(MAX_PEN_WIDTH_DP,
                preferences.getFloat("penWidthDp", 2f)));
        eraserSizeDp = preferences.getFloat("eraserSizeDp", 30f);
        highlighterWidthDp = Math.max(4f, Math.min(32f,
                preferences.getFloat("highlighterWidthDp", 12f)));
        highlighterColor = preferences.getInt("highlighterColor", Color.rgb(255, 205, 45));
        selectedInkColor = preferences.getInt("inkColor", INK_COLOR);
        penOnlyEnabled = preferences.getBoolean("penOnly", true);
        aiOutputInline = preferences.getBoolean("aiOutputInline", true);
        // Keep the tool grant consistent with the restored preference; otherwise a
        // user who left writing enabled would silently start read-only.
        aiGrantedPermission = aiOutputInline
                ? NoteTool.Permission.CREATE_IN_FREE_SPACE
                : NoteTool.Permission.READ_ONLY;
        configureWindow();
        showBookshelf();
        Object retained=getLastNonConfigurationInstance();
        if(retained instanceof RestorePreviewRetainedState){
            restorePreviewState=(RestorePreviewRetainedState)retained;
            synchronized(restorePreviewState){restorePreviewState.bind(this);}
            showRetainedRestoreProgress(restorePreviewState);
            deliverRetainedRestoreResult();
        } else if(retained instanceof LibraryBackupArchive.StagedArchive){
            pendingLibraryRestoreStage=(LibraryBackupArchive.StagedArchive)retained;showRestorePreview(pendingLibraryRestoreStage);
        }
    }

    @Override
    public Object onRetainNonConfigurationInstance(){
        if(restorePreviewState!=null){
            ProgressDialog oldProgress;
            synchronized(restorePreviewState){restorePreviewState.bind(null);oldProgress=restorePreviewState.progress;restorePreviewState.progress=null;}
            dismissRestoreProgress(oldProgress);
            return restorePreviewState;
        }
        LibraryBackupArchive.StagedArchive retained=pendingLibraryRestoreStage;
        pendingLibraryRestoreStage=null;
        return retained;
    }

    @Override
    protected void onSaveInstanceState(Bundle outState){
        outState.putString("library_material_export_id",pendingRestoredMaterialId);
        outState.putBoolean("library_material_export_share",pendingRestoredMaterialShare);
        outState.putString("library_material_export_nonce",pendingRestoredMaterialRequestNonce);
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onPause() {
        cancelRemovedNotesUi();
        super.onPause();
        // Cancel background family scans before a lifecycle checkpoint can contend on the
        // store lock from the UI thread. The store itself honors cancellation only before delete.
        cancelManualDraftRecoveryForContextChange();
        if (digitizationController != null) digitizationController.pause();
        if (editorVisible) {
            if (!commitActiveManualEditor()) {
                checkpointActiveManualEditor();
            }
        }
        flushPendingAiInputDraft();
        handler.removeCallbacks(delayedSave);
        if (editorVisible) {
            saveDocument(false);
            saveViewportState(true);
            persistAiConversation();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateDshSelectionActionVisibility();
        if (manualDraftCheckpointStatusId != 0 && pressureView != null) {
            pressureView.setText(manualDraftCheckpointStatusId);
        }
    }

    @Override
    protected void onDestroy() {
        agentImageLookupGeneration++;
        agentImageLookupInFlight=false;
        agentImageTargetChooserShowing=false;
        agentImageTaskDialogGeneration++;
        cancelRemovedNotesUi();
        cancelManualDraftRecoveryForContextChange();
        cancelAiSelectionRender();
        cancelAgentResultPreview();
        if(activeAgentImagePlacement!=null&&!activeAgentImagePlacement.confirmed)cancelAgentImagePlacement(activeAgentImagePlacement);
        if (aiSelectionRenderer != null) {
            aiSelectionRenderer.close();
            aiSelectionRenderer = null;
        }
        if (digitizationController != null) digitizationController.close();
        handler.removeCallbacksAndMessages(null);
        if (activePdfExportCancelled != null) activePdfExportCancelled.set(true);
        if (activePdfExportFuture != null) activePdfExportFuture.cancel(true);
        activePdfExportFuture = null;
        activePdfExportCancelled = null;
        if (activePdfExportSnapshot != null) {
            activePdfExportSnapshot.close();
            activePdfExportSnapshot = null;
        }
        if(pendingLibraryRestoreStage!=null){if(!isChangingConfigurations())closeRestoreStage(pendingLibraryRestoreStage);pendingLibraryRestoreStage=null;}
        if(restorePreviewState!=null){if(!isChangingConfigurations())cancelRetainedRestorePreview();else synchronized(restorePreviewState){if(restorePreviewState.progress!=null&&restorePreviewState.progress.isShowing())restorePreviewState.progress.dismiss();restorePreviewState.progress=null;}}
        if (activePdfExportHost != null && activePdfExportHost.getParent() == appFrame) {
            appFrame.removeView(activePdfExportHost);
        }
        activePdfExportHost = null;
        if (activePdfExportDialog != null && activePdfExportDialog.isShowing()) {
            activePdfExportDialog.dismiss();
        }
        activePdfExportDialog = null;
        if (toolSettingsPopup != null) {
            toolSettingsPopup.dismiss();
        }
        collapseAiCard(false);
        releaseAiSelectionSnapshot();
        disposeTextBoxViews();
        storageExecutor.shutdown();
        manualDraftRecoveryExecutor.shutdown();
        // Pre-commit work sees the cancellation flag; an already-approved restore is allowed to
        // finish its transaction without an Activity teardown interrupting publication.
        removedNotesExecutor.shutdown();
        aiExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onInkStatsChanged(int strokes, int points, float pressure, String inputStatus) {
        strokeCount = strokes;
        pointCount = points;
        updateStatsText();
        pressureView.setText(String.format(getResources().getConfiguration().getLocales().get(0),
                getString(R.string.core_pressure_status), pressure, inputStatus));
    }

    @Override
    public void onDocumentChanged() {
        documentRevision += 1;
        cancelAiSelectionRender();
        refreshAiEditCards();
        saveStatusView.setText(R.string.core_waiting_autosave);
        handler.removeCallbacks(delayedSave);
        handler.postDelayed(delayedSave, 600);
    }

    @Override
    public void onSelectionChanged(int selectedStrokes, boolean canUndo, boolean canRedo) {
        selectionCount = selectedStrokes;
        updateStatsText();
        setActionEnabled(undoButton, canUndo);
        setActionEnabled(redoButton, canRedo);
        boolean hasSelection = selectedStrokes > 0;
        setActionEnabled(aiButton, true);
        updateDshSelectionActionVisibility();
        if (activeAiSelectionJob != null && canvasView != null &&
                activeAiSelectionSelectionRevision != canvasView.getAiSelectionRevision()) {
            cancelAiSelectionRender();
        }
        setActionEnabled(duplicateButton, hasSelection);
        setActionEnabled(plotSelectionButtonRef, hasSelection || (canvasView != null && canvasView.hasAiSelection()));
        setActionEnabled(deleteSelectionButton, hasSelection);
        setActionEnabled(cancelSelectionButton,
                hasSelection || (canvasView != null && canvasView.hasAiSelection()));
    }

    @Override
    public void onViewportChanged(int currentPage, int pageCount, int zoomPercent, String status) {
        currentPageNumber = currentPage;
        totalPageCount = pageCount;
        canvasZoomPercent = zoomPercent;
        updateStatsText();
        if (pressureView != null && status != null && !status.isEmpty()) {
            pressureView.setText(status);
        }
        if (canvasView != null) {
            updateTextBoxOverlays(canvasView.getTextBoxes());
            if (editorVisible && restoreCompleted) {
                long revision = canvasView.getViewportRevision();
                if (revision > observedViewportRevision) {
                    observedViewportRevision = revision;
                    scheduleViewportSave();
                }
            }
        }
    }

    private void scheduleViewportSave() {
        if (!editorVisible || !restoreCompleted || canvasView == null) return;
        handler.removeCallbacks(delayedViewportSave);
        handler.postDelayed(delayedViewportSave, 600);
    }

    /** Persists navigation separately from the authored note/group revision. */
    private void saveViewportState(boolean immediate) {
        if (!editorVisible || !restoreCompleted || canvasView == null || currentNoteId == null) return;
        if (immediate) handler.removeCallbacks(delayedViewportSave);
        final long revision = canvasView.getViewportRevision();
        if (revision <= savedViewportRevision) {
            maybeFinishPendingLeaveAfterViewport();
            return;
        }
        if (revision <= latestQueuedViewportRevision) return;
        if (viewportSaveInFlight && !immediate) return;
        final NoteCanvasView.PersistedViewport captured = canvasView.capturePersistedViewport();
        if (captured == null) {
            if (pendingLeaveAfterSave) failViewportSaveAndLeave();
            return;
        }
        final String noteId = currentNoteId;
        final long session = editorSessionGeneration;
        viewportSaveInFlight = true;
        viewportSaveInFlightCount++;
        latestQueuedViewportRevision = revision;
        try {
            NoteViewportStore.writeAsync(getApplicationContext(), noteId,
                    new NoteViewportStore.State(captured.relativeZoom, captured.centerX, captured.centerY),
                    saved -> runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || !noteId.equals(currentNoteId) ||
                            session != editorSessionGeneration) return;
                    viewportSaveInFlightCount = Math.max(0, viewportSaveInFlightCount - 1);
                    viewportSaveInFlight = viewportSaveInFlightCount > 0;
                    if (saved) {
                        savedViewportRevision = Math.max(savedViewportRevision, revision);
                        if (!viewportSaveInFlight && canvasView != null &&
                                canvasView.getViewportRevision() > savedViewportRevision) {
                            if (pendingLeaveAfterSave) saveViewportState(true);
                            else scheduleViewportSave();
                        } else if (!viewportSaveInFlight) {
                            maybeFinishPendingLeaveAfterViewport();
                        }
                    } else {
                        if (revision >= latestQueuedViewportRevision) {
                            latestQueuedViewportRevision = savedViewportRevision;
                        }
                        if (!viewportSaveInFlight) {
                            if (pendingLeaveAfterSave) failViewportSaveAndLeave();
                            else Toast.makeText(this, R.string.core_viewport_save_failed, Toast.LENGTH_LONG).show();
                        }
                    }
            }));
        } catch (RuntimeException rejected) {
            viewportSaveInFlightCount = Math.max(0, viewportSaveInFlightCount - 1);
            viewportSaveInFlight = viewportSaveInFlightCount > 0;
            if (revision >= latestQueuedViewportRevision) {
                latestQueuedViewportRevision = savedViewportRevision;
            }
            if (pendingLeaveAfterSave) failViewportSaveAndLeave();
            else Toast.makeText(this, R.string.core_viewport_save_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void maybeFinishPendingLeaveAfterViewport() {
        if (!pendingLeaveAfterSave || saveInFlight || viewportSaveInFlight) return;
        if (documentRevision != lastSavedRevision) {
            saveDocument(false);
            return;
        }
        if (leaveAfterViewportFailure) {
            leaveAfterViewportFailure = false;
            pendingLeaveAfterSave = false;
            showBookshelf();
            return;
        }
        if (canvasView != null && canvasView.getViewportRevision() > savedViewportRevision) {
            saveViewportState(true);
            return;
        }
        pendingLeaveAfterSave = false;
        showBookshelf();
    }

    private void failViewportSaveAndLeave() {
        Toast.makeText(this, R.string.core_viewport_save_failed, Toast.LENGTH_LONG).show();
        leaveAfterViewportFailure = true;
        if (saveInFlight) {
            pendingLeaveAfterSave = true;
            return;
        }
        if (documentRevision != lastSavedRevision) {
            pendingLeaveAfterSave = true;
            saveDocument(false);
            return;
        }
        pendingLeaveAfterSave = false;
        leaveAfterViewportFailure = false;
        showBookshelf();
    }

    @Override
    public void onTextBoxesChanged(List<NoteTextBox> textBoxes) {
        if (canvasView != null && canvasView.consumeDeferredTypographyRemeasureRequired()) {
            for (NoteTextBoxView view : textBoxViews.values()) {
                view.invalidateRenderedMeasurements();
            }
        }
        updateTextBoxOverlays(textBoxes);
        if (canvasView != null) {
            for (AiEditCardBinding binding : aiEditCards) {
                canvasView.refreshAiEditFootprint(binding.record);
            }
            refreshAiEditCards();
        }
    }

    @Override
    public void onTextBoxSelectionChanged(String textFlowId) {
        selectedTextFlowId = textFlowId;
        selectedTextBoxId = null;
        if (canvasView != null) {
            updateTextBoxOverlays(canvasView.getTextBoxes());
        }
        if (pressureView != null && textFlowId != null) {
            pressureView.setText(R.string.core_text_flow_selected);
        }
    }

    @Override
    public void onTextInsertRequested(float worldX, float worldY) {
        if (hasPendingManualDraftClear(currentNoteId)) {
            Toast.makeText(this, R.string.core_manual_draft_cleanup_running, Toast.LENGTH_LONG).show();
            return;
        }
        if (unresolvedManualDraftNoteIds.contains(currentNoteId)) {
            offerManualDraftRecovery(currentNoteId);
            return;
        }
        if (!commitInlineTextEditorExcept(null)) return;
        NoteTextBox inserted = canvasView.addTextBoxAt(
                NoteTextBox.Format.MARKDOWN, "", worldX, worldY);
        if (inserted == null) {
            return;
        }
        newlyInsertedTextBoxIds.add(inserted.id);
        selectedTextBoxId = inserted.id;
        selectedTextFlowId = inserted.flowId;
        updateTextBoxOverlays(canvasView.getTextBoxes());
        beginInlineTextEditing(inserted.id);
    }

    private void configureWindow() {
        Window window = getWindow();
        window.setStatusBarColor(SURFACE_COLOR);
        window.setNavigationBarColor(Color.rgb(240, 238, 232));
        window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
    }

    private void showBookshelf() {
        cancelRemovedNotesUi();
        cancelManualDraftRecoveryForContextChange();
        if (editorVisible && !commitOrCheckpointBeforeLeaving()) return;
        flushPendingAiInputDraft();
        bookshelfCatalogRenderedForTest=false;
        pendingVideoHubAfterSave=false;
        if (digitizationController != null) digitizationController.pause();
        handler.removeCallbacks(delayedSave);
        handler.removeCallbacks(delayedViewportSave);
        disposeTextBoxViews();
        editorVisible = false;
        restoreCompleted = false;
        pendingLeaveAfterSave = false;
        leaveAfterViewportFailure = false;
        bookshelfLoadGeneration += 1;
        if (toolSettingsPopup != null) {
            toolSettingsPopup.dismiss();
        }
        closeAiCard();
        setContentView(createBookshelfView());
        loadBookshelf(bookshelfLoadGeneration);
    }

    private View createBookshelfView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(SURFACE_COLOR);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(24), dp(20), dp(24), dp(12));
        LinearLayout brandRow = new LinearLayout(this);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        BookshelfMarkView brandMark = new BookshelfMarkView(this);
        LinearLayout.LayoutParams brandMarkParams = new LinearLayout.LayoutParams(dp(52), dp(42));
        brandMarkParams.rightMargin = dp(14);
        brandRow.addView(brandMark, brandMarkParams);
        LinearLayout titleGroup = new LinearLayout(this);
        titleGroup.setOrientation(LinearLayout.VERTICAL);
        TextView title = text("PadNote", 28, INK_COLOR);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titleGroup.addView(title);
        titleGroup.addView(text(getString(R.string.core_shelf_subtitle), 14, Color.rgb(103, 116, 126)));
        brandRow.addView(titleGroup, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button languageButton = pillButton(getString(R.string.core_language), BUTTON_QUIET);
        brandRow.addView(languageButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        languageButton.setOnClickListener(view -> showLanguagePicker());
        header.addView(brandRow, matchWrap());

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actionsParams = matchWrap();
        actionsParams.topMargin = dp(12);
        HorizontalScrollView actionsScroll = new HorizontalScrollView(this);
        actionsScroll.setHorizontalScrollBarEnabled(false);
        actionsScroll.setFillViewport(true);
        actionsScroll.setHorizontalFadingEdgeEnabled(true);
        actionsScroll.setFadingEdgeLength(dp(16));
        actionsScroll.addView(actions, new HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        header.addView(actionsScroll, actionsParams);
        LinearLayout primaryActions = PadNoteUi.toolbarGroup(this);
        LinearLayout libraryActions = PadNoteUi.toolbarGroup(this);
        Button createButton = pillButton(getString(R.string.core_create_note), BUTTON_PRIMARY);
        createButton.setOnClickListener(view -> showCreateNoteDialog());
        addShelfAction(primaryActions, createButton);
        Button pendingVideoButton=pillButton(getString(R.string.core_pending_videos),BUTTON_QUIET);
        pendingVideoButton.setContentDescription(getString(R.string.core_pending_videos_desc));
        pendingVideoButton.setOnClickListener(view->{if(android.os.Build.VERSION.SDK_INT>=27)showPendingVideoArtifacts(null);});
        addShelfAction(libraryActions, pendingVideoButton);
        Button importButton = pillButton(getString(R.string.core_import_note), BUTTON_QUIET);
        importButton.setOnClickListener(view -> launchImportNote());
        addShelfAction(libraryActions, importButton);
        Button removedNotesButton = pillButton(getString(R.string.core_removed_notes_button), BUTTON_QUIET);
        removedNotesButton.setOnClickListener(view -> showRemovedNotes());
        addShelfAction(libraryActions, removedNotesButton);
        Button agentButton = pillButton(getString(R.string.core_agent), BUTTON_QUIET);
        List<AgentConnectionStore.Config> agentProfiles = agentConnectionStore.listSummaries();
        long verifiedAgents = agentProfiles.stream().filter(AgentConnectionStore.Config::verified).count();
        agentButton.setContentDescription(agentProfiles.isEmpty()
                ? getString(R.string.core_agent_button_setup)
                : getString(R.string.core_agent_button_summary, agentProfiles.size(), verifiedAgents));
        agentButton.setOnClickListener(view -> showAgentConnectionDialog());
        addShelfAction(libraryActions, agentButton);
        Button libraryButton = pillButton(getString(R.string.core_library_button), BUTTON_TONAL);
        libraryButton.setContentDescription(getString(R.string.core_library_desc));
        libraryButton.setOnClickListener(view -> showLibraryActions());
        addShelfAction(libraryActions, libraryButton);
        actions.addView(primaryActions);
        LinearLayout.LayoutParams libraryGroupParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        libraryGroupParams.leftMargin = dp(8);
        actions.addView(libraryActions, libraryGroupParams);
        root.addView(header);

        TextView sectionTitle = text(getString(R.string.core_recent_notes), 17, INK_COLOR);
        sectionTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        sectionTitle.setPadding(dp(30), dp(18), dp(30), dp(12));
        shelfSectionTitle = sectionTitle;
        root.addView(sectionTitle);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        bookshelfList = new LinearLayout(this);
        bookshelfList.setOrientation(LinearLayout.VERTICAL);
        bookshelfList.setPadding(dp(20), dp(4), dp(20), dp(34));
        TextView loading = text(getString(R.string.core_loading_shelf), 14, Color.rgb(104, 116, 126));
        loading.setGravity(Gravity.CENTER);
        bookshelfList.addView(loading, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(160)));
        scroll.addView(bookshelfList, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private void addShelfAction(LinearLayout group, Button button) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
        params.setMargins(dp(2), 0, dp(2), 0);
        group.addView(button, params);
    }

    private static final class RemovedNotePreview {
        final String noteId, currentRevision, currentDigest, title;
        final String sourceRevision, sourceDigest;
        final int pages, strokes, videos, vaultItems;
        final boolean hasPdf, hasCover;
        RemovedNotePreview(String noteId, String currentRevision, String currentDigest,
                String title, String sourceRevision, String sourceDigest, int pages, int strokes,
                int videos, int vaultItems, boolean hasPdf, boolean hasCover) {
            this.noteId=noteId;this.currentRevision=currentRevision;this.currentDigest=currentDigest;
            this.title=title;this.sourceRevision=sourceRevision;this.sourceDigest=sourceDigest;
            this.pages=pages;this.strokes=strokes;this.videos=videos;this.vaultItems=vaultItems;
            this.hasPdf=hasPdf;this.hasCover=hasCover;
        }
    }

    private boolean removedNotesRequestActive(long request, int shelfGeneration) {
        return request == removedNotesRequestSerial && shelfGeneration == bookshelfLoadGeneration
                && !editorVisible && !isFinishing() && !isDestroyed();
    }

    private void cancelRemovedNotesUi() {
        cancelActiveRemovedNotesOperation();
        removedNotesRequestSerial++;
        if (removedNotesProgress != null) {
            if (removedNotesProgress.isShowing()) removedNotesProgress.dismiss();
            removedNotesProgress = null;
        }
        if (removedNotesDialog != null) {
            if (removedNotesDialog.isShowing()) removedNotesDialog.dismiss();
            removedNotesDialog = null;
        }
    }

    private void cancelActiveRemovedNotesOperation() {
        AtomicBoolean cancelled=activeRemovedNotesCancelled;
        AtomicBoolean committing=activeRemovedNotesCommitStarted;
        if(cancelled!=null) synchronized(cancelled) {
            if(committing==null||!committing.get()) cancelled.set(true);
        }
        activeRemovedNotesCancelled=null;
        activeRemovedNotesCommitStarted=null;
    }

    private AtomicBoolean[] beginRemovedNotesOperation() {
        cancelActiveRemovedNotesOperation();
        AtomicBoolean cancelled=new AtomicBoolean(false);
        AtomicBoolean committing=new AtomicBoolean(false);
        activeRemovedNotesCancelled=cancelled;
        activeRemovedNotesCommitStarted=committing;
        return new AtomicBoolean[]{cancelled,committing};
    }

    private ProgressDialog showRemovedNotesProgress(long request, int shelfGeneration, String message) {
        ProgressDialog progress = new ProgressDialog(this);
        progress.setMessage(message);
        progress.setIndeterminate(true);
        progress.setCancelable(true);
        progress.setOnCancelListener(dialog -> {
            if (request == removedNotesRequestSerial) {
                cancelActiveRemovedNotesOperation();
                removedNotesRequestSerial++;
            }
            if (removedNotesProgress == progress) removedNotesProgress = null;
        });
        progress.show();
        removedNotesProgress = progress;
        return progress;
    }

    private void dismissRemovedNotesProgress(long request) {
        if (request == removedNotesRequestSerial && removedNotesProgress != null) {
            if (removedNotesProgress.isShowing()) removedNotesProgress.dismiss();
            removedNotesProgress = null;
        }
    }

    private void showRemovedNotes() {
        if (android.os.Build.VERSION.SDK_INT < 27) {
            new AlertDialog.Builder(this).setTitle(R.string.core_removed_notes_button)
                    .setMessage(R.string.core_removed_notes_legacy_unavailable)
                    .setPositiveButton(R.string.core_done, null).show();
            return;
        }
        cancelRemovedNotesUi();
        final long request = removedNotesRequestSerial;
        final int shelfGeneration = bookshelfLoadGeneration;
        beginRemovedNotesOperation();
        showRemovedNotesProgress(request, shelfGeneration, getString(R.string.core_removed_notes_loading));
        removedNotesExecutor.execute(() -> {
            RemovedNoteRecoveryStore.Inventory inventory = null;
            Exception failure = null;
            try { inventory = RemovedNoteRecoveryStore.list(this); }
            catch (Exception error) { failure = error; }
            final RemovedNoteRecoveryStore.Inventory loaded = inventory;
            final Exception loadFailure = failure;
            runOnUiThread(() -> {
                if (!removedNotesRequestActive(request, shelfGeneration)) return;
                dismissRemovedNotesProgress(request);
                if (loadFailure != null) {
                    new AlertDialog.Builder(this).setTitle(R.string.core_removed_notes_button)
                            .setMessage(R.string.core_removed_notes_load_failed)
                            .setPositiveButton(R.string.core_done, null).show();
                    return;
                }
                showRemovedNotesInventory(loaded, request, shelfGeneration);
            });
        });
    }

    private void showRemovedNotesInventory(RemovedNoteRecoveryStore.Inventory inventory,
            long request, int shelfGeneration) {
        StringBuilder message = new StringBuilder();
        if (inventory.unavailableCount > 0) {
            message.append(getString(R.string.core_removed_notes_partial_warning));
        }
        if (inventory.entries.isEmpty()) {
            if (message.length() > 0) message.append("\n\n");
            message.append(getString(R.string.core_removed_notes_empty));
            removedNotesDialog = new AlertDialog.Builder(this)
                    .setTitle(R.string.core_removed_notes_button).setMessage(message)
                    .setPositiveButton(R.string.core_done, null).show();
            return;
        }
        String[] labels = new String[inventory.entries.size()];
        for (int i=0;i<labels.length;i++) labels[i]=inventory.entries.get(i).title;
        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18),dp(8),dp(18),dp(8));
        if (inventory.unavailableCount > 0) {
            TextView warning=text(message.toString(),13,AMBER_TEXT);
            warning.setPadding(dp(6),dp(8),dp(6),dp(12));
            content.addView(warning,matchWrap());
        }
        android.widget.ListView list=new android.widget.ListView(this);
        list.setDivider(new ColorDrawable(CARD_STROKE));
        list.setDividerHeight(dp(1));
        list.setAdapter(ChoiceRows.adapter(this,labels));
        int listHeight=Math.min(dp(420),Math.max(dp(160),(getResources().getDisplayMetrics().heightPixels*2)/3));
        content.addView(list,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,listHeight));
        AlertDialog dialog=ChoiceRows.builder(this).setTitle(R.string.core_removed_notes_button)
                .setView(content).setNegativeButton(R.string.core_close,null).create();
        list.setOnItemClickListener((parent,view,which,id)->{
            dialog.dismiss();
            inspectRemovedNote(inventory.entries.get(which),request,shelfGeneration);
        });
        dialog.setOnDismissListener(d->{if(removedNotesDialog==dialog)removedNotesDialog=null;});
        removedNotesDialog=dialog;
        dialog.show();
    }

    private RemovedNotePreview inspectRemovedNote( String noteId) throws Exception {
        NoteGroupFacade facade = new NoteGroupFacade(this);
        com.padnote.android.streaming.StreamingGroupStore.Snapshot current = facade.openGroupIncludingRetired(noteId);
        if (current == null || !noteId.equals(current.localId)
                || !"MANUAL_UPDATE_V2".equals(current.action())) throw new java.io.IOException("RETIRED_GROUP_CHANGED");
        JSONObject retiredBody = new JSONObject(new String(current.readSmall("body.bin",
                (int)com.padnote.android.streaming.StreamingGroupStore.BODY_MAX), StandardCharsets.UTF_8));
        if (!NoteGroupFacade.isRetiredDocument(retiredBody)
                || retiredBody.optLong("_padnoteShelfRetiredAt", 0) <= 0) throw new java.io.IOException("GROUP_NOTE_NOT_RETIRED");
        com.padnote.android.streaming.StreamingGroupStore.BaseRevisionRef base = current.baseRevisionRef();
        if (base == null) throw new java.io.IOException("RETIRED_RESTORE_BASE_MISSING");
        com.padnote.android.streaming.StreamingGroupStore.Snapshot source =
                facade.openGroupRevision(noteId, base.revision, base.digest);
        if (source == null || !noteId.equals(source.localId) || !current.lineage.equals(source.lineage))
            throw new java.io.IOException("RETIRED_RESTORE_SOURCE_IDENTITY_INVALID");
        JSONObject body = new JSONObject(new String(source.readSmall("body.bin",
                (int)com.padnote.android.streaming.StreamingGroupStore.BODY_MAX), StandardCharsets.UTF_8));
        if (NoteGroupFacade.isRetiredDocument(body)) throw new java.io.IOException("RETIRED_RESTORE_SOURCE_IS_RETIRED");
        Map<String,Long> members = source.memberSizes();
        int videos=0, vault=0;
        for (String member : members.keySet()) {
            if (member.startsWith("video/") && member.endsWith("/content.bin")) videos++;
            else if (member.startsWith("vault/") && member.endsWith("/content.bin")) vault++;
        }
        String title=body.optString("title", getString(R.string.core_removed_notes_fallback_title));
        if (title.trim().isEmpty()) title=getString(R.string.core_removed_notes_fallback_title);
        return new RemovedNotePreview(noteId,current.revision,current.digest,title,
                source.revision,source.digest,Math.max(1,body.optInt("pageCount",1)),
                body.optJSONArray("strokes")==null?0:body.optJSONArray("strokes").length(),
                videos,vault,members.containsKey("pdf.bin"),members.containsKey("cover.bin"));
    }

    private void inspectRemovedNote(RemovedNoteRecoveryStore.Entry entry, long previousRequest,
            int shelfGeneration) {
        if (!removedNotesRequestActive(previousRequest, shelfGeneration)) return;
        if (removedNotesDialog != null && removedNotesDialog.isShowing()) removedNotesDialog.dismiss();
        final long request = ++removedNotesRequestSerial;
        beginRemovedNotesOperation();
        showRemovedNotesProgress(request, shelfGeneration, getString(R.string.core_removed_notes_loading));
        removedNotesExecutor.execute(() -> {
            RemovedNotePreview preview = null;
            Exception failure = null;
            try { preview = inspectRemovedNote(entry.noteId); }
            catch (Exception error) { failure = error; }
            final RemovedNotePreview ready=preview;
            final Exception inspectFailure=failure;
            runOnUiThread(() -> {
                if (!removedNotesRequestActive(request, shelfGeneration)) return;
                dismissRemovedNotesProgress(request);
                if (inspectFailure != null) {
                    new AlertDialog.Builder(this).setTitle(entry.title)
                            .setMessage(R.string.core_removed_notes_load_failed)
                            .setPositiveButton(R.string.core_done, null).show();
                    return;
                }
                showRemovedNoteConfirmation(ready, request, shelfGeneration);
            });
        });
    }

    private void showRemovedNoteConfirmation(RemovedNotePreview preview, long request,
            int shelfGeneration) {
        String yes=getString(R.string.core_removed_notes_present);
        String no=getString(R.string.core_removed_notes_absent);
        String message=getString(R.string.core_removed_notes_preview_complete)+"\n\n"
                +getString(R.string.core_removed_notes_preview_summary, preview.pages, preview.strokes,
                preview.hasPdf?yes:no, preview.hasCover?yes:no, preview.videos, preview.vaultItems)+"\n\n"
                +getString(R.string.core_removed_notes_preview_identity)+"\n\n"
                +getString(R.string.core_removed_notes_commit_boundary);
        AlertDialog dialog=new AlertDialog.Builder(this)
                .setTitle(getString(R.string.core_removed_notes_preview_title,preview.title))
                .setMessage(message)
                .setNegativeButton(R.string.core_cancel,null)
                .setPositiveButton(R.string.core_removed_notes_restore_action,(d,w)->
                        restoreRemovedNote(preview,request,shelfGeneration)).create();
        dialog.setOnDismissListener(d->{if(removedNotesDialog==dialog)removedNotesDialog=null;});
        removedNotesDialog=dialog;
        dialog.show();
    }

    private void restoreRemovedNote(RemovedNotePreview preview, long previousRequest,
            int shelfGeneration) {
        if (!removedNotesRequestActive(previousRequest, shelfGeneration)) return;
        final long request=++removedNotesRequestSerial;
        AtomicBoolean[] operation=beginRemovedNotesOperation();
        AtomicBoolean cancelled=operation[0];
        AtomicBoolean commitStarted=operation[1];
        showRemovedNotesProgress(request,shelfGeneration,getString(R.string.core_removed_notes_restore_running));
        removedNotesExecutor.execute(() -> {
            Exception failure=null;
            try {
                new NoteGroupFacade(this).restoreRetiredGroupToBase(preview.noteId,
                        preview.currentRevision,preview.currentDigest,
                        preview.sourceRevision,preview.sourceDigest,(before,incoming)->{
                            synchronized(cancelled) {
                                if(cancelled.get()) throw new java.io.IOException("RETIRED_RESTORE_CANCELLED");
                                if(before==null||!preview.noteId.equals(before.localId)
                                        ||!preview.currentRevision.equals(before.revision)
                                        ||!preview.currentDigest.equalsIgnoreCase(before.digest)
                                        ||incoming==null||!preview.noteId.equals(incoming.identity.destinationLocalId())
                                        ||preview.sourceRevision.equals(incoming.revision)
                                        ||preview.currentRevision.equals(incoming.revision))
                                    throw new java.io.IOException("RETIRED_RESTORE_PREVIEW_BINDING_CHANGED");
                                commitStarted.set(true);
                            }
                            handler.post(()->{
                                if(request==removedNotesRequestSerial&&removedNotesProgress!=null) {
                                    removedNotesProgress.setCancelable(false);
                                    removedNotesProgress.setMessage(getString(R.string.core_removed_notes_restore_running));
                                }
                            });
                            return true;
                        });
            } catch (Exception error) { failure=error; }
            final Exception restoreFailure=failure;
            runOnUiThread(() -> {
                if (!removedNotesRequestActive(request, shelfGeneration)) {
                    if (commitStarted.get()&&!editorVisible
                            &&shelfGeneration==bookshelfLoadGeneration&&!isFinishing()&&!isDestroyed())
                        refreshBookshelf();
                    return;
                }
                dismissRemovedNotesProgress(request);
                if (restoreFailure == null) {
                    refreshBookshelf();
                    Toast.makeText(this,R.string.core_removed_notes_restore_complete,Toast.LENGTH_LONG).show();
                } else {
                    refreshBookshelf();
                    new AlertDialog.Builder(this).setTitle(preview.title)
                            .setMessage(R.string.core_removed_notes_restore_failed)
                            .setPositiveButton(R.string.core_done,null).show();
                }
            });
        });
    }

    private void showLanguagePicker() {
        if (aiBusy || aiMaterialLoading || aiConversationLoading) {
            new AlertDialog.Builder(this).setMessage(R.string.core_language_busy)
                    .setPositiveButton(R.string.core_done, null).show();
            return;
        }
        String[] names = {getString(R.string.core_follow_system), "简体中文", "English", "日本語", "한국어", "Español", "Français", "Deutsch"};
        int selected = AppLanguage.selectedIndex(this);
        names[selected] = "✓  " + names[selected];
        ChoiceRows.builder(this).setTitle(getString(R.string.core_language))
                .setAdapter(ChoiceRows.adapter(this, names), (dialog, which) -> {
                    String tag = AppLanguage.TAGS[which];
                    if (which == selected) return;
                    AppLanguage.set(this, tag);
                    dialog.dismiss();
                    if (android.os.Build.VERSION.SDK_INT < 33) recreate();
                })
                .setNegativeButton(R.string.core_cancel, null)
                .show();
    }

    /**
     * The one button builder for chrome outside the canvas: filled pill for the
     * primary action, tinted pill for per-card actions, quiet text for secondary
     * ones. Replaces the old system-default buttons whose platform blue clashed
     * with the paper palette.
     */
    private Button pillButton(String label, int style) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setMinHeight(0);
        button.setMinWidth(0);
        button.setStateListAnimator(null);
        int fill = Color.TRANSPARENT;
        int stroke = Color.TRANSPARENT;
        float radius = 19f;
        switch (style) {
            case BUTTON_PRIMARY:
                button.setTextSize(14);
                button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                button.setTextColor(Color.WHITE);
                fill = ACCENT_COLOR;
                break;
            case BUTTON_TONAL:
                button.setTextSize(13);
                button.setTextColor(ACCENT_COLOR);
                fill = ACCENT_TINT;
                radius = 19f;
                break;
            case BUTTON_DANGER:
                button.setTextSize(13);
                button.setTextColor(Color.rgb(178, 58, 48));
                fill = Color.rgb(250, 238, 236);
                radius = 19f;
                break;
            default: // BUTTON_QUIET
                button.setTextSize(13);
                button.setTextColor(SECONDARY_TEXT);
                break;
        }
        if (style == BUTTON_QUIET) {
            stroke = CARD_STROKE;
        }
        button.setBackground(roundedBackground(fill, stroke, radius));
        applyPressFeedback(button, radius);
        button.setPadding(dp(16), 0, dp(16), 0);
        return button;
    }

    /** White rounded card surface used across the bookshelf and dialogs. */
    private LinearLayout cardSurface(float cornerRadiusDp, int paddingDp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = roundedBackground(CARD_COLOR, CARD_STROKE,
                cornerRadiusDp);
        card.setBackground(background);
        card.setElevation(dp(2));
        card.setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp));
        return card;
    }

    private LinearLayout verticalPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(4), 0, dp(4), 0);
        return panel;
    }

    private LinearLayout labeledField(String label, View field) {
        LinearLayout group = verticalPanel();
        TextView caption = text(label, 12, SECONDARY_TEXT);
        caption.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        group.addView(caption, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (field instanceof EditText) stylePaperInput((EditText) field);
        LinearLayout.LayoutParams fieldParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fieldParams.topMargin = dp(4);
        group.addView(field, fieldParams);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(10);
        group.setLayoutParams(params);
        return group;
    }

    private void stylePaperInput(EditText input) {
        input.setMinHeight(dp(48));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        input.setBackground(roundedBackground(CARD_COLOR, CARD_STROKE, 19f));
        applyPressFeedback(input, 19f);
    }

    private TextView sectionCaption(String value) {
        return text(value, 12, SECONDARY_TEXT);
    }

    private void loadBookshelf(int generation) {
        final long started=android.os.SystemClock.elapsedRealtime();
        bookshelfLoadStartedForTest=started;
        bookshelfCatalogRenderedForTest=false;bookshelfStageForTest="LIST_LOADING";
        bookshelfCoverCountForTest=0;bookshelfCoverFailureCountForTest=0;
        storageExecutor.execute(() -> {
            try {
                List<NoteStore.Entry> entries=NoteStore.list(this);
                bookshelfStageForTest="NOTES_LOADED";
                runOnUiThread(()->{
                    if(editorVisible||generation!=bookshelfLoadGeneration)return;
                    lastShelfEntries=entries;lastShelfCovers=new java.util.HashMap<>();
                    renderBookshelf(entries,java.util.Collections.emptyList());
                    bookshelfCatalogRenderedForTest=true;bookshelfStageForTest="CATALOG_RENDERED";
                });
                java.util.Map<String,Bitmap> covers=new java.util.HashMap<>();
                bookshelfStageForTest="COVERS_LOADING";
                int completed=0,failures=0;
                for(NoteStore.Entry entry:entries){
                    if(generation!=bookshelfLoadGeneration)return;
                    try{Bitmap cover=CoverStore.load(this,entry.id,320);if(cover!=null)covers.put(entry.id,cover);}
                    catch(Exception optionalCoverFailure){failures++;}
                    completed++;bookshelfCoverCountForTest=completed;bookshelfCoverFailureCountForTest=failures;
                }
                recoveryScanStateForTest="SCANNING";
                List<NoteStore.RecoveryEntry> recovery=NoteStore.listRecovery(this);
                recoveryScanStateForTest="COMPLETE";
                runOnUiThread(()->{
                    if(editorVisible||generation!=bookshelfLoadGeneration)return;
                    lastShelfCovers=covers;lastRecoveryEntries=recovery;
                    for(java.util.Map.Entry<String,Bitmap> item:covers.entrySet()){
                        FrameLayout slot=shelfCoverSlots.get(item.getKey());
                        if(slot==null||slot.getParent()==null)continue;
                        slot.removeAllViews();ImageView image=new ImageView(this);image.setImageBitmap(item.getValue());
                        image.setScaleType(ImageView.ScaleType.CENTER_CROP);image.setContentDescription(getString(R.string.core_note_cover_alt));
                        slot.addView(image,new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
                    }
                    if(!recovery.isEmpty())renderRecoverySection(recovery);
                    bookshelfCatalogRenderedForTest=true;bookshelfStageForTest="RENDERED";
                });
            } catch (Exception error) {
                bookshelfStageForTest="FAILED";recoveryScanStateForTest="FAILED";
                runOnUiThread(() -> {
                    if (!editorVisible && generation == bookshelfLoadGeneration) {
                        if(!bookshelfCatalogRenderedForTest){
                            bookshelfList.removeAllViews();
                            TextView message = text(getString(R.string.core_bookshelf_load_error,safeError(error)),14,Color.rgb(143, 47, 43));
                            message.setGravity(Gravity.CENTER);
                            bookshelfList.addView(message, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(180)));
                        }
                    }
                });
            }
        });
    }

    private void refreshBookshelf() {
        if (!editorVisible) {
            bookshelfLoadGeneration += 1;
            loadBookshelf(bookshelfLoadGeneration);
        }
    }

    private void renderBookshelf(List<NoteStore.Entry> entries,
                                 List<NoteStore.RecoveryEntry> recoveryEntries) {
        bookshelfList.removeAllViews();
        shelfCoverSlots.clear();
        lastShelfEntries = entries;
        bookshelfCatalogRenderedForTest=true;
        lastRecoveryEntries = recoveryEntries;
        shelfSectionTitle.setText(entries.isEmpty() ? getString(R.string.core_recent_notes)
                : getString(R.string.core_recent_count, entries.size()));
        addFirstRunGuideCard();
        Button sampleButton = pillButton(getString(R.string.core_open_sample_note), BUTTON_QUIET);
        sampleButton.setContentDescription(getString(R.string.core_open_sample_note));
        sampleButton.setMinHeight(dp(48));
        LinearLayout.LayoutParams sampleParams = matchWrap();
        sampleParams.setMargins(dp(0), dp(4), dp(0), dp(8));
        bookshelfList.addView(sampleButton, sampleParams);
        sampleButton.setOnClickListener(view -> openSampleNote());
        if (entries.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            BookshelfMarkView icon = new BookshelfMarkView(this);
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(92), dp(76));
            iconParams.bottomMargin = dp(16);
            empty.addView(icon, iconParams);
            TextView message = text(getString(R.string.core_empty_shelf),
                    15, SECONDARY_TEXT);
            message.setGravity(Gravity.CENTER);
            empty.addView(message);
            Button create = pillButton(getString(R.string.core_create_note), BUTTON_PRIMARY);
            create.setOnClickListener(view -> showCreateNoteDialog());
            LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
            buttonParams.setMargins(0, dp(14), 0, 0);
            empty.addView(create, buttonParams);
            bookshelfList.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(300)));
            renderRecoverySection(recoveryEntries);
            renderVaultSection();
            return;
        }

        int screenWidthDp = getResources().getConfiguration().screenWidthDp;
        int columns = Math.max(2, Math.min(3, screenWidthDp / 340));
        for (int start = 0; start < entries.size(); start += columns) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            for (int column = 0; column < columns; column++) {
                int index = start + column;
                View child = index < entries.size() ? createNoteCard(entries.get(index)) : new View(this);
                child.setMinimumHeight(dp(292));
                LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                cardParams.setMargins(dp(10), dp(9), dp(10), dp(9));
                row.addView(child, cardParams);
            }
            row.setMinimumHeight(dp(310));
            // Let multiline titles and metadata expand the row, and keep the row
            // below its measured children so later shelf sections cannot overlap it.
            row.addOnLayoutChangeListener((view, left, top, right, bottom,
                    oldLeft, oldTop, oldRight, oldBottom) -> {
                int requiredHeight = dp(310);
                for (int i = 0; i < row.getChildCount(); i++) {
                    View card = row.getChildAt(i);
                    LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) card.getLayoutParams();
                    requiredHeight = Math.max(requiredHeight, card.getMeasuredHeight()
                            + params.topMargin + params.bottomMargin);
                }
                if (row.getMeasuredHeight() < requiredHeight) {
                    row.setMinimumHeight(requiredHeight);
                    row.requestLayout();
                }
            });
            bookshelfList.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        renderRecoverySection(recoveryEntries);
        renderVaultSection();
    }

    private void openSampleNote() {
        if (sampleOpenInFlight) return;
        sampleOpenInFlight = true;
        storageExecutor.execute(() -> {
            NoteStore.Entry entry = null;
            boolean created = false;
            String failure = null;
            try {
                String sampleId = preferences.getString("padnoteSampleNoteId", "");
                if (!sampleId.isEmpty()) {
                    for (NoteStore.Entry candidate : NoteStore.list(this)) {
                        if (sampleId.equals(candidate.id)) { entry = candidate; break; }
                    }
                }
                if (entry == null) {
                    JSONObject document = WelcomeNoteFactory.create(
                            getString(R.string.core_sample_note_title),
                            getString(R.string.core_sample_note_body), System.currentTimeMillis());
                    entry = NoteStore.importDocument(this, document,
                            getString(R.string.core_sample_note_title));
                    created = true;
                }
            } catch (Exception error) {
                failure = error.getMessage();
            }
            NoteStore.Entry result = entry;
            boolean wasCreated = created;
            String errorMessage = failure;
            runOnUiThread(() -> {
                sampleOpenInFlight = false;
                if (errorMessage != null || result == null) {
                    Toast.makeText(this, getString(R.string.core_sample_open_failed), Toast.LENGTH_LONG).show();
                    return;
                }
                if (wasCreated) preferences.edit().putString("padnoteSampleNoteId", result.id).apply();
                openNote(result);
            });
        });
    }

    private void renderRecoverySection(List<NoteStore.RecoveryEntry> entries) {
        if (entries == null || entries.isEmpty()) return;
        TextView heading = text(getString(R.string.core_recovery_needed,entries.size()), 17, Color.rgb(143, 47, 43));
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        heading.setPadding(dp(30), dp(24), dp(30), dp(8));
        bookshelfList.addView(heading, matchWrap());
        for (NoteStore.RecoveryEntry entry : entries) {
            LinearLayout card = cardSurface(16f, 18);
            card.addView(text(entry.label + " · " + entry.noteId, 14, INK_COLOR));
            card.addView(text(getString(R.string.core_recovery_explanation),
                    12, SECONDARY_TEXT));
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            if (entry.unsavedDraft) {
                Button restore = pillButton(getString(R.string.core_recovery_restore), BUTTON_TONAL);
                restore.setOnClickListener(view -> restoreRecoveryDraft(entry));
                actions.addView(restore, new LinearLayout.LayoutParams(0, dp(40), 1f));
            }
            Button export = pillButton(getString(R.string.core_recovery_export), BUTTON_QUIET);
            export.setOnClickListener(view -> launchRecoveryExport(entry));
            LinearLayout.LayoutParams exportParams = new LinearLayout.LayoutParams(0, dp(40), 1f);
            exportParams.leftMargin = dp(8);
            actions.addView(export, exportParams);
            LinearLayout.LayoutParams actionParams = matchWrap();
            actionParams.topMargin = dp(10);
            card.addView(actions, actionParams);
            LinearLayout.LayoutParams cardParams = matchWrap();
            cardParams.setMargins(dp(30), dp(6), dp(30), dp(6));
            bookshelfList.addView(card, cardParams);
        }
    }

    private void restoreRecoveryDraft(NoteStore.RecoveryEntry recovery) {
        storageExecutor.execute(() -> {
            try {
                NoteStore.Entry restored = NoteStore.restoreDraft(this, recovery.noteId);
                runOnUiThread(() -> {
                    Toast.makeText(this, getString(R.string.core_recovery_restored), Toast.LENGTH_SHORT).show();
                    openNote(restored);
                });
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.core_recovery_restore_failed,safeError(error)), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void launchRecoveryExport(NoteStore.RecoveryEntry recovery) {
        pendingRecoveryFile = recovery.file;
        pendingAiConversationRecoverySnapshot = null;
        pendingRecoveryName = recovery.noteId + "-recovery.json";
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, pendingRecoveryName);
        startActivityForResult(intent, REQUEST_EXPORT_RECOVERY);
    }

    /**
     * Dismissible onboarding card pinned to the top of the shelf. The knowledge
     * base lives inside a per-note overflow menu, so without this the feature is
     * effectively invisible to a new user; shown once until dismissed.
     */
    private void addFirstRunGuideCard() {
        if (preferences.getBoolean("guideDismissedV1", false)) {
            return;
        }
        LinearLayout card = cardSurface(20f, 18);
        LinearLayout.LayoutParams params = matchWrap();
        params.setMargins(dp(0), dp(4), dp(0), dp(12));
        bookshelfList.addView(card, params);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(getString(R.string.core_guide_title), 16, INK_COLOR);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView dismiss = text("✕", 14, FAINT_TEXT);
        dismiss.setPadding(dp(12), dp(6), dp(4), dp(6));
        dismiss.setClickable(true);
        dismiss.setContentDescription(getString(R.string.core_guide_close));
        dismiss.setOnClickListener(view -> {
            preferences.edit().putBoolean("guideDismissedV1", true).apply();
            card.setVisibility(View.GONE);
        });
        head.addView(dismiss);
        card.addView(head);

        card.addView(guideStep("01", getString(R.string.core_guide_write_title),
                getString(R.string.core_guide_write_detail), ACCENT_COLOR));
        card.addView(guideStep("02", getString(R.string.core_guide_ai_title),
                getString(R.string.core_guide_ai_detail), ACCENT_COLOR));
        card.addView(guideStep("03", getString(R.string.core_guide_vault_title),
                getString(R.string.core_guide_vault_detail), ACCENT_COLOR));
    }

    /** One icon + bold lead + caption line, used by every guide surface. */
    private View guideStep(String icon, String title, String detail, int iconColor) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(9), 0, 0);
        row.setGravity(Gravity.TOP);
        TextView badge = text(icon, 14, iconColor);
        badge.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setMinWidth(dp(28));
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeParams.rightMargin = dp(9);
        row.addView(badge, badgeParams);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(title, 14, INK_COLOR);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        column.addView(name);
        column.addView(text(detail, 12, SECONDARY_TEXT));
        row.addView(column, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    /**
     * Knowledge-base section: one Markdown file per digitized note, plus the
     * guidance that makes the feature discoverable before the first conversion.
     */
    private void renderVaultSection() {
        List<VaultStore.VaultNote> vaultNotes = vaultStore.list();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(6), dp(34), dp(6), dp(10));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView sectionTitle = text(vaultNotes.isEmpty()
                ? getString(R.string.core_vault_title)
                : getString(R.string.core_vault_title_count,getString(R.string.core_vault_title),vaultNotes.size()),
                17, INK_COLOR);
        sectionTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titles.addView(sectionTitle);
        titles.addView(sectionCaption(getString(R.string.core_vault_caption)));
        header.addView(titles, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button what = pillButton(getString(R.string.core_vault_what), BUTTON_QUIET);
        what.setOnClickListener(view -> showVaultGuideDialog());
        header.addView(what, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        bookshelfList.addView(header);

        if (vaultNotes.isEmpty()) {
            LinearLayout.LayoutParams guideParams = matchWrap();
            guideParams.setMargins(dp(0), dp(4), dp(0), dp(6));
            bookshelfList.addView(vaultEmptyGuide(), guideParams);
            return;
        }
        Map<String, Long> shelfModified = new LinkedHashMap<>();
        for (NoteStore.Entry entry : lastShelfEntries) {
            shelfModified.put(entry.id, entry.updatedAt);
        }
        for (VaultStore.VaultNote note : vaultNotes) {
            bookshelfList.addView(createVaultRow(note,
                    shelfModified.get(note.noteId)));
        }
    }

    /** Empty state that teaches the workflow instead of apologizing for it. */
    private View vaultEmptyGuide() {
        LinearLayout guide = new LinearLayout(this);
        guide.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setColor(VAULT_TINT);
        background.setCornerRadius(dp(20));
        guide.setBackground(background);
        int pad = dp(18);
        guide.setPadding(pad, pad, pad, pad);
        // The caller attaches this view to bookshelfList; attaching here too
        // would give the view two parents and crash every shelf render (the
        // 0.17.0/0.17.1 launch-loop crash).

        TextView headline = text(getString(R.string.core_vault_headline), 14, INK_COLOR);
        headline.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        guide.addView(headline);
        guide.addView(guideStep("①", getString(R.string.core_vault_step_open),
                getString(R.string.core_vault_step_open_detail), VAULT_COLOR));
        guide.addView(guideStep("②", getString(R.string.core_vault_step_convert),
                getString(R.string.core_vault_step_convert_detail), VAULT_COLOR));
        guide.addView(guideStep("③", getString(R.string.core_vault_step_result),
                getString(R.string.core_vault_step_result_detail), VAULT_COLOR));
        TextView privacy = text(getString(R.string.core_vault_privacy), 11, AMBER_TEXT);
        privacy.setPadding(0, dp(10), 0, 0);
        guide.addView(privacy);
        return guide;
    }

    /** What the vault is, how it is produced, where it lives. */
    private void showVaultGuideDialog() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24), dp(14), dp(24), dp(8));
        body.addView(dialogParagraph(getString(R.string.core_vault_what_para1), INK_COLOR));
        body.addView(dialogParagraph(getString(R.string.core_vault_what_para2), INK_COLOR));
        body.addView(dialogParagraph(getString(R.string.core_vault_what_para3), INK_COLOR));
        body.addView(dialogParagraph(getString(R.string.core_vault_what_para4), SECONDARY_TEXT));
        new AlertDialog.Builder(this)
                .setTitle(R.string.core_vault_guide_title)
                .setView(body)
                .setPositiveButton(R.string.core_got_it, null)
                .show();
    }

    private TextView dialogParagraph(String value, int color) {
        TextView paragraph = text(value, 13, color);
        paragraph.setPadding(0, dp(6), 0, dp(2));
        return paragraph;
    }

    private View createVaultRow(VaultStore.VaultNote note, Long sourceUpdatedAt) {
        LinearLayout row = cardSurface(18f, 14);
        applyPressFeedback(row, 18f);
        LinearLayout.LayoutParams rowParams = matchWrap();
        rowParams.setMargins(dp(0), dp(4), dp(0), dp(6));
        row.setLayoutParams(rowParams);
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription(getString(R.string.core_vault_open_desc,note.title));
        row.setOnClickListener(view -> showVaultReader(note));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.TOP);
        TextView badge = text("MD", 12, VAULT_COLOR);
        badge.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(roundedBackground(VAULT_TINT, Color.TRANSPARENT, 10f));
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(dp(38), dp(38));
        badgeParams.rightMargin = dp(12);
        top.addView(badge, badgeParams);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(note.title, 15, INK_COLOR);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setMaxLines(1);
        column.addView(title);
        String date = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                .format(new Date(note.digitizedAt));
        column.addView(sectionCaption(getString(R.string.core_vault_date,note.pageCount,date)));
        boolean stale = sourceUpdatedAt != null && sourceUpdatedAt > note.sourceModifiedAt;
        if (stale) {
            TextView chip = text(getString(R.string.core_vault_stale), 11, AMBER_TEXT);
            chip.setBackgroundResource(0);
            GradientDrawable chipBackground = new GradientDrawable();
            chipBackground.setColor(AMBER_TINT);
            chipBackground.setCornerRadius(dp(9));
            chip.setBackground(chipBackground);
            chip.setPadding(dp(8), dp(3), dp(8), dp(3));
            LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            chipParams.topMargin = dp(5);
            column.addView(chip, chipParams);
        }
        top.addView(column, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(top);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button open = pillButton(getString(R.string.core_vault_open_action), BUTTON_TONAL);
        open.setOnClickListener(view -> showVaultReader(note));
        actions.addView(open, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        Button more = pillButton("⋮", BUTTON_QUIET);
        more.setTextSize(16);
        more.setContentDescription(getString(R.string.core_vault_more_desc));
        more.setOnClickListener(view -> showVaultMoreMenu(note));
        LinearLayout.LayoutParams moreParams = new LinearLayout.LayoutParams(dp(40), dp(36));
        moreParams.leftMargin = dp(8);
        actions.addView(more, moreParams);
        LinearLayout.LayoutParams actionsParams = matchWrap();
        actionsParams.topMargin = dp(8);
        row.addView(actions, actionsParams);
        return row;
    }

    /** Per-vault-note overflow: export and delete live here, not on the card face. */
    private void showVaultMoreMenu(VaultStore.VaultNote note) {
        String[] actions = new String[]{getString(R.string.core_vault_export), getString(R.string.core_video_generate), getString(R.string.core_video_tasks), getString(R.string.core_delete)};
        ChoiceRows.builder(this)
                .setTitle(note.title)
                .setAdapter(ChoiceRows.adapter(this, actions), (dialog, which) -> {
                    if (which == 0) {
                        launchExportVaultFile(note);
                    } else if (which == 1) {
                        showVideoTaskDialog(note, findNoteEntry(note.noteId));
                    } else if (which == 2) {
                        showNoteVideoHub(findNoteEntry(note.noteId));
                    } else {
                        new AlertDialog.Builder(this)
                                .setTitle(R.string.core_vault_delete_title)
                                .setMessage(getString(R.string.core_vault_delete_message,note.title))
                                .setNegativeButton(getString(R.string.core_cancel), null)
                                .setPositiveButton(getString(R.string.core_delete), (ignored, whichInner) -> {
                                    vaultStore.delete(note.fileName);
                                    refreshBookshelf();
                                })
                                .show();
                    }
                })
                .show();
    }

    private NoteStore.Entry findNoteEntry(String noteId) {
        if (noteId == null || noteId.isEmpty()) return null;
        try { for (NoteStore.Entry entry : NoteStore.list(this)) if (noteId.equals(entry.id)) return entry; }
        catch (Exception ignored) { }
        return null;
    }

    private VaultStore.VaultNote findPreparedVideoSource(String noteId) {
        if (noteId == null || noteId.isEmpty()) return null;
        for (VaultStore.VaultNote note : vaultStore.list()) if (noteId.equals(note.noteId)) return note;
        return null;
    }

    private void showVideoHubForCurrentNote() {
        if(!editorVisible||currentNoteId==null){Toast.makeText(this,R.string.core_video_current_note_missing,Toast.LENGTH_SHORT).show();return;}
        if (blockForUnresolvedManualDraft()) return;
        if (!commitInlineTextEditorExcept(null)) return;
        // This entry synchronously requests a save when the canvas is dirty. A
        // previously queued debounce must not write a second revision after the
        // hub opens and make an unchanged frozen source appear to have raced.
        handler.removeCallbacks(delayedSave);
        if(saveInFlight||documentRevision!=lastSavedRevision){
            pendingVideoHubAfterSave=true;saveDocument(false);
            Toast.makeText(this,R.string.core_video_save_before_open,Toast.LENGTH_SHORT).show();return;
        }
        NoteStore.Entry entry=findNoteEntry(currentNoteId);
        if(entry==null){Toast.makeText(this,R.string.core_video_note_not_saved,Toast.LENGTH_SHORT).show();return;}
        showNoteVideoHub(entry);
    }

    private void showPaperHandoffForCurrentNote() {
        if(!editorVisible||currentNoteId==null||!restoreCompleted||canvasView==null){
            Toast.makeText(this,R.string.core_paper_current_note_not_restored,Toast.LENGTH_LONG).show();return;
        }
        if (blockForUnresolvedManualDraft()) return;
        if (!commitInlineTextEditorExcept(null)) return;
        handler.removeCallbacks(delayedSave);
        if(saveInFlight||documentRevision!=lastSavedRevision){
            pendingPaperHandoffAfterSave=true;
            saveDocument(false);
            Toast.makeText(this,R.string.core_paper_save_before_continue,Toast.LENGTH_LONG).show();return;
        }
        showPaperHandoffActions();
    }

    private void showPaperHandoffActions() {
        ChoiceRows.builder(this).setTitle(getString(R.string.core_paper_handoff))
                .setAdapter(ChoiceRows.adapter(this, new String[]{getString(R.string.core_paper_share_action),getString(R.string.core_paper_agent_action)}),(dialog,which)->{
                    if(which==0)freezeCurrentPaperPdf(true,this::sharePaperPdf);
                    else freezeCurrentPaperPdf(false,this::showNoteWorkComposer);
                }).setNegativeButton(getString(R.string.core_cancel),null).show();
    }

    static final class PaperCapture {
        final String noteId,title;
        final long documentRevision,sourceRevision;
        final int pageCount;
        PaperCapture(String noteId,String title,long documentRevision,long sourceRevision,int pageCount){
            this.noteId=noteId;this.title=title;this.documentRevision=documentRevision;
            this.sourceRevision=sourceRevision;this.pageCount=pageCount;
        }
    }

    static final class FrozenPaper {
        final File file;
        final PaperCapture capture;
        FrozenPaper(File file,PaperCapture capture){this.file=file;this.capture=capture;}
    }

    private PaperCapture capturePaperRevision() {
        if(!restoreCompleted||canvasView==null||currentNoteId==null||documentRevision!=lastSavedRevision||saveInFlight)
            throw new IllegalStateException("笔记尚未保存完成，未导出");
        NoteStore.Entry source=findNoteEntry(currentNoteId);
        if(source==null)throw new IllegalStateException("来源笔记已不存在");
        return new PaperCapture(source.id,currentNoteTitle,documentRevision,source.updatedAt,canvasView.getPageCount());
    }

    private boolean isPaperRevisionCurrent(PaperCapture capture) {
        if(capture==null||!restoreCompleted||canvasView==null||!capture.noteId.equals(currentNoteId)||
                capture.documentRevision!=documentRevision||saveInFlight)return false;
        NoteStore.Entry latest=findNoteEntry(capture.noteId);
        return latest!=null&&latest.updatedAt==capture.sourceRevision;
    }

    private void showPaperAgentUnavailableDialog() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.core_paper_agent_missing_title)
                .setMessage(R.string.core_paper_agent_missing)
                .setNegativeButton(R.string.core_later, null)
                .setPositiveButton(R.string.core_connection_settings, (dialog, which) -> showAgentConnectionDialog())
                .show();
    }

    void showNoteWorkComposer(FrozenPaper frozenPaper) {
        if(frozenPaper==null||frozenPaper.file==null||frozenPaper.capture==null)return;
        final File pdf=frozenPaper.file;
        final PaperCapture capture=frozenPaper.capture;
        if(!isPaperRevisionCurrent(capture)){pdf.delete();Toast.makeText(this,getString(R.string.core_paper_changed),Toast.LENGTH_LONG).show();return;}
        final NoteStore.Entry source=findNoteEntry(capture.noteId);
        if(source==null){pdf.delete();Toast.makeText(this,getString(R.string.core_paper_source_missing),Toast.LENGTH_LONG).show();return;}
        final long capturedSourceRevision=capture.sourceRevision;
        final long capturedDocumentRevision=capture.documentRevision;
        String[] presets={getString(R.string.core_preset_continue),getString(R.string.core_preset_lecture),getString(R.string.core_preset_gaps),getString(R.string.core_preset_video),getString(R.string.core_preset_annotation),getString(R.string.core_preset_derivation),getString(R.string.core_preset_cards)};
        String[] ids={"continue","shareable_handout","find_gaps_and_practice","explain_video","short_annotation","full_derivation","revision_cards"};
        String[] styles={getString(R.string.core_style_lecture),getString(R.string.core_style_whiteboard),getString(R.string.core_style_analogy),getString(R.string.core_style_derivation),getString(R.string.core_style_review)};
        String[] stylePrompts={
                getString(R.string.core_style_prompt_lecture),getString(R.string.core_style_prompt_whiteboard),
                getString(R.string.core_style_prompt_analogy),getString(R.string.core_style_prompt_derivation),
                getString(R.string.core_style_prompt_review)};
        List<AgentConnectionStore.Config> supported=new ArrayList<>();
        for(AgentConnectionStore.Config profile:agentConnectionStore.list())if(profile.verified()&&
                profile.transport==AgentConnectionStore.Transport.BRIDGE&&
                profile.kind!=AgentConnectionStore.Kind.BUILTIN_VIDEO&&
                profile.featureMap!=null&&
                Boolean.TRUE.equals(profile.featureMap.get("task_bundle"))&&
                Boolean.TRUE.equals(profile.featureMap.get("note_context_bundle"))&&
                Boolean.TRUE.equals(profile.featureMap.get("run_submission")))supported.add(profile);
        if(supported.isEmpty()){
            pdf.delete();
            showPaperAgentUnavailableDialog();
            return;
        }
        LinearLayout body=verticalPanel();
        String[] connectionLabels=new String[supported.size()];for(int i=0;i<supported.size();i++)connectionLabels[i]=AgentTaskDestinationLabel.forProfile(this,supported.get(i));
        LinearLayout choices=cardSurface(14,12);
        HandoffChoiceSpinner connection=new HandoffChoiceSpinner(this);connection.setChoiceTitle(getString(R.string.core_agent_recipient));connection.setAdapter(ChoiceRows.spinnerAdapter(connection,connectionLabels));
        choices.addView(labeledField(getString(R.string.core_agent_recipient),connection));
        HandoffChoiceSpinner preset=new HandoffChoiceSpinner(this);preset.setChoiceTitle(getString(R.string.core_task_preset));
        preset.setAdapter(ChoiceRows.spinnerAdapter(preset,presets));
        choices.addView(labeledField(getString(R.string.core_task_preset),preset));
        AgentTaskDialogs.DeliverySelector deliverySelector=new AgentTaskDialogs.DeliverySelector(this,
                java.util.Collections.emptyList(),
                AgentDelivery.contractSupported(supported.get(0)));
        choices.addView(deliverySelector.view());
        EditText instruction=new EditText(this);instruction.setMinLines(3);
        instruction.setGravity(Gravity.TOP);instruction.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        instruction.setText(R.string.core_default_task_prompt);
        HandoffChoiceSpinner style=new HandoffChoiceSpinner(this);style.setChoiceTitle(getString(R.string.core_video_style_optional));
        style.setAdapter(ChoiceRows.spinnerAdapter(style,styles));
        View styleField=labeledField(getString(R.string.core_video_style_optional),style);choices.addView(styleField);
        EditText stylePrompt=new EditText(this);stylePrompt.setMinLines(3);
        stylePrompt.setGravity(Gravity.TOP);stylePrompt.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        stylePrompt.setText(stylePrompts[0]);View stylePromptField=labeledField(getString(R.string.core_style_prompt_editable),stylePrompt);choices.addView(stylePromptField);
        styleField.setVisibility(View.GONE);stylePromptField.setVisibility(View.GONE);
        style.setVisibility(View.GONE);stylePrompt.setVisibility(View.GONE);
        LinearLayout.LayoutParams sectionSpacing = matchWrap();
        sectionSpacing.bottomMargin = dp(10);
        body.addView(choices, sectionSpacing);
        LinearLayout requestCard = cardSurface(14, 12);
        requestCard.addView(labeledField(getString(R.string.core_specific_request), instruction));
        LinearLayout.LayoutParams requestSpacing = matchWrap();
        requestSpacing.bottomMargin = dp(10);
        body.addView(requestCard, requestSpacing);
        PresetDraftField instructionDraft=new PresetDraftField(instruction);
        final int[] selectedPresetPosition={0};
        final int[] selectedRecipientPosition={0};
        PresetDraftField stylePromptDraft=new PresetDraftField(stylePrompt);
        style.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            @Override public void onItemSelected(AdapterView<?> parent,View view,int position,long id){
                stylePromptDraft.setDefault(stylePrompts[position]);
            }
            @Override public void onNothingSelected(AdapterView<?> parent){}
        });
        preset.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            @Override public void onItemSelected(AdapterView<?> parent,View view,int position,long id){
                selectedPresetPosition[0]=position;
                int visibility=position==3?View.VISIBLE:View.GONE;
                deliverySelector.setPresetDefaultIfUntouched(position==3?java.util.Collections.singletonList("video"):
                        java.util.Collections.emptyList());
                styleField.setVisibility(visibility);stylePromptField.setVisibility(visibility);
                style.setVisibility(visibility);stylePrompt.setVisibility(visibility);
                String defaultInstruction;
                if(selectedRecipientPosition[0]>=0&&selectedRecipientPosition[0]<supported.size()
                        &&supported.get(selectedRecipientPosition[0]).kind==AgentConnectionStore.Kind.DSH)
                    defaultInstruction=getString(R.string.core_instruction_dsh_experiment);
                else if(position==0)defaultInstruction=getString(R.string.core_instruction_continue);
                else if(position==1)defaultInstruction=getString(R.string.core_instruction_lecture);
                else if(position==2)defaultInstruction=getString(R.string.core_instruction_gaps);
                else if(position==3)defaultInstruction=getString(R.string.core_instruction_video);
                else if(position==4)defaultInstruction=getString(R.string.core_instruction_annotation);
                else if(position==5)defaultInstruction=getString(R.string.core_instruction_derivation);
                else defaultInstruction=getString(R.string.core_instruction_cards);
                instructionDraft.setDefault(defaultInstruction);
            }
            @Override public void onNothingSelected(AdapterView<?> parent){}
        });
        connection.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            @Override public void onItemSelected(AdapterView<?> parent,View view,int position,long id){
                if(position>=0&&position<supported.size()){
                    selectedRecipientPosition[0]=position;
                    deliverySelector.setServerContract(AgentDelivery.contractSupported(supported.get(position)));
                    String defaultInstruction;
                    if(supported.get(position).kind==AgentConnectionStore.Kind.DSH)
                        defaultInstruction=getString(R.string.core_instruction_dsh_experiment);
                    else if(selectedPresetPosition[0]==0)defaultInstruction=getString(R.string.core_instruction_continue);
                    else if(selectedPresetPosition[0]==1)defaultInstruction=getString(R.string.core_instruction_lecture);
                    else if(selectedPresetPosition[0]==2)defaultInstruction=getString(R.string.core_instruction_gaps);
                    else if(selectedPresetPosition[0]==3)defaultInstruction=getString(R.string.core_instruction_video);
                    else if(selectedPresetPosition[0]==4)defaultInstruction=getString(R.string.core_instruction_annotation);
                    else if(selectedPresetPosition[0]==5)defaultInstruction=getString(R.string.core_instruction_derivation);
                    else defaultInstruction=getString(R.string.core_instruction_cards);
                    instructionDraft.setDefault(defaultInstruction);
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent){}
        });
        final String content;
        try{content=currentReadablePaperContext(capture.pageCount);}
        catch(Exception error){pdf.delete();Toast.makeText(this,getString(R.string.core_paper_read_error,safeError(error)),Toast.LENGTH_LONG).show();return;}
        LinearLayout summary=cardSurface(14,14);
        TextView summaryTitle=text(capture.title,16,INK_COLOR);summaryTitle.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        summaryTitle.setSingleLine(true);
        summaryTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        summary.addView(summaryTitle,matchWrap());
        TextView summaryMeta=text(getString(R.string.flow_handoff_paper_meta,capture.pageCount,formatBytes(pdf.length())),12,SECONDARY_TEXT);
        summary.addView(summaryMeta,matchWrap());
        Button previewToggle=pillButton(getString(R.string.flow_preview_paper),BUTTON_QUIET);
        summary.addView(previewToggle,matchWrap());
        TextView readable=text(content,13,INK_COLOR);readable.setTextIsSelectable(true);
        ScrollView contentScroll=new ScrollView(this);contentScroll.addView(readable);
        contentScroll.setVisibility(View.GONE);
        summary.addView(contentScroll,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(180)));
        previewToggle.setOnClickListener(v->{boolean open=contentScroll.getVisibility()!=View.VISIBLE;
            contentScroll.setVisibility(open?View.VISIBLE:View.GONE);
            previewToggle.setText(getString(open?R.string.flow_hide_paper_preview:R.string.flow_preview_paper));});
        LinearLayout.LayoutParams summarySpacing = matchWrap();
        summarySpacing.bottomMargin = dp(10);
        body.addView(summary, 0, summarySpacing);
        ScrollView formScroll=new ScrollView(this);formScroll.addView(body);
        AlertDialog dialog=ChoiceRows.builder(this).setTitle(R.string.core_paper_composer_title)
                .setView(formScroll).setNegativeButton(getString(R.string.flow_return_to_note),(d,w)->pdf.delete())
                .setPositiveButton(R.string.core_confirm_send,(d,w)->{
                    int selected=preset.getSelectedItemPosition();String instructionText=instruction.getText().toString().trim();
                    if(instructionText.isEmpty()){pdf.delete();Toast.makeText(this,getString(R.string.core_task_empty),Toast.LENGTH_LONG).show();return;}
                    NoteStore.Entry latest=findNoteEntry(currentNoteId);
                    if(!isPaperRevisionCurrent(capture)||documentRevision!=capturedDocumentRevision||saveInFlight||latest==null||
                            latest.updatedAt!=capturedSourceRevision){pdf.delete();Toast.makeText(this,getString(R.string.core_paper_confirm_changed),Toast.LENGTH_LONG).show();return;}
                    String styleValue=selected==3?stylePrompt.getText().toString().trim():"";
                    int recipientPosition=connection.getSelectedItemPosition();
                    if(recipientPosition<0||recipientPosition>=supported.size()){
                        pdf.delete();Toast.makeText(this,getString(R.string.flow_connection_state_changed),Toast.LENGTH_LONG).show();return;
                    }
                    AgentConnectionStore.Config target=supported.get(recipientPosition);
                    String taskInput=getString(target.kind==AgentConnectionStore.Kind.DSH
                            ?R.string.core_dsh_task_intro:R.string.core_task_bundle_intro,presets[selected])+"\n\n"+
                            instructionText+(styleValue.isEmpty()?"":"\n"+getString(R.string.core_video_style_prefix,styleValue));
                    final List<String> expectedOutputs=AgentDelivery.normalize(deliverySelector.selected());
                    final String expectedOutputLabels=deliverySelector.selectedLabelList();
                    final String baseTaskInput=taskInput;
                    final String taskTitle=getString(target.kind==AgentConnectionStore.Kind.DSH
                            ?R.string.core_dsh_paper_task_title:R.string.core_paper_task_title,capture.title);
                    final String noteContext=content;
                    final String presetId=ids[selected];
                    final android.content.Context appContext=getApplicationContext();
                    final AgentTaskClient.Factory taskClientFactory=videoTaskClientFactory;
                    final Handler feedbackHandler=new Handler(Looper.getMainLooper());
                    if(!AgentTaskSubmissionExecutor.prepare(()->{
                        try {
                            AgentConnectionStore connectionStore=new AgentConnectionStore(appContext);
                            AgentConnectionStore.Config current=connectionStore.get(target.id);
                            if(!target.sameIdentityRevision(current)||!current.verified())
                                throw new IllegalStateException(appContext.getString(R.string.flow_identity_changed_new));
                            boolean deliveryContract=AgentDelivery.contractSupported(current);
                            String taskInputForWire=baseTaskInput;
                            String bundleInstruction=instructionText;
                            if(!expectedOutputs.isEmpty()&&!deliveryContract){
                                String instructionForFiles=appContext.getString(
                                        R.string.flow_delivery_legacy_instruction,expectedOutputLabels);
                                taskInputForWire+="\n\n"+instructionForFiles;
                                bundleInstruction+="\n\n"+instructionForFiles;
                            }
                            byte[] paper=readBounded(pdf,NoteWorkBundleIO.MAX_EXPANDED_BYTES);
                            NoteWorkBundleIO.Frozen frozen=NoteWorkBundleIO.freeze(source.id,capturedSourceRevision,
                                    capture.title,bundleInstruction,presetId,styleValue,noteContext,paper);
                            AgentTaskStore taskStore=new AgentTaskStore(appContext);
                            AgentConnectionStore.Config beforeCreate=connectionStore.get(target.id);
                            if(!target.sameIdentityRevision(beforeCreate)||!beforeCreate.verified()||
                                    AgentDelivery.contractSupported(beforeCreate)!=deliveryContract)
                                throw new IllegalStateException(appContext.getString(R.string.flow_connection_state_changed));
                            AgentTaskStore.Task task=taskStore.create(beforeCreate,taskTitle,taskInputForWire,capture.noteId,
                                    frozen.noteRevision,frozen.zip.clone(),"note_context_bundle",expectedOutputs);
                            AgentTaskDialogs.TaskConnectionSource taskConnections=new AgentTaskDialogs.TaskConnectionSource(){
                                @Override public List<AgentConnectionStore.Config> list(){return connectionStore.list();}
                                @Override public AgentConnectionStore.Config get(String id){return connectionStore.get(id);}
                            };
                            AgentTaskSubmissionExecutor.submit(task,taskStore,taskConnections,
                                    taskClientFactory,appContext);
                            feedbackHandler.post(()->{
                                if(!isFinishing()&&!isDestroyed()&&editorVisible&&
                                        task.noteId.equals(currentNoteId))
                                    showTaskProgressEntry(task.noteId,task.clientTaskId);
                                Toast.makeText(appContext,
                                        appContext.getString(R.string.flow_task_submitting),Toast.LENGTH_LONG).show();
                            });
                        }catch(Exception error){
                            String reason=error.getMessage()==null?"Unknown error":error.getMessage().replaceAll("[\\r\\n]"," ");
                            feedbackHandler.post(()->Toast.makeText(appContext,
                                    appContext.getString(R.string.core_paper_package_error,reason),Toast.LENGTH_LONG).show());
                        }
                        finally{pdf.delete();}
                    })){
                        pdf.delete();Toast.makeText(this,getString(R.string.flow_task_queue_busy),Toast.LENGTH_LONG).show();
                    }
                }).create();
        dialog.setOnCancelListener(d->pdf.delete());
        dialog.show();
    }

    private String currentReadablePaperContext(int pageCount) throws Exception {
        JSONObject document=canvasView.toJsonDocument(currentNoteId,currentNoteTitle);
        StringBuilder out=new StringBuilder("# ").append(currentNoteTitle).append("\n\n")
                .append("页面数：").append(pageCount).append("\n\n## 笔记中的可读文字\n");
        JSONArray flows=document.optJSONArray("textFlows");
        if(flows!=null)for(int i=0;i<flows.length();i++){
            JSONObject flow=flows.optJSONObject(i);if(flow==null)continue;
            String source=flow.optString("source","").trim();if(!source.isEmpty())out.append(source).append("\n\n");
        }
        // Schema 8 serializes authored text in textFlows and intentionally emits an
        // empty textBoxes array; legacy boxes are migrated into flows on restore.
        // Include any legacy standalone boxes only when there are no flows, avoiding duplicates.
        JSONArray boxes=document.optJSONArray("textBoxes");
        if((flows==null||flows.length()==0)&&boxes!=null)for(int i=0;i<boxes.length();i++){
            JSONObject box=boxes.optJSONObject(i);if(box==null)continue;
            String source=box.optString("source",box.optString("text","")).trim();
            if(!source.isEmpty())out.append(source).append("\n\n");
        }
        out.append("## 本笔记 AI 交流上下文\n");
        if(aiConversationLoading)throw new IllegalStateException("AI 交流仍在读取；请稍后重试，未发送");
        if(!paperAiContextReadFailure.isEmpty()){
            out.append("未包含：本笔记 AI 交流记录无法读取（").append(paperAiContextReadFailure)
                    .append("）。确认页会明确标出；你可以取消发送。\n");
            return out.toString();
        }
        boolean hadConversation=false;
        for(AiConversationStore.VisibleEntry item:aiVisibleTimeline){
            String value=item.text==null?"":item.text.trim();
            if(value.isEmpty())continue;
            hadConversation=true;
            out.append(item.role==null?"对话":item.role).append("：").append(value).append("\n\n");
        }
        if(!hadConversation)out.append("未发现本笔记可读取的 AI 交流记录；其它笔记的对话不会附加。\n");
        else if(aiConversationSnapshot!=null&&
                (!aiConversationSnapshot.binding.semanticDigest.equals(canvasView.aiConversationFingerprint())||
                        !aiConversationSnapshot.binding.pdfDigest.equals(aiPdfDigest)))
            out.append("\n[这段交流来自本笔记较早的纸面版本；仍按本笔记范围提供作学习上下文。]\n");
        return out.toString();
    }

    private static byte[] readBounded(File file,int maxBytes) throws Exception {
        if(file==null||!file.isFile()||file.length()<1||file.length()>maxBytes)
            throw new java.io.IOException("纸面 PDF 超过 32 MiB 或无效");
        try(InputStream input=new FileInputStream(file);java.io.ByteArrayOutputStream output=new java.io.ByteArrayOutputStream()){
            byte[] buffer=new byte[32*1024];int count;while((count=input.read(buffer))!=-1){
                if(output.size()+count>maxBytes)throw new java.io.IOException("纸面 PDF 超过 32 MiB");
                output.write(buffer,0,count);
            }return output.toByteArray();
        }
    }

    private void sharePaperPdf(FrozenPaper frozenPaper) {
        if(frozenPaper==null||frozenPaper.file==null)return;
        File pdf=frozenPaper.file;
        if(!isPaperRevisionCurrent(frozenPaper.capture)){pdf.delete();Toast.makeText(this,getString(R.string.core_pdf_stale_share),Toast.LENGTH_LONG).show();return;}
        try {
            File directory=new File(getCacheDir(),"paper-share");
            if(!directory.isDirectory()&&!directory.mkdirs())throw new java.io.IOException(getString(R.string.core_pdf_share_cache_error));
            File retained=new File(directory,UUID.randomUUID()+".pdf");
            try(InputStream input=new FileInputStream(pdf);OutputStream output=new FileOutputStream(retained)){
                byte[] buffer=new byte[32*1024];int count;while((count=input.read(buffer))!=-1)output.write(buffer,0,count);
            }
            android.net.Uri uri=androidx.core.content.FileProvider.getUriForFile(this,
                    getPackageName()+".paper-files",retained);
            Intent send=new Intent(Intent.ACTION_SEND).setType("application/pdf")
                    .putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newUri(getContentResolver(),frozenPaper.capture.title+".pdf",uri));
            startActivity(Intent.createChooser(send,getString(R.string.core_paper_share_action)));
        } catch(Exception error){Toast.makeText(this,getString(R.string.core_pdf_share_failed,safeError(error)),Toast.LENGTH_LONG).show();}
        finally {if(pdf!=null)pdf.delete();}
    }

    private void freezeCurrentPaperPdf(boolean retainForShare,Consumer<FrozenPaper> onSuccess) {
        final PaperCapture capture;
        final NoteCanvasView.PdfExportSnapshot snapshot;
        try {
            capture=capturePaperRevision();
            snapshot=canvasView.createPdfExportSnapshot();
            PdfNoteIO.chooseRasterLongEdge(snapshot.getPageCount(),snapshot.getPageWidth(),snapshot.getPageHeight());
        } catch(Exception error){Toast.makeText(this,getString(R.string.core_pdf_prepare_error,safeError(error)),Toast.LENGTH_LONG).show();return;}
        File directory=new File(getCacheDir(),retainForShare?"paper-share":"paper-work");
        if(!directory.isDirectory()&&!directory.mkdirs()){snapshot.close();Toast.makeText(this,getString(R.string.core_pdf_cache_error),Toast.LENGTH_LONG).show();return;}
        FrameLayout host=new FrameLayout(this);host.setVisibility(View.VISIBLE);host.setAlpha(0.01f);
        appFrame.addView(host,new FrameLayout.LayoutParams(1,1));
        ProgressDialog progress=new ProgressDialog(this);progress.setTitle(getString(R.string.core_pdf_freeze_title));progress.setMessage(getString(R.string.core_pdf_rendering));progress.setCancelable(false);
        AtomicBoolean cancelled=new AtomicBoolean(false),finished=new AtomicBoolean(false),started=new AtomicBoolean(false);
        Future<?>[] future={null};
        Runnable cleanup=()->{if(!finished.compareAndSet(false,true))return;snapshot.close();if(host.getParent()==appFrame)appFrame.removeView(host);if(progress.isShowing())progress.dismiss();};
        progress.setButton(ProgressDialog.BUTTON_NEGATIVE,getString(R.string.core_cancel),(dialog,which)->{cancelled.set(true);snapshot.close();Future<?> running=future[0];if(running!=null&&running.cancel(true)&&!started.get()){cleanup.run();}});
        progress.show();
        File[] produced={null};
        try { future[0]=storageExecutor.submit(()->{
            started.set(true);
            Exception failure=null;
            try {
                File output=File.createTempFile("paper-",".pdf",directory);produced[0]=output;
                try(OutputStream stream=new FileOutputStream(output)){
                    PdfNoteIO.exportFlattenedPdf(snapshot,host,stream,new Handler(Looper.getMainLooper()),
                            (page,total)->runOnUiThread(()->{if(progress.isShowing())progress.setMessage(getString(R.string.core_pdf_rendering_page,page,total));}),cancelled::get);
                }
                if(cancelled.get()||Thread.currentThread().isInterrupted())throw new PdfNoteIO.ExportCancelledException();
                if(output.length()<8||output.length()>PdfNoteIO.MAX_PDF_BYTES)throw new java.io.IOException(getString(R.string.core_pdf_invalid_error));
            } catch(Exception error){failure=error;}
            catch(OutOfMemoryError error){failure=new java.io.IOException(getString(R.string.core_pdf_oom_error),error);}
            final Exception result=failure;runOnUiThread(()->{
                cleanup.run();
                if(result!=null){if(produced[0]!=null)produced[0].delete();if(!cancelled.get())Toast.makeText(this,getString(R.string.core_pdf_incomplete_error,safeError(result)),Toast.LENGTH_LONG).show();return;}
                if(!isPaperRevisionCurrent(capture)){if(produced[0]!=null)produced[0].delete();Toast.makeText(this,getString(R.string.core_pdf_changed_while_freezing),Toast.LENGTH_LONG).show();return;}
                onSuccess.accept(new FrozenPaper(produced[0],capture));
            });
        }); } catch(java.util.concurrent.RejectedExecutionException rejected) {
            cleanup.run();Toast.makeText(this,getString(R.string.core_pdf_task_start_failed),Toast.LENGTH_LONG).show();
        }
    }

    private boolean openTaskSourceNote(String noteId) {
        NoteStore.Entry entry=findNoteEntry(noteId);
        if(entry==null)return false;
        openNote(entry);return true;
    }

    private void showNoteVideoHub(NoteStore.Entry source) {
        if (source == null) { Toast.makeText(this, getString(R.string.core_video_hub_no_source), Toast.LENGTH_SHORT).show(); return; }
        String[] actions = android.os.Build.VERSION.SDK_INT>=27
                ?new String[]{getString(R.string.core_video_hub_generate),getString(R.string.core_video_hub_history),getString(R.string.core_video_hub_attached),getString(R.string.core_video_hub_pending)}
                :new String[]{getString(R.string.core_video_hub_generate),getString(R.string.core_video_hub_history),getString(R.string.core_video_hub_attached)};
        ChoiceRows.builder(this).setTitle(source.title).setAdapter(ChoiceRows.adapter(this, actions), (dialog, which) -> {
            if (which == 0) startVideoForOriginalNote(source);
            else if (which == 1) newVideoTaskDialogs().showForNote(source.id);
            else if(which==2)showVideoAttachments(source);
            else if(android.os.Build.VERSION.SDK_INT>=27)showPendingVideoArtifacts(source.id);
        }).setNegativeButton(getString(R.string.core_close), null).show();
    }

    private AgentTaskDialogs newVideoTaskDialogs() {
        AgentTaskDialogs dialogs=new AgentTaskDialogs(this, agentConnectionStore, aiExecutor,
                this::launchCreateAgentArtifactDocument, agentResultTaskStore(),
                VideoTaskDialogs::new, this::openTaskSourceNote, videoTaskClientFactory);
        dialogs.setResultAppender(this::beginAgentResultAppend);
        dialogs.setArtifactImagePlacementLauncher(this::beginAgentImagePlacement);
        dialogs.setArtifactSourceImagePlacementLauncher(this::beginAgentImagePlacementOnSource);
        dialogs.setTaskDetailDismissListener(()->{
            if(editorVisible&&currentNoteId!=null&&noteTaskAction!=null)
                restoreTaskProgressEntry(noteTaskAction,currentNoteId);
        });
        return dialogs;
    }

    private void beginAgentImagePlacement(AgentTaskStore.Task task,AgentTaskStore.Artifact artifact){
        beginAgentImagePlacement(task,artifact,false);
    }

    private void beginAgentImagePlacementOnSource(AgentTaskStore.Task task,AgentTaskStore.Artifact artifact){
        beginAgentImagePlacement(task,artifact,true);
    }

    private void beginAgentImagePlacement(AgentTaskStore.Task task,AgentTaskStore.Artifact artifact,
                                         boolean sourceNoteOnly){
        if(agentImageLookupInFlight){
            agentImageLookupDebug="rejected_duplicate_lookup";
            Toast.makeText(this,getString(R.string.agent_image_busy),Toast.LENGTH_SHORT).show();return;
        }
        AgentTaskStore.Task latest=agentResultTaskStore().get(task==null?"":task.clientTaskId);
        AgentConnectionStore.Config connection=task==null?null:agentImageConnection(task.connectionId);
        if(!sameAgentImageTask(task,latest,artifact)||connection==null||!latest.matches(connection)
                ||latest.status!=AgentTaskStore.Status.COMPLETED
                ||!("image/png".equals(artifact.mediaType)||"image/jpeg".equals(artifact.mediaType))){
            agentImageLookupDebug="rejected_task_or_connection_gate;taskPresent="+(latest!=null)
                    +";connectionPresent="+(connection!=null)+";taskMatches="+(latest!=null&&sameAgentImageTask(task,latest,artifact))
                    +";connectionMatches="+(latest!=null&&connection!=null&&latest.matches(connection))
                    +";status="+(latest==null||latest.status==null?"none":latest.status.name())
                    +";media="+(artifact==null?"none":artifact.mediaType);
            Toast.makeText(this,getString(R.string.agent_image_unavailable),Toast.LENGTH_LONG).show();return;
        }
        String instance=latest.instanceId==null||latest.instanceId.isEmpty()?null:latest.instanceId;
        String appId=AgentImageReceipt.calculateApplicationId(latest.clientTaskId,latest.connectionId,instance,
                latest.kind.name().toLowerCase(java.util.Locale.ROOT),latest.transport.name().toLowerCase(java.util.Locale.ROOT),
                artifact.id,artifact.name,artifact.mediaType,artifact.sizeBytes,artifact.sha256.toLowerCase(java.util.Locale.ROOT));
        final int lookup=++agentImageLookupGeneration;
        final long capturedSession=editorSessionGeneration;
        final String capturedNoteId=currentNoteId;
        final boolean capturedEditorVisible=editorVisible;
        agentImageLookupInFlight=true;
        agentImageLookupDebug="queued;session="+capturedSession+";notePresent="+(capturedNoteId!=null)
                +";editorVisible="+capturedEditorVisible+";restoreCompleted="+restoreCompleted
                +";saveInFlight="+saveInFlight;
        storageExecutor.execute(()->{
            agentImageLookupDebug="worker_started";
            ImageReceiptLocation found=null;Exception failure=null;
            try{found=findAgentImageLocation(appId);}catch(Exception error){failure=error;}
            final ImageReceiptLocation existing=found;final Exception problem=failure;
            agentImageLookupDebug=problem==null?"worker_completed_no_match":"worker_failed:"+safeAgentImageLookupFailure(problem);
            runOnUiThread(()->{
                if(lookup!=agentImageLookupGeneration){agentImageLookupDebug="callback_generation_stale";return;}
                agentImageLookupInFlight=false;
                if(isFinishing()||isDestroyed()) {agentImageLookupDebug="callback_activity_destroyed";return;}
                if(capturedSession!=editorSessionGeneration||capturedEditorVisible!=editorVisible
                        ||!java.util.Objects.equals(capturedNoteId,currentNoteId)){
                    agentImageLookupDebug="callback_context_changed;sessionSame="+(capturedSession==editorSessionGeneration)
                            +";noteSame="+java.util.Objects.equals(capturedNoteId,currentNoteId)
                            +";editorVisible="+editorVisible+";restoreCompleted="+restoreCompleted
                            +";saveInFlight="+saveInFlight;return;
                }
                if(problem!=null){agentImageLookupDebug="callback_scan_failed:"+safeAgentImageLookupFailure(problem);
                    Toast.makeText(this,getString(R.string.agent_image_unavailable),Toast.LENGTH_LONG).show();return;}
                if(existing!=null){NoteStore.Entry entry=findNoteEntry(existing.noteId);
                    if(entry!=null&&existing.noteId.equals(currentNoteId)&&canvasView!=null)canvasView.goToPage(existing.page);
                    else if(entry!=null)openAgentImageLocation(entry,existing);
                    agentImageLookupDebug="callback_duplicate_found";
                    Toast.makeText(this,getString(R.string.agent_image_already_placed),Toast.LENGTH_LONG).show();return;}
                if(sourceNoteOnly){
                    NoteStore.Entry source=latest.noteId==null||latest.noteId.isEmpty()?null:findNoteEntry(latest.noteId);
                    if(source==null){Toast.makeText(this,getString(R.string.agent_image_target_missing),Toast.LENGTH_LONG).show();return;}
                    agentImageLookupDebug="callback_ready_for_source_preview;restoreCompleted="+restoreCompleted+";saveInFlight="+saveInFlight;
                    selectAgentImageTarget(latest,artifact,source.id,false,source.title);
                    return;
                }
                agentImageLookupDebug="callback_ready_for_chooser;restoreCompleted="+restoreCompleted+";saveInFlight="+saveInFlight;
                try{showAgentImageTargetChoices(latest,artifact);}
                catch(RuntimeException chooserFailure){agentImageLookupDebug="chooser_failed:"+chooserFailure.getClass().getSimpleName();
                    Toast.makeText(this,getString(R.string.agent_image_unavailable),Toast.LENGTH_LONG).show();}
            });
        });
    }

    private static String safeAgentImageLookupFailure(Exception failure){
        StringBuilder summary=new StringBuilder(failure.getClass().getSimpleName());
        java.util.Set<Throwable> seen=java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<Throwable,Boolean>());
        ArrayList<String> codes=new ArrayList<>();
        Throwable cause=failure;
        while(cause!=null&&seen.add(cause)&&codes.size()<8){
            String message=cause.getMessage();
            if(message!=null&&message.matches("[A-Z0-9_]{1,80}"))
                codes.add(cause.getClass().getSimpleName()+":"+message);
            cause=cause.getCause();
        }
        if(!codes.isEmpty())summary.append(";codes=").append(android.text.TextUtils.join(">",codes));
        int frames=0;
        for(StackTraceElement frame:failure.getStackTrace()){
            if(!frame.getClassName().startsWith("com.padnote.android."))continue;
            if(frames++==0)summary.append(";appFrames=");else summary.append(",");
            summary.append(frame.getClassName()).append(".")
                    .append(frame.getMethodName()).append("#").append(frame.getLineNumber());
            if(frames>=3)break;
        }
        return summary.toString();
    }

    private void openAgentImageLocation(NoteStore.Entry entry,ImageReceiptLocation location){
        openNote(entry);final long started=android.os.SystemClock.elapsedRealtime();Runnable[] poll={null};
        poll[0]=()->{
            if(isFinishing()||isDestroyed()||!location.noteId.equals(currentNoteId))return;
            if(editorVisible&&restoreCompleted&&canvasView!=null){canvasView.goToPage(location.page);return;}
            if(android.os.SystemClock.elapsedRealtime()-started>=30000L){
                Toast.makeText(this,getString(R.string.agent_image_target_missing),Toast.LENGTH_LONG).show();return;}
            handler.postDelayed(poll[0],100L);
        };
        handler.post(poll[0]);
    }

    private static final class ImageReceiptLocation{final String noteId;final int page;
        ImageReceiptLocation(String id,int page){noteId=id;this.page=page;}}

    private ImageReceiptLocation findAgentImageLocation(String applicationId)throws Exception{
        ImageReceiptLocation match=null;
        for(NoteStore.Entry entry:NoteStore.list(this)){
            JSONObject document=NoteStore.load(this,entry.id);JSONArray images=document.optJSONArray("images");
            if(images==null)continue;
            for(int i=0;i<images.length();i++){JSONObject image=images.getJSONObject(i);
                JSONObject receipt=image.optJSONObject("agentImage");
                if(receipt!=null&&applicationId.equals(receipt.optString("applicationId"))){
                    if(match!=null)throw new java.io.IOException("AGENT_IMAGE_APPLICATION_AMBIGUOUS");
                    match=new ImageReceiptLocation(entry.id,image.getInt("page"));
                }
            }
        }
        return match;
    }

    private void showAgentImageTargetChoices(AgentTaskStore.Task task,AgentTaskStore.Artifact artifact){
        ArrayList<String> labels=new ArrayList<>();ArrayList<Runnable> choices=new ArrayList<>();
        NoteStore.Entry source=task.noteId==null||task.noteId.isEmpty()?null:findNoteEntry(task.noteId);
        if(isSelectionImageTask(task)) {
            if(source==null){Toast.makeText(this,getString(R.string.agent_image_target_missing),Toast.LENGTH_LONG).show();return;}
            labels.add(getString(R.string.agent_image_source_note,source.title));
            choices.add(()->selectAgentImageTarget(task,artifact,source.id,false,source.title));
        } else if(editorVisible&&currentNoteId!=null){String displayedNoteId=currentNoteId,displayedTitle=currentNoteTitle;
            labels.add(getString(R.string.agent_image_current_note,displayedTitle));
            choices.add(()->selectAgentImageTarget(task,artifact,displayedNoteId,false,displayedTitle));}
        if(!isSelectionImageTask(task)&&source!=null&&(currentNoteId==null||!source.id.equals(currentNoteId))){
            labels.add(getString(R.string.agent_image_source_note,source.title));
            choices.add(()->selectAgentImageTarget(task,artifact,source.id,false,source.title));}
        if(!isSelectionImageTask(task)){
            labels.add(getString(R.string.agent_image_choose_saved));choices.add(()->showAgentImageSavedTarget(task,artifact));
            labels.add(getString(R.string.agent_image_new_note));choices.add(()->selectAgentImageTarget(task,artifact,
                    "note-"+java.util.UUID.randomUUID().toString().replace("-",""),true,
                    getString(R.string.agent_image_new_note_title,artifact.name)));
        }
        AlertDialog dialog=ChoiceRows.builder(this)
                .setCustomTitle(pendingVideoActionHeader(getString(R.string.agent_image_choose_target),
                        getString(R.string.agent_image_choose_target_message)))
                .setAdapter(ChoiceRows.adapter(this,labels.toArray(new String[0])),(d,w)->choices.get(w).run())
                .setNegativeButton(getString(R.string.core_cancel),null).create();
        agentImageTargetChooserShowing=true;
        dialog.setOnDismissListener(d->agentImageTargetChooserShowing=false);
        dialog.show();
        agentImageLookupDebug="chooser_shown;restoreCompleted="+restoreCompleted+";saveInFlight="+saveInFlight;
    }

    private static boolean isSelectionImageTask(AgentTaskStore.Task task){
        if(task==null)return false;
        try{return "selection_image_bundle".equals(new JSONObject(task.submissionJson)
                .optString("required_capability",""));}
        catch(Exception malformed){return false;}
    }

    private void showAgentImageSavedTarget(AgentTaskStore.Task task,AgentTaskStore.Artifact artifact){
        try{
            List<NoteStore.Entry> entries=NoteStore.list(this);String[] labels=new String[entries.size()];
            for(int i=0;i<entries.size();i++)labels[i]=entries.get(i).title;
            ChoiceRows.builder(this).setTitle(getString(R.string.agent_image_choose_saved))
                    .setAdapter(ChoiceRows.adapter(this,labels),(d,w)->selectAgentImageTarget(task,artifact,
                            entries.get(w).id,false,entries.get(w).title))
                    .setNegativeButton(getString(R.string.core_cancel),null).show();
        }catch(Exception error){Toast.makeText(this,getString(R.string.agent_image_unavailable),Toast.LENGTH_LONG).show();}
    }

    private void selectAgentImageTarget(AgentTaskStore.Task task,AgentTaskStore.Artifact artifact,
            String targetId,boolean newTarget,String title){
        int selectionGeneration=++agentImageTargetSelectionGeneration;
        if(!newTarget&&!targetId.equals(currentNoteId)){
            NoteStore.Entry entry=findNoteEntry(targetId);if(entry==null){Toast.makeText(this,getString(R.string.agent_image_target_missing),Toast.LENGTH_LONG).show();return;}
            openNote(entry);final long started=android.os.SystemClock.elapsedRealtime();
            final long expectedSession=editorSessionGeneration;
            Runnable[] wait={null};wait[0]=()->{
                if(selectionGeneration!=agentImageTargetSelectionGeneration||expectedSession!=editorSessionGeneration
                        ||!editorVisible)return;
                if(!targetId.equals(currentNoteId)){if(android.os.SystemClock.elapsedRealtime()-started>30000){Toast.makeText(this,getString(R.string.agent_image_target_missing),Toast.LENGTH_LONG).show();return;}handler.postDelayed(wait[0],150);return;}
                if(!restoreCompleted||canvasView==null){if(android.os.SystemClock.elapsedRealtime()-started>30000){Toast.makeText(this,getString(R.string.agent_image_target_missing),Toast.LENGTH_LONG).show();return;}handler.postDelayed(wait[0],150);return;}
                startAgentImageDownload(task,artifact,targetId,false,title);
            };handler.post(wait[0]);return;
        }
        startAgentImageDownload(task,artifact,targetId,newTarget,title);
    }

    private void startAgentImageDownload(AgentTaskStore.Task task,AgentTaskStore.Artifact artifact,
            String targetId,boolean newTarget,String title){
        if(activeAgentImagePlacement!=null){Toast.makeText(this,getString(R.string.agent_image_busy),Toast.LENGTH_SHORT).show();return;}
        boolean editorReady=editorVisible&&restoreCompleted&&canvasView!=null&&!saveInFlight
                &&documentRevision==lastSavedRevision;
        if(saveInFlight||!newTarget&&!editorReady||newTarget&&editorVisible&&!editorReady
                ||!newTarget&&!targetId.equals(currentNoteId)){
            Toast.makeText(this,getString(R.string.agent_image_save_first),Toast.LENGTH_LONG).show();return;}
        AgentTaskStore.Task latest=agentResultTaskStore().get(task.clientTaskId);
        AgentConnectionStore.Config connection=agentImageConnection(task.connectionId);
        if(!sameAgentImageTask(task,latest,artifact)||connection==null||!latest.matches(connection)){
            Toast.makeText(this,getString(R.string.agent_image_unavailable),Toast.LENGTH_LONG).show();return;}
        AgentImagePlacementOperation op=new AgentImagePlacementOperation(latest,artifact,connection,++agentImageGeneration);
        op.targetNoteId=targetId;op.targetTitle=title;op.newTarget=newTarget;
        op.targetSession=editorSessionGeneration;op.targetDocumentRevision=documentRevision;
        op.targetBookshelfGeneration=bookshelfLoadGeneration;op.targetContextNoteId=currentNoteId;
        op.targetEditorVisibleAtStart=editorVisible;
        try{
            if(newTarget&&!editorVisible){
                op.targetCanvas=createDetachedAgentImageDraftCanvas(targetId,title);
                op.targetCanvasDetached=true;
            }else op.targetCanvas=canvasView;
        }catch(Exception error){Toast.makeText(this,getString(R.string.agent_image_unavailable),Toast.LENGTH_LONG).show();return;}
        if(op.targetCanvas==null){Toast.makeText(this,getString(R.string.agent_image_unavailable),Toast.LENGTH_LONG).show();return;}
        op.targetDocumentGeneration=op.targetCanvas.documentGeneration();
        if(op.targetEditorVisibleAtStart){op.groupLineage=currentGroupLineage;op.groupRevision=currentGroupRevision;
            op.groupDigest=currentGroupDigest;op.legacySha=currentLegacyBodySha256;}
        activeAgentImagePlacement=op;
        ProgressDialog progress=new ProgressDialog(this);op.progress=progress;
        progress.setTitle(getString(R.string.agent_image_download_title));
        progress.setMessage(getString(R.string.agent_image_downloading));progress.setCancelable(true);
        progress.setCanceledOnTouchOutside(false);progress.setOnCancelListener(d->cancelAgentImagePlacement(op));
        progress.show();
        op.future=aiExecutor.submit(()->{
            File staged=null;NoteImage image=null;Exception failure=null;
            try{
                AgentConnectionStore.Config latestConnection=agentImageConnection(latest.connectionId);
                AgentTaskStore.Task current=agentResultTaskStore().get(latest.clientTaskId);
                if(!sameAgentImageTask(latest,current,artifact)||latestConnection==null||!sameAgentImageConnection(connection,latestConnection)
                        ||!current.matches(latestConnection))
                    throw new java.io.IOException("AGENT_IMAGE_TASK_OR_CONNECTION_CHANGED");
                AgentArtifactDownloader downloader=agentImageDownloaderForTest==null
                        ?new AgentArtifactDownloader():agentImageDownloaderForTest;
                staged=downloader.downloadImage(current,latestConnection,artifact,
                        new File(getCacheDir(),"agent-image-staging"),op.cancellation);
                if(op.cancellation.isCancelled())throw new java.io.InterruptedIOException("cancelled");
                image=NoteImage.fromAgentArtifact(staged,current,latestConnection,artifact,
                        current.noteId==null||current.noteId.isEmpty()?null:current.noteId,current.noteRevision);
            }catch(Exception error){failure=error;}finally{if(staged!=null&&!staged.delete())staged.deleteOnExit();}
            final NoteImage ready=image;final Exception error=failure;
            runOnUiThread(()->{
                if(activeAgentImagePlacement!=op||op.cancellation.isCancelled()){
                    if(ready!=null&&!ready.bitmap.isRecycled())ready.bitmap.recycle();return;}
                if(op.progress!=null&&op.progress.isShowing())op.progress.dismiss();
                if(error!=null){finishAgentImagePlacement(op);Toast.makeText(this,getString(R.string.agent_image_download_failed),Toast.LENGTH_LONG).show();return;}
                op.image=ready;showAgentImagePreview(op);
            });
        });
    }

    private NoteCanvasView createDetachedAgentImageDraftCanvas(String noteId,String title)throws Exception{
        NoteCanvasView draft=new NoteCanvasView(this);
        org.json.JSONObject document=NoteStore.emptyDocumentForAgentImage(noteId,title,System.currentTimeMillis())
                .put("schemaVersion",11).put("pageWidth",768d).put("pageHeight",1086d)
                .put("canvasWidth",768d).put("canvasHeight",1086d).put("pageGap",dp(28))
                .put("pageCount",1).put("pageStyle",PageStyle.legacyDefault().toJson());
        draft.loadJsonDocument(document);
        return draft;
    }

    private int agentImageGeneration;
    private int agentImageTargetSelectionGeneration;
    private void cancelAgentImagePlacement(AgentImagePlacementOperation op){
        if(op==null)return;op.cancellation.cancel();if(op.future!=null)op.future.cancel(true);
        if(op.snapshot!=null){op.snapshot.close();op.snapshot=null;}
        if(op.preview!=null&&op.preview.isShowing())op.preview.dismiss();
        if(op.image!=null&&!op.image.bitmap.isRecycled())op.image.bitmap.recycle();
        finishAgentImagePlacement(op);
    }

    private void finishAgentImagePlacement(AgentImagePlacementOperation op){
        if(activeAgentImagePlacement==op)activeAgentImagePlacement=null;
        if(op.progress!=null&&op.progress.isShowing())op.progress.dismiss();
        op.targetCanvas=null;
    }

    static boolean sameAgentImageTask(AgentTaskStore.Task expected,AgentTaskStore.Task actual,
                                               AgentTaskStore.Artifact artifact){
        if(expected==null||actual==null||artifact==null||actual.status!=AgentTaskStore.Status.COMPLETED
                ||!same(expected.clientTaskId,actual.clientTaskId)||!same(expected.connectionId,actual.connectionId)
                ||expected.connectionRevision!=actual.connectionRevision||!same(expected.origin,actual.origin)
                ||!same(expected.credentialRef,actual.credentialRef)||expected.transport!=actual.transport
                ||expected.kind!=actual.kind||!same(expected.instanceId,actual.instanceId)
                ||!same(expected.bridgeId,actual.bridgeId)||!same(expected.noteId,actual.noteId)
                ||expected.noteRevision!=actual.noteRevision||!same(expected.remoteTaskId,actual.remoteTaskId)
                ||!same(expected.submissionSha256,actual.submissionSha256)
                ||expected.artifacts.size()!=actual.artifacts.size())return false;
        for(AgentTaskStore.Artifact wanted:expected.artifacts){boolean matched=false;
            for(AgentTaskStore.Artifact got:actual.artifacts)if(wanted.id.equals(got.id)&&wanted.name.equals(got.name)
                    &&wanted.mediaType.equals(got.mediaType)&&wanted.sizeBytes==got.sizeBytes
                    &&wanted.sha256.equalsIgnoreCase(got.sha256)){matched=true;break;}
            if(!matched)return false;
        }
        for(AgentTaskStore.Artifact candidate:actual.artifacts)
            if(candidate.id.equals(artifact.id)&&candidate.name.equals(artifact.name)
                    &&candidate.mediaType.equals(artifact.mediaType)&&candidate.sizeBytes==artifact.sizeBytes
                    &&candidate.sha256.equalsIgnoreCase(artifact.sha256))return true;
        return false;
    }

    private static boolean sameAgentImageConnection(AgentConnectionStore.Config expected,AgentConnectionStore.Config actual){
        return expected!=null&&actual!=null&&same(expected.id,actual.id)&&expected.revision==actual.revision
                &&same(expected.endpoint,actual.endpoint)&&same(expected.credentialRef,actual.credentialRef)
                &&same(expected.token,actual.token)&&expected.kind==actual.kind&&expected.transport==actual.transport
                &&same(expected.bridgeId,actual.bridgeId)&&same(expected.instanceId,actual.instanceId)
                &&same(expected.certSha256,actual.certSha256);
    }

    private void showAgentImagePreview(AgentImagePlacementOperation op){
        if(!isAgentImageTargetCurrent(op)){cancelAgentImagePlacement(op);return;}
        final NoteCanvasView targetCanvas=op.targetCanvas;
        final float pageWidth=targetCanvas.paperWidthForPlacement(),pageHeight=targetCanvas.paperHeightForPlacement();
        int existingPages=op.newTarget?1:targetCanvas.getPageCount();
        if(!op.newTarget&&existingPages>=500){Toast.makeText(this,getString(R.string.agent_image_page_overflow),Toast.LENGTH_LONG).show();cancelAgentImagePlacement(op);return;}
        op.pageIndex=op.newTarget?0:existingPages; // default to a new blank last page
        final double margin;
        final AgentImagePlacementGeometry.Placement fitted;
        try {
            margin=AgentImagePlacementGeometry.defaultMargin(pageWidth,pageHeight);
            fitted=AgentImagePlacementGeometry.centeredFit(pageWidth,pageHeight,
                    op.image.bitmap.getWidth(),op.image.bitmap.getHeight(),margin,
                    AgentImagePlacementGeometry.DEFAULT_PAGE_FRACTION);
        } catch (IllegalArgumentException invalidGeometry) {
            Toast.makeText(this,getString(R.string.agent_image_save_failed),Toast.LENGTH_LONG).show();
            cancelAgentImagePlacement(op);return;
        }
        final double maxPlacementWidth=fitted.width,maxPlacementHeight=fitted.height;
        op.width=maxPlacementWidth;op.height=maxPlacementHeight;
        op.x=fitted.x;op.y=fitted.y;
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(18),dp(8),dp(18),dp(8));
        TextView hint=text(getString(R.string.agent_image_tap_to_place),13,SECONDARY_TEXT);root.addView(hint);
        TextView compat=text(getString(R.string.agent_image_compatibility),12,SECONDARY_TEXT);root.addView(compat);
        LinearLayout nav=new LinearLayout(this);nav.setGravity(Gravity.CENTER_VERTICAL);
        Button previous=new Button(this);previous.setText(getString(R.string.agent_image_previous_page));
        TextView pageLabel=text("",14,INK_COLOR);pageLabel.setGravity(Gravity.CENTER);
        Button next=new Button(this);next.setText(getString(R.string.agent_image_next_page));
        nav.addView(previous,new LinearLayout.LayoutParams(0,-2,1));nav.addView(pageLabel,new LinearLayout.LayoutParams(0,-2,1.2f));nav.addView(next,new LinearLayout.LayoutParams(0,-2,1));root.addView(nav);
        PaperBitmapViewport viewport=new PaperBitmapViewport(this);op.viewport=viewport;
        viewport.setContentDescription(getString(R.string.agent_image_preview_title));root.addView(viewport,new LinearLayout.LayoutParams(-1,0,1f));
        TextView sizeLabel=text(getString(R.string.agent_image_size),12,SECONDARY_TEXT);root.addView(sizeLabel);
        SeekBar size=new SeekBar(this);size.setMax(AgentImagePlacementGeometry.DEFAULT_SLIDER_MAX);
        size.setProgress(AgentImagePlacementGeometry.DEFAULT_SLIDER_MAX);root.addView(size);
        TextView overlap=text(getString(R.string.agent_image_overlap_warning),13,0xffae5410);root.addView(overlap);overlap.setVisibility(View.GONE);
        CheckBox ack=new CheckBox(this);ack.setText(getString(R.string.agent_image_ack_overlap));ack.setVisibility(View.GONE);op.overlapCheck=ack;root.addView(ack);
        FrameLayout host=new FrameLayout(this);host.setVisibility(View.VISIBLE);host.setAlpha(0.01f);host.setClipChildren(false);host.setClipToPadding(false);
        host.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);root.addView(host,new LinearLayout.LayoutParams(1,1));op.renderHost=host;
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(getString(R.string.agent_image_preview_title))
                .setView(root).setNegativeButton(getString(R.string.core_cancel),null)
                .setPositiveButton(getString(R.string.agent_image_confirm),(d,w)->{}).create();op.preview=dialog;
        final int[] maxPage={op.newTarget?0:Math.min(499,existingPages)};
        Runnable buildCandidate=()->{
            op.renderReady=false;op.previewSerial++;
            if(dialog.isShowing())dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            previous.setEnabled(false);next.setEnabled(false);
            if(!isAgentImageTargetCurrent(op)){hint.setText(getString(R.string.agent_image_target_changed));return;}
            try{
                if(op.snapshot!=null){op.snapshot.close();op.snapshot=null;}
                op.candidate=op.newTarget?targetCanvas.prepareNewAgentImagePlacement(op.targetNoteId,op.targetTitle,
                        op.image,op.pageIndex,op.x,op.y,op.width,op.height)
                        :targetCanvas.prepareAgentImagePlacement(op.targetNoteId,op.targetTitle,
                        op.image,op.pageIndex,op.x,op.y,op.width,op.height);
                op.snapshot=targetCanvas.createAgentImagePreviewSnapshot(op.candidate);
                boolean collision=op.candidate.overlap;ack.setChecked(false);op.overlapAcknowledged=false;
                overlap.setVisibility(collision?View.VISIBLE:View.GONE);
                ack.setVisibility(collision?View.VISIBLE:View.GONE);if(!collision){ack.setChecked(false);op.overlapAcknowledged=false;}
                ack.setOnCheckedChangeListener((button,checked)->{op.overlapAcknowledged=checked;updateAgentImageConfirmEnabled(op,dialog);});
                pageLabel.setText(getString(R.string.agent_image_page_of,op.pageIndex+1,op.snapshot.getPageCount()));
                maxPage[0]=op.snapshot.getPageCount()-1;
                previous.setEnabled(false);next.setEnabled(false);viewport.clearPaper();
                int request=op.previewSerial;NoteCanvasView.PdfExportSnapshot frozen=op.snapshot;
                frozen.renderPageWithTextAsync(op.pageIndex,1400,host,new NoteCanvasView.PdfExportSnapshot.PageCallback(){
                    public void onRendered(Bitmap bitmap){
                        if(activeAgentImagePlacement!=op||op.cancellation.isCancelled()||request!=op.previewSerial||!dialog.isShowing()
                                ||!isAgentImageTargetCurrent(op)){
                            if(!bitmap.isRecycled())bitmap.recycle();return;}
                        op.previewBitmap=bitmap;viewport.setPaper(op.pageIndex,frozen.getPageWidth(),frozen.getPageHeight(),bitmap);
                        op.renderReady=true;previous.setEnabled(op.pageIndex>0);next.setEnabled(op.pageIndex<maxPage[0]);
                        updateAgentImageConfirmEnabled(op,dialog);
                    }
                    public void onFailure(Exception error){if(activeAgentImagePlacement==op&&request==op.previewSerial&&isAgentImageTargetCurrent(op)){
                        op.renderReady=false;hint.setText(getString(R.string.agent_image_render_failed));updateAgentImageConfirmEnabled(op,dialog);}}
                });
            }catch(Exception error){op.renderReady=false;hint.setText(getString(R.string.agent_image_page_overflow));updateAgentImageConfirmEnabled(op,dialog);}
        };
        previous.setOnClickListener(v->{if(op.pageIndex>0){op.pageIndex--;buildCandidate.run();}});
        next.setOnClickListener(v->{if(op.pageIndex<maxPage[0]){op.pageIndex++;buildCandidate.run();}});
        viewport.setListener((page,px,py)->{
            if(page!=op.pageIndex||!Float.isFinite(px)||!Float.isFinite(py))return;
            op.x=clampAgentImageOrigin(px,op.width,pageWidth,margin);
            op.y=clampAgentImageOrigin(py,op.height,pageHeight,margin);
            viewport.setMarker((float)(op.x+op.width/2),(float)(op.y+op.height/2));buildCandidate.run();
        });
        size.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar bar,int progress,boolean fromUser){if(!fromUser)return;
                double target=AgentImagePlacementGeometry.sliderScale(progress,bar.getMax());
                op.width=maxPlacementWidth*target;op.height=maxPlacementHeight*target;
                op.x=Math.max(margin,Math.min(pageWidth-margin-op.width,op.x));op.y=Math.max(margin,Math.min(pageHeight-margin-op.height,op.y));buildCandidate.run();}
            public void onStartTrackingTouch(SeekBar bar){}public void onStopTrackingTouch(SeekBar bar){}
        });
        dialog.setOnDismissListener(d->{if(op.snapshot!=null){op.snapshot.close();op.snapshot=null;}
            if(viewport!=null)viewport.clearPaper();op.previewBitmap=null;
            if(!op.confirmed)cancelAgentImagePlacement(op);else finishAgentImagePlacement(op);});
        dialog.show();sizePaperViewportDialog(dialog,root);dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->commitAgentImagePlacement(op));
        buildCandidate.run();
    }

    private void updateAgentImageConfirmEnabled(AgentImagePlacementOperation op,AlertDialog dialog){
        if(dialog!=null&&dialog.isShowing()&&activeAgentImagePlacement==op)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(op.renderReady&&op.candidate!=null
                    &&(!op.candidate.overlap||op.overlapAcknowledged));
    }

    private boolean isAgentImageTargetCurrent(AgentImagePlacementOperation op){
        if(activeAgentImagePlacement!=op||op.cancellation.isCancelled()||op.targetCanvas==null
                ||editorSessionGeneration!=op.targetSession||!java.util.Objects.equals(op.targetContextNoteId,currentNoteId)
                ||op.targetEditorVisibleAtStart!=editorVisible
                ||op.targetCanvas.documentGeneration()!=op.targetDocumentGeneration)return false;
        if(op.targetCanvasDetached)
            return op.newTarget&&!editorVisible&&!saveInFlight&&bookshelfLoadGeneration==op.targetBookshelfGeneration;
        if(!editorVisible||!restoreCompleted||canvasView==null||canvasView!=op.targetCanvas
                ||documentRevision!=op.targetDocumentRevision||saveInFlight
                ||documentRevision!=lastSavedRevision)return false;
        return (op.newTarget||op.targetNoteId.equals(currentNoteId))
                &&same(op.groupLineage,currentGroupLineage)&&same(op.groupRevision,currentGroupRevision)
                &&same(op.groupDigest,currentGroupDigest)&&same(op.legacySha,currentLegacyBodySha256);
    }

    private void commitAgentImagePlacement(AgentImagePlacementOperation op){
        if(activeAgentImagePlacement!=op||!op.renderReady||op.candidate==null
                ||op.candidate.overlap&&!op.overlapAcknowledged)return;
        AgentTaskStore.Task latest=agentResultTaskStore().get(op.task.clientTaskId);
        AgentConnectionStore.Config connection=agentImageConnection(op.task.connectionId);
        if(!sameAgentImageTask(op.task,latest,op.artifact)||connection==null||!sameAgentImageConnection(op.connection,connection)||!latest.matches(connection)
                ||!isAgentImageTargetCurrent(op)){
            Toast.makeText(this,getString(R.string.agent_image_target_changed),Toast.LENGTH_LONG).show();return;}
        String json;try{json=NoteJsonCodec.stringify(op.candidate.document);NoteStore.validateDocument(op.candidate.document);}
        catch(Exception error){Toast.makeText(this,getString(R.string.agent_image_save_failed),Toast.LENGTH_LONG).show();return;}
        op.confirmed=true;op.preview.setCancelable(false);
        op.preview.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        op.preview.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        final String payload=json;final long operation=op.generation;
        ProgressDialog progress=new ProgressDialog(this);op.progress=progress;progress.setMessage(getString(R.string.agent_image_saving));
        progress.setCancelable(false);progress.show();saveInFlight=true;
        if(op.targetEditorVisibleAtStart&&canvasView!=null)canvasView.setEnabled(false);
        storageExecutor.execute(()->{
            com.padnote.android.streaming.StreamingGroupStore.Snapshot group=null;NoteStore.VersionedSaveResult legacy=null;
            NoteStore.Entry created=null;Exception failure=null;
            try{
                AgentTaskStore.Task reloaded=agentResultTaskStore().get(op.task.clientTaskId);
                AgentConnectionStore.Config currentConnection=agentImageConnection(op.task.connectionId);
                if(!sameAgentImageTask(op.task,reloaded,op.artifact)||currentConnection==null
                        ||!sameAgentImageConnection(op.connection,currentConnection)||!reloaded.matches(currentConnection))
                    throw new java.io.IOException("AGENT_IMAGE_TASK_OR_CONNECTION_CHANGED");
                if(op.newTarget)created=NoteStore.createWithDocumentIfAbsent(this,op.targetTitle,op.targetNoteId,payload);
                else if(op.groupLineage!=null){
                    group=new NoteGroupFacade(this).saveEditorRevision(op.targetNoteId,op.groupRevision,op.groupDigest,op.targetTitle,payload);
                }else legacy=NoteStore.saveLegacyIfBodyMatches(this,op.targetNoteId,op.targetTitle,payload,op.legacySha);
                JSONObject persisted=NoteStore.load(this,op.targetNoteId);NoteStore.validateDocument(persisted);
                JSONArray persistedImages=persisted.optJSONArray("images");boolean verified=false;
                if(persistedImages!=null)for(int i=0;i<persistedImages.length();i++){
                    JSONObject im=persistedImages.getJSONObject(i),receipt=im.optJSONObject("agentImage");
                    if(receipt!=null&&op.image.agentImage.applicationId.equals(receipt.optString("applicationId"))){
                        NoteImage.StoredImageInfo info=NoteImage.inspectJson(im);
                        byte[] png=TypedNoteTimeProjection.decodeCanonicalBase64(im.getString("png"));
                        op.image.agentImage.validatePng(png);verified=info.width>0&&info.height>0;break;
                    }
                }
                if(!verified)throw new java.io.IOException("AGENT_IMAGE_REOPEN_VERIFY_FAILED");
            }catch(Exception error){failure=error;}
            final com.padnote.android.streaming.StreamingGroupStore.Snapshot savedGroup=group;
            final NoteStore.VersionedSaveResult savedLegacy=legacy;final NoteStore.Entry newEntry=created;final Exception result=failure;
            runOnUiThread(()->{
                if(op.progress!=null&&op.progress.isShowing())op.progress.dismiss();saveInFlight=false;
                if(activeAgentImagePlacement!=op)return;
                if(result!=null){op.confirmed=false;if(op.preview!=null&&op.preview.isShowing()){
                        op.preview.setCancelable(true);op.preview.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);}
                    if(op.targetEditorVisibleAtStart&&canvasView!=null)canvasView.setEnabled(true);
                    if(op.preview!=null&&op.preview.isShowing())op.preview.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(op.renderReady);
                    Toast.makeText(this,getString(R.string.agent_image_save_failed),Toast.LENGTH_LONG).show();return;}
                boolean canAdopt=isAgentImageTargetCurrent(op);
                if(canAdopt&&!op.newTarget){
                    try{canvasView.loadJsonDocument(NoteStore.load(this,op.targetNoteId));
                        if(savedGroup!=null){currentGroupLineage=savedGroup.lineage;currentGroupRevision=savedGroup.revision;currentGroupDigest=savedGroup.digest;}
                        if(savedLegacy!=null)currentLegacyBodySha256=savedLegacy.bodySha256;
                        documentRevision++;lastSavedRevision=documentRevision;pendingUnsavedJson=null;
                        canvasView.setEnabled(true);
                    }catch(Exception error){canAdopt=false;}
                }
                if(op.preview!=null&&op.preview.isShowing())op.preview.dismiss();
                if(op.newTarget&&newEntry!=null&&canAdopt)openNote(newEntry);
                refreshBookshelf();Toast.makeText(this,getString(canAdopt?R.string.agent_image_saved:R.string.agent_image_saved_reopen),Toast.LENGTH_LONG).show();
                if(op.image!=null&&!op.image.bitmap.isRecycled())op.image.bitmap.recycle();finishAgentImagePlacement(op);
            });
        });
    }

    private AgentTaskStore agentResultTaskStore() {
        return agentResultTaskStoreForTest == null ? new AgentTaskStore(this) : agentResultTaskStoreForTest;
    }

    private AgentConnectionStore.Config agentImageConnection(String id){
        if(agentImageConnectionForTest!=null&&agentImageConnectionForTest.id.equals(id))return agentImageConnectionForTest;
        return new AgentConnectionStore(this).get(id);
    }

    void showCachedAgentImageTaskForTest(String clientTaskId,AgentTaskStore isolatedStore,
            AgentConnectionStore.Config connection,AgentArtifactDownloader.Source source){
        if((getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0
                ||isolatedStore==null||isolatedStore.get(clientTaskId)==null||connection==null||source==null)
            throw new SecurityException("synthetic image task must use isolated fixtures");
        agentResultTaskStoreForTest=isolatedStore;agentImageConnectionForTest=connection;
        agentImageDownloaderForTest=new AgentArtifactDownloader(source);
        final int request=++agentImageTaskDialogGeneration;
        agentImageTaskDialogDebug="requested";
        AgentTaskDialogs dialogs=newVideoTaskDialogs();
        dialogs.setLifecycleObserverForTest(state->{if(request==agentImageTaskDialogGeneration)
            agentImageTaskDialogDebug=state;});
        try{
            agentImageTaskDialogForTest=dialogs.showDetail(clientTaskId);
            agentImageTaskDialogDebug=agentImageTaskDialogForTest==null?"returned_null"
                    :"returned;isShowing="+agentImageTaskDialogForTest.isShowing();
        }catch(RuntimeException error){agentImageTaskDialogDebug="launch_failed:"+error.getClass().getSimpleName();throw error;}
    }

    boolean agentImagePlacementIdleForTest(){
        return (getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0
                &&activeAgentImagePlacement==null&&!saveInFlight;
    }
    double[] agentImagePlacementGeometryForTest(){
        if((getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0)
            throw new SecurityException("debug-only synthetic image fixture");
        AgentImagePlacementOperation op=activeAgentImagePlacement;
        if(op==null||op.targetCanvas==null||op.image==null||op.image.bitmap==null)return new double[0];
        return new double[]{op.x,op.y,op.width,op.height,
                op.targetCanvas.paperWidthForPlacement(),op.targetCanvas.paperHeightForPlacement(),
                op.image.bitmap.getWidth(),op.image.bitmap.getHeight(),
                AgentImagePlacementGeometry.defaultMargin(op.targetCanvas.paperWidthForPlacement(),
                        op.targetCanvas.paperHeightForPlacement())};
    }
    String agentImageTargetForTest(){
        if((getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0)
            throw new SecurityException("debug-only synthetic image fixture");
        return activeAgentImagePlacement==null?"":activeAgentImagePlacement.targetNoteId;
    }
    boolean agentImageUsesDetachedDraftForTest(){
        if((getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0)
            throw new SecurityException("debug-only synthetic image fixture");
        return activeAgentImagePlacement!=null&&activeAgentImagePlacement.targetCanvasDetached;
    }
    float[] agentImageDraftPageSizeForTest(){
        if((getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0)
            throw new SecurityException("debug-only synthetic image fixture");
        if(activeAgentImagePlacement==null||!activeAgentImagePlacement.targetCanvasDetached
                ||activeAgentImagePlacement.targetCanvas==null)return new float[0];
        return new float[]{activeAgentImagePlacement.targetCanvas.paperWidthForPlacement(),
                activeAgentImagePlacement.targetCanvas.paperHeightForPlacement()};
    }
    boolean editorReadyForImageTest(String noteId){
        return (getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0
                &&editorVisible&&restoreCompleted&&canvasView!=null&&noteId!=null&&noteId.equals(currentNoteId);
    }
    String agentImageLookupDiagnosticsForTest(){
        if((getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0)
            throw new SecurityException("debug-only synthetic image fixture");
        return agentImageLookupDebug+";inFlight="+agentImageLookupInFlight
                +";session="+editorSessionGeneration+";notePresent="+(currentNoteId!=null)
                +";editorVisible="+editorVisible+";restoreCompleted="+restoreCompleted
                +";saveInFlight="+saveInFlight+";chooserShowing="+agentImageTargetChooserShowing
                +";taskDetail="+agentImageTaskDialogDebug+";taskDetailShowing="
                +(agentImageTaskDialogForTest!=null&&agentImageTaskDialogForTest.isShowing());
    }
    void replaceAgentImageConnectionForTest(AgentConnectionStore.Config connection){
        if((getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0||connection==null)
            throw new SecurityException("debug-only synthetic image fixture");
        agentImageConnectionForTest=connection;
    }

    /** Opens a real cached task detail for isolated ActivityScenario result-flow tests. */
    void showCachedAgentTaskForTest(String clientTaskId, AgentTaskStore isolatedStore) {
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0
                || isolatedStore == null || isolatedStore.get(clientTaskId) == null)
            throw new SecurityException("test task must already exist in an isolated store");
        agentResultTaskStoreForTest = isolatedStore;
        newVideoTaskDialogs().showDetail(clientTaskId);
    }

    void setAgentTaskStoreForTest(AgentTaskStore isolatedStore) {
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0 ||
                isolatedStore == null) throw new SecurityException("test only");
        agentResultTaskStoreForTest = isolatedStore;
    }

    void installBoundAgentImageResultsForTest(String noteId,AgentTaskStore isolatedStore,
            AgentConnectionStore.Config connection,AgentArtifactDownloader.Source source){
        if((getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0
                ||isolatedStore==null||connection==null||source==null||!editorReadyForImageTest(noteId))
            throw new SecurityException("synthetic bound result fixture required");
        agentResultTaskStoreForTest=isolatedStore;agentImageConnectionForTest=connection;
        agentImageDownloaderForTest=new AgentArtifactDownloader(source);
        restoreTaskProgressEntry(noteTaskAction,noteId);
    }

    boolean agentResultAppendIdleForTest() {
        return (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && !agentResultAppendInFlight && !saveInFlight;
    }

    private void beginAgentResultAppend(String taskId) {
        AgentTaskStore.Task task=agentResultTaskStore().get(taskId);
        if(!validAgentResultTask(task)){
            Toast.makeText(this,getString(R.string.flow_agent_result_unavailable),Toast.LENGTH_LONG).show();
            return;
        }
        NoteStore.Entry source=task.noteId.isEmpty()?null:findNoteEntry(task.noteId);
        if(source==null){
            showAgentResultCreateTarget(task);
            return;
        }
        pendingAgentResultTaskId=task.clientTaskId;
        pendingAgentResultTargetNoteId=source.id;
        if(source.id.equals(currentNoteId)&&restoreCompleted){
            showAgentResultPreview(task.clientTaskId,source.id);
            return;
        }
        openNote(source);
    }

    private void showAgentResultCreateTarget(AgentTaskStore.Task task) {
        new AlertDialog.Builder(this).setTitle(getString(R.string.flow_agent_result_source_missing_title))
                .setMessage(getString(R.string.flow_agent_result_source_missing_body))
                .setNegativeButton(getString(R.string.core_cancel),null)
                .setPositiveButton(getString(R.string.flow_agent_result_create_note),(dialog,which)->showAgentResultNewNoteForm(task)).show();
    }

    private void showAgentResultNewNoteForm(AgentTaskStore.Task task) {
        EditText title=createNoteTitleInput(task.title,getString(R.string.core_note_title_hint));
        new AlertDialog.Builder(this).setTitle(getString(R.string.flow_agent_result_create_note))
                .setMessage(getString(R.string.flow_agent_result_create_note_body)).setView(title)
                .setNegativeButton(getString(R.string.core_cancel),null)
                .setPositiveButton(getString(R.string.core_create),(d,w)->createAgentResultTarget(task,
                        title.getText().toString())).show();
    }

    private void createAgentResultTarget(AgentTaskStore.Task task,String requestedTitle) {
        if(agentResultTargetCreationInFlight)return;
        String title=requestedTitle==null?"":requestedTitle.trim();
        if(title.isEmpty())title=getString(R.string.core_unnamed_note);
        if(title.length()>80)title=title.substring(0,80);
        final String finalTitle=title;
        agentResultTargetCreationInFlight=true;
        storageExecutor.execute(()->{
            try{
                NoteStore.Entry created=NoteStore.create(this,finalTitle);
                runOnUiThread(()->{
                    agentResultTargetCreationInFlight=false;
                    pendingAgentResultTaskId=task.clientTaskId;
                    pendingAgentResultTargetNoteId=created.id;
                    openNote(created);
                });
            }catch(Exception error){runOnUiThread(()->{
                agentResultTargetCreationInFlight=false;
                Toast.makeText(this,getString(R.string.flow_agent_result_create_failed),Toast.LENGTH_LONG).show();
            });}
        });
    }

    private boolean validAgentResultTask(AgentTaskStore.Task task) {
        if(task==null||task.status!=AgentTaskStore.Status.COMPLETED||task.output==null
                ||task.output.trim().isEmpty())return false;
        try{AgentResultProvenance.create(task,task.noteId,task.noteRevision,task.output);return true;}
        catch(RuntimeException invalid){return false;}
    }

    private void showAgentResultPreview(String taskId,String targetNoteId) {
        if(!editorVisible||!restoreCompleted||canvasView==null||!targetNoteId.equals(currentNoteId)
                ||saveInFlight||agentResultAppendInFlight||documentRevision!=lastSavedRevision){
            Toast.makeText(this,getString(R.string.flow_agent_result_wait_for_save),Toast.LENGTH_LONG).show();return;
        }
        AgentTaskStore.Task task=agentResultTaskStore().get(taskId);
        if(!validAgentResultTask(task)){
            Toast.makeText(this,getString(R.string.flow_agent_result_unavailable),Toast.LENGTH_LONG).show();return;
        }
        final AgentResultProvenance provenance;
        try { provenance=AgentResultProvenance.create(task,task.noteId,task.noteRevision,task.output); }
        catch(Exception invalid){Toast.makeText(this,getString(R.string.flow_agent_result_unavailable),Toast.LENGTH_LONG).show();return;}
        try {
            if(canvasView.hasAgentResultApplication(provenance)){
                Toast.makeText(this,getString(R.string.flow_agent_result_already_added),Toast.LENGTH_LONG).show();return;
            }
        } catch(Exception collision){Toast.makeText(this,getString(R.string.flow_agent_result_prepare_failed),Toast.LENGTH_LONG).show();return;}
        LinearLayout choices=new LinearLayout(this);choices.setOrientation(LinearLayout.VERTICAL);
        TextView placementHint=text(getString(R.string.flow_agent_result_placement_choice),14,SECONDARY_TEXT);
        placementHint.setPadding(dp(20),dp(12),dp(20),dp(12));choices.addView(placementHint);
        Button appendChoice=new Button(this);appendChoice.setText(getString(R.string.flow_agent_result_append_confirm));
        Button pointChoice=new Button(this);pointChoice.setText(getString(R.string.flow_agent_result_choose_page));
        Button newNoteChoice=new Button(this);newNoteChoice.setText(getString(R.string.flow_agent_result_create_note));
        choices.addView(appendChoice);choices.addView(pointChoice);choices.addView(newNoteChoice);
        AlertDialog choiceDialog=new AlertDialog.Builder(this)
                .setTitle(getString(R.string.flow_agent_result_preview_title)).setView(choices)
                .setNegativeButton(getString(R.string.core_cancel),null).create();
        appendChoice.setOnClickListener(v->{choiceDialog.dismiss();
            startAgentPlacementPreview(task,targetNoteId,provenance,AgentResultPlacement.append());});
        pointChoice.setOnClickListener(v->{choiceDialog.dismiss();showAgentPointPicker(task,targetNoteId,provenance);});
        newNoteChoice.setOnClickListener(v->{choiceDialog.dismiss();showAgentResultNewNoteForm(task);});
        choiceDialog.show();
    }

    private void showAgentPointPicker(AgentTaskStore.Task task,String targetNoteId,
                                     AgentResultProvenance provenance) {
        if(canvasView==null||!targetNoteId.equals(currentNoteId))return;
        final NoteCanvasView.PdfExportSnapshot paper;
        try { paper=canvasView.createPdfExportSnapshot(); }
        catch(Exception failure){Toast.makeText(this,getString(R.string.flow_agent_result_prepare_failed),Toast.LENGTH_LONG).show();return;}
        final int generation=++agentResultPreviewGeneration;
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        TextView hint=text(getString(R.string.flow_agent_result_tap_placement),13,SECONDARY_TEXT);
        root.addView(hint,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout nav=new LinearLayout(this);nav.setGravity(Gravity.CENTER_VERTICAL);
        Button previous=new Button(this);previous.setText(getString(R.string.flow_agent_result_previous_page));
        Button next=new Button(this);next.setText(getString(R.string.flow_agent_result_next_page));
        TextView pageLabel=text("",13,SECONDARY_TEXT);pageLabel.setGravity(Gravity.CENTER);
        nav.addView(previous,new LinearLayout.LayoutParams(0,-2,1));
        nav.addView(pageLabel,new LinearLayout.LayoutParams(0,-2,2));
        nav.addView(next,new LinearLayout.LayoutParams(0,-2,1));
        root.addView(nav);
        PaperBitmapViewport paperView=new PaperBitmapViewport(this);
        paperView.setContentDescription(getString(R.string.flow_agent_result_tap_placement));
        LinearLayout viewportControls=addPaperViewportControls(root,paperView);
        setPaperViewportControlsEnabled(viewportControls,false);
        paperView.setEnabled(false);
        root.addView(paperView,new LinearLayout.LayoutParams(-1,0,1f));
        TextView widthLabel=text("",13,SECONDARY_TEXT);
        root.addView(widthLabel);
        SeekBar widthSeek=new SeekBar(this);widthSeek.setMax(100);widthSeek.setProgress(100);root.addView(widthSeek);
        FrameLayout host=new FrameLayout(this);host.setVisibility(View.VISIBLE);host.setAlpha(0.01f);
        host.setClipChildren(false);host.setClipToPadding(false);
        host.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        root.addView(host,new LinearLayout.LayoutParams(1,1));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(getString(R.string.flow_agent_result_choose_page))
                .setView(root).setNegativeButton(getString(R.string.core_cancel),null).create();
        final int[] page={Math.max(0,Math.min(paper.getPageCount()-1,canvasView.getCurrentPageIndexForUi()))};
        final float[] tap={Float.NaN,Float.NaN};
        final int margin=dp(16);
        Runnable updateWidth=()->{
            float anchorX=Float.isFinite(tap[0])?tap[0]:margin;
            float max=Math.max(dp(180),paper.getPageWidth()-margin-anchorX);
            float selected=dp(180)+(max-dp(180))*widthSeek.getProgress()/100f;
            widthLabel.setText(getString(R.string.flow_agent_result_width_value,Math.round(selected/getResources().getDisplayMetrics().density)));
        };
        widthSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int p,boolean user){updateWidth.run();}
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        final int[] pickerRenderSerial={0};
        final Runnable[] renderPage={null};
        renderPage[0]=()->{
            if(generation!=agentResultPreviewGeneration||paper.isClosed())return;
            final int request=++pickerRenderSerial[0];
            pageLabel.setText(getString(R.string.flow_agent_result_page_of,page[0]+1,paper.getPageCount()));
            tap[0]=Float.NaN;tap[1]=Float.NaN;paperView.clearMarker();paperView.setEnabled(false);
            setPaperViewportControlsEnabled(viewportControls,false);
            previous.setEnabled(false);next.setEnabled(false);
            paper.renderPageWithTextAsync(page[0],1000,host,new NoteCanvasView.PdfExportSnapshot.PageCallback(){
                public void onRendered(Bitmap bitmap){
                    if(generation!=agentResultPreviewGeneration||request!=pickerRenderSerial[0]||!dialog.isShowing()){bitmap.recycle();return;}
                    replaceAgentPreviewBitmap(paperView,bitmap,page[0],paper.getPageWidth(),paper.getPageHeight());
                    setPaperViewportControlsEnabled(viewportControls,paperView.isReadyForInteraction());
                    previous.setEnabled(page[0]>0);next.setEnabled(page[0]+1<paper.getPageCount());
                }
                public void onFailure(Exception e){if(generation==agentResultPreviewGeneration){
                    hint.setText(getString(R.string.flow_agent_result_page_render_failed));
                    previous.setEnabled(false);next.setEnabled(false);}}
            });
        };
        previous.setOnClickListener(v->{if(page[0]>0){page[0]--;renderPage[0].run();}});
        next.setOnClickListener(v->{if(page[0]+1<paper.getPageCount()){page[0]++;renderPage[0].run();}});
        paperView.setListener((selectedPage,px,py)->{
            if(selectedPage!=page[0]||generation!=agentResultPreviewGeneration)return;
            if(px<margin||py<margin||px>paper.getPageWidth()-margin||py>paper.getPageHeight()-margin){
                hint.setText(getString(R.string.flow_agent_result_tap_inside));return;
            }
            float available=paper.getPageWidth()-margin-px;
            if(available<dp(180)){hint.setText(getString(R.string.flow_agent_result_width_too_small));return;}
            tap[0]=px;tap[1]=py;
            paperView.setMarker(px,py);
            hint.setText(getString(R.string.flow_agent_result_point_selected,page[0]+1,
                    Math.round(px/getResources().getDisplayMetrics().density),Math.round(py/getResources().getDisplayMetrics().density)));
            updateWidth.run();
            paperView.announceForAccessibility(hint.getText());
        });
        updateWidth.run();
        dialog.setOnDismissListener(d->{if(generation==agentResultPreviewGeneration)agentResultPreviewGeneration++;
            paper.close();if(activeAgentPreviewSnapshot==paper)activeAgentPreviewSnapshot=null;
            if(activeAgentPreviewDialog==dialog)activeAgentPreviewDialog=null;
            if(activeAgentPreviewHost==host)activeAgentPreviewHost=null;
            releaseAgentPreviewBitmap(paperView);});
        dialog.setButton(AlertDialog.BUTTON_POSITIVE,getString(R.string.flow_agent_result_preview_at_point),(d,w)->{});
        dialog.show();sizePaperViewportDialog(dialog,root);activeAgentPreviewSnapshot=paper;activeAgentPreviewDialog=dialog;activeAgentPreviewHost=host;
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!Float.isFinite(tap[0])||!Float.isFinite(tap[1])){
                hint.setText(getString(R.string.flow_agent_result_tap_placement));return;
            }
            float max=Math.max(dp(180),paper.getPageWidth()-margin-tap[0]);
            float width=dp(180)+(max-dp(180))*widthSeek.getProgress()/100f;
            AgentResultPlacement placement;
            try{placement=AgentResultPlacement.point(page[0],tap[0],tap[1],width);}
            catch(Exception invalid){hint.setText(getString(R.string.flow_agent_result_width_too_small));return;}
            final NoteCanvasView.AgentResultAppendCandidate pickedCandidate;
            try {
                pickedCandidate=canvasView.prepareAgentResultAppend(targetNoteId,currentNoteTitle,
                        task.output,provenance,placement);
                if(pickedCandidate.alreadyApplied){hint.setText(getString(R.string.flow_agent_result_already_added));return;}
            } catch(Exception collisionOrInvalid) {
                hint.setText(safeAgentPlacementError(collisionOrInvalid));return;
            }
            dialog.dismiss();
            showAgentPlacementPreviewCandidate(task,targetNoteId,provenance,placement,pickedCandidate);
        });
        renderPage[0].run();
    }

    private void startAgentPlacementPreview(AgentTaskStore.Task task,String targetNoteId,
                                            AgentResultProvenance provenance,
                                            AgentResultPlacement placement) {
        if(!editorVisible||!restoreCompleted||canvasView==null||!targetNoteId.equals(currentNoteId)
                ||saveInFlight||agentResultAppendInFlight||documentRevision!=lastSavedRevision){
            Toast.makeText(this,getString(R.string.flow_agent_result_wait_for_save),Toast.LENGTH_LONG).show();return;
        }
        final NoteCanvasView.AgentResultAppendCandidate candidate;
        try{
            candidate=canvasView.prepareAgentResultAppend(targetNoteId,currentNoteTitle,task.output,provenance,placement);
            if(candidate.alreadyApplied){Toast.makeText(this,getString(R.string.flow_agent_result_already_added),Toast.LENGTH_LONG).show();return;}
        }catch(Exception error){Toast.makeText(this,safeAgentPlacementError(error),Toast.LENGTH_LONG).show();return;}
        showAgentPlacementPreviewCandidate(task,targetNoteId,provenance,placement,candidate);
    }

    private void showAgentPlacementPreviewCandidate(AgentTaskStore.Task task,String targetNoteId,
            AgentResultProvenance provenance,AgentResultPlacement placement,
            NoteCanvasView.AgentResultAppendCandidate candidate) {
        if(!editorVisible||!restoreCompleted||canvasView==null||!targetNoteId.equals(currentNoteId)
                ||saveInFlight||agentResultAppendInFlight||documentRevision!=lastSavedRevision){
            Toast.makeText(this,getString(R.string.flow_agent_result_wait_for_save),Toast.LENGTH_LONG).show();return;
        }
        final long capturedDocumentRevision=documentRevision,capturedSession=editorSessionGeneration;
        final String capturedLineage=currentGroupLineage,capturedGroupRevision=currentGroupRevision,
                capturedGroupDigest=currentGroupDigest,capturedLegacySha=currentLegacyBodySha256;
        final int generation=++agentResultPreviewGeneration;
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        TextView status=text(getString(R.string.flow_agent_result_preview_preparing),13,SECONDARY_TEXT);
        root.addView(status);
        LinearLayout nav=new LinearLayout(this);nav.setGravity(Gravity.CENTER_VERTICAL);
        Button previous=new Button(this);previous.setText(getString(R.string.flow_agent_result_previous_page));
        TextView pageLabel=text("",13,SECONDARY_TEXT);pageLabel.setGravity(Gravity.CENTER);
        Button next=new Button(this);next.setText(getString(R.string.flow_agent_result_next_page));
        nav.addView(previous,new LinearLayout.LayoutParams(0,-2,1));
        nav.addView(pageLabel,new LinearLayout.LayoutParams(0,-2,2));
        nav.addView(next,new LinearLayout.LayoutParams(0,-2,1));root.addView(nav);
        PaperBitmapViewport paperView=new PaperBitmapViewport(this);
        paperView.setContentDescription(getString(R.string.flow_agent_result_preview_title));
        LinearLayout viewportControls=addPaperViewportControls(root,paperView);
        setPaperViewportControlsEnabled(viewportControls,false);
        paperView.setEnabled(false);
        root.addView(paperView,new LinearLayout.LayoutParams(-1,0,1f));
        FrameLayout host=new FrameLayout(this);host.setVisibility(View.VISIBLE);host.setAlpha(0.01f);
        host.setClipChildren(false);host.setClipToPadding(false);
        host.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        root.addView(host,new LinearLayout.LayoutParams(1,1));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(getString(R.string.flow_agent_result_preview_title))
                .setView(root).setNegativeButton(getString(R.string.core_cancel),null)
                .setNeutralButton(getString(R.string.flow_agent_result_choose_page),(d,w)->{}).create();
        final int[] shownPage={candidate.firstPageIndex};
        final int[] previewRenderSerial={0};
        final boolean[] ready={false};
        final NoteCanvasView.PdfExportSnapshot[] snapshot={null};
        final NoteCanvasView.AgentPreviewHandle[] prepHandle={null};
        Runnable renderShownPage=()->{
            NoteCanvasView.PdfExportSnapshot snap=snapshot[0];
            if(snap==null||generation!=agentResultPreviewGeneration)return;
            ready[0]=false;
            if(dialog.isShowing())dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            setPaperViewportControlsEnabled(viewportControls,false);paperView.setEnabled(false);
            final int request=++previewRenderSerial[0];
            previous.setEnabled(false);next.setEnabled(false);
            pageLabel.setText(getString(R.string.flow_agent_result_page_of,
                    shownPage[0]+1,snap.getPageCount()));
            snap.renderPageWithTextAsync(shownPage[0],1200,host,new NoteCanvasView.PdfExportSnapshot.PageCallback(){
                public void onRendered(Bitmap bitmap){
                    if(generation!=agentResultPreviewGeneration||request!=previewRenderSerial[0]||!dialog.isShowing()){bitmap.recycle();return;}
                    replaceAgentPreviewBitmap(paperView,bitmap,shownPage[0],snap.getPageWidth(),snap.getPageHeight());
                    setPaperViewportControlsEnabled(viewportControls,paperView.isReadyForInteraction());
                    ready[0]=candidate.previewLayoutStable;
                    previous.setEnabled(shownPage[0]>candidate.firstPageIndex);
                    next.setEnabled(shownPage[0]<candidate.lastPageIndex);
                    if(dialog.isShowing())dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(ready[0]);
                }
                public void onFailure(Exception error){if(generation==agentResultPreviewGeneration){
                    ready[0]=false;previous.setEnabled(false);next.setEnabled(false);
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    status.setText(getString(R.string.flow_agent_result_page_render_failed));}}
            });
        };
        previous.setOnClickListener(v->{if(shownPage[0]>candidate.firstPageIndex){shownPage[0]--;renderShownPage.run();}});
        next.setOnClickListener(v->{if(shownPage[0]<candidate.lastPageIndex){shownPage[0]++;renderShownPage.run();}});
        dialog.setOnDismissListener(d->{if(generation==agentResultPreviewGeneration)agentResultPreviewGeneration++;
            if(prepHandle[0]!=null)prepHandle[0].cancel();
            if(activeAgentPreviewPreparation==prepHandle[0])activeAgentPreviewPreparation=null;
            if(activeAgentPreviewSnapshot==snapshot[0])activeAgentPreviewSnapshot=null;
            if(snapshot[0]!=null)snapshot[0].close();
            if(activeAgentPreviewDialog==dialog)activeAgentPreviewDialog=null;
            if(activeAgentPreviewHost==host){if(host.getParent() instanceof ViewGroup)((ViewGroup)host.getParent()).removeView(host);activeAgentPreviewHost=null;}
            releaseAgentPreviewBitmap(paperView);});
        dialog.setButton(AlertDialog.BUTTON_POSITIVE,getString(R.string.flow_agent_result_append_confirm),(d,w)->{});
        dialog.show();sizePaperViewportDialog(dialog,root);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
            dialog.dismiss();showAgentPointPicker(task,targetNoteId,provenance);
        });
        activeAgentPreviewDialog=dialog;activeAgentPreviewHost=host;
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!ready[0]||candidate.previewLayoutStable!=true)return;
            AgentTaskStore.Task latest=agentResultTaskStore().get(task.clientTaskId);
            if(!sameAgentResultTask(task,latest)||!agentResultTargetRevisionCurrent(targetNoteId,
                    capturedDocumentRevision,capturedSession,capturedLineage,capturedGroupRevision,
                    capturedGroupDigest,capturedLegacySha)){
                Toast.makeText(this,getString(R.string.flow_agent_result_target_changed),Toast.LENGTH_LONG).show();return;
            }
            final NoteCanvasView.AgentResultAppendCandidate confirmed;
            try {
                confirmed=canvasView.prepareAgentResultAppend(targetNoteId,currentNoteTitle,
                        latest.output,provenance,placement);
                if(confirmed.alreadyApplied){Toast.makeText(this,getString(R.string.flow_agent_result_already_added),Toast.LENGTH_LONG).show();return;}
            } catch(Exception invalidated) {
                status.setText(safeAgentPlacementError(invalidated));return;
            }
            ready[0]=false;dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            status.setText(getString(R.string.flow_agent_result_rechecking));
            prepHandle[0]=canvasView.prepareAgentResultPreviewAsync(confirmed,host,
                    new NoteCanvasView.AgentPreviewPreparationCallback(){
                        public void onReady(NoteCanvasView.AgentResultAppendCandidate measured,
                                            NoteCanvasView.PdfExportSnapshot checkSnapshot){
                            checkSnapshot.close();
                            prepHandle[0]=null;activeAgentPreviewPreparation=null;
                            if(generation!=agentResultPreviewGeneration||!dialog.isShowing())return;
                            AgentTaskStore.Task latestAgain=agentResultTaskStore().get(task.clientTaskId);
                            if(!sameAgentResultTask(task,latestAgain)||!agentResultTargetRevisionCurrent(
                                    targetNoteId,capturedDocumentRevision,capturedSession,capturedLineage,
                                    capturedGroupRevision,capturedGroupDigest,capturedLegacySha)){
                                status.setText(getString(R.string.flow_agent_result_target_changed));return;
                            }
                            if(!sameAgentPlacementGeometry(candidate,measured)){
                                status.setText(getString(R.string.flow_agent_result_preview_changed));return;
                            }
                            dialog.dismiss();
                            startAgentResultAppend(latestAgain,measured,targetNoteId,capturedDocumentRevision,
                                    capturedSession,capturedLineage,capturedGroupRevision,
                                    capturedGroupDigest,capturedLegacySha);
                        }
                        public void onFailure(Exception error){
                            prepHandle[0]=null;activeAgentPreviewPreparation=null;
                            if(generation!=agentResultPreviewGeneration||!dialog.isShowing())return;
                            status.setText(safeAgentPlacementError(error));
                        }
                    });
            activeAgentPreviewPreparation=prepHandle[0];
        });
        prepHandle[0]=canvasView.prepareAgentResultPreviewAsync(candidate,host,
                new NoteCanvasView.AgentPreviewPreparationCallback(){
                    public void onReady(NoteCanvasView.AgentResultAppendCandidate stable,
                                       NoteCanvasView.PdfExportSnapshot frozen){
                        if(generation!=agentResultPreviewGeneration||!dialog.isShowing()){
                            frozen.close();return;
                        }
                        prepHandle[0]=null;activeAgentPreviewPreparation=null;
                        snapshot[0]=frozen;activeAgentPreviewSnapshot=frozen;
                        status.setText(getString(R.string.flow_agent_result_preview_ready,
                                stable.firstPageIndex+1,stable.lastPageIndex+1));
                        ready[0]=false;dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                        renderShownPage.run();
                    }
                    public void onFailure(Exception error){
                        prepHandle[0]=null;activeAgentPreviewPreparation=null;
                        if(generation!=agentResultPreviewGeneration||!dialog.isShowing())return;
                        ready[0]=false;status.setText(safeAgentPlacementError(error));
                    }
                });
        activeAgentPreviewPreparation=prepHandle[0];
    }

    private boolean agentResultTargetRevisionCurrent(String noteId,long expectedRevision,long expectedSession,
            String lineage,String groupRevision,String groupDigest,String legacySha) {
        return editorVisible&&restoreCompleted&&canvasView!=null&&noteId.equals(currentNoteId)
                &&editorSessionGeneration==expectedSession&&documentRevision==expectedRevision
                &&!saveInFlight&&documentRevision==lastSavedRevision
                &&same(lineage,currentGroupLineage)&&same(groupRevision,currentGroupRevision)
                &&same(groupDigest,currentGroupDigest)&&same(legacySha,currentLegacyBodySha256);
    }

    private static boolean sameAgentPlacementGeometry(
            NoteCanvasView.AgentResultAppendCandidate expected,
            NoteCanvasView.AgentResultAppendCandidate actual) {
        if(expected==null||actual==null||!actual.previewLayoutStable
                ||!same(expected.flowId,actual.flowId)
                ||expected.firstPageIndex!=actual.firstPageIndex
                ||expected.lastPageIndex!=actual.lastPageIndex
                ||expected.layouts.size()!=actual.layouts.size()
                ||expected.document.optInt("pageCount",-1)!=actual.document.optInt("pageCount",-2)
                ||expected.placement.mode!=actual.placement.mode
                ||expected.placement.pageIndex!=actual.placement.pageIndex
                ||Math.abs(expected.placement.xInPage-actual.placement.xInPage)>0.01d
                ||Math.abs(expected.placement.yInPage-actual.placement.yInPage)>0.01d
                ||Math.abs(expected.placement.width-actual.placement.width)>0.01d)return false;
        for(int i=0;i<expected.layouts.size();i++) {
            NoteCanvasView.TextFragmentLayout a=expected.layouts.get(i),b=actual.layouts.get(i);
            if(a.pageIndex!=b.pageIndex||Math.abs(a.x-b.x)>0.5f||Math.abs(a.y-b.y)>0.5f
                    ||Math.abs(a.width-b.width)>0.5f||Math.abs(a.height-b.height)>1f
                    ||!same(a.source,b.source))return false;
        }
        return true;
    }

    private String safeAgentPlacementError(Exception error) {
        String message=error==null?"":error.getMessage();
        if(message==null||message.trim().isEmpty())return getString(R.string.flow_agent_result_prepare_failed);
        return message;
    }

    private LinearLayout addPaperViewportControls(LinearLayout root,PaperBitmapViewport paperView) {
        LinearLayout controls=new LinearLayout(this);controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        addPaperViewportButton(controls,R.string.paper_view_fit_page_short,
                R.string.paper_view_fit_page,paperView::fitPage);
        addPaperViewportButton(controls,R.string.paper_view_fit_width_short,
                R.string.paper_view_fit_width,paperView::fitWidth);
        addPaperViewportButton(controls,"−",R.string.paper_view_zoom_out,paperView::zoomOut);
        addPaperViewportButton(controls,"+",R.string.paper_view_zoom_in,paperView::zoomIn);
        root.addView(controls,new LinearLayout.LayoutParams(-1,dp(42)));
        return controls;
    }

    private void setPaperViewportControlsEnabled(LinearLayout controls,boolean enabled){
        if(controls==null)return;
        for(int i=0;i<controls.getChildCount();i++)controls.getChildAt(i).setEnabled(enabled);
    }

    private void sizePaperViewportDialog(AlertDialog dialog,View root){
        if(dialog==null||dialog.getWindow()==null)return;
        Rect available=new Rect();getWindow().getDecorView().getWindowVisibleDisplayFrame(available);
        int height=Math.max(dp(1),available.height());
        ViewGroup.LayoutParams rootParams=root.getLayoutParams();
        if(rootParams==null)rootParams=new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        rootParams.width=ViewGroup.LayoutParams.MATCH_PARENT;
        rootParams.height=Math.max(dp(1),height-dp(132));
        root.setLayoutParams(rootParams);
        dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,height);
        root.requestLayout();
    }

    private void addPaperViewportButton(LinearLayout row,int label,int description,Runnable action) {
        addPaperViewportButton(row,getString(label),description,action);
    }

    private void addPaperViewportButton(LinearLayout row,String visibleLabel,int description,Runnable action) {
        Button button=new Button(this);button.setText(visibleLabel);button.setContentDescription(getString(description));
        button.setMinHeight(dp(38));button.setPadding(dp(4),0,dp(4),0);
        button.setOnClickListener(v->action.run());
        row.addView(button,new LinearLayout.LayoutParams(0,-1,1f));
    }

    private void replaceAgentPreviewBitmap(PaperBitmapViewport view,Bitmap bitmap,int page,
                                            float paperWidth,float paperHeight) {
        Bitmap old=activeAgentPreviewBitmap;
        view.setPaper(page,paperWidth,paperHeight,bitmap);
        activeAgentPreviewBitmap=bitmap;activeAgentPreviewViewport=view;
        if(old!=null&&old!=bitmap&&!old.isRecycled())old.recycle();
    }

    private void replaceAgentPreviewBitmap(ImageView view,Bitmap bitmap) {
        releaseAgentPreviewBitmap(view);
        view.setImageBitmap(bitmap);
        activeAgentPreviewBitmap=bitmap;
    }

    private void releaseAgentPreviewBitmap(PaperBitmapViewport view) {
        Bitmap old=activeAgentPreviewBitmap;activeAgentPreviewBitmap=null;
        if(view!=null)view.clearPaper();
        if(activeAgentPreviewViewport==view)activeAgentPreviewViewport=null;
        if(old!=null&&!old.isRecycled())old.recycle();
    }

    private void releaseAgentPreviewBitmap(ImageView view) {
        Bitmap old=activeAgentPreviewBitmap;activeAgentPreviewBitmap=null;
        if(view!=null)view.setImageDrawable(null);
        if(old!=null&&!old.isRecycled())old.recycle();
    }

    private void cancelAgentResultPreview() {
        agentResultPreviewGeneration++;
        if(activeAgentPreviewPreparation!=null){activeAgentPreviewPreparation.cancel();activeAgentPreviewPreparation=null;}
        if(activeAgentPreviewSnapshot!=null){activeAgentPreviewSnapshot.close();activeAgentPreviewSnapshot=null;}
        if(activeAgentPreviewViewport!=null)activeAgentPreviewViewport.clearPaper();
        activeAgentPreviewViewport=null;
        if(activeAgentPreviewBitmap!=null&&!activeAgentPreviewBitmap.isRecycled())activeAgentPreviewBitmap.recycle();
        activeAgentPreviewBitmap=null;
        if(activeAgentPreviewDialog!=null&&activeAgentPreviewDialog.isShowing())activeAgentPreviewDialog.dismiss();
        activeAgentPreviewDialog=null;activeAgentPreviewHost=null;
    }

    private static boolean sameAgentResultTask(AgentTaskStore.Task expected,AgentTaskStore.Task actual) {
        return expected!=null&&actual!=null&&actual.status==AgentTaskStore.Status.COMPLETED
                &&same(expected.clientTaskId,actual.clientTaskId)&&same(expected.connectionId,actual.connectionId)
                &&expected.connectionRevision==actual.connectionRevision&&same(expected.origin,actual.origin)
                &&same(expected.credentialRef,actual.credentialRef)&&expected.transport==actual.transport
                &&expected.kind==actual.kind&&same(expected.noteId,actual.noteId)
                &&expected.noteRevision==actual.noteRevision&&same(expected.output,actual.output)
                &&same(expected.submissionSha256,actual.submissionSha256)
                &&same(expected.remoteTaskId,actual.remoteTaskId)
                &&same(expected.instanceId,actual.instanceId)&&same(expected.bridgeId,actual.bridgeId);
    }

    private void startAgentResultAppend(AgentTaskStore.Task task,
            NoteCanvasView.AgentResultAppendCandidate candidate,String noteId,
            long expectedDocumentRevision,long expectedSession,String lineage,String groupRevision,
            String groupDigest,String legacySha) {
        if(agentResultAppendInFlight)return;
        agentResultAppendInFlight=true;saveInFlight=true;inFlightDocumentRevision=expectedDocumentRevision;
        long operation=++agentResultAppendSerial;canvasView.setEnabled(false);
        ProgressDialog progress=new ProgressDialog(this);progress.setMessage(getString(R.string.flow_agent_result_saving));
        progress.setCancelable(false);progress.setCanceledOnTouchOutside(false);progress.show();
        final String json;
        final String noteTitle=currentNoteTitle;
        try{json=NoteJsonCodec.stringify(candidate.document);}
        catch(Exception error){progress.dismiss();finishAgentResultAppendUi(operation,noteId,expectedSession,false,
                null,null,null,null,null);return;}
        storageExecutor.execute(()->{
            com.padnote.android.streaming.StreamingGroupStore.Snapshot savedGroup=null;
            NoteStore.VersionedSaveResult savedLegacy=null;
            Exception failure=null;
            try{
                AgentTaskStore.Task latest=agentResultTaskStore().get(task.clientTaskId);
                if(!sameAgentResultTask(task,latest))throw new java.io.IOException("AGENT_RESULT_TASK_CHANGED");
                if(lineage!=null){
                    if(groupRevision==null||groupDigest==null)throw new java.io.IOException("GROUP_SAVE_BASELINE_REQUIRED");
                    savedGroup=new NoteGroupFacade(this).saveEditorRevision(noteId,groupRevision,groupDigest,noteTitle,json);
                }else{
                    if(legacySha==null)throw new java.io.IOException("LEGACY_NOTE_BASELINE_REQUIRED");
                    savedLegacy=NoteStore.saveLegacyIfBodyMatches(this,noteId,noteTitle,json,legacySha);
                }
            }catch(Exception error){failure=error;}
            final com.padnote.android.streaming.StreamingGroupStore.Snapshot groupResult=savedGroup;
            final NoteStore.VersionedSaveResult legacyResult=savedLegacy;
            final Exception resultFailure=failure;
            runOnUiThread(()->{
                if(!progress.isShowing())return;
                progress.dismiss();
                boolean current=noteId.equals(currentNoteId)&&expectedSession==editorSessionGeneration
                        &&operation==agentResultAppendSerial;
                if(resultFailure!=null){
                    boolean uncertainLegacyRollback="LEGACY_SAVE_ROLLBACK_UNCERTAIN".equals(resultFailure.getMessage());
                    if(current)finishAgentResultAppendUi(operation,noteId,expectedSession,false,null,null,null,null,null);
                    else if(operation==agentResultAppendSerial){agentResultAppendInFlight=false;saveInFlight=false;}
                    if(current){
                        if(uncertainLegacyRollback)saveStatusView.setText(getString(R.string.flow_agent_result_save_uncertain));
                        Toast.makeText(this,getString(uncertainLegacyRollback
                                ? R.string.flow_agent_result_save_uncertain
                                : R.string.flow_agent_result_save_failed),Toast.LENGTH_LONG).show();
                    }
                    return;
                }
                if(!current){
                    if(operation==agentResultAppendSerial){agentResultAppendInFlight=false;saveInFlight=false;}
                    if(editorVisible)Toast.makeText(this,getString(R.string.flow_agent_result_saved_reopen),Toast.LENGTH_LONG).show();return;
                }
                if(groupResult!=null){currentGroupLineage=groupResult.lineage;currentGroupRevision=groupResult.revision;currentGroupDigest=groupResult.digest;}
                if(legacyResult!=null)currentLegacyBodySha256=legacyResult.bodySha256;
                NoteTextBox appended=canvasView.commitAgentResultAppend(candidate);
                if(appended==null){
                    try{canvasView.loadJsonDocument(candidate.document);}catch(Exception reloadFailure){
                        finishAgentResultAppendUi(operation,noteId,expectedSession,false,null,null,null,null,null);
                        restoreCompleted=false;
                        if(canvasView!=null)canvasView.setEnabled(false);
                        saveStatusView.setText(getString(R.string.flow_agent_result_saved_reopen));
                        Toast.makeText(this,getString(R.string.flow_agent_result_saved_reopen),Toast.LENGTH_LONG).show();return;
                    }
                }
                lastSavedRevision=documentRevision;pendingUnsavedJson=null;saveQueued=false;
                finishAgentResultAppendUi(operation,noteId,expectedSession,true,groupResult,legacyResult,
                        groupResult==null?lineage:groupResult.lineage,
                        groupResult==null?groupRevision:groupResult.revision,
                        groupResult==null?groupDigest:groupResult.digest);
                canvasView.goToPage(Math.max(0,candidate.document.optInt("pageCount",1)-1));
                Toast.makeText(this,getString(R.string.flow_agent_result_saved),Toast.LENGTH_LONG).show();
            });
        });
    }

    private void finishAgentResultAppendUi(long operation,String noteId,long expectedSession,boolean success,
            com.padnote.android.streaming.StreamingGroupStore.Snapshot group,
            NoteStore.VersionedSaveResult legacy,String lineage,String revision,String digest) {
        if(operation!=agentResultAppendSerial)return;
        agentResultAppendInFlight=false;saveInFlight=false;inFlightDocumentRevision=-1L;
        if(noteId.equals(currentNoteId)&&expectedSession==editorSessionGeneration&&canvasView!=null){
            canvasView.setEnabled(true);
            if(!success){saveStatusView.setText(getString(R.string.tail_save_failed_unsaved_changes_retried_exported));return;}
            if(group!=null){currentGroupLineage=group.lineage;currentGroupRevision=group.revision;currentGroupDigest=group.digest;}
            if(legacy!=null)currentLegacyBodySha256=legacy.bodySha256;
            lastSavedRevision=documentRevision;pendingUnsavedJson=null;
            saveStatusView.setText(getString(R.string.tail_saved_device_ready_reopen));
        }
    }

    private static boolean same(Object left,Object right){return left==null?right==null:left.equals(right);}

    private void showPendingAgentResultAfterRestore(String noteId) {
        if(pendingAgentResultTaskId.isEmpty()||!noteId.equals(pendingAgentResultTargetNoteId))return;
        String taskId=pendingAgentResultTaskId;pendingAgentResultTaskId="";pendingAgentResultTargetNoteId="";
        handler.post(()->showAgentResultPreview(taskId,noteId));
    }

    // Package-private, per-Activity hooks used only by instrumentation tests. They are
    // impossible to activate from an Intent or a release build, so production traffic
    // always keeps the pinned HTTPS transport and streaming artifact verifier.
    void setVideoTaskClientFactoryForTest(AgentTaskClient.Factory factory) {
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0 ||
                factory == null) throw new SecurityException("test only");
        videoTaskClientFactory = factory;
    }

    void setVideoArtifactSourceForTest(AgentArtifactDownloader.Source source) {
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0 ||
                source == null) throw new SecurityException("test only");
        videoAttachmentDownloader = new AgentArtifactDownloader(source);
    }

    void setVideoAttachmentFailureForTest(java.util.function.Consumer<Exception> sink) {
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0 ||
                sink == null) throw new SecurityException("test only");
        videoAttachmentFailureForTest = sink;
    }

    void setVideoPreparedStartForTest(java.util.function.Consumer<Runnable> gate) {
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0)
            throw new SecurityException("test only");
        videoPreparedStartForTest = gate;
    }

    private void showVideoAttachments(NoteStore.Entry source) {
        if(source==null){Toast.makeText(this,getString(R.string.core_video_source_deleted),Toast.LENGTH_LONG).show();return;}
        showVideoAttachments(source.id,source.title,source);
    }

    private void showVideoAttachments(String noteId,String title,NoteStore.Entry source){
        storageExecutor.execute(()->{
            try{
                VideoActionList loaded=readVideoActionList(noteId,title);
                List<VideoAttachmentStore.Attachment> values=loaded.values;
                runOnUiThread(()->{
                    if(values.isEmpty()){new AlertDialog.Builder(this).setTitle(R.string.core_video_attached_title)
                            .setMessage(R.string.core_video_attached_empty)
                            .setNegativeButton(getString(R.string.core_close),null).show();return;}
                    String[] labels=new String[values.size()];for(int i=0;i<labels.length;i++){
                        VideoAttachmentStore.Attachment a=values.get(i);boolean stale=VideoAttachmentStore.isSourceStale(source,a);
                        labels[i]=a.name+" · "+(source==null?getString(R.string.core_video_source_deleted):stale?getString(R.string.core_video_source_updated):getString(R.string.core_video_revision,a.sourceRevision))+" · "+formatBytes(a.sizeBytes);}
                    ChoiceRows.builder(this).setTitle((source==null?getString(R.string.core_video_source_deleted)+" · ":title+" · ")+getString(R.string.core_video_attached_title)+" ("+getString(R.string.core_offline)+")")
                            .setAdapter(ChoiceRows.adapter(this, labels),(d,w)->showAttachedVideoActions(new VideoActionSelection(loaded.base,values.get(w))))
                            .setNegativeButton(getString(R.string.core_close),null).show();
                });
            }catch(Exception error){runOnUiThread(()->Toast.makeText(this,getString(R.string.core_video_verify_no_change),Toast.LENGTH_LONG).show());}
        });
    }

    private void showAttachedVideoActions(VideoActionSelection selection){
        VideoAttachmentStore.Attachment attachment=selection.attachment;
        ChoiceRows.builder(this).setTitle(attachment.name)
                .setAdapter(ChoiceRows.adapter(this, new String[]{getString(R.string.core_video_attachment_menu_play),getString(R.string.core_video_attachment_menu_save),getString(R.string.core_video_attachment_menu_share),getString(R.string.core_video_attachment_menu_remove)}),(d,w)->{
                    if(w==0)playAttachedVideo(selection);
                    else if(w==1||w==2)launchSaveAttachedVideo(selection,w==2);
                    else new AlertDialog.Builder(this).setTitle(R.string.core_video_remove_title)
                            .setMessage(selection.base.grouped
                                    ?getString(R.string.core_video_remove_grouped)
                                    :getString(R.string.core_video_remove_regular))
                            .setNegativeButton(getString(R.string.core_cancel),null).setPositiveButton(R.string.core_remove,(confirm,which)->removeVideoSelection(selection)).show();
                }).show();
    }

    private void playAttachedVideo(VideoActionSelection selection){
        VideoAttachmentStore.Attachment attachment=selection.attachment;
        storageExecutor.execute(()->{
            try{File verified=openVideoSelection(selection);runOnUiThread(()->{
                VideoView player=new VideoView(this);player.setMediaController(new android.widget.MediaController(this));
                AlertDialog dialog=new AlertDialog.Builder(this).setTitle(attachment.name).setView(player)
                        .setPositiveButton(getString(R.string.core_close),null).create();
                showVideoPlayer(player,dialog,()->{});
                player.setVideoURI(android.net.Uri.fromFile(verified));
            });}catch(Exception error){
                java.util.function.Consumer<Exception> testSink=videoAttachmentFailureForTest;
                if(testSink!=null)testSink.accept(error);
                runOnUiThread(()->Toast.makeText(this,getString(R.string.core_video_play_error,safeError(error)),Toast.LENGTH_LONG).show());
            }
        });
    }

    private void launchSaveAttachedVideo(VideoActionSelection selection,boolean share){
        VideoAttachmentStore.Attachment attachment=selection.attachment;
        pendingVideoAttachmentId=attachment.id;pendingVideoAttachmentShare=share;
        pendingVideoAttachmentSelection=selection;
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/mp4");intent.putExtra(Intent.EXTRA_TITLE,safeFileName(attachment.name));
        startActivityForResult(intent,REQUEST_EXPORT_VIDEO_ATTACHMENT);
    }

    private static String formatBytes(long bytes){return bytes>=1024L*1024L?String.format(Locale.CHINA,"%.1f MiB",bytes/(1024f*1024f)):String.format(Locale.CHINA,"%.1f KiB",bytes/1024f);}

    private void startVideoForOriginalNote(NoteStore.Entry source) {
        VaultStore.VaultNote prepared = findPreparedVideoSource(source.id);
        if (prepared == null) {
            new AlertDialog.Builder(this).setTitle(R.string.core_video_unavailable_title)
                    .setMessage(R.string.core_video_unavailable_message)
                    .setNegativeButton(getString(R.string.core_cancel), null)
                    .setPositiveButton(R.string.core_start_organizing, (d, w) -> openNoteThenDigitize(source)).show();
            return;
        }
        showVideoTaskDialog(prepared, source);
    }

    /** Collects the small amount of human intent an explainer Agent cannot infer from notes. */
    private void showVideoTaskDialog(VaultStore.VaultNote note, NoteStore.Entry sourceEntry) {
        if (sourceEntry == null || !sourceEntry.id.equals(note.noteId)) {
            Toast.makeText(this, getString(R.string.core_video_source_task_missing), Toast.LENGTH_LONG).show();
            return;
        }
        LinearLayout body = verticalPanel();
        EditText audience = new EditText(this);
        audience.setHint(getString(R.string.core_video_audience_hint));
        audience.setSingleLine(true);
        audience.setText(R.string.core_video_audience_default);
        body.addView(labeledField(getString(R.string.core_video_audience_label), audience));
        EditText goal = new EditText(this);
        goal.setHint(getString(R.string.core_video_goal_hint));
        goal.setSingleLine(true);
        goal.setText(R.string.core_video_goal_default);
        body.addView(labeledField(getString(R.string.core_video_goal_label), goal));
        EditText duration = new EditText(this);
        duration.setInputType(InputType.TYPE_CLASS_NUMBER);
        duration.setSingleLine(true);
        duration.setText("120");
        body.addView(labeledField(getString(R.string.core_video_duration_label), duration));
        new AlertDialog.Builder(this)
                .setTitle(R.string.core_video_task_title)
                .setMessage(R.string.core_video_task_policy)
                .setView(body)
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setNeutralButton(R.string.core_video_send_computer, (dialog, which) -> {
                    String selectedAudience = audience.getText().toString().trim();
                    String selectedGoal = goal.getText().toString().trim();
                    int selectedDuration = parseVideoDuration(duration.getText().toString());
                    captureVideoBundle(note, sourceEntry, selectedAudience, selectedGoal,
                            selectedDuration, frozen -> {
                                AgentTaskDialogs tasks = newVideoTaskDialogs();
                                tasks.chooseAndSubmitBundle(getString(R.string.core_video_task_request_title,note.title),
                                        getString(R.string.core_video_task_request),
                                        frozen.noteId, frozen.noteRevision, frozen::copyBytes);
                            });
                })
                .setPositiveButton(R.string.core_video_export_bundle, (dialog, which) -> {
                    captureVideoBundle(note, sourceEntry, audience.getText().toString().trim(),
                            goal.getText().toString().trim(),
                            parseVideoDuration(duration.getText().toString()),
                            frozen -> launchCreateVideoTaskDocument(note.title, frozen));
                })
                .show();
    }

    private void captureVideoBundle(VaultStore.VaultNote source, NoteStore.Entry displayedSource,
                                    String audience, String goal, int duration,
                                    Consumer<VideoTaskBundleIO.FrozenBundle> continuation) {
        storageExecutor.execute(() -> {
            try {
                NoteStore.Entry before = findNoteEntry(source.noteId);
                if (before == null) throw new IllegalStateException(getString(R.string.core_video_task_source_missing));
                String markdown = vaultStore.read(source.fileName);
                VideoTaskBundleIO.FrozenBundle frozen = VideoTaskBundleIO.freeze(source.noteId,
                        source.sourceModifiedAt > 0 ? source.sourceModifiedAt : before.updatedAt,
                        source.title, markdown,
                        audience.isEmpty() ? getString(R.string.core_video_audience_default) : audience,
                        goal.isEmpty() ? getString(R.string.core_video_goal_default) : goal,
                        duration, "zh-CN-neutral", 1f);
                String markdownAfterFreeze=vaultStore.read(source.fileName);
                if(!markdown.equals(markdownAfterFreeze))throw new IllegalStateException(
                        "已整理材料在冻结期间发生变化；请重新打开入口确认，不会自动替换快照");
                NoteStore.Entry after = findNoteEntry(source.noteId);
                if (after == null) throw new IllegalStateException("来源笔记在准备期间已删除，未创建任务");
                if (before.updatedAt != after.updatedAt || before.updatedAt != displayedSource.updatedAt) {
                    throw new IllegalStateException("原笔记在准备期间发生变化，请重新打开视频入口；没有自动替换已选材料");
                }
                boolean outdated = source.sourceModifiedAt <= 0 || source.sourceModifiedAt != after.updatedAt;
                runOnUiThread(() -> confirmFrozenVideoBundle(source, after, frozen, outdated, continuation));
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this, getString(R.string.core_video_freeze_error,safeError(error)), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void confirmFrozenVideoBundle(VaultStore.VaultNote source, NoteStore.Entry current,
                                          VideoTaskBundleIO.FrozenBundle frozen, boolean outdated,
                                          Consumer<VideoTaskBundleIO.FrozenBundle> continuation) {
        String revision = getString(R.string.core_video_revision_digest,frozen.noteRevision,frozen.contentSha256);
        LinearLayout preview = verticalPanel();
        preview.addView(text(getString(R.string.core_video_frozen_source,current.title,revision,
                outdated ? "\n\n"+getString(R.string.core_video_frozen_outdated) : ""),
                12, SECONDARY_TEXT), matchWrap());
        TextView contents = text(sourceMarkdownForPreview(frozen), 12, INK_COLOR);
        contents.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.addView(contents, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        preview.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300)));
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(R.string.core_video_frozen_title)
                .setView(preview)
                .setNegativeButton(getString(R.string.core_cancel), null);
        if (outdated) {
            builder.setNeutralButton(R.string.core_video_return_reorganize, (d, w) -> openNoteThenDigitize(current));
            builder.setPositiveButton(R.string.core_video_keep_snapshot, (d, w) -> revalidateFrozenSource(source,current,frozen,continuation));
        } else {
            builder.setPositiveButton(R.string.core_video_confirm_use, (d, w) -> revalidateFrozenSource(source,current,frozen,continuation));
        }
        builder.show();
    }

    private void revalidateFrozenSource(VaultStore.VaultNote prepared,NoteStore.Entry captured,
                                        VideoTaskBundleIO.FrozenBundle frozen,
                                        Consumer<VideoTaskBundleIO.FrozenBundle> continuation){
        storageExecutor.execute(()->{
            try{
                NoteStore.Entry latest=findNoteEntry(captured.id);
                if(latest==null)throw new IllegalStateException("来源笔记已删除，未发送快照");
                VaultStore.VaultNote latestPrepared=findPreparedVideoSource(captured.id);
                if(latestPrepared==null)throw new IllegalStateException("已整理材料已移除，未发送快照");
                boolean changed=latest.updatedAt!=captured.updatedAt||
                        !prepared.fileName.equals(latestPrepared.fileName)||
                        !frozen.markdownPreview().equals(vaultStore.read(latestPrepared.fileName));
                runOnUiThread(()->{
                    if(changed)new AlertDialog.Builder(this).setTitle(R.string.core_video_source_changed_title)
                            .setMessage(R.string.core_video_source_changed_message)
                            .setNegativeButton(getString(R.string.core_cancel),null)
                            .setNeutralButton(R.string.core_video_return_note,(d,w)->openNoteThenDigitize(latest))
                            .setPositiveButton(R.string.core_video_use_old_snapshot,(d,w)->continuation.accept(frozen)).show();
                    else continuation.accept(frozen);
                });
            }catch(Exception error){runOnUiThread(()->Toast.makeText(this,getString(R.string.core_video_source_verify_error,safeError(error)),Toast.LENGTH_LONG).show());}
        });
    }

    private String sourceMarkdownForPreview(VideoTaskBundleIO.FrozenBundle frozen) {
        // FrozenBundle intentionally keeps the source text alongside the immutable ZIP.
        return frozen.markdownPreview();
    }

    private void showAgentConnectionDialog() {
        new AgentConnectionDialogs(this, agentConnectionStore, aiExecutor,
                () -> {
                    refreshBookshelf();
                    runOnUiThread(this::updateDshSelectionActionVisibility);
                }, this::launchAgentPairingQr,
                this::launchCreateAgentArtifactDocument, this::newVideoTaskDialogs).show();
    }

    private void launchAgentPairingQr() {
        new IntentIntegrator(this).setDesiredBarcodeFormats(
                        java.util.Collections.singletonList(IntentIntegrator.QR_CODE))
                .setPrompt(getString(R.string.core_agent_qr_scan_prompt))
                .setBeepEnabled(false).setOrientationLocked(false).initiateScan();
    }

    private void launchCreateAgentArtifactDocument(AgentTaskStore.Task task,
                                                   AgentTaskStore.Artifact artifact) {
        if ("video/mp4".equals(artifact.mediaType)) {
            ChoiceRows.builder(this).setTitle(artifact.name)
                    .setAdapter(ChoiceRows.adapter(this, new String[]{getString(R.string.core_agent_video_play), getString(R.string.core_agent_save_file),
                            getString(R.string.core_agent_save_share), getString(R.string.core_agent_attach_source)}), (dialog, which) -> {
                        if (which == 0) playAgentVideo(task, artifact);
                        else if(which==3) attachAgentArtifact(task,artifact);
                        else launchAgentArtifactSave(task, artifact, which == 2);
                    }).show();
            return;
        }
        launchAgentArtifactSave(task, artifact, false);
    }

    private void attachAgentArtifact(AgentTaskStore.Task task,AgentTaskStore.Artifact artifact) {
        if(task.noteId==null||task.noteId.isEmpty()){Toast.makeText(this,getString(R.string.core_video_task_without_note),Toast.LENGTH_LONG).show();return;}
        storageExecutor.execute(()->{
            try{
                NoteStore.Entry source=findNoteEntry(task.noteId);
                if(source==null)throw new java.io.IOException("VIDEO_NOTE_NOT_FOUND");
                VideoActionBase base=captureVideoActionBase(task.noteId,source.title);
                runOnUiThread(()->confirmAgentArtifactAttach(task,artifact,base));
            }catch(Exception error){
                runOnUiThread(()->Toast.makeText(this,getString(R.string.core_video_source_verify_no_change),Toast.LENGTH_LONG).show());
            }
        });
    }

    private void downloadAndAttachAgentArtifact(AgentTaskStore.Task task,AgentTaskStore.Artifact artifact,
            VideoActionBase base){
        aiExecutor.execute(()->{
            File temporary=null;VideoAttachmentStore.Attachment metadata=null;
            PendingVideoArtifactStore pendingStore=null;PendingVideoArtifactStore.Entry operation=null;
            boolean reservedApi=android.os.Build.VERSION.SDK_INT>=27,committed=false;
            try{
                AgentConnectionStore.Config connection=agentConnectionStore.get(task.connectionId);
                if(!task.matches(connection))throw new IllegalStateException("CONNECTION_IDENTITY_CHANGED");
                String bundleSha=new JSONObject(task.submissionJson).optString("bundle_sha256","");
                if(!bundleSha.matches("[a-fA-F0-9]{64}")||!task.submissionSha256.matches("[a-fA-F0-9]{64}"))
                    throw new IllegalStateException("TASK_SOURCE_DIGEST_INVALID");
                metadata=createTaskVideoAttachment(task,artifact,connection,bundleSha);
                File downloadDirectory;
                if(reservedApi){
                    pendingStore=new PendingVideoArtifactStore(this);
                    operation=pendingStore.reserve(metadata,base.grouped?base.lineage:null,
                            base.grouped?base.revision:null,base.grouped?base.digest:null);
                    downloadDirectory=pendingStore.downloadDirectory(operation);
                }else downloadDirectory=videoAttachmentStore.downloadStagingDirectory();
                temporary=videoAttachmentDownloader.download(task,connection,artifact,
                        downloadDirectory);
                if(operation!=null){operation=pendingStore.complete(operation,temporary);temporary=null;}
                File verifiedSource=operation==null?temporary:operation.videoFile;
                if(base.grouped){
                    verifyVideoBaseLineage(base);
                    com.padnote.android.streaming.LegacyFileCapture.Result verified=
                            com.padnote.android.streaming.LegacyFileCapture.inspect(this,verifiedSource,
                                    com.padnote.android.streaming.StreamingGroupStore.VIDEO_MAX);
                    com.padnote.android.streaming.StreamingGroupStore.Snapshot published=
                            new NoteGroupFacade(this).attachVideoRevision(base.noteId,base.revision,base.digest,
                                    metadata,verified);
                    if(!base.lineage.equals(published.lineage)||!snapshotHasExactVideo(published,metadata))
                        throw new java.io.IOException("VIDEO_PUBLISH_UNCONFIRMED");
                }else{
                    if(operation==null){
                        videoAttachmentStore.attach(task.noteId,task.noteRevision,bundleSha,task.submissionSha256,
                                task.clientTaskId,task.remoteTaskId,task.connectionId,task.connectionRevision,
                                task.kind.name(),task.transport.name(),task.bridgeId,task.instanceId,connection.certSha256,
                                artifact.id,artifact.name,artifact.mediaType,artifact.sizeBytes,artifact.sha256,verifiedSource);
                    }else{
                        VideoAttachmentStore.Attachment saved=videoAttachmentStore.attach(metadata,verifiedSource);
                        if(!PendingVideoArtifactStore.sameAttachment(saved,metadata))throw new java.io.IOException("VIDEO_PUBLISH_UNCONFIRMED");
                    }
                }
                committed=true;
                String success=getString(R.string.core_video_attach_success,metadata.name);
                if(operation!=null){
                    try{pendingStore.remove(operation);}
                    catch(Exception cleanup){success=getString(R.string.core_video_attach_success_cleanup);}
                }
                String shown=success;runOnUiThread(()->Toast.makeText(this,shown,Toast.LENGTH_LONG).show());
            }catch(Exception error){
                java.util.function.Consumer<Exception> testSink=videoAttachmentFailureForTest;
                if(testSink!=null)testSink.accept(error);
                boolean durable=false,payloadAvailable=false,alreadyPublished=false,pendingCleared=false;
                if(reservedApi&&pendingStore!=null&&metadata!=null){
                    try{
                        if(operation==null)operation=pendingStore.findOperation(metadata.id);
                        if(operation!=null){
                            operation=pendingStore.refresh(operation);payloadAvailable=operation.available;
                            durable=operation.durable;
                            if(operation.available&&operation.durable){
                                try{alreadyPublished=videoAlreadyPublished(metadata.noteId,
                                        base.grouped?base.lineage:null,metadata);}
                                catch(Exception unresolved){alreadyPublished=false;}
                                if(alreadyPublished){
                                    try{pendingStore.remove(operation);pendingCleared=true;}catch(Exception ignored){}
                                }else durable=true;
                            }else if(!operation.available){
                                try{pendingStore.cancelIncomplete(operation);operation=null;}
                                catch(Exception cleanup){durable=operation.durable;}
                            }
                        }
                    }catch(Exception preserveFailure){
                        durable=operation!=null&&operation.durable;
                        payloadAvailable=operation!=null&&operation.available;
                    }
                }
                final String message;
                if(alreadyPublished)message=pendingCleared?getString(R.string.core_pending_link_confirmed_repeat):
                        getString(R.string.core_pending_link_cleanup_failed);
                else if(durable&&payloadAvailable)message=getString(R.string.core_pending_verified_message);
                else if(payloadAvailable)message=getString(R.string.core_pending_durable_message);
                else if(durable||temporary!=null||reservedApi)message=getString(R.string.core_pending_unverified_message);
                else message=getString(R.string.core_pending_verify_error);
                final String shown=message;
                runOnUiThread(()->Toast.makeText(this,shown,Toast.LENGTH_LONG).show());
            }finally{
                if(temporary!=null&&operation==null)temporary.delete();
            }
        });
    }

    private void confirmAgentArtifactAttach(AgentTaskStore.Task task,AgentTaskStore.Artifact artifact,
            VideoActionBase base){
        String version=base.grouped?getString(R.string.core_video_current_revision,
                base.revision.substring(0,Math.min(12,base.revision.length()))):
                getString(R.string.core_video_current_local_note);
        String failureOutcome=android.os.Build.VERSION.SDK_INT>=27
                ?getString(R.string.core_video_attach_confirm_grouped_note_changed)
                :getString(R.string.core_video_attach_confirm_local_note_changed);
        new AlertDialog.Builder(this).setTitle(R.string.core_video_attach_confirm_title)
                .setMessage(getString(R.string.core_video_attach_confirm_message,
                        artifact.name,base.title,version,failureOutcome))
                .setNegativeButton(getString(R.string.core_cancel),null)
                .setPositiveButton(R.string.core_video_attach_confirm_button,(dialog,which)->downloadAndAttachAgentArtifact(task,artifact,base)).show();
    }

    private void launchAgentArtifactSave(AgentTaskStore.Task task, AgentTaskStore.Artifact artifact,
                                        boolean shareAfterSave) {
        pendingAgentArtifactTaskId = task.clientTaskId;
        pendingAgentArtifactId = artifact.id;
        pendingAgentArtifactShareAfterSave = shareAfterSave;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(artifact.mediaType == null || artifact.mediaType.isEmpty()
                ? "application/octet-stream" : artifact.mediaType);
        intent.putExtra(Intent.EXTRA_TITLE, safeFileName(artifact.name));
        startActivityForResult(intent, REQUEST_EXPORT_AGENT_ARTIFACT);
    }

    private void playAgentVideo(AgentTaskStore.Task task, AgentTaskStore.Artifact artifact) {
        aiExecutor.execute(() -> {
            File verified = null;
            try {
                AgentConnectionStore.Config connection = agentConnectionStore.get(task.connectionId);
                verified = new AgentArtifactDownloader().download(task, connection, artifact,
                        new File(getCacheDir(), "agent-artifacts"));
                File ready = verified;
                runOnUiThread(() -> {
                    VideoView player = new VideoView(this);
                    player.setMediaController(new android.widget.MediaController(this));
                    AlertDialog dialog = new AlertDialog.Builder(this).setTitle(artifact.name)
                            .setView(player).setPositiveButton(getString(R.string.core_close), null).create();
                    showVideoPlayer(player,dialog,ready::delete);
                    player.setVideoURI(android.net.Uri.fromFile(ready));
                });
            } catch (Exception error) {
                if (verified != null) verified.delete();
                runOnUiThread(() -> Toast.makeText(this, getString(R.string.core_video_attachment_download_error, safeError(error)),
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showVideoPlayer(VideoView player,AlertDialog dialog,Runnable dismissCleanup) {
        dialog.setOnDismissListener(ignored->{
            player.setOnPreparedListener(null);
            player.setOnErrorListener(null);
            player.stopPlayback();
            dismissCleanup.run();
        });
        player.setOnPreparedListener(media->{
            Runnable startIfCurrent=()->{
                if(!isFinishing()&&!isDestroyed()&&dialog.isShowing())player.start();
                else player.stopPlayback();
            };
            java.util.function.Consumer<Runnable> testGate=videoPreparedStartForTest;
            if(testGate!=null&&(getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0)
                testGate.accept(startIfCurrent);
            else startIfCurrent.run();
        });
        player.setOnErrorListener((media,what,extra)->{
            if(dialog.isShowing()&&!isFinishing()&&!isDestroyed())
                Toast.makeText(this,getString(R.string.core_video_decode_failed),Toast.LENGTH_LONG).show();
            return true;
        });
        dialog.show();
    }

    private LinearLayout labeledSpinner(String label, Spinner spinner) {
        LinearLayout group = verticalPanel();
        group.addView(text(label, 12, SECONDARY_TEXT));
        group.addView(spinner, matchWrap());
        LinearLayout.LayoutParams params = matchWrap();
        params.bottomMargin = dp(10);
        group.setLayoutParams(params);
        return group;
    }

    private int parseVideoDuration(String value) {
        try {
            return Math.max(30, Math.min(900, Integer.parseInt(value.trim())));
        } catch (NumberFormatException ignored) {
            return 120;
        }
    }

    private void launchCreateVideoTaskDocument(String title,VideoTaskBundleIO.FrozenBundle frozen) {
        pendingVideoTaskBundle=frozen;pendingVideoTaskTitle=title;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, safeFileName(title) + ".padnote-video.zip");
        startActivityForResult(intent, REQUEST_EXPORT_VIDEO_TASK);
    }

    private View createNoteCard(NoteStore.Entry entry) {
        LinearLayout card = cardSurface(20f, 20);
        applyPressFeedback(card, 20f);
        card.setClickable(true);
        card.setFocusable(true);
        card.setContentDescription(getString(R.string.core_note_card_open_desc, entry.title));
        card.setOnClickListener(view -> openNote(entry));
        card.setOnLongClickListener(view -> {
            showNoteMoreMenu(entry);
            return true;
        });

        Bitmap cover = lastShelfCovers.get(entry.id);
        FrameLayout coverSlot = new FrameLayout(this);
        coverSlot.setContentDescription(getString(R.string.core_note_cover_slot));
        shelfCoverSlots.put(entry.id, coverSlot);
        if (cover != null) {
            ImageView image = new ImageView(this);
            image.setImageBitmap(cover);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setContentDescription(getString(R.string.core_note_cover_alt));
            coverSlot.addView(image, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            coverSlot.setBackground(roundedBackground(Color.rgb(244,241,232), Color.TRANSPARENT, 12));
        }
        LinearLayout.LayoutParams plateParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(126));
        plateParams.setMargins(0, 0, 0, dp(16));
        card.addView(coverSlot, plateParams);

        TextView title = text(entry.title, 17, INK_COLOR);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setMaxLines(2);
        card.addView(title);
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        String date = java.text.DateFormat.getDateTimeInstance(
                java.text.DateFormat.SHORT, java.text.DateFormat.SHORT, locale)
                .format(new Date(entry.updatedAt));
        TextView meta = text(getString(R.string.core_note_card_meta,
                entry.pageCount, entry.strokeCount, date), 12, SECONDARY_TEXT);
        meta.setPadding(0, dp(4), 0, 0);
        card.addView(meta);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.BOTTOM);
        Button open = pillButton(getString(R.string.core_vault_open_action), BUTTON_TONAL);
        open.setOnClickListener(view -> openNote(entry));
        actions.addView(open, new LinearLayout.LayoutParams(0, dp(48), 1f));
        Button more = pillButton("⋮", BUTTON_QUIET);
        more.setTextSize(16);
        more.setContentDescription(getString(R.string.core_note_card_more_desc));
        more.setOnClickListener(view -> showNoteMoreMenu(entry));
        LinearLayout.LayoutParams moreParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        moreParams.leftMargin = dp(8);
        actions.addView(more, moreParams);
        LinearLayout.LayoutParams actionsParams = matchWrap();
        actionsParams.topMargin = dp(16);
        card.addView(actions, actionsParams);
        return card;
    }

    /**
     * Asks for a title and the paper to use.
     *
     * <p>Paper is chosen here and not afterwards: strokes are stored in world
     * coordinates and never reflow, so changing the page ratio later would move
     * existing ink relative to its page while text re-paginated independently.
     */
    /**
     * Preset-cover chooser shared by the note more-menu and the new-note
     * dialog. A null {@code noteId} means the note does not exist yet; the
     * chosen bitmap is parked on {@link #pendingNewNoteCover} instead.
     */
    private void showCoverPicker(String noteId) {
        pendingCoverNoteId=noteId;pendingCoverGroupRevision=null;pendingCoverGroupDigest=null;
        if(noteId!=null)try{com.padnote.android.streaming.StreamingGroupStore.Snapshot base=new NoteGroupFacade(this).openGroup(noteId);
            if(base!=null){pendingCoverGroupRevision=base.revision;pendingCoverGroupDigest=base.digest;}}
        catch(Exception error){Toast.makeText(this,getString(R.string.cover_target_version_error),Toast.LENGTH_LONG).show();return;}
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24), dp(14), dp(24), dp(6));

        body.addView(sectionCaption(getString(R.string.cover_builtin_section)));
        body.addView(horizontalThumbStrip(CoverStore.builtinPresets(), noteId),
                matchWrap());

        List<CoverStore.Preset> userPresets = CoverStore.userPresets(this);
        if (!userPresets.isEmpty()) {
            TextView userLabel = sectionCaption(getString(R.string.cover_user_presets_section));
            userLabel.setPadding(0, dp(14), 0, 0);
            body.addView(userLabel);
            body.addView(horizontalThumbStrip(userPresets, noteId), matchWrap());
        }

        Button importButton = pillButton(getString(R.string.cover_import_button), BUTTON_TONAL);
        importButton.setOnClickListener(view -> launchImportCover(noteId));
        LinearLayout.LayoutParams importParams = matchWrap();
        importParams.topMargin = dp(16);
        body.addView(importButton, importParams);
        if (noteId == null) {
            TextView hint = text(getString(R.string.cover_import_hint),
                    11, FAINT_TEXT);
            hint.setPadding(0, dp(8), 0, 0);
            body.addView(hint);
        }

        android.app.Dialog dialog = new AlertDialog.Builder(this)
                .setTitle(noteId == null ? getString(R.string.cover_new_note_title) : getString(R.string.cover_change_title))
                .setView(body)
                .setNegativeButton(getString(R.string.core_done), null)
                .create();
        dialog.setOnDismissListener(ignored -> coverPickerDialog = null);
        coverPickerDialog = dialog;
        dialog.show();
    }

    private String localizedCoverPresetLabel(CoverStore.Preset preset) {
        switch (preset.id) {
            case "builtin-ruled": return getString(R.string.cover_preset_cream_ruled);
            case "builtin-grid": return getString(R.string.cover_preset_light_blue_grid);
            case "builtin-dots": return getString(R.string.cover_preset_forest_dots);
            case "builtin-blue": return getString(R.string.cover_preset_writing_blue);
            case "builtin-vault": return getString(R.string.cover_preset_knowledge_green);
            case "builtin-ochre": return getString(R.string.cover_preset_ochre);
            default: return preset.label;
        }
    }

    private View horizontalThumbStrip(List<CoverStore.Preset> presets, String noteId) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int padding = dp(4);
        row.setPadding(0, padding, 0, 0);
        for (CoverStore.Preset preset : presets) {
            String displayLabel = localizedCoverPresetLabel(preset);
            row.addView(coverThumb(preset.bitmap, displayLabel, () -> {
                Bitmap copy = preset.bitmap.copy(preset.bitmap.getConfig(), false);
                applyCoverChoice(noteId, copy, displayLabel);
                if (coverPickerDialog != null) {
                    coverPickerDialog.dismiss();
                }
            }));
        }
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    /** Small rounded preview used by every cover surface. */
    private View coverThumb(Bitmap bitmap, String label, Runnable onPicked) {
        FrameLayout frame = new FrameLayout(this);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.WHITE);
        background.setCornerRadius(dp(10));
        background.setStroke(dp(1), CARD_STROKE);
        frame.setBackground(background);
        frame.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(10));
            }
        });
        frame.setClipToOutline(true);
        ImageView image = new ImageView(this);
        image.setImageBitmap(bitmap);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setContentDescription(getString(R.string.cover_accessibility_label, label));
        frame.addView(image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        frame.setOnClickListener(view -> onPicked.run());
        frame.setForeground(applyThumbRipple());
        int pad = dp(2);
        frame.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(104), dp(66));
        params.rightMargin = dp(8);
        frame.setLayoutParams(params);
        return frame;
    }

    private RippleDrawable applyThumbRipple() {
        GradientDrawable mask = roundedBackground(Color.WHITE, Color.TRANSPARENT, 10f);
        return new RippleDrawable(
                ColorStateList.valueOf(Color.argb(30, 23, 33, 43)), null, mask);
    }

    private void applyCoverChoice(String noteId, Bitmap bitmap, String label) {
        if (noteId == null) {
            pendingNewNoteCover = bitmap;
            pendingNewNoteCoverLabel = label;
            updateNewNoteCoverStatus();
            Toast.makeText(this, getString(R.string.cover_selected, label), Toast.LENGTH_SHORT).show();
            return;
        }
        final String revision=noteId.equals(pendingCoverNoteId)?pendingCoverGroupRevision:null;
        final String digest=noteId.equals(pendingCoverNoteId)?pendingCoverGroupDigest:null;
        coverMutationResult="PENDING";coverMutationFailure="NONE";
        storageExecutor.execute(() -> {
            try {
                if(revision!=null&&digest!=null)new NoteGroupFacade(this).replaceCoverRevision(noteId,revision,digest,CoverStore.encodeForGroup(bitmap));
                else CoverStore.assign(this,noteId,bitmap);
                coverMutationResult="PUBLISHED";
                runOnUiThread(this::refreshBookshelf);
            } catch (Exception error) {
                coverMutationResult="FAILED";coverMutationFailure=error.getClass().getSimpleName()+":"+safeError(error);
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.cover_save_failed, safeError(error)), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void removeCoverForNote(String noteId){
        final com.padnote.android.streaming.StreamingGroupStore.Snapshot base;
        try{base=new NoteGroupFacade(this).openGroup(noteId);}
        catch(Exception error){coverMutationResult="FAILED";coverMutationFailure=error.getClass().getSimpleName();return;}
        coverMutationResult="PENDING";coverMutationFailure="NONE";
        storageExecutor.execute(()->{try{
            if(base!=null)new NoteGroupFacade(this).removeCoverRevision(noteId,base.revision,base.digest);
            else CoverStore.remove(this,noteId);
            coverMutationResult="PUBLISHED";runOnUiThread(this::refreshBookshelf);
        }catch(Exception error){coverMutationResult="FAILED";coverMutationFailure=error.getClass().getSimpleName()+":"+safeError(error);
            runOnUiThread(()->Toast.makeText(this,getString(R.string.cover_remove_failed, safeError(error)),Toast.LENGTH_LONG).show());}});
    }

    private void promptAddToPresets(Bitmap bitmap) {
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.cover_preset_confirm_title))
                .setMessage(getString(R.string.cover_preset_confirm_message))
                .setNegativeButton(getString(R.string.cover_preset_decline), null)
                .setPositiveButton(getString(R.string.cover_preset_add_button), (dialog, which) ->
                        storageExecutor.execute(() -> {
                    try {
                        CoverStore.addToPresets(this, bitmap);
                        runOnUiThread(() -> Toast.makeText(this,
                                getString(R.string.cover_preset_added), Toast.LENGTH_SHORT).show());
                    } catch (Exception error) {
                        runOnUiThread(() -> Toast.makeText(this,
                                getString(R.string.cover_preset_add_failed, safeError(error)), Toast.LENGTH_LONG).show());
                    }
                }))
                .show();
    }

    private void launchImportCover(String noteId) {
        pendingCoverNoteId = noteId;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        startActivityForResult(intent, REQUEST_IMPORT_COVER);
    }

    private void launchImportImage() {
        if(!editorVisible||!restoreCompleted||canvasView==null||currentNoteId==null)return;
        pendingImageImportNoteId=currentNoteId;
        pendingImageImportSession=editorSessionGeneration;
        pendingImageImportDocumentGeneration=canvasView.documentGeneration();
        pendingImageImportDocumentRevision=documentRevision;
        pendingImageImportPageIndex=canvasView.getCurrentPageIndexForUi();
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        startActivityForResult(intent, REQUEST_IMPORT_IMAGE);
    }

    /** Decodes a picked image URI with sampling so huge photos stay cheap. */
    private Bitmap decodeImageUri(android.net.Uri uri, int targetWidth) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (java.io.InputStream boundsStream = getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(boundsStream, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = Math.max(1,
                bounds.outWidth / Math.max(1, targetWidth));
        try (java.io.InputStream stream = getContentResolver().openInputStream(uri)) {
            return BitmapFactory.decodeStream(stream, null, options);
        }
    }

    private void showCreateNoteDialog() {
        EditText input = createNoteTitleInput(
                pendingNewNoteTitle.isEmpty() ? getString(R.string.core_unnamed_note) : pendingNewNoteTitle,
                getString(R.string.core_note_title_hint));
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                pendingNewNoteTitle = s.toString();
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
            }
        });
        PageStyleChoice choice = new PageStyleChoice();
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(createNoteDialogBodyWithStyle(input, choice), matchWrap());

        TextView coverHeader = text(getString(R.string.core_cover), 12, SECONDARY_TEXT);
        coverHeader.setPadding(dp(24), dp(12), dp(24), 0);
        body.addView(coverHeader);

        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(20), dp(6), dp(4), 0);
        Button noneButton = pillButton(getString(R.string.core_no_cover), pendingNewNoteCover == null
                ? BUTTON_TONAL : BUTTON_QUIET);
        noneButton.setOnClickListener(view -> {
            pendingNewNoteCover = null;
            pendingNewNoteCoverLabel = "";
            updateNewNoteCoverStatus();
        });
        LinearLayout.LayoutParams noneParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(66));
        noneParams.rightMargin = dp(8);
        row.addView(noneButton, noneParams);
        List<CoverStore.Preset> presets = CoverStore.builtinPresets();
        presets.addAll(CoverStore.userPresets(this));
        for (CoverStore.Preset preset : presets) {
            row.addView(coverThumb(preset.bitmap, preset.label, () -> {
                Bitmap copy = preset.bitmap.copy(preset.bitmap.getConfig(), false);
                pendingNewNoteCover = copy;
                pendingNewNoteCoverLabel = preset.label;
                updateNewNoteCoverStatus();
            }));
        }
        Button moreButton = pillButton(getString(R.string.core_more), BUTTON_QUIET);
        moreButton.setOnClickListener(view -> showCoverPicker(null));
        LinearLayout.LayoutParams moreParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(66));
        moreParams.leftMargin = dp(0);
        row.addView(moreButton, moreParams);
        strip.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(strip, matchWrap());

        newNoteCoverStatus = sectionCaption(getString(R.string.core_cover_status,getString(R.string.core_cover),getString(R.string.core_unused)));
        newNoteCoverStatus.setPadding(dp(24), dp(4), dp(24), dp(2));
        body.addView(newNoteCoverStatus);
        updateNewNoteCoverStatus();

        final Bitmap chosenCover = pendingNewNoteCover;
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.core_create_note))
                .setView(body)
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(getString(R.string.core_create), (dialog, which) ->
                        createNote(input.getText().toString(), choice.build(), chosenCover))
                .show();
    }

    private void updateNewNoteCoverStatus() {
        if (newNoteCoverStatus == null) {
            return;
        }
        String shown;
        if (pendingNewNoteCover == null) {
            shown = getString(R.string.core_unused);
        } else if (pendingNewNoteCoverLabel.isEmpty()) {
            shown = getString(R.string.core_custom_image);
        } else {
            shown = pendingNewNoteCoverLabel;
        }
        newNoteCoverStatus.setText(getString(R.string.core_cover_status,getString(R.string.core_cover),shown));
    }

    /** Mutable selection backing the new-note style picker. */
    private static final class PageStyleChoice {
        PageStyle.Paper paper = PageStyle.Paper.RULED;
        PageStyle.Ratio ratio = PageStyle.Ratio.SCREEN;
        boolean landscape;

        PageStyle build() {
            return new PageStyle(paper, ratio, landscape);
        }
    }

    private View createNoteDialogBodyWithStyle(EditText input, PageStyleChoice choice) {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24), dp(12), dp(24), dp(10));
        body.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = dp(14);
        body.addView(row, rowParams);

        PageStylePreviewView preview = new PageStylePreviewView(this);
        preview.setStyle(choice.build());
        LinearLayout.LayoutParams previewParams =
                new LinearLayout.LayoutParams(dp(104), dp(140));
        previewParams.rightMargin = dp(16);
        row.addView(preview, previewParams);

        LinearLayout options = new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        row.addView(options, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView styleLabel = text(getString(R.string.core_paper), 12, Color.rgb(103, 116, 126));
        options.addView(styleLabel);
        options.addView(styleSegmentedRow(
                new String[]{getString(R.string.core_lined), getString(R.string.core_blank), getString(R.string.core_grid), getString(R.string.core_dotted)},
                index -> {
                    choice.paper = index == 1 ? PageStyle.Paper.BLANK
                            : index == 2 ? PageStyle.Paper.GRID
                            : index == 3 ? PageStyle.Paper.DOTTED
                            : PageStyle.Paper.RULED;
                    preview.setStyle(choice.build());
                }, 0));

        TextView ratioLabel = text(getString(R.string.core_ratio), 12, Color.rgb(103, 116, 126));
        ratioLabel.setPadding(0, dp(12), 0, 0);
        options.addView(ratioLabel);
        options.addView(styleSegmentedRow(
                new String[]{getString(R.string.core_fit_screen), "A4"},
                index -> {
                    choice.ratio = index == 1 ? PageStyle.Ratio.A4 : PageStyle.Ratio.SCREEN;
                    preview.setStyle(choice.build());
                }, 0));

        TextView orientationLabel = text(getString(R.string.core_orientation), 12, Color.rgb(103, 116, 126));
        orientationLabel.setPadding(0, dp(12), 0, 0);
        options.addView(orientationLabel);
        options.addView(styleSegmentedRow(
                new String[]{getString(R.string.core_portrait), getString(R.string.core_landscape)},
                index -> {
                    choice.landscape = index == 1;
                    preview.setStyle(choice.build());
                }, 0));

        TextView helper = text(getString(R.string.core_paper_immutable), 12, Color.rgb(103, 116, 126));
        helper.setPadding(dp(4), dp(14), dp(4), dp(4));
        body.addView(helper);
        return body;
    }

    /** A row of mutually exclusive chips; reports the chosen index. */
    private View styleSegmentedRow(String[] labels, IntConsumer onSelected,
                                   int initialIndex) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] chips = new TextView[labels.length];
        for (int index = 0; index < labels.length; index++) {
            TextView chip = text(labels[index], 13, INK_COLOR);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(9), dp(6), dp(9), dp(6));
            chip.setClickable(true);
            chip.setFocusable(true);
            chips[index] = chip;
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (index > 0) {
                params.leftMargin = dp(6);
            }
            row.addView(chip, params);
            final int selectedIndex = index;
            chip.setOnClickListener(view -> {
                for (int inner = 0; inner < chips.length; inner++) {
                    applyChipAppearance(chips[inner], inner == selectedIndex);
                }
                onSelected.accept(selectedIndex);
            });
        }
        for (int index = 0; index < chips.length; index++) {
            applyChipAppearance(chips[index], index == initialIndex);
        }
        return row;
    }

    private void applyChipAppearance(TextView chip, boolean selected) {
        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(dp(7));
        background.setColor(selected ? Color.argb(30, 53, 95, 210) : Color.TRANSPARENT);
        background.setStroke(dp(1), selected
                ? ACCENT_COLOR : Color.rgb(205, 213, 220));
        chip.setBackground(background);
        chip.setTextColor(selected ? ACCENT_COLOR : INK_COLOR);
    }

    private void createNote(String title, PageStyle style) {
        createNote(title, style, null);
    }

    /** Creates the note, then attaches an optional cover before first open. */
    private void createNote(String title, PageStyle style, Bitmap cover) {
        storageExecutor.execute(() -> {
            try {
                NoteStore.Entry entry = NoteStore.create(this, title);
                if (cover != null) {
                    CoverStore.assign(this, entry.id, cover);
                }
                runOnUiThread(() -> {
                    pendingNewNoteCover = null;
                    pendingNewNoteCoverLabel = "";
                    pendingNewNoteTitle = "";
                    openNote(entry, style);
                });
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.core_note_create_failed, safeError(error)), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void openNote(NoteStore.Entry entry) {
        openNote(entry, null);
    }

    /**
     * @param styleForNewNote paper to apply to a freshly created note, or null when
     *                        opening an existing one, whose style comes from storage
     */
    private void openNote(NoteStore.Entry entry, PageStyle styleForNewNote) {
        cancelRemovedNotesUi();
        if (!entry.id.equals(currentNoteId)) cancelManualDraftRecoveryForContextChange();
        if (editorVisible && currentNoteId != null && !entry.id.equals(currentNoteId)
                && !commitOrCheckpointBeforeLeaving()) return;
        if (!entry.id.equals(currentNoteId)) cancelAiSelectionRender();
        flushPendingAiInputDraft();
        pendingPaperHandoffAfterRestore = false;
        if (!entry.id.equals(currentNoteId)) pendingPaperHandoffAfterSave = false;
        if(!entry.id.equals(currentNoteId))pendingVideoHubAfterSave=false;
        bookshelfLoadGeneration += 1;
        releaseAiSelectionSnapshot();
        aiConversationLoadSerial += 1;
        aiConversationSnapshot = null;
        paperAiContextReadFailure = "";
        aiConversationSaveFailureShown = false;
        aiVisibleTimeline.clear();
        aiMessages.clear();
        aiReadScope = null;
        aiSessionTranscript = null;
        aiUploadConfirmed = false;
        aiPdfDigest = "";
        aiPdfDigestAvailable = false;
        clearPaperReturn();
        currentNoteId = entry.id;
        currentNoteTitle = entry.title;
        currentGroupLineage=null;currentGroupRevision=null;currentGroupDigest=null;
        currentLegacyBodySha256=null;
        groupEditorSessionId=java.util.UUID.randomUUID().toString();groupDraftCaptureSequence=0;
        editorSessionGeneration++;
        editorVisible = true;
        restoreCompleted = false;
        documentRevision = 0;
        lastSavedRevision = 0;
        savedViewportRevision = 0;
        observedViewportRevision = 0;
        handler.removeCallbacks(delayedViewportSave);
        viewportSaveInFlight = false;
        viewportSaveInFlightCount = 0;
        latestQueuedViewportRevision = 0;
        saveInFlight = false;
        inFlightDocumentRevision = -1L;
        saveQueued = false;
        pendingLeaveAfterSave = false;
        leaveAfterViewportFailure = false;
        pendingSaveToast = false;
        pendingUnsavedJson = null;
        pendingPageStyle = styleForNewNote;
        setContentView(createContentView());
        restoreDocument();
    }

    /** Inset, rounded plate showing a note's cover on its shelf card. */
    private View coverPlate(Bitmap cover) {
        FrameLayout plate = new FrameLayout(this);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.rgb(244, 241, 232));
        background.setCornerRadius(dp(12));
        plate.setBackground(background);
        plate.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(12));
            }
        });
        plate.setClipToOutline(true);
        ImageView image = new ImageView(this);
        image.setImageBitmap(cover);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setContentDescription(getString(R.string.core_note_cover_content_desc));
        plate.addView(image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return plate;
    }

    private void showNoteMoreMenu(NoteStore.Entry entry) {
        // Long-press and the ⋮ button both land here; the list adapts to whether
        // the note currently has a cover.
        List<Integer> actions = new ArrayList<>(java.util.Arrays.asList(
                R.string.core_rename_title, R.string.core_change_cover, R.string.core_export_note,
                R.string.core_share_agent, R.string.core_convert_formatted_note,
                R.string.core_video_tasks, R.string.core_delete));
        if (CoverStore.has(this, entry.id)) {
            actions.add(2, R.string.core_remove_cover);
        }
        cancelManualDraftClearScansBeforeSynchronousStoreIo();
        ManualTextDraftStore.LoadResult manualDraft = manualTextDraftStore == null
                ? null : manualTextDraftStore.load(entry.id);
        boolean hasManualDraft = manualDraft != null
                && manualDraft.status != ManualTextDraftStore.LoadStatus.NONE;
        if (hasManualDraft) actions.add(R.string.core_manual_draft_recover_title);
        String[] labels = new String[actions.size()];
        for (int index = 0; index < actions.size(); index++) labels[index] = getString(actions.get(index));
        ChoiceRows.builder(this)
                .setTitle(entry.title)
                .setAdapter(ChoiceRows.adapter(this, labels), (dialog, which) -> {
                    int action = actions.get(which);
                    if (action == R.string.core_rename_title) {
                        showRenameNoteDialog(entry);
                    } else if (action == R.string.core_change_cover) {
                        showCoverPicker(entry.id);
                    } else if (action == R.string.core_remove_cover) {
                        removeCoverForNote(entry.id);
                    } else if (action == R.string.core_export_note) {
                        launchExportNote(entry);
                    } else if (action == R.string.core_share_agent) {
                        openNote(entry);
                        pendingPaperHandoffAfterRestore = true;
                    } else if (action == R.string.core_convert_formatted_note) {
                        openNoteThenDigitize(entry);
                    } else if (action == R.string.core_video_tasks) {
                        showNoteVideoHub(entry);
                    } else if (action == R.string.core_manual_draft_recover_title) {
                        openNote(entry);
                        handler.postDelayed(() -> offerManualDraftRecovery(entry.id), 250);
                    } else {
                        confirmDeleteNote(entry);
                    }
                })
                .show();
    }

    private void showRenameNoteDialog(NoteStore.Entry entry) {
        com.padnote.android.streaming.StreamingGroupStore.Snapshot groupBase=null;
        try{groupBase=new NoteGroupFacade(this).openGroup(entry.id);}
        catch(Exception error){shelfRenameState="SOURCE_SNAPSHOT_FAILED";shelfRenameFailure=error.getClass().getSimpleName();Toast.makeText(this,getString(R.string.core_rename_version_error),Toast.LENGTH_LONG).show();return;}
        final com.padnote.android.streaming.StreamingGroupStore.Snapshot capturedBase=groupBase;
        shelfRenameState="DIALOG_SHOWN";shelfRenameFailure="NONE";
        EditText input = createNoteTitleInput(entry.title, getString(R.string.core_rename_hint));
        new AlertDialog.Builder(this)
                .setTitle(R.string.core_rename_title)
                .setView(createNoteTitleDialogBody(input, getString(R.string.core_rename_current_name,entry.title)))
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(getString(R.string.core_save), (dialog, which) -> {
                    String title = input.getText().toString();
                    shelfRenameState="RENAME_PUBLISH_PENDING";
                    shelfRenameFailure="NONE";
                    storageExecutor.execute(() -> {
                        try {
                            if(capturedBase==null)NoteStore.rename(this,entry.id,title);
                            else NoteStore.rename(this,entry.id,title,capturedBase.revision,capturedBase.digest);
                            shelfRenameState="RENAME_PUBLISHED";
                            runOnUiThread(this::refreshBookshelf);
                        } catch (Exception error) {
                            String code=error.getMessage();
                            shelfRenameFailure=error.getClass().getSimpleName()+((code!=null&&code.matches("[A-Z0-9_]{1,64}"))?":"+code:"");
                            shelfRenameState="BASE_CAS_CONFLICT".equals(code)?"RENAME_FAILED_CONFLICT":"GROUP_NOTE_RETIRED".equals(code)?"RENAME_FAILED_RETIRED":"RENAME_FAILED";
                            runOnUiThread(() -> Toast.makeText(this,
                                    getString(R.string.core_rename_failed,safeError(error)), Toast.LENGTH_LONG).show());
                        }
                    });
                })
                .show();
    }

    private EditText createNoteTitleInput(String value, String hint) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(value);
        input.setHint(hint);
        input.setTextSize(18);
        input.setTextColor(INK_COLOR);
        input.setHintTextColor(Color.rgb(133, 143, 151));
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setMinHeight(dp(58));
        input.setPadding(dp(16), 0, dp(16), 0);
        input.setSelectAllOnFocus(true);
        input.setBackground(roundedBackground(Color.rgb(253, 252, 248),
                Color.rgb(188, 199, 207), 12));
        input.requestFocus();
        return input;
    }

    private View createNoteTitleDialogBody(EditText input, String helperText) {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24), dp(12), dp(24), dp(10));
        body.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58)));
        TextView helper = text(helperText, 12, Color.rgb(103, 116, 126));
        helper.setPadding(dp(4), dp(10), dp(4), dp(4));
        helper.setMinHeight(dp(32));
        body.addView(helper, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return body;
    }

    private void confirmDeleteNote(NoteStore.Entry entry) {
        com.padnote.android.streaming.StreamingGroupStore.Snapshot groupBase=null;
        try{groupBase=new NoteGroupFacade(this).openGroup(entry.id);}
        catch(Exception error){shelfDeleteState="SOURCE_SNAPSHOT_FAILED";shelfDeleteFailure=error.getClass().getSimpleName();Toast.makeText(this,getString(R.string.core_delete_version_error),Toast.LENGTH_LONG).show();return;}
        final com.padnote.android.streaming.StreamingGroupStore.Snapshot capturedBase=groupBase;
        int attachmentCount = 0;
        try { attachmentCount = videoAttachmentStore.countForNote(entry.id); }
        catch (Exception error) { Toast.makeText(this, getString(R.string.core_delete_video_verify_error,safeError(error)), Toast.LENGTH_LONG).show(); return; }
        final int attachedVideos = attachmentCount;
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.core_delete_title,entry.title))
                .setMessage(capturedBase==null
                        ? (attachedVideos == 0 ? getString(R.string.core_delete_simple)
                            : getString(R.string.core_delete_simple_videos,attachedVideos))
                        : (attachedVideos == 0 ? getString(R.string.core_delete_history)
                            : getString(R.string.core_delete_history_videos,attachedVideos)))
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(getString(R.string.core_delete), (dialog, which) -> {
                    shelfDeleteState="DELETE_PUBLISH_PENDING";
                    shelfDeleteFailure="NONE";
                    storageExecutor.execute(() -> {
                    try {
                        NoteStore.DeleteResult outcome=NoteStore.deleteWithOutcome(this,entry.id,
                                capturedBase==null?null:capturedBase.revision,
                                capturedBase==null?null:capturedBase.digest);
                        if(outcome.committed()) {
                            clearAiInputDraft("note:" + entry.id);
                            shelfDeleteState=outcome.cleanupPending
                                    ?"DELETE_PUBLISHED_CLEANUP_PENDING":"DELETE_PUBLISHED";
                            if(outcome.cleanupPending) shelfDeleteFailure=outcome.cleanupCode==null
                                    ?"CLEANUP_PENDING":outcome.cleanupCode;
                        } else if(outcome.uncertain()) {
                            shelfDeleteState="DELETE_COMMIT_UNCERTAIN";
                        } else {
                            throw new java.io.IOException("DELETE_NOT_COMMITTED");
                        }
                        runOnUiThread(() -> {
                            refreshBookshelf();
                            if(outcome.uncertain()) Toast.makeText(this,
                                    R.string.core_delete_uncertain,Toast.LENGTH_LONG).show();
                            else if(outcome.cleanupPending) Toast.makeText(this,
                                    R.string.core_delete_cleanup_pending,Toast.LENGTH_LONG).show();
                        });
                    } catch (Exception error) {
                        String code=error.getMessage();shelfDeleteFailure=error.getClass().getSimpleName()+((code!=null&&code.matches("[A-Z0-9_]{1,64}"))?":"+code:"");
                        shelfDeleteState="DELETE_FAILED";
                        runOnUiThread(() -> {
                            Toast.makeText(this,getString(R.string.core_delete_failed,safeError(error)),Toast.LENGTH_LONG).show();
                        });
                    }
                    });
                })
                .show();
    }

    private View createContentView() {
        disposeTextBoxViews();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(SURFACE_COLOR);

        root.addView(createHeader(), matchWrap());
        root.addView(createToolbar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(60)));

        canvasView = new NoteCanvasView(this);
        paperNavigationHandoff = new PaperNavigationHandoff(canvasView);
        canvasView.setEnabled(false);
        canvasFrame = new PaperCanvasFrame(this);
        canvasFrame.setNavigationHandoff(paperNavigationHandoff);
        canvasFrame.setClipChildren(true);
        canvasFrame.addView(canvasView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams canvasParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(canvasFrame, canvasParams);

        root.addView(createStatusBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        canvasView.setListener(this);
        canvasView.setSelectedColor(selectedInkColor);
        canvasView.setSelectedWidthDp(penWidthDp);
        canvasView.setEraserSizeDp(eraserSizeDp);
        canvasView.setPenOnly(penOnlyEnabled);
        paletteButton.setAccentColor(selectedInkColor);
        penButton.setAccentColor(selectedInkColor);
        updateSwatchSelection();
        penOnlyButton.setSelected(penOnlyEnabled);
        selectTool(NoteCanvasView.Tool.PEN);
        onInkStatsChanged(0, 0, 0, getString(R.string.core_status_ready));
        onSelectionChanged(0, false, false);
        onViewportChanged(1, 1, 100, getString(R.string.core_status_pan_zoom));

        appFrame = new FrameLayout(this);
        appFrame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        aiCard = createAiCard();
        float savedWidthDp = Math.max(330f, Math.min(900f,
                preferences.getFloat("aiCardWidthDp", 420f)));
        float savedHeightDp = Math.max(380f, Math.min(1100f,
                preferences.getFloat("aiCardHeightDp", 540f)));
        aiCardExpandedWidthPx = dp(savedWidthDp);
        aiCardExpandedHeightPx = dp(savedHeightDp);
        FrameLayout.LayoutParams aiCardParams = new FrameLayout.LayoutParams(
                aiCardExpandedWidthPx, aiCardExpandedHeightPx);
        aiCardParams.gravity = Gravity.TOP | Gravity.START;
        appFrame.addView(aiCard, aiCardParams);
        aiCard.setVisibility(View.GONE);
        appFrame.addOnLayoutChangeListener((view, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> {
            int frameWidth = right - left;
            int frameHeight = bottom - top;
            if (frameWidth == lastAiFrameWidth && frameHeight == lastAiFrameHeight) {
                return;
            }
            lastAiFrameWidth = frameWidth;
            lastAiFrameHeight = frameHeight;
            handleAiCardFrameSizeChanged(frameWidth, frameHeight);
        });
        ViewCompat.setOnApplyWindowInsetsListener(appFrame, (view, insets) -> {
            boolean imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime());
            int imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
            if (imeBottom > dp(120)) {
                imeVisible = true;
            }
            handleAiCardImeInsetsChanged(imeVisible, imeBottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(appFrame);
        return appFrame;
    }

    private View createHeader() {
        LinearLayout header = new LinearLayout(this);
        LinearLayout titleRow = new LinearLayout(this);
        ToolIconButton back = iconButton(ToolIconButton.Icon.BOOKSHELF,
                getString(R.string.core_back_shelf), view -> leaveEditorToBookshelf());

        LinearLayout titleGroup = new LinearLayout(this);
        titleGroup.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(currentNoteTitle == null ? getString(R.string.core_unnamed_note) : currentNoteTitle,
                20, INK_COLOR);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleGroup.addView(title);
        titleGroup.addView(text(getString(R.string.core_paper_zoom),
                12, SECONDARY_TEXT));

        statsView = text(getString(R.string.core_page_stats_visual, 1, 1, 100), 12, SECONDARY_TEXT);
        statsView.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        statsView.setSingleLine(true);
        statsView.setEllipsize(android.text.TextUtils.TruncateAt.END);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        Button aiAction = pillButton(getString(R.string.core_header_ai), BUTTON_PRIMARY);
        aiAction.setContentDescription(getString(R.string.core_ai_open));
        aiAction.setMinHeight(dp(48));
        aiAction.setOnClickListener(view -> openAiCardForSelection());
        aiButton = aiAction;
        LinearLayout.LayoutParams aiParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aiParams.rightMargin = dp(4);
        actions.addView(aiAction, aiParams);

        Button dshAction = pillButton(getString(R.string.dsh_selection_action), BUTTON_TONAL);
        dshAction.setContentDescription(getString(R.string.dsh_selection_action));
        dshAction.setMinHeight(dp(48));
        dshAction.setOnClickListener(view -> openDshFromLassoSelection());
        dshSelectionAction = dshAction;
        LinearLayout.LayoutParams dshParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dshParams.rightMargin = dp(4);
        actions.addView(dshAction, dshParams);
        updateDshSelectionActionVisibility();

        Button video = pillButton(getString(R.string.core_header_tasks), BUTTON_TONAL);
        noteTaskAction = video;
        video.setContentDescription(getString(R.string.core_tasks_desc));
        video.setMinHeight(dp(48));
        video.setMinWidth(dp(52));
        restoreTaskProgressEntry(video,currentNoteId);
        video.setOnClickListener(view -> openTaskProgressOrHub());
        LinearLayout.LayoutParams videoParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        videoParams.leftMargin = 0;
        videoParams.rightMargin = dp(4);
        actions.addView(video, videoParams);

        Button paper = pillButton(getString(R.string.core_header_share), BUTTON_TONAL);
        paper.setContentDescription(getString(R.string.core_share_paper));
        paper.setMinHeight(dp(48));
        paper.setOnClickListener(view -> showPaperHandoffForCurrentNote());
        LinearLayout.LayoutParams paperParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        paperParams.leftMargin = dp(4);
        actions.addView(paper, paperParams);

        boolean[] compactMode = {shouldUseCompactHeader(
                dp(getResources().getConfiguration().screenWidthDp), back, actions)};
        configureNoteHeader(header, titleRow, back, titleGroup, statsView, actions,
                aiAction, video, paper, aiParams, videoParams, paperParams, compactMode[0]);
        header.addOnLayoutChangeListener((view, left, top, right, bottom,
                                          oldLeft, oldTop, oldRight, oldBottom) -> {
            int availableWidth = right - left;
            boolean nextCompact = shouldUseCompactHeader(availableWidth, back, actions);
            if (nextCompact != compactMode[0]) {
                compactMode[0] = nextCompact;
                configureNoteHeader(header, titleRow, back, titleGroup, statsView, actions,
                        aiAction, video, paper, aiParams, videoParams, paperParams, nextCompact);
            }
        });
        return header;
    }

    private boolean shouldUseCompactHeader(int availableWidthPx, View back,
                                           LinearLayout actions) {
        int titleMinWidth = dp(100);
        int statsWidth = dp(132);
        int required = dp(40 + 8 + 8 + 8) + titleMinWidth + statsWidth;
        required += back.getMinimumWidth() > 0 ? back.getMinimumWidth() : dp(48);
        for (int i = 0; i < actions.getChildCount(); i++) {
            View child = actions.getChildAt(i);
            if (!(child instanceof Button)) continue;
            Button button = (Button) child;
            float textWidth = button.getPaint().measureText(button.getText().toString());
            int desiredWidth = Math.max(button.getMinWidth(), (int) Math.ceil(textWidth)
                    + button.getPaddingLeft() + button.getPaddingRight() + dp(20));
            int maxWidth = button.getMaxWidth();
            if (maxWidth > 0) desiredWidth = Math.min(desiredWidth, maxWidth);
            required += desiredWidth;
        }
        // Reserve the wide-layout gaps independently of the current mode so the
        // resize listener cannot oscillate at the compact/wide boundary.
        required += dp(20);
        return availableWidthPx < required;
    }

    private void configureNoteHeader(LinearLayout header, LinearLayout titleRow,
                                    ToolIconButton back, LinearLayout titleGroup,
                                    TextView pageStats, LinearLayout actions,
                                    Button aiAction, Button tasksAction, Button shareAction,
                                    LinearLayout.LayoutParams aiParams,
                                    LinearLayout.LayoutParams tasksParams,
                                    LinearLayout.LayoutParams shareParams,
                                    boolean compact) {
        header.removeAllViews();
        titleRow.removeAllViews();
        header.setOrientation(compact ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        header.setGravity(compact ? Gravity.START : Gravity.CENTER_VERTICAL);
        header.setPadding(dp(compact ? 12 : 20), dp(compact ? 4 : 8),
                dp(compact ? 12 : 20), dp(compact ? 4 : 8));
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleGroup.setMinimumWidth(compact ? 0 : dp(100));
        pageStats.setMaxWidth(dp(compact ? 112 : 132));

        aiAction.setMinWidth(compact ? 0 : dp(72));
        aiAction.setMaxLines(compact ? 2 : 1);
        aiAction.setEllipsize(compact ? android.text.TextUtils.TruncateAt.END : null);
        aiAction.setGravity(Gravity.CENTER);
        tasksAction.setMaxLines(compact ? 2 : 1);
        tasksAction.setEllipsize(compact ? android.text.TextUtils.TruncateAt.END : null);
        tasksAction.setGravity(Gravity.CENTER);
        shareAction.setMinWidth(compact ? 0 : dp(72));
        shareAction.setMaxLines(compact ? 2 : 1);
        shareAction.setEllipsize(compact ? android.text.TextUtils.TruncateAt.END : null);
        shareAction.setGravity(Gravity.CENTER);

        aiParams.width = compact ? 0 : ViewGroup.LayoutParams.WRAP_CONTENT;
        aiParams.weight = compact ? 1f : 0f;
        aiParams.rightMargin = dp(4);
        tasksParams.width = compact ? 0 : ViewGroup.LayoutParams.WRAP_CONTENT;
        tasksParams.weight = compact ? 1f : 0f;
        tasksParams.leftMargin = dp(compact ? 0 : 8);
        tasksParams.rightMargin = dp(4);
        shareParams.width = compact ? 0 : ViewGroup.LayoutParams.WRAP_CONTENT;
        shareParams.weight = compact ? 1f : 0f;
        shareParams.leftMargin = dp(4);
        actions.setWeightSum(compact ? 3f : 0f);
        actions.setGravity(compact ? Gravity.START : Gravity.CENTER_VERTICAL);
        aiAction.setLayoutParams(aiParams);
        tasksAction.setLayoutParams(tasksParams);
        shareAction.setLayoutParams(shareParams);

        if (compact) {
            titleRow.addView(back);
            LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            titleParams.leftMargin = dp(8);
            titleRow.addView(titleGroup, titleParams);
            LinearLayout.LayoutParams statsParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            statsParams.leftMargin = dp(8);
            titleRow.addView(pageStats, statsParams);
            header.addView(titleRow, matchWrap());
            LinearLayout.LayoutParams actionParams = matchWrap();
            actionParams.topMargin = dp(4);
            header.addView(actions, actionParams);
        } else {
            header.addView(back);
            LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            titleParams.leftMargin = dp(8);
            header.addView(titleGroup, titleParams);
            LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            actionParams.leftMargin = dp(8);
            header.addView(actions, actionParams);
            LinearLayout.LayoutParams statsParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            statsParams.leftMargin = dp(8);
            header.addView(pageStats, statsParams);
        }
    }

    private void restoreTaskProgressEntry(Button button,String noteId) {
        noteProgressTaskId="";
        noteProgressTaskNoteId="";
        noteReadyResultTaskIds.clear();
        AgentTaskStore.Task newest=null;
        if(noteId!=null&&!noteId.isEmpty())for(AgentTaskStore.Task task:agentResultTaskStore().list()){
            if(!noteId.equals(task.noteId))continue;
            if(isReviewableNoteTaskResult(task))noteReadyResultTaskIds.add(task.clientTaskId);
            if(!task.status.terminal()&&(newest==null||task.updatedAt>newest.updatedAt))newest=task;
        }
        if(!noteReadyResultTaskIds.isEmpty())showTaskResultsEntry(noteId,noteReadyResultTaskIds.size());
        else if(newest!=null)showTaskProgressEntry(noteId,newest.clientTaskId);
        else {
            button.setText(getString(R.string.core_header_tasks));
            button.setContentDescription(getString(R.string.core_tasks_desc));
        }
    }

    private boolean isReviewableNoteTaskResult(AgentTaskStore.Task task){
        if(task==null||task.status!=AgentTaskStore.Status.COMPLETED)return false;
        if(task.output!=null&&!task.output.trim().isEmpty())return true;
        for(AgentTaskStore.Artifact artifact:task.artifacts)if("image/png".equals(artifact.mediaType)
                ||"image/jpeg".equals(artifact.mediaType))return true;
        return false;
    }

    private void showTaskResultsEntry(String noteId,int count){
        if(noteId==null||!noteId.equals(currentNoteId)||noteTaskAction==null)return;
        noteProgressTaskId="";
        noteProgressTaskNoteId=noteId;
        String label=getString(R.string.flow_view_experiment_results,count);
        noteTaskAction.setText(label);
        noteTaskAction.setContentDescription(label);
    }

    private void showTaskProgressEntry(String noteId,String taskId) {
        if(noteId==null||taskId==null||!noteId.equals(currentNoteId)||noteTaskAction==null)return;
        AgentTaskStore.Task task=agentResultTaskStore().get(taskId);
        if(task==null||!noteId.equals(task.noteId)||task.status.terminal())return;
        noteProgressTaskId=taskId;
        noteProgressTaskNoteId=noteId;
        noteTaskAction.setText(getString(R.string.flow_check_experiment_result));
        noteTaskAction.setContentDescription(getString(R.string.flow_check_experiment_result));
    }

    private void openTaskProgressOrHub() {
        if(currentNoteId!=null&&!noteReadyResultTaskIds.isEmpty()){
            openReadyNoteTaskResults();
            return;
        }
        if(currentNoteId!=null&&currentNoteId.equals(noteProgressTaskNoteId)&&
                !noteProgressTaskId.isEmpty()) {
            AgentTaskStore.Task task=agentResultTaskStore().get(noteProgressTaskId);
            if(task!=null&&currentNoteId.equals(task.noteId)){
                if(task.status.terminal()){
                    restoreTaskProgressEntry(noteTaskAction,currentNoteId);
                    if(!noteReadyResultTaskIds.isEmpty())openReadyNoteTaskResults();
                    else showVideoHubForCurrentNote();
                    return;
                }
                refreshBoundNoteTaskAndReview(task.clientTaskId);
                return;
            }
        }
        showVideoHubForCurrentNote();
    }

    private void openReadyNoteTaskResults(){
        ArrayList<AgentTaskStore.Task> ready=new ArrayList<>();
        for(String id:new ArrayList<>(noteReadyResultTaskIds)){
            AgentTaskStore.Task task=agentResultTaskStore().get(id);
            if(isReviewableNoteTaskResult(task))ready.add(task);
        }
        if(ready.isEmpty()){restoreTaskProgressEntry(noteTaskAction,currentNoteId);showVideoHubForCurrentNote();return;}
        if(ready.size()==1){reviewBoundNoteTaskResult(ready.get(0));return;}
        String[] labels=new String[ready.size()];
        for(int i=0;i<ready.size();i++)labels[i]=ready.get(i).title+" · "+getString(R.string.flow_status_completed);
        ChoiceRows.builder(this).setTitle(getString(R.string.flow_view_experiment_results,ready.size()))
                .setAdapter(ChoiceRows.adapter(this,labels),(dialog,which)->reviewBoundNoteTaskResult(ready.get(which)))
                .setNegativeButton(getString(R.string.core_cancel),null).show();
    }

    private void reviewBoundNoteTaskResult(AgentTaskStore.Task task){
        if(task==null||!currentNoteId.equals(task.noteId))return;
        ArrayList<AgentTaskStore.Artifact> images=new ArrayList<>();
        for(AgentTaskStore.Artifact artifact:task.artifacts)if("image/png".equals(artifact.mediaType)
                ||"image/jpeg".equals(artifact.mediaType))images.add(artifact);
        if(!images.isEmpty()){
            if(images.size()==1){beginAgentImagePlacementOnSource(task,images.get(0));return;}
            String[] labels=new String[images.size()];
            for(int i=0;i<images.size();i++)labels[i]=images.get(i).name;
            ChoiceRows.builder(this).setTitle(getString(R.string.flow_view_experiment_results,images.size()))
                    .setAdapter(ChoiceRows.adapter(this,labels),(dialog,which)->
                            beginAgentImagePlacementOnSource(task,images.get(which)))
                    .setNegativeButton(getString(R.string.core_cancel),null).show();
            return;
        }
        beginAgentResultAppend(task.clientTaskId);
    }

    private void refreshBoundNoteTaskAndReview(String taskId){
        if(noteResultCheckInFlight)return;
        AgentTaskStore.Task task=agentResultTaskStore().get(taskId);
        if(task==null||task.remoteTaskId.isEmpty()){
            if(task!=null)newVideoTaskDialogs().showDetail(taskId);
            return;
        }
        final String noteId=currentNoteId;
        final long session=editorSessionGeneration;
        noteResultCheckInFlight=true;
        noteTaskAction.setText(getString(R.string.flow_checking_experiment_result));
        storageExecutor.execute(()->{
            Exception failure=null;
            try{
                AgentConnectionStore.Config connection=agentImageConnection(task.connectionId);
                if(!task.matches(connection))throw new IllegalStateException("TASK_CONNECTION_CHANGED");
                AgentTaskClient.RemoteStatus remote=videoTaskClientFactory.create().status(task,connection);
                AgentConnectionStore.Config latest=agentImageConnection(task.connectionId);
                if(!task.matches(latest))throw new IllegalStateException("TASK_CONNECTION_CHANGED");
                if(!agentResultTaskStore().applyStatus(task.clientTaskId,task.connectionId,
                        task.connectionRevision,task.remoteTaskId,remote))
                    throw new IllegalStateException("TASK_STATUS_CHANGED");
            }catch(Exception error){failure=error;}
            final Exception problem=failure;
            runOnUiThread(()->{
                noteResultCheckInFlight=false;
                if(isFinishing()||isDestroyed()||noteId==null||!noteId.equals(currentNoteId)
                        ||session!=editorSessionGeneration)return;
                restoreTaskProgressEntry(noteTaskAction,noteId);
                if(problem!=null){Toast.makeText(this,getString(R.string.flow_experiment_check_failed),Toast.LENGTH_LONG).show();return;}
                if(!noteReadyResultTaskIds.isEmpty())openReadyNoteTaskResults();
                else Toast.makeText(this,getString(R.string.flow_experiment_not_ready),Toast.LENGTH_LONG).show();
            });
        });
    }

    private View createToolbar() {
        colorSwatches.clear();
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.setHorizontalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(16));
        scroll.setBackgroundColor(TOOLBAR_COLOR);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(4), dp(8), dp(4));

        LinearLayout tools = PadNoteUi.toolbarGroup(this);
        LinearLayout colors = PadNoteUi.toolbarGroup(this);
        LinearLayout history = PadNoteUi.toolbarGroup(this);
        LinearLayout selection = PadNoteUi.toolbarGroup(this);
        LinearLayout pages = PadNoteUi.toolbarGroup(this);
        LinearLayout files = PadNoteUi.toolbarGroup(this);

        penButton = iconButton(ToolIconButton.Icon.PEN, getString(R.string.core_pen_settings), view -> {
            selectTool(NoteCanvasView.Tool.PEN);
            showToolSettingsCard(NoteCanvasView.Tool.PEN, penButton);
        });
        textButton = iconButton(ToolIconButton.Icon.TEXT_BOX,
                getString(R.string.core_text_tool), view -> selectTool(NoteCanvasView.Tool.TEXT));
        eraserButton = iconButton(ToolIconButton.Icon.ERASER, getString(R.string.core_eraser_settings), view -> {
            selectTool(NoteCanvasView.Tool.ERASER);
            showToolSettingsCard(NoteCanvasView.Tool.ERASER, eraserButton);
        });
        lassoButton = iconButton(ToolIconButton.Icon.LASSO, getString(R.string.core_lasso), view -> selectTool(NoteCanvasView.Tool.LASSO));
        highlighterButton = iconButton(ToolIconButton.Icon.HIGHLIGHTER, getString(R.string.core_highlighter_settings), view -> {
            selectTool(NoteCanvasView.Tool.HIGHLIGHTER);
            showToolSettingsCard(NoteCanvasView.Tool.HIGHLIGHTER, highlighterButton);
        });
        highlighterButton.setAccentColor(highlighterColor);
        shapeButton = iconButton(ToolIconButton.Icon.SHAPE, getString(R.string.core_shape_draw), view -> {
            selectTool(NoteCanvasView.Tool.SHAPE);
            ChoiceRows.builder(this).setTitle(R.string.core_shapes_title)
                    .setAdapter(ChoiceRows.adapter(this, new String[]{getString(R.string.core_shape_rectangle),
                            getString(R.string.core_shape_line), getString(R.string.core_shape_ellipse)}), (dialog, which) -> {
                        canvasView.setShapeType(which);
                        canvasView.setTool(NoteCanvasView.Tool.SHAPE);
                    }).show();
        });
        PadNoteUi.addToolbarControl(this, tools, penButton);
        PadNoteUi.addToolbarControl(this, tools, highlighterButton);
        PadNoteUi.addToolbarControl(this, tools, shapeButton);
        PadNoteUi.addToolbarControl(this, tools, textButton);
        PadNoteUi.addToolbarControl(this, tools, eraserButton);
        PadNoteUi.addToolbarControl(this, tools, lassoButton);
        penOnlyButton = iconButton(ToolIconButton.Icon.PEN_ONLY,
                getString(R.string.core_pen_only_label), view -> togglePenOnly());
        PadNoteUi.addToolbarControl(this, tools, penOnlyButton);

        paletteButton = iconButton(ToolIconButton.Icon.PALETTE, getString(R.string.core_palette), view -> showColorPalette());
        PadNoteUi.addToolbarControl(this, colors, paletteButton);
        for (int index = 0; index < PRESET_COLORS.length; index++) {
            int color = PRESET_COLORS[index];
            ColorSwatchButton swatch = new ColorSwatchButton(
                    this, color, getString(R.string.core_use_color, presetColorName(index)));
            swatch.setOnClickListener(view -> applyInkColor(color));
            colorSwatches.add(swatch);
            PadNoteUi.addToolbarControl(this, colors, swatch);
        }

        undoButton = iconButton(ToolIconButton.Icon.UNDO, getString(R.string.core_undo), view -> canvasView.undo());
        redoButton = iconButton(ToolIconButton.Icon.REDO, getString(R.string.core_redo), view -> canvasView.redo());
        PadNoteUi.addToolbarControl(this, history, undoButton);
        PadNoteUi.addToolbarControl(this, history, redoButton);

        duplicateButton = iconButton(ToolIconButton.Icon.DUPLICATE, getString(R.string.core_duplicate_selection), view -> canvasView.duplicateSelection());
        deleteSelectionButton = iconButton(ToolIconButton.Icon.DELETE, getString(R.string.core_delete_selection), view -> canvasView.deleteSelection());
        cancelSelectionButton = iconButton(ToolIconButton.Icon.CANCEL, getString(R.string.core_cancel_selection), view -> canvasView.cancelSelection());
        plotSelectionButtonRef = iconButton(ToolIconButton.Icon.SHAPE,getString(R.string.figure_plot_on_page),view -> showFunctionPlotDialog(canvasView.singleSelectedMathFormula(),true));
        PadNoteUi.addToolbarControl(this, selection, duplicateButton);
        PadNoteUi.addToolbarControl(this, selection, plotSelectionButtonRef);
        PadNoteUi.addToolbarControl(this, selection, deleteSelectionButton);
        PadNoteUi.addToolbarControl(this, selection, cancelSelectionButton);

        PadNoteUi.addToolbarControl(this, pages,
                iconButton(ToolIconButton.Icon.CLEAR, getString(R.string.core_clear_note), view -> confirmClear()));
        PadNoteUi.addToolbarControl(this, pages,
                iconButton(ToolIconButton.Icon.PAGE_ADD, getString(R.string.core_add_page), view -> canvasView.addPage()));
        PadNoteUi.addToolbarControl(this, pages,
                iconButton(ToolIconButton.Icon.PAGE_MENU, getString(R.string.core_page_manager), view -> showPageActions()));
        PadNoteUi.addToolbarControl(this, pages,
                iconButton(ToolIconButton.Icon.SHAPE,getString(R.string.figure_plot_function),view -> showFunctionPlotDialog(canvasView.singleSelectedMathFormula(),false)));
        PadNoteUi.addToolbarControl(this, pages,
                iconButton(ToolIconButton.Icon.IMAGE, getString(R.string.core_insert_image), view -> launchImportImage()));
        PadNoteUi.addToolbarControl(this, files, iconButton(ToolIconButton.Icon.SAVE,
                getString(R.string.core_save_now), view -> {
            if (!commitInlineTextEditorExcept(null)) return;
            handler.removeCallbacks(delayedSave);
            saveDocument(true);
        }));
        PadNoteUi.addToolbarControl(this, files, iconButton(ToolIconButton.Icon.EXPORT,
                getString(R.string.core_export_note_button), view -> exportCurrentNote()));
        Button outlineButton = pillButton(getString(R.string.core_content_outline_button), BUTTON_QUIET);
        outlineButton.setContentDescription(getString(R.string.core_content_outline_desc));
        outlineButton.setOnClickListener(view -> showContentOutline());
        LinearLayout.LayoutParams outlineParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
        outlineParams.setMargins(dp(2), 0, dp(2), 0);
        files.addView(outlineButton, outlineParams);

        PadNoteUi.addToolbarGroup(this, row, tools);
        PadNoteUi.addToolbarGroup(this, row, colors);
        PadNoteUi.addToolbarGroup(this, row, history);
        PadNoteUi.addToolbarGroup(this, row, selection);
        PadNoteUi.addToolbarGroup(this, row, pages);
        PadNoteUi.addToolbarGroup(this, row, files);

        scroll.addView(row, new HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return scroll;
    }

    private static final class ContentOutlineAction {
        final int pageIndex;
        final String flowId;
        ContentOutlineAction(int pageIndex, String flowId) { this.pageIndex = pageIndex; this.flowId = flowId; }
    }

    private void showContentOutline() {
        if (!restoreCompleted || canvasView == null) {
            Toast.makeText(this, R.string.core_outline_loading, Toast.LENGTH_SHORT).show();
            return;
        }
        for (NoteTextBoxView editor : textBoxViews.values()) {
            if (editor.isInlineEditing()) {
                Toast.makeText(this, R.string.core_outline_edit_first, Toast.LENGTH_SHORT).show();
                return;
            }
        }
        ContentOutlineSnapshot snapshot = canvasView.createContentOutlineSnapshot(currentNoteTitle);
        List<String> labels = new ArrayList<>();
        List<ContentOutlineAction> actions = new ArrayList<>();
        for (ContentOutlineSnapshot.Page page : snapshot.pages) {
            int pageIndex = page.index;
            if (page.hasPdfBackground) {
                labels.add(getString(R.string.core_outline_pdf_page, pageIndex + 1));
                actions.add(new ContentOutlineAction(pageIndex, null));
            }
            for (ContentOutlineSnapshot.Flow flow : page.textFlows) {
                boolean formula = "latex".equalsIgnoreCase(flow.format);
                String excerpt = flow.source.replace('\n', ' ').substring(0,
                        Math.min(120, flow.source.replace('\n', ' ').length()));
                labels.add(getString(formula ? R.string.core_outline_formula_page
                        : R.string.core_outline_markdown_page, pageIndex + 1, excerpt));
                actions.add(new ContentOutlineAction(pageIndex, flow.id));
            }
            for (String imageId : page.imageIds) {
                labels.add(getString(R.string.core_outline_image_page, pageIndex + 1));
                actions.add(new ContentOutlineAction(pageIndex, null));
            }
            if (page.hasHandwriting) {
                labels.add(getString(R.string.core_outline_handwriting_page, pageIndex + 1));
                actions.add(new ContentOutlineAction(pageIndex, null));
            }
            if (labels.isEmpty() || actions.get(actions.size() - 1).pageIndex != pageIndex) {
                labels.add(getString(R.string.core_outline_empty_page, pageIndex + 1));
                actions.add(new ContentOutlineAction(pageIndex, null));
            }
        }
        AlertDialog dialog = ChoiceRows.builder(this).setTitle(R.string.core_outline_title)
                .setAdapter(ChoiceRows.adapter(this, labels.toArray(new String[0])), (shown, which) -> {
                    ContentOutlineAction action = actions.get(which);
                    if (action.flowId == null) { canvasView.goToPage(action.pageIndex); return; }
                    for (NoteTextBox box : canvasView.getTextBoxes()) {
                        if (action.flowId.equals(box.flowId) && box.flowIndex == 0) {
                            canvasView.goToPage(action.pageIndex);
                            beginInlineTextEditing(box.id);
                            return;
                        }
                    }
                    Toast.makeText(this, R.string.core_outline_missing_text, Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton(R.string.core_outline_copy_markdown, (shown, which) -> copyContentOutline(snapshot.markdown()))
                .setPositiveButton(R.string.core_outline_export_markdown, (shown, which) -> launchContentOutlineExport(snapshot))
                .setNegativeButton(getString(R.string.core_close), null).create();
        dialog.show();
    }

    private void copyContentOutline(String markdown) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null) {
            Toast.makeText(this, R.string.core_outline_clipboard_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.core_outline_clip_label), markdown));
        Toast.makeText(this, R.string.core_outline_copied, Toast.LENGTH_SHORT).show();
    }

    private void launchContentOutlineExport(ContentOutlineSnapshot snapshot) {
        pendingContentOutlineMarkdown = snapshot.markdown();
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/markdown");
        intent.putExtra(Intent.EXTRA_TITLE, safeFileName(currentNoteTitle)
                + getString(R.string.core_outline_filename_suffix) + ".md");
        startActivityForResult(intent, REQUEST_EXPORT_CONTENT_OUTLINE);
    }

    private void exportContentOutlineToUri(android.net.Uri uri) {
        String frozenMarkdown = pendingContentOutlineMarkdown;
        pendingContentOutlineMarkdown = null;
        if (frozenMarkdown == null) return;
        storageExecutor.execute(() -> {
            try {
                try (OutputStream output = getContentResolver().openOutputStream(uri)) {
                    if (output == null) throw new java.io.IOException("EXPORT_DESTINATION_UNAVAILABLE");
                    output.write(frozenMarkdown.getBytes(StandardCharsets.UTF_8));
                    output.flush();
                }
                // Success is announced only after close() has completed successfully.
                runOnUiThread(() -> Toast.makeText(this, R.string.core_outline_exported, Toast.LENGTH_SHORT).show());
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.core_outline_export_failed, safeError(error)), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showPageActions() {
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setPadding(dp(12), dp(8), dp(12), dp(8));
        final AlertDialog[] pageDialog = new AlertDialog[1];
        for (int index = 0; index < canvasView.getPageCount(); index++) {
            final int page = index;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            byte[] png = canvasView.renderPagePng(page, 220);
            if (png != null) {
                ImageView preview = new ImageView(this);
                preview.setImageBitmap(BitmapFactory.decodeByteArray(png, 0, png.length));
                preview.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                preview.setBackgroundColor(Color.rgb(245, 244, 239));
                preview.setContentDescription(getString(R.string.core_page_thumbnail_desc, page + 1));
                preview.setOnClickListener(view -> canvasView.goToPage(page));
                item.addView(preview, new LinearLayout.LayoutParams(dp(150), dp(190)));
            }
            TextView label = text(getString(R.string.core_page_number_label, page + 1), 12, INK_COLOR);
            label.setGravity(Gravity.CENTER);
            item.addView(label, new LinearLayout.LayoutParams(dp(150), dp(30)));
            Button copy = pillButton(getString(R.string.core_page_copy), BUTTON_TONAL);
            copy.setOnClickListener(view -> { canvasView.duplicatePage(page); pageDialog[0].dismiss(); showPageActions(); });
            Button delete = pillButton(getString(R.string.core_delete), BUTTON_DANGER);
            delete.setOnClickListener(view -> { canvasView.deletePage(page); pageDialog[0].dismiss(); showPageActions(); });
            Button up = pillButton("↑", BUTTON_QUIET);
            up.setContentDescription(getString(R.string.core_page_move_up));
            up.setOnClickListener(view -> { canvasView.movePage(page, page - 1); pageDialog[0].dismiss(); showPageActions(); });
            Button down = pillButton("↓", BUTTON_QUIET);
            down.setContentDescription(getString(R.string.core_page_move_down));
            down.setOnClickListener(view -> { canvasView.movePage(page, page + 1); pageDialog[0].dismiss(); showPageActions(); });
            LinearLayout actions = new LinearLayout(this);
            actions.addView(copy, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            actions.addView(delete, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            item.addView(actions, new LinearLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout reorder = new LinearLayout(this);
            reorder.addView(up, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            reorder.addView(down, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            item.addView(reorder, new LinearLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams itemParams = new LinearLayout.LayoutParams(dp(160), ViewGroup.LayoutParams.WRAP_CONTENT);
            itemParams.setMargins(dp(4), 0, dp(4), 0);
            strip.addView(item, itemParams);
        }
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(strip);
        pageDialog[0] = new AlertDialog.Builder(this).setTitle(R.string.core_page_manager_title).setView(scroll)
                .setNeutralButton(R.string.figure_plot_function, (dialog, which) -> showFunctionPlotDialog())
                .setNegativeButton(R.string.figure_examples, (dialog, which) -> showFigureExamples())
                .setPositiveButton(getString(R.string.core_close), null).create();
        pageDialog[0].show();
    }

    private void showFigureExamples() {
        String[] choices = { getString(R.string.figure_graph_example), getString(R.string.figure_branch_example), getString(R.string.figure_plot_function) };
        new AlertDialog.Builder(this).setTitle(R.string.figure_examples).setItems(choices, (dialog, which) -> {
            if (which == 2) { showFunctionPlotDialog(); return; }
            if (canvasView == null || !restoreCompleted || !commitInlineTextEditorExcept(null)) return;
            PaperFigure example;
            if (which == 0) {
                example = PaperFigure.quadratic(choices[0], 0, -4, 4, .25);
            } else {
                example = PaperFigure.branches(choices[1], java.util.Arrays.asList(
                        new PaperFigure.Branch("positive", "Δ > 0", "b² − 4ac > 0", getString(R.string.figure_two_roots)),
                        new PaperFigure.Branch("zero", "Δ = 0", "b² − 4ac = 0", getString(R.string.figure_one_root)),
                        new PaperFigure.Branch("negative", "Δ < 0", "b² − 4ac < 0", getString(R.string.figure_no_roots))), "positive");
            }
            try {
                JSONObject placement = new JSONObject().put("page", canvasView.getCurrentPageIndexForUi() + 1);
                JSONObject args = new JSONObject().put("placement", placement).put("figure", example.toJson());
                NoteTool.Result result = NoteTools.createDefault().invoke("draw_interactive_figure", args,
                        canvasView.createToolContext(null), NoteTool.Permission.CREATE_IN_FREE_SPACE);
                if (result.ok) {
                    org.json.JSONArray pages = result.payload.optJSONArray("occupiedPages");
                    if (pages != null && pages.length() > 0) canvasView.goToPage(pages.optInt(0, 1) - 1);
                } else Toast.makeText(this, result.summary, Toast.LENGTH_LONG).show();
            } catch (JSONException invalid) { throw new IllegalStateException(invalid); }
        }).show();
    }

    private void showFunctionPlotDialog() {
        showFunctionPlotDialog(canvasView == null ? null : canvasView.singleSelectedMathFormula(), false);
    }

    private void showFunctionPlotDialog(String prefill, boolean relativeToSelection) {
        showFunctionPlotDialog(prefill,relativeToSelection,null);
    }

    private void showFunctionPlotDialog(String prefill, boolean relativeToSelection, NoteTextBox editingFigure) {
        if (canvasView == null || !restoreCompleted || !commitInlineTextEditorExcept(null)) return;
        LinearLayout content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL); content.setPadding(dp(20),dp(8),dp(20),dp(4));
        EditText formula = new EditText(this); formula.setSingleLine(true); formula.setHint("sin(x) + x/3"); formula.setText(prefill == null ? (relativeToSelection ? "" : "x^2 - 4") : prefill);
        content.addView(formula);
        LinearLayout range=new LinearLayout(this); EditText xmin=new EditText(this),xmax=new EditText(this); xmin.setSingleLine(true);xmax.setSingleLine(true);xmin.setHint(R.string.figure_x_min);xmax.setHint(R.string.figure_x_max);xmin.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL|android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);xmax.setInputType(xmin.getInputType()); PaperFigure original=editingFigure==null?null:PaperFigure.parseBlock(editingFigure.displaySource());xmin.setText(original==null?"-10":Double.toString(original.min));xmax.setText(original==null?"10":Double.toString(original.max));range.addView(xmin,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));range.addView(xmax,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));content.addView(range);
        TextView help = text(getString(R.string.figure_plot_help),12,INK_COLOR); content.addView(help);
        PaperFigureView preview = new PaperFigureView(this); LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(210)); content.addView(preview,pp);
        Runnable refresh=()->{try{double lo=Double.parseDouble(xmin.getText().toString()),hi=Double.parseDouble(xmax.getText().toString());preview.bind(PaperFigure.function("y = f(x)",formula.getText().toString(),lo,hi),false,null);help.setText(R.string.figure_plot_help);}catch(RuntimeException bad){help.setText(R.string.figure_plot_invalid);}};
        android.text.TextWatcher watcher=new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int before,int count){refresh.run();}public void afterTextChanged(android.text.Editable e){}}; formula.addTextChangedListener(watcher);xmin.addTextChangedListener(watcher);xmax.addTextChangedListener(watcher); refresh.run();
        new AlertDialog.Builder(this).setTitle(R.string.figure_plot_title).setView(content).setNegativeButton(R.string.core_close,null).setPositiveButton(editingFigure==null?R.string.figure_plot_insert:R.string.figure_save_edit,(d,w)->{
            try { PaperFigure f=PaperFigure.function("y = f(x)",formula.getText().toString(),Double.parseDouble(xmin.getText().toString()),Double.parseDouble(xmax.getText().toString())); if(editingFigure!=null){NoteCanvasView.TextEditResult update=canvasView.updatePaperFigure(editingFigure,f);showManualChangeRejected(update);return;} JSONObject placement=relativeToSelection?new JSONObject().put("relativeTo","selection"):new JSONObject().put("page",canvasView.getCurrentPageIndexForUi()+1); NoteTool.Result result=NoteTools.createDefault().invoke("draw_interactive_figure",new JSONObject().put("placement",placement).put("figure",f.toJson()),canvasView.createToolContext(relativeToSelection?canvasView.getSelectionBoundsForUi():null),NoteTool.Permission.CREATE_IN_FREE_SPACE); if(result.ok){org.json.JSONArray pages=result.payload.optJSONArray("occupiedPages");if(pages!=null&&pages.length()>0)canvasView.goToPage(pages.optInt(0,1)-1);}else Toast.makeText(this,result.summary,Toast.LENGTH_LONG).show(); }catch(Exception bad){Toast.makeText(this,R.string.figure_plot_invalid,Toast.LENGTH_SHORT).show();}
        }).show();
    }

    private void showTextBoxEditor(NoteTextBox existing) {
        showTextBoxEditor(existing, false);
    }

    @SuppressLint({"SetTextI18n", "HardcodedText"})
    private void showTextBoxEditor(NoteTextBox existing, boolean newlyInserted) {
        if (!restoreCompleted || canvasView == null) {
            Toast.makeText(this, R.string.core_outline_loading, Toast.LENGTH_SHORT).show();
            return;
        }
        if (hasPendingManualDraftClear(currentNoteId)) {
            Toast.makeText(this, R.string.core_manual_draft_cleanup_running, Toast.LENGTH_LONG).show();
            return;
        }
        if (unresolvedManualDraftNoteIds.contains(currentNoteId)) {
            offerManualDraftRecovery(currentNoteId);
            return;
        }
        if (!commitInlineTextEditorExcept(null)) return;
        NoteTextBox.Format initialFormat = existing == null
                ? NoteTextBox.Format.LATEX : existing.format;
        NoteTextBox.Format[] selectedFormat = new NoteTextBox.Format[]{initialFormat};
        CompiledTextWebView[] previewView = new CompiledTextWebView[1];
        boolean[] insertionCompleted = new boolean[]{false};
        boolean[] dialogCommitted = new boolean[]{false};
        boolean[] explicitCancel = new boolean[]{false};

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24), dp(8), dp(24), dp(10));
        body.setMinimumWidth(dp(560));

        TextView formatTitle = text(getString(R.string.core_text_compile_format), 13, Color.rgb(89, 102, 114));
        body.addView(formatTitle);
        LinearLayout formatRow = new LinearLayout(this);
        formatRow.setOrientation(LinearLayout.HORIZONTAL);
        formatRow.setPadding(0, dp(7), 0, dp(10));
        Button latexButton = new Button(this);
        latexButton.setText(R.string.core_text_latex_default);
        latexButton.setAllCaps(false);
        Button markdownButton = new Button(this);
        markdownButton.setText(R.string.core_text_markdown_format);
        markdownButton.setAllCaps(false);
        formatRow.addView(latexButton, new LinearLayout.LayoutParams(0, dp(46), 1f));
        LinearLayout.LayoutParams markdownParams = new LinearLayout.LayoutParams(0, dp(46), 1f);
        markdownParams.setMargins(dp(10), 0, 0, 0);
        formatRow.addView(markdownButton, markdownParams);
        body.addView(formatRow);

        EditText sourceInput = new EditText(this);
        sourceInput.setText(existing == null ? "" : existing.source);
        sourceInput.setHint(initialFormat == NoteTextBox.Format.LATEX
                ? getString(R.string.core_text_latex_hint)
                : getString(R.string.core_text_markdown_hint));
        sourceInput.setTextSize(16);
        sourceInput.setTextColor(INK_COLOR);
        sourceInput.setHintTextColor(Color.rgb(133, 143, 151));
        sourceInput.setGravity(Gravity.TOP | Gravity.START);
        sourceInput.setTypeface(Typeface.MONOSPACE);
        sourceInput.setInputType(InputType.TYPE_CLASS_TEXT |
                InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        sourceInput.setFilters(new InputFilter[]{new ManualDraftInputFilter(this)});
        sourceInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        sourceInput.setBackground(roundedBackground(Color.rgb(253, 252, 248),
                Color.rgb(188, 199, 207), 10));
        body.addView(sourceInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(180)));

        LinearLayout previewTitleRow = new LinearLayout(this);
        previewTitleRow.setGravity(Gravity.CENTER_VERTICAL);
        previewTitleRow.setPadding(0, dp(8), 0, dp(5));
        previewTitleRow.addView(text(getString(R.string.core_text_preview_live),
                13, Color.rgb(89, 102, 114)),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(previewTitleRow);

        FrameLayout previewHost = new FrameLayout(this);
        previewHost.setBackground(roundedBackground(Color.rgb(251, 250, 246),
                Color.rgb(200, 208, 214), 9));
        body.addView(previewHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(160)));

        Runnable updateFormatButtons = () -> {
            boolean latex = selectedFormat[0] == NoteTextBox.Format.LATEX;
            latexButton.setTextColor(latex ? Color.WHITE : INK_COLOR);
            markdownButton.setTextColor(latex ? INK_COLOR : Color.WHITE);
            latexButton.setBackground(roundedBackground(
                    latex ? ACCENT_COLOR : Color.rgb(240, 242, 243),
                    Color.rgb(157, 173, 187), 9));
            markdownButton.setBackground(roundedBackground(
                    latex ? Color.rgb(240, 242, 243) : ACCENT_COLOR,
                    Color.rgb(157, 173, 187), 9));
            sourceInput.setHint(latex ? getString(R.string.core_text_latex_hint)
                    : getString(R.string.core_text_markdown_hint));
        };
        Runnable renderPreview = () -> {
            if (previewView[0] == null) {
                previewView[0] = new CompiledTextWebView(this, selectedFormat[0],
                        sourceInput.getText().toString());
                previewHost.addView(previewView[0], new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                previewView[0].render(selectedFormat[0], sourceInput.getText().toString());
            }
            if (existing != null) {
                NoteTextBoxView pageObject = textBoxViews.get(existing.id);
                if (pageObject != null) {
                    NoteTextBox draft = existing.copy();
                    draft.format = selectedFormat[0];
                    draft.source = sourceInput.getText().toString();
                    pageObject.showDraft(draft);
                }
            }
        };
        latexButton.setOnClickListener(view -> {
            selectedFormat[0] = NoteTextBox.Format.LATEX;
            activeManualDialogFormat = selectedFormat[0];
            updateFormatButtons.run();
            renderPreview.run();
        });
        markdownButton.setOnClickListener(view -> {
            selectedFormat[0] = NoteTextBox.Format.MARKDOWN;
            activeManualDialogFormat = selectedFormat[0];
            updateFormatButtons.run();
            renderPreview.run();
        });
        Runnable[] scheduledPreview = new Runnable[1];
        sourceInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence value, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence value, int start, int before, int count) {
                if (scheduledPreview[0] != null) {
                    handler.removeCallbacks(scheduledPreview[0]);
                }
                scheduledPreview[0] = renderPreview;
                handler.postDelayed(renderPreview, 90);
            }

            @Override
            public void afterTextChanged(Editable value) {
            }
        });
        updateFormatButtons.run();
        renderPreview.run();

        AlertDialog.Builder dialogBuilder = new AlertDialog.Builder(this)
                .setTitle(newlyInserted ? getString(R.string.core_text_insert_title) :
                        (existing == null ? getString(R.string.core_text_add_title)
                                : getString(R.string.core_text_edit_title)))
                .setView(body)
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(newlyInserted ? getString(R.string.core_done) :
                        (existing == null ? getString(R.string.core_text_add_button)
                                : getString(R.string.core_save)), null);
        if (existing != null && !newlyInserted) {
            dialogBuilder.setNeutralButton(R.string.core_text_delete_action, null);
        }
        AlertDialog dialog = dialogBuilder.create();
        dialog.setCancelable(false);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(view -> {
                explicitCancel[0] = true;
                dialog.dismiss();
            });
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                    String source = sourceInput.getText().toString();
                    if (source.isEmpty()) {
                        Toast.makeText(this, R.string.widget_commit_empty_text, Toast.LENGTH_LONG).show();
                        return;
                    }
                    NoteCanvasView.TextEditResult result;
                    try {
                        if (newlyInserted && existing != null) {
                            result = canvasView.commitNewTextBox(existing.id, selectedFormat[0], source);
                        } else if (existing == null) {
                            NoteTextBox created = canvasView.addTextBox(selectedFormat[0], source);
                            if (created == null) {
                                Toast.makeText(this, R.string.widget_render_failed, Toast.LENGTH_LONG).show();
                                return;
                            }
                            selectedTextBoxId = created.id;
                            result = NoteCanvasView.TextEditResult.committed();
                            updateTextBoxOverlays(canvasView.getTextBoxes());
                        } else {
                            result = canvasView.updateTextBox(existing.id, selectedFormat[0], source);
                        }
                    } catch (TextFlowCapacity.Rejection rejected) {
                        Toast.makeText(this, manualFailureString(rejected.failure), Toast.LENGTH_LONG).show();
                        return;
                    } catch (IllegalArgumentException rejected) {
                        Toast.makeText(this, R.string.widget_render_failed, Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (result == null || !result.committed) {
                        Toast.makeText(this, manualFailureString(result == null ? null : result.failure),
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (newlyInserted && existing != null) {
                        insertionCompleted[0] = true;
                        selectedTextBoxId = existing.id;
                        newlyInsertedTextBoxIds.remove(existing.id);
                        queueManualDraftClear(currentNoteId);
                    } else if (existing != null) {
                        selectedTextBoxId = existing.id;
                        queueManualDraftClear(currentNoteId);
                    } else {
                        queueManualDraftClear(currentNoteId);
                    }
                    dialogCommitted[0] = true;
                    dialog.dismiss();
                });
            if (existing != null && !newlyInserted) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
                    dialog.dismiss();
                    confirmDeleteTextBox(existing);
                });
            }
            sourceInput.requestFocus();
            activeManualDialogSource = sourceInput;
            activeManualDialogTarget = existing == null ? null : existing.copy();
            activeManualDialogFormat = selectedFormat[0];
            activeManualDialogNewlyInserted = newlyInserted;
            activeManualDialogSessionId = java.util.UUID.randomUUID().toString();
            activeManualDialogGeneration = 0L;
            activeManualDialogBaseFingerprint = existing == null ? null
                    : ManualTextDraftStore.sourceFingerprint(existing.source);
            if (dialog.getWindow() != null) {
                dialog.getWindow().setSoftInputMode(
                        android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE |
                                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
        });
        dialog.setOnDismissListener(ignored -> {
            if (activeManualDialogSource == sourceInput) {
                activeManualDialogSource = null;
                activeManualDialogTarget = null;
                activeManualDialogFormat = null;
                activeManualDialogSessionId = null;
                activeManualDialogBaseFingerprint = null;
            }
            if (scheduledPreview[0] != null) {
                handler.removeCallbacks(scheduledPreview[0]);
                scheduledPreview[0] = null;
            }
            if (previewView[0] != null) {
                previewView[0].destroy();
                previewView[0] = null;
            }
            if (newlyInserted && existing != null && !insertionCompleted[0]
                    && explicitCancel[0] && !dialogCommitted[0]) {
                if (existing.id.equals(selectedTextBoxId)) {
                    selectedTextBoxId = null;
                }
                if (existing.flowId.equals(selectedTextFlowId)) selectedTextFlowId = null;
                canvasView.discardNewTextBox(existing.id);
            }
            if (explicitCancel[0] && !dialogCommitted[0])
                clearManualDraftAfterExplicitDiscard(currentNoteId);
            if (canvasView != null) {
                updateTextBoxOverlays(canvasView.getTextBoxes());
            }
        });
        dialog.show();
    }

    private int manualFailureString(TextFlowCapacity.Failure failure) {
        if (failure == null) return R.string.widget_render_failed;
        switch (failure) {
            case SOURCE_TOO_LONG: return R.string.canvas_manual_source_limit;
            case RENDER_SOURCE_TOO_LARGE: return R.string.canvas_manual_render_limit;
            case PAGE_LIMIT: return R.string.canvas_manual_page_limit;
            case UNPLACEABLE_BLOCK: return R.string.canvas_manual_unplaceable;
            case UNSUPPORTED_TABLE: return R.string.canvas_manual_table_unsupported;
            case TABLE_EXPANSION_LIMIT: return R.string.canvas_manual_table_expansion_limit;
            case NONE:
            default: return R.string.widget_render_failed;
        }
    }

    private void updateTextBoxOverlays(List<NoteTextBox> textBoxes) {
        if (disposingTextBoxViews || canvasFrame == null || canvasView == null) {
            return;
        }
        // Each NoteTextBoxView owns a WebView, so materialising every fragment of
        // a long flow put dozens of them on screen at once. Only fragments on or
        // next to a visible page get a view; the rest are recycled below and
        // rebuilt when scrolled back into range.
        int firstPage = canvasView.getFirstVisiblePageIndex() - 1;
        int lastPage = canvasView.getLastVisiblePageIndex() + 1;
        Set<String> desiredIds = new HashSet<>();
        for (NoteTextBox textBox : textBoxes) {
            NoteTextBoxView view = textBoxViews.get(textBox.id);
            boolean nearViewport = textBox.pageIndex >= firstPage &&
                    textBox.pageIndex <= lastPage;
            // A flow can span hundreds of pages. Selection is model state; it
            // does not require a WebView for every fragment to stay resident.
            // Pin only the selected fragment (which may host the live editor),
            // while neighbouring fragments are recreated when they return to
            // the viewport.
            boolean keepForSelection = textBox.id.equals(selectedTextBoxId);
            if (!nearViewport && !keepForSelection) {
                continue;
            }
            desiredIds.add(textBox.id);
            if (view == null) {
                view = new NoteTextBoxView(this, new NoteTextBoxView.Listener() {
                    @Override
                    public PaperSource sourceFor(NoteTextBox box) {
                        for (int i = aiVisibleTimeline.size() - 1; i >= 0; i--) {
                            AiConversationStore.VisibleEntry entry = aiVisibleTimeline.get(i);
                            PaperSource source = entry.paperSource();
                            if (source != null && source.noteId.equals(currentNoteId) && entry.createdFlow(box.flowId)) return source;
                        }
                        return null;
                    }

                    @Override public void onSourceRequested(PaperSource source) { showPaperSource(source); }

                    @Override
                    public boolean onFigureChange(NoteTextBox box, PaperFigure updated) {
                        if (hasPendingManualDraftClear(currentNoteId) || unresolvedManualDraftNoteIds.contains(currentNoteId)
                                || !commitInlineTextEditorExcept(box.id)) return false;
                        NoteCanvasView.TextEditResult result = canvasView.updatePaperFigure(box, updated);
                        showManualChangeRejected(result);
                        return result != null && result.committed;
                    }

                    @Override public void onFigureEditRequested(NoteTextBox box, PaperFigure figure) {
                        showFunctionPlotDialog(figure.expression, false, box);
                    }

                    @Override
                    public void onSelect(NoteTextBox selected) {
                    }

                    @Override
                    public boolean onSelectAllowed(NoteTextBox selected) {
                        if (hasPendingManualDraftClear(currentNoteId)) {
                            if (pressureView != null) pressureView.setText(R.string.core_manual_draft_cleanup_running);
                            return false;
                        }
                        if (unresolvedManualDraftNoteIds.contains(currentNoteId)) {
                            offerManualDraftRecovery(currentNoteId);
                            return false;
                        }
                        if (!commitInlineTextEditorExcept(selected.id)) return false;
                        selectedTextBoxId = selected.id;
                        selectedTextFlowId = selected.flowId;
                        canvasView.selectAiTextFragment(selected.id);
                        updateTextBoxOverlays(canvasView.getTextBoxes());
                        if (pressureView != null) {
                            pressureView.setText(R.string.core_textbox_selected_hint);
                        }
                        return true;
                    }

                    @Override
                    public void onEditRequested(NoteTextBox selected) {
                    }

                    @Override
                    public boolean onEditRequestedAllowed(NoteTextBox selected) {
                        return beginInlineTextEditing(selected.id);
                    }

                    @Override
                    public void onMove(NoteTextBox selected, float worldX, float worldY) {
                        showManualChangeRejected(canvasView.moveTextBox(selected.id, worldX, worldY));
                    }

                    @Override
                    public void onMeasuredHeight(NoteTextBox selected,
                                                 float measuredHeightDp) {
                        canvasView.applyMeasuredFragmentHeight(selected.id,
                                selected.renderLayoutEpoch, measuredHeightDp);
                    }

                    @Override
                    public void onScaleToArea(NoteTextBox selected, float worldWidth,
                                              float worldHeight) {
                        showManualChangeRejected(canvasView.scaleTextFlowToArea(
                                selected.id, worldWidth, worldHeight));
                    }

                    @Override
                    public void onDragPreview(NoteTextBox selected, float worldX,
                                              float worldY) {
                        canvasView.previewTextBoxDrag(selected.id, worldX, worldY);
                    }

                    @Override
                    public void onFontSizeChanged(NoteTextBox selected, float fontSizeSp) {
                        showManualChangeRejected(canvasView.setTextFlowFontSize(selected.id, fontSizeSp));
                    }

                    @Override
                    public void onDragPreviewEnded() {
                        canvasView.endTextBoxDragPreview();
                    }

                    @Override
                    public void onResize(NoteTextBox selected, float worldWidth,
                                         float worldHeight) {
                        showManualChangeRejected(canvasView.resizeTextBox(
                                selected.id, worldWidth, worldHeight));
                    }

                    @Override
                    public void onCommit(NoteTextBox selected, NoteTextBox.Format format,
                                         String source, float fontSizeSp,
                                         float lineHeight) {
                    }

                    @Override
                    public NoteCanvasView.TextEditResult onCommitResult(
                            NoteTextBox selected, NoteTextBox.Format format, String source,
                            float fontSizeSp, float lineHeight) {
                        manualCommitInProgressIds.add(selected.id);
                        NoteCanvasView.TextEditResult result;
                        try {
                            if (newlyInsertedTextBoxIds.contains(selected.id)) {
                                result = canvasView.commitNewTextBox(selected.id, format, source,
                                        fontSizeSp, lineHeight);
                            } else {
                                result = canvasView.updateTextBox(selected.id, format, source,
                                        fontSizeSp, lineHeight);
                            }
                        } catch (RuntimeException error) {
                            manualCommitInProgressIds.remove(selected.id);
                            updateTextBoxOverlays(canvasView.getTextBoxes());
                            throw error;
                        }
                        if (result == null || !result.committed) {
                            manualCommitInProgressIds.remove(selected.id);
                            updateTextBoxOverlays(canvasView.getTextBoxes());
                        }
                        return result;
                    }

                    @Override
                    public void onCommitSucceeded(NoteTextBox selected) {
                        manualCommitInProgressIds.remove(selected.id);
                        queueManualDraftClear(currentNoteId);
                        newlyInsertedTextBoxIds.remove(selected.id);
                        selectedTextBoxId = null;
                        selectedTextFlowId = null;
                        updateTextBoxOverlays(canvasView.getTextBoxes());
                        if (pressureView != null) {
                            pressureView.setText(R.string.core_textbox_autoflow_hint);
                        }
                    }

                    @Override
                    public void onCommitRejected(NoteTextBox selected) {
                        checkpointActiveManualEditor();
                    }

                    @Override
                    public void onCancel(NoteTextBox selected) {
                        manualCommitInProgressIds.remove(selected.id);
                        clearManualDraftAfterExplicitDiscard(currentNoteId);
                        if (newlyInsertedTextBoxIds.remove(selected.id)) {
                            selectedTextBoxId = null;
                            selectedTextFlowId = null;
                            canvasView.discardNewTextBox(selected.id);
                        } else {
                            selectedTextBoxId = null;
                            selectedTextFlowId = null;
                            updateTextBoxOverlays(canvasView.getTextBoxes());
                        }
                    }

                    @Override
                    public void onDelete(NoteTextBox selected) {
                        if (newlyInsertedTextBoxIds.remove(selected.id)) {
                            clearManualDraftAfterExplicitDiscard(currentNoteId);
                            selectedTextBoxId = null;
                            selectedTextFlowId = null;
                            canvasView.discardNewTextBox(selected.id);
                        } else {
                            confirmDeleteTextBox(selected);
                        }
                    }

                    @Override
                    public void onTypographySwitchRequested(NoteTextBox selected) {
                        showTypographySwitchPreview(selected);
                    }

                    @Override
                    public int defaultMarkdownProfileVersion() {
                        return canvasView == null ? 1 : canvasView.defaultMarkdownProfileVersion();
                    }
                });
                textBoxViews.put(textBox.id, view);
                canvasFrame.addView(view, new FrameLayout.LayoutParams(dp(360), dp(180)));
            }
            view.bind(textBox, canvasView.getViewportScale(),
                    canvasView.getViewportPanX(), canvasView.getViewportPanY(),
                    textBox.id.equals(selectedTextBoxId) ||
                            textBox.flowId.equals(selectedTextFlowId));
        }
        List<String> removedIds = new ArrayList<>();
        for (String id : textBoxViews.keySet()) {
            if (!desiredIds.contains(id)) {
                removedIds.add(id);
            }
        }
        for (String id : removedIds) {
            if (manualCommitInProgressIds.contains(id)) continue;
            NoteTextBoxView removed = textBoxViews.remove(id);
            if (removed != null) {
                canvasFrame.removeView(removed);
                removed.dispose();
            }
        }
        if (selectedTextBoxId != null && !desiredIds.contains(selectedTextBoxId)) {
            selectedTextBoxId = null;
        }
        if (selectedTextFlowId != null) {
            boolean flowExists = false;
            for (NoteTextBox textBox : textBoxes) {
                if (selectedTextFlowId.equals(textBox.flowId)) {
                    flowExists = true;
                    break;
                }
            }
            if (!flowExists) {
                selectedTextFlowId = null;
            }
        }
        newlyInsertedTextBoxIds.retainAll(desiredIds);
    }

    private boolean beginInlineTextEditing(String textBoxId) {
        if (hasPendingManualDraftClear(currentNoteId)) {
            if (pressureView != null) pressureView.setText(R.string.core_manual_draft_cleanup_running);
            return false;
        }
        if (unresolvedManualDraftNoteIds.contains(currentNoteId)) {
            offerManualDraftRecovery(currentNoteId);
            return false;
        }
        if (!commitInlineTextEditorExcept(textBoxId)) return false;
        canvasView.clearTextBoxSelection();
        selectedTextBoxId = textBoxId;
        NoteTextBoxView boundView = textBoxViews.get(textBoxId);
        NoteTextBox bound = boundView == null ? null : boundView.getBoundTextBox();
        selectedTextFlowId = bound == null ? null : bound.flowId;
        updateTextBoxOverlays(canvasView.getTextBoxes());
        NoteTextBoxView view = textBoxViews.get(textBoxId);
        if (view == null) return false;
        view.beginInlineEditing();
        if (pressureView != null) pressureView.setText(R.string.core_inline_edit_hint);
        return true;
    }

    private void showTypographySwitchPreview(NoteTextBox selected) {
        if (selected == null || canvasView == null || selected.format != NoteTextBox.Format.MARKDOWN ||
                selected.flowId == null || selected.flowId.isEmpty()) return;
        if (saveInFlight || documentRevision != lastSavedRevision ||
                agentResultAppendInFlight || hasPendingManualDraftClear(currentNoteId)) {
            Toast.makeText(this, R.string.canvas_typography_save_first, Toast.LENGTH_LONG).show();
            return;
        }
        if (!commitInlineTextEditorExcept(null) || saveInFlight ||
                documentRevision != lastSavedRevision) {
            Toast.makeText(this, R.string.canvas_typography_save_first, Toast.LENGTH_LONG).show();
            return;
        }
        final int targetProfile = selected.effectiveMarkdownProfileVersion() == 2 ? 1 : 2;
        final NoteCanvasView.TypographySwitchCandidate candidate;
        try { candidate = canvasView.prepareTypographySwitch(selected.flowId, targetProfile); }
        catch (Exception failure) {
            Toast.makeText(this, getString(R.string.canvas_typography_preview_failed,
                    safeError(failure)), Toast.LENGTH_LONG).show();
            return;
        }
        final int[] previewPageCount = {Math.max(candidate.before.getPageCount(),
                candidate.after.getPageCount())};
        final long capturedGeneration = candidate.baseDocumentGeneration;
        final long capturedEditorRevision = documentRevision;
        final long capturedEditorSession = editorSessionGeneration;
        final String capturedNoteId = currentNoteId;
        final String capturedLineage = currentGroupLineage;
        final String capturedGroupRevision = currentGroupRevision;
        final String capturedGroupDigest = currentGroupDigest;
        final String capturedLegacyDigest = currentLegacyBodySha256;

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int side = dp(20);
        content.setPadding(side, dp(8), side, dp(8));
        TextView explanation = text(getString(R.string.canvas_typography_style_only) + "\n" +
                getString(R.string.canvas_typography_compat_warning),
                14, SECONDARY_TEXT);
        content.addView(explanation, matchWrap());
        TextView pageLabel = text(getString(R.string.canvas_typography_preparing), 13, SECONDARY_TEXT);
        pageLabel.setTag("padnote.typography-preview.page-label");
        pageLabel.setGravity(Gravity.CENTER);
        content.addView(pageLabel, matchWrap());
        LinearLayout pages = new LinearLayout(this);
        pages.setOrientation(LinearLayout.VERTICAL);
        ImageView beforeImage = new ImageView(this);
        ImageView afterImage = new ImageView(this);
        beforeImage.setAdjustViewBounds(true);
        afterImage.setAdjustViewBounds(true);
        beforeImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        afterImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        pages.addView(beforeImage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(260)));
        pages.addView(afterImage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(260)));
        content.addView(pages, matchWrap());
        FrameLayout renderHost = new FrameLayout(this);
        content.addView(renderHost, new LinearLayout.LayoutParams(1, 1));
        LinearLayout nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER);
        Button previous = pillButton("‹", BUTTON_PRIMARY);
        Button next = pillButton("›", BUTTON_PRIMARY);
        previous.setContentDescription(getString(R.string.canvas_typography_previous_page));
        next.setContentDescription(getString(R.string.canvas_typography_next_page));
        nav.addView(previous, new LinearLayout.LayoutParams(dp(56), dp(44)));
        nav.addView(next, new LinearLayout.LayoutParams(dp(56), dp(44)));
        content.addView(nav, matchWrap());

        final int[] displayedPage = {0};
        final int[] imageGeneration = {0};
        final Bitmap[] beforeBitmap = {null};
        final Bitmap[] afterBitmap = {null};
        final boolean[] released = {false};
        final boolean[] saving = {false};
        final NoteCanvasView.TypographyPreviewHandle[] previewHandle = {null};
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(targetProfile == 2 ? getString(R.string.canvas_typography_title)
                        : getString(R.string.canvas_typography_apply_old))
                .setView(content)
                .setNegativeButton(R.string.canvas_typography_keep, null)
                .setPositiveButton(targetProfile == 2 ? R.string.canvas_typography_apply_new
                        : R.string.canvas_typography_apply_old, null)
                .create();
        Runnable cleanup = () -> {
            released[0] = true;
            imageGeneration[0]++;
            if (previewHandle[0] != null) previewHandle[0].cancel();
            // These bitmaps may still be referenced by the hardware-backed ImageViews.
            // Detach the views and release our bounded references; stale, never-displayed
            // callback bitmaps are recycled by renderPageForTypography instead.
            beforeBitmap[0] = null; afterBitmap[0] = null;
            beforeImage.setImageDrawable(null); afterImage.setImageDrawable(null);
            candidate.before.close(); candidate.after.close();
        };
        dialog.setOnCancelListener(ignored -> { if (!saving[0]) cleanup.run(); });
        dialog.setOnDismissListener(ignored -> { if (!released[0]) cleanup.run(); });
        dialog.show();
        Button accept = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        accept.setEnabled(false);
        accept.setOnClickListener(view -> {
            if (saving[0]) return;
            if (released[0] || documentRevision != capturedEditorRevision ||
                    editorSessionGeneration != capturedEditorSession ||
                    !java.util.Objects.equals(currentNoteId, capturedNoteId) ||
                    !java.util.Objects.equals(currentGroupLineage, capturedLineage) ||
                    !java.util.Objects.equals(currentGroupRevision, capturedGroupRevision) ||
                    !java.util.Objects.equals(currentGroupDigest, capturedGroupDigest) ||
                !java.util.Objects.equals(currentLegacyBodySha256, capturedLegacyDigest) ||
                    canvasView.documentGeneration() != capturedGeneration) {
                Toast.makeText(this, R.string.canvas_typography_stale, Toast.LENGTH_LONG).show();
                dialog.dismiss();
                return;
            }
            saving[0] = true;
            accept.setEnabled(false);
            dialog.setCancelable(false);
            dialog.setCanceledOnTouchOutside(false);
            saveTypographyCandidate(candidate, capturedEditorRevision, capturedEditorSession,
                    capturedNoteId, capturedLineage, capturedGroupRevision, capturedGroupDigest,
                    capturedLegacyDigest, dialog, cleanup, () -> saving[0] = false);
        });

        java.util.function.IntConsumer showPage = page -> {
            if (released[0] || page < 0 || page >= previewPageCount[0]) return;
            displayedPage[0] = page;
            int generation = ++imageGeneration[0];
            previous.setEnabled(false);
            next.setEnabled(false);
            accept.setEnabled(false);
            pageLabel.setText(getString(R.string.canvas_typography_page,
                    page + 1, previewPageCount[0]) + "\n" +
                    getString(R.string.canvas_typography_old) + " / " +
                    getString(R.string.canvas_typography_new));
            beforeBitmap[0] = null; afterBitmap[0] = null;
            beforeImage.setImageDrawable(null); afterImage.setImageDrawable(null);
            boolean hasBefore = page < candidate.before.getPageCount();
            boolean hasAfter = page < candidate.after.getPageCount();
            beforeImage.setBackgroundColor(Color.WHITE);
            afterImage.setBackgroundColor(Color.WHITE);
            TypographyErrorCallback pageFailure = error -> {
                if (released[0] || imageGeneration[0] != generation) return;
                pageLabel.setText(getString(R.string.canvas_typography_preview_failed,
                        safeError(error)));
                previous.setEnabled(page > 0);
                next.setEnabled(page + 1 < previewPageCount[0]);
                // Keep confirmation disabled after any render error.
                accept.setEnabled(false);
            };
            Runnable pageReady = () -> {
                if (released[0] || imageGeneration[0] != generation) return;
                previous.setEnabled(page > 0);
                next.setEnabled(page + 1 < previewPageCount[0]);
                accept.setEnabled(true);
            };
            if (hasBefore && hasAfter) {
                renderPageForTypography(candidate.before, page, renderHost, generation,
                        imageGeneration, released, bitmap -> {
                            beforeBitmap[0] = bitmap; beforeImage.setImageBitmap(bitmap);
                            renderPageForTypography(candidate.after, page, renderHost, generation,
                                    imageGeneration, released, newer -> {
                                        afterBitmap[0] = newer; afterImage.setImageBitmap(newer);
                                        pageReady.run();
                                    }, pageFailure);
                        }, pageFailure);
            } else if (hasBefore) {
                renderPageForTypography(candidate.before, page, renderHost, generation,
                        imageGeneration, released, bitmap -> {
                            beforeBitmap[0] = bitmap; beforeImage.setImageBitmap(bitmap);
                            pageReady.run();
                        }, pageFailure);
            } else if (hasAfter) {
                renderPageForTypography(candidate.after, page, renderHost, generation,
                        imageGeneration, released, bitmap -> {
                            afterBitmap[0] = bitmap; afterImage.setImageBitmap(bitmap);
                            pageReady.run();
                        }, pageFailure);
            }
        };
        previous.setOnClickListener(view -> showPage.accept(Math.max(0, displayedPage[0] - 1)));
        next.setOnClickListener(view -> showPage.accept(Math.min(
                previewPageCount[0] - 1, displayedPage[0] + 1)));
        previous.setEnabled(false);
        next.setEnabled(false);
        previewHandle[0] = canvasView.prepareTypographySwitchPreviewAsync(candidate,
                renderHost, new NoteCanvasView.TypographyPreparationCallback() {
                    @Override public void onReady(NoteCanvasView.TypographySwitchCandidate ready) {
                        if (released[0]) return;
                        // The preparation handle has already rendered and refined both detached
                        // full-paper snapshots. Keep the live-document generation and after
                        // measurement gates here, then render only the page the user opens.
                        if (canvasView.documentGeneration() != ready.baseDocumentGeneration) {
                            pageLabel.setText(R.string.canvas_typography_stale);
                            return;
                        }
                        if (!canvasView.validateTypographyMeasurements(ready, ready.after)) {
                            pageLabel.setText(R.string.canvas_typography_measurement_failed);
                            return;
                        }
                        previewPageCount[0] = Math.max(ready.before.getPageCount(),
                                ready.after.getPageCount());
                        showPage.accept(ready.layouts.get(0).pageIndex);
                    }

                    @Override public void onFailure(Exception error) {
                        if (!released[0]) pageLabel.setText(getString(
                                R.string.canvas_typography_preview_failed, safeError(error)));
                    }
                });
    }

    private interface TypographyBitmapCallback { void onBitmap(Bitmap bitmap); }
    private interface TypographyErrorCallback { void onFailure(Exception error); }

    private void renderPageForTypography(NoteCanvasView.PdfExportSnapshot snapshot, int page,
            FrameLayout host, int generation, int[] currentGeneration, boolean[] released,
            TypographyBitmapCallback ready, TypographyErrorCallback failure) {
        snapshot.renderPageWithTextAsync(page, 1000, host,
                new NoteCanvasView.PdfExportSnapshot.PageCallback() {
                    @Override public void onRendered(Bitmap bitmap) {
                        if (released[0] || currentGeneration[0] != generation) {
                            if (!bitmap.isRecycled()) bitmap.recycle();
                            return;
                        }
                        try { ready.onBitmap(bitmap); }
                        catch (RuntimeException error) {
                            // Ownership transfers before the consumer runs; it may have
                            // attached the bitmap to an ImageView before throwing.
                            failure.onFailure(error);
                        }
                    }
                    @Override public void onFailure(Exception error) {
                        if (!released[0] && currentGeneration[0] == generation) failure.onFailure(error);
                    }
                });
    }

    private void saveTypographyCandidate(NoteCanvasView.TypographySwitchCandidate candidate,
            long expectedEditorRevision, long expectedEditorSession, String noteId,
            String lineage, String revision, String digest, String legacyDigest,
            AlertDialog dialog, Runnable cleanup, Runnable finishSaving) {
        final NoteCanvasView targetCanvas = canvasView;
        final String noteTitle = currentNoteTitle;
        if (saveInFlight || documentRevision != expectedEditorRevision ||
                editorSessionGeneration != expectedEditorSession ||
                !java.util.Objects.equals(noteId, currentNoteId) ||
                !java.util.Objects.equals(lineage, currentGroupLineage) ||
                !java.util.Objects.equals(revision, currentGroupRevision) ||
                !java.util.Objects.equals(digest, currentGroupDigest) ||
                !java.util.Objects.equals(legacyDigest, currentLegacyBodySha256) ||
                targetCanvas == null || targetCanvas.documentGeneration() != candidate.baseDocumentGeneration) {
            Toast.makeText(this, R.string.canvas_typography_stale, Toast.LENGTH_LONG).show();
            if (finishSaving != null) finishSaving.run();
            dialog.dismiss();
            return;
        }
        final String json;
        try { json = targetCanvas.typographyCandidateJson(candidate, noteId, noteTitle); }
        catch (Exception error) {
            Toast.makeText(this, getString(R.string.canvas_typography_preview_failed,
                    safeError(error)), Toast.LENGTH_LONG).show();
            if (finishSaving != null) finishSaving.run();
            dialog.dismiss();
            return;
        }
        if ((lineage == null || revision == null || digest == null) &&
                (legacyDigest == null || !legacyDigest.matches("[0-9a-f]{64}"))) {
            Toast.makeText(this, R.string.tail_save_baseline_invalid_changes_remain_note,
                    Toast.LENGTH_LONG).show();
            if (finishSaving != null) finishSaving.run();
            dialog.dismiss();
            return;
        }
        saveInFlight = true;
        targetCanvas.setTypographyCasInFlight(true);
        inFlightDocumentRevision = expectedEditorRevision;
        handler.removeCallbacks(delayedSave);
        saveStatusView.setText(R.string.tail_saving);
        storageExecutor.execute(() -> {
            com.padnote.android.streaming.StreamingGroupStore.Snapshot grouped = null;
            NoteStore.VersionedSaveResult legacy = null;
            Exception failure = null;
            try {
                if (lineage != null) {
                    if (revision == null || digest == null) throw new java.io.IOException("GROUP_BASE_INVALID");
                    grouped = new NoteGroupFacade(this).saveEditorRevision(noteId, revision,
                            digest, noteTitle, json);
                } else {
                    legacy = NoteStore.saveLegacyIfBodyMatches(this, noteId, noteTitle, json,
                            legacyDigest);
                }
            } catch (Exception error) { failure = error; }
            final com.padnote.android.streaming.StreamingGroupStore.Snapshot savedGroup = grouped;
            final NoteStore.VersionedSaveResult savedLegacy = legacy;
            final Exception saveFailure = failure;
            runOnUiThread(() -> {
                if (canvasView != targetCanvas || !java.util.Objects.equals(noteId, currentNoteId) ||
                        expectedEditorSession != editorSessionGeneration) {
                    targetCanvas.setTypographyCasInFlight(false);
                    if (finishSaving != null) finishSaving.run();
                    return;
                }
                if (saveFailure != null || targetCanvas.documentGeneration() !=
                        candidate.baseDocumentGeneration) {
                    saveInFlight = false;
                    inFlightDocumentRevision = -1L;
                    targetCanvas.setTypographyCasInFlight(false);
                    saveStatusView.setText(R.string.tail_save_failed_unsaved_changes_retried_exported);
                    Toast.makeText(this, R.string.canvas_typography_stale, Toast.LENGTH_LONG).show();
                    if (finishSaving != null) finishSaving.run();
                    dialog.dismiss();
                    return;
                }
                NoteCanvasView.TextEditResult committed = targetCanvas.commitTypographySwitch(candidate);
                if (!committed.committed) {
                    // The durable CAS already succeeded. A generation mismatch here would
                    // indicate a local mutation escaped the preview guard; do not retry.
                    saveInFlight = false;
                    inFlightDocumentRevision = -1L;
                    targetCanvas.setTypographyCasInFlight(false);
                    saveStatusView.setText(R.string.tail_save_failed_unsaved_changes_retried_exported);
                    if (finishSaving != null) finishSaving.run();
                    dialog.dismiss();
                    return;
                }
                if (savedGroup != null) {
                    currentGroupLineage = savedGroup.lineage;
                    currentGroupRevision = savedGroup.revision;
                    currentGroupDigest = savedGroup.digest;
                }
                if (savedLegacy != null) currentLegacyBodySha256 = savedLegacy.bodySha256;
                saveInFlight = false;
                inFlightDocumentRevision = -1L;
                lastSavedRevision = documentRevision;
                pendingUnsavedJson = null;
                saveStatusView.setText(R.string.tail_saved_device_ready_reopen);
                if (cleanup != null) cleanup.run();
                if (finishSaving != null) finishSaving.run();
                dialog.dismiss();
            });
        });
    }

    private boolean hasPendingManualDraftClear(String noteId) {
        if (noteId != null && manualDraftClearOperationIds.containsKey(noteId)) return true;
        for (PendingManualDraftClear pending : pendingManualDraftClears) {
            if (pending.noteId.equals(noteId)) return true;
        }
        return false;
    }

    /** Avoid waiting on the shared store lock when a synchronous UI-thread draft read/write starts. */
    private void cancelManualDraftClearScansBeforeSynchronousStoreIo() {
        for (AtomicBoolean cancelled : new ArrayList<>(manualDraftClearCancellationByNote.values())) {
            cancelled.set(true);
        }
    }

    private boolean blockForUnresolvedManualDraft() {
        if (hasPendingManualDraftClear(currentNoteId)) {
            if (pressureView != null) pressureView.setText(R.string.core_manual_draft_cleanup_running);
            return true;
        }
        if (!unresolvedManualDraftNoteIds.contains(currentNoteId)) return false;
        offerManualDraftRecovery(currentNoteId);
        return true;
    }

    private void showManualChangeRejected(NoteCanvasView.TextEditResult result) {
        if (result != null && !result.committed) {
            Toast.makeText(this, R.string.canvas_manual_change_rejected, Toast.LENGTH_LONG).show();
        }
    }

    private boolean commitInlineTextEditorExcept(String excludedId) {
        List<NoteTextBoxView> views = new ArrayList<>(textBoxViews.values());
        for (NoteTextBoxView view : views) {
            NoteTextBox bound = view.getBoundTextBox();
            if (view.isInlineEditing() &&
                    (excludedId == null || bound == null || !excludedId.equals(bound.id))) {
                if (!view.commitInlineEditing()) return false;
            }
        }
        return true;
    }

    private boolean commitActiveManualEditor() {
        if (activeManualDialogSource != null) return false;
        return commitInlineTextEditorExcept(null);
    }

    private boolean checkpointActiveManualEditor() {
        if (manualTextDraftStore == null || currentNoteId == null) return false;
        if (activeManualDialogSource != null && activeManualDialogSessionId != null) {
            String source = activeManualDialogSource.getText().toString();
            NoteTextBox target = activeManualDialogTarget;
            String flowId = target == null ? "draft-new-" + activeManualDialogSessionId
                    : target.flowId;
            String fragmentId = target == null ? "draft-new-" + activeManualDialogSessionId
                    : target.id;
            String base = activeManualDialogBaseFingerprint == null
                    ? ManualTextDraftStore.sourceFingerprint("") : activeManualDialogBaseFingerprint;
            ManualTextDraftStore.Draft record = new ManualTextDraftStore.Draft(currentNoteId,
                    flowId, fragmentId, source, activeManualDialogFormat.name(),
                    target == null ? 18f : target.fontSizeSp,
                    target == null ? 1.28f : target.lineHeight,
                    activeManualDialogNewlyInserted, base, activeManualDialogSessionId,
                    ++activeManualDialogGeneration);
            return saveManualDraftCheckpoint(record);
        }
        for (NoteTextBoxView view : new ArrayList<>(textBoxViews.values())) {
            if (!view.isInlineEditing()) continue;
            NoteTextBox bound = view.getBoundTextBox();
            NoteTextBoxView.DraftSnapshot draft = view.snapshotInlineDraft(
                    bound != null && newlyInsertedTextBoxIds.contains(bound.id));
            if (draft == null || bound == null) return false;
            ManualTextDraftStore.Draft record = new ManualTextDraftStore.Draft(
                    currentNoteId, draft.flowId, draft.fragmentId, draft.source, draft.format,
                    draft.fontSizeSp, draft.lineHeight, draft.newlyInserted,
                    draft.baseSourceFingerprint, draft.sessionId, draft.generation);
            return saveManualDraftCheckpoint(record);
        }
        return false;
    }

    private boolean saveManualDraftCheckpoint(ManualTextDraftStore.Draft record) {
        ManualTextDraftStore.DraftToken previous = manualTextDraftTokens.get(record.noteId);
        cancelManualDraftClearScansBeforeSynchronousStoreIo();
        ManualTextDraftStore.SaveResult saved = manualTextDraftStore.checkpointIfChanged(record, previous);
        boolean success = saved.status == ManualTextDraftStore.SaveStatus.SAVED;
        if (success) {
            manualTextDraftTokens.put(record.noteId, saved.token);
            unresolvedManualDraftNoteIds.remove(record.noteId);
            manualDraftCheckpointStatusId = R.string.core_manual_draft_saved;
        } else {
            manualDraftCheckpointStatusId = R.string.core_manual_draft_checkpoint_failed;
        }
        if (pressureView != null) pressureView.setText(manualDraftCheckpointStatusId);
        return success;
    }

    private boolean commitOrCheckpointBeforeLeaving() {
        if (activeManualDialogSource != null) {
            if (!checkpointActiveManualEditor()) return false;
            unresolvedManualDraftNoteIds.add(currentNoteId);
            Toast.makeText(this, R.string.core_manual_draft_saved, Toast.LENGTH_LONG).show();
            return true;
        }
        if (commitInlineTextEditorExcept(null)) return true;
        if (!checkpointActiveManualEditor()) return false;
        unresolvedManualDraftNoteIds.add(currentNoteId);
        Toast.makeText(this, R.string.core_manual_draft_saved, Toast.LENGTH_LONG).show();
        return true;
    }

    private void queueManualDraftClear(String noteId) {
        ManualTextDraftStore.DraftToken token = manualTextDraftTokens.get(noteId);
        if (token == null) return;
        pendingManualDraftClears.removeIf(item -> item.noteId.equals(noteId));
        pendingManualDraftClears.add(new PendingManualDraftClear(noteId, token,
                documentRevision, editorSessionGeneration));
        if (!saveInFlight && lastSavedRevision >= documentRevision) {
            clearManualDraftsSavedThrough(noteId, lastSavedRevision, editorSessionGeneration);
        } else if (noteId.equals(currentNoteId) && editorVisible && restoreCompleted) {
            handler.removeCallbacks(delayedSave);
            saveDocument(false);
        }
    }

    private void clearManualDraftsSavedThrough(String noteId, long savedRevision,
                                               long saveGeneration) {
        if (manualTextDraftStore == null) return;
        for (int index = pendingManualDraftClears.size() - 1; index >= 0; index--) {
            PendingManualDraftClear item = pendingManualDraftClears.get(index);
            if (!item.noteId.equals(noteId) || item.editorSessionGeneration != saveGeneration
                    || item.documentRevision > savedRevision) continue;
            startValidManualDraftClear(item, savedRevision, saveGeneration);
        }
    }

    private void clearManualDraftAfterExplicitDiscard(String noteId) {
        if (manualTextDraftStore == null || noteId == null) return;
        ManualTextDraftStore.DraftToken token = manualTextDraftTokens.get(noteId);
        if (token == null) return;
        pendingManualDraftClears.removeIf(item -> item.noteId.equals(noteId));
        PendingManualDraftClear item = new PendingManualDraftClear(noteId, token,
                documentRevision, editorSessionGeneration);
        pendingManualDraftClears.add(item);
        unresolvedManualDraftNoteIds.remove(noteId);
        startValidManualDraftClear(item, documentRevision, editorSessionGeneration);
    }

    private void startValidManualDraftClear(PendingManualDraftClear item, long savedRevision,
                                             long saveGeneration) {
        if (item == null || manualTextDraftStore == null
                || item.documentRevision > savedRevision
                || item.editorSessionGeneration != saveGeneration
                || manualDraftClearOperationIds.containsKey(item.noteId)) return;
        long operationId = ++manualDraftClearOperationSerial;
        manualDraftClearOperationIds.put(item.noteId, operationId);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        manualDraftClearCancellationByNote.put(item.noteId, cancelled);
        if (item.noteId.equals(currentNoteId) && editorSessionGeneration == saveGeneration
                && pressureView != null) {
            pressureView.setText(R.string.core_manual_draft_cleanup_running);
        }
        try {
            manualDraftRecoveryExecutor.execute(() -> {
                ManualTextDraftStore.ClearStatus status = manualTextDraftStore
                        .clearIfMatches(item.noteId, item.token, cancelled::get);
                handler.post(() -> finishValidManualDraftClear(item, savedRevision,
                        saveGeneration, operationId, cancelled, status));
            });
        } catch (RuntimeException rejected) {
            finishValidManualDraftClear(item, savedRevision, saveGeneration, operationId, cancelled,
                    ManualTextDraftStore.ClearStatus.IO_ERROR);
        }
    }

    private void finishValidManualDraftClear(PendingManualDraftClear item, long savedRevision,
            long saveGeneration, long operationId, AtomicBoolean cancelled,
            ManualTextDraftStore.ClearStatus status) {
        if (item == null || !Long.valueOf(operationId).equals(
                manualDraftClearOperationIds.get(item.noteId))) return;
        manualDraftClearOperationIds.remove(item.noteId);
        if (manualDraftClearCancellationByNote.get(item.noteId) == cancelled) {
            manualDraftClearCancellationByNote.remove(item.noteId);
        }
        boolean itemStillPending = false;
        for (PendingManualDraftClear pending : pendingManualDraftClears) {
            if (pending == item) { itemStillPending = true; break; }
        }
        if (!itemStillPending) {
            clearManualDraftsSavedThrough(item.noteId, savedRevision, saveGeneration);
            return;
        }
        boolean tokenStillCurrent = item.token.equals(manualTextDraftTokens.get(item.noteId));
        if (item.documentRevision <= savedRevision
                && item.editorSessionGeneration == saveGeneration) {
            if (status == ManualTextDraftStore.ClearStatus.CLEARED
                    || status == ManualTextDraftStore.ClearStatus.NOT_FOUND) {
                pendingManualDraftClears.removeIf(pending -> pending == item);
                if (tokenStillCurrent) {
                    manualTextDraftTokens.remove(item.noteId);
                    unresolvedManualDraftNoteIds.remove(item.noteId);
                }
            } else if (!tokenStillCurrent) {
                // The operation only owned the old token. Let a newer checkpoint proceed.
                pendingManualDraftClears.removeIf(pending -> pending == item);
            } else {
                pendingManualDraftClears.removeIf(pending -> pending == item);
                unresolvedManualDraftNoteIds.add(item.noteId);
            }
        }
        if (item.noteId.equals(currentNoteId) && editorSessionGeneration == saveGeneration
                && editorVisible && restoreCompleted && !isFinishing() && !isDestroyed()
                && pressureView != null) {
            if (status == ManualTextDraftStore.ClearStatus.CLEARED
                    || status == ManualTextDraftStore.ClearStatus.NOT_FOUND) {
                pressureView.setText(R.string.core_manual_draft_cleanup_complete);
            } else if (status == ManualTextDraftStore.ClearStatus.CANCELLED) {
                pressureView.setText(R.string.core_manual_draft_check_cancelled);
            } else {
                pressureView.setText(R.string.core_manual_draft_cleanup_failed);
            }
        }
    }

    private long nextManualDraftRecoveryRequest(String noteId) {
        long requestId = ++manualDraftRecoveryRequestSerial;
        pendingManualDraftRecoveryNoteId = noteId;
        pendingInvalidDraftDiscardToken = null;
        pendingInvalidDraftDiscardNoteId = null;
        return requestId;
    }

    private boolean isManualDraftRecoveryCurrent(String noteId, long sessionGeneration,
                                                  long requestId) {
        return requestId == manualDraftRecoveryRequestSerial
                && noteId != null && noteId.equals(pendingManualDraftRecoveryNoteId)
                && noteId.equals(currentNoteId) && editorSessionGeneration == sessionGeneration
                && editorVisible && restoreCompleted && !isFinishing() && !isDestroyed();
    }

    private void restoreManualDraftCheckingStatus(long requestId) {
        if (requestId < 0 || requestId != manualDraftCheckingStatusRequestId) return;
        if (pressureView != null && pressureView.getText() != null
                && getString(R.string.core_manual_draft_checking)
                        .contentEquals(pressureView.getText())) {
            pressureView.setText(manualDraftPreviousPressureStatus == null
                    ? "" : manualDraftPreviousPressureStatus);
        }
        manualDraftCheckingStatusRequestId = -1L;
        manualDraftPreviousPressureStatus = null;
    }

    private void clearManualDraftRecoveryIfCurrent(String noteId, long requestId) {
        if (requestId != manualDraftRecoveryRequestSerial
                || !noteId.equals(pendingManualDraftRecoveryNoteId)) return;
        pendingManualDraftRecoveryNoteId = null;
        if (noteId.equals(pendingInvalidDraftDiscardNoteId)) {
            pendingInvalidDraftDiscardNoteId = null;
            pendingInvalidDraftDiscardToken = null;
        }
        activeManualDraftRecoveryDialog = null;
    }

    /** Invalidates stale UI callbacks. Store cancellation is honored only before family deletion
     * starts; after its commit point the store completes the ordered removal. */
    private void cancelManualDraftRecoveryForContextChange() {
        restoreManualDraftCheckingStatus(manualDraftCheckingStatusRequestId);
        manualDraftRecoveryRequestSerial++;
        AtomicBoolean cancelled = activeManualDraftInspectionCancelled;
        if (cancelled != null) cancelled.set(true);
        AtomicBoolean discardCancelled = activeManualDraftDiscardCancelled;
        if (discardCancelled != null) discardCancelled.set(true);
        activeManualDraftDiscardCancelled = null;
        for (AtomicBoolean clearCancelled : manualDraftClearCancellationByNote.values()) {
            clearCancelled.set(true);
        }
        Future<?> future = activeManualDraftInspectionFuture;
        if (future != null) future.cancel(true);
        activeManualDraftInspectionCancelled = null;
        activeManualDraftInspectionFuture = null;
        pendingManualDraftRecoveryNoteId = null;
        pendingInvalidDraftDiscardNoteId = null;
        pendingInvalidDraftDiscardToken = null;
        android.app.Dialog dialog = activeManualDraftRecoveryDialog;
        activeManualDraftRecoveryDialog = null;
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
    }

    private void startInvalidManualDraftInspection(String noteId, long sessionGeneration,
                                                    long previousRequestId) {
        if (!isManualDraftRecoveryCurrent(noteId, sessionGeneration, previousRequestId)) return;
        long requestId = nextManualDraftRecoveryRequest(noteId);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        activeManualDraftInspectionCancelled = cancelled;
        ProgressDialog progress = new ProgressDialog(this);
        progress.setTitle(R.string.core_manual_draft_invalid_title);
        progress.setMessage(getString(R.string.core_manual_draft_checking));
        progress.setIndeterminate(true);
        progress.setCancelable(true);
        progress.setButton(ProgressDialog.BUTTON_NEGATIVE, getString(R.string.core_manual_draft_later),
                (dialog, which) -> cancelInvalidManualDraftInspection(noteId, requestId, cancelled));
        progress.setOnCancelListener(dialog ->
                cancelInvalidManualDraftInspection(noteId, requestId, cancelled));
        progress.setOnDismissListener(dialog -> {
            if (activeManualDraftRecoveryDialog == dialog) activeManualDraftRecoveryDialog = null;
        });
        activeManualDraftRecoveryDialog = progress;
        progress.show();
        try {
            activeManualDraftInspectionFuture = manualDraftRecoveryExecutor.submit(() -> {
                ManualTextDraftStore.Inspection inspection = manualTextDraftStore
                        .inspectInvalidForDiscard(noteId, cancelled::get);
                handler.post(() -> finishInvalidManualDraftInspection(noteId, sessionGeneration,
                        requestId, cancelled, inspection));
            });
        } catch (RuntimeException rejected) {
            activeManualDraftInspectionCancelled = null;
            activeManualDraftInspectionFuture = null;
            if (progress.isShowing()) progress.dismiss();
            if (isManualDraftRecoveryCurrent(noteId, sessionGeneration, requestId)) {
                showInvalidManualDraftNotice(noteId, sessionGeneration, requestId,
                        R.string.core_manual_draft_check_failed);
            }
        }
    }

    private void cancelInvalidManualDraftInspection(String noteId, long requestId,
                                                     AtomicBoolean cancelled) {
        cancelled.set(true);
        if (requestId != manualDraftRecoveryRequestSerial
                || !noteId.equals(pendingManualDraftRecoveryNoteId)) return;
        restoreManualDraftCheckingStatus(requestId);
        Future<?> future = activeManualDraftInspectionFuture;
        if (future != null) future.cancel(true);
        activeManualDraftInspectionFuture = null;
        activeManualDraftInspectionCancelled = null;
        pendingManualDraftRecoveryNoteId = null;
        pendingInvalidDraftDiscardToken = null;
        pendingInvalidDraftDiscardNoteId = null;
        manualDraftRecoveryRequestSerial++;
        activeManualDraftRecoveryDialog = null;
        unresolvedManualDraftNoteIds.add(noteId);
    }

    private void finishInvalidManualDraftInspection(String noteId, long sessionGeneration,
            long requestId, AtomicBoolean cancelled, ManualTextDraftStore.Inspection inspection) {
        if (!isManualDraftRecoveryCurrent(noteId, sessionGeneration, requestId)) return;
        if (activeManualDraftInspectionCancelled == cancelled) {
            activeManualDraftInspectionCancelled = null;
            activeManualDraftInspectionFuture = null;
        }
        android.app.Dialog progress = activeManualDraftRecoveryDialog;
        activeManualDraftRecoveryDialog = null;
        if (progress != null && progress.isShowing()) progress.dismiss();
        if (inspection == null) {
            showInvalidManualDraftNotice(noteId, sessionGeneration, requestId,
                    R.string.core_manual_draft_check_failed);
            return;
        }
        switch (inspection.status) {
            case READY:
                if (inspection.token == null) {
                    showInvalidManualDraftNotice(noteId, sessionGeneration, requestId,
                            R.string.core_manual_draft_check_failed);
                } else {
                    showInvalidManualDraftDiscardConfirmation(noteId, sessionGeneration,
                            requestId, inspection.token);
                }
                break;
            case NONE:
            case VALID:
            case STALE:
                showInvalidManualDraftNotice(noteId, sessionGeneration, requestId,
                        R.string.core_manual_draft_changed);
                break;
            case TOO_LARGE:
                showInvalidManualDraftNotice(noteId, sessionGeneration, requestId,
                        R.string.core_manual_draft_check_too_large);
                break;
            case TIMED_OUT:
                showInvalidManualDraftNotice(noteId, sessionGeneration, requestId,
                        R.string.core_manual_draft_check_timed_out);
                break;
            case CANCELLED:
                showInvalidManualDraftNotice(noteId, sessionGeneration, requestId,
                        R.string.core_manual_draft_check_cancelled);
                break;
            case IO_ERROR:
            default:
                showInvalidManualDraftNotice(noteId, sessionGeneration, requestId,
                        R.string.core_manual_draft_check_failed);
                break;
        }
    }

    private void showInvalidManualDraftDiscardConfirmation(String noteId, long sessionGeneration,
            long previousRequestId, ManualTextDraftStore.InvalidDiscardToken token) {
        if (!isManualDraftRecoveryCurrent(noteId, sessionGeneration, previousRequestId)) return;
        long requestId = nextManualDraftRecoveryRequest(noteId);
        pendingInvalidDraftDiscardToken = token;
        pendingInvalidDraftDiscardNoteId = noteId;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.core_manual_draft_invalid_title)
                .setMessage(R.string.core_manual_draft_discard_confirm)
                .setNegativeButton(R.string.core_manual_draft_later, null)
                .setPositiveButton(R.string.core_manual_draft_discard,
                        (d, which) -> startInvalidManualDraftDiscard(noteId, sessionGeneration,
                                requestId, token))
                .create();
        dialog.setOnDismissListener(d -> clearManualDraftRecoveryIfCurrent(noteId, requestId));
        activeManualDraftRecoveryDialog = dialog;
        dialog.show();
    }

    private void startInvalidManualDraftDiscard(String noteId, long sessionGeneration,
            long previousRequestId, ManualTextDraftStore.InvalidDiscardToken token) {
        if (!isManualDraftRecoveryCurrent(noteId, sessionGeneration, previousRequestId)
                || token == null || !noteId.equals(pendingInvalidDraftDiscardNoteId)
                || token != pendingInvalidDraftDiscardToken) return;
        long requestId = nextManualDraftRecoveryRequest(noteId);
        long operationId = ++manualDraftClearOperationSerial;
        manualDraftClearOperationIds.put(noteId, operationId);
        unresolvedManualDraftNoteIds.remove(noteId);
        pendingInvalidDraftDiscardToken = token;
        pendingInvalidDraftDiscardNoteId = noteId;
        AtomicBoolean cancelled = new AtomicBoolean(false);
        manualDraftClearCancellationByNote.put(noteId, cancelled);
        activeManualDraftDiscardCancelled = cancelled;
        ManualTextDraftStore.DraftToken knownDraftToken = manualTextDraftTokens.get(noteId);
        ProgressDialog progress = new ProgressDialog(this);
        progress.setTitle(R.string.core_manual_draft_invalid_title);
        progress.setMessage(getString(R.string.core_manual_draft_checking));
        progress.setIndeterminate(true);
        progress.setCancelable(true);
        activeManualDraftRecoveryDialog = progress;
        progress.setOnCancelListener(dialog -> {
            cancelled.set(true);
            if (requestId == manualDraftRecoveryRequestSerial
                    && noteId.equals(pendingManualDraftRecoveryNoteId)) {
                manualDraftRecoveryRequestSerial++;
                pendingManualDraftRecoveryNoteId = null;
                pendingInvalidDraftDiscardToken = null;
                pendingInvalidDraftDiscardNoteId = null;
                activeManualDraftRecoveryDialog = null;
                activeManualDraftDiscardCancelled = null;
            }
        });
        progress.show();
        try {
            // Once the user confirms, do not interrupt the family's compare-and-delete halfway.
            manualDraftRecoveryExecutor.execute(() -> {
                ManualTextDraftStore.ClearStatus status = manualTextDraftStore
                        .clearInvalidIfMatches(noteId, token, cancelled::get);
                handler.post(() -> finishInvalidManualDraftDiscard(noteId, sessionGeneration,
                        requestId, operationId, token, knownDraftToken, cancelled, status));
            });
        } catch (RuntimeException rejected) {
            if (progress.isShowing()) progress.dismiss();
            finishInvalidManualDraftDiscard(noteId, sessionGeneration, requestId, operationId,
                    token, knownDraftToken, cancelled, ManualTextDraftStore.ClearStatus.IO_ERROR);
        }
    }

    private void finishInvalidManualDraftDiscard(String noteId, long sessionGeneration,
            long requestId, long operationId, ManualTextDraftStore.InvalidDiscardToken token,
            ManualTextDraftStore.DraftToken expectedKnownDraftToken, AtomicBoolean cancelled,
            ManualTextDraftStore.ClearStatus status) {
        if (!Long.valueOf(operationId).equals(manualDraftClearOperationIds.get(noteId))) return;
        manualDraftClearOperationIds.remove(noteId);
        if (manualDraftClearCancellationByNote.get(noteId) == cancelled) {
            manualDraftClearCancellationByNote.remove(noteId);
        }
        activeManualDraftDiscardCancelled = null;
        boolean requestCurrent = isManualDraftRecoveryCurrent(noteId, sessionGeneration, requestId);
        android.app.Dialog progress = activeManualDraftRecoveryDialog;
        if (requestCurrent) {
            activeManualDraftRecoveryDialog = null;
            if (progress != null && progress.isShowing()) progress.dismiss();
        }
        if (status == ManualTextDraftStore.ClearStatus.CLEARED
                || status == ManualTextDraftStore.ClearStatus.NOT_FOUND) {
            ManualTextDraftStore.DraftToken currentKnownToken = manualTextDraftTokens.get(noteId);
            boolean knownTokenStillCurrent = expectedKnownDraftToken == null
                    ? currentKnownToken == null : expectedKnownDraftToken.equals(currentKnownToken);
            if (knownTokenStillCurrent) unresolvedManualDraftNoteIds.remove(noteId);
            if (token == pendingInvalidDraftDiscardToken
                    && noteId.equals(pendingInvalidDraftDiscardNoteId)) {
                pendingInvalidDraftDiscardToken = null;
                pendingInvalidDraftDiscardNoteId = null;
            }
            if (knownTokenStillCurrent && expectedKnownDraftToken != null) {
                manualTextDraftTokens.remove(noteId);
            }
            if (requestCurrent) {
                clearManualDraftRecoveryIfCurrent(noteId, requestId);
                Toast.makeText(this, R.string.core_manual_draft_discard_complete,
                        Toast.LENGTH_LONG).show();
            }
            return;
        }
        unresolvedManualDraftNoteIds.add(noteId);
        if (!requestCurrent) return;
        int message;
        switch (status) {
            case STALE:
            case INVALID:
                message = R.string.core_manual_draft_changed;
                break;
            case IO_ERROR:
                message = R.string.core_manual_draft_cleanup_failed;
                break;
            case TOO_LARGE:
                message = R.string.core_manual_draft_check_too_large;
                break;
            case TIMED_OUT:
                message = R.string.core_manual_draft_check_timed_out;
                break;
            case CANCELLED:
                message = R.string.core_manual_draft_check_cancelled;
                break;
            default:
                message = R.string.core_manual_draft_check_failed;
                break;
        }
        showInvalidManualDraftNotice(noteId, sessionGeneration, requestId, message);
    }

    private void showInvalidManualDraftNotice(String noteId, long sessionGeneration,
                                               long previousRequestId, int messageId) {
        if (!isManualDraftRecoveryCurrent(noteId, sessionGeneration, previousRequestId)) return;
        long requestId = nextManualDraftRecoveryRequest(noteId);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.core_manual_draft_invalid_title)
                .setMessage(messageId)
                .setPositiveButton(R.string.core_manual_draft_later, null)
                .create();
        dialog.setOnDismissListener(d -> clearManualDraftRecoveryIfCurrent(noteId, requestId));
        activeManualDraftRecoveryDialog = dialog;
        dialog.show();
    }

    private void offerManualDraftRecovery(String noteId) {
        if (manualTextDraftStore == null || noteId == null || !noteId.equals(currentNoteId)
                || !editorVisible || !restoreCompleted
                || noteId.equals(pendingManualDraftRecoveryNoteId)) return;
        if (hasPendingManualDraftClear(noteId)) {
            if (pressureView != null) pressureView.setText(R.string.core_manual_draft_cleanup_running);
            return;
        }
        long sessionGeneration = editorSessionGeneration;
        long requestId = nextManualDraftRecoveryRequest(noteId);
        // Lock manual editing before the async disk read starts. Until it completes, we do not
        // know whether this note has a recovery draft that must be restored or explicitly kept.
        unresolvedManualDraftNoteIds.add(noteId);
        manualDraftCheckingStatusRequestId = requestId;
        manualDraftPreviousPressureStatus = pressureView == null || pressureView.getText() == null
                ? null : pressureView.getText().toString();
        if (pressureView != null) pressureView.setText(R.string.core_manual_draft_checking);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        activeManualDraftInspectionCancelled = cancelled;
        try {
            activeManualDraftInspectionFuture = manualDraftRecoveryExecutor.submit(() -> {
                ManualTextDraftStore.LoadResult loaded = manualTextDraftStore.load(noteId);
                handler.post(() -> finishManualDraftRecoveryLoad(noteId, sessionGeneration,
                        requestId, cancelled, loaded));
            });
        } catch (RuntimeException rejected) {
            restoreManualDraftCheckingStatus(requestId);
            activeManualDraftInspectionCancelled = null;
            activeManualDraftInspectionFuture = null;
            clearManualDraftRecoveryIfCurrent(noteId, requestId);
            unresolvedManualDraftNoteIds.add(noteId);
            Toast.makeText(this, R.string.core_manual_draft_checkpoint_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void finishManualDraftRecoveryLoad(String noteId, long sessionGeneration,
            long requestId, AtomicBoolean cancelled, ManualTextDraftStore.LoadResult loaded) {
        if (!isManualDraftRecoveryCurrent(noteId, sessionGeneration, requestId)) return;
        restoreManualDraftCheckingStatus(requestId);
        if (activeManualDraftInspectionCancelled == cancelled) {
            activeManualDraftInspectionCancelled = null;
            activeManualDraftInspectionFuture = null;
        }
        if (loaded == null) {
            unresolvedManualDraftNoteIds.add(noteId);
            showInvalidManualDraftNotice(noteId, sessionGeneration, requestId,
                    R.string.core_manual_draft_check_failed);
            return;
        }
        if (loaded.status == ManualTextDraftStore.LoadStatus.NONE) {
            unresolvedManualDraftNoteIds.remove(noteId);
            manualTextDraftTokens.remove(noteId);
            clearManualDraftRecoveryIfCurrent(noteId, requestId);
            return;
        }
        if (loaded.status == ManualTextDraftStore.LoadStatus.IO_ERROR) {
            unresolvedManualDraftNoteIds.add(noteId);
            Toast.makeText(this, R.string.core_manual_draft_checkpoint_failed, Toast.LENGTH_LONG).show();
            clearManualDraftRecoveryIfCurrent(noteId, requestId);
            return;
        }
        if (loaded.status == ManualTextDraftStore.LoadStatus.INVALID) {
            unresolvedManualDraftNoteIds.add(noteId);
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.core_manual_draft_invalid_title)
                    .setMessage(R.string.core_manual_draft_invalid_message)
                    .setNegativeButton(R.string.core_manual_draft_later, (d, w) ->
                            unresolvedManualDraftNoteIds.add(noteId))
                    .setPositiveButton(R.string.core_manual_draft_check, (d, w) ->
                            startInvalidManualDraftInspection(noteId, sessionGeneration, requestId))
                    .create();
            dialog.setOnDismissListener(d -> clearManualDraftRecoveryIfCurrent(noteId, requestId));
            activeManualDraftRecoveryDialog = dialog;
            dialog.show();
            return;
        }
        showValidManualDraftRecovery(noteId, sessionGeneration, requestId, loaded);
    }

    private void showValidManualDraftRecovery(String noteId, long sessionGeneration,
            long requestId, ManualTextDraftStore.LoadResult loaded) {
        if (!isManualDraftRecoveryCurrent(noteId, sessionGeneration, requestId)
                || loaded.status != ManualTextDraftStore.LoadStatus.READY
                || loaded.draft == null || loaded.token == null) return;
        final ManualTextDraftStore.Draft draft = loaded.draft;
        manualTextDraftTokens.put(noteId, loaded.token);
        NoteTextBox found = null;
        for (NoteTextBox candidate : canvasView.getTextBoxes()) {
            if (draft.flowId.equals(candidate.flowId)) {
                if (found == null) found = candidate;
                if (draft.fragmentId.equals(candidate.id)) {
                    found = candidate;
                    break;
                }
            }
        }
        final NoteTextBox current = found;
        boolean alreadySaved = current != null && draft.source.equals(current.source)
                && draft.format.equals(current.format.name())
                && Math.abs(draft.fontSize - current.fontSizeSp) < 0.001f
                && Math.abs(draft.lineHeight - current.lineHeight) < 0.001f;
        boolean baseMatches = current != null && !alreadySaved
                && draft.baseSourceFingerprint.equals(
                        ManualTextDraftStore.sourceFingerprint(current.source));
        unresolvedManualDraftNoteIds.add(noteId);
        if (alreadySaved) {
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.core_manual_draft_recover_title)
                    .setMessage(R.string.core_manual_draft_already_saved)
                    .setNegativeButton(R.string.core_manual_draft_later, null)
                    .setNeutralButton(R.string.core_manual_draft_view_copy, (d, w) -> showManualDraftText(draft.source))
                    .setPositiveButton(R.string.core_manual_draft_discard, (d, w) -> clearManualDraftAfterExplicitDiscard(noteId))
                    .create();
            dialog.setOnDismissListener(d -> clearManualDraftRecoveryIfCurrent(noteId, requestId));
            activeManualDraftRecoveryDialog = dialog;
            dialog.show();
        } else if (baseMatches) {
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.core_manual_draft_recover_title)
                    .setMessage(R.string.core_manual_draft_recover_message)
                    .setNegativeButton(R.string.core_manual_draft_later, null)
                    .setNeutralButton(R.string.core_manual_draft_view_copy, (d, w) -> showManualDraftText(draft.source))
                    .setPositiveButton(R.string.core_manual_draft_restore, (d, w) -> {
                        selectedTextBoxId = current.id;
                        selectedTextFlowId = current.flowId;
                        boolean restorablePlaceholder = draft.newlyInserted && current.source.isEmpty()
                                && draft.baseSourceFingerprint.equals(
                                        ManualTextDraftStore.sourceFingerprint(""));
                        if (restorablePlaceholder) newlyInsertedTextBoxIds.add(current.id);
                        else newlyInsertedTextBoxIds.remove(current.id);
                        updateTextBoxOverlays(canvasView.getTextBoxes());
                        NoteTextBoxView view = textBoxViews.get(current.id);
                        if (view == null) {
                            unresolvedManualDraftNoteIds.add(noteId);
                            Toast.makeText(this, R.string.core_manual_draft_checkpoint_failed,
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        unresolvedManualDraftNoteIds.remove(noteId);
                        NoteTextBox.Format format;
                        try { format = NoteTextBox.Format.valueOf(draft.format); }
                        catch (IllegalArgumentException e) { format = current.format; }
                        view.beginInlineEditingFromDraft(draft.source, format, draft.fontSize,
                                draft.lineHeight, draft.baseSourceFingerprint);
                    }).create();
            dialog.setOnDismissListener(d -> clearManualDraftRecoveryIfCurrent(noteId, requestId));
            activeManualDraftRecoveryDialog = dialog;
            dialog.show();
        } else {
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.core_manual_draft_recover_title)
                    .setMessage(R.string.core_manual_draft_mismatch)
                    .setNegativeButton(R.string.core_manual_draft_later, null)
                    .setNeutralButton(R.string.core_manual_draft_view_copy, (d, w) -> showManualDraftText(draft.source))
                    .setPositiveButton(R.string.core_manual_draft_discard, (d, w) -> clearManualDraftAfterExplicitDiscard(noteId))
                    .create();
            dialog.setOnDismissListener(d -> clearManualDraftRecoveryIfCurrent(noteId, requestId));
            activeManualDraftRecoveryDialog = dialog;
            dialog.show();
        }
    }

    private void showManualDraftText(String source) {
        EditText text = new EditText(this);
        text.setText(source == null ? "" : source);
        text.setTextIsSelectable(true);
        text.setFocusableInTouchMode(true);
        text.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        new AlertDialog.Builder(this).setTitle(R.string.core_manual_draft_view_copy)
                .setView(scroll).setNegativeButton(R.string.core_close, null)
                .setPositiveButton(R.string.core_manual_draft_copy, (d, w) -> {
                    android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                            getSystemService(CLIPBOARD_SERVICE);
                    if (clipboard != null) clipboard.setPrimaryClip(
                            android.content.ClipData.newPlainText("PadNote text draft", source));
                }).show();
    }

    private void confirmDeleteTextBox(NoteTextBox textBox) {
        String formatLabel = getString(textBox.format == NoteTextBox.Format.LATEX
                ? R.string.core_format_latex_label : R.string.core_format_markdown_label);
        new AlertDialog.Builder(this)
                .setTitle(textBox.flowCount > 1
                        ? getString(R.string.core_delete_flow_title)
                        : getString(R.string.core_delete_textbox_title, formatLabel))
                .setMessage(textBox.flowCount > 1
                        ? getString(R.string.core_delete_flow_message, textBox.flowCount)
                        : getString(R.string.core_delete_textbox_message))
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(getString(R.string.core_delete), (dialog, which) -> {
                    newlyInsertedTextBoxIds.remove(textBox.id);
                    if (textBox.id.equals(selectedTextBoxId)) {
                        selectedTextBoxId = null;
                    }
                    if (textBox.flowId.equals(selectedTextFlowId)) {
                        selectedTextFlowId = null;
                    }
                    canvasView.deleteTextBox(textBox.id);
                })
                .show();
    }

    private void disposeTextBoxViews() {
        if (disposingTextBoxViews) return;
        disposingTextBoxViews = true;
        try {
            if (paperNavigationHandoff != null) {
                paperNavigationHandoff.cancelActive();
            }
            // Cancelling an active frame-owned navigation stream reports a
            // viewport update through the canvas listener. Suppress overlay
            // reconciliation for this batch to prevent reentrant recreation.
            for (NoteTextBoxView view : new ArrayList<>(textBoxViews.values())) {
                if (canvasFrame != null) {
                    canvasFrame.removeView(view);
                }
                view.dispose();
            }
            textBoxViews.clear();
            newlyInsertedTextBoxIds.clear();
            manualCommitInProgressIds.clear();
            selectedTextBoxId = null;
            selectedTextFlowId = null;
            canvasFrame = null;
            paperNavigationHandoff = null;
        } finally {
            disposingTextBoxViews = false;
        }
    }

    private View createStatusBar() {
        boolean largeFont = getResources().getConfiguration().fontScale >= 1.3f;
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(largeFont ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        bar.setGravity(largeFont ? Gravity.START : Gravity.CENTER_VERTICAL);
        int verticalPadding = largeFont ? dp(4) : 0;
        bar.setPadding(dp(16), verticalPadding, dp(16), verticalPadding);
        ViewCompat.setOnApplyWindowInsetsListener(bar, (view, insets) -> {
            int navigationBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
            bar.setPadding(dp(16), verticalPadding, dp(16), verticalPadding + navigationBottom);
            return insets;
        });
        bar.setMinimumHeight(dp(38));
        bar.setBackgroundColor(Color.rgb(240, 238, 232));

        saveStatusView = text(getString(R.string.core_status_not_written), 12, Color.rgb(101, 113, 123));
        pressureView = text(getString(R.string.core_pressure_ready), 12, Color.rgb(101, 113, 123));
        if (largeFont) {
            saveStatusView.setMaxLines(2);
            saveStatusView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            pressureView.setMaxLines(1);
            pressureView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            bar.addView(saveStatusView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            bar.addView(pressureView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            bar.addView(saveStatusView, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            bar.addView(pressureView);
        }
        return bar;
    }

    private ToolIconButton iconButton(ToolIconButton.Icon icon, String description,
                                      View.OnClickListener listener) {
        ToolIconButton button = new ToolIconButton(this, icon, description);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(48), dp(48));
        params.setMargins(dp(1), 0, dp(1), 0);
        button.setLayoutParams(params);
        return button;
    }

    private TextView text(String value, float size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private void selectTool(NoteCanvasView.Tool tool) {
        if (!commitInlineTextEditorExcept(null)) return;
        canvasView.setTool(tool);
        canvasView.setHighlighterStyle(highlighterColor, highlighterWidthDp);
        penButton.setSelected(tool == NoteCanvasView.Tool.PEN);
        highlighterButton.setSelected(tool == NoteCanvasView.Tool.HIGHLIGHTER);
        shapeButton.setSelected(tool == NoteCanvasView.Tool.SHAPE);
        textButton.setSelected(tool == NoteCanvasView.Tool.TEXT);
        eraserButton.setSelected(tool == NoteCanvasView.Tool.ERASER);
        lassoButton.setSelected(tool == NoteCanvasView.Tool.LASSO);
    }

    private void showToolSettingsCard(NoteCanvasView.Tool tool, View anchor) {
        if (toolSettingsPopup != null) {
            toolSettingsPopup.dismiss();
        }
        boolean eraser = tool == NoteCanvasView.Tool.ERASER;
        boolean highlighter = tool == NoteCanvasView.Tool.HIGHLIGHTER;
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(16), dp(18), dp(14));

        TextView valueLabel = text("", 15, INK_COLOR);
        valueLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        card.addView(valueLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        StrokeWidthPreviewView preview = new StrokeWidthPreviewView(this);
        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72));
        previewParams.setMargins(0, dp(12), 0, dp(8));
        card.addView(preview, previewParams);

        SeekBar slider = new SeekBar(this);
        if (eraser) {
            slider.setMax(Math.round(MAX_ERASER_SIZE_DP - MIN_ERASER_SIZE_DP));
            slider.setProgress(Math.round(eraserSizeDp - MIN_ERASER_SIZE_DP));
            slider.setContentDescription(getString(R.string.core_eraser_diameter_desc));
        } else if (highlighter) {
            slider.setMax(28);
            slider.setProgress(Math.round(highlighterWidthDp - 4));
            slider.setContentDescription(getString(R.string.core_highlighter_width_desc));
        } else {
            slider.setMax(Math.round((MAX_PEN_WIDTH_DP - MIN_PEN_WIDTH_DP) * 10));
            slider.setProgress(Math.round((penWidthDp - MIN_PEN_WIDTH_DP) * 10));
            slider.setContentDescription(getString(R.string.core_pen_width_desc));
        }
        card.addView(slider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        TextView hint = text(getString(R.string.core_tool_slider_hint), 12, Color.rgb(108, 119, 128));
        hint.setGravity(Gravity.CENTER);
        card.addView(hint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Runnable updateCard = () -> {
            if (eraser) {
                valueLabel.setText(getString(R.string.core_eraser_diameter, eraserSizeDp));
                preview.setPreview(eraserSizeDp, selectedInkColor, true);
            } else if (highlighter) {
                valueLabel.setText(getString(R.string.core_highlighter_width, highlighterWidthDp));
                preview.setPreview(highlighterWidthDp, 0x69000000 | (highlighterColor & 0xffffff), false);
            } else {
                valueLabel.setText(getString(R.string.core_pen_width, penWidthDp));
                preview.setPreview(penWidthDp, selectedInkColor, false);
            }
        };
        updateCard.run();

        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (eraser) {
                    eraserSizeDp = MIN_ERASER_SIZE_DP + progress;
                    canvasView.setEraserSizeDp(eraserSizeDp);
                } else if (highlighter) {
                    highlighterWidthDp = 4 + progress;
                    canvasView.setHighlighterStyle(highlighterColor, highlighterWidthDp);
                } else {
                    penWidthDp = MIN_PEN_WIDTH_DP + progress / 10f;
                    canvasView.setSelectedWidthDp(penWidthDp);
                }
                updateCard.run();
                if (fromUser) {
                    preferences.edit()
                            .putFloat("penWidthDp", penWidthDp)
                            .putFloat("highlighterWidthDp", highlighterWidthDp)
                            .putFloat("eraserSizeDp", eraserSizeDp)
                            .apply();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        GradientDrawable cardBackground = new GradientDrawable();
        cardBackground.setColor(Color.rgb(253, 252, 249));
        cardBackground.setCornerRadius(dp(18));
        cardBackground.setStroke(dp(1), Color.rgb(216, 221, 224));
        card.setBackground(cardBackground);

        toolSettingsPopup = new PopupWindow(card, dp(340),
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        toolSettingsPopup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        toolSettingsPopup.setOutsideTouchable(true);
        toolSettingsPopup.setElevation(dp(10));
        toolSettingsPopup.setOnDismissListener(() -> toolSettingsPopup = null);
        toolSettingsPopup.showAsDropDown(anchor, -dp(4), dp(3));
    }

    private void showColorPalette() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(24), dp(8), dp(24), 0);

        ColorWheelView wheel = new ColorWheelView(this);
        int activeColor = canvasView.getTool() == NoteCanvasView.Tool.HIGHLIGHTER
                ? highlighterColor : selectedInkColor;
        wheel.setColor(activeColor);
        content.addView(wheel, new LinearLayout.LayoutParams(dp(236), dp(236)));

        LinearLayout brightnessRow = new LinearLayout(this);
        brightnessRow.setOrientation(LinearLayout.HORIZONTAL);
        brightnessRow.setGravity(Gravity.CENTER_VERTICAL);
        SizePreviewView preview = new SizePreviewView(this);
        preview.setPreview(24, 24, selectedInkColor, false);
        brightnessRow.addView(preview, new LinearLayout.LayoutParams(dp(42), dp(42)));
        SeekBar brightness = new SeekBar(this);
        brightness.setMax(100);
        brightness.setProgress(Math.round(wheel.getBrightness() * 100));
        brightness.setContentDescription(getString(R.string.core_color_brightness));
        brightnessRow.addView(brightness, new LinearLayout.LayoutParams(0, dp(48), 1f));
        content.addView(brightnessRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final int[] pendingColor = new int[]{activeColor};
        wheel.setListener(color -> {
            pendingColor[0] = color;
            preview.setPreview(24, 24, color, false);
        });
        brightness.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    wheel.setBrightness(progress / 100f);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        new AlertDialog.Builder(this)
                .setTitle(R.string.core_ink_color_title)
                .setView(content)
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(R.string.core_ink_color_use, (dialog, which) -> applyInkColor(pendingColor[0]))
                .show();
    }

    private void applyInkColor(int color) {
        if (canvasView.getTool() == NoteCanvasView.Tool.HIGHLIGHTER) {
            highlighterColor = color;
            canvasView.setHighlighterStyle(color, highlighterWidthDp);
            highlighterButton.setAccentColor(color);
            preferences.edit().putInt("highlighterColor", color).apply();
            updateSwatchSelection();
            return;
        }
        selectedInkColor = color;
        canvasView.setSelectedColor(color);
        paletteButton.setAccentColor(color);
        penButton.setAccentColor(color);
        updateSwatchSelection();
        preferences.edit().putInt("inkColor", color).apply();
        selectTool(NoteCanvasView.Tool.PEN);
    }

    private void updateSwatchSelection() {
        for (ColorSwatchButton swatch : colorSwatches) {
            swatch.setSelected(swatch.getSwatchColor() == selectedInkColor);
        }
    }

    private void flushPendingAiInputDraft() {
        Runnable pending = pendingAiInputDraftWrite;
        if (pending != null) {
            handler.removeCallbacks(pending);
            pending.run();
        }
    }

    private void clearAiInputDraft(String key) {
        if (key == null) return;
        if (key.equals(pendingAiInputDraftKey) && pendingAiInputDraftWrite != null) {
            handler.removeCallbacks(pendingAiInputDraftWrite);
            pendingAiInputDraftWrite = null;
            pendingAiInputDraftKey = null;
        }
        getSharedPreferences("padnote-ai-input-drafts", MODE_PRIVATE).edit().remove(key).apply();
    }

    @SuppressLint("ClickableViewAccessibility")
    private LinearLayout createAiCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setElevation(dp(7));
        GradientDrawable cardBackground = roundedBackground(CARD_COLOR, CARD_STROKE, 20);
        card.setBackground(cardBackground);
        card.setClipToOutline(true);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(12), dp(4), dp(8), dp(4));
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setMinimumHeight(dp(48));
        header.addView(titleRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        header.setBackgroundColor(ACCENT_TINT);

        aiCardTitle = text(getString(R.string.ai_card_drag), 15, INK_COLOR);
        aiCardTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        aiCardTitle.setGravity(Gravity.CENTER_VERTICAL);
        aiCardTitle.setSingleLine(true);
        aiCardTitle.setContentDescription(getString(R.string.core_ai_title_drag));
        aiCardTitle.setOnTouchListener(this::handleAiCardDrag);
        titleRow.addView(aiCardTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(controls, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout firstControlRow = new LinearLayout(this);
        firstControlRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout secondControlRow = new LinearLayout(this);
        secondControlRow.setOrientation(LinearLayout.HORIZONTAL);
        controls.addView(firstControlRow, matchWrap());
        controls.addView(secondControlRow, matchWrap());
        aiSettingsButton = aiHeaderControl(getString(R.string.core_ai_settings_label), getString(R.string.core_ai_settings_desc));
        aiSettingsButton.setOnClickListener(view -> showAiManagerDialog(null));
        firstControlRow.addView(aiSettingsButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        aiMinimizeButton = aiHeaderControl(getString(R.string.core_ai_minimize), getString(R.string.core_ai_minimize_desc));
        aiMinimizeButton.setOnClickListener(view -> {
            if (paperReturnToChat && aiCardMinimized) returnFromPaperSource();
            else setAiCardMinimized(!aiCardMinimized);
        });
        firstControlRow.addView(aiMinimizeButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView clearConversation = aiHeaderControl(getString(R.string.core_ai_clear), getString(R.string.core_ai_clear_desc));
        clearConversation.setOnClickListener(view -> confirmClearAiConversation());
        secondControlRow.addView(clearConversation, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = aiHeaderControl(getString(R.string.core_close), getString(R.string.core_ai_close_desc));
        close.setOnClickListener(view -> closeAiCard());
        secondControlRow.addView(close, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        aiCardBody = new LinearLayout(this);
        aiCardBody.setOrientation(LinearLayout.VERTICAL);
        aiCardBody.setPadding(dp(14), dp(12), dp(14), dp(12));
        aiConversationScroll = new ScrollView(this);
        aiConversationScroll.setFillViewport(false);
        LinearLayout scrollContent = new LinearLayout(this);
        scrollContent.setOrientation(LinearLayout.VERTICAL);
        aiConversationScroll.addView(scrollContent, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        aiSelectionPreview = new ImageView(this);
        aiSelectionPreview.setContentDescription(getString(R.string.core_ai_selection_image));
        aiSelectionPreview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        aiSelectionPreview.setBackgroundColor(SURFACE_COLOR);
        scrollContent.addView(aiSelectionPreview, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(88)));

        // Keep the conversation immediately below its source preview so written
        // replies have room before optional setup and shortcut controls in the scroll.
        aiConversationView = new LinearLayout(this);
        aiConversationView.setOrientation(LinearLayout.VERTICAL);
        aiConversationView.setPadding(0, dp(8), 0, dp(8));
        scrollContent.addView(aiConversationView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        aiOptions = new LinearLayout(this);
        aiOptions.setOrientation(LinearLayout.VERTICAL);
        aiOptionsToggle = aiHeaderControl(getString(R.string.core_ai_options),
                getString(R.string.core_ai_options));
        aiOptionsToggle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        aiOptionsToggle.setOnClickListener(view -> {
            boolean expanded = aiOptions.getVisibility() == View.VISIBLE;
            aiOptions.setVisibility(expanded ? View.GONE : View.VISIBLE);
            updateAiOptionsToggle();
        });
        aiOptions.setVisibility(View.GONE);

        aiStatusView = text(getString(R.string.core_ai_wait_selection), 12, SECONDARY_TEXT);
        aiStatusView.setPadding(dp(2), dp(7), dp(2), dp(5));
        aiCardBody.addView(aiStatusView);

        LinearLayout outputModeRow = new LinearLayout(this);
        outputModeRow.setOrientation(LinearLayout.HORIZONTAL);
        outputModeRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView outputModeLabel = text(getString(R.string.core_ai_output_display), 12, SECONDARY_TEXT);
        outputModeRow.addView(outputModeLabel,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));
        aiInlineOutputButton = aiCardButton(getString(R.string.core_ai_write_allowed));
        aiInlineOutputButton.setContentDescription(getString(R.string.core_ai_write_desc));
        aiInlineOutputButton.setOnClickListener(view -> setAiOutputInline(true, true));
        outputModeRow.addView(aiInlineOutputButton,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        aiCardOutputButton = aiCardButton(getString(R.string.core_ai_only_card));
        aiCardOutputButton.setContentDescription(getString(R.string.core_ai_only_card_desc));
        aiCardOutputButton.setOnClickListener(view -> setAiOutputInline(false, true));
        LinearLayout.LayoutParams cardModeParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f);
        cardModeParams.setMargins(dp(6), 0, 0, 0);
        outputModeRow.addView(aiCardOutputButton, cardModeParams);
        aiOptions.addView(outputModeRow);

        TextView quickActionsLabel = text(getString(R.string.paper_question_suggestions), 12, SECONDARY_TEXT);
        quickActionsLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        LinearLayout.LayoutParams quickActionsLabelParams = matchWrap();
        quickActionsLabelParams.topMargin = dp(8);
        scrollContent.addView(quickActionsLabel, quickActionsLabelParams);

        LinearLayout presets = new LinearLayout(this);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        aiExplainButton = aiCardButton(getString(R.string.paper_question_region_title));
        aiExplainButton.setOnClickListener(view -> putAiSuggestionInDraft(
                getString(selectionQuestion(false))));
        updateAiSelectionSuggestion();
        aiMarkdownButton = aiCardButton(getString(R.string.core_ai_markdown));
        aiMarkdownButton.setOnClickListener(view -> putAiSuggestionInDraft(
                getString(R.string.core_prompt_markdown)));
        presets.addView(aiExplainButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams markdownParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f);
        markdownParams.setMargins(dp(8), 0, 0, 0);
        presets.addView(aiMarkdownButton, markdownParams);
        scrollContent.addView(presets);

        aiDiagramButton = aiCardButton(getString(R.string.core_ai_diagram));
        aiDiagramButton.setOnClickListener(view -> putAiSuggestionInDraft(
                getString(R.string.core_prompt_diagram)));
        LinearLayout otherSuggestions = new LinearLayout(this);
        Button hintSuggestion = aiCardButton(getString(R.string.paper_hint_option));
        hintSuggestion.setOnClickListener(v -> putAiSuggestionInDraft(getString(R.string.paper_hint_prompt)));
        otherSuggestions.addView(aiDiagramButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        hintParams.leftMargin = dp(8);
        otherSuggestions.addView(hintSuggestion, hintParams);
        scrollContent.addView(otherSuggestions, matchWrap());

        aiMaterialsSummary = text(getString(R.string.core_ai_material_summary), 12, FAINT_TEXT);
        aiMaterialsSummary.setPadding(dp(4), dp(7), dp(4), dp(2));
        scrollContent.addView(aiMaterialsSummary);
        scrollContent.addView(aiOptionsToggle, matchWrap());
        scrollContent.addView(aiOptions, matchWrap());
        LinearLayout materialRow = new LinearLayout(this);
        materialRow.setOrientation(LinearLayout.HORIZONTAL);
        aiMaterialsButton = aiCardButton(getString(R.string.core_ai_extra_materials));
        aiMaterialsButton.setOnClickListener(view -> showAiMaterialPicker());
        materialRow.addView(aiMaterialsButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        aiMaterialsPreviewButton = aiCardButton(getString(R.string.core_ai_preview));
        aiMaterialsPreviewButton.setEnabled(false);
        aiMaterialsPreviewButton.setOnClickListener(view -> showAiMaterialPreview());
        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0.55f);
        previewParams.setMargins(dp(6), 0, 0, 0);
        materialRow.addView(aiMaterialsPreviewButton, previewParams);
        aiOptions.addView(materialRow);

        aiReviewTranscriptCheck = new CheckBox(this);
        aiReviewTranscriptCheck.setText(getString(R.string.core_ai_review_transcript));
        aiReviewTranscriptCheck.setTextSize(12);
        aiReviewTranscriptCheck.setTextColor(SECONDARY_TEXT);
        aiReviewTranscriptCheck.setChecked(
                preferences.getBoolean("aiReviewTranscription", false));
        aiReviewTranscriptCheck.setOnCheckedChangeListener((button, checked) ->
                preferences.edit().putBoolean("aiReviewTranscription", checked).apply());
        aiReviewTranscriptCheck.setContentDescription(
                getString(R.string.core_ai_review_transcript_desc));
        aiOptions.addView(aiReviewTranscriptCheck,
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scrollParams.setMargins(0, dp(4), 0, dp(6));
        aiCardBody.addView(aiConversationScroll, scrollParams);

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.BOTTOM);
        aiInputView = new EditText(this);
        aiInputView.setHint(getString(R.string.core_ai_input_hint));
        aiInputView.setTextSize(14);
        aiInputView.setTextColor(INK_COLOR);
        aiInputView.setHintTextColor(Color.rgb(137, 147, 155));
        aiInputView.setGravity(Gravity.TOP | Gravity.START);
        aiInputView.setSingleLine(false);
        aiInputView.setMinLines(2);
        aiInputView.setMaxLines(3);
        aiInputView.setInputType(InputType.TYPE_CLASS_TEXT |
                InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        stylePaperInput(aiInputView);
        aiInputDraftKey = currentNoteId == null ? null : "note:" + currentNoteId;
        if (aiInputDraftKey != null) {
            String draft = getSharedPreferences("padnote-ai-input-drafts", MODE_PRIVATE)
                    .getString(aiInputDraftKey, "");
            if (!draft.isEmpty()) aiInputView.setText(draft);
        }
        final String inputDraftKey = aiInputDraftKey;
        aiInputView.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (inputDraftKey == null) return;
                if (pendingAiInputDraftWrite != null) handler.removeCallbacks(pendingAiInputDraftWrite);
                final String value = s.toString();
                pendingAiInputDraftWrite = () -> {
                    android.content.SharedPreferences.Editor edit = getSharedPreferences(
                            "padnote-ai-input-drafts", MODE_PRIVATE).edit();
                    if (value.isEmpty()) edit.remove(inputDraftKey);
                    else edit.putString(inputDraftKey, value);
                    edit.apply();
                    if (inputDraftKey.equals(pendingAiInputDraftKey)) {
                        pendingAiInputDraftWrite = null;
                        pendingAiInputDraftKey = null;
                    }
                };
                pendingAiInputDraftKey = inputDraftKey;
                handler.postDelayed(pendingAiInputDraftWrite, 350);
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        // Let two or three lines grow with the user's font scale; longer prompts scroll
        // inside the editor while the adjacent 48dp Send target stays reachable.
        aiInputView.setMinHeight(dp(62));
        inputRow.addView(aiInputView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        aiSendButton = aiCardButton(getString(R.string.core_send));
        styleAiSendButton(aiSendButton);
        aiSendButton.setMinWidth(dp(80));
        aiSendButton.setMaxWidth(dp(120));
        aiSendButton.setMinHeight(dp(48));
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sendParams.setMargins(dp(8), 0, 0, 0);
        inputRow.addView(aiSendButton, sendParams);
        aiSendButton.setOnClickListener(view -> {
            if (aiBusy) {
                cancelActiveAiRequest(true);
                return;
            }
            String message = aiInputView.getText().toString().trim();
            if (!message.isEmpty()) {
                requestAiMessage(message);
            }
        });
        aiRetryButton = aiCardButton(getString(R.string.core_ai_retry));
        aiRetryButton.setVisibility(View.GONE);
        aiRetryButton.setContentDescription(getString(R.string.core_ai_retry_desc));
        aiRetryButton.setOnClickListener(view -> retryAiRequest());
        aiRetryButton.setMinWidth(dp(72));
        aiRetryButton.setMaxWidth(dp(128));
        aiRetryButton.setMinHeight(dp(48));
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        retryParams.setMargins(dp(6), 0, 0, 0);
        inputRow.addView(aiRetryButton, retryParams);
        aiCardBody.addView(inputRow);

        card.addView(aiCardBody, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        aiResizeHandle = text("↘", 17, Color.rgb(79, 100, 118));
        aiResizeHandle.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        aiResizeHandle.setPadding(0, 0, dp(10), 0);
        aiResizeHandle.setContentDescription(getString(R.string.core_ai_resize_desc));
        aiResizeHandle.setClickable(true);
        aiResizeHandle.setFocusable(true);
        aiResizeHandle.setOnTouchListener(this::handleAiCardResize);
        card.addView(aiResizeHandle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
        updateAiOutputModeButtons();
        return card;
    }

    private TextView aiHeaderControl(String symbol, String description) {
        TextView control = text(symbol, 13, ACCENT_COLOR);
        control.setGravity(Gravity.CENTER);
        control.setContentDescription(description);
        control.setClickable(true);
        control.setFocusable(true);
        control.setMinWidth(dp(48));
        control.setMinHeight(dp(48));
        control.setPadding(dp(6), dp(4), dp(6), dp(4));
        control.setBackground(roundedBackground(ACCENT_TINT, Color.TRANSPARENT, 19f));
        applyPressFeedback(control, 19f);
        return control;
    }

    private Button aiCardButton(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(13);
        button.setTextColor(aiButtonTextColors(INK_COLOR));
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinHeight(dp(48));
        button.setStateListAnimator(null);
        button.setPadding(dp(12), dp(4), dp(12), dp(4));
        button.setBackground(aiButtonBackground(CARD_COLOR, CARD_STROKE));
        applyPressFeedback(button, 19f);
        return button;
    }

    private void styleAiSendButton(Button button) {
        button.setTextColor(aiButtonTextColors(Color.WHITE));
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setBackground(aiButtonBackground(ACCENT_COLOR, ACCENT_COLOR));
        applyPressFeedback(button, 19f);
    }

    private ColorStateList aiButtonTextColors(int enabledColor) {
        return new ColorStateList(
                new int[][] { new int[] { -android.R.attr.state_enabled }, new int[] {} },
                new int[] { Color.rgb(137, 141, 145), enabledColor });
    }

    private StateListDrawable aiButtonBackground(int enabledColor, int enabledStroke) {
        StateListDrawable backgrounds = new StateListDrawable();
        backgrounds.addState(new int[] { -android.R.attr.state_enabled },
                roundedBackground(Color.rgb(235, 233, 227), Color.rgb(220, 217, 209), 19f));
        backgrounds.addState(new int[] {}, roundedBackground(enabledColor, enabledStroke, 19f));
        return backgrounds;
    }

    void setAiOutputInline(boolean inline, boolean persist) {
        if (aiBusy || aiMaterialLoading) {
            Toast.makeText(this, aiMaterialLoading
                            ? R.string.core_ai_permission_busy_freeze
                            : R.string.core_ai_permission_frozen,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        boolean changed = aiOutputInline != inline;
        aiOutputInline = inline;
        // The switch now gates authority rather than destination: the model always
        // replies in the card, and this decides whether it may also write to the
        // note. Modifying content the user already arranged still needs a separate
        // grant, which v1 never issues.
        aiGrantedPermission = inline
                ? NoteTool.Permission.CREATE_IN_FREE_SPACE
                : NoteTool.Permission.READ_ONLY;
        if (changed) {
            rotateAiWireContextPreservingMaterials();
        }
        updateAiOutputModeButtons();
        if (persist) {
            preferences.edit().putBoolean("aiOutputInline", inline).apply();
            if (aiConversationView != null && aiCard != null &&
                    aiCard.getVisibility() == View.VISIBLE) {
                addAiNotice(inline
                        ? getString(R.string.core_ai_write_mode_detail)
                        : getString(R.string.core_ai_card_mode_detail));
            }
        }
    }

    /** Starts a fresh wire context while keeping the visible audit trail. */
    private void rotateAiWireContextPreservingMaterials() {
        AiVaultSnapshot retainedVault = aiReadScope == null
                ? null : aiReadScope.vaultSnapshot();
        boolean sourceStillCurrent = aiConversationSnapshot == null || (canvasView != null
                && aiConversationSnapshot.binding.semanticDigest.equals(
                canvasView.aiConversationFingerprint())
                && aiConversationSnapshot.binding.pdfDigest.equals(aiPdfDigest));
        clearAiRequestState();
        aiSessionSerial += 1;
        aiMessages.clear();
        aiExecutedToolCallIds.clear();
        aiSessionTranscript = null;
        aiToolsHonoured = false;
        aiUploadConfirmed = false;
        if (!sourceStillCurrent) {
            releaseAiSelectionSnapshot();
            aiReadScope = null;
        } else if (aiReadScope != null) {
            AiConfigStore.Profile active = aiConfigStore.activeProfile();
            aiReadScope = AiReadScope.selectionOnly(currentNoteId, aiSessionSerial,
                    aiProfileIdentity(active)).withVault(retainedVault);
        }
        appendAiBoundary(getString(R.string.core_ai_boundary_changed));
        refreshAiRecipientBindingPreservingSource();
        updateAiMaterialsUi();
    }

    private void updateAiOutputModeButtons() {
        if (aiInlineOutputButton == null || aiCardOutputButton == null) {
            return;
        }
        updateAiOptionsToggle();
        styleAiOutputModeButton(aiInlineOutputButton, aiOutputInline);
        styleAiOutputModeButton(aiCardOutputButton, !aiOutputInline);
    }

    private void updateAiOptionsToggle() {
        if (aiOptionsToggle == null || aiOptions == null) return;
        boolean expanded = aiOptions.getVisibility() == View.VISIBLE;
        String mode = getString(aiOutputInline ? R.string.core_ai_write_allowed : R.string.core_ai_only_card);
        aiOptionsToggle.setText(getString(R.string.paper_question_options_mode,
                getString(R.string.core_ai_options), mode));
        aiOptionsToggle.setContentDescription(getString(R.string.paper_question_options_mode,
                getString(expanded ? R.string.core_ai_options_expanded : R.string.core_ai_options_collapsed), mode));
        aiOptionsToggle.setCompoundDrawablesWithIntrinsicBounds(0, 0, expanded
                ? android.R.drawable.arrow_up_float : android.R.drawable.arrow_down_float, 0);
    }

    private void styleAiOutputModeButton(Button button, boolean selected) {
        button.setTextColor(selected ? Color.WHITE : INK_COLOR);
        button.setBackground(roundedBackground(
                selected ? ACCENT_COLOR : ACCENT_TINT,
                selected ? ACCENT_COLOR : CARD_STROKE, 19f));
    }

    private GradientDrawable roundedBackground(int fillColor, int strokeColor, float radiusDp) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fillColor);
        background.setCornerRadius(dp(radiusDp));
        background.setStroke(dp(1), strokeColor);
        return background;
    }

    /**
     * Bounded press ripple for surfaces whose custom background replaced the
     * platform one. Feedback must be instant and visible, or the surface feels
     * dead — a detail users cannot name but always notice (see
     * docs/DESIGN_LANGUAGE.md, rule 9).
     */
    private void applyPressFeedback(View view, float radiusDp) {
        // Content layer must stay null: a filled drawable here paints OVER the
        // view's children (0.17.1 shipped buttons whose labels vanished under
        // exactly such a white rect). The mask only bounds the ripple shape.
        GradientDrawable mask = roundedBackground(Color.WHITE, Color.TRANSPARENT, radiusDp);
        view.setForeground(new RippleDrawable(
                ColorStateList.valueOf(Color.argb(30, 23, 33, 43)), null, mask));
    }

    private boolean handleAiCardDrag(View view, MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            aiCard.bringToFront();
            aiDragStartRawX = event.getRawX();
            aiDragStartRawY = event.getRawY();
            aiDragStartCardX = aiCard.getX();
            aiDragStartCardY = aiCard.getY();
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            moveAiCardTo(aiDragStartCardX + event.getRawX() - aiDragStartRawX,
                    aiDragStartCardY + event.getRawY() - aiDragStartRawY);
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP ||
                event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            moveAiCardTo(aiCard.getX(), aiCard.getY());
            if (!aiCardTemporarilyFitForIme) {
                preferences.edit()
                    .putFloat("aiCardX", aiCard.getX())
                    .putFloat("aiCardY", aiCard.getY())
                    .apply();
            }
            view.performClick();
            return true;
        }
        return false;
    }

    private boolean handleAiCardResize(View view, MotionEvent event) {
        if (aiCardMinimized || aiCard == null || appFrame == null) {
            return false;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            aiCard.bringToFront();
            aiResizeStartRawX = event.getRawX();
            aiResizeStartRawY = event.getRawY();
            aiResizeStartWidth = aiCard.getWidth();
            aiResizeStartHeight = aiCard.getHeight();
            view.getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            int availableWidth = Math.max(dp(240),
                    appFrame.getWidth() - Math.round(aiCard.getX()));
            int availableHeight = Math.max(dp(260),
                    appFrame.getHeight() - Math.round(aiCard.getY()));
            int minWidth = Math.min(dp(330), availableWidth);
            int minHeight = Math.min(dp(380), availableHeight);
            int requestedWidth = Math.round(aiResizeStartWidth +
                    event.getRawX() - aiResizeStartRawX);
            int requestedHeight = Math.round(aiResizeStartHeight +
                    event.getRawY() - aiResizeStartRawY);
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) aiCard.getLayoutParams();
            params.width = Math.max(minWidth, Math.min(requestedWidth, availableWidth));
            params.height = Math.max(minHeight, Math.min(requestedHeight, availableHeight));
            aiCard.setLayoutParams(params);
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP ||
                event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            view.getParent().requestDisallowInterceptTouchEvent(false);
            if (!aiCardTemporarilyFitForIme) {
                aiCardExpandedWidthPx = aiCard.getWidth();
                aiCardExpandedHeightPx = aiCard.getHeight();
                float density = getResources().getDisplayMetrics().density;
                preferences.edit()
                        .putFloat("aiCardWidthDp", aiCardExpandedWidthPx / density)
                        .putFloat("aiCardHeightDp", aiCardExpandedHeightPx / density)
                        .apply();
            }
            moveAiCardTo(aiCard.getX(), aiCard.getY());
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                view.performClick();
            }
            return true;
        }
        return false;
    }

    private void moveAiCardTo(float x, float y) {
        if (appFrame == null || aiCard == null) {
            return;
        }
        float maxX = Math.max(0, appFrame.getWidth() - aiCard.getWidth());
        float maxY = Math.max(0, aiCardAvailableHeight() - aiCard.getHeight());
        aiCard.setX(Math.max(0, Math.min(x, maxX)));
        aiCard.setY(Math.max(0, Math.min(y, maxY)));
    }

    private void openAiCardForSelection() {
        if (!canvasView.hasAiSelection()) {
            if (aiConversationSnapshot != null || !aiVisibleTimeline.isEmpty()) {
                showAiCard();
            } else if (aiConversationLoading) {
                Toast.makeText(this, getString(R.string.core_ai_restore_loading), Toast.LENGTH_SHORT).show();
            } else {
                ChoiceRows.builder(this).setTitle(R.string.core_ai_selection_tutorial_title)
                        .setMessage(R.string.core_ai_selection_tutorial_message)
                        .setPositiveButton(R.string.core_ai_selection_start_lasso,
                                (dialog, which) -> selectTool(NoteCanvasView.Tool.LASSO))
                        .setNeutralButton(R.string.core_ai_selection_ai_settings,
                                (dialog, which) -> showAiManagerDialog(null))
                        .setNegativeButton(R.string.core_close, null).show();
            }
            return;
        }
        if (aiConversationSnapshot != null && aiSelectionSnapshot != null) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.core_ai_scope_choice_title)
                    .setMessage(R.string.core_ai_scope_choice_message)
                    .setNegativeButton(getString(R.string.core_cancel), null)
                    .setNeutralButton(R.string.core_ai_continue_old, (dialog, which) -> showAiCard())
                    .setPositiveButton(R.string.core_ai_use_current_selection, (dialog, which) ->
                            replaceAiSelectionWithCurrent())
                    .show();
            return;
        }
        replaceAiSelectionWithCurrent();
    }

    private void replaceAiSelectionWithCurrent() {
        startAiSelectionRender(false);
    }

    private void startAiSelectionRender(boolean handOffToDsh) {
        if (canvasView == null || appFrame == null || currentNoteId == null) return;
        cancelAiSelectionRender();
        final String noteId = currentNoteId;
        final long revision = documentRevision;
        final long session = aiSessionSerial;
        final AiConfigStore.Profile profile = aiConfigStore.activeProfile();
        final String profileIdentity = aiProfileIdentity(profile);
        final NoteCanvasView.AiSelectionRenderRequest request;
        try {
            request = canvasView.captureAiSelectionRenderRequest(1600);
        } catch (Exception error) {
            Toast.makeText(this, selectionRenderError(error), Toast.LENGTH_LONG).show();
            return;
        }
        clearAiRequestState();
        final List<String> capturedInk = canvasView.selectedPaperStrokeIds();
        final long selectionRevision = request.selectionRevision;
        final int serial = ++aiSelectionRenderSerial;
        activeAiSelectionSelectionRevision = selectionRevision;
        FrameLayout host = new FrameLayout(this);
        host.setAlpha(0.01f);
        host.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        host.setFocusable(false);
        host.setClickable(false);
        appFrame.addView(host, new FrameLayout.LayoutParams(1, 1));
        activeAiSelectionHost = host;
        if (aiSelectionRenderer == null) aiSelectionRenderer = new AiSelectionRenderer();
        LinearLayout progressContent = new LinearLayout(this);
        progressContent.setOrientation(LinearLayout.HORIZONTAL);
        progressContent.setGravity(Gravity.CENTER_VERTICAL);
        progressContent.setPadding(dp(24), dp(18), dp(24), dp(18));
        ProgressBar progressBar = new ProgressBar(this);
        progressContent.addView(progressBar, new LinearLayout.LayoutParams(dp(28), dp(28)));
        TextView progressText = text(getString(R.string.core_ai_selection_rendering), 15, INK_COLOR);
        LinearLayout.LayoutParams progressTextParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        progressTextParams.leftMargin = dp(16);
        progressContent.addView(progressText, progressTextParams);
        aiSelectionProgress = ChoiceRows.builder(this)
                .setTitle(R.string.core_ai_selection_tutorial_title)
                .setView(progressContent)
                .setCancelable(true)
                .setNegativeButton(R.string.core_ai_selection_cancel,
                        (dialog, which) -> cancelAiSelectionRender())
                .create();
        aiSelectionProgress.setOnCancelListener(dialog -> cancelAiSelectionRender());
        aiSelectionProgress.show();
        try {
            activeAiSelectionJob = aiSelectionRenderer.start(request, host,
                    new AiSelectionRenderer.Callback() {
                @Override public void onReady(NoteCanvasView.AiSelectionSnapshot snapshot) {
                    if (serial != aiSelectionRenderSerial || isFinishing() || isDestroyed()) {
                        if (snapshot != null && snapshot.bitmap != null && !snapshot.bitmap.isRecycled())
                            snapshot.bitmap.recycle();
                        return;
                    }
                    clearAiSelectionRenderUi();
                    if (snapshot == null || !isAiSelectionCaptureCurrent(noteId, revision,
                            selectionRevision, session, profileIdentity)) {
                        if (snapshot != null && snapshot.bitmap != null && !snapshot.bitmap.isRecycled())
                            snapshot.bitmap.recycle();
                        if (!isFinishing() && !isDestroyed()) {
                            Toast.makeText(MainActivity.this,
                                    getString(R.string.core_ai_selection_changed), Toast.LENGTH_LONG).show();
                        }
                        return;
                    }
                    snapshot.paperSource = PaperSource.capture(noteId, capturedInk, snapshot.bitmap);
                    applyReadyAiSelection(snapshot, handOffToDsh);
                }

                @Override public void onFailure(Exception error) {
                    if (serial != aiSelectionRenderSerial || isFinishing() || isDestroyed()) return;
                    clearAiSelectionRenderUi();
                    Toast.makeText(MainActivity.this, selectionRenderError(error), Toast.LENGTH_LONG).show();
                }
            });
        } catch (RuntimeException error) {
            request.close();
            clearAiSelectionRenderUi();
            Toast.makeText(this, selectionRenderError(error), Toast.LENGTH_LONG).show();
        }
    }

    private boolean isAiSelectionCaptureCurrent(String noteId, long revision, long selectionRevision,
                                                 long session, String profileIdentity) {
        return editorVisible && restoreCompleted && noteId.equals(currentNoteId) &&
                documentRevision == revision && canvasView != null &&
                canvasView.getAiSelectionRevision() == selectionRevision &&
                aiSessionSerial == session &&
                profileIdentity.equals(aiProfileIdentity(aiConfigStore.activeProfile()));
    }

    private String selectionRenderError(Exception error) {
        String detail = error == null || error.getMessage() == null ? "" : error.getMessage();
        if (detail.toLowerCase(java.util.Locale.ROOT).contains("page") ||
                detail.contains("跨页") || detail.contains("单页")) {
            return getString(R.string.core_ai_selection_one_page_required);
        }
        return getString(R.string.core_ai_selection_render_failed, detail);
    }

    private void cancelAiSelectionRender() {
        aiSelectionRenderSerial += 1;
        if (activeAiSelectionJob != null) {
            activeAiSelectionJob.cancel();
            activeAiSelectionJob = null;
        }
        clearAiSelectionRenderUi();
    }

    private void clearAiSelectionRenderUi() {
        if (aiSelectionProgress != null) {
            if (aiSelectionProgress.isShowing()) aiSelectionProgress.dismiss();
            aiSelectionProgress = null;
        }
        if (activeAiSelectionHost != null && activeAiSelectionHost.getParent() == appFrame) {
            appFrame.removeView(activeAiSelectionHost);
        }
        activeAiSelectionHost = null;
        activeAiSelectionJob = null;
    }

    private void applyReadyAiSelection(NoteCanvasView.AiSelectionSnapshot snapshot,
                                       boolean handOffToDsh) {
        boolean replacingContext = aiConversationSnapshot != null || !aiVisibleTimeline.isEmpty();
        clearAiRequestState();
        releaseAiSelectionSnapshot();
        aiSessionSerial += 1;
        aiExecutedToolCallIds.clear();
        aiSelectionSnapshot = snapshot;
        updateDshSelectionActionVisibility();
        updateAiSelectionSuggestion();
        aiResultAnchorBounds = new RectF(snapshot.sourceBounds);
        aiMessages.clear();
        aiSessionTranscript = null;
        aiToolsHonoured = false;
        aiUploadConfirmed = false;
        AiConfigStore.Profile activeProfile = aiConfigStore.activeProfile();
        aiReadScope = AiReadScope.selectionOnly(currentNoteId, aiSessionSerial,
                aiProfileIdentity(activeProfile));
        updateAiMaterialsUi();
        setAiBusy(false);
        clearAiConversationViews();
        renderAiTimeline();
        aiSelectionPreview.setImageBitmap(snapshot.bitmap);
        String mask = getString(snapshot.lassoMaskApplied
                ? R.string.core_ai_selection_masked : R.string.core_ai_selection_rectangular);
        aiStatusView.setText(getString(R.string.core_ai_selection_summary,
                snapshot.bitmap.getWidth(), snapshot.bitmap.getHeight(),
                snapshot.pngBytes.length / 1024f, mask));
        addAiNotice(replacingContext
                ? getString(R.string.core_ai_selection_new_context)
                : (aiOutputInline
                ? getString(R.string.core_ai_selection_loaded_write)
                : getString(R.string.core_ai_selection_loaded_card)));
        initializeAiConversationForSelection(activeProfile);
        if (handOffToDsh) {
            showDshSelectionComposer();
        } else {
            showAiCard();
        }
    }

    private boolean hasUsableDshSelectionAgent() {
        for (AgentConnectionStore.Config profile : agentConnectionStore.list()) {
            if (profile.verified() && profile.kind == AgentConnectionStore.Kind.DSH &&
                    profile.transport == AgentConnectionStore.Transport.BRIDGE &&
                    profile.featureMap != null &&
                    Boolean.TRUE.equals(profile.featureMap.get("task_bundle")) &&
                    Boolean.TRUE.equals(profile.featureMap.get("selection_image_bundle")) &&
                    Boolean.TRUE.equals(profile.featureMap.get("run_submission")) &&
                    Boolean.TRUE.equals(profile.featureMap.get("delivery_contract_v1"))) return true;
        }
        return false;
    }

    private void updateDshSelectionActionVisibility() {
        boolean show = canvasView != null && canvasView.hasAiSelection() &&
                hasUsableDshSelectionAgent();
        if (dshSelectionAction != null) dshSelectionAction.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void openDshFromLassoSelection() {
        if (!hasUsableDshSelectionAgent()) return;
        if (canvasView == null || !canvasView.hasAiSelection()) return;
        startAiSelectionRender(true);
    }

    private void showDshSelectionComposer() {
        final NoteCanvasView.AiSelectionSnapshot selection = aiSelectionSnapshot;
        if (selection == null || selection.pngBytes == null || currentNoteId == null) {
            Toast.makeText(this, R.string.core_ai_need_selection, Toast.LENGTH_SHORT).show();
            return;
        }
        final String sourceNoteId = currentNoteId;
        final String sourceTitle = currentNoteTitle == null ? "PadNote" : currentNoteTitle;
        final long sourceRevision = Math.max(1L, documentRevision);
        EditText question = new EditText(this);
        question.setHint(R.string.dsh_selection_question_hint);
        question.setMinLines(4);
        question.setGravity(Gravity.TOP | Gravity.START);
        question.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        String existing = aiInputView == null ? "" : aiInputView.getText().toString().trim();
        question.setText(existing.isEmpty() ? getString(selectionQuestion(false)) : existing);
        LinearLayout body = verticalPanel();
        TextView scope = text(getString(R.string.dsh_selection_scope),
                13, SECONDARY_TEXT);
        body.addView(scope);
        body.addView(question);
        ChoiceRows.builder(this).setTitle(R.string.dsh_selection_compose_title)
                .setView(body)
                .setNegativeButton(R.string.core_cancel, null)
                .setPositiveButton(R.string.dsh_selection_choose_agent, (dialog, which) -> {
                    String prompt = question.getText().toString().trim();
                    if (prompt.isEmpty()) {
                        Toast.makeText(this, R.string.dsh_selection_empty_question, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    chooseDshSelectionProfile(selection, sourceNoteId, sourceTitle,
                            sourceRevision, prompt);
                }).show();
    }

    private void chooseDshSelectionProfile(NoteCanvasView.AiSelectionSnapshot selection,
                                            String noteId, String noteTitle, long noteRevision,
                                            String prompt) {
        ArrayList<AgentConnectionStore.Config> profiles = new ArrayList<>();
        for (AgentConnectionStore.Config profile : agentConnectionStore.list()) {
            if (profile.verified() && profile.transport == AgentConnectionStore.Transport.BRIDGE &&
                    profile.kind == AgentConnectionStore.Kind.DSH &&
                    profile.featureMap != null &&
                    Boolean.TRUE.equals(profile.featureMap.get("task_bundle")) &&
                    Boolean.TRUE.equals(profile.featureMap.get("selection_image_bundle")) &&
                    Boolean.TRUE.equals(profile.featureMap.get("run_submission")) &&
                    Boolean.TRUE.equals(profile.featureMap.get("delivery_contract_v1"))) profiles.add(profile);
        }
        if (profiles.isEmpty()) {
            ChoiceRows.builder(this).setTitle(R.string.dsh_selection_unavailable_title)
                    .setMessage(R.string.dsh_selection_unavailable_message)
                    .setNegativeButton(R.string.core_cancel, null)
                    .setPositiveButton(R.string.core_connection_settings,
                            (dialog, which) -> showAgentConnectionDialog()).show();
            return;
        }
        String[] labels = new String[profiles.size()];
        for (int i = 0; i < labels.length; i++)
            labels[i] = AgentTaskDestinationLabel.forProfile(this, profiles.get(i));
        if (profiles.size() == 1) {
            confirmDshSelectionHandoff(selection, noteId, noteTitle, noteRevision, prompt,
                    profiles.get(0), labels[0]);
            return;
        }
        ChoiceRows.builder(this).setTitle(R.string.dsh_selection_choose_title)
                .setAdapter(ChoiceRows.adapter(this, labels), (dialog, which) -> {
                    if (which < 0 || which >= profiles.size()) return;
                    confirmDshSelectionHandoff(selection, noteId, noteTitle, noteRevision,
                            prompt, profiles.get(which), labels[which]);
                }).setNegativeButton(R.string.core_cancel, null).show();
    }

    private void confirmDshSelectionHandoff(NoteCanvasView.AiSelectionSnapshot selection,
                                             String noteId, String noteTitle, long noteRevision,
                                             String prompt, AgentConnectionStore.Config target,
                                             String destination) {
        LinearLayout confirmation = new LinearLayout(this);
        confirmation.setOrientation(LinearLayout.VERTICAL);
        confirmation.setPadding(dp(24), dp(8), dp(24), 0);
        TextView details = text(getString(R.string.dsh_selection_confirm_message, destination), 15, INK_COLOR);
        confirmation.addView(details, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        CheckBox returnImage = new CheckBox(this);
        returnImage.setText(R.string.dsh_selection_return_image);
        returnImage.setChecked(false);
        confirmation.addView(returnImage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ChoiceRows.builder(this).setTitle(R.string.dsh_selection_confirm_title)
                .setView(confirmation)
                .setNegativeButton(R.string.core_cancel, null)
                .setPositiveButton(R.string.dsh_selection_send, (confirm, send) -> {
                    if (selection != aiSelectionSnapshot || !noteId.equals(currentNoteId) ||
                            noteRevision != Math.max(1L, documentRevision)) {
                        Toast.makeText(this, R.string.dsh_selection_stale, Toast.LENGTH_LONG).show();
                        return;
                    }
                    final byte[] frozenPng = selection.pngBytes.clone();
                    final String taskTitle = ("DSH selection · " + noteTitle).substring(0,
                            Math.min(256, ("DSH selection · " + noteTitle).length()));
                    aiExecutor.execute(() -> {
                        try {
                            NoteWorkBundleIO.Frozen frozen = NoteWorkBundleIO.freezeSelection(
                                    noteId, noteRevision, noteTitle, prompt, frozenPng);
                            runOnUiThread(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                if (selection != aiSelectionSnapshot || !noteId.equals(currentNoteId) ||
                                        noteRevision != Math.max(1L, documentRevision)) {
                                    Toast.makeText(this, R.string.dsh_selection_stale_preparing, Toast.LENGTH_LONG).show();
                                    return;
                                }
                                newVideoTaskDialogs().sendSelectionWork(target, frozen,
                                        taskTitle, prompt, noteId,
                                        returnImage.isChecked()
                                                ? java.util.Collections.singletonList("image")
                                                : java.util.Collections.emptyList());
                            });
                        } catch (Exception error) {
                            runOnUiThread(() -> Toast.makeText(this,
                                    getString(R.string.dsh_selection_prepare_failed, safeError(error)),
                                    Toast.LENGTH_LONG).show());
                        }
                    });
                }).show();
    }

    private void showAiCard() {
        if (aiCard == null) return;
        aiCard.setVisibility(View.VISIBLE);
        setAiCardMinimized(false);
        aiCard.bringToFront();
        aiCard.post(() -> {
            fitExpandedAiCardToFrame();
            float savedX = preferences.getFloat("aiCardX", -1f);
            float savedY = preferences.getFloat("aiCardY", -1f);
            if (savedX < 0 || savedY < 0) {
                savedX = appFrame.getWidth() - aiCard.getWidth() - dp(18);
                savedY = dp(112);
            }
            moveAiCardTo(savedX, savedY);
        });
    }

    private void updateAiMaterialsUi() {
        if (aiMaterialsSummary == null || aiMaterialsButton == null
                || aiMaterialsPreviewButton == null) {
            return;
        }
        List<String> titles = aiReadScope == null
                ? java.util.Collections.emptyList() : aiReadScope.vaultTitles();
        if (titles.isEmpty()) {
            aiMaterialsSummary.setText(getString(R.string.core_ai_material_summary));
            aiMaterialsButton.setEnabled(!aiBusy && !aiMaterialLoading);
            aiMaterialsPreviewButton.setEnabled(false);
            return;
        }
        StringBuilder names = new StringBuilder();
        for (int index = 0; index < titles.size(); index++) {
            if (index > 0) {
                names.append(getString(R.string.core_material_title_separator));
            }
            names.append(titles.get(index));
        }
        aiMaterialsSummary.setText(getString(R.string.core_ai_material_summary_count,
                titles.size(), names.toString()));
        aiMaterialsButton.setEnabled(!aiBusy && !aiMaterialLoading);
        aiMaterialsPreviewButton.setEnabled(!aiBusy && !aiMaterialLoading);
    }

    /** Lets the user freeze an explicit subset; merely opening the list grants nothing. */
    private void showAiMaterialPicker() {
        if (aiBusy || aiMaterialLoading) {
            Toast.makeText(this, getString(R.string.core_ai_wait), Toast.LENGTH_SHORT).show();
            return;
        }
        if (aiReadScope == null || aiSelectionSnapshot == null) {
            Toast.makeText(this, getString(R.string.core_ai_need_selection), Toast.LENGTH_SHORT).show();
            return;
        }
        List<VaultStore.VaultNote> available = vaultStore.list();
        if (available.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.core_ai_extra_materials))
                    .setMessage(getString(R.string.core_ai_materials_empty))
                    .setPositiveButton(R.string.core_got_it, null)
                    .show();
            return;
        }
        String[] labels = new String[available.size()];
        boolean[] checked = new boolean[available.size()];
        Set<String> selected = aiReadScope.vaultNoteIds();
        for (int index = 0; index < available.size(); index++) {
            VaultStore.VaultNote note = available.get(index);
            labels[index] = note.title == null || note.title.isEmpty()
                    ? note.fileName.replaceAll("\\.md$", "") : note.title;
            checked[index] = selected.contains(note.noteId);
        }
        createAiMaterialPickerDialog(available, labels, checked, ids -> {
                    final AiReadScope sourceScope = aiReadScope;
                    final int sourceSession = aiSessionSerial;
                    if (ids.isEmpty()) {
                        replaceAiReadScope(sourceScope.withVault(null),
                                getString(R.string.core_ai_scope_removed));
                        return;
                    }
                    aiStatusView.setText(getString(R.string.core_ai_material_freezing));
                    setAiMaterialLoading(true);
                    storageExecutor.execute(() -> {
                        try {
                            AiVaultSnapshot snapshot = AiVaultSnapshot.capture(vaultStore, ids);
                            runOnUiThread(() -> {
                                if (aiBusy || sourceSession != aiSessionSerial
                                        || aiReadScope != sourceScope) {
                                    return;
                                }
                                setAiMaterialLoading(false);
                                replaceAiReadScope(sourceScope.withVault(snapshot),
                                        getString(R.string.core_ai_material_frozen_count,snapshot.titles().size()));
                            });
                        } catch (Exception error) {
                            runOnUiThread(() -> {
                                if (sourceSession != aiSessionSerial) {
                                    return;
                                }
                                aiStatusView.setText(getString(R.string.core_ai_material_failed));
                                setAiMaterialLoading(false);
                                Toast.makeText(this, error.getMessage() == null
                                                ? getString(R.string.core_ai_material_read_failed) : error.getMessage(),
                                        Toast.LENGTH_LONG).show();
                            });
                        }
                    });
                }).show();
    }

    /** Production dialog factory kept package-visible for an ActivityScenario UI assertion. */
    AlertDialog createAiMaterialPickerDialog(List<VaultStore.VaultNote> available,
                                               String[] labels, boolean[] checked,
                                               Consumer<Set<String>> onConfirm) {
        return ChoiceRows.builder(this)
                .setTitle(getString(R.string.core_ai_material_picker_title))
                .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) ->
                        checked[which] = isChecked)
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(getString(R.string.core_ai_material_freeze), (dialog, which) -> {
                    Set<String> ids = new java.util.LinkedHashSet<>();
                    for (int index = 0; index < available.size(); index++) {
                        if (checked[index]) {
                            ids.add(available.get(index).noteId);
                        }
                    }
                    onConfirm.accept(ids);
                })
                .create();
    }

    private void showAiMaterialPreview() {
        if (aiBusy || aiMaterialLoading || aiReadScope == null || !aiReadScope.hasVaultNotes()) {
            return;
        }
        AiVaultSnapshot snapshot = aiReadScope.vaultSnapshot();
        StringBuilder preview = new StringBuilder();
        for (VaultStore.VaultNote note : snapshot.list()) {
            if (preview.length() > 0) {
                preview.append("\n\n──────\n\n");
            }
            preview.append("【").append(note.title).append("】\n");
            String content = snapshot.read(note.fileName);
            int limit = Math.min(content.length(), 8000);
            preview.append(content, 0, limit);
            if (limit < content.length()) {
                preview.append("\n… ").append(getString(R.string.core_ai_preview_truncated));
            }
        }
        TextView content = text(preview.toString(), 12, INK_COLOR);
        content.setTextIsSelectable(true);
        content.setPadding(dp(16), dp(8), dp(16), dp(8));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content, matchWrap());
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.core_ai_material_preview_title))
                .setView(scroll)
                .setPositiveButton(getString(R.string.core_close), null)
                .show();
    }

    /** Scope changes create a fresh context so old model/tool text cannot cross the boundary. */
    void replaceAiReadScope(AiReadScope next, String notice) {
        if (aiBusy || next == null) {
            return;
        }
        clearAiRequestState();
        if (aiConversationSnapshot != null && canvasView != null
                && (!aiConversationSnapshot.binding.semanticDigest.equals(
                canvasView.aiConversationFingerprint())
                || !aiConversationSnapshot.binding.pdfDigest.equals(aiPdfDigest))) {
            releaseAiSelectionSnapshot();
            next = null;
        }
        aiSessionSerial += 1;
        aiReadScope = next;
        aiMessages.clear();
        aiExecutedToolCallIds.clear();
        aiSessionTranscript = null;
        aiToolsHonoured = false;
        aiUploadConfirmed = false;
        appendAiBoundary(notice);
        refreshAiRecipientBindingPreservingSource();
        if (aiStatusView != null) {
            aiStatusView.setText(getString(R.string.core_ai_scope_updated));
        }
        updateAiMaterialsUi();
    }

    void resetAiContextForProfileChange(AiConfigStore.Profile profile) {
        if (aiBusy || aiMaterialLoading) {
            return;
        }
        clearAiRequestState();
        if (aiReadScope != null) {
            replaceAiReadScope(aiReadScope.withProfile(aiProfileIdentity(profile)),
                    getString(R.string.core_ai_profile_changed));
            return;
        }
        aiSessionSerial += 1;
        aiMessages.clear();
        aiExecutedToolCallIds.clear();
        aiSessionTranscript = null;
        aiToolsHonoured = false;
        aiUploadConfirmed = false;
        if (aiConversationSnapshot != null) {
            appendAiBoundary(getString(R.string.core_ai_profile_changed_boundary));
            refreshAiRecipientBindingPreservingSource();
        }
    }

    boolean aiRecipientChangeAllowed() {
        return !aiBusy && !aiMaterialLoading;
    }

    private boolean requireAiRecipientChangeAllowed() {
        if (aiRecipientChangeAllowed()) return true;
        String message = getString(aiMaterialLoading
                ? R.string.core_ai_permission_busy_freeze : R.string.core_ai_profile_change_busy);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        if (aiStatusView != null) aiStatusView.setText(message);
        return false;
    }

    boolean activateAiProfile(AiConfigStore.Profile profile) {
        if (profile == null || profile.id == null || profile.id.isEmpty()) return false;
        if (profile.id.equals(aiConfigStore.activeProfileId())) return true;
        if (!requireAiRecipientChangeAllowed()) return false;
        aiConfigStore.setActiveProfileId(profile.id);
        resetAiContextForProfileChange(profile);
        return true;
    }

    boolean deleteAiProfile(AiConfigStore.Profile profile) {
        if (profile == null || profile.id == null || profile.id.isEmpty()) return false;
        boolean removedActive = profile.id.equals(aiConfigStore.activeProfileId());
        if (removedActive && !requireAiRecipientChangeAllowed()) return false;
        aiConfigStore.deleteProfile(profile.id);
        if (removedActive) resetAiContextForProfileChange(aiConfigStore.activeProfile());
        return true;
    }

    boolean saveAiProfile(AiConfigStore.Profile profile, String directKey,
                          String transcribeKey, String answerKey,
                          boolean activate) throws Exception {
        if (profile == null) return false;
        boolean affectsActive = activate
                || java.util.Objects.equals(profile.id, aiConfigStore.activeProfileId());
        if (affectsActive && !requireAiRecipientChangeAllowed()) return false;
        aiConfigStore.saveProfile(profile, directKey, transcribeKey, answerKey);
        if (activate) aiConfigStore.setActiveProfileId(profile.id);
        if (affectsActive) {
            resetAiContextForProfileChange(profile);
        }
        return true;
    }

    private static String aiProfileIdentity(AiConfigStore.Profile profile) {
        if (profile == null) {
            return "";
        }
        return profile.id + "\n" + profile.split + "\n"
                + profile.directEndpoint + "\n" + profile.directModel + "\n"
                + profile.transcribeEndpoint + "\n" + profile.transcribeModel + "\n"
                + profile.answerEndpoint + "\n" + profile.answerModel;
    }

    private void setAiCardMinimized(boolean minimized) {
        if (aiCard == null) {
            return;
        }
        if (minimized && !aiCardMinimized) {
            aiCardExpandedWidthPx = aiCard.getWidth();
            aiCardExpandedHeightPx = aiCard.getHeight();
        }
        if (!minimized) clearPaperReturn();
        aiCardMinimized = minimized;
        aiCardBody.setVisibility(minimized ? View.GONE : View.VISIBLE);
        aiResizeHandle.setVisibility(minimized ? View.GONE : View.VISIBLE);
        aiMinimizeButton.setText(minimized ? getString(R.string.core_ai_expand) : getString(R.string.core_ai_minimize));
        aiMinimizeButton.setContentDescription(minimized ? getString(R.string.core_ai_expand_desc) : getString(R.string.core_ai_minimize_desc));
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) aiCard.getLayoutParams();
        params.width = minimized ? dp(280) : Math.max(dp(330), aiCardExpandedWidthPx);
        params.height = minimized ? ViewGroup.LayoutParams.WRAP_CONTENT
                : Math.max(dp(380), aiCardExpandedHeightPx);
        aiCard.setLayoutParams(params);
        updateAiCardTitle();
        aiCard.post(() -> {
            if (!aiCardMinimized) {
                fitExpandedAiCardToFrame();
            }
            moveAiCardTo(aiCard.getX(), aiCard.getY());
        });
    }

    private void fitExpandedAiCardToFrame() {
        if (aiCard == null || appFrame == null || aiCardMinimized ||
                appFrame.getWidth() <= 0 || appFrame.getHeight() <= 0) {
            return;
        }
        int maximumWidth = appFrame.getWidth();
        int maximumHeight = aiCardAvailableHeight();
        int minimumWidth = Math.min(dp(330), maximumWidth);
        int minimumHeight = Math.min(dp(380), maximumHeight);
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) aiCard.getLayoutParams();
        int currentWidth = params.width;
        int currentHeight = params.height;
        params.width = Math.max(minimumWidth,
                Math.min(Math.max(dp(330), aiCardExpandedWidthPx), maximumWidth));
        params.height = Math.max(minimumHeight,
                Math.min(Math.max(dp(380), aiCardExpandedHeightPx), maximumHeight));
        if (params.width != currentWidth || params.height != currentHeight) {
            aiCard.setLayoutParams(params);
        }
    }

    private int aiCardAvailableHeight() {
        if (appFrame == null) {
            return 0;
        }
        int frameHeight = appFrame.getHeight();
        if (!aiImeVisible || aiImeBottomInsetPx <= 0) {
            return frameHeight;
        }
        // Some Android versions resize the content frame; others keep it full-size and
        // report the IME only through insets. Subtract only the inset portion not already
        // reflected in the measured frame height.
        int measuredShrink = Math.max(0, aiKeyboardBaseFrameHeight - frameHeight);
        int remainingImeInset = Math.max(0, aiImeBottomInsetPx - measuredShrink);
        return Math.max(1, frameHeight - remainingImeInset);
    }

    private void captureAiCardGeometryForIme() {
        if (aiCard == null || aiCard.getVisibility() != View.VISIBLE || aiCardMinimized ||
                aiCardTemporarilyFitForIme) {
            return;
        }
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) aiCard.getLayoutParams();
        aiKeyboardRestoreWidth = params.width;
        aiKeyboardRestoreHeight = params.height;
        aiKeyboardRestoreX = aiCard.getX();
        aiKeyboardRestoreY = aiCard.getY();
        aiCardTemporarilyFitForIme = true;
    }

    private void fitAiCardToImeArea() {
        if (!aiCardTemporarilyFitForIme || aiCard == null || appFrame == null ||
                aiCard.getVisibility() != View.VISIBLE || aiCardMinimized) {
            return;
        }
        fitExpandedAiCardToFrame();
        moveAiCardTo(aiKeyboardRestoreX, aiKeyboardRestoreY);
    }

    private void handleAiCardImeInsetsChanged(boolean visible, int imeBottom) {
        if (aiImeVisible == visible && aiImeBottomInsetPx == imeBottom) {
            return;
        }
        aiImeVisible = visible;
        aiImeBottomInsetPx = visible ? imeBottom : 0;
        if (visible) {
            captureAiCardGeometryForIme();
            if (aiCardTemporarilyFitForIme) {
                aiCard.post(this::fitAiCardToImeArea);
            }
        } else if (aiCardTemporarilyFitForIme && appFrame != null &&
                (aiKeyboardBaseFrameHeight == 0 ||
                        appFrame.getHeight() >= aiKeyboardBaseFrameHeight - dp(24))) {
            aiCard.post(this::restoreAiCardAfterIme);
        }
    }

    private void handleAiCardFrameSizeChanged(int frameWidth, int frameHeight) {
        if (frameWidth <= 0 || frameHeight <= 0 || aiCard == null) {
            return;
        }
        if (!aiImeVisible && !aiCardTemporarilyFitForIme) {
            // Keep the current orientation's stable frame as the baseline. Retaining a
            // prior taller orientation would make the next IME resize look pre-applied.
            aiKeyboardBaseFrameHeight = frameHeight;
            if (aiCard.getVisibility() == View.VISIBLE) {
                aiCard.post(() -> {
                    if (aiCard.getVisibility() != View.VISIBLE || aiImeVisible ||
                            aiCardTemporarilyFitForIme) {
                        return;
                    }
                    if (!aiCardMinimized) {
                        fitExpandedAiCardToFrame();
                    }
                    moveAiCardTo(aiCard.getX(), aiCard.getY());
                });
            }
            return;
        }
        if (aiImeVisible) {
            captureAiCardGeometryForIme();
            aiCard.post(this::fitAiCardToImeArea);
            return;
        }
        if (aiCardTemporarilyFitForIme &&
                frameHeight >= aiKeyboardBaseFrameHeight - dp(24)) {
            aiCard.post(this::restoreAiCardAfterIme);
        }
    }

    private void restoreAiCardAfterIme() {
        if (!aiCardTemporarilyFitForIme || aiCard == null || appFrame == null || aiImeVisible ||
                (aiKeyboardBaseFrameHeight > 0 &&
                        appFrame.getHeight() < aiKeyboardBaseFrameHeight - dp(24))) {
            return;
        }
        aiCardTemporarilyFitForIme = false;
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) aiCard.getLayoutParams();
        params.width = aiKeyboardRestoreWidth;
        params.height = aiKeyboardRestoreHeight;
        aiCard.setLayoutParams(params);
        moveAiCardTo(aiKeyboardRestoreX, aiKeyboardRestoreY);
        aiKeyboardBaseFrameHeight = appFrame.getHeight();
    }

    private void updateAiCardTitle() {
        if (aiCardTitle == null) {
            return;
        }
        if (aiBusy || aiMaterialLoading) {
            aiCardTitle.setText(R.string.ai_card_busy);
        } else if (aiCardMinimized) {
            aiCardTitle.setText(R.string.ai_card_minimized);
        } else {
            aiCardTitle.setText(R.string.ai_card_drag);
        }
    }

    private void closeAiCard() {
        flushPendingAiInputDraft();
        collapseAiCard(true);
    }

    private void collapseAiCard(boolean userVisible) {
        clearPaperReturn();
        flushPendingAiInputDraft();
        boolean cancelledRequest = activeAiRequest != null;
        clearAiRequestState();
        aiSessionSerial += 1;
        aiMaterialLoading = false;
        setAiBusy(false);
        if (cancelledRequest) {
            addAiNotice(getString(R.string.core_ai_collapsed_notice));
        }
        persistAiConversation();
        if (aiCard != null) {
            aiCard.setVisibility(View.GONE);
        }
        if (userVisible && saveStatusView != null) {
            saveStatusView.setText(R.string.core_ai_collapsed_status);
        }
    }

    private void confirmClearAiConversation() {
        if (aiBusy || aiMaterialLoading) {
            Toast.makeText(this, getString(R.string.core_ai_clear_busy), Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle(R.string.core_ai_clear_title)
                .setMessage(R.string.core_ai_clear_message)
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(getString(R.string.core_ai_clear), (dialog, which) -> clearAiConversationExplicitly())
                .show();
    }

    private void clearAiConversationExplicitly() {
        clearAiRequestState();
        aiSessionSerial += 1;
        // A first-session create may still be running on the storage executor.
        // Invalidate its UI callback before enqueueing the durable tombstone so
        // the completed create cannot repopulate memory after an explicit clear.
        aiConversationLoadSerial += 1;
        aiConversationLoading = false;
        updateAiInteractionEnabled();
        String noteId = currentNoteId;
        int clearSession = aiSessionSerial;
        AiConversationStore.Snapshot previous = aiConversationSnapshot;
        aiConversationSnapshot = null;
        aiConversationSaveFailureShown = false;
        aiVisibleTimeline.clear();
        aiMessages.clear();
        aiExecutedToolCallIds.clear();
        aiSessionTranscript = null;
        aiToolsHonoured = false;
        aiUploadConfirmed = false;
        aiReadScope = null;
        releaseAiSelectionSnapshot();
        clearAiConversationViews();
        updateAiMaterialsUi();
        aiStatusView.setText(R.string.core_ai_cleared_status);
        if (noteId != null) storageExecutor.execute(() -> {
            try { aiConversationStore.clear(noteId); }
            catch (Exception error) { runOnUiThread(() -> {
                if (clearSession != aiSessionSerial || !noteId.equals(currentNoteId)) return;
                if (previous != null) {
                    aiConversationSnapshot = previous;
                    aiVisibleTimeline.clear();
                    aiVisibleTimeline.addAll(previous.visibleTimeline);
                    aiMessages.clear();
                    aiMessages.addAll(previous.wireHistory);
                    aiSessionTranscript = previous.transcript;
                    aiUploadConfirmed = previous.uploadConfirmed;
                    try {
                        aiSelectionSnapshot = previous.selection == null
                                ? null : previous.selection.toCanvas();
                        if (aiSelectionSnapshot != null) {
                            aiSelectionPreview.setImageBitmap(aiSelectionSnapshot.bitmap);
                            aiReadScope = AiReadScope.selectionOnly(currentNoteId,
                                    aiSessionSerial, aiProfileIdentity(aiConfigStore.activeProfile()))
                                    .withVault(previous.vault);
                        }
                    } catch (Exception ignored) { aiSelectionSnapshot = null; }
                    updateAiSelectionSuggestion();
                    renderAiTimeline();
                }
                aiStatusView.setText(getString(R.string.core_ai_clear_failed,safeError(error)));
            }); }
        });
    }

    private void releaseAiSelectionSnapshot() {
        if (aiSelectionPreview != null) {
            aiSelectionPreview.setImageDrawable(null);
        }
        if (aiSelectionSnapshot != null && !aiSelectionSnapshot.bitmap.isRecycled()) {
            aiSelectionSnapshot.bitmap.recycle();
        }
        aiSelectionSnapshot = null;
        updateAiSelectionSuggestion();
        aiResultAnchorBounds = null;
    }

    private void addAiNotice(String message) {
        if (!renderingAiTimeline) {
            aiVisibleTimeline.add(new AiConversationStore.VisibleEntry(
                    "notice", "assistant", message, "", false));
            persistAiConversation();
        }
        // Recipient/material changes can rotate the wire context while the AI
        // card is not inflated (for example, from the profile manager). Keep
        // the audit entry above; rendering will replay it when the card opens.
        if (aiConversationView == null) return;
        TextView notice = text(message, 12, Color.rgb(94, 107, 117));
        notice.setGravity(Gravity.CENTER);
        notice.setPadding(dp(12), dp(8), dp(12), dp(8));
        aiConversationView.addView(notice, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scrollAiConversationToBottom();
    }

    private void ensureAiEditCard(AiPendingRequest request) {
        if (request == null || !request.edits.hasChanges()) return;
        String receipt = "";
        String digest = "";
        try {
            JSONObject json = canvasView.serializeAiEditRecord(request.edits);
            receipt = AiConversationStore.encodeEditReceipt(json);
            digest = json.optString("digest");
        } catch (Exception ignored) { }
        AiConversationStore.VisibleEntry entry = new AiConversationStore.VisibleEntry(
                "result", "assistant", getString(R.string.core_ai_edit_count_summary,
                        request.edits.changedFlowCount()), request.answerExecutorLabel, false,
                request.edits.changedFlowIds(), digest, receipt).withPaper(request.paperSource, -1);
        if (request.editBinding == null) {
            request.receiptIndex = aiVisibleTimeline.size();
            aiVisibleTimeline.add(entry);
            request.editBinding = new AiEditCardBinding(request.noteId, request.edits);
            installAiEditCard(request.editBinding);
        } else if (request.receiptIndex >= 0 && request.receiptIndex < aiVisibleTimeline.size()) {
            aiVisibleTimeline.set(request.receiptIndex, entry);
        }
        persistAiConversation();
        refreshAiEditCard(request.editBinding);
    }

    private void installAiEditCard(AiEditCardBinding binding) {
        if (binding == null || aiConversationView == null || binding.card != null) return;
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackground(roundedBackground(Color.rgb(241, 246, 250),
                Color.rgb(180, 197, 210), 10));
        TextView status = text("", 12, INK_COLOR);
        status.setContentDescription(getString(R.string.core_ai_edit_status_accessibility));
        card.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button locate = aiCardButton(getString(R.string.core_ai_edit_locate_result));
        locate.setContentDescription(getString(R.string.core_ai_edit_locate_desc));
        locate.setOnClickListener(view -> {
            if (canvasView != null && canvasView.locateAiEdit(binding.record)) {
                aiStatusView.setText(R.string.core_ai_edit_located);
            }
        });
        actions.addView(locate, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));
        Button action = aiCardButton(getString(R.string.core_ai_edit_undo));
        action.setContentDescription(getString(R.string.core_ai_edit_undo_or_reapply_desc));
        action.setOnClickListener(view -> applyAiEditCard(binding));
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        actionParams.setMargins(dp(6), 0, 0, 0);
        actions.addView(action, actionParams);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsParams.setMargins(0, dp(8), 0, 0);
        card.addView(actions, actionsParams);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.setMargins(0, dp(5), 0, dp(5));
        aiConversationView.addView(card, cardParams);
        binding.card = card;
        binding.status = status;
        binding.action = action;
        binding.locate = locate;
        aiEditCards.add(binding);
        refreshAiEditCard(binding);
        scrollAiConversationToBottom();
    }

    private void applyAiEditCard(AiEditCardBinding binding) {
        if (binding == null || canvasView == null || aiBusy) return;
        if (!java.util.Objects.equals(binding.noteId, currentNoteId)) {
            binding.status.setText(R.string.core_ai_edit_other_note);
            binding.action.setEnabled(false);
            return;
        }
        NoteCanvasView.AiEditState state = canvasView.aiEditState(binding.record);
        boolean reapply = state == NoteCanvasView.AiEditState.UNDONE;
        NoteCanvasView.AiEditApplyResult result = canvasView.applyAiEdit(
                binding.record, reapply);
        if (result.changedFlows > 0) {
            updateTextBoxOverlays(canvasView.getTextBoxes());
        } else if (result.state == NoteCanvasView.AiEditState.CONFLICT) {
            addAiNotice(getString(R.string.core_ai_edit_conflict_notice));
        } else if (result.state == NoteCanvasView.AiEditState.BUSY) {
            addAiNotice(getString(R.string.core_ai_edit_busy_notice));
        }
        refreshAiEditCards();
    }

    private void refreshAiEditCards() {
        if (canvasView == null || aiEditCards.isEmpty()) return;
        for (AiEditCardBinding binding : new ArrayList<>(aiEditCards)) {
            refreshAiEditCard(binding);
        }
    }

    private void refreshAiEditCard(AiEditCardBinding binding) {
        if (binding == null || binding.status == null || binding.action == null
                || binding.locate == null) return;
        if (!java.util.Objects.equals(binding.noteId, currentNoteId)) {
            binding.status.setText(R.string.core_ai_edit_other_note_status);
            binding.action.setEnabled(false);
            binding.locate.setEnabled(false);
            return;
        }
        NoteCanvasView.AiEditState state = canvasView.aiEditState(binding.record);
        int count = binding.record.changedFlowCount();
        binding.locate.setEnabled(!aiBusy && canvasView.hasAiEditTarget(binding.record));
        switch (state) {
            case APPLIED:
                binding.status.setText(getString(R.string.core_ai_edit_applied, count));
                binding.action.setText(R.string.core_ai_edit_undo);
                binding.action.setEnabled(!aiBusy);
                break;
            case UNDONE:
                binding.status.setText(R.string.core_ai_edit_undone);
                binding.action.setText(R.string.core_ai_edit_reapply);
                binding.action.setEnabled(!aiBusy);
                break;
            case MIXED:
                binding.status.setText(R.string.core_ai_edit_mixed);
                binding.action.setText(R.string.core_ai_edit_undo_remaining);
                binding.action.setEnabled(!aiBusy);
                break;
            case CONFLICT:
                binding.status.setText(R.string.core_ai_edit_conflict_status);
                binding.action.setText(R.string.core_ai_edit_cannot_override);
                binding.action.setEnabled(false);
                break;
            case BUSY:
                binding.status.setText(R.string.core_ai_edit_busy_status);
                binding.action.setEnabled(false);
                break;
            case EMPTY:
            default:
                binding.status.setText(R.string.core_ai_edit_empty);
                binding.action.setVisibility(View.GONE);
                break;
        }
    }

    /** Test-only fixture hook: attaches a local edit record without a network request. */
    void installAiEditRecordForTest(String noteId, NoteCanvasView.AiEditRecord record) {
        currentNoteId = noteId;
        editorVisible = true;
        if (aiCard != null) aiCard.setVisibility(View.VISIBLE);
        AiEditCardBinding binding = new AiEditCardBinding(noteId, record);
        installAiEditCard(binding);
    }

    NoteCanvasView canvasForTest() { return canvasView; }

    private void addAiMessageBubble(String role, String message, boolean error) {
        addAiMessageBubble(role, message, error, "");
    }

    private void addAiMessageBubble(String role, String message, boolean error,
                                    String executorLabel) {
        if (!renderingAiTimeline) {
            aiVisibleTimeline.add(new AiConversationStore.VisibleEntry(
                    "message", role, message, executorLabel, error));
            persistAiConversation();
        }
        LinearLayout row = new LinearLayout(this);
        fillAiMessageRow(row, role, message, error, executorLabel);
        aiConversationView.addView(row, matchWrap());
        scrollAiConversationToBottom();
    }

    private void showPaperAnswer(AiConversationStore.VisibleEntry entry, int index) {
        LinearLayout row = new LinearLayout(this);
        bindPaperAnswer(row, entry, index);
        aiConversationView.addView(row, matchWrap());
        if (!renderingAiTimeline) scrollAiConversationToBottom();
    }

    private void bindPaperAnswer(LinearLayout row, AiConversationStore.VisibleEntry entry, int index) {
        int revealed = entry.hintReveal();
        PaperHints hints = revealed < 0 ? null : PaperHints.parse(entry.text);
        String visible = entry.text;
        if (hints != null) visible = hints.visible(revealed);
        else if (revealed == 0) visible = getString(R.string.paper_hint_unstructured);
        fillAiMessageRow(row, entry.role, visible, entry.error, entry.executorLabel);
        int total = hints == null ? 1 : hints.sections.size();
        boolean canReveal = revealed >= 0 && revealed < total;
        PaperSource source = entry.paperSource();
        if (!canReveal && source == null) return;
        LinearLayout actions = new LinearLayout(this);
        if (canReveal) {
            int label = hints == null ? R.string.paper_hint_open : revealed + 1 == total
                    ? R.string.paper_hint_solution : R.string.paper_hint_next;
            Button next = pillButton(getString(label), BUTTON_TONAL);
            next.setOnClickListener(v -> {
                if (index >= aiVisibleTimeline.size() || aiVisibleTimeline.get(index) != entry) return;
                AiConversationStore.VisibleEntry advanced = entry.withPaper(source, revealed + 1);
                aiVisibleTimeline.set(index, advanced);
                persistAiConversation();
                destroyMathViews(row);
                row.removeAllViews();
                bindPaperAnswer(row, advanced, index);
            });
            actions.addView(next);
        }
        if (source != null && source.noteId.equals(currentNoteId)) {
            Button jump = pillButton(getString(R.string.paper_source_jump), BUTTON_QUIET);
            jump.setOnClickListener(v -> showPaperSource(source));
            actions.addView(jump);
        }
        row.addView(actions);
    }

    private void showPaperSource(PaperSource source) {
        if (canvasView == null || !source.noteId.equals(currentNoteId)) return;
        if (canvasView.isUserInteractionActive()) return;
        NoteCanvasView.PersistedViewport origin = canvasView.capturePersistedViewport();
        if (canvasView.focusPaperStrokes(source.ids)) {
            clearPaperReturn();
            paperReturnViewport = origin;
            paperReturnToChat = aiCard != null && aiCard.getVisibility() == View.VISIBLE && !aiCardMinimized;
            if (paperReturnToChat) {
                setAiCardMinimized(true);
                aiMinimizeButton.setText(R.string.paper_back_answer);
                aiMinimizeButton.setContentDescription(getString(R.string.paper_back_answer));
            } else if (origin != null && appFrame != null) {
                paperReturnButton = aiHeaderControl(getString(R.string.paper_back_position),
                        getString(R.string.paper_back_position));
                paperReturnButton.setOnClickListener(view -> returnFromPaperSource());
                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
                params.bottomMargin = dp(24);
                appFrame.addView(paperReturnButton, params);
            }
            return;
        }
        Bitmap original = source.preview();
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.paper_source_frozen)
                .setMessage(original == null ? R.string.paper_source_gone : R.string.paper_source_missing)
                .setPositiveButton(R.string.core_close, null);
        if (original != null) {
            ImageView preview = new ImageView(this);
            preview.setAdjustViewBounds(true);
            preview.setMaxHeight(dp(240));
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            preview.setImageBitmap(original);
            dialog.setView(preview);
        }
        dialog.show();
    }

    private void returnFromPaperSource() {
        boolean reopen = paperReturnToChat;
        if (canvasView != null && paperReturnViewport != null) {
            canvasView.returnToPaperViewport(paperReturnViewport);
        }
        clearPaperReturn();
        if (reopen) setAiCardMinimized(false);
    }

    private void clearPaperReturn() {
        if (paperReturnButton != null && paperReturnButton.getParent() instanceof ViewGroup) {
            ((ViewGroup) paperReturnButton.getParent()).removeView(paperReturnButton);
        }
        if (paperReturnToChat && aiCardMinimized && aiMinimizeButton != null) {
            aiMinimizeButton.setText(R.string.core_ai_expand);
            aiMinimizeButton.setContentDescription(getString(R.string.core_ai_expand_desc));
        }
        paperReturnButton = null;
        paperReturnViewport = null;
        paperReturnToChat = false;
    }

    private void fillAiMessageRow(LinearLayout row, String role, String message,
                                  boolean error, String executorLabel) {
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity("user".equals(role) ? Gravity.END : Gravity.START);
        if (executorLabel != null && !executorLabel.isEmpty()) {
            TextView executor = text(executorLabel, 10, Color.rgb(102, 113, 122));
            executor.setContentDescription(getString(R.string.core_ai_executor_accessibility));
            row.addView(executor, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        int fill = error ? Color.rgb(252, 232, 229)
                : ("user".equals(role) ? Color.rgb(218, 230, 247) : Color.WHITE);
        int stroke = error ? Color.rgb(222, 157, 151) : Color.rgb(214, 220, 224);
        View bubble;
        LinearLayout.LayoutParams bubbleParams;
        if (!error && "assistant".equals(role) && AiMathWebView.containsMath(message)) {
            AiMathWebView formulaView = new AiMathWebView(this, message, false);
            AiMathWebView[] formulaHolder = new AiMathWebView[]{formulaView};
            formulaView.setContentDescription(getString(R.string.core_ai_answer_formula_desc));
            LinearLayout formulaContainer = new LinearLayout(this);
            formulaContainer.setOrientation(LinearLayout.VERTICAL);
            formulaContainer.setBackground(roundedBackground(fill, stroke, 12));
            formulaContainer.addView(formulaView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(150)));
            LinearLayout recovery = new LinearLayout(this);
            recovery.setOrientation(LinearLayout.VERTICAL);
            recovery.setPadding(dp(10), dp(7), dp(10), dp(9));
            recovery.setVisibility(View.GONE);
            recovery.setContentDescription(getString(R.string.core_ai_formula_failed_desc));
            TextView recoveryStatus = text(getString(R.string.core_ai_formula_failed), 12, Color.rgb(143, 47, 43));
            recovery.addView(recoveryStatus, matchWrap());
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            Button viewSource = pillButton(getString(R.string.core_ai_view_source), BUTTON_QUIET);
            Button copySource = pillButton(getString(R.string.core_copy_source), BUTTON_QUIET);
            Button editDisplay = pillButton(getString(R.string.core_edit), BUTTON_QUIET);
            Button retry = pillButton(getString(R.string.core_ai_retry_display), BUTTON_TONAL);
            actions.addView(viewSource, new LinearLayout.LayoutParams(0, dp(38), 1f));
            actions.addView(copySource, new LinearLayout.LayoutParams(0, dp(38), .7f));
            actions.addView(editDisplay, new LinearLayout.LayoutParams(0, dp(38), .7f));
            actions.addView(retry, new LinearLayout.LayoutParams(0, dp(38), 1f));
            recovery.addView(actions, matchWrap());
            formulaContainer.addView(recovery, matchWrap());
            viewSource.setOnClickListener(view -> showLocalSource(
                    getString(R.string.core_ai_answer_source), formulaHolder[0].displaySource()));
            copySource.setOnClickListener(view -> copyLocalSource(
                    getString(R.string.core_ai_answer_file_title), formulaHolder[0].displaySource()));
            editDisplay.setOnClickListener(view -> editLocalDisplaySource(
                    getString(R.string.core_ai_edit_display_copy), formulaHolder[0].displaySource(),
                    edited -> formulaHolder[0].renderDisplayCopy(edited),
                    getString(R.string.core_ai_edit_display_copy_detail)));
            retry.setOnClickListener(view -> {
                retry.setEnabled(false);
                recoveryStatus.setText(R.string.core_ai_retrying_display);
                formulaHolder[0].retryCurrentRender();
            });
            configureAiMathRecovery(formulaView, formulaHolder, formulaContainer,
                    recovery, recoveryStatus, retry);
            formulaView.post(() -> {
                if (formulaHolder[0] == formulaView && formulaView.getParent() != null) {
                    formulaView.renderDisplayCopy(message);
                }
            });
            bubble = formulaContainer;
            bubbleParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        } else {
            TextView textBubble = text(message, 13,
                    error ? Color.rgb(143, 47, 43) : INK_COLOR);
            textBubble.setTextIsSelectable(!"user".equals(role));
            textBubble.setPadding(dp(12), dp(9), dp(12), dp(9));
            textBubble.setBackground(roundedBackground(fill, stroke, 12));
            bubble = textBubble;
            bubbleParams = new LinearLayout.LayoutParams(
                    "assistant".equals(role) ? ViewGroup.LayoutParams.MATCH_PARENT
                            : ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        bubbleParams.setMargins(0, dp(4), 0, dp(4));
        row.addView(bubble, bubbleParams);
    }

    private void configureAiMathRecovery(AiMathWebView view, AiMathWebView[] holder,
                                         LinearLayout container, LinearLayout recovery,
                                         TextView status, Button retry) {
        view.setRenderStateListener(state -> {
            if (holder[0] != view) return;
            retry.setEnabled(true);
            if (state.isReady()) {
                recovery.setVisibility(View.GONE);
                return;
            }
            status.setText(getString(R.string.core_ai_formula_failed) + " · " + state.message);
            recovery.setVisibility(View.VISIBLE);
            if (state.failure == CompiledTextWebView.FailureKind.PROCESS_GONE) {
                String source = view.displaySource();
                container.post(() -> {
                    if (holder[0] != view || container.getParent() == null) return;
                    container.removeView(view);
                    // A renderer crash is an error state, not permission to start
                    // another attempt. Attach a fresh blank renderer and wait for
                    // the user's explicit "重新显示" action.
                    AiMathWebView replacement = new AiMathWebView(this, source, false);
                    replacement.setContentDescription(getString(R.string.core_ai_answer_formula_local));
                    holder[0] = replacement;
                    container.addView(replacement, 0, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(150)));
                    configureAiMathRecovery(replacement, holder, container,
                            recovery, status, retry);
                });
            }
        });
    }

    private void presentAiAnswer(String answer) {
        if (!aiOutputInline || canvasView == null || aiSelectionSnapshot == null) {
            addAiMessageBubble("assistant", answer, false);
            aiStatusView.setText(R.string.core_ai_answer_ready);
            return;
        }
        RectF anchor = aiResultAnchorBounds == null
                ? aiSelectionSnapshot.sourceBounds : aiResultAnchorBounds;
        NoteTextBox inserted;
        try {
            inserted = canvasView.addAiResultTextBox(
                    NoteTextBox.Format.MARKDOWN, answer, anchor);
        } catch (TextFlowCapacity.Rejection capacity) {
            addAiMessageBubble("assistant", answer, false);
            if (isLayoutCapacityFailure(capacity.failure)) {
                String message = canvasView.localizedLayoutFailureMessage(capacity.failure);
                addAiNotice(message);
                aiStatusView.setText(R.string.core_ai_answer_not_written);
            } else {
                addAiNotice(getString(R.string.core_ai_answer_too_long_detail));
                aiStatusView.setText(R.string.core_ai_answer_not_written);
            }
            return;
        }
        if (inserted == null) {
            addAiMessageBubble("assistant", answer, false);
            addAiNotice(getString(R.string.core_ai_page_write_busy));
            aiStatusView.setText(R.string.core_ai_page_write_busy);
            return;
        }
        selectedTextBoxId = null;
        selectedTextFlowId = null;
        aiResultAnchorBounds = new RectF(inserted.x, inserted.y,
                inserted.x + inserted.width, inserted.y + inserted.height);
        updateTextBoxOverlays(canvasView.getTextBoxes());
        addAiNotice(getString(R.string.core_ai_answer_written_flow_notice));
        aiStatusView.setText(R.string.core_ai_answer_written_status);
        setAiCardMinimized(true);
    }

    private void clearAiConversationViews() {
        if (aiConversationView == null) {
            return;
        }
        destroyMathViews(aiConversationView);
        aiConversationView.removeAllViews();
        aiEditCards.clear();
    }

    private void renderAiTimeline() {
        if (aiConversationView == null) return;
        clearAiConversationViews();
        renderingAiTimeline = true;
        try {
            String liveAdoptionDigest = null;
            for (int index = 0; index < aiVisibleTimeline.size(); index++) {
                AiConversationStore.VisibleEntry entry = aiVisibleTimeline.get(index);
                if ("notice".equals(entry.kind)) addAiNotice(entry.text);
                else if ("result".equals(entry.kind)) addColdAiResultCard(entry);
                else {
                    showPaperAnswer(entry, index);
                    if (!entry.adoptionId.isEmpty()) {
                        if (liveAdoptionDigest == null && canvasView != null) {
                            liveAdoptionDigest = canvasView.aiConversationFingerprint();
                        }
                        addAnswerAdoptionAction(entry, index, liveAdoptionDigest);
                    }
                }
            }
        } finally {
            renderingAiTimeline = false;
        }
    }

    private void addColdAiResultCard(AiConversationStore.VisibleEntry entry) {
        if (canvasView != null && !entry.receiptJson.isEmpty()) {
            try {
                NoteCanvasView.AiEditRecord record = canvasView.restoreAiEditRecord(
                        new JSONObject(entry.receiptJson));
                if (record != null) {
                    installAiEditCard(new AiEditCardBinding(currentNoteId, record));
                    return;
                }
            } catch (Exception ignored) { }
        }
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackground(roundedBackground(Color.rgb(241, 246, 250),
                Color.rgb(180, 197, 210), 10));
        card.setContentDescription(getString(R.string.core_ai_history_card));
        TextView title = text(entry.text, 12, INK_COLOR);
        card.addView(title, matchWrap());
        TextView status = text(getString(R.string.core_ai_history_status), 11, Color.rgb(94, 107, 117));
        status.setContentDescription(getString(R.string.core_ai_history_unavailable));
        status.setPadding(0, dp(5), 0, 0);
        card.addView(status, matchWrap());
        aiConversationView.addView(card, matchWrap());
    }

    private void addAnswerAdoptionAction(AiConversationStore.VisibleEntry entry,
                                         int timelineIndex, String liveDigest) {
        if (aiConversationView == null || entry == null || entry.adoptionAnchor == null) return;
        Button apply = aiCardButton(getString(R.string.core_ai_insert_answer));
        apply.setContentDescription(getString(R.string.core_ai_insert_answer_desc));
        boolean available = canAdoptAnswer(entry, liveDigest);
        apply.setEnabled(available);
        if (!available) apply.setText(R.string.core_ai_source_changed_cannot_write);
        apply.setOnClickListener(view -> applyAdoptableAnswer(entry.adoptionId,
                timelineIndex, apply));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        params.setMargins(0, 0, 0, dp(5));
        aiConversationView.addView(apply, params);
    }

    private boolean canAdoptAnswer(AiConversationStore.VisibleEntry entry) {
        return canAdoptAnswer(entry, canvasView == null
                ? null : canvasView.aiConversationFingerprint());
    }

    private boolean canAdoptAnswer(AiConversationStore.VisibleEntry entry,
                                   String liveDigest) {
        if (entry == null || entry.adoptionId.isEmpty() || entry.adoptionAnchor == null
                || entry.adopted || canvasView == null || canvasView.isUserInteractionActive()
                || !aiPdfDigestAvailable || currentNoteId == null) return false;
        if (!entry.adoptionSourceDigest.equals(liveDigest)
                || !entry.adoptionPdfDigest.equals(aiPdfDigest)) return false;
        try {
            NoteTool.Permission frozen = NoteTool.Permission.valueOf(entry.adoptionPermission);
            return frozen != NoteTool.Permission.READ_ONLY && frozen == aiGrantedPermission;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private void applyAdoptableAnswer(String adoptionId, int suggestedIndex, Button button) {
        int index = -1;
        if (suggestedIndex >= 0 && suggestedIndex < aiVisibleTimeline.size()
                && adoptionId.equals(aiVisibleTimeline.get(suggestedIndex).adoptionId)) {
            index = suggestedIndex;
        } else {
            for (int candidate = 0; candidate < aiVisibleTimeline.size(); candidate++) {
                if (adoptionId.equals(aiVisibleTimeline.get(candidate).adoptionId)) {
                    index = candidate;
                    break;
                }
            }
        }
        if (index < 0) return;
        AiConversationStore.VisibleEntry entry = aiVisibleTimeline.get(index);
        if (aiBusy || aiMaterialLoading || !canAdoptAnswer(entry)) {
            aiStatusView.setText(R.string.core_ai_old_answer_not_written);
            button.setEnabled(false);
            return;
        }
        NoteCanvasView.AiEditRecord record = canvasView.newAiEditRecord(
                "answer-adoption-" + entry.adoptionId);
        NoteCanvasView.AiEditSnapshot before = canvasView.captureAiEditSnapshot();
        canvasView.beginAiUndoTransaction(record.ownerId);
        NoteTextBox inserted = null;
        RuntimeException insertionFailure = null;
        boolean changed;
        try {
            inserted = canvasView.addAiResultTextBox(NoteTextBox.Format.MARKDOWN,
                    entry.text, entry.adoptionAnchor);
        } catch (RuntimeException failure) {
            insertionFailure = failure;
        } finally {
            changed = finishAiMutation(record, before);
        }
        if (!changed) {
            if (insertionFailure instanceof TextFlowCapacity.Rejection) {
                TextFlowCapacity.Rejection capacity = (TextFlowCapacity.Rejection) insertionFailure;
                if (isLayoutCapacityFailure(capacity.failure)) {
                    aiVisibleTimeline.set(index, entry.withoutAdoption());
                    button.setText(R.string.core_ai_answer_not_written);
                    button.setEnabled(false);
                    String message = canvasView.localizedLayoutFailureMessage(capacity.failure);
                    addAiNotice(message);
                    aiStatusView.setText(R.string.core_ai_answer_not_written);
                    return;
                }
                // This exact answer cannot be adopted as one text flow. Keep its
                // full message in the durable timeline, but remove the stale
                // one-click adoption capability so it cannot be retried against
                // a changed note after a cold reopen.
                aiVisibleTimeline.set(index, entry.withoutAdoption());
                button.setText(R.string.core_ai_answer_too_long);
                button.setEnabled(false);
                addAiNotice(getString(R.string.core_ai_answer_too_long_detail));
                aiStatusView.setText(R.string.core_ai_answer_not_written);
                return;
            }
            aiStatusView.setText(insertionFailure == null
                    ? getString(R.string.core_ai_answer_not_written_busy)
                    : getString(R.string.core_ai_answer_write_failed));
            button.setEnabled(false);
            return;
        }
        selectedTextBoxId = null;
        selectedTextFlowId = null;
        if (inserted != null) {
            aiResultAnchorBounds = new RectF(inserted.x, inserted.y,
                    inserted.x + inserted.width, inserted.y + inserted.height);
        }
        updateTextBoxOverlays(canvasView.getTextBoxes());
        // Queue the note write before the durable result receipt. If the process
        // stops between them, the frozen pre-write source digest still prevents
        // a document that was saved from accepting this answer a second time.
        saveDocument(false);
        recordCompletedAiEdit(record, entry.executorLabel, true, entry.paperSource());
        aiStatusView.setText(insertionFailure == null
                ? getString(R.string.core_ai_answer_written_undoable)
                : getString(R.string.core_ai_answer_partial_write_error));
        button.setEnabled(false);
    }

    private static boolean isLayoutCapacityFailure(TextFlowCapacity.Failure failure) {
        return failure == TextFlowCapacity.Failure.PAGE_LIMIT ||
                failure == TextFlowCapacity.Failure.UNPLACEABLE_BLOCK ||
                failure == TextFlowCapacity.Failure.UNSUPPORTED_TABLE ||
                failure == TextFlowCapacity.Failure.TABLE_EXPANSION_LIMIT;
    }

    private void appendAiBoundary(String message) {
        if (message == null || message.trim().isEmpty()) return;
        addAiNotice(getString(R.string.core_ai_context_boundary_label, message));
    }

    private AiConversationStore.Binding currentAiBinding(AiConfigStore.Profile profile,
                                                          AiVaultSnapshot vault) {
        String material = vault == null ? "" : vault.digest();
        return new AiConversationStore.Binding(canvasView == null ? ""
                : canvasView.aiConversationFingerprint(), aiPdfDigest,
                profile == null ? "" : profile.id, profile == null ? 0 : profile.revision,
                aiGrantedPermission.name(), material);
    }

    private void initializeAiConversationForSelection(AiConfigStore.Profile profile) {
        if (currentNoteId == null || aiSelectionSnapshot == null) return;
        if (!aiPdfDigestAvailable) {
            aiStatusView.setText(R.string.core_ai_pdf_unverified);
            return;
        }
        AiVaultSnapshot vault = aiReadScope == null ? null : aiReadScope.vaultSnapshot();
        AiConversationStore.Binding binding = currentAiBinding(profile, vault);
        List<AiConversationStore.VisibleEntry> visible = new ArrayList<>(aiVisibleTimeline);
        AiConversationStore.Selection selection =
                AiConversationStore.Selection.fromCanvas(aiSelectionSnapshot);
        if (aiConversationSnapshot != null) {
            aiConversationSnapshot = aiConversationSnapshot.next(visible,
                    new ArrayList<>(), selection, vault, binding, null, false);
            persistAiConversationSnapshot(aiConversationSnapshot);
            return;
        }
        String noteId = currentNoteId;
        int loadOperation = ++aiConversationLoadSerial;
        aiConversationLoading = true;
        updateAiInteractionEnabled();
        storageExecutor.execute(() -> {
            try {
                AiConversationStore.Snapshot created = aiConversationStore.create(noteId,
                        visible, new ArrayList<>(), selection, vault, binding, null, false);
                runOnUiThread(() -> {
                    if (loadOperation != aiConversationLoadSerial
                            || !noteId.equals(currentNoteId)) return;
                    aiConversationSnapshot = created;
                    aiConversationLoading = false;
                    updateAiInteractionEnabled();
                    setActionEnabled(aiButton, true);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (loadOperation != aiConversationLoadSerial
                            || !noteId.equals(currentNoteId)) return;
                    aiConversationLoading = false;
                    updateAiInteractionEnabled();
                    aiStatusView.setText(getString(R.string.core_ai_not_saved_status,safeError(error)));
                });
            }
        });
    }

    private void refreshAiConversationBinding() {
        if (aiConversationSnapshot == null || canvasView == null) return;
        AiConfigStore.Profile profile = aiConfigStore.activeProfile();
        AiVaultSnapshot vault = aiReadScope == null ? null : aiReadScope.vaultSnapshot();
        aiConversationSnapshot = aiConversationSnapshot.next(aiVisibleTimeline,
                aiMessages, AiConversationStore.Selection.fromCanvas(aiSelectionSnapshot),
                vault, currentAiBinding(profile, vault), aiSessionTranscript,
                aiUploadConfirmed);
        persistAiConversationSnapshot(aiConversationSnapshot);
    }

    private void refreshAiRecipientBindingPreservingSource() {
        if (aiConversationSnapshot == null) return;
        AiConfigStore.Profile profile = aiConfigStore.activeProfile();
        AiVaultSnapshot vault = aiReadScope == null ? null : aiReadScope.vaultSnapshot();
        AiConversationStore.Binding previous = aiConversationSnapshot.binding;
        AiConversationStore.Binding binding = new AiConversationStore.Binding(
                previous.semanticDigest, previous.pdfDigest,
                profile == null ? "" : profile.id, profile == null ? 0 : profile.revision,
                aiGrantedPermission.name(), vault == null ? "" : vault.digest());
        aiConversationSnapshot = aiConversationSnapshot.next(aiVisibleTimeline, aiMessages,
                AiConversationStore.Selection.fromCanvas(aiSelectionSnapshot), vault, binding,
                aiSessionTranscript, false);
        persistAiConversationSnapshot(aiConversationSnapshot);
    }

    private void persistAiConversation() {
        if (renderingAiTimeline || aiConversationSnapshot == null || canvasView == null) return;
        AiVaultSnapshot vault = aiReadScope == null ? null : aiReadScope.vaultSnapshot();
        aiConversationSnapshot = aiConversationSnapshot.next(aiVisibleTimeline,
                aiMessages, AiConversationStore.Selection.fromCanvas(aiSelectionSnapshot),
                vault, aiConversationSnapshot.binding, aiSessionTranscript,
                aiUploadConfirmed);
        persistAiConversationSnapshot(aiConversationSnapshot);
    }

    private void persistAiConversationSnapshot(AiConversationStore.Snapshot value) {
        storageExecutor.execute(() -> {
            try {
                aiConversationStore.save(value);
                runOnUiThread(() -> {
                    if (isCurrentAiConversationSave(value)
                            && aiConversationSnapshot.revision >= value.revision) {
                        aiConversationSaveFailureShown = false;
                    }
                });
            }
            catch (Exception error) {
                try { aiConversationStore.preserveUnsaved(value); }
                catch (Exception ignored) { }
                runOnUiThread(() -> {
                    if (isCurrentAiConversationSave(value)
                            && aiConversationSnapshot.revision == value.revision
                            && aiStatusView != null) {
                        aiStatusView.setText(getString(R.string.core_ai_not_saved_status,safeError(error)));
                        if (!aiConversationSaveFailureShown) {
                            aiConversationSaveFailureShown = true;
                            AlertDialog alert = new AlertDialog.Builder(this).setTitle(R.string.core_ai_saved_error_title)
                                    .setMessage(R.string.core_ai_saved_error_message)
                                    .setNegativeButton(R.string.core_ai_saved_continue, null)
                                    .setPositiveButton(R.string.core_ai_saved_export, (dialog, which) ->
                                            launchAiConversationRecoveryExport(value))
                                    .create();
                            try {
                                alert.show();
                            } catch (android.view.WindowManager.BadTokenException detachedWindow) {
                                // The window can detach after the lifecycle check. Allow a later save to report its result.
                                aiConversationSaveFailureShown = false;
                            }
                        }
                    }
                });
            }
        });
    }

    private boolean isCurrentAiConversationSave(AiConversationStore.Snapshot value) {
        if (value == null || aiConversationSnapshot == null || isFinishing() || isDestroyed()
                || !editorVisible || !restoreCompleted || canvasView == null
                || currentNoteId == null || !currentNoteId.equals(value.noteId)
                || !aiConversationSnapshot.noteId.equals(value.noteId)
                || !aiConversationSnapshot.conversationId.equals(value.conversationId)) return false;
        View decor = getWindow() == null ? null : getWindow().getDecorView();
        return decor != null && decor.isAttachedToWindow();
    }

    private boolean canContinueAiContext() {
        return aiPdfDigestAvailable && aiConversationSnapshot != null
                && aiSelectionSnapshot != null && canvasView != null
                && aiConversationSnapshot.binding.semanticDigest.equals(
                        canvasView.aiConversationFingerprint())
                && aiConversationSnapshot.binding.pdfDigest.equals(aiPdfDigest);
    }

    private void advanceAiConversationBaseline() {
        if (aiConversationSnapshot == null || canvasView == null) return;
        refreshAiConversationBinding();
    }

    private String executorLabel(AiConfigStore.Profile profile, boolean transcription) {
        if (profile == null) return "";
        String model = profile.split
                ? (transcription ? profile.transcribeModel : profile.answerModel)
                : profile.directModel;
        return getString(R.string.core_ai_executor_label,
                getString(transcription ? R.string.core_ai_executor_transcription
                        : R.string.core_ai_executor_answer), profile.name, model);
    }

    // Package-visible hooks exercise the production state/store paths without a paid request.
    void startAiConversationForTest(NoteCanvasView.AiSelectionSnapshot snapshot) {
        clearAiRequestState();
        releaseAiSelectionSnapshot();
        aiSessionSerial += 1;
        aiSelectionSnapshot = snapshot;
        updateAiSelectionSuggestion();
        aiResultAnchorBounds = new RectF(snapshot.sourceBounds);
        aiSelectionPreview.setImageBitmap(snapshot.bitmap);
        AiConfigStore.Profile profile = aiConfigStore.activeProfile();
        aiReadScope = AiReadScope.selectionOnly(currentNoteId, aiSessionSerial,
                aiProfileIdentity(profile));
        aiMessages.clear();
        aiSessionTranscript = null;
        aiUploadConfirmed = false;
        addAiNotice("测试夹具已通过生产会话初始化路径载入圈选。");
        initializeAiConversationForSelection(profile);
        showAiCard();
    }

    void addCompletedAiTurnForTest(String user, String assistant, String executor,
                                   boolean validToolCall) {
        recordCompletedAiTurn(user, assistant, executor, validToolCall);
    }

    void addCompletedAiEditForTest(NoteCanvasView.AiEditRecord record, String executor) {
        recordCompletedAiEdit(record, executor, true);
    }

    boolean addAdoptableAnswerForTest(String answer, String executor) {
        commitAssistantMessage(null, answer, answer, executor);
        int index = registerAdoptableAnswer(answer, aiGrantedPermission, true);
        if (index < 0) return false;
        renderAiTimeline();
        return true;
    }

    private void recordCompletedAiEdit(NoteCanvasView.AiEditRecord record, String executor,
                                       boolean render) {
        recordCompletedAiEdit(record, executor, render, null);
    }

    private void recordCompletedAiEdit(NoteCanvasView.AiEditRecord record, String executor,
                                       boolean render, PaperSource source) {
        if (record == null || !record.hasChanges()) return;
        String receipt = safeAiEditReceipt(record);
        String digest = "";
        try { digest = new JSONObject(receipt).optString("digest"); }
        catch (Exception ignored) { }
        aiVisibleTimeline.add(new AiConversationStore.VisibleEntry("result", "assistant",
                getString(R.string.core_ai_written_changes, record.changedFlowCount()),
                executor, false, record.changedFlowIds(), digest, receipt).withPaper(source, -1));
        persistAiConversation();
        if (render) renderAiTimeline();
    }

    private String safeAiEditReceipt(NoteCanvasView.AiEditRecord record) {
        try { return AiConversationStore.encodeEditReceipt(
                canvasView.serializeAiEditRecord(record)); }
        catch (Exception ignored) { return ""; }
    }

    private void recordCompletedAiTurn(String user, String assistant, String executor,
                                       boolean validToolCall) {
        OpenAiCompatibleClient.Message userMessage =
                new OpenAiCompatibleClient.Message("user", user);
        aiMessages.add(userMessage);
        addAiMessageBubble("user", user, false);
        commitAssistantMessage(null, assistant, assistant, executor);
        if (validToolCall) {
            recordToolEvidenceForTest(new OpenAiCompatibleClient.Completion("", "",
                    java.util.Collections.singletonList(new OpenAiCompatibleClient.ToolCall(
                            "test-read-page-map", "read_page_map", new JSONObject())), true));
        }
    }

    AiConversationStore.Snapshot conversationForTest() { return aiConversationSnapshot; }

    List<OpenAiCompatibleClient.Message> nextWireHistoryForTest() {
        return new ArrayList<>(aiMessages);
    }

    void collapseAiCardForTest() { collapseAiCard(false); }

    void clearAiConversationForTest() { clearAiConversationExplicitly(); }

    boolean aiConversationLoadingForTest() { return aiConversationLoading; }

    void awaitAiConversationStorageForTest() {
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        storageExecutor.execute(done::countDown);
        try { done.await(10, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    void reloadAiConversationForTest() {
        String noteId = currentNoteId;
        aiConversationLoading = true;
        storageExecutor.execute(() -> {
            AiConversationStore.Snapshot restored = null;
            String error = null;
            try { restored = aiConversationStore.load(noteId); }
            catch (Exception failure) { error = safeError(failure); }
            AiConversationStore.Snapshot value = restored;
            String failureMessage = error;
            runOnUiThread(() -> {
                if (noteId.equals(currentNoteId)) {
                    applyRestoredAiConversation(value, failureMessage);
                }
            });
        });
    }

    void rotateAiContextForTest(String reason) {
        rotateAiWireContextPreservingMaterials();
        appendAiBoundary(reason);
    }

    void advanceAiBaselineForTest() { advanceAiConversationBaseline(); }

    boolean canContinueAiWritesForTest() { return canContinueAiContext(); }

    AiConfigStore.ToolCapability capabilityForTest() {
        AiConfigStore.Profile profile = aiConfigStore.activeProfile();
        return profile == null ? AiConfigStore.ToolCapability.UNKNOWN : profile.toolCapability;
    }

    private void destroyMathViews(View view) {
        if (view instanceof AiMathWebView) {
            ((AiMathWebView) view).destroy();
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                destroyMathViews(group.getChildAt(index));
            }
        }
    }

    private void scrollAiConversationToBottom() {
        if (aiConversationScroll != null && aiConversationView != null) {
            aiConversationScroll.post(() -> {
                int conversationBottom = aiConversationView.getBottom();
                int target = Math.max(0, conversationBottom - aiConversationScroll.getHeight());
                aiConversationScroll.scrollTo(0, target);
            });
        }
    }

    private int selectionQuestion(boolean title) {
        NoteCanvasView.AiSelectionKind kind = aiSelectionSnapshot == null
                ? NoteCanvasView.AiSelectionKind.REGION : aiSelectionSnapshot.kind;
        switch (kind) {
            case TEXT:
                return title ? R.string.paper_question_text_title : R.string.paper_question_text;
            case INK:
                return title ? R.string.paper_question_handwriting_title : R.string.paper_question_handwriting;
            default:
                return title ? R.string.paper_question_region_title : R.string.paper_question_region;
        }
    }

    private void updateAiSelectionSuggestion() {
        if (aiExplainButton == null) return;
        aiExplainButton.setText(selectionQuestion(true));
        aiExplainButton.setContentDescription(getString(selectionQuestion(false)));
    }

    private void putAiSuggestionInDraft(String suggestion) {
        if (aiInputView == null) return;
        String existing = aiInputView.getText().toString();
        String draft = AiDraftSuggestion.merge(existing, suggestion);
        if (!existing.equals(draft)) {
            aiInputView.append(draft.substring(existing.length()));
        }
        aiInputView.requestFocus();
        aiInputView.setSelection(aiInputView.length());
    }

    private void requestAiMessage(String prompt) {
        if (aiBusy || aiMaterialLoading || aiConversationLoading
                || aiSelectionSnapshot == null || prompt.trim().isEmpty()) {
            return;
        }
        if (!canContinueAiContext()) {
            rotateAiWireContextPreservingMaterials();
            releaseAiSelectionSnapshot();
            aiReadScope = null;
            aiStatusView.setText(R.string.core_ai_note_changed_reselect);
            appendAiBoundary(getString(R.string.core_ai_note_changed_boundary));
            return;
        }
        final AiConfigStore.Profile profile = aiConfigStore.activeProfile();
        if (profile == null || !profile.structurallyComplete()) {
            showAiManagerDialog(() -> requestAiMessage(prompt));
            return;
        }
        if (!aiUploadConfirmed) {
            showAiUploadConfirmation(profile, prompt);
            return;
        }
        executeAiMessage(profile, prompt);
    }

    private void showAiUploadConfirmation(AiConfigStore.Profile profile, String prompt) {
        String target;
        if (profile.split) {
            target = getString(R.string.core_ai_route_transcribe,OpenAiCompatibleClient.resolveChatCompletionsUrl(profile.transcribeEndpoint))
                    + "\n" + getString(R.string.core_ai_route_answer,OpenAiCompatibleClient.resolveChatCompletionsUrl(profile.answerEndpoint));
        } else {
            target = OpenAiCompatibleClient.resolveChatCompletionsUrl(profile.directEndpoint);
        }
        List<String> materialTitles = aiReadScope == null
                ? java.util.Collections.emptyList() : aiReadScope.vaultTitles();
        String materials = materialTitles.isEmpty()
                ? getString(R.string.core_ai_material_none)
                : getString(R.string.core_ai_material_count,materialTitles.size(),android.text.TextUtils.join(getString(R.string.core_list_separator),materialTitles));
        String message=getString(R.string.core_ai_upload_scope,
                aiSelectionSnapshot.bitmap.getWidth(),aiSelectionSnapshot.bitmap.getHeight(),
                aiSelectionSnapshot.pngBytes.length/1024f,target,materials);
        new AlertDialog.Builder(this)
                .setTitle(R.string.core_ai_upload_confirm_title)
                .setMessage(message)
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(R.string.core_ai_confirm_send, (dialog, which) -> {
                    aiUploadConfirmed = true;
                    executeAiMessage(profile, prompt);
                })
                .show();
    }

    private void executeAiMessage(AiConfigStore.Profile profile, String prompt) {
        if (aiBusy || aiSelectionSnapshot == null || aiReadScope == null) {
            return;
        }
        if (!aiTurnFitsPersistenceBudget(prompt)) return;
        final AiConfigStore.Config directConfig;
        final AiConfigStore.Config transcribeConfig;
        final AiConfigStore.Config answerConfig;
        try {
            directConfig = profile.split ? null : aiConfigStore.directConfig(profile);
            transcribeConfig = profile.split ? aiConfigStore.transcribeConfig(profile) : null;
            answerConfig = profile.split ? aiConfigStore.answerConfig(profile) : null;
        } catch (Exception error) {
            addAiMessageBubble("assistant",
                    getString(R.string.core_ai_profile_read_error, safeError(error)), true);
            aiStatusView.setText(R.string.core_ai_config_unavailable);
            return;
        }

        clearRetryableAiRequest();
        String sentDraftKey = aiInputDraftKey;
        aiInputView.setText("");
        clearAiInputDraft(sentDraftKey);
        OpenAiCompatibleClient.Message userMessage =
                new OpenAiCompatibleClient.Message("user", prompt.trim());
        aiMessages.add(userMessage);
        addAiMessageBubble("user", userMessage.content, false);

        int session = aiSessionSerial;
        byte[] pngBytes = aiSelectionSnapshot.pngBytes.clone();
        final AiReadScope requestScope = aiReadScope;
        final NoteToolRegistry requestTools = requestScope.createToolRegistry();
        NoteToolContext toolContext = canvasView.createToolContext(
                aiSelectionSnapshot.sourceBounds);
        JSONObject pageMap = toolContext.readPageMap(
                Math.max(0, toolContext.selectionPageIndex()), true);
        JSONArray offeredTools;
        try {
            offeredTools = requestTools.describe();
        } catch (JSONException schemaFailure) {
            offeredTools = null;
        }
        boolean hintTurn = PaperHints.requested(prompt, getString(R.string.paper_hint_prompt));
        if (hintTurn && offeredTools != null) {
            JSONArray readers = new JSONArray();
            for (int i = 0; i < offeredTools.length(); i++) {
                JSONObject tool = offeredTools.optJSONObject(i);
                String name = tool == null ? "" : tool.optString("name");
                if ("search_vault".equals(name) || "read_vault_note".equals(name)) readers.put(tool);
            }
            offeredTools = readers;
        }
        AiPendingRequest request = new AiPendingRequest(++aiRequestSerial, session,
                currentNoteId, profile.id, profile.revision,
                profile.split ? executorLabel(profile, true) : "",
                executorLabel(profile, false), documentRevision, profile.split, pngBytes,
                directConfig, transcribeConfig, answerConfig,
                toolContext, pageMap, offeredTools, requestTools,
                hintTurn ? NoteTool.Permission.READ_ONLY : aiGrantedPermission,
                new ArrayList<>(aiMessages), aiSessionTranscript,
                aiReviewTranscriptCheck != null && aiReviewTranscriptCheck.isChecked());
        request.hintTurn = hintTurn;
        request.paperSource = aiSelectionSnapshot == null ? null : aiSelectionSnapshot.paperSource;
        startAiAttempt(request, false);
    }

    private boolean aiTurnFitsPersistenceBudget(String prompt) {
        if (aiConversationSnapshot == null) return false;
        if (aiVisibleTimeline.size() > AiConversationStore.MAX_TIMELINE_ENTRIES - 4
                || aiMessages.size() > AiConversationStore.MAX_WIRE_MESSAGES - 16) {
            aiStatusView.setText(R.string.core_ai_conversation_limit);
            return false;
        }
        try {
            List<AiConversationStore.VisibleEntry> visible =
                    new ArrayList<>(aiVisibleTimeline);
            visible.add(new AiConversationStore.VisibleEntry(
                    "message", "user", prompt.trim(), "", false));
            List<OpenAiCompatibleClient.Message> wire = new ArrayList<>(aiMessages);
            wire.add(new OpenAiCompatibleClient.Message("user", prompt.trim()));
            AiVaultSnapshot vault = aiReadScope.vaultSnapshot();
            String encoded = aiConversationSnapshot.next(visible, wire,
                    AiConversationStore.Selection.fromCanvas(aiSelectionSnapshot), vault,
                    aiConversationSnapshot.binding, aiSessionTranscript,
                    aiUploadConfirmed).toJson().toString();
            if (encoded.getBytes(StandardCharsets.UTF_8).length
                    > AiConversationStore.MAX_FILE_BYTES) {
                throw new IllegalStateException("AI 会话超过 8 MiB");
            }
            return true;
        } catch (Exception tooLarge) {
            aiStatusView.setText(R.string.core_ai_send_size_limit);
            return false;
        }
    }

    /** Starts or explicitly retries one frozen user turn without appending it again. */
    private void startAiAttempt(AiPendingRequest request, boolean retry) {
        if (request == null || request.session != aiSessionSerial ||
                aiSelectionSnapshot == null || request.toolsStarted) {
            return;
        }
        if (retry) {
            addAiNotice(getString(R.string.core_ai_retry_original));
        }
        retryableAiRequest = null;
        activeAiRequest = request;
        request.cancellation = new OpenAiCompatibleClient.Cancellation();
        updateAiRetryButton();
        setAiBusy(true);
        if (request.split) {
            switch (splitResumeStep(request.transcript, request.transcriptAccepted,
                    request.reviewTranscript)) {
                case TRANSCRIBE:
                    startTranscriptionLeg(request, request.cancellation);
                    break;
                case REVIEW:
                    showTranscriptReview(request, request.cancellation, request.transcript);
                    break;
                case ANSWER:
                    startAnswerLeg(request, request.cancellation);
                    break;
            }
        } else {
            aiStatusView.setText(R.string.core_ai_secure_connect);
            startCompletionRequest(request, request.directConfig, request.pngBytes,
                    request.pageMap, request.offeredTools, 0, request.cancellation);
        }
    }

    /** First split leg. Its output is reused by correction and answer retries. */
    private void startTranscriptionLeg(AiPendingRequest request,
                                       OpenAiCompatibleClient.Cancellation cancellation) {
        if (!ensureAiRecipientCurrent(request)) return;
        aiStatusView.setText(R.string.core_ai_transcribing);
        aiExecutor.execute(() -> {
            try {
                if (!aiRecipientMatchesCurrent(request)) {
                    runOnUiThread(() -> {
                        if (acceptsAiCallback(request, cancellation)) {
                            ensureAiRecipientCurrent(request);
                        }
                    });
                    return;
                }
                String transcript = OpenAiCompatibleClient.transcribe(
                        request.transcribeConfig, request.pngBytes, cancellation);
                runOnUiThread(() -> {
                    if (!acceptsAiCallback(request, cancellation)) return;
                    request.transcript = transcript;
                    if (request.reviewTranscript) {
                        showTranscriptReview(request, cancellation, transcript);
                    } else {
                        acceptTranscriptAndAnswer(request, cancellation, transcript, false);
                    }
                });
            } catch (Exception error) {
                failAiRequest(request, cancellation, error,
                        getString(R.string.core_ai_transcription_failed));
            }
        });
    }

    /** Optional one-time local correction; confirming does not call vision again. */
    private void showTranscriptReview(AiPendingRequest request,
                                      OpenAiCompatibleClient.Cancellation cancellation,
                                      String transcript) {
        if (!acceptsAiCallback(request, cancellation)) return;
        AlertDialog dialog = createAiTranscriptReviewDialog(transcript, corrected -> {
            aiTranscriptReviewDialog = null;
            acceptTranscriptAndAnswer(request, cancellation, corrected, true);
        }, () -> {
            aiTranscriptReviewDialog = null;
            cancelActiveAiRequest(true);
        });
        aiTranscriptReviewDialog = dialog;
        aiStatusView.setText(R.string.core_ai_transcript_ready);
        dialog.show();
    }

    /** Package-visible factory for a real UI regression without making a model call. */
    AlertDialog createAiTranscriptReviewDialog(String transcript,
                                               Consumer<String> onConfirm,
                                               Runnable onCancel) {
        EditText editor = new EditText(this);
        editor.setText(transcript);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setMinLines(8);
        editor.setMaxLines(16);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        editor.setContentDescription(getString(R.string.core_ai_transcription_editable));
        AtomicBoolean resolved = new AtomicBoolean();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.core_ai_transcript_title)
                .setMessage(R.string.core_ai_transcript_message)
                .setView(editor)
                .setNegativeButton(R.string.core_ai_cancel_this, null)
                .setPositiveButton(R.string.core_ai_transcript_continue, null)
                .create();
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(view -> {
                if (resolved.compareAndSet(false, true)) onCancel.run();
                dialog.dismiss();
            });
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                String corrected = editor.getText().toString().trim();
                if (corrected.isEmpty()) {
                    editor.setError(getString(R.string.core_ai_transcription_empty));
                    return;
                }
                if (resolved.compareAndSet(false, true)) onConfirm.accept(corrected);
                dialog.dismiss();
            });
        });
        dialog.setOnCancelListener(ignored -> {
            if (resolved.compareAndSet(false, true)) onCancel.run();
        });
        return dialog;
    }

    private void acceptTranscriptAndAnswer(AiPendingRequest request,
                                           OpenAiCompatibleClient.Cancellation cancellation,
                                           String transcript, boolean corrected) {
        if (!acceptsAiCallback(request, cancellation)) return;
        request.transcript = transcript;
        request.transcriptAccepted = true;
        aiSessionTranscript = transcript;
        if (!request.transcriptFolded) {
            addAiNotice(getString(corrected ? R.string.core_ai_transcription_corrected
                    : R.string.core_ai_transcription_passed));
            addAiMessageBubble("assistant",
                    getString(R.string.core_ai_transcription_message, transcript), false,
                    request.transcriptionExecutorLabel);
            foldTranscriptIntoConversation(request, transcript);
            request.transcriptFolded = true;
            persistAiConversation();
        }
        startAnswerLeg(request, cancellation);
    }

    /** The answer leg reasons over the frozen transcript as plain text. */
    private void startAnswerLeg(AiPendingRequest request,
                                OpenAiCompatibleClient.Cancellation cancellation) {
        aiStatusView.setText(R.string.core_ai_answer_connecting);
        startCompletionRequest(request, request.answerConfig, null, request.pageMap,
                request.offeredTools, 0, cancellation);
    }

    private void startCompletionRequest(AiPendingRequest request,
                                        AiConfigStore.Config config, byte[] pngBytes,
                                        JSONObject pageMap, JSONArray offeredTools, int round,
                                        OpenAiCompatibleClient.Cancellation cancellation) {
        if (!ensureAiRecipientCurrent(request)) return;
        List<OpenAiCompatibleClient.Message> wireMessages =
                new ArrayList<>(request.messages);
        if (request.hintTurn) {
            for (int i = wireMessages.size() - 1; i >= 0; i--) {
                OpenAiCompatibleClient.Message turn = wireMessages.get(i);
                if ("user".equals(turn.role)) {
                    wireMessages.set(i, new OpenAiCompatibleClient.Message("user",
                            turn.content + PaperHints.INSTRUCTION));
                    break;
                }
            }
        }
        aiExecutor.execute(() -> {
            try {
                if (!aiRecipientMatchesCurrent(request)) {
                    runOnUiThread(() -> {
                        if (acceptsAiCallback(request, cancellation)) {
                            ensureAiRecipientCurrent(request);
                        }
                    });
                    return;
                }
                OpenAiCompatibleClient.Completion completion =
                        OpenAiCompatibleClient.completeWithTools(config, pngBytes,
                                wireMessages, offeredTools, pageMap, cancellation);
                runOnUiThread(() -> {
                    if (!acceptsAiCallback(request, cancellation)) return;
                    handleAiCompletion(request, config, pngBytes, completion, round,
                            pageMap, cancellation);
                });
            } catch (Exception error) {
                failAiRequest(request, cancellation, error, null);
            }
        });
    }

    /** Last gate before a network leg. Includes credentials without persisting or displaying them. */
    private boolean ensureAiRecipientCurrent(AiPendingRequest request) {
        if (request != null && aiRecipientMatchesCurrent(request)) return true;
        rotateAiWireContextPreservingMaterials();
        aiStatusView.setText(R.string.core_ai_recipient_changed);
        addAiNotice(getString(R.string.core_ai_recipient_changed_notice));
        return false;
    }

    private boolean aiRecipientMatchesCurrent(AiPendingRequest request) {
        AiConfigStore.Profile current = aiConfigStore.activeProfile();
        if (current == null || !java.util.Objects.equals(
                request.recipientProfileId, current.id)
                || request.recipientProfileRevision != current.revision
                || request.split != current.split) {
            return false;
        }
        try {
            if (request.split) {
                return sameAiConfig(request.transcribeConfig,
                        aiConfigStore.transcribeConfig(current))
                        && sameAiConfig(request.answerConfig,
                        aiConfigStore.answerConfig(current));
            }
            return sameAiConfig(request.directConfig, aiConfigStore.directConfig(current));
        } catch (Exception unreadable) {
            return false;
        }
    }

    static boolean sameAiConfig(AiConfigStore.Config left, AiConfigStore.Config right) {
        if (left == right) return true;
        return left != null && right != null
                && java.util.Objects.equals(left.endpoint, right.endpoint)
                && java.util.Objects.equals(left.model, right.model)
                && java.util.Objects.equals(left.apiKey, right.apiKey);
    }

    /** Adds the transcript to the frozen wire turn and live history exactly once. */
    private void foldTranscriptIntoConversation(AiPendingRequest request, String transcript) {
        replaceLastUserTurn(request.messages, transcript);
        replaceLastUserTurn(aiMessages, transcript);
    }

    static void replaceLastUserTurn(List<OpenAiCompatibleClient.Message> messages,
                                    String transcript) {
        for (int index = messages.size() - 1; index >= 0; index--) {
            OpenAiCompatibleClient.Message message = messages.get(index);
            if ("user".equals(message.role)) {
                messages.set(index, new OpenAiCompatibleClient.Message("user",
                        message.content + "\n\n【圈选手写内容的文字转写】\n" + transcript));
                return;
            }
        }
    }

    static SplitResumeStep splitResumeStep(String transcript, boolean accepted,
                                           boolean reviewRequested) {
        if (transcript == null) return SplitResumeStep.TRANSCRIBE;
        if (!accepted && reviewRequested) return SplitResumeStep.REVIEW;
        return SplitResumeStep.ANSWER;
    }

    private boolean acceptsAiCallback(AiPendingRequest request,
                                      OpenAiCompatibleClient.Cancellation cancellation) {
        return activeAiRequest == request && request.cancellation == cancellation &&
                !cancellation.isCancelled() && request.session == aiSessionSerial &&
                aiSelectionSnapshot != null;
    }

    private void failAiRequest(AiPendingRequest request,
                               OpenAiCompatibleClient.Cancellation cancellation,
                               Exception error, String extraNotice) {
        runOnUiThread(() -> {
            if (!acceptsAiCallback(request, cancellation)) return;
            activeAiRequest = null;
            boolean cancelled = error instanceof OpenAiCompatibleClient.RequestCancelledException
                    || cancellation.isCancelled();
            if (error instanceof OpenAiCompatibleClient.ToolParameterRejectedException) {
                aiConfigStore.recordToolCapability(request.recipientProfileId,
                        request.recipientProfileRevision,
                        AiConfigStore.ToolCapability.EXPLICITLY_REJECTED);
            }
            retryableAiRequest = request.canRetry() ? request : null;
            setAiBusy(false);
            if (cancelled) {
                aiStatusView.setText(R.string.core_ai_cancelled_status);
                addAiNotice(getString(R.string.core_ai_cancelled_notice));
            } else if (request.toolsStarted) {
                aiStatusView.setText(R.string.core_ai_tool_result_followup_status);
                addAiNotice(getString(R.string.core_ai_tool_followup_error,safeError(error)));
            } else {
                String failedExecutor = request.split && request.transcript == null
                        ? request.transcriptionExecutorLabel : request.answerExecutorLabel;
                addAiMessageBubble("assistant", getString(R.string.core_ai_request_failed,safeError(error)), true,
                        failedExecutor);
                aiStatusView.setText(R.string.core_ai_retryable_failure);
                if (extraNotice != null) addAiNotice(extraNotice);
            }
            updateAiRetryButton();
        });
    }

    private void retryAiRequest() {
        if (aiBusy || retryableAiRequest == null) return;
        AiPendingRequest request = retryableAiRequest;
        if (!mayRetryAiRequest(request.toolsStarted, request.session, aiSessionSerial,
                aiSelectionSnapshot != null)) {
            clearRetryableAiRequest();
            aiStatusView.setText(R.string.core_ai_context_changed);
            return;
        }
        if (!matchesAiDocument(request)) {
            clearRetryableAiRequest();
            aiStatusView.setText(R.string.core_ai_note_changed_retry);
            addAiNotice(getString(R.string.core_ai_note_changed_action_notice));
            return;
        }
        startAiAttempt(request, true);
    }

    static boolean mayRetryAiRequest(boolean toolsStarted, int requestSession,
                                     int currentSession, boolean hasSelection) {
        return !toolsStarted && requestSession == currentSession && hasSelection;
    }

    private void cancelActiveAiRequest(boolean userVisible) {
        AiPendingRequest request = activeAiRequest;
        if (request == null) return;
        activeAiRequest = null;
        OpenAiCompatibleClient.Cancellation cancellation = request.cancellation;
        if (cancellation != null) cancellation.cancel();
        if (aiTranscriptReviewDialog != null) {
            AlertDialog dialog = aiTranscriptReviewDialog;
            aiTranscriptReviewDialog = null;
            if (dialog.isShowing()) dialog.dismiss();
        }
        retryableAiRequest = request.canRetry() ? request : null;
        setAiBusy(false);
        if (userVisible) {
            if (request.toolsStarted) {
                aiStatusView.setText(R.string.core_ai_stop_followup_status);
                addAiNotice(getString(R.string.core_ai_stop_followup_action_notice));
            } else {
                aiStatusView.setText(R.string.core_ai_cancelled_status);
                addAiNotice(getString(R.string.core_ai_cancelled_notice));
            }
        }
        updateAiRetryButton();
    }

    private void clearRetryableAiRequest() {
        retryableAiRequest = null;
        updateAiRetryButton();
    }

    private void clearAiRequestState() {
        cancelActiveAiRequest(false);
        retryableAiRequest = null;
        if (aiTranscriptReviewDialog != null) {
            AlertDialog dialog = aiTranscriptReviewDialog;
            aiTranscriptReviewDialog = null;
            if (dialog.isShowing()) dialog.dismiss();
        }
        updateAiRetryButton();
    }

    private void updateAiRetryButton() {
        if (aiRetryButton != null) {
            aiRetryButton.setVisibility(!aiBusy && retryableAiRequest != null &&
                    retryableAiRequest.canRetry() ? View.VISIBLE : View.GONE);
        }
    }

    /** Routes prose to the card and explicitly requested tools to the document. */
    private void handleAiCompletion(AiPendingRequest request,
                                    AiConfigStore.Config config, byte[] pngBytes,
                                    OpenAiCompatibleClient.Completion completion, int round,
                                    JSONObject pageMap,
                                    OpenAiCompatibleClient.Cancellation cancellation) {
        if (!completion.toolCalls.isEmpty()) {
            if (!completion.displayContent.isEmpty()) {
                addAiMessageBubble("assistant", completion.displayContent, false,
                        request.answerExecutorLabel);
            }
            request.toolsHonoured = true;
            aiToolsHonoured = true;
            recordToolCapabilityEvidence(request.recipientProfileId,
                    request.recipientProfileRevision, completion, request.tools);
            if (!matchesAiDocument(request)) {
                // Do not retain an assistant tool-call turn without matching
                // tool results; that would make the next provider request an
                // invalid conversation. Preserve any prose as an ordinary turn.
                if (!completion.content.isEmpty()) {
                    appendAiHistory(request, new OpenAiCompatibleClient.Message(
                            "assistant", completion.content));
                }
                request.toolsStarted = true;
                activeAiRequest = null;
                retryableAiRequest = null;
                setAiBusy(false);
                addAiNotice(getString(R.string.core_ai_note_changed_tools_not_run));
                aiStatusView.setText(R.string.core_ai_note_changed_tools_status);
                return;
            }
            appendAiHistory(request, new OpenAiCompatibleClient.Message("assistant",
                    completion.content, completion.toolCalls, null));
            runAiToolCalls(request, config, pngBytes, completion, round + 1,
                    pageMap, cancellation);
            return;
        }
        commitAssistantMessage(request, completion.content, completion.displayContent,
                request.answerExecutorLabel);
        activeAiRequest = null;
        retryableAiRequest = null;
        setAiBusy(false);
        boolean sameDocument = matchesAiDocument(request);
        boolean wantsLegacyFallback = request.permission != NoteTool.Permission.READ_ONLY &&
                !request.toolsHonoured;
        if (wantsLegacyFallback) {
            addLegacyWriteOffer(request, completion.displayContent, sameDocument);
            return;
        }
        aiStatusView.setText(round > 0 ? R.string.core_ai_tool_summary_status
                : R.string.core_ai_answer_complete_status);
    }

    static boolean mayApplyLegacyFallback(NoteTool.Permission frozenPermission,
                                          boolean toolsHonoured,
                                          boolean sameDocument) {
        return frozenPermission != NoteTool.Permission.READ_ONLY && !toolsHonoured &&
                sameDocument;
    }

    private void addLegacyWriteOffer(AiPendingRequest request, String answer,
                                     boolean sameDocument) {
        int answerIndex = registerAdoptableAnswer(answer, request.permission, sameDocument);
        addAiNotice(getString(R.string.core_ai_plain_answer_notice));
        if (answerIndex >= 0) {
            addAnswerAdoptionAction(aiVisibleTimeline.get(answerIndex), answerIndex,
                    canvasView.aiConversationFingerprint());
            aiStatusView.setText(R.string.core_ai_answer_ready_to_write);
        } else {
            aiStatusView.setText(R.string.core_ai_answer_write_blocked);
        }
    }

    private int registerAdoptableAnswer(String answer, NoteTool.Permission permission,
                                        boolean sameDocument) {
        if (sameDocument && permission != NoteTool.Permission.READ_ONLY
                && aiPdfDigestAvailable && canvasView != null && aiResultAnchorBounds != null) {
            for (int index = aiVisibleTimeline.size() - 1; index >= 0; index--) {
                AiConversationStore.VisibleEntry candidate = aiVisibleTimeline.get(index);
                if ("message".equals(candidate.kind) && "assistant".equals(candidate.role)
                        && answer.equals(candidate.text) && candidate.adoptionId.isEmpty()) {
                    AiConversationStore.VisibleEntry adoptable = candidate.withAdoption(
                            UUID.randomUUID().toString(), canvasView.aiConversationFingerprint(),
                            aiPdfDigest, permission.name(), aiResultAnchorBounds);
                    aiVisibleTimeline.set(index, adoptable);
                    persistAiConversation();
                    return index;
                }
            }
        }
        return -1;
    }

    private void appendAiHistory(AiPendingRequest request,
                                 OpenAiCompatibleClient.Message message) {
        request.messages.add(message);
        aiMessages.add(message);
        persistAiConversation();
    }

    private boolean finishAiMutation(NoteCanvasView.AiEditRecord record,
                                     NoteCanvasView.AiEditSnapshot before) {
        boolean changed = canvasView.recordAiEditDelta(record, before);
        canvasView.endAiUndoTransaction(record.ownerId, changed);
        if (changed) advanceAiConversationBaseline();
        return changed;
    }

    private boolean recordToolCapabilityEvidence(String profileId, long profileRevision,
                                                 OpenAiCompatibleClient.Completion completion,
                                                 NoteToolRegistry registry) {
        if (completion == null || registry == null) return false;
        for (OpenAiCompatibleClient.ToolCall call : completion.toolCalls) {
            if (call != null && call.id != null && !call.id.trim().isEmpty()
                    && call.id.length() <= 256 && registry.find(call.name) != null) {
                return aiConfigStore.recordToolCapability(profileId, profileRevision,
                        AiConfigStore.ToolCapability.CONFIRMED);
            }
        }
        return false;
    }

    boolean recordToolEvidenceForTest(OpenAiCompatibleClient.Completion completion) {
        AiConfigStore.Profile profile = aiConfigStore.activeProfile();
        NoteToolRegistry registry = aiReadScope == null
                ? NoteTools.createDefault() : aiReadScope.createToolRegistry();
        return profile != null && recordToolCapabilityEvidence(profile.id,
                profile.revision, completion, registry);
    }

    NoteTool.Result applyAiToolForTest(String name, JSONObject arguments,
                                       NoteCanvasView.AiEditRecord record) {
        NoteCanvasView.AiEditSnapshot before = canvasView.captureAiEditSnapshot();
        canvasView.beginAiUndoTransaction(record.ownerId);
        NoteTool.Result result;
        try {
            NoteToolRegistry registry = aiReadScope == null
                    ? NoteTools.createDefault() : aiReadScope.createToolRegistry();
            result = registry.invoke(name, arguments,
                    canvasView.createToolContext(aiSelectionSnapshot == null
                            ? new RectF() : aiSelectionSnapshot.sourceBounds),
                    aiGrantedPermission);
        } finally {
            finishAiMutation(record, before);
        }
        return result;
    }

    private void commitAssistantMessage(AiPendingRequest request, String wireContent,
                                        String displayContent, String executor) {
        OpenAiCompatibleClient.Message message =
                new OpenAiCompatibleClient.Message("assistant", wireContent);
        if (request == null) {
            aiMessages.add(message);
            persistAiConversation();
        } else {
            appendAiHistory(request, message);
        }
        PaperSource source = request != null ? request.paperSource
                : aiSelectionSnapshot == null ? null : aiSelectionSnapshot.paperSource;
        boolean hints = request != null && request.hintTurn;
        int reveal = hints ? (PaperHints.parse(displayContent) == null ? 0 : 1) : -1;
        AiConversationStore.VisibleEntry entry = new AiConversationStore.VisibleEntry(
                "message", "assistant", displayContent, executor, false).withPaper(source, reveal);
        aiVisibleTimeline.add(entry);
        persistAiConversation();
        showPaperAnswer(entry, aiVisibleTimeline.size() - 1);
    }

    private boolean matchesAiDocument(AiPendingRequest request) {
        return sameAiDocument(request.noteId, currentNoteId,
                request.expectedDocumentRevision, documentRevision);
    }

    static boolean sameAiDocument(String expectedId, String currentId,
                                  long expectedRevision, long currentRevision) {
        return java.util.Objects.equals(expectedId, currentId) &&
                expectedRevision == currentRevision;
    }

    /** Executes tools once, then continues with the same cancellable request chain. */
    private void runAiToolCalls(AiPendingRequest request,
                                AiConfigStore.Config config, byte[] pngBytes,
                                OpenAiCompatibleClient.Completion completion, int round,
                                JSONObject pageMap,
                                OpenAiCompatibleClient.Cancellation cancellation) {
        request.toolsStarted = true;
        retryableAiRequest = null;
        updateAiRetryButton();
        aiStatusView.setText(getString(R.string.core_ai_tool_calls_running,
                completion.toolCalls.size()));
        if (canvasView.isUserInteractionActive()) {
            for (OpenAiCompatibleClient.ToolCall call : completion.toolCalls) {
                CachedToolResult cached = request.toolReplay.find(call);
                String payload;
                if (cached != null && cached.matches(call)) {
                    // This call already ran before the pointer became active.
                    // Replaying its original result is required for protocol
                    // consistency and must never imply that it is safe to rerun.
                    payload = cached.payload;
                } else if (cached != null) {
                    payload = toolErrorPayload("同一 tool_call_id 的工具或参数发生变化，未重复执行");
                } else {
                    NoteTool.Result rejected = NoteTool.Result.error("用户正在书写或拖动，本批工具未执行");
                    request.toolReplay.record(call, rejected);
                    payload = rejected.payload.toString();
                }
                appendAiHistory(request, OpenAiCompatibleClient.Message.toolResult(
                        call.id, payload));
            }
            addAiNotice(getString(R.string.core_ai_tool_interaction_busy));
            startCompletionRequest(request, config, pngBytes, pageMap,
                    round < MAX_AI_TOOL_ROUNDS ? request.offeredTools : null,
                    round, cancellation);
            return;
        }
        NoteCanvasView.AiEditSnapshot before = canvasView.captureAiEditSnapshot();
        boolean mutated;
        canvasView.beginAiUndoTransaction(request.edits.ownerId);
        try {
            for (OpenAiCompatibleClient.ToolCall call : completion.toolCalls) {
                CachedToolResult cached = request.toolReplay.find(call);
                if (cached != null) {
                    String payload;
                    String summary;
                    boolean ok;
                    if (cached.matches(call)) {
                        payload = cached.payload;
                        summary = getString(R.string.core_ai_tool_cached_result, cached.summary);
                        ok = cached.ok;
                    } else {
                        payload = toolErrorPayload(
                                "同一 tool_call_id 的工具或参数发生变化，未重复执行");
                        summary = getString(R.string.core_ai_tool_duplicate_rejected);
                        ok = false;
                    }
                    appendAiHistory(request,
                            OpenAiCompatibleClient.Message.toolResult(call.id, payload));
                    addAiNotice(getString(R.string.core_ai_tool_action_result,
                            getString(ok ? R.string.core_ai_tool_executed : R.string.core_ai_tool_not_executed),
                            call.name, summary));
                    continue;
                }
                request.executedToolCallIds.add(call.id);
                aiExecutedToolCallIds.add(request.id + "\u0000" + call.id);
                NoteTool.Result result = request.tools.invoke(call.name, call.arguments,
                        request.toolContext, request.permission);
                request.toolReplay.record(call, result);
                appendAiHistory(request, OpenAiCompatibleClient.Message.toolResult(call.id,
                        result.payload.toString()));
                addAiNotice(getString(R.string.core_ai_tool_action_result,
                        getString(result.ok ? R.string.core_ai_tool_executed : R.string.core_ai_tool_not_executed),
                        call.name, result.summary));
            }
        } finally {
            mutated = finishAiMutation(request.edits, before);
        }
        if (mutated) {
            updateTextBoxOverlays(canvasView.getTextBoxes());
            ensureAiEditCard(request);
            // These changes belong to this same frozen request. Later tool rounds
            // may use the refreshed layout, but unrelated user edits still fail
            // the revision guard above.
            request.expectedDocumentRevision = documentRevision;
        }

        boolean allowMoreTools = round < MAX_AI_TOOL_ROUNDS;
        JSONArray nextTools = null;
        if (allowMoreTools) {
            try {
                nextTools = request.hintTurn ? request.offeredTools : request.tools.describe();
            } catch (JSONException ignored) {
                nextTools = null;
            }
        } else {
            addAiNotice(getString(R.string.core_ai_tool_round_limit));
        }
        JSONObject refreshedMap = mutated && allowMoreTools
                ? request.toolContext.readPageMap(
                        Math.max(0, request.toolContext.selectionPageIndex()), true)
                : pageMap;
        startCompletionRequest(request, config, pngBytes, refreshedMap, nextTools,
                round, cancellation);
    }

    static String toolCallSignature(OpenAiCompatibleClient.ToolCall call) {
        return (call == null ? "" : call.name) + "\u0000"
                + (call == null || call.arguments == null ? "{}" : call.arguments.toString());
    }

    private static String toolErrorPayload(String message) {
        try {
            return new JSONObject().put("error", message).toString();
        } catch (JSONException ignored) {
            return "{\"error\":\"tool call rejected\"}";
        }
    }

    private void setAiBusy(boolean busy) {
        aiBusy = busy;
        updateAiInteractionEnabled();
        updateAiCardTitle();
        updateAiRetryButton();
        refreshAiEditCards();
    }

    private void setAiMaterialLoading(boolean loading) {
        aiMaterialLoading = loading;
        updateAiInteractionEnabled();
        updateAiCardTitle();
    }

    private void updateAiInteractionEnabled() {
        updateAiSelectionSuggestion();
        boolean enabled = !aiBusy && !aiMaterialLoading && !aiConversationLoading;
        if (aiSendButton != null) {
            // The primary action becomes a real local cancel while a request is
            // active. It stays usable even though all request-shaping controls
            // are frozen until this turn ends.
            aiSendButton.setEnabled(!aiMaterialLoading);
            aiSendButton.setText(aiBusy ? getString(R.string.core_cancel) : getString(R.string.core_send));
            aiExplainButton.setEnabled(enabled);
            aiMarkdownButton.setEnabled(enabled);
            aiDiagramButton.setEnabled(enabled);
        }
        if (aiInputView != null) aiInputView.setEnabled(enabled);
        if (aiReviewTranscriptCheck != null) aiReviewTranscriptCheck.setEnabled(enabled);
        if (aiInlineOutputButton != null) aiInlineOutputButton.setEnabled(enabled);
        if (aiCardOutputButton != null) aiCardOutputButton.setEnabled(enabled);
        if (aiSettingsButton != null) {
            aiSettingsButton.setEnabled(enabled);
        }
        if (aiMaterialsButton != null) {
            aiMaterialsButton.setEnabled(enabled);
        }
        if (aiMaterialsPreviewButton != null) {
            aiMaterialsPreviewButton.setEnabled(enabled && aiReadScope != null
                    && aiReadScope.hasVaultNotes());
        }
    }

    private static String joinChinese(List<String> values) {
        StringBuilder result = new StringBuilder();
        for (String value : values) {
            if (result.length() > 0) {
                result.append("、");
            }
            result.append(value);
        }
        return result.toString();
    }

    /**
     * Profile manager in the style of cc-switch: every saved configuration is a
     * switchable slot, tapping a row makes it active for the next request, and
     * each row can be edited or deleted. The direct multimodal route and the
     * split transcribe+answer route are both just profiles here.
     */
    private void showAiManagerDialog(Runnable afterSave) {
        if (aiBusy || aiMaterialLoading) {
            Toast.makeText(this, getString(R.string.core_ai_wait), Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(22), dp(8), dp(22), 0);

        AiConfigStore.Profile active = aiConfigStore.activeProfile();
        TextView activeLabel = text(getString(R.string.core_active_profile, active == null ? getString(R.string.core_unconfigured) : active.name),
                14, INK_COLOR);
        activeLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        content.addView(activeLabel);
        TextView managerHint = text(getString(R.string.core_manager_hint),
                12, SECONDARY_TEXT);
        LinearLayout.LayoutParams managerHintParams = matchWrap();
        managerHintParams.topMargin = dp(4);
        content.addView(managerHint, managerHintParams);

        ScrollView listScroll = new ScrollView(this);
        LinearLayout profileList = new LinearLayout(this);
        profileList.setOrientation(LinearLayout.VERTICAL);
        profileList.setPadding(0, dp(8), 0, dp(4));
        listScroll.addView(profileList, matchWrap());
        content.addView(listScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300)));

        Button newButton = pillButton(getString(R.string.core_new_profile), BUTTON_PRIMARY);
        newButton.setMinHeight(dp(48));
        LinearLayout.LayoutParams newButtonParams = matchWrap();
        newButtonParams.topMargin = dp(8);
        content.addView(newButton, newButtonParams);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.core_ai_config))
                .setMessage(getString(R.string.core_ai_security))
                .setView(content)
                .setNegativeButton(getString(R.string.core_close), null)
                .setPositiveButton(getString(R.string.core_done), (ignored, which) -> {
                    if (afterSave != null) {
                        afterSave.run();
                    }
                })
                .create();
        newButton.setOnClickListener(view -> showProfileEditorDialog(null,
                () -> rebuildProfileListRows(profileList)));
        rebuildProfileListRows(profileList);
        dialog.show();
    }

    private void rebuildProfileListRows(LinearLayout container) {
        container.removeAllViews();
        List<AiConfigStore.Profile> profiles = aiConfigStore.listProfiles();
        String activeId = aiConfigStore.activeProfileId();
        if (profiles.isEmpty()) {
            TextView empty = text(getString(R.string.core_no_profiles),
                    12, Color.rgb(91, 103, 113));
            empty.setPadding(0, dp(16), 0, dp(8));
            container.addView(empty, matchWrap());
            return;
        }
        for (AiConfigStore.Profile profile : profiles) {
            container.addView(buildProfileRow(profile, profile.id.equals(activeId),
                    () -> rebuildProfileListRows(container)));
        }
    }

    private View buildProfileRow(AiConfigStore.Profile profile, boolean isActive,
                                 Runnable onChanged) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(8), dp(10));
        GradientDrawable background = roundedBackground(
                isActive ? ACCENT_TINT : CARD_COLOR,
                isActive ? ACCENT_COLOR : CARD_STROKE, 18f);
        row.setBackground(background);
        applyPressFeedback(row, 18f);

        LinearLayout.LayoutParams rowParams = matchWrap();
        rowParams.topMargin = dp(6);
        row.setLayoutParams(rowParams);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView nameView = text((isActive ? "● " : "") + profile.name, 14, Color.rgb(23, 33, 43));
        nameView.setTypeface(Typeface.DEFAULT_BOLD);
        info.addView(nameView);
        String capability;
        switch (profile.toolCapability) {
            case CONFIRMED: capability = getString(R.string.core_capability_confirmed); break;
            case EXPLICITLY_REJECTED: capability = getString(R.string.core_capability_rejected); break;
            default: capability = getString(R.string.core_capability_unknown);
        }
        info.addView(text(profile.summary() + " · " + capability,
                12, Color.rgb(91, 103, 113)));
        row.addView(info);

        row.setOnClickListener(view -> {
            if (isActive) {
                return;
            }
            if (!activateAiProfile(profile)) return;
            Toast.makeText(this, getString(R.string.core_profile_switched, profile.name), Toast.LENGTH_SHORT).show();
            onChanged.run();
        });

        Button editButton = pillButton(getString(R.string.core_edit), BUTTON_QUIET);
        editButton.setTextSize(12);
        editButton.setMinHeight(dp(48));
        editButton.setMinWidth(dp(56));
        editButton.setOnClickListener(view -> showProfileEditorDialog(profile.id, onChanged));
        row.addView(editButton);

        Button deleteButton = pillButton(getString(R.string.core_delete), BUTTON_DANGER);
        deleteButton.setTextSize(12);
        deleteButton.setMinHeight(dp(48));
        deleteButton.setMinWidth(dp(56));
        deleteButton.setOnClickListener(view -> new AlertDialog.Builder(this)
                .setTitle(getString(R.string.core_delete_profile_title))
                .setMessage(getString(R.string.core_profile_deleted, profile.name))
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(getString(R.string.core_delete), (ignored, which) -> {
                    if (!deleteAiProfile(profile)) return;
                    onChanged.run();
                })
                .show());
        row.addView(deleteButton);
        return row;
    }

    private void showProfileEditorDialog(String editId, Runnable afterSave) {
        AiConfigStore.Profile existing = null;
        if (editId != null) {
            for (AiConfigStore.Profile candidate : aiConfigStore.listProfiles()) {
                if (candidate.id.equals(editId)) {
                    existing = candidate;
                    break;
                }
            }
        }
        final boolean creating = existing == null;
        final AiConfigStore.Profile current = existing != null ? existing : new AiConfigStore.Profile();

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(22), dp(8), dp(22), 0);

        HandoffChoiceSpinner presetSpinner = new HandoffChoiceSpinner(this);
        presetSpinner.setChoiceTitle(getString(R.string.core_vendor_preset));
        AiConfigStore.VendorPreset[] presets = AiConfigStore.vendorPresets();
        String[] presetLabels = new String[presets.length];
        for (int index = 0; index < presets.length; index++) {
            presetLabels[index] = presets[index].label;
        }
        ArrayAdapter<String> presetAdapter = ChoiceRows.spinnerAdapter(presetSpinner, presetLabels);
        presetSpinner.setAdapter(presetAdapter);
        content.addView(labeledField(getString(R.string.core_vendor_preset), presetSpinner), matchWrap());
        TextView presetHint = text(presets[0].hint, 12, SECONDARY_TEXT);
        presetHint.setPadding(dp(4), dp(2), dp(4), 0);
        content.addView(presetHint, matchWrap());

        EditText nameInput = new EditText(this);
        nameInput.setSingleLine(true);
        nameInput.setHint(getString(R.string.core_profile_example));
        nameInput.setText(current.name);
        content.addView(labeledField(getString(R.string.core_profile_name), nameInput), matchWrap());

        HandoffChoiceSpinner modeSpinner = new HandoffChoiceSpinner(this);
        modeSpinner.setChoiceTitle(getString(R.string.core_route));
        ArrayAdapter<String> modeAdapter = ChoiceRows.spinnerAdapter(modeSpinner,
                new String[]{getString(R.string.core_direct_multimodal),
                        getString(R.string.core_two_step)});
        modeSpinner.setAdapter(modeAdapter);
        modeSpinner.setSelection(current.split ? 1 : 0);
        content.addView(labeledField(getString(R.string.core_route), modeSpinner), matchWrap());

        LinearLayout directGroup = new LinearLayout(this);
        directGroup.setOrientation(LinearLayout.VERTICAL);
        content.addView(directGroup, matchWrap());
        LinearLayout splitGroup = new LinearLayout(this);
        splitGroup.setOrientation(LinearLayout.VERTICAL);
        splitGroup.addView(text(getString(R.string.core_two_step_help),
                12, Color.rgb(91, 103, 113)));
        content.addView(splitGroup, matchWrap());

        EditText directEndpointInput = labeledInput(directGroup, getString(R.string.core_api_base),
                "https://example.com/v1", current.directEndpoint, false);
        EditText directModelInput = labeledInput(directGroup, getString(R.string.core_image_model),
                "vision-model-name", current.directModel, false);
        EditText directKeyInput = labeledInput(directGroup, getString(R.string.core_keystore_key),
                current.hasDirectKey() ? getString(R.string.core_saved_key_hint) : getString(R.string.core_enter_api_key), "", true);

        EditText transcribeEndpointInput = labeledInput(splitGroup, getString(R.string.core_transcription_api),
                "https://example.com/v1", current.transcribeEndpoint, false);
        EditText transcribeModelInput = labeledInput(splitGroup, getString(R.string.core_transcription_model),
                "vision-or-ocr-model", current.transcribeModel, false);
        EditText transcribeKeyInput = labeledInput(splitGroup, getString(R.string.core_transcription_key),
                current.hasTranscribeKey() ? getString(R.string.core_saved_key_hint) : getString(R.string.core_enter_api_key), "", true);
        EditText answerEndpointInput = labeledInput(splitGroup, getString(R.string.core_response_api),
                "https://example.com/v1", current.answerEndpoint, false);
        EditText answerModelInput = labeledInput(splitGroup, getString(R.string.core_response_model),
                "text-model", current.answerModel, false);
        EditText answerKeyInput = labeledInput(splitGroup, getString(R.string.core_response_key),
                current.hasAnswerKey() ? getString(R.string.core_saved_key_hint) : getString(R.string.core_enter_api_key), "", true);

        Runnable applyModeVisibility = () -> {
            boolean split = modeSpinner.getSelectedItemPosition() == 1;
            directGroup.setVisibility(split ? View.GONE : View.VISIBLE);
            splitGroup.setVisibility(split ? View.VISIBLE : View.GONE);
        };
        modeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                applyModeVisibility.run();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        presetSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                presetHint.setText(presets[position].hint);
                if (position <= 0) {
                    return;
                }
                AiConfigStore.VendorPreset preset = presets[position];
                boolean split = modeSpinner.getSelectedItemPosition() == 1;
                if (split) {
                    transcribeEndpointInput.setText(preset.baseUrl);
                    transcribeModelInput.setText(preset.transcribeModel);
                    answerEndpointInput.setText(preset.baseUrl);
                    answerModelInput.setText(preset.answerModel);
                } else {
                    directEndpointInput.setText(preset.baseUrl);
                    directModelInput.setText(preset.directModel);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(creating ? getString(R.string.core_new_ai_profile) : getString(R.string.core_edit_ai_profile))
                .setView(content)
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(getString(R.string.core_secure_save), null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String name = nameInput.getText().toString().trim();
                    if (name.isEmpty()) {
                        nameInput.setError(getString(R.string.core_profile_name_error));
                        return;
                    }
                    boolean split = modeSpinner.getSelectedItemPosition() == 1;
                    try {
                        AiConfigStore.Profile saved = new AiConfigStore.Profile();
                        saved.id = current.id;
                        saved.name = name;
                        saved.split = split;
                        String directKey = null;
                        String transcribeKey = null;
                        String answerKey = null;
                        if (!split) {
                            String endpoint = directEndpointInput.getText().toString().trim();
                            String model = directModelInput.getText().toString().trim();
                            if (!isValidHttpsEndpoint(endpoint)) {
                                directEndpointInput.setError(getString(R.string.core_https_endpoint_required));
                                return;
                            }
                            if (model.isEmpty()) {
                                directModelInput.setError(getString(R.string.core_model_name_required));
                                return;
                            }
                            String key = directKeyInput.getText().toString().trim();
                            if (key.isEmpty() && !current.hasDirectKey()) {
                                directKeyInput.setError(getString(R.string.core_enter_api_key));
                                return;
                            }
                            directKey = key;
                            saved.directEndpoint = endpoint;
                            saved.directModel = model;
                        } else {
                            String transcribeEndpoint = transcribeEndpointInput.getText().toString().trim();
                            String transcribeModel = transcribeModelInput.getText().toString().trim();
                            String answerEndpoint = answerEndpointInput.getText().toString().trim();
                            String answerModel = answerModelInput.getText().toString().trim();
                            if (!isValidHttpsEndpoint(transcribeEndpoint)) {
                                transcribeEndpointInput.setError(getString(R.string.core_https_endpoint_required));
                                return;
                            }
                            if (transcribeModel.isEmpty()) {
                                transcribeModelInput.setError(getString(R.string.core_transcription_model_required));
                                return;
                            }
                            if (!isValidHttpsEndpoint(answerEndpoint)) {
                                answerEndpointInput.setError(getString(R.string.core_https_endpoint_required));
                                return;
                            }
                            if (answerModel.isEmpty()) {
                                answerModelInput.setError(getString(R.string.core_response_model_required));
                                return;
                            }
                            String key = transcribeKeyInput.getText().toString().trim();
                            if (key.isEmpty() && !current.hasTranscribeKey()) {
                                transcribeKeyInput.setError(getString(R.string.core_transcription_key_required));
                                return;
                            }
                            transcribeKey = key;
                            String answerKeyValue = answerKeyInput.getText().toString().trim();
                            if (answerKeyValue.isEmpty() && !current.hasAnswerKey()) {
                                answerKeyInput.setError(getString(R.string.core_response_key_required));
                                return;
                            }
                            answerKey = answerKeyValue;
                            saved.transcribeEndpoint = transcribeEndpoint;
                            saved.transcribeModel = transcribeModel;
                            saved.answerEndpoint = answerEndpoint;
                            saved.answerModel = answerModel;
                        }
                        boolean changesActive = creating
                                || saved.id.equals(aiConfigStore.activeProfileId());
                        if (!saveAiProfile(saved, directKey, transcribeKey, answerKey,
                                changesActive)) return;
                        aiStatusView.setText(R.string.ai_config_saved);
                        dialog.dismiss();
                        if (afterSave != null) {
                            afterSave.run();
                        }
                    } catch (Exception error) {
                        Toast.makeText(this, R.string.core_secure_save_failed, Toast.LENGTH_LONG).show();
                    }
                }));
        dialog.show();
    }

    private EditText labeledInput(LinearLayout group, String label, String hint, String value, boolean secret) {
        TextView caption = text(label, 12, SECONDARY_TEXT);
        caption.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        group.addView(caption);
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(hint);
        input.setInputType(secret
                ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(value == null ? "" : value);
        stylePaperInput(input);
        LinearLayout.LayoutParams inputParams = matchWrap();
        inputParams.topMargin = dp(4);
        inputParams.bottomMargin = dp(12);
        group.addView(input, inputParams);
        return input;
    }

    private boolean isValidHttpsEndpoint(String endpoint) {
        try {
            java.net.URL url = new java.net.URL(
                    OpenAiCompatibleClient.resolveChatCompletionsUrl(endpoint));
            return "https".equalsIgnoreCase(url.getProtocol()) && !url.getHost().isEmpty();
        } catch (Exception error) {
            return false;
        }
    }

    private void setActionEnabled(View button, boolean enabled) {
        if (button == null) return;
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.38f);
    }

    // ===================== 知识库：手写 → 格式笔记 =====================

    /** Opens the note and waits for its async restore before digitizing. */
    private void openNoteThenDigitize(NoteStore.Entry entry) {
        openNote(entry);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!editorVisible || !entry.id.equals(currentNoteId)) {
                    return;
                }
                if (!restoreCompleted) {
                    handler.postDelayed(this, 120);
                    return;
                }
                startDigitizationForCurrentNote();
            }
        }, 150);
    }

    private void startDigitizationForCurrentNote() {
        if (!editorVisible || !restoreCompleted || currentNoteId == null) return;
        if (blockForUnresolvedManualDraft()) return;
        if (!commitInlineTextEditorExcept(null)) return;
        if(documentRevision!=lastSavedRevision){
            pendingDigitizationNoteId=currentNoteId;
            saveDocument(false);
            return;
        }
        continueDigitizationForCurrentNote();
    }

    private void continueDigitizationForCurrentNote() {
        if (!editorVisible || !restoreCompleted || currentNoteId == null) return;
        if (digitizationController == null) digitizationController = new DigitizationController(this, vaultStore,
                () -> showAiManagerDialog(null));
        AiConfigStore.Profile profile = aiConfigStore.activeProfile();
        AiConfigStore.Config config = null;
        try {
            if (profile != null && profile.structurallyComplete()) {
                config = profile.split ? aiConfigStore.transcribeConfig(profile) : aiConfigStore.directConfig(profile);
            }
        } catch (Exception error) {
            Toast.makeText(this, R.string.core_model_credentials_unavailable, Toast.LENGTH_LONG).show();
        }
        long sourceUpdatedAt = System.currentTimeMillis();
        if (documentRevision == lastSavedRevision) {
            for (NoteStore.Entry entry : lastShelfEntries) {
                if (currentNoteId.equals(entry.id)) { sourceUpdatedAt = entry.updatedAt; break; }
            }
        }
        digitizationController.open(canvasView, currentNoteId, currentNoteTitle,
                profile == null ? "" : profile.id, config, sourceUpdatedAt);
    }

    // ===================== 知识库：阅读与导出 =====================

    private void showLocalSource(String title, String sourceValue) {
        TextView source = text(sourceValue == null ? "" : sourceValue, 13, INK_COLOR);
        source.setTypeface(Typeface.MONOSPACE);
        source.setTextIsSelectable(true);
        source.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(source, matchWrap());
        new AlertDialog.Builder(this).setTitle(title).setView(scroll)
                .setNegativeButton(getString(R.string.core_close), null)
                .setPositiveButton(getString(R.string.core_copy_source), (dialog, which) ->
                        copyLocalSource(title, sourceValue)).show();
    }

    private void copyLocalSource(String label, String source) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(label,
                    source == null ? "" : source));
            Toast.makeText(this, R.string.core_source_copied, Toast.LENGTH_SHORT).show();
        }
    }

    private void editLocalDisplaySource(String title, String source, Consumer<String> onApply,
                                        String explanation) {
        EditText editor = new EditText(this);
        editor.setText(source == null ? "" : source);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setTypeface(Typeface.MONOSPACE);
        editor.setMinLines(10);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        editor.setFilters(new InputFilter[]{new InputFilter.LengthFilter(500_000)});
        new AlertDialog.Builder(this).setTitle(title).setMessage(explanation).setView(editor)
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(getString(R.string.core_save_redisplay), (dialog, which) ->
                        onApply.accept(editor.getText().toString())).show();
    }

    private void showVaultReader(VaultStore.VaultNote note) {
        storageExecutor.execute(() -> {
            try {
                VaultStore.VaultSelection selection=vaultStore.captureSelection(note);
                runOnUiThread(() -> presentVaultReader(selection));
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this,
                        vaultFailureMessage(error), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void presentVaultReader(VaultStore.VaultSelection selection) {
        String fileName=selection.fileName;
        String markdown=new String(selection.markdown,StandardCharsets.UTF_8);
        String[] currentSource = new String[]{markdown};
        VaultStore.VaultSelection[] currentSelection=new VaultStore.VaultSelection[]{selection};
        AtomicBoolean readerClosed = new AtomicBoolean(false);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);
        CompiledTextWebView webView = new CompiledTextWebView(this);
        CompiledTextWebView[] webHolder = new CompiledTextWebView[]{webView};
        scroll.addView(webView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        Button editCurrent=pillButton(getString(R.string.core_vault_edit_source),BUTTON_QUIET);
        editCurrent.setContentDescription(getString(R.string.core_vault_edit_source));
        body.addView(editCurrent,new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,dp(42)));
        LinearLayout recovery = new LinearLayout(this);
        recovery.setOrientation(LinearLayout.VERTICAL);
        recovery.setPadding(dp(12), dp(8), dp(12), dp(8));
        recovery.setVisibility(View.GONE);
        recovery.setContentDescription(getString(R.string.core_vault_reader_accessibility));
        TextView status = text(getString(R.string.core_vault_display_failed,""), 12, Color.rgb(143, 47, 43));
        recovery.addView(status, matchWrap());
        LinearLayout actions = new LinearLayout(this);
        Button viewSource = pillButton(getString(R.string.core_vault_view_source), BUTTON_QUIET);
        Button copySource = pillButton(getString(R.string.core_vault_copy_source), BUTTON_QUIET);
        Button editSource = pillButton(getString(R.string.core_edit), BUTTON_QUIET);
        editSource.setContentDescription(getString(R.string.core_vault_edit_source));
        Button retry = pillButton(getString(R.string.core_vault_retry_display), BUTTON_TONAL);
        actions.addView(viewSource, new LinearLayout.LayoutParams(0, dp(40), 1f));
        actions.addView(copySource, new LinearLayout.LayoutParams(0, dp(40), .7f));
        actions.addView(editSource, new LinearLayout.LayoutParams(0, dp(40), .7f));
        actions.addView(retry, new LinearLayout.LayoutParams(0, dp(40), 1f));
        recovery.addView(actions, matchWrap());
        body.addView(recovery, matchWrap());
        viewSource.setOnClickListener(view -> showLocalSource(
                getString(R.string.core_vault_source_label), currentSource[0]));
        copySource.setOnClickListener(view -> copyLocalSource(
                getString(R.string.core_vault_source_label), currentSource[0]));
        View.OnClickListener editVaultAction=view -> showVaultEditor(currentSelection[0],currentSource[0],
                committed -> {
                    if(readerClosed.get())return;
                    currentSelection[0]=committed;
                    currentSource[0]=new String(committed.markdown,StandardCharsets.UTF_8);
                    recovery.setVisibility(View.GONE);
                    webHolder[0].renderDocument(currentSource[0]);
                });
        editSource.setOnClickListener(editVaultAction);
        editCurrent.setOnClickListener(editVaultAction);
        retry.setOnClickListener(view -> {
            retry.setEnabled(false);
            status.setText(R.string.core_vault_rendering);
            webHolder[0].renderDocument(currentSource[0]);
        });
        configureVaultRenderRecovery(webView, webHolder, scroll, recovery, status, retry,
                readerClosed);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(fileName)
                .setView(body)
                .setPositiveButton(getString(R.string.core_close), null)
                .create();
        dialog.setOnDismissListener(ignored -> {
            readerClosed.set(true);
            webHolder[0].destroy();
        });
        dialog.show();
        webView.renderDocument(markdown);
    }

    private void configureVaultRenderRecovery(CompiledTextWebView view,
                                               CompiledTextWebView[] holder,
                                               ScrollView scroll, LinearLayout recovery,
                                               TextView status, Button retry,
                                               AtomicBoolean readerClosed) {
        view.setRenderStateListener(state -> {
            if (holder[0] != view) return;
            retry.setEnabled(true);
            if (state.isReady()) {
                recovery.setVisibility(View.GONE);
                return;
            }
            status.setText(getString(R.string.core_vault_display_failed, state.message));
            recovery.setVisibility(View.VISIBLE);
            if (state.failure == CompiledTextWebView.FailureKind.PROCESS_GONE) {
                scroll.post(() -> {
                    if (readerClosed.get() || holder[0] != view
                            || scroll.getParent() == null) return;
                    scroll.removeView(view);
                    CompiledTextWebView replacement = new CompiledTextWebView(this);
                    holder[0] = replacement;
                    scroll.addView(replacement, new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                    configureVaultRenderRecovery(replacement, holder, scroll,
                            recovery, status, retry, readerClosed);
                });
            }
        });
    }

    private void launchExportVaultFile(VaultStore.VaultNote note) {
        storageExecutor.execute(()->{
            try {
                VaultStore.VaultSelection selected=vaultStore.captureSelection(note);
                runOnUiThread(()->{
                    pendingExportVaultSelection=selected;
                    Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);intent.setType("text/markdown");
                    intent.putExtra(Intent.EXTRA_TITLE,VaultStore.sanitizeTitle(note.title)+".md");
                    if(vaultExportLaunchForTest!=null)vaultExportLaunchForTest.accept(intent);
                    else startActivityForResult(intent,REQUEST_EXPORT_VAULT);
                });
            } catch(Exception failure) {
                runOnUiThread(()->Toast.makeText(this,vaultFailureMessage(failure),Toast.LENGTH_LONG).show());
            }
        });
    }

    private void exportVaultFileToUri(Intent data) {
        android.net.Uri uri=data.getData();
        VaultStore.VaultSelection captured=pendingExportVaultSelection;
        pendingExportVaultSelection=null;
        if(captured==null){Toast.makeText(this,R.string.core_vault_invalid_export,Toast.LENGTH_LONG).show();return;}
        storageExecutor.execute(() -> {
            try {
                if(vaultExportBytesForTest!=null)vaultExportBytesForTest.accept(captured.markdown.clone());
                else try (OutputStream output = getContentResolver().openOutputStream(uri)) {
                    if (output == null) throw new IllegalStateException("EXPORT_DESTINATION_UNAVAILABLE");
                    output.write(captured.markdown);
                }
                runOnUiThread(() -> {recordVaultRouteResultForTest("export_committed");Toast.makeText(this, R.string.core_vault_exported,
                        Toast.LENGTH_SHORT).show();});
            } catch (Exception error) {
                runOnUiThread(() -> {recordVaultRouteResultForTest("export_failed");Toast.makeText(this,
                        R.string.core_vault_export_failed, Toast.LENGTH_LONG).show();});
            }
        });
    }

    private void updateStatsText() {
        if (selectionCount > 0) {
            statsView.setText(getString(R.string.core_page_stats_visual_selection,
                    currentPageNumber, totalPageCount, canvasZoomPercent, selectionCount));
            statsView.setContentDescription(getString(R.string.core_page_stats_accessibility_selection,
                    strokeCount, pointCount, currentPageNumber, totalPageCount,
                    canvasZoomPercent, selectionCount));
        } else {
            statsView.setText(getString(R.string.core_page_stats_visual,
                    currentPageNumber, totalPageCount, canvasZoomPercent));
            statsView.setContentDescription(getString(R.string.core_page_stats_accessibility,
                    strokeCount, pointCount, currentPageNumber, totalPageCount, canvasZoomPercent));
        }
    }

    private void togglePenOnly() {
        penOnlyEnabled = !canvasView.isPenOnly();
        canvasView.setPenOnly(penOnlyEnabled);
        penOnlyButton.setSelected(penOnlyEnabled);
        penOnlyButton.setContentDescription(getString(penOnlyEnabled
                ? R.string.core_pen_only_enabled : R.string.core_pen_only_disabled));
        preferences.edit().putBoolean("penOnly", penOnlyEnabled).apply();
        Toast.makeText(this, penOnlyEnabled
                ? R.string.core_pen_only_enabled_hint : R.string.core_pen_only_disabled_hint,
                Toast.LENGTH_SHORT).show();
    }

    private void confirmClear() {
        if (canvasView.getStrokeCount() == 0) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.core_clear_title)
                .setMessage(R.string.core_clear_message)
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setPositiveButton(getString(R.string.core_ai_clear), (dialog, which) -> canvasView.clearAll())
                .show();
    }

    void setVaultRouteHooksForTest(java.util.function.Consumer<Intent> launch,java.util.function.Consumer<byte[]> exported,java.util.function.Consumer<String> result) {
        if((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0)throw new IllegalStateException("TEST_HOOKS_REQUIRE_DEBUGGABLE");
        vaultExportLaunchForTest=launch;vaultExportBytesForTest=exported;vaultRouteResultForTest=result;
    }
    void setVaultStoreForTest(VaultStore store) {
        if((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)==0||store==null)throw new IllegalStateException("TEST_HOOKS_REQUIRE_DEBUGGABLE");
        vaultStore=store;
    }
    void openVaultForTest(VaultStore.VaultNote note){showVaultReader(note);}
    boolean bookshelfCoverSlotReadyForTest(String noteId){
        FrameLayout slot=shelfCoverSlots.get(noteId);
        return slot!=null&&slot.getVisibility()==View.VISIBLE&&slot.getHeight()>0&&slot.getParent()!=null;
    }
    String bookshelfLoadDiagnosticForTest(){
        org.json.JSONObject result=new org.json.JSONObject();
        try{result.put("catalog_rendered",bookshelfCatalogRenderedForTest);result.put("stage",bookshelfStageForTest);
            result.put("notes",lastShelfEntries.size());result.put("note_count",lastShelfEntries.size());
            result.put("covers",bookshelfCoverCountForTest);result.put("cover_failures",bookshelfCoverFailureCountForTest);
            result.put("elapsed_ms",Math.max(0,android.os.SystemClock.elapsedRealtime()-bookshelfLoadStartedForTest));
            result.put("recovery_scan",recoveryScanStateForTest);result.put("note_list",new org.json.JSONObject(NoteStore.listDiagnosticForTest(this)));}
        catch(Exception unavailable){try{result.put("diagnostic_error",unavailable.getClass().getSimpleName());}catch(Exception ignored){}}
        return result.toString();
    }
    String bookshelfRenameDiagnosticForTest(){return shelfRenameState;}
    String bookshelfRenameFailureEvidenceForTest(){return shelfRenameFailure;}
    String bookshelfDeleteDiagnosticForTest(){return shelfDeleteState;}
    String bookshelfDeleteFailureEvidenceForTest(){return shelfDeleteFailure;}
    String coverMutationResultForTest(){return coverMutationResult;}
    String coverMutationFailureEvidenceForTest(){return coverMutationFailure;}
    String groupRevisionForTest(){return currentGroupRevision;}
    String groupDigestForTest(){return currentGroupDigest;}
    void installDigitizationControllerForTest(DigitizationController value){digitizationController=value;}
    DigitizationController digitizationControllerForTest(){return digitizationController;}
    void requestDigitizationForTest(){startDigitizationForCurrentNote();}
    String saveStatusForTest(){return saveStatusView==null?"":String.valueOf(saveStatusView.getText());}
    String editorOpenStateForTest(String expectedNoteId,String expectedRevision,String expectedDigest){
        org.json.JSONObject state=new org.json.JSONObject();
        try{state.put("editorVisible",editorVisible);state.put("restoreCompleted",restoreCompleted);
            state.put("currentNoteIdMatchesSynthetic",expectedNoteId!=null&&expectedNoteId.equals(currentNoteId));
            state.put("currentGroupBaseMatches",expectedRevision!=null&&expectedDigest!=null&&expectedRevision.equals(currentGroupRevision)&&expectedDigest.equals(currentGroupDigest));
            state.put("canvasPresent",canvasView!=null);state.put("canvasEnabled",canvasView!=null&&canvasView.isEnabled());}
        catch(Exception impossible){throw new AssertionError(impossible);}return state.toString();
    }
    void recordVaultRouteResultForTest(String result){java.util.function.Consumer<String> sink=vaultRouteResultForTest;if(sink!=null)sink.accept(result);}
    void showVaultMoreForTest(VaultStore.VaultNote note){showVaultMoreMenu(note);}
    void launchVaultExportForTest(VaultStore.VaultNote note){launchExportVaultFile(note);}
    void completeVaultExportForTest(Intent result){exportVaultFileToUri(result);}
    private void showVaultEditor(VaultStore.VaultSelection base,String markdown,
                                 java.util.function.Consumer<VaultStore.VaultSelection> onSaved) {
        EditText editor=new EditText(this);
        editor.setText(markdown);editor.setGravity(Gravity.TOP|Gravity.START);editor.setTypeface(Typeface.MONOSPACE);
        editor.setMinLines(10);editor.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        editor.setFilters(new InputFilter[]{new InputFilter.LengthFilter(500_000)});
        TextView status=text(getString(R.string.core_vault_save_base_status),12,SECONDARY_TEXT);
        Button retryOnCurrent=pillButton(getString(R.string.core_vault_retry_current),BUTTON_QUIET);retryOnCurrent.setVisibility(View.GONE);
        LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);
        content.addView(status,matchWrap());content.addView(editor,new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,dp(360)));content.addView(retryOnCurrent,matchWrap());
        VaultStore.VaultSelection[] selected={base};
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(R.string.core_vault_editor_title)
                .setView(content).setNegativeButton(getString(R.string.core_close),null).setPositiveButton(getString(R.string.core_save),null).create();
        retryOnCurrent.setOnClickListener(v->storageExecutor.execute(()->{
            try {
                VaultStore.VaultSelection latest=vaultStore.captureCurrentSelection(selected[0]);
                runOnUiThread(()->new AlertDialog.Builder(this).setTitle(R.string.core_vault_confirm_current_title)
                        .setMessage(R.string.core_vault_confirm_current_message)
                        .setNegativeButton(R.string.core_vault_keep_draft,null)
                        .setPositiveButton(R.string.core_vault_confirm_save_draft,(d,w)->{selected[0]=latest;saveVaultDraft(dialog,editor,status,retryOnCurrent,selected,onSaved);})
                        .show());
            } catch(Exception failure) {
                runOnUiThread(()->status.setText(getString(R.string.vault_failure_draft_retained, vaultFailureMessage(failure))));
            }
        }));
        dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->
                saveVaultDraft(dialog,editor,status,retryOnCurrent,selected,onSaved)));
        dialog.show();
    }

    private void saveVaultDraft(AlertDialog dialog,EditText editor,TextView status,Button retryOnCurrent,
                                VaultStore.VaultSelection[] selected,java.util.function.Consumer<VaultStore.VaultSelection> onSaved) {
        String draft=editor.getText().toString();
        status.setText(R.string.core_vault_saving_source);dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        storageExecutor.execute(()->{
            try {
                VaultStore.VaultSelection committed=vaultStore.replaceSelection(selected[0],draft);
                runOnUiThread(()->{if(!isFinishing()){selected[0]=committed;recordVaultRouteResultForTest("edit_committed");onSaved.accept(committed);dialog.dismiss();}});
            } catch(Exception failure) {
                runOnUiThread(()->{
                    if(isFinishing())return;
                    recordVaultRouteResultForTest("edit_failed_draft_retained");
                    status.setText(getString(R.string.vault_failure_draft_retained_retry, vaultFailureMessage(failure)));
                    retryOnCurrent.setVisibility(View.VISIBLE);
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                });
            }
        });
    }

    private String vaultFailureMessage(Exception failure) {
        String code=failure==null?"":String.valueOf(failure.getMessage());
        if(code.contains("BASE_CAS_CONFLICT")||code.contains("BASE_CONTENT_CONFLICT"))return getString(R.string.core_vault_failure_version_changed);
        if(code.contains("RETIRED"))return getString(R.string.core_vault_failure_archived);
        if(code.contains("MARKER")||code.contains("OWNER")||code.contains("GROUP_"))return getString(R.string.core_vault_failure_validation);
        return getString(R.string.core_vault_failure_generic);
    }

    private VideoActionList readVideoActionList(String noteId,String title)throws Exception {
        if(noteId==null||noteId.isEmpty())throw new java.io.IOException("VIDEO_NOTE_ID_REQUIRED");
        if(android.os.Build.VERSION.SDK_INT>=27){
            try(LegacyGroupMutationLock.Lease ignored=LegacyGroupMutationLock.acquire()){
                com.padnote.android.streaming.StreamingGroupStore.Snapshot snapshot=
                        new NoteGroupFacade(this).openGroup(noteId);
                if(snapshot!=null){
                    VideoActionBase base=new VideoActionBase(noteId,snapshot.lineage,snapshot.revision,
                            snapshot.digest,title,true);
                    return new VideoActionList(base,GroupAuthorityBridge.videoViews(snapshot));
                }
                VideoActionBase base=new VideoActionBase(noteId,null,null,null,title,false);
                return new VideoActionList(base,videoAttachmentStore.listLegacyForNote(noteId));
            }
        }
        VideoActionBase base=new VideoActionBase(noteId,null,null,null,title,false);
        return new VideoActionList(base,videoAttachmentStore.listLegacyForNote(noteId));
    }

    private VideoActionBase captureVideoActionBase(String noteId,String title)throws Exception {
        if(noteId==null||noteId.isEmpty())throw new java.io.IOException("VIDEO_NOTE_ID_REQUIRED");
        if(android.os.Build.VERSION.SDK_INT>=27){
            try(LegacyGroupMutationLock.Lease ignored=LegacyGroupMutationLock.acquire()){
                com.padnote.android.streaming.StreamingGroupStore.Snapshot snapshot=
                        new NoteGroupFacade(this).openGroup(noteId);
                if(snapshot!=null)return new VideoActionBase(noteId,snapshot.lineage,snapshot.revision,
                        snapshot.digest,title,true);
                if(findNoteEntry(noteId)==null)throw new java.io.IOException("VIDEO_NOTE_NOT_FOUND");
                return new VideoActionBase(noteId,null,null,null,title,false);
            }
        }
        if(findNoteEntry(noteId)==null)throw new java.io.IOException("VIDEO_NOTE_NOT_FOUND");
        return new VideoActionBase(noteId,null,null,null,title,false);
    }

    private void removeVideoSelection(VideoActionSelection selection){
        storageExecutor.execute(()->{
            try{
                if(selection.base.grouped){
                    verifyVideoBaseLineage(selection.base);
                    new NoteGroupFacade(this).removeVideoRevision(selection.base.noteId,
                            selection.base.revision,selection.base.digest,selection.attachment.id);
                    runOnUiThread(()->{
                        Toast.makeText(this,R.string.core_video_removed_current_version,Toast.LENGTH_LONG).show();
                        NoteStore.Entry latest=findNoteEntry(selection.base.noteId);
                        showVideoAttachments(selection.base.noteId,latest==null?selection.base.title:latest.title,latest);
                    });
                }else{
                    videoAttachmentStore.remove(selection.attachment.id);
                    runOnUiThread(()->{
                        Toast.makeText(this,R.string.core_video_removed,Toast.LENGTH_LONG).show();
                        NoteStore.Entry latest=findNoteEntry(selection.base.noteId);
                        showVideoAttachments(selection.base.noteId,latest==null?selection.base.title:latest.title,latest);
                    });
                }
            }catch(Exception error){
                String message=selection.base.grouped?groupVideoFailureMessage(error,getString(R.string.core_video_remove_action)):
                        getString(R.string.core_video_remove_status_uncertain);
                runOnUiThread(()->Toast.makeText(this,message,Toast.LENGTH_LONG).show());
            }
        });
    }

    private String groupVideoFailureMessage(Exception error,String action){
        String code=error==null?"":error.getMessage();
        if("BASE_CAS_CONFLICT".equals(code))return getString(R.string.core_video_note_version_changed_action, action);
        if("GROUP_NOTE_RETIRED".equals(code))return getString(R.string.core_video_note_deleted_action, action);
        return getString(R.string.core_video_verify_version_failure);
    }

    private void verifyVideoBaseLineage(VideoActionBase base)throws Exception {
        if(base==null||!base.grouped||base.lineage==null)throw new java.io.IOException("GROUP_VIDEO_BASE_INVALID");
        com.padnote.android.streaming.StreamingGroupStore.Snapshot current=
                new NoteGroupFacade(this).openGroup(base.noteId);
        if(current==null||!base.lineage.equals(current.lineage))
            throw new java.io.IOException("BASE_CAS_CONFLICT");
    }

    private boolean videoAlreadyPublished(String noteId,String expectedLineage,
            VideoAttachmentStore.Attachment expected)throws Exception {
        if(noteId==null||expected==null||!noteId.equals(expected.noteId))
            throw new java.io.IOException("VIDEO_RECONCILE_TARGET_INVALID");
        if(android.os.Build.VERSION.SDK_INT>=27){
            com.padnote.android.streaming.StreamingGroupStore.Snapshot group=new NoteGroupFacade(this).openGroup(noteId);
            if(group!=null){
                if(expectedLineage==null||!expectedLineage.equals(group.lineage))throw new java.io.IOException("VIDEO_LINEAGE_CHANGED");
                return snapshotHasExactVideo(group,expected);
            }
            if(expectedLineage!=null)throw new java.io.IOException("VIDEO_LINEAGE_CHANGED");
            try(LegacyGroupMutationLock.Lease ignored=LegacyGroupMutationLock.acquire()){
                for(VideoAttachmentStore.Attachment item:videoAttachmentStore.listLegacyForNote(noteId))
                    if(item.id.equals(expected.id)){
                        if(!PendingVideoArtifactStore.sameAttachment(item,expected))
                            throw new java.io.IOException("VIDEO_IDENTITY_CONFLICT");
                        File file=videoAttachmentStore.openVerified(item);
                        com.padnote.android.streaming.LegacyFileCapture.inspect(this,file,expected.sizeBytes);
                        return true;
                    }
            }
            return false;
        }
        for(VideoAttachmentStore.Attachment item:videoAttachmentStore.listForNote(noteId))
            if(item.id.equals(expected.id)){
                if(!PendingVideoArtifactStore.sameAttachment(item,expected))throw new java.io.IOException("VIDEO_IDENTITY_CONFLICT");
                videoAttachmentStore.openVerified(item);return true;
            }
        return false;
    }

    private boolean snapshotHasExactVideo(com.padnote.android.streaming.StreamingGroupStore.Snapshot snapshot,
            VideoAttachmentStore.Attachment expected)throws Exception {
        if(snapshot==null||expected==null||!snapshot.localId.equals(expected.noteId))return false;
        for(VideoAttachmentStore.Attachment item:GroupAuthorityBridge.videoViews(snapshot))
            if(item.id.equals(expected.id)){
                if(!PendingVideoArtifactStore.sameAttachment(item,expected))
                    throw new java.io.IOException("VIDEO_IDENTITY_CONFLICT");
                // This projects from the immutable winning revision and verifies the member bytes.
                GroupAuthorityBridge.videoProjection(this,snapshot,expected);
                return true;
            }
        return false;
    }

    private File openVideoSelection(VideoActionSelection selection)throws Exception {
        if(!selection.base.grouped)return videoAttachmentStore.openVerified(selection.attachment);
        com.padnote.android.streaming.StreamingGroupStore.Snapshot captured=
                new NoteGroupFacade(this).openGroupRevision(selection.base.noteId,
                        selection.base.revision,selection.base.digest);
        if(!selection.base.lineage.equals(captured.lineage))throw new java.io.IOException("GROUP_VIDEO_LINEAGE_CHANGED");
        return GroupAuthorityBridge.videoProjection(this,captured,selection.attachment);
    }

    private VideoAttachmentStore.Attachment createTaskVideoAttachment(AgentTaskStore.Task task,
            AgentTaskStore.Artifact artifact,AgentConnectionStore.Config connection,String bundleSha)throws Exception {
        String id=UUID.randomUUID().toString();
        return new VideoAttachmentStore.Attachment(id,task.noteId,task.noteRevision,bundleSha,
                task.submissionSha256,task.connectionRevision,task.kind.name(),task.transport.name(),
                connection.certSha256,task.clientTaskId,task.remoteTaskId,task.connectionId,
                task.bridgeId,task.instanceId,artifact.id,artifact.name,artifact.mediaType,
                artifact.sizeBytes,artifact.sha256,"video-"+id+".mp4",System.currentTimeMillis(),
                "computer_task","linked_note",task.noteId,1,"source_and_task_payload","verified_local_copy");
    }

    private void launchSavePendingVideo(PendingVideoArtifactStore.Entry entry){
        pendingVideoArtifactExport=entry;
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/mp4");intent.putExtra(Intent.EXTRA_TITLE,safeFileName(entry.attachment.name));
        startActivityForResult(intent,REQUEST_EXPORT_PENDING_VIDEO);
    }

    private void exportPendingVideoToUri(android.net.Uri uri){
        PendingVideoArtifactStore.Entry selected=pendingVideoArtifactExport;pendingVideoArtifactExport=null;
        storageExecutor.execute(()->{
            boolean saved=false;
            try{
                if(selected==null)throw new java.io.IOException("PENDING_VIDEO_SELECTION_MISSING");
                PendingVideoArtifactStore.Entry verified=null;
                for(PendingVideoArtifactStore.Entry candidate:
                        new PendingVideoArtifactStore(this).listForNote(selected.attachment.noteId))
                    if(candidate.operationId.equals(selected.operationId))verified=candidate;
                if(verified==null)throw new java.io.IOException("PENDING_VIDEO_ENTRY_MISSING");
                MessageDigest digest=MessageDigest.getInstance("SHA-256");long total=0;
                try(InputStream in=new FileInputStream(verified.videoFile);OutputStream out=getContentResolver().openOutputStream(uri)){
                    if(out==null)throw new java.io.IOException("PENDING_VIDEO_EXPORT_TARGET_MISSING");
                    byte[] buffer=new byte[32*1024];int n;
                    while((n=in.read(buffer))!=-1){if(n==0)continue;total=Math.addExact(total,n);
                        if(total>verified.attachment.sizeBytes)throw new java.io.IOException("PENDING_VIDEO_EXPORT_SIZE_CHANGED");
                        digest.update(buffer,0,n);out.write(buffer,0,n);}
                    out.flush();
                }
                if(total!=verified.attachment.sizeBytes||!verified.attachment.sha256.equalsIgnoreCase(sha256Hex(digest.digest())))
                    throw new java.io.IOException("PENDING_VIDEO_EXPORT_HASH_CHANGED");
                saved=true;String name=verified.attachment.name;
                runOnUiThread(()->Toast.makeText(this,getString(R.string.core_pending_save_success,name),Toast.LENGTH_LONG).show());
            }catch(Exception failure){runOnUiThread(()->Toast.makeText(this,
                    getString(R.string.core_pending_save_error),Toast.LENGTH_LONG).show());}
            finally{if(!saved)try{getContentResolver().delete(uri,null,null);}catch(Exception ignored){}}
        });
    }

    private void showPendingVideoArtifacts(String noteId){
        storageExecutor.execute(()->{
            try{
                PendingVideoArtifactStore store=new PendingVideoArtifactStore(this);
                List<PendingVideoArtifactStore.Entry> entries=noteId==null?store.listAll():store.listForNote(noteId);
                runOnUiThread(()->{
                    if(entries.isEmpty()){new AlertDialog.Builder(this).setTitle(R.string.core_pending_title)
                            .setMessage(R.string.core_pending_empty_message) .setPositiveButton(getString(R.string.core_close),null).show();return;}
                    String[] labels=new String[entries.size()];for(int i=0;i<labels.length;i++){
                        PendingVideoArtifactStore.Entry entry=entries.get(i);
                        if(entry.attachment==null)labels[i]=getString(R.string.core_pending_invalid_row);
                        else labels[i]=entry.attachment.name+" · "+formatBytes(entry.attachment.sizeBytes)
                                +(entry.available?(entry.durable?" · "+getString(R.string.core_pending_label_verified):" · "+getString(R.string.core_pending_label_durable))
                                        :" · "+getString(R.string.core_pending_label_restore));
                    }
                    ChoiceRows.builder(this).setTitle(R.string.core_pending_title)
                            .setAdapter(ChoiceRows.adapter(this, labels),(dialog,which)->showPendingVideoActions(entries.get(which)))
                            .setNegativeButton(getString(R.string.core_close),null).show();
                });
            }catch(Exception error){runOnUiThread(()->Toast.makeText(this,
                    getString(R.string.core_pending_verify_error),Toast.LENGTH_LONG).show());}
        });
    }

    private View pendingVideoActionHeader(String title,String message){
        LinearLayout header=new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(24),dp(20),dp(24),dp(8));
        TextView titleView=new TextView(this);
        titleView.setText(title==null?"":title);
        titleView.setTextAppearance(android.R.style.TextAppearance_Material_Title);
        TextView messageView=new TextView(this);
        messageView.setText(message==null?"":message);
        messageView.setTextAppearance(android.R.style.TextAppearance_Material_Body1);
        messageView.setPadding(0,dp(8),0,dp(4));
        header.addView(titleView,new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
        header.addView(messageView,new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
        return header;
    }

    private AlertDialog.Builder pendingVideoActionList(String title,String message,String[] actions,
            android.content.DialogInterface.OnClickListener listener){
        return ChoiceRows.builder(this).setCustomTitle(pendingVideoActionHeader(title,message))
                .setAdapter(ChoiceRows.adapter(this, actions),listener);
    }

    private void showPendingVideoActions(PendingVideoArtifactStore.Entry entry){
        if(entry==null||entry.attachment==null){
            new AlertDialog.Builder(this).setTitle(R.string.core_pending_invalid_title)
                    .setMessage(R.string.core_pending_invalid_message)
                    .setPositiveButton(getString(R.string.core_close),null).show();return;
        }
        if(PendingVideoArtifactStore.isDeleteIncomplete(entry)){
            new AlertDialog.Builder(this).setTitle(R.string.core_pending_cleanup_title)
                    .setMessage(R.string.core_pending_cleanup_message)
                    .setPositiveButton(R.string.core_pending_cleanup_action,(d,w)->removePendingVideo(entry))
                    .setNegativeButton(getString(R.string.core_close),null).show();return;
        }
        if(!entry.available){
            pendingVideoActionList(getString(R.string.core_pending_unverified_title),
                    getString(R.string.core_pending_unverified_message),
                    new String[]{getString(R.string.core_pending_unverified_action)},(d,w)->confirmPendingVideoRemoval(entry))
                    .setNegativeButton(getString(R.string.core_close),null).show();return;
        }
        if(!entry.durable){
            pendingVideoActionList(entry.attachment.name,
                    getString(R.string.core_pending_durable_message),
                    new String[]{getString(R.string.core_pending_save_action)},(d,w)->launchSavePendingVideo(entry))
                    .setNegativeButton(getString(R.string.core_close),null).show();return;
        }
        if(entry.hasUnknownChild){
            pendingVideoActionList(getString(R.string.core_pending_unknown_title),
                    getString(R.string.core_pending_unknown_message),
                    new String[]{getString(R.string.core_pending_save_action)},(d,w)->launchSavePendingVideo(entry))
                    .setNegativeButton(getString(R.string.core_close),null).show();return;
        }
        pendingVideoActionList(entry.attachment.name,
                getString(R.string.core_pending_verified_message),
                new String[]{getString(R.string.core_pending_relink_action),getString(R.string.core_pending_save_action),getString(R.string.core_pending_remove_action)},(dialog,which)->{
                    if(which==0)choosePendingVideoTarget(entry);
                    else if(which==1)launchSavePendingVideo(entry);
                    else confirmPendingVideoRemoval(entry);
                }).show();
    }

    private void choosePendingVideoTarget(PendingVideoArtifactStore.Entry entry){
        storageExecutor.execute(()->{
            try{
                NoteStore.Entry source=findNoteEntry(entry.attachment.noteId);
                if(source==null)throw new java.io.IOException("VIDEO_SOURCE_NOTE_UNAVAILABLE");
                runOnUiThread(()->pendingVideoActionList(getString(R.string.core_pending_choose_source_title),
                        getString(R.string.core_pending_choose_source_message,source.title),
                        new String[]{source.title},(dialog,which)->preparePendingVideoRetry(entry,source))
                        .setNegativeButton(getString(R.string.core_cancel),null).show());
            }catch(Exception error){runOnUiThread(()->Toast.makeText(this,
                    getString(R.string.core_pending_source_unavailable),Toast.LENGTH_LONG).show());}
        });
    }

    private void preparePendingVideoRetry(PendingVideoArtifactStore.Entry entry,NoteStore.Entry selected){
        storageExecutor.execute(()->{
            try{
                NoteStore.Entry current=findNoteEntry(selected.id);
                if(current==null||!current.id.equals(entry.attachment.noteId))throw new java.io.IOException("VIDEO_TARGET_CHANGED");
                VideoActionBase base=captureVideoActionBase(current.id,current.title);
                runOnUiThread(()->new AlertDialog.Builder(this).setTitle(R.string.core_pending_relink_title)
                        .setMessage(getString(R.string.core_pending_relink_message,entry.attachment.name,base.title))
                        .setNegativeButton(getString(R.string.core_cancel),null)
                        .setPositiveButton(R.string.core_pending_relink_confirm,(dialog,which)->retryPendingVideo(entry,base)).show());
            }catch(Exception error){runOnUiThread(()->Toast.makeText(this,
                    getString(R.string.core_pending_verify_error),Toast.LENGTH_LONG).show());}
        });
    }

    private void confirmPendingVideoRemoval(PendingVideoArtifactStore.Entry entry){
        new AlertDialog.Builder(this).setTitle(R.string.core_pending_remove_title)
                .setMessage(R.string.core_pending_remove_message)
                .setNegativeButton(getString(R.string.core_cancel),null).setPositiveButton(getString(R.string.core_delete),(d,w)->removePendingVideo(entry)).show();
    }

    private void removePendingVideo(PendingVideoArtifactStore.Entry entry){
        storageExecutor.execute(()->{
            try{new PendingVideoArtifactStore(this).remove(entry);
                runOnUiThread(()->showPendingVideoArtifacts(null));}
            catch(Exception error){runOnUiThread(()->Toast.makeText(this,
                    getString(R.string.core_pending_remove_failure),Toast.LENGTH_LONG).show());}
        });
    }

    private void retryPendingVideo(PendingVideoArtifactStore.Entry entry,VideoActionBase base){
        storageExecutor.execute(()->{
            PendingVideoArtifactStore store=new PendingVideoArtifactStore(this);
            boolean committed=false,exactAlreadyPublished=false;
            try{
                if(entry==null||!entry.available||!entry.durable||entry.attachment==null||!base.noteId.equals(entry.attachment.noteId))
                    throw new java.io.IOException("PENDING_VIDEO_RETRY_TARGET_INVALID");
                PendingVideoArtifactStore.Entry current=store.refresh(entry);
                if(!current.available)throw new java.io.IOException("PENDING_VIDEO_CONTENT_UNAVAILABLE");
                if(videoAlreadyPublished(base.noteId,base.grouped?base.lineage:null,entry.attachment)){
                    exactAlreadyPublished=true;
                    store.remove(current);committed=true;
                    runOnUiThread(()->Toast.makeText(this,R.string.core_pending_link_confirmed_repeat,Toast.LENGTH_LONG).show());
                    return;
                }
                if(base.grouped){
                    verifyVideoBaseLineage(base);
                    com.padnote.android.streaming.LegacyFileCapture.Result verified=
                            com.padnote.android.streaming.LegacyFileCapture.inspect(this,current.videoFile,
                                    com.padnote.android.streaming.StreamingGroupStore.VIDEO_MAX);
                    com.padnote.android.streaming.StreamingGroupStore.Snapshot published=
                            new NoteGroupFacade(this).attachVideoRevision(base.noteId,base.revision,base.digest,
                                    current.attachment,verified);
                    if(!base.lineage.equals(published.lineage)||!snapshotHasExactVideo(published,current.attachment))
                        throw new java.io.IOException("PENDING_VIDEO_PUBLISH_UNCONFIRMED");
                }else{
                    VideoAttachmentStore.Attachment saved=videoAttachmentStore.attach(current.attachment,current.videoFile);
                    if(!PendingVideoArtifactStore.sameAttachment(saved,current.attachment))throw new java.io.IOException("PENDING_VIDEO_PUBLISH_UNCONFIRMED");
                }
                committed=true;
                try{store.remove(current);
                    runOnUiThread(()->Toast.makeText(this,R.string.core_pending_link_success,Toast.LENGTH_LONG).show());
                }catch(Exception cleanup){runOnUiThread(()->Toast.makeText(this,
                        getString(R.string.core_pending_link_cleanup_failed),Toast.LENGTH_LONG).show());}
            }catch(Exception error){
                if(!committed&&entry!=null&&entry.attachment!=null){
                    try{if(videoAlreadyPublished(entry.attachment.noteId,
                            base.grouped?base.lineage:null,entry.attachment)){
                        exactAlreadyPublished=true;
                        store.remove(entry);committed=true;
                        runOnUiThread(()->Toast.makeText(this,R.string.core_pending_link_confirmed_repeat,Toast.LENGTH_LONG).show());
                        return;
                    }}catch(Exception uncertain){/* Preserve the durable entry when exact publication cannot be proved. */}
                }
                String message=committed||exactAlreadyPublished?getString(R.string.core_pending_link_cleanup_failed):
                        getString(R.string.core_pending_link_status_uncertain);
                runOnUiThread(()->Toast.makeText(this,message,Toast.LENGTH_LONG).show());
            }
        });
    }

    private void leaveEditorToBookshelf() {
        if (!editorVisible) {
            return;
        }
        cancelManualDraftRecoveryForContextChange();
        if (!commitInlineTextEditorExcept(null)) return;
        cancelAiSelectionRender();
        handler.removeCallbacks(delayedSave);
        if (!restoreCompleted) {
            showBookshelf();
            return;
        }
        if (documentRevision == lastSavedRevision && !saveInFlight &&
                (canvasView == null || canvasView.getViewportRevision() <= savedViewportRevision) &&
                !viewportSaveInFlight) {
            showBookshelf();
            return;
        }
        pendingLeaveAfterSave = true;
        leaveAfterViewportFailure = false;
        if (documentRevision != lastSavedRevision && !saveInFlight) saveDocument(false);
        saveViewportState(true);
    }

    private void launchImportNote() {
        Toast.makeText(this, R.string.core_import_supported, Toast.LENGTH_LONG).show();
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/json", "application/octet-stream", "text/plain", "application/pdf", "application/zip"
        });
        startActivityForResult(intent, REQUEST_IMPORT_NOTE);
    }

    private void showLibraryActions() {
        String[] actions={getString(R.string.core_library_backup),getString(R.string.core_library_restore),getString(R.string.core_library_materials),getString(R.string.core_library_resume)};
        ChoiceRows.builder(this).setTitle(getString(R.string.core_library_title))
                .setAdapter(ChoiceRows.adapter(this, actions),(dialog,which)->{
                    if(which==0)launchLibraryBackup();
                    else if(which==1)launchLibraryRestore();
                    else if(which==2)showRestoredMaterials();
                    else showPendingRestoreActions();
                }).setNegativeButton(getString(R.string.core_close),null).show();
    }

    private void launchLibraryBackup() {
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip").putExtra(Intent.EXTRA_TITLE,getString(R.string.lib_backup_filename));
        startActivityForResult(intent,REQUEST_LIBRARY_BACKUP);
    }

    private void launchLibraryRestore() {
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip").putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"application/zip","application/octet-stream"});
        startActivityForResult(intent,REQUEST_LIBRARY_RESTORE);
    }

    private void beginLibraryBackup(android.net.Uri uri) {
        ProgressDialog progress=new ProgressDialog(this);progress.setTitle(getString(R.string.lib_backup_progress_title));progress.setMessage(getString(R.string.lib_backup_progress_body));progress.setIndeterminate(true);progress.setCancelable(false);progress.show();
        storageExecutor.execute(()->{
            File archive=null;
            try{
                List<NoteStore.Entry> notes=NoteStore.list(this);Set<String> ids=new HashSet<>();for(NoteStore.Entry note:notes)ids.add(note.id);
                File cache=new File(getCacheDir(),"library-backup-export");if(!cache.exists()&&!cache.mkdirs())throw new java.io.IOException("BACKUP_STAGE_DIRECTORY");
                archive=new File(cache,"snapshot-"+UUID.randomUUID()+".zip");
                try(LibraryBackupSnapshot snapshot=LibraryBackupSnapshot.create(this,ids,null,null)){snapshot.write(archive,null,null);}
                if(archive.length()>LibraryBackupManifest.MAX_ARCHIVE_BYTES)throw new java.io.IOException("BACKUP_ARCHIVE_LIMIT");
                try(InputStream in=new FileInputStream(archive);OutputStream out=getContentResolver().openOutputStream(uri,"w")){
                    if(out==null)throw new java.io.IOException("BACKUP_DESTINATION_UNAVAILABLE");byte[] buffer=new byte[64*1024];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);out.flush();
                }
                runOnUiThread(()->{progress.dismiss();Toast.makeText(this,getString(R.string.lib_backup_saved),Toast.LENGTH_LONG).show();});
            }catch(Exception error){runOnUiThread(()->{progress.dismiss();showLibraryMessage(getString(R.string.lib_backup_failed),safeError(error));});}
            finally{if(archive!=null&&archive.exists())archive.delete();}
        });
    }

    private void stageLibraryRestore(android.net.Uri uri) {
        RestorePreviewRetainedState state=new RestorePreviewRetainedState();state.bind(this);state.loading=true;restorePreviewState=state;
        showRetainedRestoreProgress(state);
        storageExecutor.execute(()->{
            LibraryBackupArchive.StagedArchive staged=null;File input=null;
            try{
                File stageParent=new File(getFilesDir(),"library-backup");if(!stageParent.exists()&&!stageParent.mkdirs())throw new java.io.IOException("RESTORE_STAGE_DIRECTORY");
                input=new File(getCacheDir(),"library-import-"+UUID.randomUUID()+".zip");
                try(InputStream in=getContentResolver().openInputStream(uri);FileOutputStream out=new FileOutputStream(input)){
                    if(in==null)throw new java.io.IOException("RESTORE_SOURCE_UNAVAILABLE");byte[] buffer=new byte[64*1024];long total=0;int n;
                    while((n=in.read(buffer))!=-1){total+=n;if(total>LibraryBackupManifest.MAX_ARCHIVE_BYTES)throw new java.io.IOException("ARCHIVE_TOO_LARGE");out.write(buffer,0,n);}out.flush();out.getFD().sync();
                }
                staged=restoreStageValidator.stage(input,stageParent);
                synchronized(state){state.loading=false;if(state.cancelled){closeRestoreStage(staged);staged=null;}else{state.staged=staged;staged=null;}}
                postRetainedRestoreResult(state);
            }catch(Exception error){if(staged!=null)try{staged.close();}catch(Exception ignored){}final String message=safeError(error);synchronized(state){state.loading=false;state.error=message;}postRetainedRestoreResult(state);}
            finally{if(input!=null&&input.exists())input.delete();}
        });
    }

    private void postRetainedRestoreResult(RestorePreviewRetainedState state){
        MainActivity target; synchronized(state){target=state.activity();}
        if(target!=null)target.runOnUiThread(()->{if(target.isFinishing()||target.isDestroyed())return;target.deliverRetainedRestoreResult();});
    }
    private void deliverRetainedRestoreResult(){
        RestorePreviewRetainedState state=restorePreviewState;if(state==null)return;
        LibraryBackupArchive.StagedArchive ready;String error;
        synchronized(state){if(state.loading)return;if(state.progress!=null&&state.progress.isShowing())state.progress.dismiss();state.progress=null;ready=state.staged;error=state.error;state.staged=null;state.error=null;}
        if(ready!=null){pendingLibraryRestoreStage=ready;showRestorePreview(ready);}
        else if(error!=null){restorePreviewState=null;showLibraryMessage(getString(R.string.lib_restore_unreadable),error);}
    }
    private void showRetainedRestoreProgress(RestorePreviewRetainedState state){
        synchronized(state){
            if(!state.loading||state.activity()!=this)return;
            if(state.progress!=null&&state.progress.isShowing())return;
            ProgressDialog progress=new ProgressDialog(this);progress.setTitle(getString(R.string.lib_restore_checking));progress.setMessage(getString(R.string.lib_restore_checking_body));progress.setIndeterminate(true);progress.setCancelable(false);progress.show();state.progress=progress;
        }
    }
    private void cancelRetainedRestorePreview(){
        RestorePreviewRetainedState state=restorePreviewState;restorePreviewState=null;if(state==null)return;
        LibraryBackupArchive.StagedArchive owned;ProgressDialog progress;
        synchronized(state){state.cancelled=true;state.bind(null);owned=state.staged;state.staged=null;progress=state.progress;state.progress=null;}
        dismissRestoreProgress(progress);
        if(owned!=null)closeRestoreStage(owned);
    }
    private void dismissRestoreProgress(ProgressDialog progress){
        if(progress==null)return;
        Runnable dismiss=()->{if(progress.isShowing())progress.dismiss();};
        if(Looper.myLooper()==Looper.getMainLooper())dismiss.run();else handler.post(dismiss);
    }

    private void showRestorePreview(LibraryBackupArchive.StagedArchive staged) {
        restorePreviewState=null;
        pendingLibraryRestoreStage=staged;
        LibraryBackupManifest m=staged.manifest();long pdfs=0,covers=0;for(LibraryBackupManifest.Note note:m.notes){if(note.pdfResourceId!=null)pdfs++;if(note.coverResourceId!=null)covers++;}
        String summary=getString(R.string.lib_restore_preview_summary,m.notes.size(),pdfs,covers,
                m.vaultEntries.size(),m.videoAttachments.size(),m.coverPresets.size(),m.resources.size(),
                formatLibraryBytes(m.resources.stream().mapToLong(r->r.byteLength).sum()));
        new AlertDialog.Builder(this).setTitle(getString(R.string.lib_restore_preview_title)).setMessage(summary)
                .setPositiveButton(getString(R.string.lib_restore_as_copy),(d,w)->{pendingLibraryRestoreStage=null;startLibraryRestore(staged);})
                .setNegativeButton(getString(R.string.core_cancel),(d,w)->{pendingLibraryRestoreStage=null;closeRestoreStage(staged);})
                .setOnCancelListener(d->{pendingLibraryRestoreStage=null;closeRestoreStage(staged);}).show();
    }

    private void startLibraryRestore(LibraryBackupArchive.StagedArchive staged) {
        int materialTotal=staged.manifest().vaultEntries.size()+staged.manifest().videoAttachments.size()+staged.manifest().coverPresets.size();
        ProgressDialog progress=new ProgressDialog(this);progress.setTitle(getString(R.string.lib_restore_progress_title));progress.setMessage(getString(R.string.lib_restore_progress_body));progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);progress.setIndeterminate(false);progress.setMax(100);progress.setCancelable(false);
        AtomicBoolean cancelled=new AtomicBoolean(false);progress.setButton(AlertDialog.BUTTON_NEGATIVE,getString(R.string.lib_restore_pause),(d,w)->cancelled.set(true));progress.show();
        storageExecutor.execute(()->{
            LibraryRestoreTransaction transaction=null;
            try{
                transaction=new LibraryRestoreTransaction(this,staged);
                if(!persistPendingRestoreDirectoryForActivity(transaction.transactionDirectory()))throw new java.io.IOException("RESTORE_RECOVERY_POINTER_UNAVAILABLE");
                LibraryRestoreTransaction running=transaction;
                Map<String,String> restored=running.restoreNotes(cancelled::get,(complete,total)->runOnUiThread(()->progress.setProgress(total==0?0:complete*100/total)));
                if(cancelled.get()){
                    runOnUiThread(()->{progress.dismiss();showPendingRestoreActions();});return;
                }
                clearPendingRestoreDirectory(transaction.transactionDirectory());
                int copiedNotes=restored.size();runOnUiThread(()->{progress.dismiss();refreshBookshelf();Toast.makeText(this,getString(R.string.lib_restore_complete,copiedNotes,materialTotal),Toast.LENGTH_LONG).show();});
            }catch(Exception error){
                String path=transaction==null?null:transaction.transactionDirectory().getAbsolutePath();
                if(path!=null)persistPendingRestoreDirectoryForActivity(new File(path));
                final String message=safeError(error);runOnUiThread(()->{progress.dismiss();showPendingRestoreActions(message);});
            }finally{closeRestoreStage(staged);}
        });
    }

    private void showPendingRestoreActions(){showPendingRestoreActions(null);}
    private void showPendingRestoreActions(String detail){
        String path=getSharedPreferences("padnote-library-restore",MODE_PRIVATE).getString("transaction_directory",null);
        if(path==null){showLibraryMessage(getString(R.string.lib_no_pending_restore),detail==null?getString(R.string.lib_no_pending_restore_body):detail);return;}
        File directory=new File(path);
        String recoveryState=restoreRecoveryUiState(directory);
        String recoveryFailure=describeRestoreRecoveryFailure(detail);
        if("commit".equals(recoveryState)){
            String message=recoveryFailure==null?getString(R.string.lib_pending_commit_body)
                    :recoveryFailure+"\n\n"+getString(R.string.lib_pending_commit_body);
            new AlertDialog.Builder(this).setTitle(getString(R.string.lib_pending_commit_title)).setMessage(message)
                    .setPositiveButton(getString(R.string.lib_pending_commit_action),(d,w)->resumeLibraryRestore(directory,false))
                     .setNegativeButton(getString(R.string.lib_later),null).show();
            return;
        }
        if("rollback".equals(recoveryState)){
            String message=recoveryFailure==null?getString(R.string.lib_pending_rollback_body)
                    :recoveryFailure+"\n\n"+getString(R.string.lib_pending_rollback_body);
            new AlertDialog.Builder(this).setTitle(getString(R.string.lib_pending_rollback_title)).setMessage(message)
                    .setPositiveButton(getString(R.string.lib_pending_rollback_action),(d,w)->resumeLibraryRestore(directory,true))
                     .setNegativeButton(getString(R.string.lib_later),null).show();
            return;
        }
        if("blocked".equals(recoveryState)){
            String message=recoveryFailure==null?getString(R.string.lib_pending_blocked_body)
                    :recoveryFailure+"\n\n"+getString(R.string.lib_pending_blocked_body);
            new AlertDialog.Builder(this).setTitle(getString(R.string.lib_pending_blocked_title)).setMessage(message)
                    .setPositiveButton(getString(R.string.lib_pending_verify_action),(d,w)->resumeLibraryRestore(directory,false))
                     .setNegativeButton(getString(R.string.lib_later),null).show();
            return;
        }
        String message=recoveryFailure==null?getString(R.string.lib_pending_general_body)
                :recoveryFailure+"\n\n"+getString(R.string.lib_pending_general_body);
        new AlertDialog.Builder(this).setTitle(getString(R.string.lib_pending_general_title)).setMessage(message)
                .setPositiveButton(getString(R.string.lib_pending_continue_action),(d,w)->resumeLibraryRestore(new File(path),false))
                 .setNeutralButton(getString(R.string.lib_pending_rollback_option),(d,w)->new AlertDialog.Builder(this).setTitle(getString(R.string.lib_rollback_confirm_title))
                        .setMessage(getString(R.string.lib_rollback_confirm_body))
                         .setPositiveButton(getString(R.string.lib_rollback_confirm_action),(x,y)->resumeLibraryRestore(new File(path),true)).setNegativeButton(getString(R.string.core_cancel),null).show())
                 .setNegativeButton(getString(R.string.lib_later),null).show();
    }

    private String describeRestoreRecoveryFailure(String code){
        if(code==null||code.trim().isEmpty())return null;
        if(code.contains("RESTORE_V2_COMMIT_RECOVERY_REQUIRED"))return getString(R.string.lib_recovery_commit_notice);
        if(code.contains("RESTORE_V2_ROLLBACK_RECOVERY_REQUIRED"))return getString(R.string.lib_recovery_rollback_notice);
        if(code.contains("RESTORE_V2_MEMBER_VERIFY_FAILED")||code.contains("RESTORE_V2_COMMIT_NOT_DURABLE"))
            return getString(R.string.lib_recovery_member_error,code);
        return getString(R.string.lib_recovery_generic_error,code);
    }

    /** Reads only the durable transaction phase to avoid offering rollback after commit reservation. */
    private String restoreRecoveryUiState(File directory){
        try{
            File parent=new File(getFilesDir(),"library-backup/transactions");
            File canonicalParent=LibraryBackupArchive.AndroidSafeFiles.canonicalPrivateAndroidDirectory(parent);
            File canonicalDirectory=LibraryBackupArchive.AndroidSafeFiles.canonicalPrivateAndroidDirectory(directory);
            if(!canonicalDirectory.equals(new File(canonicalParent,directory.getName())))return "blocked";
            File journal=new File(canonicalDirectory,"journal.json");
            LibraryBackupArchive.SafeFiles files=new LibraryBackupArchive.AndroidSafeFiles();
            LibraryBackupArchive.FileIdentity before=files.inspect(journal,false);
            if(before.size>2L*1024*1024)return "blocked";
            byte[] bytes=new byte[(int)before.size];
            try(LibraryBackupArchive.Seekable input=files.openRead(journal)){
                if(!before.equals(input.openedIdentity())||input.size()!=before.size)return "blocked";
                input.readFully(0,bytes,0,bytes.length);
                if(!before.equals(input.currentPathIdentity()))return "blocked";
            }
            JSONObject value=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
            int schema=value.optInt("schema_version",-1);
            if(schema==1)return "normal";
            if(schema!=2)return "blocked";
            JSONArray groups=value.getJSONArray("groups");
            if(groups.length()==0)return "blocked";
            String transactionId=value.getString("transaction_id");
            if(!transactionId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))return "blocked";
            boolean rollback=false;
            List<String> groupIds=new ArrayList<>();
            for(int i=0;i<groups.length();i++){
                JSONObject group=groups.getJSONObject(i);
                String groupId=group.optString("group_id","");
                if(!groupId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))return "blocked";
                groupIds.add(groupId);
                String state=group.optString("state","");
                if("commit_reserved".equals(state))return "commit";
                if("rollback_in_progress".equals(state)||"rolled_back".equals(state))rollback=true;
                else if(!("validated".equals(state)||"installing".equals(state)||"ready_to_commit".equals(state)||"committed".equals(state)))return "blocked";
            }
            // A crash can persist the ledger reservation after the transaction journal's
            // last state update. The ledger marker is authoritative for suppressing rollback.
            File ledgerRoot=new File(getFilesDir(),"library-backup-v2/transactions");
            File canonicalLedgerRoot=LibraryBackupArchive.AndroidSafeFiles.canonicalPrivateAndroidDirectory(ledgerRoot);
            File ledgerTransaction=new File(canonicalLedgerRoot,transactionId);
            if(!files.isAbsentNoFollow(ledgerTransaction)){
                File canonicalLedgerTransaction=LibraryBackupArchive.AndroidSafeFiles.canonicalPrivateAndroidDirectory(ledgerTransaction);
                File groupsDirectory=new File(canonicalLedgerTransaction,"groups");
                if(!files.isAbsentNoFollow(groupsDirectory)){
                    File canonicalGroups=LibraryBackupArchive.AndroidSafeFiles.canonicalPrivateAndroidDirectory(groupsDirectory);
                    for(String groupId:groupIds){
                        File groupDirectory=new File(canonicalGroups,groupId);
                        if(files.isAbsentNoFollow(groupDirectory))continue;
                        File canonicalGroup=LibraryBackupArchive.AndroidSafeFiles.canonicalPrivateAndroidDirectory(groupDirectory);
                        if(!files.isAbsentNoFollow(new File(canonicalGroup,"commit-reservation.json"))||
                                !files.isAbsentNoFollow(new File(canonicalGroup,"committed.json")))return "commit";
                    }
                }
            }
            return rollback?"rollback":"normal";
        }catch(Exception unsafeOrInvalid){return "blocked";}
    }

    private void resumeLibraryRestore(File directory,boolean rollback){
        ProgressDialog progress=new ProgressDialog(this);progress.setTitle(getString(rollback?R.string.lib_resume_rollback_title:R.string.lib_resume_restore_title));progress.setMessage(getString(R.string.lib_resume_progress_body));progress.setIndeterminate(true);progress.setCancelable(false);progress.show();
        storageExecutor.execute(()->{
            try{
                LibraryRestoreTransaction transaction=LibraryRestoreTransaction.resume(this,directory);
                if(rollback){transaction.rollbackUncommitted();clearPendingRestoreDirectory(directory);
                    runOnUiThread(()->{progress.dismiss();refreshBookshelf();Toast.makeText(this,getString(R.string.lib_rollback_complete),Toast.LENGTH_LONG).show();});
                }else{
                    transaction.restoreNotes(null,null);clearPendingRestoreDirectory(directory);
                    runOnUiThread(()->{progress.dismiss();refreshBookshelf();Toast.makeText(this,getString(R.string.lib_library_restore_complete),Toast.LENGTH_LONG).show();});
                }
            }catch(Exception error){final String message=safeError(error);runOnUiThread(()->{progress.dismiss();showPendingRestoreActions(message);});}
        });
    }

    private void showRestoredMaterials(){
        ProgressDialog progress=new ProgressDialog(this);progress.setMessage(getString(R.string.lib_materials_loading));progress.setIndeterminate(true);progress.setCancelable(false);progress.show();
        storageExecutor.execute(()->{
            try{
                RestoredLibraryMaterialStore store=new RestoredLibraryMaterialStore(getFilesDir());
                RestoredLibraryMaterialStore.ListResult result=store.listDetailed(RestoredLibraryMaterialStore.committedV2Gate(getFilesDir()));
                if(!result.diagnostics.isEmpty())throw new java.io.IOException("MATERIAL_RECOVERY_REQUIRED");
                runOnUiThread(()->{progress.dismiss();showRestoredMaterialList(result.records);});
            }catch(Exception error){final String message=safeError(error);runOnUiThread(()->{progress.dismiss();showLibraryMessage(getString(R.string.lib_materials_unreadable),message);});}
        });
    }

    private void showRestoredMaterialList(List<RestoredLibraryMaterialStore.Record> records){
        if(records.isEmpty()){showLibraryMessage(getString(R.string.lib_materials_title),getString(R.string.lib_materials_empty));return;}
        String[] labels=new String[records.size()];for(int i=0;i<records.size();i++){RestoredLibraryMaterialStore.Record r=records.get(i);labels[i]=getString(R.string.lib_material_row,restoredMaterialKindLabel(r.kind),restoredMaterialDisplayName(r));}
        ChoiceRows.builder(this).setTitle(getString(R.string.lib_materials_count,records.size())).setAdapter(ChoiceRows.adapter(this, labels),(d,which)->showRestoredMaterialActions(records.get(which))).setNegativeButton(getString(R.string.core_close),null).show();
    }

    private String restoredMaterialDisplayName(RestoredLibraryMaterialStore.Record record){
        String preferred=record.kind==RestoredLibraryMaterialStore.Kind.VAULT?record.title:record.displayName;
        if(preferred!=null&&!preferred.trim().isEmpty())return preferred.trim();
        return record.kind==RestoredLibraryMaterialStore.Kind.VAULT?getString(R.string.lib_kind_vault):record.kind==RestoredLibraryMaterialStore.Kind.VIDEO?getString(R.string.lib_kind_video_file):getString(R.string.lib_kind_cover);
    }

    private void showRestoredMaterialActions(RestoredLibraryMaterialStore.Record record){
        new AlertDialog.Builder(this).setTitle(restoredMaterialDisplayName(record)) .setMessage(getString(R.string.lib_material_detail,restoredMaterialKindLabel(record.kind),restoredMaterialSourceLabel(record.sourceState),formatLibraryBytes(record.byteLength)))
                .setPositiveButton(getString(R.string.lib_material_save),(d,w)->launchRestoredMaterialSave(record,false))
                .setNeutralButton(getString(R.string.lib_material_save_share),(d,w)->launchRestoredMaterialSave(record,true)) .setNegativeButton(getString(R.string.lib_back),null).show();
    }

    private void launchRestoredMaterialSave(RestoredLibraryMaterialStore.Record record,boolean share){
        pendingRestoredMaterialId=record.localId;pendingRestoredMaterialShare=share;pendingRestoredMaterialRequestNonce=UUID.randomUUID().toString();
        String type=record.kind==RestoredLibraryMaterialStore.Kind.VAULT?"application/json":record.kind==RestoredLibraryMaterialStore.Kind.VIDEO?"video/mp4":"image/png";
        String suffix=record.kind==RestoredLibraryMaterialStore.Kind.VAULT?".json":record.kind==RestoredLibraryMaterialStore.Kind.VIDEO?".mp4":".png";
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
                .putExtra(Intent.EXTRA_TITLE,safeFileName(record.displayName)+suffix);
        startActivityForResult(intent,REQUEST_RESTORED_MATERIAL_EXPORT);
    }

    private void exportRestoredMaterial(android.net.Uri uri){
        String id=pendingRestoredMaterialId;boolean share=pendingRestoredMaterialShare;String nonce=pendingRestoredMaterialRequestNonce;clearRestoredMaterialExportRequest();
        if(uri==null||id==null||nonce==null)return;
        storageExecutor.execute(()->{
            File temp=null;
            try{
                RestoredLibraryMaterialStore store=new RestoredLibraryMaterialStore(getFilesDir());RestoredLibraryMaterialStore.CommitGate gate=RestoredLibraryMaterialStore.committedV2Gate(getFilesDir());
                RestoredLibraryMaterialStore.Record row=null;for(RestoredLibraryMaterialStore.Record candidate:store.list(gate))if(candidate.localId.equals(id)){row=candidate;break;}
                if(row==null)throw new java.io.IOException("MATERIAL_NOT_COMMITTED");
                try(OutputStream out=getContentResolver().openOutputStream(uri,"w")){
                    if(out==null)throw new java.io.IOException("MATERIAL_EXPORT_UNAVAILABLE");
                    if(row.kind==RestoredLibraryMaterialStore.Kind.VAULT)out.write(store.readVault(row.localId,gate));
                    else{temp=new File(getCacheDir(),"restored-material-"+UUID.randomUUID()+".tmp");store.copyForShare(row.localId,temp,gate);try(InputStream in=new FileInputStream(temp)){byte[] b=new byte[64*1024];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}}
                    out.flush();
                }
                String mime=row.kind==RestoredLibraryMaterialStore.Kind.VAULT?"application/json":row.kind==RestoredLibraryMaterialStore.Kind.VIDEO?"video/mp4":"image/png";
                if(share){Intent send=new Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);send.setClipData(android.content.ClipData.newUri(getContentResolver(),row.displayName,uri));runOnUiThread(()->startActivity(Intent.createChooser(send,getString(R.string.lib_share_materials))));}
                runOnUiThread(()->Toast.makeText(this,share?getString(R.string.lib_saved_share_ready):getString(R.string.lib_material_saved),Toast.LENGTH_LONG).show());
            }catch(Exception error){final String message=safeError(error);runOnUiThread(()->showLibraryMessage(getString(R.string.lib_material_export_failed),message));}
            finally{if(temp!=null&&temp.exists())temp.delete();}
        });
    }

    private void clearRestoredMaterialExportRequest(){pendingRestoredMaterialId=null;pendingRestoredMaterialShare=false;pendingRestoredMaterialRequestNonce=null;}

    private boolean persistPendingRestoreDirectoryForActivity(File directory){
        if(directory==null)return false;String value=directory.getAbsolutePath();SharedPreferences prefs=getSharedPreferences("padnote-library-restore",MODE_PRIVATE);
        return prefs.edit().putString("transaction_directory",value).commit()&&value.equals(prefs.getString("transaction_directory",null));
    }
    private void clearPendingRestoreDirectory(File expected){
        SharedPreferences prefs=getSharedPreferences("padnote-library-restore",MODE_PRIVATE);String current=prefs.getString("transaction_directory",null);
        if(expected==null||current==null||!new File(current).getAbsoluteFile().equals(expected.getAbsoluteFile()))return;
        if(!prefs.edit().remove("transaction_directory").commit()||prefs.contains("transaction_directory"))throw new IllegalStateException("RESTORE_RECOVERY_POINTER_UNAVAILABLE");
    }

    private String restoredMaterialKindLabel(RestoredLibraryMaterialStore.Kind kind){switch(kind){case VAULT:return getString(R.string.lib_kind_vault);case VIDEO:return getString(R.string.lib_kind_video);default:return getString(R.string.lib_kind_cover);}}
    private String restoredMaterialSourceLabel(String sourceState){if("independent".equals(sourceState))return getString(R.string.lib_source_independent);if("source_deleted".equals(sourceState))return getString(R.string.lib_source_deleted);if("source_not_selected".equals(sourceState))return getString(R.string.lib_source_not_selected);return sourceState==null||sourceState.isEmpty()?getString(R.string.lib_unidentified_source):sourceState;}
    private static String formatLibraryBytes(long bytes){if(bytes<1024)return bytes+" B";if(bytes<1024*1024)return String.format(Locale.ROOT,"%.1f KB",bytes/1024.0);return String.format(Locale.ROOT,"%.1f MB",bytes/(1024.0*1024.0));}
    private void showLibraryMessage(String title,String message){new AlertDialog.Builder(this).setTitle(title).setMessage(message==null?getString(R.string.lib_generic_operation_failed):message).setPositiveButton(getString(R.string.lib_got_it),null).show();}
    private void closeRestoreStage(LibraryBackupArchive.StagedArchive stage){if(stage==null)return;try{stage.close();}catch(Exception ignored){}}

    private void exportCurrentNote() {
        if (!editorVisible || !restoreCompleted) {
            return;
        }
        if (blockForUnresolvedManualDraft()) return;
        if (!commitInlineTextEditorExcept(null)) return;
        ChoiceRows.builder(this).setTitle(getString(R.string.core_export_note))
                .setAdapter(ChoiceRows.adapter(this, new String[]{getString(R.string.core_editable_package), getString(R.string.core_merged_pdf)}),
                        (dialog, which) -> {
                            if (which == 1) launchCreatePdfDocument();
                            else {
                                try {
                                    pendingExportJson = NoteJsonCodec.stringify(
                                            canvasView.toJsonDocument(currentNoteId, currentNoteTitle));
                                    pendingExportNoteId = null;
                                    launchCreateExportDocument(currentNoteTitle);
                                } catch (Exception error) {
                                    Toast.makeText(this, getString(R.string.lib_export_data_failed), Toast.LENGTH_LONG).show();
                                }
                            }
                        }).show();
    }

    private void launchCreatePdfDocument() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/pdf");
        intent.putExtra(Intent.EXTRA_TITLE, safeFileName(currentNoteTitle) + ".pdf");
        launchPdfDocumentAfterPreflight(canvasView,
                () -> startActivityForResult(intent, REQUEST_EXPORT_PDF),
                error -> Toast.makeText(this,
                        getString(R.string.tail_pdf_export_failed, safeError(error)),
                        Toast.LENGTH_LONG).show());
    }

    /** Validates export readiness before any picker can create a destination URI. */
    static boolean launchPdfDocumentAfterPreflight(NoteCanvasView canvas, Runnable launchPicker,
                                                    Consumer<Exception> onFailure) {
        try (NoteCanvasView.PdfExportSnapshot snapshot = canvas.createPdfExportSnapshot()) {
            PdfNoteIO.chooseRasterLongEdge(snapshot.getPageCount(),
                    snapshot.getPageWidth(), snapshot.getPageHeight());
        } catch (Exception error) {
            onFailure.accept(error);
            return false;
        }
        launchPicker.run();
        return true;
    }

    private void launchExportNote(NoteStore.Entry entry) {
        try{if(videoAttachmentStore.countForNote(entry.id)>0)new AlertDialog.Builder(this).setTitle(getString(R.string.tail_export_note))
                .setMessage(getString(R.string.core_export_note_warning))
                .setNegativeButton(getString(R.string.core_cancel),null).setPositiveButton(getString(R.string.core_continue_export),(d,w)->startNoteExport(entry)).show();
            else startNoteExport(entry);
        }catch(Exception error){Toast.makeText(this,getString(R.string.tail_could_not_verify_video_attachments, safeError(error)),Toast.LENGTH_LONG).show();}
    }

    private void startNoteExport(NoteStore.Entry entry) {
        pendingExportJson = null;
        pendingExportNoteId = entry.id;
        launchCreateExportDocument(entry.title);
    }

    private void launchCreateExportDocument(String title) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        boolean pdf;
        try {
            pdf = pendingExportJson != null
                    ? new JSONObject(pendingExportJson).optInt("pdfPageCount", 0) > 0
                    : NoteStore.pdfFile(this, pendingExportNoteId).exists();
        } catch (Exception error) {
            Toast.makeText(this, getString(R.string.tail_could_not_prepare_export, safeError(error)), Toast.LENGTH_LONG).show();
            return;
        }
        intent.setType(pdf ? "application/zip" : "application/json");
        intent.putExtra(Intent.EXTRA_TITLE, safeFileName(title) + (pdf ? ".padnote.zip" : ".padnote.json"));
        startActivityForResult(intent, REQUEST_EXPORT_NOTE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (digitizationController != null && digitizationController.activityResult(requestCode, resultCode, data)) return;
        IntentResult scan = IntentIntegrator.parseActivityResult(requestCode, resultCode, data);
        if (scan != null) {
            if (scan.getContents() != null) {
                new AgentConnectionDialogs(this, agentConnectionStore, aiExecutor,
                        this::refreshBookshelf, this::launchAgentPairingQr,
                        this::launchCreateAgentArtifactDocument, this::newVideoTaskDialogs)
                        .showPairingPayload(scan.getContents());
            }
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            if(requestCode==REQUEST_IMPORT_COVER){pendingCoverNoteId=null;pendingCoverGroupRevision=null;pendingCoverGroupDigest=null;}
            if(requestCode==REQUEST_LIBRARY_RESTORE){LibraryBackupArchive.StagedArchive pending=pendingLibraryRestoreStage;pendingLibraryRestoreStage=null;closeRestoreStage(pending);}
            if(requestCode==REQUEST_RESTORED_MATERIAL_EXPORT){clearRestoredMaterialExportRequest();}
            if (requestCode == REQUEST_EXPORT_NOTE) {
                pendingExportJson = null;
                pendingExportNoteId = null;
            } else if (requestCode == REQUEST_EXPORT_VAULT) {
                pendingExportVaultSelection = null;
            } else if (requestCode == REQUEST_EXPORT_CONTENT_OUTLINE) {
                pendingContentOutlineMarkdown = null;
            } else if (requestCode == REQUEST_EXPORT_VIDEO_TASK) {
                clearPendingVideoTask();
            } else if (requestCode == REQUEST_EXPORT_AGENT_ARTIFACT) {
                clearPendingAgentArtifact();
            } else if(requestCode==REQUEST_EXPORT_VIDEO_ATTACHMENT){
                pendingVideoAttachmentId=null;pendingVideoAttachmentShare=false;pendingVideoAttachmentSelection=null;
            } else if(requestCode==REQUEST_EXPORT_PENDING_VIDEO){
                pendingVideoArtifactExport=null;
            } else if (requestCode == REQUEST_EXPORT_RECOVERY) {
                pendingRecoveryFile = null;
                pendingAiConversationRecoverySnapshot = null;
                pendingRecoveryName = null;
            }
            return;
        }
        if(requestCode==REQUEST_LIBRARY_BACKUP){beginLibraryBackup(data.getData());
        } else if(requestCode==REQUEST_LIBRARY_RESTORE){stageLibraryRestore(data.getData());
        } else if(requestCode==REQUEST_RESTORED_MATERIAL_EXPORT){exportRestoredMaterial(data.getData());
        } else if (requestCode == REQUEST_IMPORT_NOTE) {
            importNoteFromUri(data);
        } else if (requestCode == REQUEST_EXPORT_NOTE) {
            exportNoteToUri(data);
        } else if (requestCode == REQUEST_EXPORT_VAULT) {
            exportVaultFileToUri(data);
        } else if (requestCode == REQUEST_EXPORT_CONTENT_OUTLINE) {
            exportContentOutlineToUri(data.getData());
        } else if (requestCode == REQUEST_EXPORT_PDF) {
            exportPdfToUri(data.getData());
        } else if (requestCode == REQUEST_EXPORT_VIDEO_TASK) {
            exportVideoTaskToUri(data.getData());
        } else if(requestCode==REQUEST_EXPORT_VIDEO_ATTACHMENT){
            exportVideoAttachmentToUri(data.getData());
        } else if(requestCode==REQUEST_EXPORT_PENDING_VIDEO){
            if(android.os.Build.VERSION.SDK_INT>=27)exportPendingVideoToUri(data.getData());
        } else if (requestCode == REQUEST_EXPORT_AGENT_ARTIFACT) {
            exportAgentArtifactToUri(data.getData());
        } else if (requestCode == REQUEST_EXPORT_RECOVERY) {
            exportRecoveryToUri(data.getData());
        } else if (requestCode == REQUEST_IMPORT_COVER) {
            handleImportedCover(data.getData());
        } else if (requestCode == REQUEST_IMPORT_IMAGE) {
            handleImportedImage(data.getData());
        }
    }

    private void exportRecoveryToUri(android.net.Uri uri) {
        File source = pendingRecoveryFile;
        AiConversationStore.Snapshot conversation = pendingAiConversationRecoverySnapshot;
        pendingRecoveryFile = null;
        pendingAiConversationRecoverySnapshot = null;
        pendingRecoveryName = null;
        storageExecutor.execute(() -> {
            try {
                if (conversation == null && (source == null || !source.isFile())) {
                    throw new IllegalStateException("Recovery source no longer exists");
                }
                try (OutputStream output = getContentResolver().openOutputStream(uri, "w")) {
                    if (output == null) throw new IllegalStateException("Could not write destination");
                    if (conversation != null) {
                        output.write(conversation.toRecoveryJson().toString()
                                .getBytes(StandardCharsets.UTF_8));
                    } else {
                        try (InputStream input = new FileInputStream(source)) {
                            byte[] buffer = new byte[8192];
                            int read;
                            while ((read = input.read(buffer)) >= 0) {
                                output.write(buffer, 0, read);
                            }
                        }
                    }
                    output.flush();
                }
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.tail_recovery_file_exported), Toast.LENGTH_SHORT).show());
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.tail_recovery_file_export_failed, safeError(error)), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void exportAgentArtifactToUri(android.net.Uri uri) {
        String taskId = pendingAgentArtifactTaskId;
        String artifactId = pendingAgentArtifactId;
        boolean shareAfterSave = pendingAgentArtifactShareAfterSave;
        clearPendingAgentArtifact();
        aiExecutor.execute(() -> {
            File temporary = null;
            boolean saved = false;
            try {
                AgentTaskStore.Task task = new AgentTaskStore(this).get(taskId);
                if (task == null) throw new IllegalStateException("Task record is missing");
                AgentTaskStore.Artifact found = null;
                for (AgentTaskStore.Artifact candidate : task.artifacts) {
                    if (candidate.id.equals(artifactId)) { found = candidate; break; }
                }
                if (found == null) throw new IllegalStateException("Artifact is no longer listed by the task");
                AgentTaskStore.Artifact artifact = found;
                AgentConnectionStore.Config connection = agentConnectionStore.get(task.connectionId);
                temporary = new AgentArtifactDownloader().download(task, connection, artifact,
                        new File(getCacheDir(), "agent-artifacts"));
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                long copiedBytes = 0L;
                try (InputStream input = new FileInputStream(temporary);
                     OutputStream output = getContentResolver().openOutputStream(uri)) {
                    if (output == null) throw new IllegalStateException("Could not open selected destination");
                    byte[] buffer = new byte[64 * 1024]; int count;
                    while ((count = input.read(buffer)) >= 0) if (count > 0) {
                        digest.update(buffer, 0, count);
                        copiedBytes += count;
                        output.write(buffer, 0, count);
                    }
                    output.flush();
                }
                if (copiedBytes != artifact.sizeBytes ||
                        !artifact.sha256.equalsIgnoreCase(sha256Hex(digest.digest()))) {
                    throw new IllegalStateException("Saved file SHA-256 verification failed");
                }
                saved = true;
                runOnUiThread(() -> {
                    Toast.makeText(this, getString(R.string.tail_artifact_verified_saved), Toast.LENGTH_LONG).show();
                    if (shareAfterSave) shareAgentArtifact(uri, artifact.name);
                });
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this, getString(R.string.tail_could_not_save_artifact, safeError(error)),
                        Toast.LENGTH_LONG).show());
            } finally {
                if (temporary != null) temporary.delete();
                if (!saved) try { getContentResolver().delete(uri, null, null); }
                catch (Exception ignored) { }
            }
        });
    }

    private void clearPendingAgentArtifact() {
        pendingAgentArtifactTaskId = null;
        pendingAgentArtifactId = null;
        pendingAgentArtifactShareAfterSave = false;
    }

    private void shareAgentArtifact(android.net.Uri uri, String displayName) {
        if (uri == null || !"content".equalsIgnoreCase(uri.getScheme())) {
            Toast.makeText(this, getString(R.string.tail_saved_but_system_sharing_could_not_opened), Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("video/mp4");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.setClipData(ClipData.newUri(getContentResolver(), displayName, uri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, getString(R.string.tail_share_video)));
        } catch (RuntimeException error) {
            Toast.makeText(this, getString(R.string.tail_saved_but_system_sharing_could_not_opened), Toast.LENGTH_LONG).show();
        }
    }

    private static String sha256Hex(byte[] digest) {
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte value : digest) hex.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return hex.toString();
    }

    private void exportVideoTaskToUri(android.net.Uri uri) {
        VideoTaskBundleIO.FrozenBundle frozen=pendingVideoTaskBundle;
        clearPendingVideoTask();
        storageExecutor.execute(() -> {
            boolean saved=false;
            try {
                if(frozen==null)throw new IllegalStateException("Video task snapshot expired; prepare it again");
                try (OutputStream output = getContentResolver().openOutputStream(uri)) {
                    if (output == null) {
                        throw new IllegalStateException("Could not open selected destination");
                    }
                    output.write(frozen.copyBytes());output.flush();
                }
                saved=true;
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.tail_video_task_bundle_exported_hand_desktop_agent), Toast.LENGTH_LONG).show());
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.tail_could_not_export_video_task, safeError(error)), Toast.LENGTH_LONG).show());
            }finally{if(!saved)try{getContentResolver().delete(uri,null,null);}catch(Exception ignored){}}
        });
    }

    private void exportVideoAttachmentToUri(android.net.Uri uri){
        VideoActionSelection selection=pendingVideoAttachmentSelection;
        String id=pendingVideoAttachmentId;boolean share=pendingVideoAttachmentShare;
        pendingVideoAttachmentId=null;pendingVideoAttachmentShare=false;pendingVideoAttachmentSelection=null;
        storageExecutor.execute(()->{
            boolean savedSuccessfully=false;
            try{
                if(selection==null||!selection.attachment.id.equals(id))throw new IllegalStateException("Video attachment selection expired");
                VideoAttachmentStore.Attachment found=selection.attachment;
                File source=openVideoSelection(selection);MessageDigest digest=MessageDigest.getInstance("SHA-256");long total=0;
                try(InputStream in=new FileInputStream(source);OutputStream out=getContentResolver().openOutputStream(uri)){
                    if(out==null)throw new IllegalStateException("Could not open destination");byte[] b=new byte[64*1024];int n;
                    while((n=in.read(b))>=0)if(n>0){total+=n;if(total>found.sizeBytes)throw new IllegalStateException("Video file size changed");digest.update(b,0,n);out.write(b,0,n);}out.flush();
                }
                if(total!=found.sizeBytes||!found.sha256.equalsIgnoreCase(sha256Hex(digest.digest())))throw new IllegalStateException("Saved video SHA-256 verification failed");
                savedSuccessfully=true;
                VideoAttachmentStore.Attachment saved=found;runOnUiThread(()->{Toast.makeText(this,getString(R.string.tail_video_verified_saved_separately),Toast.LENGTH_LONG).show();if(share)shareAgentArtifact(uri,saved.name);});
            }catch(Exception error){runOnUiThread(()->Toast.makeText(this,getString(R.string.tail_could_not_save_video_separately, safeError(error)),Toast.LENGTH_LONG).show());}
            finally{if(!savedSuccessfully)try{getContentResolver().delete(uri,null,null);}catch(Exception ignored){}}
        });
    }

    private void clearPendingVideoTask() {
        pendingVideoTaskBundle = null;
        pendingVideoTaskTitle = null;
    }

    private void exportPdfToUri(android.net.Uri uri) {
        NoteCanvasView.PdfExportSnapshot preparedSnapshot = null;
        try {
            preparedSnapshot = canvasView.createPdfExportSnapshot();
            PdfNoteIO.chooseRasterLongEdge(preparedSnapshot.getPageCount(),
                    preparedSnapshot.getPageWidth(), preparedSnapshot.getPageHeight());
        } catch (Exception error) {
            if (preparedSnapshot != null) preparedSnapshot.close();
            Toast.makeText(this, getString(R.string.tail_pdf_export_failed, safeError(error)), Toast.LENGTH_LONG).show();
            return;
        }
        final NoteCanvasView.PdfExportSnapshot snapshot = preparedSnapshot;
        activePdfExportSnapshot = snapshot;
        AtomicBoolean cancellation = new AtomicBoolean(false);
        AtomicBoolean taskStarted = new AtomicBoolean(false);
        AtomicBoolean uiFinished = new AtomicBoolean(false);
        AtomicBoolean committed = new AtomicBoolean(false);
        activePdfExportCancelled = cancellation;
        FrameLayout renderHost = new FrameLayout(this);
        renderHost.setVisibility(View.VISIBLE);
        renderHost.setAlpha(0.01f);
        renderHost.setClipChildren(false);
        renderHost.setClipToPadding(false);
        renderHost.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        appFrame.addView(renderHost, new FrameLayout.LayoutParams(1, 1));
        activePdfExportHost = renderHost;
        AlertDialog progressDialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.tail_exporting_pdf))
                .setMessage(getString(R.string.tail_preparing_pages))
                .setNegativeButton(getString(R.string.core_cancel), null)
                .setCancelable(false)
                .create();
        progressDialog.setOnShowListener(ignored -> progressDialog
                .getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(view -> {
                    synchronized (cancellation) {
                        if (committed.get() || cancellation.get()) return;
                        cancellation.set(true);
                    }
                    progressDialog.setMessage(getString(R.string.tail_cancelling_cleaning_up_temporary_files));
                    progressDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                    snapshot.close();
                    Future<?> future = activePdfExportFuture;
                    if (future != null && future.cancel(true) && !taskStarted.get()) {
                        finishPdfExportUi(snapshot, renderHost, progressDialog, uiFinished,
                                false, true, null);
                    }
                }));
        progressDialog.show();
        activePdfExportDialog = progressDialog;
        Handler exportMainHandler = new Handler(Looper.getMainLooper());
        Runnable exportTask = () -> {
            taskStarted.set(true);
            File temporary = null;
            Exception failure = null;
            boolean success = false;
            boolean destinationTouched = false;
            try {
                if (cancellation.get()) throw new PdfNoteIO.ExportCancelledException();
                temporary = File.createTempFile("flattened-export-", ".pdf", getCacheDir());
                try (OutputStream tempOutput = new FileOutputStream(temporary)) {
                    PdfNoteIO.exportFlattenedPdf(snapshot, renderHost, tempOutput,
                            exportMainHandler, (complete, total) -> {
                                if (!cancellation.get() && progressDialog.isShowing()) {
                                    progressDialog.setMessage(getString(R.string.tail_pdf_render_progress, complete, total));
                                }
                            }, cancellation::get);
                }
                if (cancellation.get()) throw new PdfNoteIO.ExportCancelledException();
                // The destination is opened only after the complete local PDF exists.
                // If copying fails or is cancelled, best-effort delete prevents a
                // partial file from looking like a successful export.
                try (OutputStream output = getContentResolver().openOutputStream(uri)) {
                    if (output == null) throw new IllegalStateException("Could not open selected destination");
                    destinationTouched = true;
                    try (InputStream input = new FileInputStream(temporary)) {
                        byte[] buffer = new byte[64 * 1024];
                        int count;
                        while ((count = input.read(buffer)) >= 0) {
                            if (cancellation.get() || Thread.currentThread().isInterrupted()) {
                                throw new PdfNoteIO.ExportCancelledException();
                            }
                            if (count > 0) output.write(buffer, 0, count);
                        }
                        output.flush();
                    }
                }
                synchronized (cancellation) {
                    if (cancellation.get()) throw new PdfNoteIO.ExportCancelledException();
                    committed.set(true);
                }
                success = true;
            } catch (Exception error) {
                failure = error;
            } catch (OutOfMemoryError error) {
                failure = new java.io.IOException("Export page exceeds available memory", error);
            } finally {
                snapshot.close();
                if (temporary != null && !temporary.delete()) temporary.deleteOnExit();
                boolean cancelled = cancellation.get() ||
                        failure instanceof PdfNoteIO.ExportCancelledException;
                if (!success && destinationTouched) {
                    try { getContentResolver().delete(uri, null, null); }
                    catch (Exception ignored) { }
                }
                boolean completed = success;
                Exception result = failure == null
                        ? new java.io.IOException(cancelled ? "PDF export cancelled" : "PDF export did not complete")
                        : failure;
                exportMainHandler.post(() -> finishPdfExportUi(snapshot, renderHost,
                        progressDialog, uiFinished, completed, cancelled, result));
            }
        };
        try {
            activePdfExportFuture = storageExecutor.submit(exportTask);
        } catch (java.util.concurrent.RejectedExecutionException rejected) {
            cancellation.set(true);
            snapshot.close();
            finishPdfExportUi(snapshot, renderHost, progressDialog, uiFinished,
                    false, false, new java.io.IOException("Export task could not start", rejected));
        }
    }

    private void finishPdfExportUi(NoteCanvasView.PdfExportSnapshot snapshot,
                                   FrameLayout renderHost, AlertDialog progressDialog,
                                   AtomicBoolean uiFinished, boolean success,
                                   boolean cancelled, Exception failure) {
        if (!uiFinished.compareAndSet(false, true)) return;
        if (activePdfExportSnapshot == snapshot) activePdfExportSnapshot = null;
        if (activePdfExportHost == renderHost) activePdfExportHost = null;
        if (activePdfExportDialog == progressDialog) activePdfExportDialog = null;
        activePdfExportFuture = null;
        activePdfExportCancelled = null;
        if (renderHost.getParent() == appFrame) appFrame.removeView(renderHost);
        if (progressDialog.isShowing()) progressDialog.dismiss();
        if (isFinishing() || isDestroyed()) return;
        String message = success ? getString(R.string.tail_standard_pdf_exported) : cancelled ? getString(R.string.tail_pdf_export_cancelled)
                : getString(R.string.tail_pdf_export_failed, safeError(failure == null ? new java.io.IOException("PDF export did not complete") : failure));
        Toast.makeText(this, message, success ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
    }

    private void handleImportedImage(android.net.Uri uri) {
        final String targetNote=pendingImageImportNoteId;
        final long targetSession=pendingImageImportSession,targetGeneration=pendingImageImportDocumentGeneration,
                targetRevision=pendingImageImportDocumentRevision;
        final int targetPage=pendingImageImportPageIndex;
        pendingImageImportNoteId=null;pendingImageImportSession=-1L;
        pendingImageImportDocumentGeneration=-1L;pendingImageImportDocumentRevision=-1L;
        if(uri==null||targetNote==null)return;
        storageExecutor.execute(() -> {
            try {
                NoteImage image = NoteImage.read(getContentResolver(), uri);
                runOnUiThread(() -> {
                    try {
                        if(!imageImportTargetMatches(targetNote,currentNoteId,targetSession,editorSessionGeneration,
                                targetGeneration,canvasView==null?-1L:canvasView.documentGeneration(),
                                targetRevision,documentRevision,editorVisible,restoreCompleted,saveInFlight)){
                            if(!image.bitmap.isRecycled())image.bitmap.recycle();
                            Toast.makeText(this,getString(R.string.tail_image_import_target_changed),Toast.LENGTH_LONG).show();
                            return;
                        }
                        canvasView.insertImage(image, targetPage);
                        Toast.makeText(this, getString(R.string.tail_image_inserted), Toast.LENGTH_SHORT).show();
                    } catch (RuntimeException error) {
                        // insertImage may have transferred this bitmap to the live canvas before
                        // a later UI operation failed; leave reclamation to the owning view/GC.
                        Toast.makeText(this, getString(R.string.tail_could_not_insert_image, error.getMessage()), Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.tail_could_not_read_image, safeError(error)), Toast.LENGTH_LONG).show());
            }
        });
    }

    static boolean imageImportTargetMatches(String capturedNote,String currentNote,
            long capturedSession,long currentSession,long capturedGeneration,long currentGeneration,
            long capturedRevision,long currentRevision,boolean editorVisible,boolean restoreCompleted,
            boolean saveInFlight){
        return capturedNote!=null&&capturedNote.equals(currentNote)&&capturedSession==currentSession
                &&capturedGeneration==currentGeneration&&capturedRevision==currentRevision
                &&editorVisible&&restoreCompleted&&!saveInFlight;
    }

    static double clampAgentImageOrigin(double tappedCenter,double imageSize,double pageSize,double margin){
        double latest=Math.max(margin,pageSize-margin-imageSize);
        return Math.max(margin,Math.min(latest,tappedCenter-imageSize/2d));
    }

    /** SAF result for a picked cover image; routes to note or new-note flow. */
    private void handleImportedCover(android.net.Uri uri) {
        String target = pendingCoverNoteId;
        storageExecutor.execute(() -> {
            try {
                Bitmap bitmap = decodeImageUri(uri, 1024);
                if (bitmap == null) {
                    throw new IllegalStateException("Selected image is unreadable");
                }
                runOnUiThread(() -> {
                    if (target != null) {
                        applyCoverChoice(target, bitmap, getString(R.string.tail_custom_image));
                        promptAddToPresets(bitmap);
                    } else {
                        pendingNewNoteCover = bitmap;
                        pendingNewNoteCoverLabel = "";
                        updateNewNoteCoverStatus();
                        Toast.makeText(this, getString(R.string.tail_cover_selected_will_applied_when_note_created),
                                Toast.LENGTH_SHORT).show();
                    }
                    if (coverPickerDialog != null) {
                        coverPickerDialog.dismiss();
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.tail_could_not_import_cover, safeError(error)), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void importNoteFromUri(Intent data) {
        android.net.Uri uri = data.getData();
        storageExecutor.execute(() -> {
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) {
                    throw new IllegalStateException("Could not open selected file");
                }
                String name = uri.getLastPathSegment();
                try (android.database.Cursor cursor = getContentResolver().query(uri,
                        new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
                }
                String fallback = importedFileTitle(name).replaceFirst("(?i)\\.pdf$", "");
                NoteStore.Entry imported = PdfNoteIO.importFile(this, input, fallback);
                runOnUiThread(() -> {
                    Toast.makeText(this, getString(R.string.tail_imported_title, imported.title),
                            Toast.LENGTH_SHORT).show();
                    refreshBookshelf();
                });
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.tail_import_failed, safeError(error)), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void exportNoteToUri(Intent data) {
        android.net.Uri uri = data.getData();
        String capturedJson = pendingExportJson;
        String capturedNoteId = pendingExportNoteId;
        pendingExportJson = null;
        pendingExportNoteId = null;
        storageExecutor.execute(() -> {
            try {
                String json = capturedJson;
                if (json == null && capturedNoteId != null) {
                    json = NoteJsonCodec.stringify(NoteStore.load(this, capturedNoteId));
                }
                if (json == null) {
                    throw new IllegalStateException("No note is available to export");
                }
                try (OutputStream output = getContentResolver().openOutputStream(uri, "w")) {
                    if (output == null) {
                        throw new IllegalStateException("Could not write destination");
                    }
                    PdfNoteIO.exportFile(this, new JSONObject(json), output);
                }
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.tail_note_exported), Toast.LENGTH_SHORT).show());
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.tail_export_failed, safeError(error)), Toast.LENGTH_LONG).show());
            }
        });
    }

    private String importedFileTitle(String name) {
        if (name == null || name.trim().isEmpty()) {
            return getString(R.string.tail_imported_note);
        }
        String value = name;
        int slash = value.lastIndexOf('/');
        if (slash >= 0) {
            value = value.substring(slash + 1);
        }
        value = value.replace(".padnote.json", "").replace(".json", "");
        return value.trim().isEmpty() ? getString(R.string.tail_imported_note) : value;
    }

    private String safeFileName(String title) {
        String safe = title == null ? "PadNote" : title.trim();
        safe = safe.replaceAll("[\\\\/:*?\"<>|]", "_");
        return safe.isEmpty() ? "PadNote" : safe;
    }

    private String safeError(Exception error) {
        String message = error.getMessage();
        return message == null || message.trim().isEmpty() ? getString(R.string.tail_unknown_error) : message;
    }

    @Override
    public void onBackPressed() {
        if (editorVisible) {
            if (aiCard != null && aiCard.getVisibility() == View.VISIBLE) {
                closeAiCard();
            } else {
                leaveEditorToBookshelf();
            }
            return;
        }
        handler.removeCallbacks(delayedViewportSave);
        super.onBackPressed();
    }

    private void restoreDocument() {
        String noteId = currentNoteId;
        aiConversationLoading = true;
        storageExecutor.execute(() -> {
            JSONObject restoredDocument = null;
            String restoreError = null;
            String restoredLineage=null,restoredRevision=null,restoredDigest=null;
            String restoredLegacyBodySha256=null;
            AiConversationStore.Snapshot restoredConversation = null;
            String conversationError = null;
            String pdfDigest = "";
            NoteViewportStore.State restoredViewport = null;
            try {
                com.padnote.android.streaming.StreamingGroupStore.Snapshot managed=GroupAuthorityBridge.open(this,noteId);
                if(managed==null){
                    JSONObject beforeHash=NoteStore.load(this,noteId);
                    restoredLegacyBodySha256=NoteStore.legacyBodySha256(this,noteId);
                    JSONObject afterHash=NoteStore.load(this,noteId);
                    if(!NoteJsonCodec.stringify(beforeHash).equals(NoteJsonCodec.stringify(afterHash)))
                        throw new java.io.IOException("LEGACY_NOTE_CHANGED_DURING_OPEN");
                    restoredDocument=afterHash;
                }
                else{
                    byte[] body=managed.readSmall("body.bin",(int)com.padnote.android.streaming.StreamingGroupStore.BODY_MAX);
                    String json=StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(body)).toString();
                    restoredDocument=NotePrecisionJsonParser.parseObject(json);
                    restoredLineage=managed.lineage;restoredRevision=managed.revision;restoredDigest=managed.digest;
                }
            } catch (Exception error) {
                restoreError = getString(R.string.tail_local_note_read_failed, safeError(error));
            }
            if (restoredDocument != null) {
                // Observe any prior Activity's queued onPause viewport write before restore.
                try { restoredViewport = NoteViewportStore.readAfterQueuedWrites(this, noteId); }
                catch (Exception ignored) { restoredViewport = null; }
            }
            if (restoredDocument != null && restoredDocument.optInt("pdfPageCount", 0) > 0) {
                try {
                    File pdf = NoteStore.pdfFile(this, noteId);
                    if (!pdf.isFile()) throw new java.io.IOException("Original PDF is missing");
                    pdfDigest = DigitizationStore.sha256File(pdf, PdfNoteIO.MAX_PDF_BYTES);
                } catch (Exception error) {
                    pdfDigest = "!unavailable:" + safeError(error);
                }
            }
            try {
                restoredConversation = aiConversationStore.load(noteId);
            } catch (Exception error) {
                conversationError = safeError(error);
            }
            JSONObject document = restoredDocument;
            String errorMessage = restoreError;
            String groupLineage=restoredLineage,groupRevision=restoredRevision,groupDigest=restoredDigest;
            String legacyBodySha256=restoredLegacyBodySha256;
            AiConversationStore.Snapshot conversation = restoredConversation;
            String conversationLoadError = conversationError;
            String restoredPdfDigest = pdfDigest;
            NoteViewportStore.State viewportState = restoredViewport;
            runOnUiThread(() -> {
                if (!editorVisible || !noteId.equals(currentNoteId)) return;
                if (document == null) {
                    showRestoreFailure(errorMessage == null ? getString(R.string.tail_local_note_could_not_read) : errorMessage);
                    return;
                }
                try {
                    canvasView.loadJsonDocument(document);
                    // A viewport sidecar is UI-only state and takes precedence over the
                    // legacy JSON fields without creating a new note/group revision.
                    if (viewportState != null) canvasView.applyPersistedViewport(viewportState);
                    long restoredViewportRevision = canvasView.getViewportRevision();
                    savedViewportRevision = restoredViewportRevision > 0 ? restoredViewportRevision - 1L : 0L;
                    latestQueuedViewportRevision = savedViewportRevision;
                    observedViewportRevision = savedViewportRevision;
                    restoreCompleted = true;
                    canvasView.setEnabled(true);
                    lastSavedRevision = documentRevision;
                    if (restoredViewportRevision > savedViewportRevision) {
                        observedViewportRevision = restoredViewportRevision;
                        scheduleViewportSave();
                    }
                    currentGroupLineage=groupLineage;currentGroupRevision=groupRevision;currentGroupDigest=groupDigest;
                    currentLegacyBodySha256=legacyBodySha256;
                    currentNoteTitle=document.optString("title",currentNoteTitle);
                    aiPdfDigest = restoredPdfDigest;
                    aiPdfDigestAvailable = !restoredPdfDigest.startsWith("!unavailable:");
                    applyRestoredAiConversation(conversation, conversationLoadError);
                    saveStatusView.setText(getString(R.string.tail_local_note_restored));
                    handler.post(() -> offerManualDraftRecovery(noteId));
                    showPendingAgentResultAfterRestore(noteId);
                    // Applied only after a successful load. A failed load never turns
                    // into an editable blank document that could overwrite the source.
                    if (pendingPageStyle != null) {
                        canvasView.applyPageStyleForNewNote(pendingPageStyle);
                        String paperDescription;
                        switch (pendingPageStyle.paper) {
                            case BLANK: paperDescription = getString(R.string.core_blank); break;
                            case GRID: paperDescription = getString(R.string.core_grid); break;
                            case DOTTED: paperDescription = getString(R.string.core_dotted); break;
                            default: paperDescription = getString(R.string.core_lined); break;
                        }
                        String ratioDescription = pendingPageStyle.ratio == PageStyle.Ratio.A4
                                ? "A4" : getString(R.string.core_fit_screen);
                        String orientationDescription = getString(pendingPageStyle.landscape
                                ? R.string.core_landscape : R.string.core_portrait);
                        saveStatusView.setText(paperDescription + " · " + ratioDescription
                                + " · " + orientationDescription);
                        pendingPageStyle = null;
                    }
                    if (pendingPaperHandoffAfterRestore) {
                        pendingPaperHandoffAfterRestore = false;
                        handler.post(this::showPaperHandoffForCurrentNote);
                    }
                } catch (Exception error) {
                    showRestoreFailure(getString(R.string.tail_note_content_verification_failed, safeError(error)));
                }
            });
        });
    }

    private void applyRestoredAiConversation(AiConversationStore.Snapshot restored,
                                             String loadError) {
        aiConversationLoading = false;
        paperAiContextReadFailure=loadError==null?"":(loadError.length()>240?loadError.substring(0,240):loadError);
        aiConversationSaveFailureShown = false;
        aiConversationSnapshot = restored;
        aiVisibleTimeline.clear();
        aiMessages.clear();
        aiReadScope = null;
        aiSessionTranscript = null;
        aiUploadConfirmed = false;
        releaseAiSelectionSnapshot();
        if (restored == null) {
            clearAiConversationViews();
            if (loadError != null && aiStatusView != null) {
                aiStatusView.setText(getString(R.string.tail_ai_damaged_status, loadError));
                new AlertDialog.Builder(this).setTitle(getString(R.string.tail_ai_conversation_could_not_safely_restored))
                        .setMessage(getString(R.string.tail_ai_corrupt_recovery_body))
                        .setNegativeButton(getString(R.string.tail_keep), null)
                        .setNeutralButton(getString(R.string.tail_clear_damaged_conversation), (dialog, which) ->
                                clearAiConversationExplicitly())
                        .setPositiveButton(getString(R.string.tail_export_original_file), (dialog, which) ->
                                launchAiConversationRecoveryExport(currentNoteId))
                        .show();
            }
            updateAiInteractionEnabled();
            return;
        }
        aiVisibleTimeline.addAll(restored.visibleTimeline);
        AiConfigStore.Profile profile = aiConfigStore.activeProfile();
        String currentSemantic = canvasView.aiConversationFingerprint();
        boolean sourceMatches = restored.binding.semanticDigest.equals(currentSemantic)
                && restored.binding.pdfDigest.equals(aiPdfDigest);
        boolean recipientMatches = profile != null
                && restored.binding.profileId.equals(profile.id)
                && restored.binding.profileRevision == profile.revision;
        boolean permissionMatches = restored.binding.permission.equals(
                aiGrantedPermission.name());
        String restoredMaterialDigest = restored.vault == null ? "" : restored.vault.digest();
        boolean materialMatches = restored.binding.materialDigest.equals(restoredMaterialDigest);
        boolean wireValid = sourceMatches && recipientMatches && permissionMatches
                && materialMatches && restored.selection != null;
        try {
            if (restored.selection != null && sourceMatches) {
                aiSelectionSnapshot = restored.selection.toCanvas();
                aiResultAnchorBounds = new RectF(aiSelectionSnapshot.sourceBounds);
                aiSelectionPreview.setImageBitmap(aiSelectionSnapshot.bitmap);
                aiReadScope = AiReadScope.selectionOnly(currentNoteId, ++aiSessionSerial,
                        aiProfileIdentity(profile)).withVault(restored.vault);
            }
        } catch (Exception invalidSelection) {
            wireValid = false;
            aiSelectionSnapshot = null;
        }
        if (wireValid) {
            aiMessages.addAll(restored.wireHistory);
            aiSessionTranscript = restored.transcript;
            aiUploadConfirmed = restored.uploadConfirmed;
            aiStatusView.setText(getString(R.string.tail_ai_conversation_restored_note_continue));
        } else {
            aiMessages.clear();
            aiSessionTranscript = null;
            aiUploadConfirmed = false;
            String reason = !sourceMatches
                    ? getString(R.string.tail_note_original_pdf_changed_select_again_old)
                    : !recipientMatches ? getString(R.string.tail_model_recipient_changed_old_chat_not_sent)
                    : !permissionMatches ? getString(R.string.tail_write_permission_changed_old_chat_not_sent)
                    : !materialMatches ? getString(R.string.tail_frozen_material_verification_failed_old_chat_not)
                    : getString(R.string.tail_could_not_restore_selection_snapshot_select_again);
            aiVisibleTimeline.add(new AiConversationStore.VisibleEntry(
                    "notice", "assistant", getString(R.string.tail_context_boundary, reason), "", false));
            AiVaultSnapshot retained = restored.vault;
            AiConversationStore.Binding newBinding = currentAiBinding(profile, retained);
            aiConversationSnapshot = restored.next(aiVisibleTimeline, aiMessages,
                    sourceMatches ? restored.selection : null, retained, newBinding,
                    null, false);
            persistAiConversationSnapshot(aiConversationSnapshot);
            aiStatusView.setText(reason);
        }
        renderAiTimeline();
        updateAiMaterialsUi();
        updateAiInteractionEnabled();
        setActionEnabled(aiButton, true);
    }

    private void launchAiConversationRecoveryExport(String noteId) {
        try {
            File recovery = aiConversationStore.recoveryFile(noteId);
            if (recovery == null) {
                Toast.makeText(this, getString(R.string.tail_no_original_ai_conversation_file_export), Toast.LENGTH_SHORT).show();
                return;
            }
            pendingRecoveryFile = recovery;
            pendingAiConversationRecoverySnapshot = null;
            pendingRecoveryName = noteId + "-ai-conversation-recovery.json";
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/json");
            intent.putExtra(Intent.EXTRA_TITLE, pendingRecoveryName);
            startActivityForResult(intent, REQUEST_EXPORT_RECOVERY);
        } catch (Exception error) {
            Toast.makeText(this, getString(R.string.tail_could_not_prepare_ai_conversation_export, safeError(error)),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void launchAiConversationRecoveryExport(AiConversationStore.Snapshot snapshot) {
        if (snapshot == null) return;
        pendingRecoveryFile = null;
        pendingAiConversationRecoverySnapshot = snapshot;
        pendingRecoveryName = snapshot.noteId + "-ai-conversation-unsaved.json";
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, pendingRecoveryName);
        startActivityForResult(intent, REQUEST_EXPORT_RECOVERY);
    }

    private void showRestoreFailure(String message) {
        restoreCompleted = false;
        if (canvasView != null) canvasView.setEnabled(false);
        if (saveStatusView != null) saveStatusView.setText(getString(R.string.tail_read_failed_original_file_unchanged));
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.tail_could_not_safely_open_note))
                .setMessage(getString(R.string.tail_restore_failure_body, message)).setCancelable(false)
                .setPositiveButton(getString(R.string.core_back_shelf), (dialog, which) -> showBookshelf())
                .show();
    }

    private void saveDocument(boolean showToast) {
        if(agentResultAppendInFlight)return;
        if (!editorVisible || !restoreCompleted || currentNoteId == null) return;
        pendingSaveToast |= showToast;
        if (saveInFlight) {
            if (documentRevision > inFlightDocumentRevision) saveQueued = true;
            return;
        }
        if (documentRevision == lastSavedRevision) {
            clearManualDraftsSavedThrough(currentNoteId, lastSavedRevision, editorSessionGeneration);
            if (showToast) {
                pendingSaveToast = false;
                Toast.makeText(this, getString(R.string.tail_saved_device), Toast.LENGTH_SHORT).show();
            }
            maybeFinishPendingLeaveAfterViewport();
            return;
        }
        final String json,noteId=currentNoteId,noteTitle=currentNoteTitle;
        final long savingRevision=documentRevision,saveGeneration=editorSessionGeneration;
        final String lineage=currentGroupLineage,baseRevision=currentGroupRevision,baseDigest=currentGroupDigest;
        final String legacyBodySha=currentLegacyBodySha256;
        final boolean managed=lineage!=null||baseRevision!=null||baseDigest!=null;
        if(managed&&(lineage==null||baseRevision==null||baseDigest==null)){
            saveStatusView.setText(getString(R.string.tail_save_baseline_invalid_changes_remain_note));pendingLeaveAfterSave=false;return;
        }
        if(!managed&&(legacyBodySha==null||!legacyBodySha.matches("[0-9a-f]{64}"))){
            saveStatusView.setText(getString(R.string.tail_save_baseline_invalid_changes_remain_note));pendingLeaveAfterSave=false;return;
        }
        try{json=NoteJsonCodec.stringify(canvasView.toJsonDocument(noteId,noteTitle));pendingUnsavedJson=json;}
        catch(Exception error){saveStatusView.setText(getString(R.string.tail_could_not_create_unsaved_copy, safeError(error)));pendingLeaveAfterSave=false;return;}
        final String editorSession=groupEditorSessionId;
        final long capture=managed?++groupDraftCaptureSequence:0;
        saveInFlight=true;inFlightDocumentRevision=savingRevision;saveQueued=false;saveStatusView.setText(getString(R.string.tail_saving));
        storageExecutor.execute(()->{
            GroupEditorDraftStore.Draft draft=null;
            try{
                com.padnote.android.streaming.StreamingGroupStore.Snapshot committed=null;
                NoteStore.VersionedSaveResult legacyCommitted=null;
                if(managed){
                    draft=GroupEditorDraftStore.create(noteId,lineage,baseRevision,baseDigest,
                            savingRevision,editorSession,capture,null,json);
                    GroupEditorDraftStore.write(this,draft);
                    committed=new NoteGroupFacade(this).saveEditorRevision(noteId,baseRevision,baseDigest,noteTitle,json);
                    GroupEditorDraftStore.clearIfMatches(this,draft);
                }else legacyCommitted=NoteStore.saveLegacyIfBodyMatches(this,noteId,noteTitle,json,legacyBodySha);
                final com.padnote.android.streaming.StreamingGroupStore.Snapshot saved=committed;
                final NoteStore.VersionedSaveResult legacySaved=legacyCommitted;
                runOnUiThread(()->{
                    if(!noteId.equals(currentNoteId)||saveGeneration!=editorSessionGeneration)return;
                    if(saved!=null){currentGroupLineage=saved.lineage;currentGroupRevision=saved.revision;currentGroupDigest=saved.digest;}
                    if(legacySaved!=null)currentLegacyBodySha256=legacySaved.bodySha256;
                    saveInFlight=false;inFlightDocumentRevision=-1L;lastSavedRevision=Math.max(lastSavedRevision,savingRevision);
                    clearManualDraftsSavedThrough(noteId, savingRevision, saveGeneration);
                    if(savingRevision==documentRevision){pendingUnsavedJson=null;saveStatusView.setText(getString(R.string.tail_saved_device_ready_reopen));pendingSaveToast=false;
                        if(noteId.equals(pendingDigitizationNoteId)){pendingDigitizationNoteId=null;continueDigitizationForCurrentNote();}
                        if (pendingLeaveAfterSave) {
                            if (leaveAfterViewportFailure) {
                                maybeFinishPendingLeaveAfterViewport();
                            } else if (canvasView != null && canvasView.getViewportRevision() > savedViewportRevision) {
                                saveViewportState(true);
                            } else {
                                maybeFinishPendingLeaveAfterViewport();
                            }
                            return;
                        }}
                    if (canvasView != null && canvasView.getViewportRevision() > savedViewportRevision) {
                        scheduleViewportSave();
                    }
                    if(saveQueued||savingRevision<documentRevision){saveQueued=false;saveDocument(false);}
                    else if(pendingVideoHubAfterSave){pendingVideoHubAfterSave=false;NoteStore.Entry latest=findNoteEntry(noteId);if(latest!=null)showNoteVideoHub(latest);}
                    else if(pendingPaperHandoffAfterSave){pendingPaperHandoffAfterSave=false;showPaperHandoffActions();}
                });
            }catch(Exception error){
                boolean retained=false;
                if(draft!=null)try{GroupEditorDraftStore.Draft current=GroupEditorDraftStore.read(this,noteId);retained=current!=null&&current.covers(draft);}catch(Exception ignored){}
                final boolean hasDraft=retained;final String failure=safeError(error);
                runOnUiThread(()->{
                    if(!noteId.equals(currentNoteId)||saveGeneration!=editorSessionGeneration)return;
                    saveInFlight=false;inFlightDocumentRevision=-1L;saveQueued=false;saveStatusView.setText(hasDraft?getString(R.string.tail_save_failed_recovery_draft_kept_retry_export):getString(R.string.tail_save_failed_unsaved_changes_retried_exported));
                    pendingLeaveAfterSave=false;
                    if(noteId.equals(pendingDigitizationNoteId)){pendingDigitizationNoteId=null;Toast.makeText(this,getString(R.string.tail_note_save_failed_digitization_did_not_start),Toast.LENGTH_LONG).show();}
                    if(pendingVideoHubAfterSave)pendingVideoHubAfterSave=false;
                    if(pendingPaperHandoffAfterSave){pendingPaperHandoffAfterSave=false;Toast.makeText(this,getString(R.string.tail_note_not_saved_nothing_shared_sent),Toast.LENGTH_LONG).show();}
                });
            }
        });
    }

    private void onSaveSucceeded(String noteId, long savedRevision) {
        if (!noteId.equals(currentNoteId)) return;
        saveInFlight = false;
        inFlightDocumentRevision = -1L;
        lastSavedRevision = Math.max(lastSavedRevision, savedRevision);
        clearManualDraftsSavedThrough(noteId, savedRevision, editorSessionGeneration);
        if (savedRevision == documentRevision) {
            pendingUnsavedJson = null;
            saveStatusView.setText(getString(R.string.tail_saved_device_ready_reopen));
            if (pendingSaveToast) {
                Toast.makeText(this, getString(R.string.tail_saved_device), Toast.LENGTH_SHORT).show();
                pendingSaveToast = false;
            }
            if (pendingLeaveAfterSave) {
                showBookshelf();
                return;
            }
        }
        if (saveQueued || savedRevision < documentRevision) {
            saveQueued = false;
            saveDocument(false);
            return;
        }
        if(pendingVideoHubAfterSave){
            pendingVideoHubAfterSave=false;
            NoteStore.Entry latest=findNoteEntry(noteId);
            if(latest==null)Toast.makeText(this,getString(R.string.tail_note_saved_but_video_entry_no_longer),Toast.LENGTH_LONG).show();
            else showNoteVideoHub(latest);
            return;
        }
        if (pendingPaperHandoffAfterSave) {
            pendingPaperHandoffAfterSave = false;
            showPaperHandoffActions();
        }
    }

    private void onSaveFailed(String noteId, String message) {
        if (!noteId.equals(currentNoteId)) return;
        saveInFlight = false;
        inFlightDocumentRevision = -1L;
        saveQueued = false;
        pendingPaperHandoffAfterSave = false;
        saveStatusView.setText(getString(R.string.tail_save_failed_unsaved_changes_retried_exported));
        boolean needsDialog = pendingLeaveAfterSave || pendingSaveToast;
        pendingLeaveAfterSave = false;
        pendingSaveToast = false;
        if(pendingVideoHubAfterSave){pendingVideoHubAfterSave=false;Toast.makeText(this,
                getString(R.string.tail_note_save_failed_video_entry_stopped_unsaved),Toast.LENGTH_LONG).show();}
        if (needsDialog) showSaveFailure(message);
    }

    private void showSaveFailure(String message) {
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.tail_unsaved_changes))
                .setMessage(getString(R.string.tail_unsaved_changes_body, message))
                .setNegativeButton(getString(R.string.tail_continue_editing), null)
                .setNeutralButton(getString(R.string.tail_export_copy), null)
                .setPositiveButton(getString(R.string.tail_retry_save), null)
                .create();
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                dialog.dismiss();
                saveDocument(true);
            });
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
                try {
                    if (!commitInlineTextEditorExcept(null)) return;
                    pendingUnsavedJson = captureRecoveryExportJson(canvasView,
                            currentNoteId, currentNoteTitle);
                } catch (Exception error) {
                    Toast.makeText(this, getString(R.string.tail_could_not_export_current_unsaved_copy, safeError(error)),
                            Toast.LENGTH_LONG).show();
                    return;
                }
                pendingExportJson = pendingUnsavedJson;
                pendingExportNoteId = null;
                launchCreateExportDocument((currentNoteTitle == null ? "PadNote" : currentNoteTitle)
                        + getString(R.string.tail_unsaved_copy));
            });
        });
        dialog.show();
    }

    /** Always snapshots the live canvas; an older failed-save payload may be stale. */
    static String captureRecoveryExportJson(NoteCanvasView canvas, String noteId,
                                            String noteTitle) throws Exception {
        if (canvas == null || noteId == null) throw new IllegalStateException("Current note is unavailable");
        return NoteJsonCodec.stringify(canvas.toJsonDocument(noteId, noteTitle));
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
