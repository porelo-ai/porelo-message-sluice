package org.fuin.porelo.msgsluice.filter.a2a;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** What every part of the envelope walk judges a field by: content fields, comments, names. */
final class EnvelopeRules {

    /** A comment whose parts are neither exactly one text part nor exactly one data part. */
    static final String COMMENT_SHAPE = "ENVELOPE/COMMENT_PARTS_MIXED";

    /** A comment a task sends to anyone but the review. */
    static final String COMMENT_ADDRESSEE = "ENVELOPE/COMMENT_NOT_TO_REVIEW";

    /** The one kind of message that carries a data part: a review comment. */
    private static final String COMMENT = "comment";

    static final Set<String> CONTENT_FIELDS = Set.of("text", "raw", "url", "data");

    /**
     * A field name shown in clear only when it is short and plain; anything else could be a
     * payload.
     */
    private static final Pattern PRINTABLE_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,31}");

    private EnvelopeRules() {}

    static Unprocessable schema(final String location, final String what) {
        return new Unprocessable(
                "UNPROCESSABLE/SCHEMA_VIOLATION",
                "The field at " + location + " " + what + ", which A2A 1.0 does not allow.");
    }

    /**
     * A field name as it may appear in a location: itself if short and plain, otherwise only its
     * position. A plain name a rule matches is replaced by its position too, once the detectors
     * have run - see {@link EnvelopeResult#withKeysHidden}.
     */
    static String printable(final String name, final int index) {
        return PRINTABLE_NAME.matcher(name).matches() ? name : "#" + index;
    }

    /** Whether a part carries the one content field named and no other. */
    static boolean onlyContent(final JsonNode part, final String field) {
        return part.isObject()
                && CONTENT_FIELDS.stream()
                        .allMatch(f -> f.equals(field) == (part.has(f) && !part.get(f).isNull()));
    }

    /** Whether the outer message's metadata names it a comment. */
    static boolean isComment(final @Nullable JsonNode metadata) {
        if (metadata == null || !metadata.isObject()) {
            return false;
        }
        final JsonNode kind = metadata.get("kind");
        return kind != null && kind.isTextual() && COMMENT.equals(kind.asText());
    }

    static String where(final String path, final String fallback) {
        return path.isEmpty() ? fallback : path.substring(0, path.length() - 1);
    }
}
