package org.fuin.porelo.msgsluice.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.messaging.filter.Refusal;
import org.fuin.porelo.contracts.messaging.filter.Tool;
import org.fuin.porelo.msgsluice.filter.a2a.MessageFacts;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.fuin.porelo.msgsluice.filter.decision.Redactor;
import org.fuin.porelo.msgsluice.filter.decision.Verdict;
import org.jspecify.annotations.Nullable;

/**
 * Builds the answers: a receipt or a rejection, each itself a valid A2A 1.0 message with {@code
 * ROLE_AGENT}, a text part a person or an agent can read and a {@code data} part a program can.
 * Nothing goes in that a finding matched: every excerpt is already redacted, and ids are echoed
 * only when they passed the id check.
 */
public final class Answers {

    public static final String TOOL_NAME = "porelo-message-sluice-filter";

    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssSSS'Z'").withZone(ZoneOffset.UTC);

    private static final Pattern SAFE_FILE_NAME = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private final ObjectMapper mapper;

    private final String version;

    private final List<String> detectorIds;

    public Answers(
            final ObjectMapper mapper, final String version, final List<String> detectorIds) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.version = Objects.requireNonNull(version, "version");
        this.detectorIds = List.copyOf(detectorIds);
    }

    /** An answer, and the name it is written under. */
    public record Answer(String fileName, ObjectNode message) {}

    /**
     * The answer to a message that could be judged: a receipt when it was accepted, a rejection
     * otherwise.
     */
    public Answer verdict(
            final MessageFacts facts,
            final Verdict verdict,
            final boolean blocking,
            final Instant now) {
        final StringBuilder text = new StringBuilder();
        if (verdict.accepted()) {
            text.append("Your message was accepted and handed on for delivery.");
            if (!blocking && verdict.wouldReject()) {
                text.append(
                                " This mailbox is still being calibrated and only reports: in blocking mode the message ")
                        .append("would have been refused for the reasons below.");
            }
        } else {
            text.append("Your message was not accepted, and nothing of it was sent.");
            text.append(
                    " Only plain English prose may leave; send it again without what is listed below.");
        }
        appendFindings(text, verdict.findings());

        final org.fuin.porelo.contracts.messaging.filter.Verdict data =
                org.fuin.porelo.contracts.messaging.filter.Verdict.builder()
                        .decision(verdict.accepted() ? "approved" : "rejected")
                        .mode(blocking ? "blocking" : "reporting")
                        .wouldReject(verdict.wouldReject())
                        .decidingRule(verdict.decidingRule())
                        .messageId(verdict.accepted() ? facts.messageId() : null)
                        .rejectedMessageId(verdict.accepted() ? null : facts.messageId())
                        .checkedAt(now.toString())
                        .tool(tool())
                        .detectors(detectorIds)
                        .findings(
                                verdict.findings().stream().map(f -> finding(f, verdict)).toList())
                        .build();
        return answer(facts, text.toString(), data, now);
    }

    /**
     * The rejection of a file that could not be judged at all. It carries no excerpt of the content
     * - a payload wrapped in broken JSON would otherwise be a direct bypass - only the file's name,
     * size and hash.
     */
    public Answer unprocessable(
            final String ruleId,
            final String reason,
            final String sourceFileName,
            final String sourceSha256,
            final long sourceSize,
            final @Nullable String recoveredMessageId,
            final MessageFacts facts,
            final Instant now) {
        final String text =
                "Your message could not be read as an A2A 1.0 message, so it was not accepted and "
                        + "nothing of it was sent.\n1. [BLOCKING] "
                        + ruleId
                        + ": "
                        + reason;
        final Refusal data =
                Refusal.builder()
                        .decision("rejected")
                        .rejectionKind("unprocessable")
                        .ruleId(ruleId)
                        .reason(reason)
                        .sourceFileName(safeFileName(sourceFileName))
                        .sourceSha256(sourceSha256)
                        .sourceSizeBytes(sourceSize)
                        // Marked as recovered: it was found by a tolerant scan, not read from a
                        // valid message.
                        .recoveredMessageId(recoveredMessageId)
                        .checkedAt(now.toString())
                        .tool(tool())
                        .detectors(detectorIds)
                        .build();
        return answer(facts, text, data, now);
    }

    /**
     * A file name as it may appear in an answer or a log line: itself if short and plain, otherwise
     * its hash.
     */
    public static String safeFileName(final String name) {
        return SAFE_FILE_NAME.matcher(name).matches()
                ? name
                : "sha256:"
                        + Redactor.sha256(name.getBytes(StandardCharsets.UTF_8)).substring(0, 12);
    }

    private Tool tool() {
        return Tool.builder().name(TOOL_NAME).version(version).build();
    }

    private Answer answer(
            final MessageFacts facts, final String text, final WireRecord data, final Instant now) {
        final String messageId = "sluice-" + UUID.randomUUID();
        final ObjectNode message = mapper.createObjectNode();
        message.put("messageId", messageId);
        message.put("role", "ROLE_AGENT");
        if (facts.contextId() != null) {
            message.put("contextId", facts.contextId());
        }
        if (facts.taskId() != null) {
            message.put("taskId", facts.taskId());
        }
        final ArrayNode parts = message.putArray("parts");
        parts.addObject().put("text", text).put("mediaType", "text/plain");
        parts.addObject().set("data", tree(data));
        if (facts.messageId() != null) {
            // A2A has no standard field for the relation.
            message.putObject("metadata").put("inReplyToMessageId", facts.messageId());
        }
        return new Answer(FILE_TIME.format(now) + "--" + messageId + ".json", message);
    }

    /** A record of the contract as the A2A message's tree takes it. */
    private JsonNode tree(final WireRecord data) {
        try {
            return mapper.readTree(data.toJson());
        } catch (final JsonProcessingException ex) {
            throw new IllegalStateException("A record's own JSON could not be read", ex);
        }
    }

    private static org.fuin.porelo.contracts.messaging.filter.Finding finding(
            final Finding f, final Verdict verdict) {
        return org.fuin.porelo.contracts.messaging.filter.Finding.builder()
                .ruleId(f.ruleId())
                .stage(f.stage().name())
                .severity(f.severity().name())
                .category(f.category())
                .location(f.location())
                .partIndex((long) f.partIndex())
                .start((long) f.start())
                .end((long) f.end())
                .redactedExcerpt(f.redactedExcerpt())
                .summary(Summary.of(f, verdict))
                .reason(f.reason())
                .detector(f.detector())
                .relatedMessageIds(f.relatedMessageIds().isEmpty() ? null : f.relatedMessageIds())
                .build();
    }

    private static void appendFindings(final StringBuilder text, final List<Finding> findings) {
        int i = 1;
        for (final Finding f : findings) {
            text.append('\n')
                    .append(i++)
                    .append(". [")
                    .append(f.severity())
                    .append("] ")
                    .append(f.ruleId());
            if (f.location() != null) {
                text.append(" at ").append(f.location());
            }
            if (f.start() >= 0) {
                text.append(' ').append(f.start()).append('-').append(f.end());
            }
            if (f.redactedExcerpt() != null) {
                text.append(" (").append(f.redactedExcerpt()).append(')');
            }
            text.append(": ").append(f.reason());
        }
    }
}
