package com.renezander.voicekey;

import android.content.Context;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Proofreader {
    private static final int LOWER = 1;
    private static final int TITLE = 2;
    static final int ENGLISH = -1;
    static final int GERMAN = 1;
    private static final Pattern WORD = Pattern.compile(
            "(?<![\\p{L}\\p{M}\\p{N}@_.:/-])[\\p{L}][\\p{L}\\p{M}]{3,}(?![\\p{L}\\p{M}\\p{N}@_/-]|\\.[\\p{L}\\p{N}]|://)");
    private static final Pattern ARTICLE = Pattern.compile(
            "(?iu)(?:^|[^\\p{L}])(?:der|die|das|den|dem|des|ein|eine|einen|einem|einer|eines|mein|meinen|deinen|unseren) +$");
    private static volatile Proofreader instance;
    private final Lexicon german;
    private final Lexicon english;

    private Proofreader(Context context) throws IOException {
        german = new Lexicon(context, "proofread-de.txt");
        english = new Lexicon(context, "proofread-en.txt");
    }

    private static synchronized Proofreader load(Context context) throws IOException {
        if (instance == null) instance = new Proofreader(context);
        return instance;
    }

    private static Proofreader ready(Context context) {
        Proofreader proofreader = instance;
        if (proofreader != null) return proofreader;
        try {
            return load(context);
        } catch (IOException error) {
            android.util.Log.w("VoiceKey", "Proofreading word lists unavailable", error);
            return null;
        }
    }

    static void warm(Context context) {
        ready(context);
    }

    static String apply(Context context, String text, List<DictationText.Rule> dictionary) {
        if (text.isBlank()) return text;
        Proofreader proofreader = ready(context);
        if (proofreader == null) return text;
        var protectedWords = new HashSet<String>();
        for (var rule : dictionary) {
            Matcher words = WORD.matcher(rule.heard());
            while (words.find()) protectedWords.add(key(words.group()));
        }
        return proofreader.correct(text, protectedWords);
    }

    private String correct(String text, Set<String> protectedWords) {
        StringBuilder result = new StringBuilder();
        Matcher matcher = WORD.matcher(text);
        int language = DictationText.languageBias(text);
        while (matcher.find()) {
            String raw = matcher.group();
            String word = key(raw);
            if (word.length() > 32 || protectedWords.contains(word) || raw.equals(raw.toUpperCase(Locale.ROOT))) continue;
            int de = german.lookup(word);
            int en = english.lookup(word);
            boolean title = Character.isUpperCase(raw.codePointAt(0));
            boolean article = ARTICLE.matcher(text.substring(Math.max(0, matcher.start() - 20), matcher.start())).find();
            boolean singleWord = text.substring(0, matcher.start()).isBlank()
                    && text.substring(matcher.end()).matches("[ .!?]*");
            String replacement = word;
            if (de == 0 && en == 0) {
                // Mid-sentence capitals in English are often proper names.
                if (language == ENGLISH && title && matcher.start() > 0) continue;
                replacement = uniqueNearMatch(word, language);
                if (replacement == null) continue;
                de = german.lookup(replacement);
                en = english.lookup(replacement);
            } else if (language != GERMAN || !article || (de & TITLE) == 0 || (de & LOWER) != 0 || en != 0) {
                continue;
            }
            boolean germanSpelling = de != 0 && (language == GERMAN || en == 0);
            boolean capital = title || (germanSpelling && (de & TITLE) != 0
                    && (article || singleWord || (de & LOWER) == 0));
            if (capital) replacement = Character.toUpperCase(replacement.charAt(0)) + replacement.substring(1);
            if (!replacement.equals(raw)) matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        return matcher.appendTail(result).toString();
    }

    private String uniqueNearMatch(String word, int language) {
        var candidates = new HashSet<String>();
        for (int i = 0; i < word.length(); i++) {
            char ch = word.charAt(i);
            offer(word.substring(0, i) + ch + word.substring(i), language, candidates);
            if (i + 1 < word.length()) {
                char next = word.charAt(i + 1);
                String end = word.substring(i + 2);
                if (ch == next) {
                    offer(word.substring(0, i) + ch + end, language, candidates);
                } else {
                    offer(word.substring(0, i) + next + ch + end, language, candidates);
                }
            }
            if (candidates.size() > 1) return null;
        }
        return candidates.size() == 1 ? candidates.iterator().next() : null;
    }

    private void offer(String word, int language, Set<String> candidates) {
        if ((language != ENGLISH && german.lookup(word) != 0) || (language != GERMAN && english.lookup(word) != 0))
            candidates.add(word);
    }

    private static String key(String token) {
        return Normalizer.normalize(token.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
    }

    private static final class Lexicon {
        private final byte[] data;
        private final int[] offsets;

        Lexicon(Context context, String asset) throws IOException {
            try (var stream = context.getAssets().open(asset)) { data = stream.readAllBytes(); }
            int count = 0;
            for (byte value : data) if (value == '\n') count++;
            offsets = new int[count + 1];
            int row = 1;
            for (int i = 0; i < data.length; i++) if (data[i] == '\n') offsets[row++] = i + 1;
        }

        int lookup(String spelling) {
            byte[] key = spelling.getBytes(StandardCharsets.UTF_8);
            int low = 0, high = offsets.length - 2;
            while (low <= high) {
                int index = (low + high) >>> 1;
                int start = offsets[index] + 1;
                int size = offsets[index + 1] - 1 - start;
                int compare = java.util.Arrays.compareUnsigned(data, start, start + size, key, 0, key.length);
                if (compare == 0) return data[start - 1] - '0';
                if (compare < 0) low = index + 1;
                else high = index - 1;
            }
            return 0;
        }
    }
}
