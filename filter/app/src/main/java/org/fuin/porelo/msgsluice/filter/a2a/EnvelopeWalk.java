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
 * parts. The checks of single fields are inherited from {@link EnvelopeFields}.
 */
final class EnvelopeWalk extends EnvelopeFields {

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

    private final ReviewProfileCheck profile;

    EnvelopeWalk(final CheckConfig config, final ReviewProfileCheck profile) {
        super(config);
        this.profile = profile;
    }

    MessageFacts message(final JsonNode msg, final String path, final boolean outer)
            throws Unprocessable {
        if (!msg.isObject()) {
            throw EnvelopeCheck.schema(EnvelopeCheck.where(path, "message"), "is not an object");
        }
        unknownFields(msg, MESSAGE_FIELDS, path);

        final String messageId = id(msg, "messageId", path, true);
        final String contextId = id(msg, "contextId", path, false);
        final String taskId = id(msg, "taskId", path, false);

        final JsonNode role = msg.get("role");
        // A role A2A does not have is a free-form string no detector would see, so it is never
        // "any role".
        if (role == null || !role.isTextual() || !ROLES.contains(role.asText())) {
            throw EnvelopeCheck.schema(
                    path + "role", "is missing or not one of " + new java.util.TreeSet<>(ROLES));
        } else if (outer
                && !config.allowedRoles().isEmpty()
                && !config.allowedRoles().contains(role.asText())) {
            unexpectedRole();
        }

        final boolean comment = outer && EnvelopeCheck.isComment(msg.get("metadata"));
        parts(msg.get("parts"), path + "parts", true, comment);
        if (comment) {
            comment(msg);
        }
        metadata(msg.get("metadata"), path + "metadata");
        extensions(msg.get("extensions"), path + "extensions");
        final JsonNode refs = msg.get("referenceTaskIds");
        if (refs != null) {
            if (!refs.isArray()) {
                throw EnvelopeCheck.schema(path + "referenceTaskIds", "is not an array");
            }
            if (refs.size() > config.maxReferenceTaskIds()) {
                // Each id is short and plain; thousands of them are a channel all the same.
                findings.add(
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
                idValue(ref, path + "referenceTaskIds[" + i++ + "]");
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
        final boolean oneText = parts.size() == 1 && EnvelopeCheck.onlyContent(only, "text");
        final boolean oneDataPart = parts.size() == 1 && EnvelopeCheck.onlyContent(only, "data");
        if (!config.inbound()) {
            final JsonNode to = msg.get("metadata").get("to");
            if (to == null || !to.isTextual() || !REVIEW.equals(to.asText())) {
                findings.add(
                        Finding.envelope(
                                EnvelopeCheck.COMMENT_ADDRESSEE,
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
            findings.add(
                    Finding.envelope(
                            EnvelopeCheck.COMMENT_SHAPE,
                            Severity.BLOCKING,
                            "parts",
                            -1,
                            "A comment carries exactly one part: a text part for a reply, or a"
                                    + " data part holding one review profile document."));
            return;
        }
        final ReviewProfileCheck.Result result =
                profile.check(only.path("data"), "parts[0].data", 0);
        findings.addAll(result.findings());
        texts.addAll(result.texts());
    }

    private void unexpectedRole() {
        // Worded technically on purpose: an unexpected role means a miswired pipeline, not a
        // content
        // violation, and must not read like one.
        findings.add(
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
        unknownFields(task, TASK_FIELDS, "");
        final String taskId = id(task, "id", "", true);
        final String contextId = id(task, "contextId", "", false);

        final JsonNode status = task.get("status");
        if (!status.isObject()) {
            throw EnvelopeCheck.schema("status", "is not an object");
        }
        unknownFields(status, STATUS_FIELDS, "status.");
        final JsonNode state = status.get("state");
        if (state == null || !state.isTextual() || !state.asText().startsWith("TASK_STATE_")) {
            throw EnvelopeCheck.schema("status.state", "is missing or not a TASK_STATE_ value");
        }
        if (status.has("message")) {
            message(status.get("message"), "status.message.", false);
        }
        final JsonNode timestamp = status.get("timestamp");
        if (timestamp != null) {
            text(timestamp, "status.timestamp", -1);
        }

        final JsonNode artifacts = task.get("artifacts");
        if (artifacts != null) {
            if (!artifacts.isArray()) {
                throw EnvelopeCheck.schema("artifacts", "is not an array");
            }
            int i = 0;
            for (final JsonNode artifact : artifacts) {
                artifact(artifact, "artifacts[" + i++ + "].");
            }
        }
        final JsonNode history = task.get("history");
        if (history != null) {
            if (!history.isArray()) {
                throw EnvelopeCheck.schema("history", "is not an array");
            }
            int i = 0;
            for (final JsonNode msg : history) {
                // A task's history may legitimately hold ROLE_USER messages: no role check
                // inside.
                message(msg, "history[" + i++ + "].", false);
            }
        }
        metadata(task.get("metadata"), "metadata");
        return new MessageFacts(null, contextId, taskId);
    }

    private void artifact(final JsonNode artifact, final String path) throws Unprocessable {
        if (!artifact.isObject()) {
            throw EnvelopeCheck.schema(EnvelopeCheck.where(path, "artifact"), "is not an object");
        }
        unknownFields(artifact, ARTIFACT_FIELDS, path);
        id(artifact, "artifactId", path, true);
        for (final String field : List.of("name", "description")) {
            final JsonNode value = artifact.get(field);
            if (value != null) {
                text(value, path + field, -1);
            }
        }
        parts(artifact.get("parts"), path + "parts", true, false);
        metadata(artifact.get("metadata"), path + "metadata");
        extensions(artifact.get("extensions"), path + "extensions");
    }

    private void parts(
            final @Nullable JsonNode parts,
            final String path,
            final boolean required,
            final boolean comment)
            throws Unprocessable {
        if (parts == null) {
            if (required) {
                throw EnvelopeCheck.schema(path, "is missing");
            }
            return;
        }
        if (!parts.isArray()) {
            throw EnvelopeCheck.schema(path, "is not an array");
        }
        if (parts.size() > config.maxParts()) {
            findings.add(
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
            throw EnvelopeCheck.schema(path, "is not an object");
        }
        unknownFields(part, PART_FIELDS, path + ".");
        final List<String> content = new ArrayList<>();
        for (final String field : EnvelopeCheck.CONTENT_FIELDS) {
            if (part.has(field) && !part.get(field).isNull()) {
                content.add(field);
            }
        }
        if (content.size() > 1) {
            // The oneof is not enforced by JSON; a reader that takes only the first field is
            // the bypass.
            findings.add(
                    Finding.envelope(
                            "ENVELOPE/AMBIGUOUS_PART",
                            Severity.BLOCKING,
                            path,
                            index,
                            "The part sets "
                                    + String.join(" and ", content)
                                    + ". A part carries exactly one content field."));
        } else if (content.isEmpty()) {
            findings.add(
                    Finding.envelope(
                            "ENVELOPE/EMPTY_PART",
                            Severity.SUSPICIOUS,
                            path,
                            index,
                            "The part carries no content field."));
        }
        if (content.contains("raw")) {
            findings.add(
                    Finding.envelope(
                            "ENVELOPE/RAW_PART_NOT_ALLOWED",
                            Severity.BLOCKING,
                            path + ".raw",
                            index,
                            "The part carries inline binary content. Only plain English text may be sent."));
        }
        if (content.contains("url")) {
            findings.add(
                    Finding.envelope(
                            "ENVELOPE/URL_PART_NOT_ALLOWED",
                            config.urlPartSeverity(),
                            path + ".url",
                            index,
                            "The part is a reference to external content. Only plain English text may be sent."));
            text(part.get("url"), path + ".url", index);
        }
        if (content.contains("data") && !comment) {
            findings.add(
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
                throw EnvelopeCheck.schema(path + ".text", "is not a string");
            }
            if (text.asText().length() > config.maxTextLengthPerPart()) {
                findings.add(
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
            texts.add(new TextUnderCheck(path + ".text", index, text.asText()));
        }
        final JsonNode filename = part.get("filename");
        if (filename != null) {
            if (!filename.isTextual()) {
                throw EnvelopeCheck.schema(path + ".filename", "is not a string");
            }
            if (isText) {
                final boolean binary = BINARY_EXTENSION.matcher(filename.asText()).matches();
                findings.add(
                        Finding.envelope(
                                "ENVELOPE/FILENAME_ON_TEXT_PART",
                                binary ? Severity.BLOCKING : Severity.SUSPICIOUS,
                                path + ".filename",
                                index,
                                binary
                                        ? "A text part names a binary file, which is a file transfer in disguise."
                                        : "A text part names a file."));
            }
            texts.add(new TextUnderCheck(path + ".filename", index, filename.asText()));
        }
        final JsonNode mediaType = part.get("mediaType");
        if (mediaType != null) {
            if (!mediaType.isTextual()) {
                throw EnvelopeCheck.schema(path + ".mediaType", "is not a string");
            }
            final String type =
                    mediaType.asText().toLowerCase(Locale.ROOT).split(";", 2)[0].strip();
            if (isText && !type.isEmpty() && !type.equals("text/plain")) {
                final boolean blocking = BLOCKING_MEDIA_TYPES.contains(type);
                findings.add(
                        Finding.envelope(
                                "ENVELOPE/UNEXPECTED_MEDIA_TYPE",
                                blocking ? Severity.BLOCKING : Severity.SUSPICIOUS,
                                path + ".mediaType",
                                index,
                                "A text part is expected to be text/plain."));
            }
            texts.add(new TextUnderCheck(path + ".mediaType", index, mediaType.asText()));
        }
        metadata(part.get("metadata"), path + ".metadata");
    }
}
