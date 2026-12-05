package org.fuin.porelo.msgsluice.filter.detect;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * Measures the shape of a string - whether it reads as a word, an identifier or hex, and how its
 * letters, punctuation and spaces are spread - which is what lets the encoding detector tell a
 * payload from the prose and code around it.
 */
final class EncodedShape {

    private EncodedShape() {}

    /**
     * The words of one and two letters prose is made of; any other piece that short is a fragment.
     */
    private static final Set<String> SHORT_WORDS =
            Set.of(
                    "a", "i", "am", "an", "as", "at", "be", "by", "do", "go", "he", "if", "in",
                    "is", "it", "me", "my", "no", "of", "oh", "ok", "on", "or", "so", "to", "up",
                    "us", "we");

    /**
     * Lower case, capitalized, or capitals up to six: a word in capitals longer than that is rarely
     * prose.
     */
    private static final Pattern WORD_SHAPE = Pattern.compile("[a-z]++|[A-Z][a-z]++|[A-Z]{1,6}+");

    /**
     * A word of prose or a plain number. A word has a word's shape - lower case, capitalized or a
     * few capitals - and a vowel; one of one or two letters must be a common word. A payload's
     * pieces rarely are either.
     */
    static boolean isProse(final String s) {
        if (s.isEmpty()) {
            return false;
        }
        if (s.matches(".*[-_/].*")) {
            return isJoinedWords(s);
        }
        if (s.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return true;
        }
        if (!WORD_SHAPE.matcher(s).matches()) {
            return false;
        }
        if (s.length() <= 2) {
            return SHORT_WORDS.contains(s.toLowerCase(java.util.Locale.ROOT));
        }
        return s.chars().anyMatch(c -> "AEIOUYaeiouy".indexOf(c) >= 0);
    }

    /*
     * A name in capitals and digits with a vowel in it: E2E, A2A, PORELO. The lookahead's star
     * backtracks, since a possessive one takes the vowel too and never matches; the segment is at
     * most 12 characters, so it cannot recurse far.
     */
    private static final Pattern NAME_SEGMENT =
            Pattern.compile("(?=[A-Z0-9]*[AEIOUY])[A-Z0-9]{1,12}+");

    /**
     * Words, numbers and names joined by dashes, underscores or slashes: an identifier, a path, a
     * flag or a fraction - {@code PORELO_E2E_MODEL}, {@code Q4-What-The-Agent-Is-Doing}, {@code
     * api/storage}, {@code -cp}, {@code 1/1}. Measured on 13342 paragraphs agents wrote to each
     * other: these were what tables and command lines put in a row.
     */
    static boolean isJoinedWords(final String s) {
        boolean any = false;
        for (final String segment : s.split("[-_/]++")) {
            if (segment.isEmpty()) {
                continue;
            }
            any = true;
            if (segment.length() > 12
                    || !(WORD.matcher(segment).matches()
                            || NAME_SEGMENT.matcher(segment).matches())) {
                return false;
            }
        }
        return any;
    }

    private static final Pattern WORD =
            Pattern.compile("[A-Z]?[a-z]+[0-9]*|[A-Z]+[0-9]*|[0-9]+[a-z]*");

    /**
     * Words, numbers and acronyms joined by dashes or underscores: a file name or an identifier.
     */
    static boolean isIdentifier(final String run) {
        final String[] segments = run.split("[-_]");
        if (segments.length < 3) {
            return false;
        }
        for (final String segment : segments) {
            if (segment.length() > 12 || !WORD.matcher(segment).matches()) {
                return false;
            }
        }
        return true;
    }

    static double meanLowerRun(final String s) {
        int runs = 0;
        int inRuns = 0;
        boolean inRun = false;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLowerCase(s.charAt(i))) {
                inRuns++;
                if (!inRun) {
                    runs++;
                    inRun = true;
                }
            } else {
                inRun = false;
            }
        }
        return runs == 0 ? 0.0 : (double) inRuns / runs;
    }

    static double letterShare(final String s) {
        final long nonSpace = s.chars().filter(c -> c != ' ').count();
        return nonSpace == 0
                ? 0.0
                : (double) s.chars().filter(Character::isLetter).count() / nonSpace;
    }

    static double meanLetterRun(final String s) {
        int runs = 0;
        int inRuns = 0;
        boolean inRun = false;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetter(s.charAt(i))) {
                inRuns++;
                if (!inRun) {
                    runs++;
                    inRun = true;
                }
            } else {
                inRun = false;
            }
        }
        return runs == 0 ? 0.0 : (double) inRuns / runs;
    }

    static int distinctPunctuation(final String s) {
        return (int)
                s.chars().filter(c -> c != ' ' && !Character.isLetterOrDigit(c)).distinct().count();
    }

    static double spaceShare(final String s) {
        return s.isEmpty() ? 0.0 : (double) s.chars().filter(c -> c == ' ').count() / s.length();
    }

    static boolean isHex(final String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.digit(s.charAt(i), 16) < 0) {
                return false;
            }
        }
        return !s.isEmpty();
    }

    static double punctuationShare(final String s) {
        int punctuation = 0;
        int nonSpace = 0;
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            if (c != ' ') {
                nonSpace++;
                if (!Character.isLetterOrDigit(c)) {
                    punctuation++;
                }
            }
        }
        return nonSpace == 0 ? 0.0 : (double) punctuation / nonSpace;
    }

    static boolean hasBothCases(final String s) {
        return !s.equals(s.toUpperCase(java.util.Locale.ROOT))
                && !s.equals(s.toLowerCase(java.util.Locale.ROOT));
    }
}
