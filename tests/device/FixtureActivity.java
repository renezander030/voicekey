package com.renezander.voicekey;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.view.accessibility.AccessibilityNodeInfo;

public final class FixtureActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(36, 100, 36, 0);
        EditText target = new EditText(this);
        target.setText("Before after");
        target.setContentDescription("Dictation destination");
        form.addView(target);
        EditText alternate = new EditText(this);
        alternate.setText("Other field");
        alternate.setContentDescription("Alternate destination");
        form.addView(alternate);
        EditText keyboardOnly = new EditText(this) {
            @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(info);
                info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
                info.setEditable(false);
            }
        };
        keyboardOnly.setContentDescription("Keyboard connection editor");
        keyboardOnly.setText("Keyboard");
        form.addView(keyboardOnly);
        EditText secret = new EditText(this);
        secret.setContentDescription("Private password");
        secret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(secret);
        setContentView(form);
        target.requestFocus();
        target.setSelection(7);
    }
}
