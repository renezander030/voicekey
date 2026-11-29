package com.renezander.voicekey;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private static final int BG = 0xff10191b;
    private static final int CARD = 0xff1b2a2c;
    private static final int TEXT = 0xffeffaf7;
    private static final int DIM = 0xffa3bbb6;
    private static final int MINT = 0xff79f3d4;
    private LinearLayout page;
    private Button permission;
    private Button enable;
    private Button updatePermission;
    private Button confirm;
    private TextView updateStatus;
    private TextView modelStatus;
    private Button modelPicker;
    private final Runnable refreshModels = this::refreshSpeechModels;
    private final SharedPreferences.OnSharedPreferenceChangeListener statusListener = (prefs, key) -> refresh();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        var scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(21), dp(16), dp(21), dp(20));
        page.setFocusableInTouchMode(true);
        scroll.addView(page);
        setContentView(scroll);
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            page.setPadding(dp(21) + safe.left, dp(18) + safe.top, dp(21) + safe.right, dp(26) + safe.bottom);
            return insets;
        });
        getWindow().getInsetsController().setSystemBarsAppearance(0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);

        page.addView(text("VoiceKey", 34, TEXT, true));
        TextView subtitle = text("Offline dictation · English & German", 16, MINT, false);
        page.addView(subtitle);
        LinearLayout setup = section("Set up dictation");
        setup.addView(text("Allow the microphone, then enable VoiceKey in Android Accessibility. The floating mic appears when you select an editable field.", 15, DIM, false));
        permission = button(setup, "Allow microphone", true,
                () -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 20));
        enable = button(setup, "Open Accessibility settings", false,
                () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        LinearLayout practice = section("Try it here");
        practice.addView(text("Drag the mic to move it. Tap to speak, then tap ✓ to paste or × to cancel.", 15, DIM, false));
        EditText input = new EditText(this);
        input.setId(0x1000001);
        input.setHint("Tap here to dictate");
        input.setTextSize(16);
        input.setTextColor(TEXT);
        input.setHintTextColor(DIM);
        input.setMinLines(2);
        input.setGravity(Gravity.TOP);
        input.setSaveEnabled(false);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setBackground(shape(0xff111e20, 11));
        input.setPadding(dp(12), dp(12), dp(12), dp(12));
        addSpaced(practice, input, 10);


        LinearLayout models = section("Offline speech model");
        modelStatus = text("", 15, DIM, false);
        models.addView(modelStatus);
        modelPicker = button(models, "Manage speech models", true, this::showSpeechModels);

        LinearLayout dictation = section("Dictation");
        dictationSwitch(dictation, "Proofread spelling", DictationText.PROOFREAD, true);
        dictationSwitch(dictation, "Remove filler sounds", DictationText.FILLERS, false);
        dictationSwitch(dictation, "Learn corrected words", DictationText.LEARN, false);
        dictation.addView(text("VoiceKey can suggest a spelling from your most recent edit to a dictation.", 13, DIM, false));
        button(dictation, "Learned words", false, this::showLearnedWords);

        LinearLayout rewriting = section("Jason-style rewrite");
        dictationSwitch(rewriting, "Enable Jason-style rewrite", LocalRewrite.ENABLED, false);
        rewriting.addView(text("Tap VI to restyle a draft of up to two sentences. While dictating, VI also includes your new speech. Add any context you want kept to your own draft.", 13, DIM, false));
        var oldRewrite = new java.io.File(getNoBackupFilesDir(), "qwen3-17b-int4.litertlm");
        if (oldRewrite.isFile()) {
            button(rewriting, "Remove previous rewrite model · 977 MB", false, () -> {
                new android.app.AlertDialog.Builder(this).setTitle("Remove previous rewrite model?")
                        .setMessage("The VI button uses the built-in phrase guide and works offline after removal.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Remove", (dialog, which) -> {
                            if (oldRewrite.delete()) recreate();
                            else android.widget.Toast.makeText(this, "Could not remove the previous model.",
                                    android.widget.Toast.LENGTH_SHORT).show();
                        }).show();
            });
        }

        LinearLayout updates = section("App updates");
        if (BuildChannel.SELF_UPDATES) {
            Switch automatic = new Switch(this);
            automatic.setText("Automatic updates on Wi-Fi");
            automatic.setTextColor(TEXT);
            automatic.setTextSize(15);
            automatic.setChecked(Updates.enabled(this));
            automatic.setOnCheckedChangeListener((view, checked) -> Updates.enabled(this, checked));
            updates.addView(automatic);
            updatePermission = button(updates, "Allow app updates", false, () -> {
                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 21);
                } else {
                    startActivity(Updates.permissionSettings(this));
                }
            });
            button(updates, "Check for updates", false, () -> Updates.check(this, true, null));
            confirm = button(updates, "Confirm update", true, () -> {
                Intent intent = Updates.confirmation(this);
                if (intent == null) return;
                try {
                    startActivity(intent);
                } catch (RuntimeException e) {
                    Updates.prefs(this).edit().remove("confirmation").apply();
                    Updates.status(this, "Confirmation expired. Check for updates to retry.");
                }
            });
            updateStatus = text("", 13, DIM, false);
            addSpaced(updates, updateStatus, 9);
        } else {
            updates.addView(text("Your app store handles updates for this build.", 15, DIM, false));
        }
        TextView about = text("VoiceKey " + Updates.version(this) + " · Model and license", 13, DIM, false);
        addSpaced(page, about, 13);
        about.setOnClickListener(v -> showNotice());

        Updates.prefs(this).registerOnSharedPreferenceChangeListener(statusListener);
        page.requestFocus();
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
        Updates.onOpen(this);
    }

    @Override protected void onDestroy() {
        modelPicker.removeCallbacks(refreshModels);
        Updates.prefs(this).unregisterOnSharedPreferenceChangeListener(statusListener);
        super.onDestroy();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        refresh();
        if (code == 21) startActivity(Updates.permissionSettings(this));
    }

    private void refresh() {
        if (modelPicker == null) return;
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        permission.setVisibility(mic ? View.GONE : View.VISIBLE);
        enable.setText(DictationService.current == null ? "Open Accessibility settings" : "VoiceKey enabled · Accessibility settings");
        if (BuildChannel.SELF_UPDATES) {
            updatePermission.setVisibility(getPackageManager().canRequestPackageInstalls() ? View.GONE : View.VISIBLE);
            confirm.setVisibility(Updates.confirmation(this) == null ? View.GONE : View.VISIBLE);
            updateStatus.setText(Updates.prefs(this).getString("status", "Updates contact the release host. Dictation stays offline."));
        }
        refreshSpeechModels();
    }

    private void refreshSpeechModels() {
        modelPicker.removeCallbacks(refreshModels);
        var active = SpeechModels.active(this);
        String selected = active == null ? "Download a model to use dictation." : active.title() + " · Ready offline";
        String progress = SpeechModels.status();
        boolean busy = !SpeechModels.busy().isEmpty();
        modelStatus.setText(progress.isEmpty() ? selected : selected + "\n" + progress);
        modelPicker.setEnabled(!busy);
        if (busy) modelPicker.postDelayed(refreshModels, 400);
    }

    private void showSpeechModels() {
        var models = SpeechModels.catalog(this);
        var active = SpeechModels.active(this);
        String[] rows = models.stream().map(model -> model.title() + " · " + Math.round(model.bytes() / 1_000_000.0)
                + " MB\n" + model.languages() + (model.equals(active) ? " · Active" : model.installed(this) ? " · Downloaded"
                        : model.hasFiles(this) ? " · Partial download" : ""))
                .toArray(String[]::new);
        new android.app.AlertDialog.Builder(this).setTitle("Offline speech models")
                .setItems(rows, (dialog, index) -> showModel(models.get(index)))
                .setNegativeButton("Close", null).show();
    }

    private void showModel(SpeechModels.Model model) {
        boolean installed = model.installed(this);
        var dialog = new android.app.AlertDialog.Builder(this).setTitle(model.title())
                .setMessage(model.languages() + " · " + Math.round(model.bytes() / 1_000_000.0) + " MB")
                .setNegativeButton("Back", (window, which) -> showSpeechModels());
        if (!installed) {
            dialog.setPositiveButton("Download", (window, which) -> {
                SpeechModels.download(this, model);
                refreshSpeechModels();
            });
        } else if (!model.equals(SpeechModels.active(this))) {
            dialog.setPositiveButton("Use model", (window, which) -> {
                SpeechModels.select(this, model);
                refreshSpeechModels();
            });
        }
        if (model.hasFiles(this)) {
            dialog.setNeutralButton("Remove", (window, which) -> new android.app.AlertDialog.Builder(this)
                    .setTitle("Remove " + model.title() + "?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Remove", (confirmation, action) -> {
                        SpeechModels.remove(this, model);
                        refreshSpeechModels();
                    }).show());
        }
        dialog.show();
    }

    private void dictationSwitch(LinearLayout parent, String title, String key, boolean defaultValue) {
        Switch control = new Switch(this);
        control.setText(title);
        control.setTextColor(TEXT);
        control.setTextSize(15);
        control.setMinHeight(dp(44));
        control.setChecked(DictationText.prefs(this).getBoolean(key, defaultValue));
        control.setOnCheckedChangeListener((view, checked) -> DictationText.prefs(this).edit().putBoolean(key, checked).apply());
        parent.addView(control);
    }

    private void showLearnedWords() {
        var rules = DictationText.rules(this);
        var dialog = new android.app.AlertDialog.Builder(this).setTitle("Learned words")
                .setNegativeButton("Close", null)
                .setPositiveButton("Add replacement", (window, action) -> showReplacementForm());
        if (rules.isEmpty()) {
            dialog.setMessage("Words you choose to learn will appear here.");
        } else {
            String[] pairs = rules.stream().map(DictationText.Rule::label).toArray(String[]::new);
            dialog.setItems(pairs, (list, index) -> {
                var rule = rules.get(index);
                new android.app.AlertDialog.Builder(this).setTitle(rule.spelling()).setMessage(rule.label())
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Forget", (confirm, which) -> {
                            DictationText.forget(this, rule);
                            showLearnedWords();
                        }).show();
            });
        }
        dialog.show();
    }

    private void showReplacementForm() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(24), 0, dp(24), 0);
        EditText heard = replacementField("Heard as");
        EditText spelling = replacementField("Use instead");
        form.addView(heard);
        form.addView(spelling);
        var dialog = new android.app.AlertDialog.Builder(this).setTitle("Add replacement")
                .setMessage("This replaces the whole word or phrase in future dictations.")
                .setView(form).setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
        dialog.setOnShowListener(window -> dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            var rule = DictationText.replacement(heard.getText().toString(), spelling.getText().toString());
            if (rule == null) {
                spelling.setError("Enter different words or phrases, up to four words and 48 characters per entry. Surrounding punctuation is allowed.");
                return;
            }
            DictationText.remember(this, rule);
            dialog.dismiss();
            showLearnedWords();
        }));
        dialog.show();
    }

    private EditText replacementField(String hint) {
        EditText field = new EditText(this);
        field.setSingleLine();
        field.setHint(hint);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        return field;
    }

    private void showNotice() {
        try (var notice = getAssets().open("NOTICE.txt")) {
            new android.app.AlertDialog.Builder(this).setTitle("Model and license")
                    .setMessage(new String(notice.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
                    .setPositiveButton("Close", null).show();
        } catch (java.io.IOException ignored) { }
    }

    private LinearLayout section(String title) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(15), dp(14), dp(15), dp(15));
        card.setBackground(shape(CARD, 17));
        addSpaced(page, card, 15);
        TextView heading = text(title, 20, TEXT, true);
        heading.setPadding(0, 0, 0, dp(7));
        card.addView(heading);
        return card;
    }

    private void addSpaced(LinearLayout parent, View view, int top) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(top);
        parent.addView(view, layout);
    }

    private Button button(LinearLayout parent, String title, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setMinHeight(dp(46));
        button.setTextColor(primary ? BG : TEXT);
        button.setBackgroundTintList(ColorStateList.valueOf(primary ? MINT : 0xff385153));
        button.setOnClickListener(view -> action.run());
        addSpaced(parent, button, 6);
        return button;
    }

    private TextView text(String content, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextColor(color);
        view.setTextSize(size);
        if (bold) view.setTypeface(null, Typeface.BOLD);
        return view;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private int dp(int dp) { return Math.round(dp * getResources().getDisplayMetrics().density); }
}
