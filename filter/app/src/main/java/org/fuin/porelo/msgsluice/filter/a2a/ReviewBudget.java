package org.fuin.porelo.msgsluice.filter.a2a;

import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_DOCUMENT_BYTES;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_NAME;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_NESTING;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_NUMBER;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_RESULTS;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_RESULT_BYTES;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_STRING;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_TOKENS;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** The parser budgets, held over the tree before the walk reads a field. */
final class ReviewBudget {

    private ReviewBudget() {}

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
            for (final Iterator<Map.Entry<String, JsonNode>> it = node.fields(); it.hasNext(); ) {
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
