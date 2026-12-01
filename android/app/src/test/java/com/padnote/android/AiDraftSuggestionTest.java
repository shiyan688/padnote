package com.padnote.android;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class AiDraftSuggestionTest {
    @Test public void suggestionTypeUsesSelectedObjectsOnly() {
        assertEquals(NoteCanvasView.AiSelectionKind.TEXT,
                NoteCanvasView.AiSelectionKind.fromObjects(true, false, false));
        assertEquals(NoteCanvasView.AiSelectionKind.INK,
                NoteCanvasView.AiSelectionKind.fromObjects(false, true, false));
        assertEquals(NoteCanvasView.AiSelectionKind.REGION,
                NoteCanvasView.AiSelectionKind.fromObjects(false, false, false));
        assertEquals(NoteCanvasView.AiSelectionKind.REGION,
                NoteCanvasView.AiSelectionKind.fromObjects(true, true, false));
        assertEquals(NoteCanvasView.AiSelectionKind.REGION,
                NoteCanvasView.AiSelectionKind.fromObjects(false, true, true));
    }

    @Test public void legacyAndFutureSelectionMetadataUseTheGenericQuestion() {
        assertEquals(NoteCanvasView.AiSelectionKind.REGION, NoteCanvasView.AiSelectionKind.fromSaved(""));
        assertEquals(NoteCanvasView.AiSelectionKind.REGION, NoteCanvasView.AiSelectionKind.fromSaved("UNKNOWN"));
        assertEquals(NoteCanvasView.AiSelectionKind.TEXT, NoteCanvasView.AiSelectionKind.fromSaved("TEXT"));
    }

    @Test public void emptyDraftGetsSuggestion() {
        assertEquals("Explain this", AiDraftSuggestion.merge("", "Explain this"));
    }

    @Test public void suggestionIsIdempotentlyAppendedAsWholeParagraph() {
        String draft = "My question";
        String once = AiDraftSuggestion.merge(draft, "Explain this");
        assertEquals("My question\nExplain this", once);
        assertEquals(once, AiDraftSuggestion.merge(once, "Explain this"));
    }

    @Test public void blankDraftPreservesWhitespaceAndTrailingSpace() {
        assertEquals("  \nExplain this", AiDraftSuggestion.merge("  ", "Explain this"));
    }

    @Test public void differentSuggestionAppendsWithoutChangingExistingCaseOrWhitespace() {
        assertEquals("Keep My Text  \nExplain region", AiDraftSuggestion.merge("Keep My Text  ", "Explain region"));
    }
}
