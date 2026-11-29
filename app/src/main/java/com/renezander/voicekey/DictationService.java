package com.renezander.voicekey;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.InputMethod;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageButton;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.SurroundingText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

public final class DictationService extends AccessibilityService {
    private enum State { IDLE, STARTING, LISTENING, DECODING, REVIEW, REWRITING, REWRITE_PREVIEW }
    private static final int PRIMARY_BUTTON = 0xff0c66e4;
    static DictationService current;
    private final Handler main = new Handler(Looper.getMainLooper());
    private State state = State.IDLE;
    private WindowManager windows;
    private LinearLayout panel;
    private WindowManager.LayoutParams layout;
    private SharedPreferences placement;
    private float horizontal;
    private float vertical;
    private boolean dragging;
    private MicrophoneActivity microphone;
    private LocalSpeech.Capture capture;
    private Editor target;
    private long inputSession;
    private Editor observedEditor;
    private CorrectionObservation correction;
    private DictationText.Rule proposedRule;
    private long correctionDeadline;
    private final Runnable readCorrection = this::readCorrection;
    private long recording;
    private String transcript = "";
    private String message = "";
    private LocalRewrite.Request rewrite;
    private String rewriteSource;
    private boolean rewriteApplying;
    private boolean rewriteOnFinish;
    private final Runnable reconcile = this::syncOverlay;

    @Override protected void onServiceConnected() {
        current = this;
        windows = getSystemService(WindowManager.class);
        placement = getSharedPreferences("overlay", MODE_PRIVATE);
        horizontal = placement.getFloat("horizontal", 1f);
        vertical = placement.getFloat("vertical", 1f);
        syncOverlay();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getPackageName() != null && event.getPackageName().toString().equals(getPackageName())
                && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return;
        main.removeCallbacks(reconcile);
        main.postDelayed(reconcile, 65);
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        syncOverlay();
    }

    @Override public void onInterrupt() {
        stopWatching();
        clear();
        detach();
    }

    @Override public void onDestroy() {
        if (current == this) current = null;
        main.removeCallbacksAndMessages(null);
        stopWatching();
        clear();
        detach();
        LocalSpeech.DECODER.execute(LocalSpeech::unload);
        super.onDestroy();
    }

    @Override public InputMethod onCreateInputMethod() {
        return new InputMethod(this) {
            @Override public void onStartInput(EditorInfo info, boolean restarting) {
                if (!restarting) inputSession++;
                main.post(reconcile);
            }

            @Override public void onFinishInput() {
                main.post(reconcile);
            }
        };
    }

    private record Editor(AccessibilityNodeInfo node, int window, String app, long session,
                          InputMethod.AccessibilityInputConnection connection, boolean canSetText, boolean canLearn) {
        boolean sameField(Editor other) {
            if (other == null || window != other.window || !app.equals(other.app)) return false;
            if (node != null && other.node != null) return node.equals(other.node);
            return node == null && other.node == null && session == other.session;
        }
    }

