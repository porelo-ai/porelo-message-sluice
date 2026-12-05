package org.fuin.porelo.msgsluice.filter.a2a;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.fuin.porelo.msgsluice.filter.detect.TextUnderCheck;
import org.jspecify.annotations.Nullable;

/**
 * A comment's data part: one review profile 2 document, walked as a closed tree to Porelo's written
 * profile and its schema. No data binding and no SARIF library: a field the profile does not list
 * is refused, never ignored, and nothing is reached by reflection. Every rule is {@code BLOCKING}
 * and an envelope rule, so it refuses also when the host runs the check reporting only.
 *
 * <p>The direction the host names decides the document's kind: what a task sends must be a
 * submission, which names no producer; what the host names inbound must be a page, whose every
 * result names its producer as the profile requires.
 */
public final class ReviewProfileCheck {

    static final String BUDGET = "PROFILE/BUDGET_EXCEEDED";

    static final String UNKNOWN_FIELD = "PROFILE/UNKNOWN_FIELD";

    static final String MISSING_FIELD = "PROFILE/MISSING_FIELD";

    static final String MALFORMED = "PROFILE/VALUE_MALFORMED";

    static final String CHARACTER = "PROFILE/FORBIDDEN_CHARACTER";

    static final String DIRECTION = "PROFILE/WRONG_DIRECTION";

    static final String PRODUCER = "PROFILE/PRODUCER_NOT_ALLOWED";

    static final String REGION = "PROFILE/REGION_TOO_LARGE";

    static final String REPLACEMENT = "PROFILE/REPLACEMENT_OUTSIDE_ANCHOR";

    static final String TEXT = "PROFILE/TEXT_TOO_LONG";

    /** Every rule this check reports. */
    public static final Set<String> RULE_IDS =
            Set.of(
                    BUDGET,
                    UNKNOWN_FIELD,
                    MISSING_FIELD,
                    MALFORMED,
                    CHARACTER,
                    DIRECTION,
                    PRODUCER,
                    REGION,
                    REPLACEMENT,
                    TEXT);

    static final int MAX_DOCUMENT_BYTES = 1024 * 1024;

    static final int MAX_RESULT_BYTES = 32 * 1024;

    static final int MAX_RESULTS = 100;

    static final int MAX_NESTING = 24;

    static final int MAX_TOKENS = 100_000;

    static final int MAX_STRING = 16_384;

    static final int MAX_NAME = 128;

    static final int MAX_NUMBER = 20;

    static final int MAX_REGION_LINES = 100;

    static final int MAX_EXTRA_LINES = 10;

    static final int MAX_LINE_CODE_POINTS = 400;

    static final int MAX_REPLACEMENT_BYTES = 8 * 1024;

    static final int MAX_MESSAGE_BYTES = 8192;

    static final int MAX_MESSAGE_WRITTEN = 16_384;

    /** The most characters a reject's reason holds, as Porelo reads a task's reject. */
    static final int MAX_REASON = 2000;

    static final int MAX_RESOLVES = 100;

    /**
     * The most characters of a push run's project, repository and push, as the schema bounds them.
     */
    static final int MAX_PUSH_NAME = 256;

    static final String SUBMISSION = "submission";

    static final String JUDGMENT = "porelo/judgment";

    static final String RESOLVE = "porelo/resolveThreads";

    /** A push run's names: their presence makes a run a push's. */
    static final List<String> PUSH_NAMES =
            List.of("porelo/project", "porelo/repository", "porelo/push");

    /** A Porelo repository, which a push run names: its project and its name. */
    static final Pattern PORELO_REPOSITORY =
            Pattern.compile("urn:porelo:repository:([A-Za-z0-9._~%-]+):([A-Za-z0-9._~%-]+)");

    /** A thread to resolve, as the conversation gave its id: tighter than {@link #OPAQUE}. */
    static final Pattern THREAD = Pattern.compile("[A-Za-z0-9-]{1,64}");

    static final String PAGE = "page";

    /**
     * A forge's repository, as profile 2 bounds it without naming a forge: a host of DNS labels, a
     * port, and 2 to 8 plain path segments.
     */
    static final Pattern REPOSITORY =
            Pattern.compile(
                    "https://([A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
                            + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*)"
                            + "(?::([1-9][0-9]{0,4}))?((?:/[A-Za-z0-9._~-]{1,100}){2,8})");

    static final int MAX_HOST = 253;

    static final int MAX_PORT = 65535;

    /** A pull request below its repository: 1 to 3 segments, the last its number. */
    static final Pattern PULL_REQUEST =
            Pattern.compile("((?:/[A-Za-z0-9._~-]{1,100}){0,2})/[0-9]{1,100}");

    static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    /**
     * A thread's or a forge account's id: opaque to the profile, a forge's native id or a UUID in
     * practice, so held to an id's alphabet rather than handed to the detectors.
     */
    static final Pattern OPAQUE = Pattern.compile("[A-Za-z0-9_.:=-]{1,64}");

    /** One segment of a repository-relative path: unreserved bytes, everything else encoded. */
    private static final Pattern SEGMENT = Pattern.compile("(?:[A-Za-z0-9._~-]|%[0-9A-F]{2})++");

    static final Pattern UUID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");

    static final Set<String> PAGE_ONLY =
            Set.of(
                    "porelo/threadId",
                    "porelo/threadState",
                    "porelo/sourceKind",
                    "porelo/taskId",
                    "porelo/forgeAccountId",
                    "porelo/forgeAccountName",
                    "porelo/createdAt");

    /** An instant in UTC as RFC 3339 writes it, in whole seconds. */
    private static final Pattern CREATED_AT =
            Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z");

    private final boolean inbound;

    /**
     * @param inbound whether the host named the message inbound, from a peer it does not vouch for
     */
    public ReviewProfileCheck(final boolean inbound) {
        this.inbound = inbound;
    }

    /**
     * What the check found, and the texts the detectors judge: the prose as prose; a suggested
     * replacement, a path, a URL and a free name as code. A value its grammar fixes is not among
     * them.
     *
     * @param findings every rule that fired, each {@code BLOCKING}
     * @param texts the texts for the detectors
     */
    public record Result(List<Finding> findings, List<TextUnderCheck> texts) {

        public Result {
            findings = List.copyOf(findings);
            texts = List.copyOf(texts);
        }
    }

    /**
     * @param document the data part's value
     * @param path where it sits in the message
     * @param partIndex its part's index
     */
    public Result check(final JsonNode document, final String path, final int partIndex) {
        final WalkContext walk = new WalkContext(inbound, partIndex);
        final @Nullable String over = WalkContext.Budget.over(document);
        if (over != null) {
            walk.refuse(BUDGET, path, "The review document exceeds a bound: " + over + ".");
            return walk.result();
        }
        walk.characters(document, path);
        new RunRules(walk).root(document, path);
        return walk.result();
    }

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
