package com.padnote.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class PaperFigureInteractionTest {
    @Test public void dragCancelTapAndReopen() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                exercise(InstrumentationRegistry.getInstrumentation().getTargetContext()));
    }

    static void exercise(Context context) {
        PaperFigureView view = new PaperFigureView(context);
        List<PaperFigure> commits = new ArrayList<>();
        PaperFigure graph = PaperFigure.quadratic("Translate", 0, -4, 4, .25);
        layout(view, graph, commits);
        Bitmap before = pixels(view);
        try {
            assertFalse(touch(view, MotionEvent.ACTION_DOWN, 20, 20));
            assertTrue(touch(view, MotionEvent.ACTION_DOWN, 209, 235));
            touch(view, MotionEvent.ACTION_MOVE, 291, 235);
            assertTrue(commits.isEmpty());
            Bitmap preview = pixels(view);
            assertFalse(before.sameAs(preview));
            preview.recycle();
            touch(view, MotionEvent.ACTION_CANCEL, 291, 235);
            Bitmap cancelled = pixels(view);
            assertTrue(before.sameAs(cancelled));
            cancelled.recycle();
            touch(view, MotionEvent.ACTION_DOWN, 209, 235);
            touch(view, MotionEvent.ACTION_UP, 291, 235);
            assertEquals(1, commits.size());
            assertEquals(2, commits.get(0).a, 0);
            PaperFigureView reopened = new PaperFigureView(context);
            layout(reopened, PaperFigure.parseBlock(commits.get(0).toBlock()), commits);
            Bitmap after = pixels(view), restored = pixels(reopened);
            assertTrue(after.sameAs(restored));
            after.recycle();
            restored.recycle();
        } finally { before.recycle(); }

        PaperFigure decision = PaperFigure.branches("Cases", Arrays.asList(
                new PaperFigure.Branch("yes", "Positive", "Δ > 0", "Two roots"),
                new PaperFigure.Branch("no", "Negative", "Δ < 0", "No real roots")), "yes");
        commits.clear();
        layout(view, decision, commits);
        touch(view, MotionEvent.ACTION_DOWN, 110, 107);
        touch(view, MotionEvent.ACTION_UP, 110, 107);
        assertEquals("no", commits.get(0).selected);
        assertTrue(view.getContentDescription().toString().contains("No real roots"));
        PaperFigureView reopened = new PaperFigureView(context);
        layout(reopened, PaperFigure.parseBlock(commits.get(0).toBlock()), commits);
        assertEquals(view.getContentDescription(), reopened.getContentDescription());
    }

    private static void layout(PaperFigureView view, PaperFigure figure, List<PaperFigure> commits) {
        int height = Math.round(PaperFigureView.heightForWidth(figure, 400));
        view.bind(figure, true, commits::add);
        view.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 400, height);
    }

    private static boolean touch(View v, int action, float x, float y) {
        MotionEvent e = MotionEvent.obtain(1, 2, action, x, y, 0);
        try { return v.dispatchTouchEvent(e); } finally { e.recycle(); }
    }

    private static Bitmap pixels(View view) {
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bitmap));
        return bitmap;
    }
}
