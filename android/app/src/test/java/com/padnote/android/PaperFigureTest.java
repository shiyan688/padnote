package com.padnote.android;

import org.json.JSONObject;
import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class PaperFigureTest {
    private PaperFigure graph() { return PaperFigure.quadratic("Translate", 0, -4, 4, .25); }
    private PaperFigure choices() {
        return PaperFigure.branches("Roots", Arrays.asList(
                new PaperFigure.Branch("two", "Two", "Δ > 0", "Two real roots"),
                new PaperFigure.Branch("none", "None", "Δ < 0", "No real roots")), null);
    }

    @Test public void committedValueSurvivesNormalNoteEncoding() throws Exception {
        PaperFigure changed = graph().withA(-1.75);
        TextFlow flow = new TextFlow("fig", NoteTextBox.Format.MARKDOWN, changed.toBlock(),
                16, 1.35, 480, 1, 32, 80);
        TextFlow reopened = TextFlow.fromJson(new JSONObject(flow.toJson().toString()));
        assertEquals(-1.75, PaperFigure.parseBlock(reopened.source).a, 0);
        assertEquals(1, reopened.anchorPageIndex);
        assertEquals(0, graph().a, 0);
    }

    @Test public void selectionRoundTripsAlongsideBothExplanations() {
        PaperFigure changed = choices().withSelected("none");
        PaperFigure read = PaperFigure.parseBlock(changed.toBlock().replace("\n", "\r\n"));
        assertEquals("none", read.selected);
        assertEquals("Two real roots", read.branches.get(0).explanation);
        assertNull(choices().selected);
    }

    @Test public void invalidOrMixedMaterialDoesNotBecomeAnInteractiveControl() throws Exception {
        assertNull(PaperFigure.parseBlock("before\n" + graph().toBlock()));
        assertNull(PaperFigure.parseBlock(graph().toBlock() + "\nafter"));
        assertNull(PaperFigure.parseBlock(graph().toBlock().replace("}", "}{}")));
        assertNull(PaperFigure.parseBlock(graph().toBlock().replace("quadratic", "other")));
        assertThrows(IllegalArgumentException.class, () -> graph().withA(5));
        assertThrows(IllegalArgumentException.class, () -> choices().withSelected("missing"));
        assertThrows(IllegalArgumentException.class, () -> PaperFigure.quadratic("bad", 0, -1, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> PaperFigure.branches("duplicate",
                Arrays.asList(choices().branches.get(0), choices().branches.get(0)), null));
    }

    @Test public void localFunctionPlotExpressionsAreBoundedAndRoundTrip() {
        PaperFigure figure = PaperFigure.function("y = sin(x) + x^2", "sin(x) + x^2");
        PaperFigure restored = PaperFigure.parseBlock(figure.toBlock());
        assertEquals("sin(x) + x^2", restored.expression);
        assertEquals(1 + Math.sin(1), SafeFunction.parse(restored.expression).at(1), 1e-9);

        assertThrows(IllegalArgumentException.class,
                () -> PaperFigure.function("bad", "x; Runtime.exec()"));
        assertThrows(IllegalArgumentException.class,
                () -> PaperFigure.function("bad", "unknown(x)"));

        assertEquals(-9, SafeFunction.parse("−x²").at(3), 0);
        assertEquals(.25, SafeFunction.parse("2^-2").at(1), 0);
        assertEquals(512, SafeFunction.parse("2^3^2").at(1), 0);

        SafeFunction reciprocalShift = SafeFunction.parse("1/(x−1)");
        assertEquals(-1, reciprocalShift.at(0), 0);
        assertTrue(Double.isNaN(reciprocalShift.at(1)));
        assertEquals(4, SafeFunction.parse("y = x²").at(-2), 0);
    }

    @Test public void registryHonorsReadOnlyThenWritesThePlacedFigure() throws Exception {
        NoteToolRegistry registry = NoteTools.createDefault();
        NoteToolRegistryTest.FakeContext ctx = new NoteToolRegistryTest.FakeContext();
        JSONObject args = new JSONObject().put("placement", new JSONObject().put("relativeTo", "selection"))
                .put("figure", choices().toJson());
        assertFalse(registry.invoke("draw_interactive_figure", args, ctx, NoteTool.Permission.READ_ONLY).ok);
        assertEquals(0, ctx.createCalls);
        NoteTool.Result result = registry.invoke("draw_interactive_figure", args, ctx,
                NoteTool.Permission.CREATE_IN_FREE_SPACE);
        assertTrue(result.summary, result.ok);
        assertEquals(1, ctx.createCalls);
        assertEquals(NoteTextBox.Format.MARKDOWN, ctx.lastFormat);
        assertEquals(2, PaperFigure.parseBlock(ctx.lastContent).branches.size());
    }

    @Test public void invalidToolArgumentsLeaveNoteUntouched() throws Exception {
        NoteToolRegistryTest.FakeContext ctx = new NoteToolRegistryTest.FakeContext();
        JSONObject args = new JSONObject().put("placement", new JSONObject().put("page", 1))
                .put("figure", graph().toJson().put("formula", "x^3"));
        assertFalse(NoteTools.createDefault().invoke("draw_interactive_figure", args, ctx,
                NoteTool.Permission.CREATE_IN_FREE_SPACE).ok);
        assertEquals(0, ctx.createCalls);
    }
}
