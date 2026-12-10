package com.padnote.android;

import android.content.Context;
import android.graphics.Matrix;
import androidx.test.core.app.ActivityScenario;
import androidx.test.espresso.Espresso;
import androidx.test.espresso.ViewAction;
import androidx.test.espresso.action.GeneralClickAction;
import androidx.test.espresso.action.Press;
import androidx.test.espresso.action.Tap;
import androidx.test.espresso.action.ViewActions;
import androidx.test.espresso.matcher.ViewMatchers;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static androidx.test.espresso.action.ViewActions.clearText;
import static androidx.test.espresso.action.ViewActions.typeText;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static org.junit.Assert.fail;

/** UI smoke for direct entry, formula editing, and persistence across note reopening. */
public class FunctionPlotInstrumentedTest {
    private static final int POLL_INTERVAL_MS = 50;
    private static final int NORMAL_TIMEOUT_MS = 10_000;
    private static final int SAVE_TIMEOUT_MS = 15_000;

    @Test
    public void toolbarInsertReopenEditAndPersistFunctionPlot() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        NoteStore.Entry entry = NoteStore.create(context, "Local function plot " + UUID.randomUUID());

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openNote(scenario, entry);
            awaitRestore(scenario);
            openFunctionPlotFromPageMenu();
            enterFormulaAndInsert("1/(x-1)");
            awaitFigure(scenario, "1/(x-1)");

            openFigureFormulaEditor();
            enterFormulaAndSave("x^2-25");
            awaitFigure(scenario, "x^2-25");
            awaitSave(scenario);

            leaveEditor(scenario);
            awaitEditorExit(scenario);
            openNote(scenario, entry);
            awaitRestore(scenario);
            awaitFigure(scenario, "x^2-25");
        }
    }

    private static void openNote(ActivityScenario<MainActivity> scenario, NoteStore.Entry entry) {
        onActivity(scenario, activity -> invoke(activity, "openNote",
                new Class<?>[]{NoteStore.Entry.class, PageStyle.class}, entry, null));
    }

    private static void leaveEditor(ActivityScenario<MainActivity> scenario) {
        onActivity(scenario, activity -> invoke(activity, "leaveEditorToBookshelf",
                new Class<?>[0]));
    }

    private static void onActivity(ActivityScenario<MainActivity> scenario,
                                   ActivityOperation operation) {
        scenario.onActivity(activity -> {
            try {
                operation.run(activity);
            } catch (Exception error) {
                throw new AssertionError("Activity operation failed", error);
            }
        });
    }

    private static void invoke(MainActivity activity, String methodName,
                               Class<?>[] parameterTypes, Object... arguments) throws Exception {
        Method method = MainActivity.class.getDeclaredMethod(methodName, parameterTypes);
        method.setAccessible(true);
        method.invoke(activity, arguments);
    }

    private static void openFunctionPlotFromPageMenu() {
        Espresso.onView(ViewMatchers.withContentDescription(R.string.core_page_manager))
                .perform(ViewActions.scrollTo(), ViewActions.click());
        Espresso.onView(ViewMatchers.withText(R.string.figure_plot_function))
                .check(matches(ViewMatchers.isDisplayed()))
                .perform(ViewActions.click());
    }

    private static void enterFormulaAndInsert(String formula) {
        enterFormula(formula);
        Espresso.onView(ViewMatchers.withText(R.string.figure_plot_insert))
                .perform(ViewActions.click());
    }

    private static void enterFormulaAndSave(String formula) {
        enterFormula(formula);
        Espresso.onView(ViewMatchers.withText(R.string.figure_save_edit))
                .perform(ViewActions.click());
    }

    private static void enterFormula(String formula) {
        Espresso.onView(ViewMatchers.withHint("sin(x) + x/3"))
                .perform(clearText(), typeText(formula));
    }

    private static void openFigureFormulaEditor() {
        Espresso.onView(ViewMatchers.withClassName(
                        org.hamcrest.Matchers.endsWith("PaperFigureView")))
                .perform(tapFormulaEditControl());
    }

    private static ViewAction tapFormulaEditControl() {
        return new GeneralClickAction(Tap.SINGLE,
                view -> {
                    int[] rootLocation = new int[2];
                    view.getRootView().getLocationOnScreen(rootLocation);
                    float designScale = Math.min(view.getWidth() / 400f,
                            view.getHeight() / 278f);
                    float[] point = {340 * designScale, 264 * designScale};
                    Matrix viewToGlobal = new Matrix();
                    view.transformMatrixToGlobal(viewToGlobal);
                    viewToGlobal.mapPoints(point);
                    point[0] += rootLocation[0];
                    point[1] += rootLocation[1];
                    return point;
                },
                Press.FINGER, 0, 0);
    }

    private static void awaitRestore(ActivityScenario<MainActivity> scenario) throws Exception {
        await(scenario, "paper restore", NORMAL_TIMEOUT_MS, activity -> {
            return readField(activity, "restoreCompleted", Boolean.class)
                    && activity.canvasForTest() != null;
        });
    }

    private static void awaitFigure(ActivityScenario<MainActivity> scenario,
                                    String expectedExpression) throws Exception {
        await(scenario, "function figure " + expectedExpression, NORMAL_TIMEOUT_MS, activity -> {
            NoteCanvasView canvas = activity.canvasForTest();
            if (canvas == null) return false;
            for (NoteTextBox box : canvas.getTextBoxes()) {
                PaperFigure figure = PaperFigure.parseBlock(box.displaySource());
                if (figure != null && expectedExpression.equals(figure.expression)) return true;
            }
            return false;
        });
    }

    private static void awaitSave(ActivityScenario<MainActivity> scenario) throws Exception {
        await(scenario, "note save", SAVE_TIMEOUT_MS, activity -> {
            boolean inFlight = readField(activity, "saveInFlight", Boolean.class);
            long savedRevision = readField(activity, "lastSavedRevision", Long.class);
            long documentRevision = readField(activity, "documentRevision", Long.class);
            return !inFlight && savedRevision >= documentRevision;
        });
    }

    private static void awaitEditorExit(ActivityScenario<MainActivity> scenario) throws Exception {
        await(scenario, "return to bookshelf", NORMAL_TIMEOUT_MS, activity ->
                !readField(activity, "editorVisible", Boolean.class));
    }

    private static void await(ActivityScenario<MainActivity> scenario, String description,
                              int timeoutMs, ActivityCheck check) throws Exception {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            AtomicBoolean ready = new AtomicBoolean(false);
            scenario.onActivity(activity -> {
                try {
                    ready.set(check.isReady(activity));
                } catch (Exception error) {
                    throw new AssertionError("Could not check " + description, error);
                }
            });
            if (ready.get()) return;
            Thread.sleep(POLL_INTERVAL_MS);
        }
        fail("Timed out waiting for " + description);
    }

    private static <T> T readField(MainActivity activity, String name, Class<T> type)
            throws Exception {
        Field field = MainActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        Object value = field.get(activity);
        if (type == Boolean.class) return type.cast(value);
        if (type == Long.class) return type.cast(value);
        throw new IllegalArgumentException("Unsupported reflected field type: " + type);
    }

    private interface ActivityOperation {
        void run(MainActivity activity) throws Exception;
    }

    private interface ActivityCheck {
        boolean isReady(MainActivity activity) throws Exception;
    }
}
