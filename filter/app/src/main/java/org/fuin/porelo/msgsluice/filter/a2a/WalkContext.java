package org.fuin.porelo.msgsluice.filter.a2a;

import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.CHARACTER;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.MALFORMED;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.MAX_DOCUMENT_BYTES;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.MAX_NAME;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.MAX_NESTING;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.MAX_NUMBER;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.MAX_REGION_LINES;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.MAX_RESULTS;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.MAX_RESULT_BYTES;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.MAX_STRING;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.MAX_TOKENS;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.MISSING_FIELD;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.OPAQUE;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.REGION;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.UNKNOWN_FIELD;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.canonicalPath;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.forbidden;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileCheck.Result;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.fuin.porelo.msgsluice.filter.decision.Severity;
import org.fuin.porelo.msgsluice.filter.detect.TextUnderCheck;
import org.jspecify.annotations.Nullable;

/** Holds one document's walk state, shared checks, and parser budgets. */
final class WalkContext {

    final boolean inbound;

    final int partIndex;

    private final List<Finding> findings = new ArrayList<>();

    final List<TextUnderCheck> texts = new ArrayList<>();

    private final Set<String> reported = new HashSet<>();

    WalkContext(final boolean inbound, final int partIndex) {
        this.inbound = inbound;
        this.partIndex = partIndex;
    }

    Result result() {
        return new Result(findings, texts);
    }

    void refuse(final String rule, final String location, final String reason) {
        // One finding per rule and place: a hundred results with one fault are one reason.
        if (reported.add(rule + " " + location)) {
            findings.add(Finding.envelope(rule, Severity.BLOCKING, location, partIndex, reason));
        }
    }

    /**
     * Path segments, none of which a reader would resolve elsewhere, each judged as code on its
     * own: the URL masking the detectors apply would hide them.
     */
    boolean segments(final String path, final String at) {
        final String[] parts = path.split("/", -1);
        for (int i = 1; i < parts.length; i++) {
            if (parts[i].equals(".") || parts[i].equals("..")) {
                return false;
            }
        }
        for (int i = 1; i < parts.length; i++) {
            code(parts[i], at + "(segment " + i + ")");
        }
        return true;
    }

    @Nullable String artifact(final JsonNode node, final String at) {
        final @Nullable Fields f = object(node, at, Set.of("uri"), Set.of());
        if (f == null) {
            return null;
        }
        final JsonNode uri = f.get("uri");
        if (!uri.isTextual() || !canonicalPath(uri.asText())) {
            refuse(
                    MALFORMED,
                    at + ".uri",
                    "A file is named by a canonical repository-relative path: no scheme, no"
                            + " leading '/', no empty, '.' or '..' segment, every byte but the"
                            + " unreserved ones percent-encoded in upper case.");
            return null;
        }
        texts.add(TextUnderCheck.code(at + ".uri", partIndex, uri.asText()));
        return uri.asText();
    }

    @Nullable Region region(final JsonNode node, final String at) {
        final @Nullable Fields f = object(node, at, Set.of("startLine", "endLine"), Set.of());
        if (f == null) {
            return null;
        }
        final int start = line(f.get("startLine"), at + ".startLine");
        final int end = line(f.get("endLine"), at + ".endLine");
        if (start < 1 || end < 1) {
            return null;
        }
        if (end < start) {
            refuse(MALFORMED, at, "A region ends at or after its first line.");
            return null;
        }
        if ((long) end - start + 1 > MAX_REGION_LINES) {
            refuse(REGION, at, "A region spans at most " + MAX_REGION_LINES + " lines.");
            return null;
        }
        return new Region(null, start, end);
    }

