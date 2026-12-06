package org.fuin.porelo.msgsluice.filter.a2a;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Iterator;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Stage A: the structure of an A2A 1.0 message or task, judged on structure alone. Cheap and
 * decisive - a payload part is refused before a character of text is analyzed. Every string it does
 * not validate structurally is handed on as text for the detectors, so there is no field a payload
 * can hide in unseen.
 */
public final class EnvelopeCheck {

    /** A comment whose parts are neither exactly one text part nor exactly one data part. */
    static final String COMMENT_SHAPE = EnvelopeRules.COMMENT_SHAPE;

    /** A comment a task sends to anyone but the review. */
    static final String COMMENT_ADDRESSEE = EnvelopeRules.COMMENT_ADDRESSEE;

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
}