    private Editor editor() {
        if (getSystemService(android.app.KeyguardManager.class).isDeviceLocked()) return null;
        AccessibilityNodeInfo root = null;
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && window.isFocused()) {
                root = window.getRoot();
                break;
            }
        }
        if (root == null) root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) return null;
        String app = root.getPackageName().toString();
        AccessibilityNodeInfo node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (node != null && (!node.refresh() || !node.isFocused())) node = null;
        if (node != null && (node.isPassword() || !node.isEnabled() || passwordType(node.getInputType())
                || (android.os.Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive()))) return null;

        InputMethod method = getInputMethod();
        EditorInfo info = method == null || !method.getCurrentInputStarted() ? null : method.getCurrentInputEditorInfo();
        boolean inputMatches = info != null && app.equals(info.packageName) && info.inputType != 0;
        if (inputMatches && passwordType(info.inputType)) return null;
        InputMethod.AccessibilityInputConnection connection = inputMatches ? method.getCurrentInputConnection() : null;
        boolean canSet = node != null && node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
        if (!canSet && connection == null) return null;
        boolean canLearn = !inputMatches || (info.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0;
        if (node != null && !canSet && !node.isEditable() && node.getInputType() == 0
                && !"android.widget.EditText".contentEquals(node.getClassName() == null ? "" : node.getClassName())) node = null;
        return new Editor(node, root.getWindowId(), app, inputSession, connection, canSet, canLearn);
    }

    private static boolean passwordType(int inputType) {
        int kind = inputType & android.text.InputType.TYPE_MASK_CLASS;
        int variation = inputType & android.text.InputType.TYPE_MASK_VARIATION;
        return (kind == android.text.InputType.TYPE_CLASS_TEXT && (variation == 0x80 || variation == 0x90 || variation == 0xe0))
                || (kind == android.text.InputType.TYPE_CLASS_NUMBER && variation == 0x10);
    }

    private void syncOverlay() {
        if (windows == null) return;
        if (getSystemService(android.app.KeyguardManager.class).isDeviceLocked()) {
            stopWatching();
            if (state != State.IDLE) clear();
            detach();
            return;
        }
        if (rewrite != null && (!LocalRewrite.enabled(this) || !target.sameField(editor()))) {
            clear();
            render();
        }
        if (state == State.IDLE) {
            Editor focused = editor();
            if (focused == null || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                stopWatching();
                detach();
                return;
            }
            if (observedEditor != null && !focused.sameField(observedEditor) && stopWatching()) render();
        }
        if (panel == null) {
            panel = new LinearLayout(this);
            panel.setOrientation(LinearLayout.VERTICAL);
            layout = new WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            layout.gravity = Gravity.TOP | Gravity.LEFT;
            // Use display coordinates for both the overlay and touch gestures.
            layout.setFitInsetsTypes(0);
            layout.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            layout.setTitle("VoiceKey dictation");
            render();
            windows.addView(panel, layout);
        } else if (!dragging) {
            position();
        }
    }

    private Rect safeArea() {
        var metrics = windows.getCurrentWindowMetrics();
        var bars = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        return new Rect(bars.left + dp(14), bars.top + dp(18),
                metrics.getBounds().width() - bars.right - dp(14),
                metrics.getBounds().height() - bars.bottom - dp(18));
    }

    private Rect areaAboveKeyboard(Rect safe) {
        Rect available = new Rect(safe);
        Rect display = windows.getCurrentWindowMetrics().getBounds();
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            Rect keyboard = new Rect();
            window.getBoundsInScreen(keyboard);
            if (keyboard.height() > dp(90) && keyboard.bottom >= display.bottom - dp(70)) {
                available.bottom = Math.max(safe.top, Math.min(safe.bottom, keyboard.top - display.top - dp(12)));
            }
        }
        return available;
    }

    private void position() {
        Rect safe = safeArea();
        Rect available = areaAboveKeyboard(safe);
        int size = dp(54);
        panel.measure(View.MeasureSpec.makeMeasureSpec(available.width(), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(available.height(), View.MeasureSpec.AT_MOST));
        int width = state == State.IDLE ? panel.getMeasuredWidth() : size;
        int x = safe.left + Math.round(horizontal * Math.max(0, safe.width() - width));
        int y = safe.top + Math.round(vertical * Math.max(0, safe.height() - size));
        if ((state == State.IDLE && proposedRule != null) || state == State.REWRITE_PREVIEW) {
            x = available.centerX() - panel.getMeasuredWidth() / 2;
            y = available.centerY() - panel.getMeasuredHeight() / 2;
        }
        place(available, x, y, panel.getMeasuredWidth(), panel.getMeasuredHeight());
    }

    private void place(Rect area, int x, int y, int width, int height) {
        int left = Math.max(area.left, Math.min(x, area.right - width));
        int top = Math.max(area.top, Math.min(y, area.bottom - height));
        if (layout.x == left && layout.y == top) return;
        layout.x = left;
        layout.y = top;
        if (panel.isAttachedToWindow()) windows.updateViewLayout(panel, layout);
    }

    private void savePosition(Rect safe, int width, int height) {
        horizontal = (float) (layout.x - safe.left) / Math.max(1, safe.width() - width);
        vertical = (float) (layout.y - safe.top) / Math.max(1, safe.height() - height);
        placement.edit().putFloat("horizontal", horizontal).putFloat("vertical", vertical).apply();
    }

    private final class MicDrag implements View.OnTouchListener {
        private final int slop = ViewConfiguration.get(DictationService.this).getScaledTouchSlop();
        private float downX;
        private float downY;
        private int left;
        private int top;
        private Rect dragArea;
        private boolean cancelled;

        @Override public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    downX = event.getRawX();
                    downY = event.getRawY();
                    left = layout.x;
                    top = layout.y;
                    dragArea = areaAboveKeyboard(safeArea());
                    cancelled = false;
                    view.setPressed(true);
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (!cancelled) move(event);
                }
                case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                    cancelled = true;
                    dragging = false;
                    view.setPressed(false);
                    position();
                }
                case MotionEvent.ACTION_UP -> {
                    view.setPressed(false);
                    if (!cancelled) {
                        move(event);
                        if (dragging) {
                            Rect safe = safeArea();
                            place(areaAboveKeyboard(safe), layout.x, layout.y, panel.getWidth(), panel.getHeight());
                            savePosition(safe, panel.getWidth(), panel.getHeight());
                        } else {
                            view.performClick();
                        }
                    }
                    dragging = false;
                }
                default -> { }
            }
            return true;
        }

        private void move(MotionEvent event) {
            float dx = event.getRawX() - downX;
            float dy = event.getRawY() - downY;
            if (!dragging && Math.hypot(dx, dy) <= slop) return;
            dragging = true;
            place(dragArea, left + Math.round(dx), top + Math.round(dy), panel.getWidth(), panel.getHeight());
        }
    }

    private void detach() {
        dragging = false;
        if (panel != null) {
            windows.removeViewImmediate(panel);
            panel = null;
        }
    }

    private void begin() {
        target = editor();
        if (target == null || state != State.IDLE) return;
        if (SpeechModels.active(this) == null) {
            android.widget.Toast.makeText(this, "Download a speech model in VoiceKey first.",
                    android.widget.Toast.LENGTH_SHORT).show();
            target = null;
            return;
        }
        if (!Updates.beginDictation()) return;
        stopWatching();
        long token = ++recording;
        state = State.STARTING;
        render();
        startActivity(new Intent(this, MicrophoneActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra("recording", token));
        main.postDelayed(() -> {
            if (recording == token && state == State.STARTING) failed("Could not open the microphone");
        }, 3500);
    }

    boolean startMicrophone(MicrophoneActivity activity, long token) {
        if (token != recording || state != State.STARTING) return false;
        state = State.LISTENING;
        microphone = activity;
        final LocalSpeech.Capture session = new LocalSpeech.Capture();
        capture = session;
        render();
        new Thread(() -> {
            try {
                float[] audio = session.read();
                main.post(() -> captured(token, audio));
            } catch (Exception error) {
                android.util.Log.w("VoiceKey", "Microphone unavailable", error);
                main.post(() -> { if (recording == token) failed("Microphone unavailable"); });
            }
        }, "VoiceKey microphone").start();
        LocalSpeech.prepareForDictation(this);
        return true;
    }

    void microphoneHidden(MicrophoneActivity activity, long token) {
        if (microphone == activity && token == recording && state == State.LISTENING) cancel();
    }

    private void stop() {
        if (state != State.LISTENING) return;
        state = State.DECODING;
        capture.stop(false);
        render();
    }

    private void stopForRewrite() {
        if (state != State.LISTENING || !LocalRewrite.enabled(this)) return;
        rewriteOnFinish = true;
        stop();
    }

    private void rewriteDraft() {
        if (state != State.IDLE || !LocalRewrite.enabled(this)) return;
        Editor field = editor();
        if (field == null || !field.canLearn() || !Updates.beginDictation()) return;
        stopWatching();
        target = field;
        state = State.DECODING;
        rewriteWhenReady(++recording, "", SystemClock.uptimeMillis());
    }

    private void captured(long token, float[] audio) {
        if (token != recording) return;
        closeMicrophone();
        capture = null;
        state = State.DECODING;
        render();
        if (audio.length == 0) {
            completeDictation(token, "", "", "No speech captured");
            return;
        }
        LocalSpeech.DECODER.execute(() -> {
            try {
                String decoded = LocalSpeech.transcribe(this, audio);
                String text = DictationText.prepare(this, decoded);
                main.post(() -> completeDictation(token, decoded, text, "No speech recognized"));
            } catch (Exception | LinkageError error) {
                android.util.Log.e("VoiceKey", "Local recognition failed", error);
                main.post(() -> { if (recording == token) failed("Local model unavailable"); });
            } finally {
                java.util.Arrays.fill(audio, 0);
            }
        });
    }

    private void completeDictation(long token, String decoded, String text, String noSpeechMessage) {
        if (recording != token || state != State.DECODING) return;
        long deadline = SystemClock.uptimeMillis() + 650;
        if (rewriteOnFinish) {
            rewriteWhenReady(token, text, deadline);
        } else if (text.isBlank()) {
            failed(decoded.isBlank() ? noSpeechMessage : "Only filler sounds detected");
        } else {
            pasteWhenReady(token, text, deadline);
        }
    }

    private void failed(String text) {
        cancel();
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void closeMicrophone() {
        MicrophoneActivity activity = microphone;
        microphone = null;
        if (activity != null) activity.finish();
    }

    private void clear() {
        ++recording;
        state = State.IDLE;
        if (capture != null) capture.stop(true);
        capture = null;
        closeMicrophone();
        target = null;
        transcript = "";
        message = "";
        if (rewrite != null) rewrite.cancel();
        rewrite = null;
        rewriteSource = null;
        rewriteApplying = false;
        rewriteOnFinish = false;
        Updates.endDictation();
    }

    private void cancel() {
        clear();
        render();
        syncOverlay();
        Updates.tryInstallStaged(this);
    }

    private void pasteWhenReady(long token, String text, long deadline) {
        if (recording != token || state != State.DECODING) return;
        if (paste(text)) {
            cancel();
        } else if (SystemClock.uptimeMillis() < deadline) {
            main.postDelayed(() -> pasteWhenReady(token, text, deadline), 80);
        } else {
            transcript = text;
            message = "Return to the original field to paste.";
            state = State.REVIEW;
            render();
        }
    }

    private boolean paste(String text) {
        Editor focused = editor();
        return focused != null && focused.sameField(target) && insert(focused, text);
    }

    private void retryPaste() {
        if (paste(transcript)) cancel();
    }

    private record Selection(String text, int start, int end) {
        static Selection of(CharSequence text, int start, int end) {
            if (text == null || start < 0 || end < 0 || start > text.length() || end > text.length()) return null;
            return new Selection(text.toString(), Math.min(start, end), Math.max(start, end));
        }
    }

    static boolean usableCorrectionSnapshot(SurroundingText snapshot) {
        // Some Compose input connections report an unknown absolute offset (-1).
        // Learning compares the text around the insertion and uses selection indices local to the snapshot.
        return snapshot != null && snapshot.getOffset() <= 0
                && snapshot.getText().length() <= CorrectionObservation.FIELD_LIMIT;
    }

    private Selection selection(Editor field) {
        if (field.node() == null) return null;
        AccessibilityNodeInfo node = field.node();
        CharSequence value = node.getText();
        if (node.isShowingHintText() || (value != null && value.length() == 0)) return new Selection("", 0, 0);
        if (value == null && field.canSetText()) return new Selection("", 0, 0);
        return Selection.of(value, node.getTextSelectionStart(), node.getTextSelectionEnd());
    }

    private boolean insert(Editor field, String transcript) {
        Selection selected = field.canSetText() ? selection(field) : null;
        if (selected != null) {
            String before = selected.text().substring(0, selected.start());
            String after = selected.text().substring(selected.end());
            String insertion = formatInsertion(before, after, transcript);
            Bundle value = new Bundle();
            value.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, before + insertion + after);
            if (field.node().performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value)) {
                Bundle cursor = new Bundle();
                int position = before.length() + insertion.length();
                cursor.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, position);
                cursor.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, position);
                field.node().performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, cursor);
                watchInsertion(field, before, insertion, after);
                return true;
            }
        }
        var connection = field.connection();
        if (connection == null) return false;
        boolean learn = learningEnabled(field);
        Selection context = selection(field);
        boolean canObserve = context != null;
        if (context == null) {
            int span = learn ? CorrectionObservation.FIELD_LIMIT + 1 : 2;
            var surrounding = connection.getSurroundingText(span, span, 0);
            if (surrounding != null) {
                context = Selection.of(surrounding.getText(), surrounding.getSelectionStart(), surrounding.getSelectionEnd());
                canObserve = usableCorrectionSnapshot(surrounding);
            }
        }
        if (context == null) {
            connection.commitText(transcript, 1, null);
            return true;
        }
        String before = context.text().substring(0, context.start());
        String after = context.text().substring(context.end());
        String insertion = formatInsertion(before, after, transcript);
        connection.commitText(insertion, 1, null);
        if (learn && canObserve) watchInsertion(field, before, insertion, after);
        return true;
    }

    private boolean learningEnabled(Editor field) {
        return field.canLearn() && DictationText.prefs(this).getBoolean(DictationText.LEARN, false);
    }

    private void watchInsertion(Editor field, String before, String insertion, String after) {
        if (!learningEnabled(field) || before.length() + insertion.length() + after.length() > CorrectionObservation.FIELD_LIMIT) return;
        stopWatching();
        long now = SystemClock.uptimeMillis();
        observedEditor = field;
        correction = new CorrectionObservation(before, insertion, after, now);
        correctionDeadline = now + 25_000;
        main.postDelayed(readCorrection, 500);
    }

    private void readCorrection() {
        Editor field = editor();
        long now = SystemClock.uptimeMillis();
        if (field == null || !field.sameField(observedEditor) || !learningEnabled(field) || now > correctionDeadline) {
            if (stopWatching()) render();
            return;
        }
        String fieldText = fieldText(field);
        if (fieldText == null || !correction.update(fieldText, now)) {
            if (stopWatching()) render();
            return;
        }
        DictationText.Rule currentRule = correction.proposal();
        if (!java.util.Objects.equals(currentRule, proposedRule)) {
            proposedRule = currentRule;
            render();
        }
        main.postDelayed(readCorrection, 500);
    }

    private String fieldText(Editor field) {
        if (field.node() != null) {
            if (field.node().isShowingHintText()) return "";
            if (field.node().getText() != null) return field.node().getText().toString();
        }
        if (field.connection() == null) return null;
        int limit = CorrectionObservation.FIELD_LIMIT + 1;
        var surrounding = field.connection().getSurroundingText(limit, limit, 0);
        return usableCorrectionSnapshot(surrounding) ? surrounding.getText().toString() : null;
    }

    private void rewriteWhenReady(long token, String dictated, long deadline) {
        if (recording != token || state != State.DECODING) return;
        Editor field = editor();
        if (field == null || !field.sameField(target)) {
            if (SystemClock.uptimeMillis() < deadline) {
                main.postDelayed(() -> rewriteWhenReady(token, dictated, deadline), 80);
            } else {
                rewriteUnavailable(dictated, "Return to the original field to paste.");
            }
            return;
        }
        if (!field.canLearn() || !LocalRewrite.enabled(this)) {
            rewriteUnavailable(dictated, "Rewrite is unavailable in this field.");
            return;
        }
        Selection selected = selection(field);
        if (selected == null && field.connection() != null) {
            int span = LocalRewrite.FIELD_LIMIT + 1;
            var surrounding = field.connection().getSurroundingText(span, span, 0);
            if (usableCorrectionSnapshot(surrounding)) {
                selected = Selection.of(surrounding.getText(), surrounding.getSelectionStart(), surrounding.getSelectionEnd());
            }
        }
        String original = selected == null ? fieldText(field) : selected.text();
        if (original == null) {
            rewriteUnavailable(dictated, "The full draft could not be read.");
            return;
        }
        String source = original;
        if (!dictated.isBlank()) {
            String before = selected == null ? original : original.substring(0, selected.start());
            String after = selected == null ? "" : original.substring(selected.end());
            source = before + formatInsertion(before, after, dictated) + after;
        }
        if (source.isBlank() || original.length() > LocalRewrite.FIELD_LIMIT || source.length() > LocalRewrite.FIELD_LIMIT) {
            rewriteUnavailable(dictated, source.isBlank() ? "There is no text to rewrite." : "The draft is too long to rewrite.");
            return;
        }
        startRewrite(original, source, dictated);
    }

    private void rewriteUnavailable(String dictated, String reason) {
        if (dictated.isBlank()) {
            failed(reason);
            return;
        }
        if (rewrite != null) rewrite.cancel();
        rewrite = null;
        rewriteSource = null;
        transcript = dictated;
        message = reason;
        state = State.REVIEW;
        render();
    }

    private void startRewrite(String original, String source, String dictated) {
        rewriteSource = original;
        LocalRewrite.Request request = new LocalRewrite.Request();
        rewrite = request;
        state = State.REWRITING;
        render();
        LocalRewrite.INFERENCE.execute(() -> {
            String result;
            try {
                result = request.run(this, source);
            } catch (RuntimeException | LinkageError error) {
                result = "";
            }
            String revised = result;
            main.post(() -> {
                if (rewrite != request) return;
                if (currentRewriteEditor() == null) {
                    rewriteUnavailable(dictated, "The original text field changed.");
                } else if (revised.isBlank()) {
                    rewriteUnavailable(dictated, "VI works with one or two sentences. Shorten the draft and retry.");
                } else if (revised.equals(source.strip())) {
                    rewriteUnavailable(dictated, "No VI wording changes for this draft.");
                } else {
                    transcript = revised;
                    state = State.REWRITE_PREVIEW;
                    render();
                }
            });
        });
    }

    private Editor currentRewriteEditor() {
        Editor current = editor();
        return current != null && current.canLearn() && current.sameField(target)
                && LocalRewrite.enabled(this) && rewriteSource.equals(fieldText(current)) ? current : null;
    }

    private void applyRewrite() {
        if (state != State.REWRITE_PREVIEW || rewriteApplying) return;
        Editor field = currentRewriteEditor();
        if (field == null) {
            failed("The original text field changed.");
            return;
        }
        if (field.canSetText()) {
            Bundle value = new Bundle();
            value.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, transcript);
            if (field.node().performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value)) {
                cancel();
                return;
            }
        }
        if (field.connection() == null) {
            failed("This field does not allow text replacement.");
            return;
        }
        rewriteApplying = true;
        field.connection().setSelection(0, rewriteSource.length());
        long deadline = SystemClock.uptimeMillis() + 320;
        var request = rewrite;
        main.post(() -> replaceSelectedRewrite(request, deadline));
    }

    private void replaceSelectedRewrite(LocalRewrite.Request request, long deadline) {
        if (rewrite != request) return;
        Editor field = editor();
        if (field == null || !field.canLearn() || !field.sameField(target) || field.connection() == null
                || !LocalRewrite.enabled(this)) {
            failed("The original text field changed.");
            return;
        }
        var selected = field.connection().getSurroundingText(1, 1, 0);
        if (usableCorrectionSnapshot(selected) && selected.getSelectionStart() == 0
                && selected.getSelectionEnd() == rewriteSource.length()
                && rewriteSource.contentEquals(selected.getText())) {
            field.connection().commitText(transcript, 1, null);
            cancel();
        } else if (SystemClock.uptimeMillis() < deadline) {
            main.postDelayed(() -> replaceSelectedRewrite(request, deadline), 40);
        } else {
            failed("The full draft could not be selected.");
        }
    }

    private boolean stopWatching() {
        boolean hadProposal = proposedRule != null;
        main.removeCallbacks(readCorrection);
        observedEditor = null;
        correction = null;
        proposedRule = null;
        return hadProposal;
    }

    private void resolveCorrection(boolean remember) {
        if (remember) {
            Editor field = editor();
            if (field != null && field.sameField(observedEditor) && learningEnabled(field)
                    && SystemClock.uptimeMillis() <= correctionDeadline && proposedRule != null) {
                String latest = fieldText(field);
                if (latest != null && correction.update(latest, SystemClock.uptimeMillis())
                        && proposedRule.equals(correction.proposal())) DictationText.remember(this, proposedRule);
            }
        }
        stopWatching();
        render();
    }

    static String formatInsertion(String before, String after, String transcript) {
        boolean prefix = !before.isEmpty() && !Character.isWhitespace(before.codePointBefore(before.length()))
                && "([{«„/".indexOf(before.codePointBefore(before.length())) < 0
                && ",.;:!?)]}".indexOf(transcript.codePointAt(0)) < 0;
        boolean suffix = !after.isEmpty() && Character.isLetterOrDigit(after.codePointAt(0))
                && !Character.isWhitespace(transcript.codePointBefore(transcript.length()));
        return (prefix ? " " : "") + transcript + (suffix ? " " : "");
    }

    private void render() {
        if (panel == null) return;
        panel.removeAllViews();
        panel.setAccessibilityPaneTitle(null);
        if (state == State.REWRITE_PREVIEW) {
            renderRewrite();
            return;
        }
        if (state == State.IDLE) {
            if (proposedRule != null) {
                renderCorrection();
                return;
            }
            panel.setBackground(null);
            panel.setPadding(0, 0, 0, 0);
            panel.setElevation(dp(6));
            ImageButton mic = icon(R.drawable.mic, "Start dictation", PRIMARY_BUTTON, Color.WHITE, this::begin);
            mic.setOnTouchListener(new MicDrag());
            if (LocalRewrite.enabled(this)) {
                var row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                var rewriteSize = new LinearLayout.LayoutParams(dp(48), dp(48));
                rewriteSize.setMarginEnd(dp(6));
                row.addView(icon(R.drawable.vi, "Rewrite current draft", 0xfff1f2f4, 0xff172b4d,
                        this::rewriteDraft), rewriteSize);
                row.addView(mic, dp(54), dp(54));
                panel.addView(row);
            } else {
                panel.addView(mic, dp(54), dp(54));
            }
            position();
            return;
        }
        boolean retry = state == State.REVIEW;
        int padding = retry ? dp(14) : 0;
        panel.setBackground(retry ? shape(0xff172226, 25) : null);
        panel.setPadding(padding, padding, padding, padding);
        panel.setElevation(retry ? dp(10) : 0);
        if (retry) {
            panel.addView(label(message, 14, 0xffffce98), dp(226), -2);
            TextView text = label(transcript, 16, Color.WHITE);
            ScrollView scroll = new ScrollView(this);
            scroll.addView(text);
            scroll.setPadding(0, dp(7), 0, dp(8));
            text.measure(View.MeasureSpec.makeMeasureSpec(dp(226), View.MeasureSpec.EXACTLY), 0);
            panel.addView(scroll, dp(226), Math.min(dp(132), text.getMeasuredHeight() + dp(15)));
        }
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        buttons.addView(icon(R.drawable.cancel, state == State.REWRITING ? "Cancel rewrite" : "Cancel dictation",
                0xfff1f2f4, 0xff172b4d, this::cancel),
                dp(48), dp(48));
        if (state == State.LISTENING || retry) {
            ImageButton next = retry
                    ? icon(R.drawable.finish, "Retry paste", PRIMARY_BUTTON, Color.WHITE, this::retryPaste)
                    : icon(R.drawable.finish, "Finish and paste", PRIMARY_BUTTON, Color.WHITE, this::stop);
            var size = new LinearLayout.LayoutParams(dp(48), dp(48));
            size.setMarginStart(dp(6));
            buttons.addView(next, size);
            if (state == State.LISTENING && target.canLearn() && LocalRewrite.enabled(this)) {
                var rewriteSize = new LinearLayout.LayoutParams(dp(48), dp(48));
                rewriteSize.setMarginStart(dp(6));
                buttons.addView(icon(R.drawable.vi, "Jason-style rewrite", 0xfff1f2f4, 0xff172b4d,
                        this::stopForRewrite), rewriteSize);
            }
        } else {
            ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
            progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(0xff72f0d1));
            progress.setContentDescription(switch (state) {
                case STARTING -> "Opening microphone";
                case REWRITING -> "Rewriting on device";
                default -> "Transcribing on device";
            });
            var size = new LinearLayout.LayoutParams(dp(22), dp(22));
            size.setMarginStart(dp(12));
            size.setMarginEnd(dp(12));
            buttons.addView(progress, size);
        }
        panel.addView(buttons, retry ? dp(226) : -2, -2);
        position();
    }

    private void renderRewrite() {
        int width = dp(248);
        panel.setAccessibilityPaneTitle("Jason-style rewrite");
        panel.setBackground(shape(0xff172226, 14));
        panel.setPadding(dp(14), dp(12), dp(14), dp(12));
        panel.setElevation(dp(10));
        panel.addView(label("Jason-style rewrite", 18, Color.WHITE), width, -2);
        TextView preview = label(transcript, 16, Color.WHITE);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(preview);
        scroll.setPadding(0, dp(8), 0, dp(8));
        preview.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0);
        panel.addView(scroll, width, Math.min(dp(176), preview.getMeasuredHeight() + dp(16)));
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END);
        buttons.addView(icon(R.drawable.cancel, "Cancel rewrite", 0xfff1f2f4, 0xff172b4d, this::cancel), dp(48), dp(48));
        var apply = new LinearLayout.LayoutParams(dp(48), dp(48));
        apply.setMarginStart(dp(6));
        buttons.addView(icon(R.drawable.finish, "Replace field with rewrite", PRIMARY_BUTTON, Color.WHITE, this::applyRewrite), apply);
        panel.addView(buttons, width, -2);
        position();
    }

    private void renderCorrection() {
        int width = dp(248);
        panel.setBackground(shape(0xff172226, 23));
        panel.setPadding(dp(16), dp(14), dp(16), dp(12));
        panel.setElevation(dp(12));
        panel.setAccessibilityPaneTitle("Save correction?");
        TextView title = label("Save correction?", 18, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        panel.addView(title, width, -2);
        TextView pair = label(proposedRule.label(), 17, 0xff8cf6dc);
        pair.setPadding(0, dp(7), 0, dp(13));
        panel.addView(pair, width, -2);

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.END);
        actions.addView(correctionButton("Skip", false), dp(84), dp(46));
        var save = new LinearLayout.LayoutParams(dp(84), dp(46));
        save.setMarginStart(dp(8));
        actions.addView(correctionButton("Save", true), save);
        panel.addView(actions, width, -2);
        position();
    }

    private Button correctionButton(String text, boolean remember) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setContentDescription(remember ? "Save correction" : "Skip correction");
        button.setTextColor(remember ? 0xff132324 : Color.WHITE);
        button.setBackground(shape(remember ? 0xff72f0d1 : 0xff2c3e42, 23));
        button.setOnClickListener(view -> resolveCorrection(remember));
        return button;
    }

    private ImageButton icon(int drawable, String description, int fill, int ink, Runnable click) {
        ImageButton button = new ImageButton(this);
        button.setImageResource(drawable);
        button.setColorFilter(ink);
        button.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        button.setBackground(shape(fill, 6));
        button.setContentDescription(description);
        button.setOnClickListener(view -> click.run());
        return button;
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(dp(radius));
        drawable.setColor(color);
        return drawable;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