    int line(final JsonNode node, final String at) {
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.asInt() < 1) {
            refuse(MALFORMED, at, "A line is a whole number from 1.");
            return -1;
        }
        return node.asInt();
    }

    // The pieces.

    /**
     * An object holding every required field and nothing but the required and optional ones; {@code
     * null} when it is not an object or misses a field, which is reported.
     */
    @Nullable Fields object(
            final @Nullable JsonNode node,
            final String at,
            final Set<String> required,
            final Set<String> optional) {
        if (node == null) {
            refuse(MISSING_FIELD, at, "The field is required.");
            return null;
        }
        if (!node.isObject()) {
            refuse(MALFORMED, at, "The field is an object.");
            return null;
        }
        final Map<String, JsonNode> fields = new LinkedHashMap<>();
        int i = 0;
        for (final Iterator<Map.Entry<String, JsonNode>> it = node.fields(); it.hasNext(); i++) {
            final Map.Entry<String, JsonNode> e = it.next();
            if (required.contains(e.getKey()) || optional.contains(e.getKey())) {
                fields.put(e.getKey(), e.getValue());
            } else {
                refuse(UNKNOWN_FIELD, at + ".#" + i, "The field is not part of review profile 2.");
            }
        }
        boolean complete = true;
        for (final String name : new TreeSet<>(required)) {
            if (!fields.containsKey(name)) {
                refuse(MISSING_FIELD, at + "." + name, "The field is required.");
                complete = false;
            }
        }
        return complete ? new Fields(fields) : null;
    }

    void constant(final Fields f, final String name, final String value, final String at) {
        final JsonNode node = f.get(name);
        if (!node.isMissingNode() && !(node.isTextual() && node.asText().equals(value))) {
            refuse(MALFORMED, at + "." + name, "The field must be '" + value + "'.");
        }
    }

    void oneOf(final Fields f, final String name, final Set<String> values, final String at) {
        final JsonNode node = f.get(name);
        if (!node.isMissingNode() && !(node.isTextual() && values.contains(node.asText()))) {
            refuse(
                    MALFORMED,
                    at + "." + name,
                    "The field is one of " + new TreeSet<>(values) + ".");
        }
    }

    void grammar(
            final Fields f,
            final String name,
            final Pattern pattern,
            final String at,
            final String what) {
        final JsonNode node = f.get(name);
        if (!node.isMissingNode()
                && !(node.isTextual() && pattern.matcher(node.asText()).matches())) {
            refuse(MALFORMED, at + "." + name, "The field must be " + what + ".");
        }
    }

    /**
     * An id by its grammar, and judged as code as well: its alphabet is base64url's, so its shape
     * says nothing about what it carries, and a forge's numeric id trips nothing.
     */
    void opaque(final Fields f, final String name, final String at) {
        grammar(f, name, OPAQUE, at, "an id of 1 to 64 letters, digits, '_', '.', ':', '=' or '-'");
        code(f.get(name), at + "." + name);
    }

    /** A free name of bounded length, judged as code, since its writer chose it. */
    void name(final Fields f, final String name, final int max, final String at) {
        final JsonNode node = f.get(name);
        if (node.isMissingNode()) {
            return;
        }
        if (!node.isTextual()
                || node.asText().isEmpty()
                || node.asText().length() > max
                || node.asText().indexOf('\n') >= 0
                || node.asText().indexOf('\t') >= 0) {
            refuse(
                    MALFORMED,
                    at + "." + name,
                    "The field is one line of 1 to " + max + " characters.");
            return;
        }
        code(node, at + "." + name);
    }

    void code(final @Nullable JsonNode node, final String at) {
        if (node != null && node.isTextual()) {
            code(node.asText(), at);
        }
    }

    void code(final String text, final String at) {
        texts.add(TextUnderCheck.code(at, partIndex, text));
    }

    /**
     * No character that hides or reorders text anywhere in the document, keys included: format
     * characters, variation selectors, line and paragraph separators, lone surrogates, and control
     * characters other than line feed and tab.
     */
    void characters(final JsonNode node, final String at) {
        if (node.isObject()) {
            int i = 0;
            for (final Iterator<Map.Entry<String, JsonNode>> it = node.fields();
                    it.hasNext();
                    i++) {
                final Map.Entry<String, JsonNode> e = it.next();
                if (forbidden(e.getKey())) {
                    refuse(
                            CHARACTER,
                            at + ".#" + i,
                            "A field name holds a hidden or control character.");
                }
                characters(e.getValue(), at + ".#" + i);
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                characters(node.get(i), at + "[" + i + "]");
            }
        } else if (node.isTextual() && forbidden(node.asText())) {
            refuse(
                    CHARACTER,
                    at,
                    "The text holds a hidden or control character: a format character, a"
                            + " variation selector, a line or paragraph separator, a lone"
                            + " surrogate or a control character other than line feed and"
                            + " tab.");
        }
    }

    /** An object's fields as the walk admitted them; an absent one reads as a missing node. */
    record Fields(Map<String, JsonNode> map) {

        JsonNode get(final String name) {
            final JsonNode node = map.get(name);
            return node == null ? MissingNode.getInstance() : node;
        }

        boolean containsKey(final String name) {
            return map.containsKey(name);
        }
    }

    /**
     * Lines of a file, inclusive, counted from 1.
     *
     * @param uri the file, or {@code null} while it is not known
     */
    record Region(@Nullable String uri, int start, int end) {

        Region in(final @Nullable String file) {
            return new Region(file, start, end);
        }
    }

    /** The parser budgets, held over the tree before the walk reads a field. */
    static final class Budget {

        private Budget() {}

        /** What bound the document exceeds, said without quoting it, or {@code null}. */
        static @Nullable String over(final JsonNode document) {
            final long[] tokens = {0};
            final @Nullable String found = walk(document, 1, tokens);
            if (found != null) {
                return found;
            }
            if (bytes(document) > MAX_DOCUMENT_BYTES) {
                return "more than " + MAX_DOCUMENT_BYTES + " bytes";
            }
            final JsonNode results = document.path("runs").path(0).path("results");
            if (results.isArray()) {
                if (results.size() > MAX_RESULTS) {
                    return "more than " + MAX_RESULTS + " results";
                }
                for (final JsonNode result : results) {
                    if (bytes(result) > MAX_RESULT_BYTES) {
                        return "a result of more than " + MAX_RESULT_BYTES + " bytes";
                    }
                }
            }
            return null;
        }

        private static @Nullable String walk(
                final JsonNode node, final int depth, final long[] tokens) {
            if (depth > MAX_NESTING) {
                return "nesting deeper than " + MAX_NESTING;
            }
            tokens[0]++;
            if (node.isObject()) {
                for (final Iterator<Map.Entry<String, JsonNode>> it = node.fields();
                        it.hasNext(); ) {
                    final Map.Entry<String, JsonNode> e = it.next();
                    tokens[0]++;
                    if (e.getKey().length() > MAX_NAME) {
                        return "a field name longer than " + MAX_NAME + " characters";
                    }
                    final @Nullable String found = walk(e.getValue(), depth + 1, tokens);
                    if (found != null) {
                        return found;
                    }
                }
                tokens[0]++;
            } else if (node.isArray()) {
                for (final JsonNode element : node) {
                    final @Nullable String found = walk(element, depth + 1, tokens);
                    if (found != null) {
                        return found;
                    }
                }
                tokens[0]++;
            } else if (node.isTextual()) {
                if (node.asText().length() > MAX_STRING) {
                    return "a string longer than " + MAX_STRING + " characters";
                }
            } else if (node.isNumber()) {
                if (tooLong(node)) {
                    return "a number longer than " + MAX_NUMBER + " digits";
                }
            }
            return tokens[0] > MAX_TOKENS ? "more than " + MAX_TOKENS + " tokens" : null;
        }

        /**
         * Bounded by its digits and its exponent, never by its plain text: 1e999999999 is short as
         * written and a billion digits as read.
         */
        private static boolean tooLong(final JsonNode number) {
            if (number.isIntegralNumber()) {
                return number.bigIntegerValue()
                                .abs()
                                .compareTo(java.math.BigInteger.TEN.pow(MAX_NUMBER))
                        >= 0;
            }
            final java.math.BigDecimal value = number.decimalValue();
            return value.precision() > MAX_NUMBER || Math.abs((long) value.scale()) > MAX_NUMBER;
        }

        /** The size as compact UTF-8 JSON, the form the profile's bounds count. */
        private static long bytes(final JsonNode node) {
            return node.toString().getBytes(StandardCharsets.UTF_8).length;
        }
    }
}
