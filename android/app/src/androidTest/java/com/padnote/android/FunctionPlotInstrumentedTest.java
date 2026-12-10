package com.padnote.android;

import androidx.test.core.app.ActivityScenario;
import androidx.test.espresso.Espresso;
import androidx.test.espresso.ViewAction;
import androidx.test.espresso.action.ViewActions;
import androidx.test.espresso.matcher.ViewMatchers;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static org.junit.Assert.*;

/** End-to-end smoke for the on-paper offline plot entry and editable figure model. */
public class FunctionPlotInstrumentedTest {
    @Test public void toolbarInsertReopenEditAndPersistFunctionPlot() throws Exception {
        android.content.Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        NoteStore.Entry entry=NoteStore.create(context,"Local function plot "+UUID.randomUUID());
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            scenario.onActivity(activity->{try{java.lang.reflect.Method m=MainActivity.class.getDeclaredMethod("openNote",NoteStore.Entry.class,PageStyle.class);m.setAccessible(true);m.invoke(activity,entry,null);}catch(Exception e){throw new AssertionError(e);}});
            waitForRestore(scenario);
            Espresso.onView(ViewMatchers.withContentDescription(R.string.core_page_manager)).perform(ViewActions.click());
            Espresso.onView(ViewMatchers.withText(R.string.figure_plot_function)).perform(ViewActions.click());
            Espresso.onView(ViewMatchers.withHint("sin(x) + x/3")).perform(ViewActions.clearText(),ViewActions.typeText("1/(x-1)"));
            Espresso.onView(ViewMatchers.withText(R.string.figure_plot_insert)).perform(ViewActions.click());
            waitForFigure(scenario,"1/(x-1)");
            Espresso.onView(ViewMatchers.withClassName(org.hamcrest.Matchers.endsWith("PaperFigureView")))
                    .perform(clickAtBottomRight());
            Espresso.onView(ViewMatchers.withHint("sin(x) + x/3")).perform(ViewActions.clearText(),ViewActions.typeText("x^2-25"));
            Espresso.onView(ViewMatchers.withText(R.string.figure_save_edit)).perform(ViewActions.click());
            waitForFigure(scenario,"x^2-25");
            waitForSave(scenario);
            scenario.onActivity(a->{try{java.lang.reflect.Method leave=MainActivity.class.getDeclaredMethod("leaveEditorToBookshelf");leave.setAccessible(true);leave.invoke(a);}catch(Exception e){throw new AssertionError(e);}});
            waitForEditorExit(scenario);
            scenario.onActivity(a->{try{java.lang.reflect.Method open=MainActivity.class.getDeclaredMethod("openNote",NoteStore.Entry.class,PageStyle.class);open.setAccessible(true);open.invoke(a,entry,null);}catch(Exception e){throw new AssertionError(e);}});
            waitForRestore(scenario); waitForFigure(scenario,"x^2-25");
        }
    }
    private static ViewAction clickAtBottomRight(){return new androidx.test.espresso.action.GeneralClickAction(androidx.test.espresso.action.Tap.SINGLE, v->new float[]{v.getWidth()-55f,v.getHeight()-10f}, androidx.test.espresso.action.Press.FINGER,0,0);}
    private static void waitForRestore(ActivityScenario<MainActivity> s)throws Exception{for(int i=0;i<200;i++){java.util.concurrent.atomic.AtomicBoolean ok=new java.util.concurrent.atomic.AtomicBoolean();s.onActivity(a->{try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("restoreCompleted");f.setAccessible(true);ok.set(f.getBoolean(a)&&a.canvasForTest()!=null);}catch(Exception e){throw new AssertionError(e);}});if(ok.get())return;Thread.sleep(50);}fail("paper restore timed out");}
    private static void waitForFigure(ActivityScenario<MainActivity> s,String expression)throws Exception{for(int i=0;i<200;i++){java.util.concurrent.atomic.AtomicBoolean found=new java.util.concurrent.atomic.AtomicBoolean();s.onActivity(a->{for(NoteTextBox b:a.canvasForTest().getTextBoxes()){PaperFigure f=PaperFigure.parseBlock(b.displaySource());if(f!=null&&expression.equals(f.expression))found.set(true);}});if(found.get())return;Thread.sleep(50);}fail("function figure not stored: "+expression);}
    private static void waitForSave(ActivityScenario<MainActivity> s)throws Exception{for(int i=0;i<300;i++){java.util.concurrent.atomic.AtomicBoolean ok=new java.util.concurrent.atomic.AtomicBoolean();s.onActivity(a->{try{java.lang.reflect.Field in=MainActivity.class.getDeclaredField("saveInFlight"),saved=MainActivity.class.getDeclaredField("lastSavedRevision"),rev=MainActivity.class.getDeclaredField("documentRevision");in.setAccessible(true);saved.setAccessible(true);rev.setAccessible(true);ok.set(!in.getBoolean(a)&&saved.getLong(a)>=rev.getLong(a));}catch(Exception e){throw new AssertionError(e);}});if(ok.get())return;Thread.sleep(50);}fail("note save timed out");}
    private static void waitForEditorExit(ActivityScenario<MainActivity> s)throws Exception{for(int i=0;i<200;i++){java.util.concurrent.atomic.AtomicBoolean exited=new java.util.concurrent.atomic.AtomicBoolean();s.onActivity(a->{try{java.lang.reflect.Field f=MainActivity.class.getDeclaredField("editorVisible");f.setAccessible(true);exited.set(!f.getBoolean(a));}catch(Exception e){throw new AssertionError(e);}});if(exited.get())return;Thread.sleep(50);}fail("editor did not return to bookshelf");}
}
