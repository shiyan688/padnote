package com.padnote.android;

import static org.junit.Assert.assertEquals;

import android.widget.EditText;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class PresetDraftFieldInstrumentedTest {
    @Test public void presetDefaultsStopAfterManualEditOrExplicitClear() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                EditText task = new EditText(activity);
                PresetDraftField taskDraft = new PresetDraftField(task);
                taskDraft.setDefault("Continue");
                assertEquals("Continue", task.getText().toString());
                taskDraft.setDefault("Explain");
                assertEquals("Explain", task.getText().toString());
                task.setText("My custom task");
                taskDraft.setDefault("Find gaps");
                assertEquals("My custom task", task.getText().toString());
                task.setText("");
                taskDraft.setDefault("Cards");
                assertEquals("", task.getText().toString());

                EditText style = new EditText(activity);
                PresetDraftField styleDraft = new PresetDraftField(style);
                styleDraft.setDefault("Lecture");
                styleDraft.setDefault("Whiteboard");
                assertEquals("Whiteboard", style.getText().toString());
                style.setText("My style");
                styleDraft.setDefault("Analogy");
                assertEquals("My style", style.getText().toString());
                style.setText("");
                styleDraft.setDefault("Review");
                assertEquals("", style.getText().toString());
            });
        }
    }
}
