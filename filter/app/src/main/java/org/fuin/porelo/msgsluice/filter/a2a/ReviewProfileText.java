package org.fuin.porelo.msgsluice.filter.a2a;

import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.regex.Pattern;

/** How review profile 2 reads a text: instants, blanks, hidden characters, paths, SARIF escapes. */
final class ReviewProfileText {

    /** One segment of a repository-relative path: unreserved bytes, everything else encoded. */
    private static final Pattern SEGMENT = Pattern.compile("(?:[A-Za-z0-9._~-]|%[0-9A-F]{2})++");

    /** An instant in UTC as RFC 3339 writes it, in whole seconds. */
    private static final Pattern CREATED_AT =
            Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z");

    private ReviewProfileText() {}

    /**
     * Whether the text is the profile's instant: whole seconds, UTC, a real calendar date, no hour
     * 24 and no second 60.
     */
    static boolean instant(final String text) {
        // java.time reads hour 24 as the next day and second 60 as a leap second; the
        // profile admits neither.
        if (!CREATED_AT.matcher(text).matches()
                || text.startsWith("24", 11)
                || text.startsWith("60", 17)) {
            return false;
        }
        try {
            DateTimeFormatter.ISO_INSTANT.withResolverStyle(ResolverStyle.STRICT).parse(text);
            return true;
        } catch (final DateTimeParseException e) {
            return false;
        }
    }

    /**
     * Whether a text holds nothing but white space, as the schema's ECMAScript {@code \\S} reads
     * it.
     */
    static boolean blank(final String text) {
        return text.codePoints()
                .allMatch(
                        cp ->
                                Character.isWhitespace(cp)
                                        || Character.isSpaceChar(cp)
                                        || cp == 0xFEFF);
    }

    /** Whether a text holds a character that hides or reorders what a reader sees. */
    static boolean forbidden(final String text) {
        for (int i = 0; i < text.length(); ) {
            final char c = text.charAt(i);
            if (Character.isLowSurrogate(c)
                    || (Character.isHighSurrogate(c)
                            && (i + 1 >= text.length()
                                    || !Character.isLowSurrogate(text.charAt(i + 1))))) {
                return true;
            }
            final int cp = text.codePointAt(i);
            final int type = Character.getType(cp);
            if (type == Character.FORMAT
                    || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR
                    || (type == Character.CONTROL && cp != '\n' && cp != '\t')
                    || variationSelector(cp)) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    private static boolean variationSelector(final int cp) {
        return (cp >= 0xFE00 && cp <= 0xFE0F)
                || (cp >= 0xE0100 && cp <= 0xE01EF)
                || (cp >= 0x180B && cp <= 0x180D)
                || cp == 0x180F;
    }

    /**
     * A canonical repository-relative path: segments of unreserved bytes and upper-case
     * percent-escapes, none empty, {@code .} or {@code ..}, and no escape of an unreserved byte.
     */
    static boolean canonicalPath(final String uri) {
        if (uri.isEmpty() || uri.length() > 12_288) {
            return false;
        }
        for (final String segment : uri.split("/", -1)) {
            if (segment.isEmpty()
                    || segment.equals(".")
                    || segment.equals("..")
                    || !SEGMENT.matcher(segment).matches()) {
                return false;
            }
            for (int i = segment.indexOf('%'); i >= 0; i = segment.indexOf('%', i + 1)) {
                if (unreserved(Integer.parseInt(segment.substring(i + 1, i + 3), 16))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean unreserved(final int b) {
        return (b >= 'A' && b <= 'Z')
                || (b >= 'a' && b <= 'z')
                || (b >= '0' && b <= '9')
                || b == '-'
                || b == '.'
                || b == '_'
                || b == '~';
    }

    /**
     * A message's text as given: SARIF's escapes undone, a backslash before a backslash or a square
     * bracket, and a doubled brace.
     */
    static String unescape(final String written) {
        final StringBuilder given = new StringBuilder(written.length());
        for (int i = 0; i < written.length(); i++) {
            final char c = written.charAt(i);
            final char next = i + 1 < written.length() ? written.charAt(i + 1) : 0;
            if (c == '\\' && (next == '\\' || next == '[' || next == ']')
                    || (c == '{' || c == '}') && next == c) {
                given.append(next);
                i++;
            } else {
                given.append(c);
            }
        }
        return given.toString();
    }

    /**
     * Whether a message's text is written as SARIF reads it, so no part of it becomes a link or a
     * placeholder: a backslash only before a backslash or a square bracket, every square bracket
     * after one, every brace doubled.
     */
    static boolean escaped(final String written) {
        for (int i = 0; i < written.length(); i++) {
            final char c = written.charAt(i);
            final char next = i + 1 < written.length() ? written.charAt(i + 1) : 0;
            if (c == '\\' && (next == '\\' || next == '[' || next == ']')
                    || (c == '{' || c == '}') && next == c) {
                i++;
            } else if (c == '\\' || c == '[' || c == ']' || c == '{' || c == '}') {
                return false;
            }
        }
        return true;
    }

    static int utf8(final String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }
}
