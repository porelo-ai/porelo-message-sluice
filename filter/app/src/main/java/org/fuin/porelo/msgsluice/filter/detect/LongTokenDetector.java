package org.fuin.porelo.msgsluice.filter.detect;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.msgsluice.filter.decision.Severity;
import org.fuin.porelo.msgsluice.filter.decision.Stage;

/**
 * A run no English word could be: characters without whitespace or a separator, longer than {@code
 * maxTokenLength}. Every block of base64, hex or base32 worth sending is one. Issue 005's proof of
 * concept, kept as one rule among several of doc/detectors.md.
 *
 * <p>Measured between separators and on the {@link Masked} text: paths, file names and Markdown
 * links are long without being encoded, and in this repository's own documentation they refused one
 * paragraph in twenty when the whole token was measured. A camelCase name made of words, such as a
 * test method's in an issue text, is not a long token either, up to {@value #MOST_NAME_LENGTH}
 * characters.
 */
public final class LongTokenDetector implements ContentDetector {

    public static final String RULE_ID = "ENCODING/LONG_TOKEN";

    public static final String CATEGORY = "ENCODED_DATA";

    /** The longest common English word is about 30 characters. */
    public static final int DEFAULT_MAX_TOKEN_LENGTH = 35;

    /** The longest camelCase name that is not a long token: test method names reach about 75. */
    static final int MOST_NAME_LENGTH = 100;

    /** The longest word in such a name: "internationalization" has 20 letters. */
    static final int MOST_WORD_LENGTH = 20;

    /**
     * What joins words in a path, a file name, an identifier or a query: a run is measured between
     * them. Base64 and base64url can still be cut short by one of these; the encoding signatures
     * name those.
     */
    private static final String SEPARATORS = "/._-()[]:?&=#,;|$@+~*<>{}'\"`!";

    private final int maxTokenLength;

    public LongTokenDetector(final int maxTokenLength) {
        if (maxTokenLength < 1) {
            throw new IllegalArgumentException(
                    "maxTokenLength must be positive: " + maxTokenLength);
        }
        this.maxTokenLength = maxTokenLength;
    }

    @Override
    public String id() {
        return "builtin/long-token@1";
    }

    @Override
    public Set<String> ruleIds() {
        return Set.of(RULE_ID);
    }

    @Override
    public Set<String> categories() {
        return Set.of(CATEGORY);
    }

    @Override
    public List<DetectorFinding> inspect(final TextUnderCheck under) {
        final Masked masked = Masked.of(under.text());
        final String text = masked.text();
        final List<DetectorFinding> findings = new ArrayList<>();
        for (final int[] token : Tokens.of(text)) {
            int start = token[0];
            for (int i = token[0]; i <= token[1]; i++) {
                if (i == token[1] || SEPARATORS.indexOf(text.charAt(i)) >= 0) {
                    if (i - start > maxTokenLength && !wordsInCamelCase(text, start, i)) {
                        final int[] span = masked.toSource(start, i);
                        findings.add(
                                new DetectorFinding(
                                        RULE_ID,
                                        Stage.TEXT,
                                        Severity.BLOCKING,
                                        CATEGORY,
                                        span[0],
                                        span[1],
                                        "A run of "
                                                + (i - start)
                                                + " characters without whitespace or a "
                                                + "separator. No English word is longer than "
                                                + maxTokenLength
                                                + " characters, and encoded data looks exactly like this."));
                    }
                    start = i + 1;
                }
            }
        }
        return findings;
    }

    /**
     * An identifier such as a test method's name: at most {@value #MOST_NAME_LENGTH} ASCII letters,
     * read as words that each start with a capital but the first, hold a vowel and have at most
     * {@value #MOST_WORD_LENGTH} letters, or a one-letter word (a first, A or I) not beside
     * another. Random encodings break the shape with two capitals in a row, a digit or a sign; a
     * run built to fit it is what doc/detectors.md writes down as a camelCase name's exposure.
     */
    private static boolean wordsInCamelCase(final String text, final int start, final int end) {
        if (end - start < 2 || end - start > MOST_NAME_LENGTH) {
            return false;
        }
        int word = start;
        boolean lastOneLetter = false;
        for (int i = start + 1; i <= end; i++) {
            if (i == end || isAsciiUpper(text.charAt(i))) {
                final boolean oneLetter = i - word == 1;
                if (!aWord(text, word, i, word == start) || oneLetter && lastOneLetter) {
                    return false;
                }
                lastOneLetter = oneLetter;
                word = i;
            }
        }
        return true;
    }

    private static boolean aWord(
            final String text, final int start, final int end, final boolean first) {
        final char head = text.charAt(start);
        if (end - start == 1) {
            return head == 'A' || head == 'I' || first && head == 'a';
        }
        if (end - start > MOST_WORD_LENGTH
                || !(isAsciiUpper(head) || first && isAsciiLower(head))) {
            return false;
        }
        boolean vowel = Tokens.isVowel(head);
        for (int i = start + 1; i < end; i++) {
            final char c = text.charAt(i);
            if (!isAsciiLower(c)) {
                return false;
            }
            vowel |= Tokens.isVowel(c);
        }
        return vowel;
    }

    private static boolean isAsciiUpper(final char c) {
        return c >= 'A' && c <= 'Z';
    }

    private static boolean isAsciiLower(final char c) {
        return c >= 'a' && c <= 'z';
    }
}
