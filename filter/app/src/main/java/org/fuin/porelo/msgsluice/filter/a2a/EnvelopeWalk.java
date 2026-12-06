package org.fuin.porelo.msgsluice.filter.a2a;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.fuin.porelo.msgsluice.filter.decision.Severity;
import org.fuin.porelo.msgsluice.filter.detect.TextUnderCheck;
import org.jspecify.annotations.Nullable;

/**
 * Walks an A2A message or task and judges its structure: messages, tasks, artifacts, comments and
 * parts. The checks of single fields, and what the walk found, are held in {@link EnvelopeFields}.
 */
final class EnvelopeWalk {

    private static final Set<String> MESSAGE_FIELDS =
            Set.of(
                    "messageId",
                    "contextId",
                    "taskId",
                    "role",
                    "parts",
                    "metadata",
                    "extensions",
                    "referenceTaskIds");

    private static final Set<String> PART_FIELDS =
            Set.of("text", "raw", "url", "data", "metadata", "filename", "mediaType");

    private static final Set<String> TASK_FIELDS =
            Set.of("id", "contextId", "status", "artifacts", "history", "metadata");

    private static final Set<String> STATUS_FIELDS = Set.of("state", "message", "timestamp");

    private static final Set<String> ARTIFACT_FIELDS =
            Set.of("artifactId", "name", "description", "parts", "metadata", "extensions");

    private static final Set<String> ROLES = Set.of("ROLE_UNSPECIFIED", "ROLE_USER", "ROLE_AGENT");

    private static final Pattern BINARY_EXTENSION =
            Pattern.compile(
                    ".*\\.(zip|gz|tgz|bz2|xz|7z|rar|tar|jar|png|jpe?g|gif|bmp|webp|pdf|docx?|xlsx?|pptx?|p12|pfx|der|key|"
                            + "exe|dll|so|bin|iso|dmg)$",
                    Pattern.CASE_INSENSITIVE);

    private static final Set<String> BLOCKING_MEDIA_TYPES =
            Set.of("application/octet-stream", "application/zip", "application/json");

    /** The only addressee of a comment a task sends. */
    private static final String REVIEW = "review";

    private final CheckConfig config;

    private final EnvelopeFields fields;

    private final ReviewProfileCheck profile;

    EnvelopeWalk(final CheckConfig config, final ReviewProfileCheck profile) {
        this.config = config;
        this.fields = new EnvelopeFields(config);
        this.profile = profile;
    }

    /** What the walk found, with the facts it read. */
    EnvelopeResult result(final MessageFacts facts) {
        return fields.result(facts);
    }

    MessageFacts message(final JsonNode msg, final String path, final boolean outer)
            throws Unprocessable {
        if (!msg.isObject()) {
            throw EnvelopeRules.schema(EnvelopeRules.where(path, "message"), "is not an object");
        }
        fields.unknownFields(msg, MESSAGE_FIELDS, path);

        final String messageId = fields.id(msg, "messageId", path, true);
        final String contextId = fields.id(msg, "contextId", path, false);
        final String taskId = fields.id(msg, "taskId", path, false);

        final JsonNode role = msg.get("role");
        // A role A2A does not have is a free-form string no detector would see, so it is never
        // "any role".
        if (role == null || !role.isTextual() || !ROLES.contains(role.asText())) {
            throw EnvelopeRules.schema(
                    path + "role", "is missing or not one of " + new java.util.TreeSet<>(ROLES));
        } else if (outer
                && !config.allowedRoles().isEmpty()
                && !config.allowedRoles().contains(role.asText())) {
            unexpectedRole();
        }

        final boolean comment = outer && EnvelopeRules.isComment(msg.get("metadata"));
        parts(msg.get("parts"), path + "parts", true, comment);
        if (comment) {
            comment(msg);
        }
        fields.metadata(msg.get("metadata"), path + "metadata");
        fields.extensions(msg.get("extensions"), path + "extensions");
        final JsonNode refs = msg.get("referenceTaskIds");
        if (refs != null) {
            if (!refs.isArray()) {
                throw EnvelopeRules.schema(path + "referenceTaskIds", "is not an array");
            }
            if (refs.size() > config.maxReferenceTaskIds()) {
                // Each id is short and plain; thousands of them are a channel all the same.
                fields.add(
                        Finding.envelope(
                                "ENVELOPE/TOO_MANY_REFERENCES",
                                Severity.BLOCKING,
                                path + "referenceTaskIds",
                                -1,
                                "The message references "
                                        + refs.size()
                                        + " tasks; at most "
                                        + config.maxReferenceTaskIds()
                                        + " are allowed."));
            }
            int i = 0;
            for (final JsonNode ref : refs) {
                fields.idValue(ref, path + "referenceTaskIds[" + i++ + "]");
            }
        }
        return new MessageFacts(messageId, contextId, taskId);
    }

