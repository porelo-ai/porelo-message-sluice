package org.fuin.porelo.msgsluice.filter.a2a;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Iterator;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Stage A: the structure of an A2A 1.0 message or task, judged on structure alone. Cheap and
 * decisive - a payload part is refused before a character of text is analyzed. Every string it does
 * not validate structurally is handed on as text for the detectors, so there is no field a payload
 * can hide in unseen.
 */
public final class EnvelopeCheck {

    /** A comment whose parts are neither exactly one text part nor exactly one data part. */
    static final String COMMENT_SHAPE = "ENVELOPE/COMMENT_PARTS_MIXED";

    /** A comment a task sends to anyone but the review. */
    static final String COMMENT_ADDRESSEE = "ENVELOPE/COMMENT_NOT_TO_REVIEW";

    /** The one kind of message that carries a data part: a review comment. */
    private static final String COMMENT = "comment";

    /**
     * Every rule id stage A can report; a configuration naming one of these weighs it but cannot
     * disable it.
     */
    public static final Set<String> RULE_IDS =
            java.util.stream.Stream.concat(
                            Set.of(
                                    "ENVELOPE/UNEXPECTED_ROLE",
                                    "ENVELOPE/TOO_MANY_PARTS",
                                    "ENVELOPE/AMBIGUOUS_PART",
                                    "ENVELOPE/EMPTY_PART",
                                    "ENVELOPE/RAW_PART_NOT_ALLOWED",
                                    "ENVELOPE/URL_PART_NOT_ALLOWED",
                                    "ENVELOPE/DATA_PART_NOT_ALLOWED",
                                    "ENVELOPE/TEXT_TOO_LONG",
                                    "ENVELOPE/FILENAME_ON_TEXT_PART",
                                    "ENVELOPE/UNEXPECTED_MEDIA_TYPE",
                                    "ENVELOPE/PEER_NAME_MALFORMED",
                                    "ENVELOPE/METADATA_TOO_DEEP",
                                    "ENVELOPE/METADATA_TOO_LARGE",
                                    "ENVELOPE/EXTENSION_MALFORMED",
                                    "ENVELOPE/UNKNOWN_FIELD",
                                    "ENVELOPE/ID_MALFORMED",
                                    "ENVELOPE/DUPLICATE_MESSAGE_ID",
                                    "ENVELOPE/TOO_MANY_REFERENCES",
                                    COMMENT_SHAPE,
                                    COMMENT_ADDRESSEE)
                                    .stream(),
                            ReviewProfileCheck.RULE_IDS.stream())
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());

    static final Set<String> CONTENT_FIELDS = Set.of("text", "raw", "url", "data");

    /**
     * A field name shown in clear only when it is short and plain; anything else could be a
     * payload.
     */
    private static final Pattern PRINTABLE_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,31}");

    private final CheckConfig config;

    private final ReviewProfileCheck profile;

    public EnvelopeCheck(final CheckConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        this.profile = new ReviewProfileCheck(config.inbound());
    }

    /**
     * @throws Unprocessable when the tree is not an A2A 1.0 message or task at all
     */
    public EnvelopeResult check(final JsonNode root) throws Unprocessable {
        if (!root.isObject()) {
            throw notA2a();
        }
        rejectVersion03(root);
        final boolean task = root.has("status");
        final boolean message = root.has("parts") && root.has("role");
        if (task == message) {
            throw notA2a();
        }
        final EnvelopeWalk walk = new EnvelopeWalk(config, profile);
        final MessageFacts facts;
        if (message) {
            facts = walk.message(root, "", true);
        } else {
            facts = walk.task(root);
        }
        return new EnvelopeResult(facts, walk.findings, walk.texts, walk.shownKeys);
    }

    /**
     * Refused, never converted: a conversion would have to guess how {@code file.bytes} maps onto
     * {@code raw}.
     */
    private static void rejectVersion03(final JsonNode node) throws Unprocessable {
        if (node.isObject()) {
            if (node.has("kind")) {
                throw version03();
            }
            final JsonNode role = node.get("role");
            if (role != null
                    && role.isTextual()
                    && Set.of("agent", "user").contains(role.asText())) {
                throw version03();
            }
            final JsonNode status = node.get("status");
            if (status != null
                    && status.isObject()
                    && status.path("state").isTextual()
                    && !status.path("state").asText().startsWith("TASK_STATE_")
                    && status.path("state")
                            .asText()
                            .equals(status.path("state").asText().toLowerCase(Locale.ROOT))) {
                throw version03();
            }
            for (final Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
                final String name = it.next();
                // Metadata is free-form: a "kind" key there is somebody's data, not the 0.3
                // discriminator.
                if (!name.equals("metadata") && !name.equals("data")) {
                    rejectVersion03(node.get(name));
                }
            }
        } else if (node.isArray()) {
            for (final JsonNode element : node) {
                rejectVersion03(element);
            }
        }
    }

    private static Unprocessable version03() {
        return new Unprocessable(
                "UNPROCESSABLE/UNSUPPORTED_PROTOCOL_VERSION",
                "The file is recognizably an A2A 0.3 message (a 'kind' field or a lower-case enum). Only A2A 1.0 "
                        + "is accepted, and nothing is converted.");
    }

    private static Unprocessable notA2a() {
        return new Unprocessable(
                "UNPROCESSABLE/NOT_AN_A2A_MESSAGE",
                "The file is neither an A2A 1.0 message (with 'parts' and 'role') nor a task (with 'status').");
    }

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
