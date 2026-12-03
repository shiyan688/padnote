package com.padnote.android;

import java.util.Arrays;
import java.util.Collections;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class PaperLearningTest {
    private static final String RESPONSE = "[[hint]]\n看定义域\n[[hint]]\n求导数\n[[answer]]\n完整答案";
    private final PaperFigure graph = PaperFigure.quadratic("Translation", 0, -4, 4, .25);

    @Test public void onlyThisTurnsExplicitRequestOpensHintPresentation() {
        assertTrue(PaperHints.requested("先给我一点提示", null));
        assertTrue(PaperHints.requested("别直接告诉我答案", null));
        assertFalse(PaperHints.requested("不要提示，直接告诉我答案", null));
        assertTrue(PaperHints.requested("Give me a hint for question 2.", ""));
        assertTrue(PaperHints.requested("問題です。まずはヒントを。", "まずはヒントを。"));
        assertFalse(PaperHints.requested("不要提示，直接给我答案", ""));
        assertFalse(PaperHints.requested("给我解释一下提示词", ""));
        assertFalse(PaperHints.requested("下一题，解释导数", ""));
        assertFalse(PaperHints.requested("How do I turn off hints?", ""));
    }

    @Test public void nextActionRevealsOneLocalStep() {
        PaperHints steps = PaperHints.parse(RESPONSE);
        assertNotNull(steps);
        assertEquals("看定义域", steps.visible(1));
        assertEquals("看定义域\n\n求导数", steps.visible(2));
        assertEquals("看定义域\n\n求导数\n\n完整答案", steps.visible(3));
        assertEquals(steps.visible(3), steps.visible(10));
    }

    @Test public void malformedAnswersStayBehindTheRevealAction() {
        for (String bad : Arrays.asList("直接答案", "[[answer]]\n答案", "[[hint]]\n线索",
                "[[hint]]\n[[answer]]\n答案", RESPONSE + "\n[[hint]]\nlate",
                "完整答案\n" + RESPONSE, RESPONSE + "\n[[answer]]\nrepeat")) {
            assertNull(bad, PaperHints.parse(bad));
        }
    }

    @Test public void editsOnlyTheSecondMatchingFigureAndPreservesLineEndings() {
        String block = graph.toBlock().replace("\n", "\r\n");
        String changed = graph.withA(1).toBlock().replace("\n", "\r\n");
        String before = "导数\r\n" + block + "\r\n对照图\r\n";
        String after = "\r\n接着尝试";
        String source = before + block + after;
        assertEquals(before + changed + after,
                PaperFigure.replaceFragment(source, graph.toBlock(), 1, 2, graph.withA(1)));
        assertNull(PaperFigure.replaceFragment(source, graph.toBlock(), 0, 1, graph.withA(1)));
    }

    @Test public void codeExamplesAreNeverUpdatedAsLiveFigures() {
        String block = graph.toBlock();
        String example = "````markdown\n" + block + "\n````\n";
        assertNull(PaperFigure.replaceFragment(example, block, 0, 1, graph.withA(1)));
        assertEquals(example + graph.withA(1).toBlock(),
                PaperFigure.replaceFragment(example + block, block, 0, 1, graph.withA(1)));
    }

    @Test public void olderAnswersKeepTheirOwnSourceAndRevealPosition() throws Exception {
        PaperSource a = new PaperSource("first", "my-note", Collections.singletonList("ink-A"), "");
        PaperSource b = new PaperSource("second", "my-note", Collections.singletonList("ink-B"), "");
        AiConversationStore.VisibleEntry regular =
                new AiConversationStore.VisibleEntry("message", "assistant", "普通解答", "", false);
        AiConversationStore.Snapshot original = new AiConversationStore.Snapshot(
                "my-note", "conversation", 1, 1, 0,
                Arrays.asList(regular.withPaper(a, -1), regular.withPaper(a, 2), regular.withPaper(b, 1), regular),
                Collections.emptyList(), null, null,
                new AiConversationStore.Binding("semantic", "", "model", 1, "READ_ONLY", ""), null, false);
        JSONObject saved = original.toJson();
        assertEquals(2, saved.getJSONObject("paperSources").length());
        AiConversationStore.Snapshot read = AiConversationStore.Snapshot.fromJson(new JSONObject(saved.toString()));
        assertSame(read.visibleTimeline.get(0).paperSource(), read.visibleTimeline.get(1).paperSource());
        assertEquals(a.ids, read.visibleTimeline.get(0).paperSource().ids);
        assertEquals(b.ids, read.visibleTimeline.get(2).paperSource().ids);
        assertEquals(2, read.visibleTimeline.get(1).hintReveal());
        assertEquals(-1, read.visibleTimeline.get(3).hintReveal());
        saved.getJSONObject("paperSources").getJSONObject("first").put("note","a-different-note");
        assertNull(AiConversationStore.Snapshot.fromJson(saved).visibleTimeline.get(0).paperSource());
        saved.remove("paperSources");
        assertNull(AiConversationStore.Snapshot.fromJson(saved).visibleTimeline.get(2).paperSource());
    }
}