    /**
     * A comment is a reply in prose, exactly one text part, or a review document, exactly one data
     * part whose every profile rule refuses; any other mix is refused.
     */
    private void comment(final JsonNode msg) {
        final JsonNode parts = msg.get("parts");
        final JsonNode only = parts.path(0);
        final boolean oneText = parts.size() == 1 && EnvelopeRules.onlyContent(only, "text");
        final boolean oneDataPart = parts.size() == 1 && EnvelopeRules.onlyContent(only, "data");
        if (!config.inbound()) {
            final JsonNode to = msg.get("metadata").get("to");
            if (to == null || !to.isTextual() || !REVIEW.equals(to.asText())) {
                fields.add(
                        Finding.envelope(
                                EnvelopeRules.COMMENT_ADDRESSEE,
                                Severity.BLOCKING,
                                "metadata.to",
                                -1,
                                "A comment a task sends goes to the review, so metadata.to must be '"
                                        + REVIEW
                                        + "'."));
            }
        }
        if (oneText) {
            return;
        }
        if (!oneDataPart) {
            fields.add(
                    Finding.envelope(
                            EnvelopeRules.COMMENT_SHAPE,
                            Severity.BLOCKING,
                            "parts",
                            -1,
                            "A comment carries exactly one part: a text part for a reply, or a"
                                    + " data part holding one review profile document."));
            return;
        }
        final ReviewProfileCheck.Result result =
                profile.check(only.path("data"), "parts[0].data", 0);
        fields.addAll(result.findings(), result.texts());
    }

    private void unexpectedRole() {
        // Worded technically on purpose: an unexpected role means a miswired pipeline, not a
        // content
        // violation, and must not read like one.
        fields.add(
                Finding.envelope(
                        "ENVELOPE/UNEXPECTED_ROLE",
                        Severity.BLOCKING,
                        "role",
                        -1,
                        "The outer message must have one of the roles "
                                + String.join(", ", new java.util.TreeSet<>(config.allowedRoles()))
                                + ". Any other role means the "
                                + "pipeline is wired wrongly, so nothing in it is checked for content."));
    }

    MessageFacts task(final JsonNode task) throws Unprocessable {
        fields.unknownFields(task, TASK_FIELDS, "");
        final String taskId = fields.id(task, "id", "", true);
        final String contextId = fields.id(task, "contextId", "", false);

        final JsonNode status = task.get("status");
        if (!status.isObject()) {
            throw EnvelopeRules.schema("status", "is not an object");
        }
        fields.unknownFields(status, STATUS_FIELDS, "status.");
        final JsonNode state = status.get("state");
        if (state == null || !state.isTextual() || !state.asText().startsWith("TASK_STATE_")) {
            throw EnvelopeRules.schema("status.state", "is missing or not a TASK_STATE_ value");
        }
        if (status.has("message")) {
            message(status.get("message"), "status.message.", false);
        }
        final JsonNode timestamp = status.get("timestamp");
        if (timestamp != null) {
            fields.text(timestamp, "status.timestamp", -1);
        }

        final JsonNode artifacts = task.get("artifacts");
        if (artifacts != null) {
            if (!artifacts.isArray()) {
                throw EnvelopeRules.schema("artifacts", "is not an array");
            }
            int i = 0;
            for (final JsonNode artifact : artifacts) {
                artifact(artifact, "artifacts[" + i++ + "].");
            }
        }
        final JsonNode history = task.get("history");
        if (history != null) {
            if (!history.isArray()) {
                throw EnvelopeRules.schema("history", "is not an array");
            }
            int i = 0;
            for (final JsonNode msg : history) {
                // A task's history may legitimately hold ROLE_USER messages: no role check
                // inside.
                message(msg, "history[" + i++ + "].", false);
            }
        }
        fields.metadata(task.get("metadata"), "metadata");
        return new MessageFacts(null, contextId, taskId);
    }

    private void artifact(final JsonNode artifact, final String path) throws Unprocessable {
        if (!artifact.isObject()) {
            throw EnvelopeRules.schema(EnvelopeRules.where(path, "artifact"), "is not an object");
        }
        fields.unknownFields(artifact, ARTIFACT_FIELDS, path);
        fields.id(artifact, "artifactId", path, true);
        for (final String field : List.of("name", "description")) {
            final JsonNode value = artifact.get(field);
            if (value != null) {
                fields.text(value, path + field, -1);
            }
        }
        parts(artifact.get("parts"), path + "parts", true, false);
        fields.metadata(artifact.get("metadata"), path + "metadata");
        fields.extensions(artifact.get("extensions"), path + "extensions");
    }

    private void parts(
            final @Nullable JsonNode parts,
            final String path,
            final boolean required,
            final boolean comment)
            throws Unprocessable {
        if (parts == null) {
            if (required) {
                throw EnvelopeRules.schema(path, "is missing");
            }
            return;
        }
        if (!parts.isArray()) {
            throw EnvelopeRules.schema(path, "is not an array");
        }
        if (parts.size() > config.maxParts()) {
            fields.add(
                    Finding.envelope(
                            "ENVELOPE/TOO_MANY_PARTS",
                            Severity.BLOCKING,
                            path,
                            -1,
                            "The message has "
                                    + parts.size()
                                    + " parts; at most "
                                    + config.maxParts()
                                    + " are allowed."));
        }
        for (int i = 0; i < parts.size(); i++) {
            part(parts.get(i), path + "[" + i + "]", i, comment);
        }
    }

