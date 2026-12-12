package com.lagradost.cloudstream3.network;

/**
 * Resource budget for untrusted CS3 JSON responses, before either decoder runs.
 * This is a bounded-input guard, not a replacement for JSON syntax validation.
 */
final class OrbitJsonInputLimits {
    static final int MAX_DOCUMENT_CHARS = 16 * 1024 * 1024;
    static final int MAX_DEPTH = 128;
    static final int MAX_NUMBER_CHARS = 1000;
    static final int MAX_EXPONENT = 1000;

    private OrbitJsonInputLimits() {}

    static void check(String text) {
        if (text.length() > MAX_DOCUMENT_CHARS) {
            throw new IllegalArgumentException("Provider JSON exceeds the document size limit.");
        }
        int depth = 0;
        boolean quoted = false;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') quoted = false;
                continue;
            }
            if (c == '"') {
                quoted = true;
            } else if (c == '[' || c == '{') {
                if (++depth > MAX_DEPTH) {
                    throw new IllegalArgumentException("Provider JSON exceeds the nesting limit.");
                }
            } else if (c == ']' || c == '}') {
                if (depth > 0) depth--;
            } else if (c == '-' || digit(c)) {
                int start = i;
                int exponent = -1;
                while (i + 1 < text.length()) {
                    char next = text.charAt(i + 1);
                    if (!(digit(next) || next == '.' || next == '-' || next == '+'
                            || next == 'e' || next == 'E')) break;
                    i++;
                    if ((next == 'e' || next == 'E') && exponent < 0) exponent = i;
                    if (i - start + 1 > MAX_NUMBER_CHARS) {
                        throw new IllegalArgumentException("Provider JSON exceeds the number length limit.");
                    }
                }
                if (exponent >= 0) checkExponent(text, exponent + 1, i);
            }
        }
    }

    private static void checkExponent(String text, int start, int end) {
        if (start <= end && (text.charAt(start) == '+' || text.charAt(start) == '-')) start++;
        int magnitude = 0;
        for (int i = start; i <= end && digit(text.charAt(i)); i++) {
            magnitude = magnitude * 10 + text.charAt(i) - '0';
            if (magnitude > MAX_EXPONENT) {
                throw new IllegalArgumentException("Provider JSON exceeds the exponent limit.");
            }
        }
    }

    private static boolean digit(char value) {
        return value >= '0' && value <= '9';
    }
}
