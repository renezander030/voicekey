package com.renezander.voicekey;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

final class CorrectionObservation {
    static final int FIELD_LIMIT = 3_000;
    private final int prefixLength;
    private final int suffixLength;
    private final byte[] prefixDigest;
    private final byte[] suffixDigest;
    private final String pasted;
    private String seen;
    private long changedAt;
    private boolean evaluated;
    private DictationText.Rule proposal;

    CorrectionObservation(String prefix, String pasted, String suffix, long time) {
        prefixLength = prefix.length();
        suffixLength = suffix.length();
        prefixDigest = digest(prefix);
        suffixDigest = digest(suffix);
        this.pasted = pasted;
        seen = pasted;
        changedAt = time;
    }

    boolean update(String field, long time) {
        if (field.length() > FIELD_LIMIT || field.length() < prefixLength + suffixLength) return false;
        int end = field.length() - suffixLength;
        if (!Arrays.equals(prefixDigest, digest(field.substring(0, prefixLength)))
                || !Arrays.equals(suffixDigest, digest(field.substring(end)))) return false;
        String text = field.substring(prefixLength, end);
        if (!text.equals(seen)) {
            seen = text;
            changedAt = time;
            evaluated = false;
            proposal = null;
        }
        if (!evaluated && time - changedAt >= 1_200) {
            evaluated = true;
            proposal = DictationText.correction(pasted, seen);
        }
        return true;
    }

    DictationText.Rule proposal() { return proposal; }

    private static byte[] digest(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