    /**
     * @param comment whether the part belongs to a comment, whose data part the profile check
     *     judges instead of this one
     */
    private void part(
            final JsonNode part, final String path, final int index, final boolean comment)
            throws Unprocessable {
        if (!part.isObject()) {
            throw EnvelopeRules.schema(path, "is not an object");
        }
        fields.unknownFields(part, PART_FIELDS, path + ".");
        final List<String> content = new ArrayList<>();
        for (final String field : EnvelopeRules.CONTENT_FIELDS) {
            if (part.has(field) && !part.get(field).isNull()) {
                content.add(field);
            }
        }
        if (content.size() > 1) {
            // The oneof is not enforced by JSON; a reader that takes only the first field is
            // the bypass.
            fields.add(
                    Finding.envelope(
                            "ENVELOPE/AMBIGUOUS_PART",
                            Severity.BLOCKING,
                            path,
                            index,
                            "The part sets "
                                    + String.join(" and ", content)
                                    + ". A part carries exactly one content field."));
        } else if (content.isEmpty()) {
            fields.add(
                    Finding.envelope(
                            "ENVELOPE/EMPTY_PART",
                            Severity.SUSPICIOUS,
                            path,
                            index,
                            "The part carries no content field."));
        }
        if (content.contains("raw")) {
            fields.add(
                    Finding.envelope(
                            "ENVELOPE/RAW_PART_NOT_ALLOWED",
                            Severity.BLOCKING,
                            path + ".raw",
                            index,
                            "The part carries inline binary content. Only plain English text may be sent."));
        }
        if (content.contains("url")) {
            fields.add(
                    Finding.envelope(
                            "ENVELOPE/URL_PART_NOT_ALLOWED",
                            config.urlPartSeverity(),
                            path + ".url",
                            index,
                            "The part is a reference to external content. Only plain English text may be sent."));
            fields.text(part.get("url"), path + ".url", index);
        }
        if (content.contains("data") && !comment) {
            fields.add(
                    Finding.envelope(
                            "ENVELOPE/DATA_PART_NOT_ALLOWED",
                            Severity.BLOCKING,
                            path + ".data",
                            index,
                            "The part carries structured data. Only plain English text may be sent."));
        }
        final boolean isText = content.contains("text");
        if (isText) {
            final JsonNode text = part.get("text");
            if (!text.isTextual()) {
                throw EnvelopeRules.schema(path + ".text", "is not a string");
            }
            if (text.asText().length() > config.maxTextLengthPerPart()) {
                fields.add(
                        Finding.envelope(
                                "ENVELOPE/TEXT_TOO_LONG",
                                Severity.BLOCKING,
                                path + ".text",
                                index,
                                "The text has "
                                        + text.asText().length()
                                        + " characters; at most "
                                        + config.maxTextLengthPerPart()
                                        + " are allowed."));
            }
            fields.add(new TextUnderCheck(path + ".text", index, text.asText()));
        }
        final JsonNode filename = part.get("filename");
        if (filename != null) {
            if (!filename.isTextual()) {
                throw EnvelopeRules.schema(path + ".filename", "is not a string");
            }
            if (isText) {
                final boolean binary = BINARY_EXTENSION.matcher(filename.asText()).matches();
                fields.add(
                        Finding.envelope(
                                "ENVELOPE/FILENAME_ON_TEXT_PART",
                                binary ? Severity.BLOCKING : Severity.SUSPICIOUS,
                                path + ".filename",
                                index,
                                binary
                                        ? "A text part names a binary file, which is a file transfer in disguise."
                                        : "A text part names a file."));
            }
            fields.add(new TextUnderCheck(path + ".filename", index, filename.asText()));
        }
        final JsonNode mediaType = part.get("mediaType");
        if (mediaType != null) {
            if (!mediaType.isTextual()) {
                throw EnvelopeRules.schema(path + ".mediaType", "is not a string");
            }
            final String type =
                    mediaType.asText().toLowerCase(Locale.ROOT).split(";", 2)[0].strip();
            if (isText && !type.isEmpty() && !type.equals("text/plain")) {
                final boolean blocking = BLOCKING_MEDIA_TYPES.contains(type);
                fields.add(
                        Finding.envelope(
                                "ENVELOPE/UNEXPECTED_MEDIA_TYPE",
                                blocking ? Severity.BLOCKING : Severity.SUSPICIOUS,
                                path + ".mediaType",
                                index,
                                "A text part is expected to be text/plain."));
            }
            fields.add(new TextUnderCheck(path + ".mediaType", index, mediaType.asText()));
        }
        fields.metadata(part.get("metadata"), path + ".metadata");
    }
}
