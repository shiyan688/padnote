package com.padnote.android;

import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;

/** Fills preset suggestions until the user edits the field, including clearing it. */
final class PresetDraftField {
    private final EditText field;
    private boolean edited;

    PresetDraftField(EditText field) {
        this.field = field;
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                edited = true;
            }
            @Override public void afterTextChanged(Editable editable) {}
        });
    }

    void setDefault(CharSequence value) {
        if (edited) return;
        field.setText(value);
        edited = false;
    }
}
