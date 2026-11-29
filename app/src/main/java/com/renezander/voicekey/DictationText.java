package com.renezander.voicekey;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class DictationText {
    static final String PROOFREAD = "proofread";
    static final String FILLERS = "removeFillers";
    static final String LEARN = "learnWords";
    private static final String WORD_CHARS = "\\p{L}\\p{M}\\p{N}'’@_-";
    private static final String WORD = "[\\p{L}\\p{M}]+(?:['’\\-][\\p{L}\\p{M}]+)*";
    private static final Pattern TOKEN = Pattern.compile(WORD);
    private static final Pattern EDGE_PUNCTUATION = Pattern.compile("^\\p{P}+|\\p{P}+$");
    private static final Pattern PHRASE = Pattern.compile(WORD + "(?: +" + WORD + "){0,3}");
    private static final Pattern HESITATION = Pattern.compile(
            "u(?:h{1,5}m{0,4}|m{2,5})|er{1,4}m{1,4}|[äö]h{1,5}m{0,4}");
    private static final Set<String> ENGLISH = Set.of("the", "a", "an", "we", "i", "you", "they", "he", "she", "it",
            "could", "should", "would", "don't", "can't", "is", "are", "were", "have", "has",
            "this", "that", "that's", "all", "and", "or", "let's", "please", "hello", "thanks", "for", "with", "my", "your");
    private static final Set<String> GERMAN = Set.of("ich", "du", "der", "die", "das", "den", "dem", "des", "und",
            "oder", "wir", "sie", "es", "ist", "mit", "zu", "ein", "eine", "einen", "für", "um", "kann",
            "können", "möchte", "nicht", "morgen", "bitte", "danke", "jetzt", "dass", "wird", "war", "uhr");

    record Rule(String heard, String spelling) {
        String label() { return heard + " → " + spelling; }
    }

    private record Token(String word, int start, int end) {}

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("dictation", Context.MODE_PRIVATE);
    }

    static void warmProofreading(Context context) {
        if (prefs(context).getBoolean(PROOFREAD, true)) Proofreader.warm(context);
    }

    static String prepare(Context context, String text) {
        SharedPreferences prefs = prefs(context);
        if (prefs.getBoolean(FILLERS, false)) text = withoutFillers(text);
        List<Rule> learned = rules(context);
        if (prefs.getBoolean(PROOFREAD, true)) text = Proofreader.apply(context, text, learned);
        return applyRules(text, learned);
    }

    static int languageBias(String text) {
        int german = 0, english = 0;
        for (Token token : tokens(text)) {
            String word = key(token.word());
            if (GERMAN.contains(word) && !word.equals("um")) german++;
            if (ENGLISH.contains(word)) english++;
            if (word.matches(".*[äöüß].*")) german += 2;
        }
        return Integer.compare(german, english);
    }

    static List<Rule> rules(Context context) {
        List<Rule> rules = new ArrayList<>();
        try {
            JSONArray json = new JSONArray(prefs(context).getString("rules", "[]"));
            for (int i = 0; i < json.length(); i++) {
                JSONObject item = json.optJSONObject(i);
                if (item == null) continue;
                String heard = item.optString("heard");
                String spelling = item.optString("spelling");
                if (validReplacement(heard) && validReplacement(spelling)) rules.add(new Rule(heard, spelling));
            }
        } catch (org.json.JSONException ignored) { }
        return rules;
    }

    static void remember(Context context, Rule rule) {
        List<Rule> current = rules(context);
        current.removeIf(entry -> key(entry.heard()).equals(key(rule.heard())));
        if (current.size() >= 200) current.remove(0);
        current.add(rule);
        save(context, current);
    }

    static void forget(Context context, Rule rule) {
        List<Rule> current = rules(context);
        current.remove(rule);
        save(context, current);
    }

    private static void save(Context context, List<Rule> rules) {
        JSONArray json = new JSONArray();
        for (Rule rule : rules) json.put(new JSONObject(java.util.Map.of("heard", rule.heard(), "spelling", rule.spelling())));
        prefs(context).edit().putString("rules", json.toString()).apply();
    }

    static String applyRules(String text, List<Rule> rules) {
        if (rules.isEmpty() || text.isEmpty()) return text;
        var dictionary = new LinkedHashMap<String, String>();
        rules.stream().sorted(Comparator.comparingInt((Rule rule) -> rule.heard().length()).reversed())
                .forEach(rule -> dictionary.put(key(rule.heard()), rule.spelling()));
        String alternatives = dictionary.keySet().stream().map(Pattern::quote).collect(java.util.stream.Collectors.joining("|"));
        Matcher match = Pattern.compile("(?<![" + WORD_CHARS + "])(?:" + alternatives + ")(?![" + WORD_CHARS + "])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
        StringBuilder result = new StringBuilder();
        while (match.find()) {
            String replacement = dictionary.getOrDefault(key(match.group()), match.group());
            match.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        return match.appendTail(result).toString();
    }

    static Rule correction(String before, String after) {
        List<Token> old = tokens(before);
        List<Token> revised = tokens(after);
        int first = 0;
        while (first < old.size() && first < revised.size() && old.get(first).word().equals(revised.get(first).word())) first++;
        int oldEnd = old.size(), newEnd = revised.size();
        while (oldEnd > first && newEnd > first && old.get(oldEnd - 1).word().equals(revised.get(newEnd - 1).word())) {
            oldEnd--;
            newEnd--;
        }
        if (first == oldEnd || first == newEnd) return null;
        String heard = before.substring(old.get(first).start(), old.get(oldEnd - 1).end());
        String spelling = after.substring(revised.get(first).start(), revised.get(newEnd - 1).end());
        if (!validPhrase(heard) || !validPhrase(spelling)) return null;
        String a = fold(heard), b = fold(spelling);
        if (a.length() < 3 || b.length() < 3) return null;
        boolean singleWord = oldEnd == first + 1 && newEnd == first + 1;
        if (distance(a, b) > Math.max(1, (Math.max(a.length(), b.length()) + 1) / 3)
                && !(singleWord && similarSound(a, b))) return null;
        return new Rule(heard, spelling);
    }

    private static boolean similarSound(String a, String b) {
        String consonants = soundKey(a);
        return consonants.length() >= 3 && consonants.equals(soundKey(b));
    }

    private static String soundKey(String value) {
        return value.replaceAll("[aeiouy]", "").replace('c', 'k');
    }

    static Rule replacement(String heard, String spelling) {
        heard = heard.strip().replaceAll("\\p{Zs}+", " ");
        spelling = spelling.strip().replaceAll("\\p{Zs}+", " ");
        return validReplacement(heard) && validReplacement(spelling) && !heard.equals(spelling)
                ? new Rule(heard, spelling) : null;
    }

    private static boolean validReplacement(String value) {
        return value.length() <= 48 && validPhrase(EDGE_PUNCTUATION.matcher(value).replaceAll(""));
    }

    private static boolean validPhrase(String value) {
        return value.length() <= 48 && PHRASE.matcher(value).matches();
    }

    private static String key(String text) {
        return text.toLowerCase(Locale.ROOT);
    }

    private static String fold(String value) {
        return Normalizer.normalize(key(value), Normalizer.Form.NFD).replaceAll("[^\\p{L}]", "");
    }

    private static int distance(String a, String b) {
        int[] row = new int[b.length() + 1];
        for (int j = 0; j < row.length; j++) row[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int diagonal = row[0];
            row[0] = i;
            for (int j = 1; j < row.length; j++) {
                int above = row[j];
                row[j] = Math.min(Math.min(above + 1, row[j - 1] + 1),
                        diagonal + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                diagonal = above;
            }
        }
        return row[b.length()];
    }

    private static List<Token> tokens(String text) {
        var words = new ArrayList<Token>();
        Matcher matcher = TOKEN.matcher(text);
        while (matcher.find()) words.add(new Token(matcher.group(), matcher.start(), matcher.end()));
        return words;
    }

    static String withoutFillers(String text) {
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) lines[i] = cleanLine(lines[i]);
        return String.join("\n", lines);
    }

    private static String cleanLine(String line) {
        List<Token> words = tokens(line);
        StringBuilder result = new StringBuilder(line);
        for (int i = words.size() - 1; i >= 0; i--) {
            Token token = words.get(i);
            String word = key(token.word());
            if (!HESITATION.matcher(word).matches() && !(word.equals("um") && englishUm(line, words, i))) continue;
            if ((token.start() > 0 && attached(line.charAt(token.start() - 1)))
                    || (token.end() < line.length() && attached(line.charAt(token.end())))) continue;
            int left = token.start(), right = token.end();
            while (left > 0 && Character.isSpaceChar(result.charAt(left - 1))) left--;
            while (right < result.length() && Character.isSpaceChar(result.charAt(right))) right++;
            if (left > 0 && result.charAt(left - 1) == ',') left--;
            boolean sentenceStart = left == 0 || ".!?…".indexOf(result.charAt(left - 1)) >= 0;
            if (right < result.length() && (result.charAt(right) == ','
                    || (sentenceStart && ".!?…".indexOf(result.charAt(right)) >= 0))) {
                while (right < result.length() && ",.!?…".indexOf(result.charAt(right)) >= 0) right++;
                while (right < result.length() && Character.isSpaceChar(result.charAt(right))) right++;
            }
            String separator = left > 0 && right < result.length() && ",.;:!?…)]}".indexOf(result.charAt(right)) < 0
                    && "([{".indexOf(result.charAt(left - 1)) < 0 ? " " : "";
            result.replace(left, right, separator);
            int next = left + separator.length();
            if (sentenceStart && Character.isUpperCase(token.word().charAt(0)) && next < result.length()) {
                result.setCharAt(next, Character.toUpperCase(result.charAt(next)));
            }
        }
        return result.toString();
    }

    private static boolean attached(char ch) {
        return Character.isLetterOrDigit(ch) || "'’@_-".indexOf(ch) >= 0;
    }

    private static boolean englishUm(String line, List<Token> words, int index) {
        int before = words.get(index).start() - 1;
        while (before >= 0 && Character.isSpaceChar(line.charAt(before))) before--;
        if (before >= 0 && Character.isDigit(line.charAt(before))) return false;
        int english = 0;
        for (int i = Math.max(0, index - 5); i <= Math.min(words.size() - 1, index + 5); i++) {
            if (i == index) continue;
            String word = key(words.get(i).word());
            if (GERMAN.contains(word) && !word.equals("um")) return false;
            if (ENGLISH.contains(word)) english++;
        }
        return english > 0;
    }
}
