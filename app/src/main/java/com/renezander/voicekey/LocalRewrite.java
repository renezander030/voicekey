package com.renezander.voicekey;

import android.content.Context;
import android.icu.text.BreakIterator;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class LocalRewrite {
    static final String ENABLED = "jasonRewrite";
    static final int FIELD_LIMIT = 2_000;
    static final ExecutorService INFERENCE = Executors.newSingleThreadExecutor();
    private static final Pattern TITLE = Pattern.compile("(?iu)\\b(?:dr|mr|mrs|ms|prof)\\.$");
    private static final List<String> INLINE = List.of("at your earliest convenience", "when you have a chance",
            "at the moment", "in the meantime", "in order to", "in the event that", "get in touch with me",
            "zum jetzigen zeitpunkt", "in der zwischenzeit", "für den fall, dass");
    private static List<Phrase> phrases;

    private record Phrase(String language, Pattern match, String replace) { }

    static boolean enabled(Context context) {
        return DictationText.prefs(context).getBoolean(ENABLED, false);
    }

    private static synchronized List<Phrase> phrases(Context context) {
        if (phrases != null) return phrases;
        var rules = new ArrayList<Phrase>();
        try (var reader = new BufferedReader(new InputStreamReader(
                context.getAssets().open("vi-phrases.tsv"), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] values = line.split("\t", -1);
                String start = INLINE.contains(values[1]) ? "(?<![\\p{L}\\p{N}])" : "^";
                var match = Pattern.compile(start + Pattern.quote(values[1]) + "(?![\\p{L}\\p{N}])",
                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
                rules.add(new Phrase(values[0], match, values.length > 2 ? values[2] : ""));
            }
            return phrases = List.copyOf(rules);
        } catch (IOException error) {
            throw new IllegalStateException("VI phrase list is unavailable", error);
        }
    }

    static List<String> sentences(String text, int language) {
        var iterator = BreakIterator.getSentenceInstance(language == Proofreader.GERMAN ? Locale.GERMAN : Locale.ENGLISH);
        iterator.setText(text);
        var sentences = new ArrayList<String>();
        int start = 0;
        for (int end = iterator.next(); end != BreakIterator.DONE; end = iterator.next()) {
            String sentence = text.substring(start, end).strip();
            if (end < text.length() && TITLE.matcher(sentence).find()) continue;
            if (!sentence.isEmpty()) sentences.add(sentence);
            start = end;
        }
        return sentences;
    }

    private static String changeSentence(List<Phrase> rules, String sentence) {
        String text = sentence;
        String language = null;
        for (Phrase phrase : rules) {
            if (language != null && !language.equals(phrase.language())) continue;
            Matcher match = phrase.match().matcher(text);
            if (!match.find()) continue;
            var replacement = phrase.replace();
            if (replacement.isEmpty() && match.end() >= text.length() - 1) continue;
            if (replacement.isEmpty() && !Character.isWhitespace(text.charAt(match.end()))) continue;
            if (match.start() > 0 && !replacement.isEmpty()) {
                replacement = Character.toLowerCase(replacement.charAt(0)) + replacement.substring(1);
            }
            text = match.replaceFirst(Matcher.quoteReplacement(replacement)).strip();
            language = phrase.language();
        }
        if (text.isEmpty() || text.equals(sentence)) return sentence;
        int initial = text.codePointAt(0);
        return new String(Character.toChars(Character.toTitleCase(initial))) + text.substring(Character.charCount(initial));
    }

    static final class Request {
        private volatile boolean cancelled;

        void cancel() { cancelled = true; }

        String run(Context context, String source) {
            if (cancelled || source.length() > FIELD_LIMIT) return "";
            if (source.contains("\n") || source.contains("\r")) return "";
            var input = sentences(source, DictationText.languageBias(source) > 0 ? Proofreader.GERMAN : Proofreader.ENGLISH);
            if (input.isEmpty() || input.size() > 2) return "";
            List<Phrase> rules = phrases(context);
            var output = new ArrayList<String>(input.size());
            for (String sentence : input) {
                if (cancelled) return "";
                output.add(changeSentence(rules, sentence));
            }
            return String.join(" ", output);
        }
    }
}
