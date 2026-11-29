package com.renezander.voicekey;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.app.UiAutomation;
import android.media.AudioManager;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.SurroundingText;
import java.util.function.Supplier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

public final class DeviceCheck extends Instrumentation {
    private boolean uiTest;
    private boolean promptOnly;
    private String latencyMode;
    private boolean rewriteTest;
    private boolean rewriteImeTest;
    private boolean recordRewrite;
    private String downloadModel;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        uiTest = args != null && "true".equals(args.getString("ui"));
        promptOnly = args != null && "true".equals(args.getString("prompt"));
        latencyMode = args == null ? null : args.getString("latency");
        rewriteTest = args != null && "true".equals(args.getString("rewrite"));
        rewriteImeTest = args != null && "ime".equals(args.getString("rewrite"));
        recordRewrite = args != null && "record".equals(args.getString("rewrite"));
        downloadModel = args == null ? null : args.getString("model");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            if (downloadModel != null) {
                verifyModelDownload(result);
                finish(Activity.RESULT_OK, result);
                return;
            }
            if (rewriteTest || rewriteImeTest || recordRewrite) {
                verifySentenceLimit();
                verifyRewrite(result);
                finish(Activity.RESULT_OK, result);
                return;
            }
            if (latencyMode != null) {
                benchmarkLatency(result);
                finish(Activity.RESULT_OK, result);
                return;
            }
            if (promptOnly) {
                verifyEnabledPrompt();
                result.putString("prompt", "Existing learning setting enabled. Direct → Drakt prompt visible with Save and Skip.");
                finish(Activity.RESULT_OK, result);
                return;
            }
            long begin = android.os.SystemClock.elapsedRealtime();
            LocalSpeech.DECODER.submit(() -> {
                LocalSpeech.warm(getTargetContext());
                return null;
            }).get();
            result.putLong("model_init_ms", android.os.SystemClock.elapsedRealtime() - begin);
            String english = decode("en");
            String german = decode("de");
            result.putString("english", english);
            result.putString("german", german);
            expect("Ask not what your country can do for you. Ask what you can do for your country.", english);
            expect("Alles hat ein Ende, nur die Wurst hat zwei.", german);
            expect("Take notes. ", DictationService.formatInsertion("", "here", "Take notes."));
            expect(" Take notes.", DictationService.formatInsertion("Start.", "", "Take notes."));
            expect("Take notes.", DictationService.formatInsertion("Start. ", "", "Take notes."));
            String hash = "a".repeat(64);
            JSONObject manifest = new JSONObject().put("versionCode", 2).put("versionName", "1.0.0")
                    .put("apk", Updates.BASE + "releases/VoiceKey-2.apk").put("sha256", hash)
                    .put("size", 10).put("minSdk", 33);
            Updates.Release.parse(manifest);
            try {
                manifest.put("apk", Updates.BASE + "releases/VoiceKey-3.apk");
                Updates.Release.parse(manifest);
                throw new AssertionError("Mismatched APK path accepted");
            } catch (java.io.IOException expected) { }
            try {
                manifest.put("apk", "https://example.com/VoiceKey-2.apk");
                Updates.Release.parse(manifest);
                throw new AssertionError("Untrusted update host accepted");
            } catch (java.io.IOException expected) { }
            verifyTextCleanup();
            verifySentenceLimit();
            result.putString("checks", "Bilingual speech, filler cleanup, correction boundaries, insertion whitespace, update manifest validation.");
            if (uiTest) {
                verifyOverlay(german);
                result.putString("overlay", "Drag and icon controls, automatic paste, Direct → Drakt learned in native and IME-only fields, password field blocked.");
            }
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("error", android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void verifyRewrite(Bundle result) throws Exception {
        var context = getTargetContext();
        String english = "Would you be able to meet me at the diner on Tuesday at 4 to collect the keys?";
        String german = "Würdest du dich am Dienstag um 16 Uhr am Bahnhof mit mir treffen, damit ich dir die Schlüssel geben kann?";
        if (!rewriteImeTest) {
            long started = android.os.SystemClock.elapsedRealtime();
            String resultEn = LocalRewrite.INFERENCE.submit(() -> new LocalRewrite.Request().run(context, english)).get();
            result.putLong("rewrite_english_ms", android.os.SystemClock.elapsedRealtime() - started);
            result.putString("rewrite_english", resultEn);
            requireRewrite(english, resultEn, "diner", "Tuesday", "4", "keys");
            started = android.os.SystemClock.elapsedRealtime();
            String resultDe = LocalRewrite.INFERENCE.submit(() -> new LocalRewrite.Request().run(context, german)).get();
            result.putLong("rewrite_german_ms", android.os.SystemClock.elapsedRealtime() - started);
            result.putString("rewrite_german", resultDe);
            requireRewrite(german, resultDe, "Dienstag", "16", "Bahnhof", "Schlüssel");
            if (!uiTest && !recordRewrite) return;
        }

        var options = DictationText.prefs(context);
        boolean previous = options.getBoolean(LocalRewrite.ENABLED, false);
        options.edit().putBoolean(LocalRewrite.ENABLED, true).apply();
        try {
            var ui = openFixture();
            String field = rewriteImeTest ? "Keyboard connection editor" : "Dictation destination";
            String original;
            if (rewriteImeTest) {
                press(ui, field);
                int length = viewText(ui, field).length();
                shell(ui, "input keyevent KEYCODE_MOVE_END" + " KEYCODE_DEL".repeat(length));
                shell(ui, "input text " + english.replace(" ", "%s"));
                original = await("synthetic draft entered", () -> {
                    String entered = viewText(ui, field).toString();
                    return entered.equalsIgnoreCase(english) ? entered : null;
                });
            } else {
                replace(await("rewrite test field", () -> find(ui, field)), english);
                original = english;
            }
            waitText(ui, field, original);
            var mic = await("floating microphone", () -> find(ui, "Start dictation"));
            if (mic.isLongClickable()) throw new AssertionError("Rewrite should use the VI button");
            String control = "Rewrite current draft";
            if (recordRewrite) {
                press(ui, "Start dictation");
                requireIcon(ui, "Cancel dictation");
                requireIcon(ui, "Finish and paste");
                control = "Jason-style rewrite";
            }
            requireIcon(ui, control);
            long started = android.os.SystemClock.elapsedRealtime();
            press(ui, control);
            await("rewrite preview", () -> find(ui, "Replace field with rewrite"), recordRewrite ? 12_000 : 3_000);
            long previewTime = android.os.SystemClock.elapsedRealtime() - started;
            if (!recordRewrite && previewTime >= 3_000) throw new AssertionError("VI exceeded three seconds");
            result.putLong("vi_to_preview_ms", previewTime);
            waitText(ui, field, original);
            press(ui, "Replace field with rewrite");
            String applied = await("whole-field replacement", () -> {
                String text = viewText(ui, field).toString();
                return text.equals(original) ? null : text;
            });
            requireRewrite(original, applied, "diner", "Tuesday", "4", "keys");
            result.putString("rewrite_preview", "VI opened a preview. Apply replaced the whole original field.");
        } finally {
            options.edit().putBoolean(LocalRewrite.ENABLED, previous).apply();
        }
    }

    private void verifySentenceLimit() {
        var context = getTargetContext();
        var request = new LocalRewrite.Request();
        expect("One short sentence.", request.run(context, "One short sentence."));
        expect("Can you meet Dr. Wilson? Bring the keys.", request.run(context,
                "Would you be able to meet Dr. Wilson? Bring the keys."));
        expect("", request.run(context, "Meet Dr. Wilson. Bring the keys. Call me tomorrow."));
        expect("", request.run(context, "Komm um 16 Uhr. Bring die Schlüssel mit! Sag Bescheid."));
        expect("I can't make it Tuesday. No rush.", request.run(context,
                "I cannot make it Tuesday. There is no rush."));
    }

    private void verifyModelDownload(Bundle result) throws Exception {
        var context = getTargetContext();
        var model = SpeechModels.catalog(context).stream().filter(item -> item.id().equals(downloadModel))
                .findFirst().orElseThrow();
        var previous = SpeechModels.active(context);
        if (model.installed(context)) throw new AssertionError("Use a model absent from the test device");
        SpeechModels.download(context, model);
        await("model download: " + model.title(), () -> SpeechModels.busy().isEmpty() ? Boolean.TRUE : null, 180_000);
        if (!model.installed(context)) throw new AssertionError(SpeechModels.status());
        SpeechModels.select(context, model);
        if (!model.equals(SpeechModels.active(context))) throw new AssertionError("Wrong active model");
        String english = decode("en");
        if (!english.toLowerCase(java.util.Locale.ROOT).contains("your country")) throw new AssertionError(english);
        result.putString("downloaded_and_transcribed", model.title() + " → " + english);
        if (model.language().isEmpty()) {
            String german = decode("de");
            if (!german.toLowerCase(java.util.Locale.ROOT).contains("wurst")) throw new AssertionError(german);
            result.putString("german", german);
        }
        SpeechModels.remove(context, model);
        await("model removal", () -> SpeechModels.busy().isEmpty() ? Boolean.TRUE : null, 10_000);
        if (model.installed(context) || model.equals(SpeechModels.active(context))) {
            throw new AssertionError("Removed model is still available");
        }
        if (previous != null && !previous.equals(SpeechModels.active(context))) {
            throw new AssertionError("Previous model was not restored");
        }
        result.putString("removal", SpeechModels.status());
    }

    private static void requireRewrite(String source, String result, String... facts) {
        if (result.isBlank() || result.equals(source)) throw new AssertionError("Expected a rewritten draft");
        String folded = result.toLowerCase(java.util.Locale.ROOT);
        for (String fact : facts) if (!folded.contains(fact.toLowerCase(java.util.Locale.ROOT))) {
            throw new AssertionError("Rewrite lost " + fact);
        }
        if (source.endsWith("?") && !result.contains("?")) throw new AssertionError("Rewrite lost the question");
    }

    private void benchmarkLatency(Bundle result) throws Exception {
        String sample = "Ich ergänze den Betref und verbinde Drakt mit dem Mac.";
        var rules = java.util.List.<DictationText.Rule>of();
        var context = getTargetContext();
        if ("overlap".equals(latencyMode)) {
            LocalSpeech.prepareForDictation(context);
            Thread.sleep(3_000);
            long start = System.nanoTime();
            String english = decode("en");
            long correctionStart = System.nanoTime();
            String corrected = Proofreader.apply(context, sample, rules);
            long done = System.nanoTime();
            result.putLong("decode_and_correct_after_three_seconds_ms", (done - start) / 1_000_000);
            result.putLong("preloaded_proofreading_us", (done - correctionStart) / 1_000);
            expect("Ask not what your country can do for you. Ask what you can do for your country.", english);
            expect("Ich ergänze den Betreff und verbinde Drakt mit dem Mac.", corrected);
            return;
        }
        long start = System.nanoTime();
        String corrected = Proofreader.apply(context, sample, rules);
        result.putLong("proofreading_first_us", (System.nanoTime() - start) / 1_000);
        expect("Ich ergänze den Betreff und verbinde Drakt mit dem Mac.", corrected);
        String paragraph = (sample + " ").repeat(15).strip();
        for (int i = 0; i < 20; i++) Proofreader.apply(context, paragraph, rules);
        long[] times = new long[31];
        for (int i = 0; i < times.length; i++) {
            start = System.nanoTime();
            Proofreader.apply(context, paragraph, rules);
            times[i] = (System.nanoTime() - start) / 1_000;
        }
        java.util.Arrays.sort(times);
        result.putLong("proofreading_paragraph_median_us", times[times.length / 2]);
        start = System.nanoTime();
        decode("en");
        result.putLong("english_first_decode_ms", (System.nanoTime() - start) / 1_000_000);
        start = System.nanoTime();
        decode("en");
        result.putLong("english_warm_decode_ms", (System.nanoTime() - start) / 1_000_000);
    }

    private UiAutomation openFixture() throws Exception {
        UiAutomation ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        var info = ui.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        ui.setServiceInfo(info);
        // Starting instrumentation stops the target process and can mark the existing service as crashed.
        reconnect(ui, otherServices(ui));
        shell(ui, "am start -f 0x10008000 -n com.renezander.voicekey.tests/com.renezander.voicekey.FixtureActivity");
        await("focused test activity", () -> ui.getWindows().stream()
                .filter(window -> window.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
                        && window.isFocused())
                .anyMatch(window -> {
                    var root = window.getRoot();
                    return root != null && getContext().getPackageName().contentEquals(root.getPackageName());
                }) ? Boolean.TRUE : null);
        return ui;
    }

    private void verifyEnabledPrompt() throws Exception {
        if (!DictationText.prefs(getTargetContext()).getBoolean(DictationText.LEARN, false)) {
            throw new AssertionError("Learning is disabled on this device");
        }
        UiAutomation ui = openFixture();
        DictationService service = await("VoiceKey service", () -> DictationService.current);
        var editor = DictationService.class.getDeclaredMethod("editor");
        editor.setAccessible(true);
        var target = focusEditor(ui, service, editor, "Dictation destination");
        var field = await("test input", () -> find(ui, "Dictation destination"));
        replace(field, "");
        waitText(ui, "Dictation destination", "");
        deliverDecoded(service, target, "Direct", false);
        waitText(ui, "Dictation destination", "Direct");
        replace(await("test input", () -> find(ui, "Dictation destination")), "Drakt");
        requireCorrectionPrompt(ui);
        press(ui, "Skip correction");
        await("prompt dismissed", () -> find(ui, "Save correction") == null ? Boolean.TRUE : null);
        waitText(ui, "Dictation destination", "Drakt");
    }

    private void verifyOverlay(String transcript) throws Exception {
        UiAutomation ui = openFixture();
        Rect mic = await("floating microphone", () -> bounds(ui, "Start dictation"));
        requireButtonColor(ui, mic, 0xff0c66e4);
        Rect display = new Rect();
        ui.getWindows().stream().filter(window -> window.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
                && window.isFocused()).findFirst().orElseThrow().getBoundsInScreen(display);
        int dragX = display.left + display.width() / 3;
        if (Math.abs(mic.centerX() - dragX) < display.width() / 8) dragX += display.width() / 3;
        int dragY = display.top + display.height() / 4;
        shell(ui, "input swipe " + mic.centerX() + " " + mic.centerY() + " " + dragX + " " + dragY + " 400");
        final int destinationX = dragX;
        Rect moved = await("button at the drop point", () -> {
            Rect current = bounds(ui, "Start dictation");
            return current != null && near(current, destinationX, dragY) ? current : null;
        });
        if (find(ui, "Finish and paste") != null) throw new AssertionError("Dragging started a recording");
        reconnect(ui, otherServices(ui));
        await("saved button location after service restart", () -> {
            Rect current = bounds(ui, "Start dictation");
            return current != null && near(current, moved.centerX(), moved.centerY()) ? current : null;
        });

        shell(ui, "input tap " + moved.centerX() + " " + moved.centerY());
        requireIcon(ui, "Finish and paste");
        requireIcon(ui, "Cancel dictation");
        Rect finish = bounds(ui, "Finish and paste");
        Rect cancel = bounds(ui, "Cancel dictation");
        requireButtonColor(ui, finish, 0xff0c66e4);
        requireButtonColor(ui, cancel, 0xfff1f2f4);
        if (ui.takeScreenshot().getPixel((cancel.right + finish.left) / 2, cancel.centerY()) == 0xff172226) {
            throw new AssertionError("Dark panel still visible between the floating buttons");
        }
        await("active microphone", () -> {
            var audio = getTargetContext().getSystemService(AudioManager.class);
            return audio.getActiveRecordingConfigurations().stream().anyMatch(config -> !config.isClientSilenced())
                    ? Boolean.TRUE : null;
        });
        press(ui, "Cancel dictation");
        await("original text", () -> "Before after".contentEquals(viewText(ui, "Dictation destination")) ? Boolean.TRUE : null);

        DictationService service = await("Accessibility service", () -> DictationService.current);
        // Inject the decoded fixture so this checks paste without depending on acoustic audio routing.
        var editor = DictationService.class.getDeclaredMethod("editor");
        editor.setAccessible(true);
        var original = new java.util.concurrent.atomic.AtomicReference<Object>();
        runOnMainSync(() -> {
            try {
                original.set(editor.invoke(service));
            } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
        });
        if (original.get() == null) throw new AssertionError("Original editor has no input focus");
        deliverDecoded(service, original.get(), transcript);
        await("automatic insertion", () -> ("Before " + transcript + " after").contentEquals(viewText(ui, "Dictation destination"))
                ? Boolean.TRUE : null);
        if (find(ui, "Retry paste") != null) throw new AssertionError("Successful finish asked for another tap");

        focusEditor(ui, service, editor, "Alternate destination");
        deliverDecoded(service, original.get(), transcript);
        try {
            requireIcon(ui, "Retry paste");
        } catch (AssertionError error) {
            throw new AssertionError("Wrong-field guard: destination “" + viewText(ui, "Dictation destination")
                    + "”, alternate “" + viewText(ui, "Alternate destination") + "”", error);
        }
        expect("Other field", viewText(ui, "Alternate destination").toString());
        press(ui, "Cancel dictation");
        verifyLearning(ui, service, editor);
        Object keyboardEditor = focusEditor(ui, service, editor, "Keyboard connection editor");
        deliverDecoded(service, keyboardEditor, "Dictated locally.");
        await("keyboard connection paste", () -> viewText(ui, "Keyboard connection editor").toString().contains("Dictated locally.")
                ? Boolean.TRUE : null);
        verifyKeyboardLearning(ui, service, editor);
        press(ui, "Private password");
        Thread.sleep(800);
        if (find(ui, "Start dictation") != null) throw new AssertionError("Password field must hide dictation");
    }

    private void verifyTextCleanup() {
        expect("We should meet tomorrow.", DictationText.withoutFillers("Um, we should, uh, meet tomorrow."));
        expect("That's all.", DictationText.withoutFillers("That's, um, all."));
        expect("Ich möchte um acht gehen.", DictationText.withoutFillers("Ähm, ich möchte um acht gehen."));
        expect("Um genau zu sein, er kommt um acht.", DictationText.withoutFillers("Um genau zu sein, er kommt um acht."));
        expect("A 10 um layer is fine.", DictationText.withoutFillers("A 10 um layer is fine."));
        expect("", DictationText.withoutFillers("Ähm."));
        expect("Betreff", Proofreader.apply(getTargetContext(), "betref", java.util.List.of()));
        expect("Ich ergänze den Betreff.", Proofreader.apply(getTargetContext(), "Ich ergänze den Betref.", java.util.List.of()));
        expect("I will receive it.", Proofreader.apply(getTargetContext(), "I will recieve it.", java.util.List.of()));
        expect("Um acht Uhr ist der Betreff klar.", Proofreader.apply(getTargetContext(),
                "Um acht Uhr ist der Betreff klar.", java.util.List.of()));
        expect("betref", Proofreader.apply(getTargetContext(), "betref", java.util.List.of(new DictationText.Rule("betref", "Betref Lab"))));

        var rule = DictationText.correction("We use Git hub today.", "We use GitHub today.");
        if (rule == null) throw new AssertionError("Expected GitHub correction");
        expect("Git hub → GitHub", rule.label());
        expect("Use GitHub or git hubby", DictationText.applyRules("Use git hub or git hubby", java.util.List.of(rule)));
        if (DictationText.correction("Git hub", "Git hub today") != null) throw new AssertionError("Typed continuation learned");
        var name = DictationText.correction("We use Direct today.", "We use Drakt today.");
        if (name == null) throw new AssertionError("Expected the Drakt sound-alike to be offered");
        expect("Direct → Drakt", name.label());
        expect("Drakt, directly, indirect.", DictationText.applyRules("Direct, directly, indirect.", java.util.List.of(name)));
        if (DictationText.correction("Direct", "Screen") != null) throw new AssertionError("Unrelated copy edit learned");
        var manual = DictationText.replacement(" direct ", " Drakt ");
        if (manual == null) throw new AssertionError("Expected a valid manual replacement");
        expect("direct → Drakt", manual.label());
        var punctuated = DictationText.replacement("Direct.", "Drakt");
        if (punctuated == null) throw new AssertionError("Manual form must accept surrounding punctuation");
        expect("Direct. → Drakt", punctuated.label());
        expect("Drakt", DictationText.applyRules("Direct.", java.util.List.of(punctuated)));
        expect("Direct", DictationText.applyRules("Direct", java.util.List.of(punctuated)));
        if (DictationText.replacement(".", "Drakt") != null) throw new AssertionError("Punctuation alone accepted as a word");
        DictationText.remember(getTargetContext(), punctuated);
        try {
            if (!DictationText.rules(getTargetContext()).contains(punctuated)) throw new AssertionError("Punctuated rule lost after save");
            expect("Drakt", DictationText.prepare(getTargetContext(), "Direct."));
        } finally {
            DictationText.forget(getTargetContext(), punctuated);
        }


        var range = new CorrectionObservation("Earlier ", "Git hub", " after", 0);
        if (!range.update("Earlier GitHub after", 100) || range.proposal() != null
                || !range.update("Earlier GitHub after", 1301) || range.proposal() == null
                || range.update("Outside GitHub after", 1400)) {
            throw new AssertionError("Correction should settle in the inserted range only");
        }
        var composeSnapshot = new SurroundingText("Drakt", 5, 5, -1);
        var composeRange = new CorrectionObservation("", "Direct.", "", 0);
        if (!DictationService.usableCorrectionSnapshot(composeSnapshot)
                || !composeRange.update(composeSnapshot.getText().toString(), 100)
                || !composeRange.update(composeSnapshot.getText().toString(), 1301)
                || !new DictationText.Rule("Direct", "Drakt").equals(composeRange.proposal())
                || DictationService.usableCorrectionSnapshot(new SurroundingText("Drakt", 5, 5, 42))) {
            throw new AssertionError("Compose snapshots with unknown offsets should support correction learning");
        }
    }

    private void verifyLearning(UiAutomation ui, DictationService service, java.lang.reflect.Method editor) throws Exception {
        var options = DictationText.prefs(getTargetContext());
        boolean before = options.getBoolean(DictationText.LEARN, false);
        boolean filler = options.getBoolean(DictationText.FILLERS, false);
        var sample = new DictationText.Rule("Direct", "Drakt");
        options.edit().putBoolean(DictationText.LEARN, true).putBoolean(DictationText.FILLERS, true).apply();
        try {
            focusEditor(ui, service, editor, "Dictation destination");
            var field = await("first field focus", () -> find(ui, "Dictation destination"));
            replace(field, "");
            waitText(ui, "Dictation destination", "");
            Object target = await("first editor", () -> focusedEditor(service, editor));
            deliverDecoded(service, target, "Um, we use Direct today.");
            waitText(ui, "Dictation destination", "We use Direct today.");
            replace(await("first editor", () -> find(ui, "Dictation destination")), "We use Drakt today.");
            requireCorrectionPrompt(ui);
            if (DictationText.rules(getTargetContext()).contains(sample)) throw new AssertionError("Rule saved before confirmation");
            press(ui, "Save correction");
            await("approved local rule", () -> DictationText.rules(getTargetContext()).contains(sample) ? Boolean.TRUE : null);
            options.edit().putBoolean(DictationText.LEARN, false).apply();
            field = await("dictation destination", () -> find(ui, "Dictation destination"));
            replace(field, "");
            waitText(ui, "Dictation destination", "");
            deliverDecoded(service, await("first editor", () -> focusedEditor(service, editor)), "Check direct again.");
            waitText(ui, "Dictation destination", "Check Drakt again.");
        } finally {
            DictationText.forget(getTargetContext(), sample);
            options.edit().putBoolean(DictationText.LEARN, before).putBoolean(DictationText.FILLERS, filler).apply();
        }
    }

    private void verifyKeyboardLearning(UiAutomation ui, DictationService service, java.lang.reflect.Method editor) throws Exception {
        var options = DictationText.prefs(getTargetContext());
        boolean before = options.getBoolean(DictationText.LEARN, false);
        var sample = new DictationText.Rule("Direct", "Drakt");
        options.edit().putBoolean(DictationText.LEARN, true).apply();
        try {
            String label = "Keyboard connection editor";
            focusEditor(ui, service, editor, label);
            shell(ui, "input keyevent KEYCODE_MOVE_END");
            String prefix = viewText(ui, label).toString() + " ";
            deliverDecoded(service, await("keyboard editor", () -> focusedEditor(service, editor)), "Direct");
            waitText(ui, label, prefix + "Direct");
            shell(ui, "input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL");
            shell(ui, "input text Drakt");
            waitText(ui, label, prefix + "Drakt");
            requireCorrectionPrompt(ui);
            press(ui, "Save correction");
            await("approved keyboard correction", () -> DictationText.rules(getTargetContext()).contains(sample) ? Boolean.TRUE : null);
        } finally {
            DictationText.forget(getTargetContext(), sample);
            options.edit().putBoolean(DictationText.LEARN, before).apply();
        }
    }

    private void requireCorrectionPrompt(UiAutomation ui) throws Exception {
        var save = await("Save correction button", () -> find(ui, "Save correction"));
        expect("Save", save.getText().toString());
        var skip = await("Skip correction button", () -> find(ui, "Skip correction"));
        expect("Skip", skip.getText().toString());
        Rect bounds = new Rect();
        save.getBoundsInScreen(bounds);
        if (!save.isVisibleToUser() || bounds.isEmpty()) throw new AssertionError("Correction modal is off screen");
    }

    private void waitText(UiAutomation ui, String label, String expected) throws Exception {
        try {
            await(label + " text", () -> expected.contentEquals(viewText(ui, label)) ? Boolean.TRUE : null);
        } catch (AssertionError timeout) {
            throw new AssertionError(label + " expected “" + expected + "”, observed “" + viewText(ui, label) + "”", timeout);
        }
    }

    private Object focusEditor(UiAutomation ui, DictationService service, java.lang.reflect.Method editor, String label)
            throws Exception {
        press(ui, label);
        return await("focused " + label, () -> {
            Object target = focusedEditor(service, editor);
            if (target == null) return null;
            try {
                var access = target.getClass().getDeclaredMethod("node");
                access.setAccessible(true);
                AccessibilityNodeInfo node = (AccessibilityNodeInfo) access.invoke(target);
                return node != null && label.contentEquals(node.getContentDescription()) ? target : null;
            } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
        });
    }

    private Object focusedEditor(DictationService service, java.lang.reflect.Method editor) {
        var result = new java.util.concurrent.atomic.AtomicReference<Object>();
        runOnMainSync(() -> {
            try { result.set(editor.invoke(service)); }
            catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
        });
        return result.get();
    }

    private static void replace(AccessibilityNodeInfo node, String text) {
        Bundle value = new Bundle();
        value.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value)) throw new AssertionError("Fixture text input failed");
    }

    private String otherServices(UiAutomation ui) throws Exception {
        String activated = shell(ui, "settings get secure enabled_accessibility_services").strip();
        return java.util.Arrays.stream(activated.split(":"))
                .filter(entry -> !entry.isBlank() && !entry.equals("null") && !entry.startsWith("com.renezander.voicekey/"))
                .collect(java.util.stream.Collectors.joining(":"));
    }

    private void reconnect(UiAutomation ui, String otherServices) throws Exception {
        shell(ui, "settings put secure enabled_accessibility_services " + (otherServices.isEmpty() ? "\"\"" : otherServices));
        Thread.sleep(400);
        shell(ui, "settings put secure enabled_accessibility_services "
                + (otherServices.isEmpty() ? "" : otherServices + ":") + "com.renezander.voicekey/.DictationService");
        shell(ui, "settings put secure accessibility_enabled 1");
        await("bound Accessibility service", () -> DictationService.current);
    }

    private static Rect bounds(UiAutomation ui, String label) {
        var node = find(ui, label);
        if (node == null) return null;
        Rect result = new Rect();
        node.getBoundsInScreen(result);
        return result;
    }

    private static boolean near(Rect rect, int x, int y) {
        return Math.abs(rect.centerX() - x) <= 12 && Math.abs(rect.centerY() - y) <= 12;
    }

    private void requireIcon(UiAutomation ui, String label) throws Exception {
        var node = await(label, () -> find(ui, label));
        expect("android.widget.ImageButton", node.getClassName().toString());
        if (node.getText() != null) throw new AssertionError(label + " contains a visible text label");
    }

    private static void requireButtonColor(UiAutomation ui, Rect button, int color) {
        var screen = ui.takeScreenshot();
        if (screen == null || button == null
                || screen.getPixel(button.centerX(), button.top + button.height() / 8) != color) {
            throw new AssertionError("Unexpected floating button color " + Integer.toHexString(color));
        }
    }

    private void deliverDecoded(DictationService service, Object original, String transcript) throws Exception {
        deliverDecoded(service, original, transcript, true);
    }

    private void deliverDecoded(DictationService service, Object original, String transcript, boolean prepare) throws Exception {
        var paste = DictationService.class.getDeclaredMethod("pasteWhenReady", long.class, String.class, long.class);
        var target = DictationService.class.getDeclaredField("target");
        var state = DictationService.class.getDeclaredField("state");
        var token = DictationService.class.getDeclaredField("recording");
        for (var access : new java.lang.reflect.AccessibleObject[]{paste, target, state, token}) access.setAccessible(true);
        runOnMainSync(() -> {
            try {
                target.set(service, original);
                state.set(service, java.lang.Enum.valueOf(state.getType().asSubclass(Enum.class), "DECODING"));
                paste.invoke(service, token.getLong(service), prepare ? DictationText.prepare(getTargetContext(), transcript) : transcript,
                        android.os.SystemClock.uptimeMillis());
            } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
        });
    }

    private static String shell(UiAutomation ui, String command) throws Exception {
        try (var in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void press(UiAutomation ui, String label) throws Exception {
        AccessibilityNodeInfo node = await(label, () -> find(ui, label));
        if (!node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) throw new AssertionError("Could not click " + label);
    }

    private static CharSequence viewText(UiAutomation ui, String label) {
        var node = find(ui, label);
        return node == null || node.getText() == null ? "" : node.getText();
    }

    private static AccessibilityNodeInfo find(UiAutomation ui, String label) {
        for (var window : ui.getWindows()) {
            AccessibilityNodeInfo match = find(window.getRoot(), label);
            if (match != null) return match;
        }
        return null;
    }

    private static AccessibilityNodeInfo find(AccessibilityNodeInfo node, String label) {
        if (node == null) return null;
        if (label.equals(node.getContentDescription())) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo match = find(node.getChild(i), label);
            if (match != null) return match;
        }
        return null;
    }

    private static <T> T await(String label, Supplier<T> probe) throws InterruptedException {
        return await(label, probe, 8_000);
    }

    private static <T> T await(String label, Supplier<T> probe, int timeout) throws InterruptedException {
        long end = android.os.SystemClock.elapsedRealtime() + timeout;
        while (android.os.SystemClock.elapsedRealtime() < end) {
            T value = probe.get();
            if (value != null) return value;
            Thread.sleep(150);
        }
        throw new AssertionError("Timed out waiting for " + label);
    }

    private String decode(String language) throws Exception {
        float[] audio;
        try (var input = getContext().getAssets().open(language + ".wav")) {
            ByteBuffer wave = ByteBuffer.wrap(input.readAllBytes()).order(ByteOrder.LITTLE_ENDIAN);
            wave.position(12);
            while (wave.remaining() >= 8) {
                byte[] id = new byte[4];
                wave.get(id);
                int size = wave.getInt();
                if (new String(id, StandardCharsets.US_ASCII).equals("data")) {
                    audio = new float[size / 2];
                    for (int i = 0; i < audio.length; i++) audio[i] = wave.getShort() / 32768f;
                    return LocalSpeech.DECODER.submit(() -> LocalSpeech.transcribe(getTargetContext(), audio)).get();
                }
                wave.position(wave.position() + size + (size & 1));
            }
        }
        throw new AssertionError("Missing PCM data in " + language + " fixture");
    }

    private static void expect(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + " got " + actual);
    }
}
