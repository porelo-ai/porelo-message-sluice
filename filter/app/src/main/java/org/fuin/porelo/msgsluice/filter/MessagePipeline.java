package org.fuin.porelo.msgsluice.filter;

import static org.fuin.porelo.msgsluice.filter.MessageSluice.FILE_NAME_LOCATION;
import static org.fuin.porelo.msgsluice.filter.MessageSluice.MAX_NAME_LENGTH;
import static org.fuin.porelo.msgsluice.filter.MessageSluice.hashedName;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.msgsluice.filter.MessageSluice.FileResult;
import org.fuin.porelo.msgsluice.filter.MessageSluice.Outcome;
import org.fuin.porelo.msgsluice.filter.a2a.A2aReader;
import org.fuin.porelo.msgsluice.filter.a2a.EnvelopeCheck;
import org.fuin.porelo.msgsluice.filter.a2a.EnvelopeResult;
import org.fuin.porelo.msgsluice.filter.a2a.MessageFacts;
import org.fuin.porelo.msgsluice.filter.a2a.Unprocessable;
import org.fuin.porelo.msgsluice.filter.decision.DecisionModel;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.fuin.porelo.msgsluice.filter.decision.Redactor;
import org.fuin.porelo.msgsluice.filter.decision.Severity;
import org.fuin.porelo.msgsluice.filter.decision.Verdict;
import org.fuin.porelo.msgsluice.filter.detect.ContentDetector;
import org.fuin.porelo.msgsluice.filter.detect.DetectorRunner;
import org.fuin.porelo.msgsluice.filter.detect.Masked;
import org.fuin.porelo.msgsluice.filter.detect.TextUnderCheck;
import org.fuin.porelo.msgsluice.filter.io.FileOps;
import org.fuin.porelo.msgsluice.filter.io.MessageArchive;
import org.fuin.porelo.msgsluice.filter.io.SshSignature;
import org.jspecify.annotations.Nullable;

/** Checks one message, writes its answer, and files the checked bytes. */
final class MessagePipeline {

    private static final Pattern MESSAGE_FILE_NAME =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0," + (MAX_NAME_LENGTH - 6) + "}\\.json");

    /** The SHA-256 of no bytes: what an answer names as the hash of a file that was not read. */
    private static final String NOTHING_READ = Redactor.sha256(new byte[0]);

    private final FilterConfig config;

    private final A2aReader reader = new A2aReader();

    private final EnvelopeCheck envelope;

    private final DetectorRunner detectors;

    private final DecisionModel decisionModel;

    private final Answers answers;

    private final Clock clock;

    private final Consumer<String> log;

    /** Answers written for a name and its bytes that could not be filed yet, by that key. */
    private final Map<String, String> answered = new HashMap<>();

    MessagePipeline(
            final FilterConfig config,
            final List<ContentDetector> detectors,
            final List<ContentDetector> codeDetectors,
            final Clock clock,
            final Consumer<String> log) {
        this.config = Objects.requireNonNull(config, "config");
        this.envelope = new EnvelopeCheck(config.check());
        this.detectors =
                new DetectorRunner(detectors, codeDetectors, new Redactor(config.redaction()));
        this.decisionModel = new DecisionModel(config.decision());
        this.answers =
                new Answers(
                        reader.mapper(),
                        MessageSluice.version(),
                        Stream.concat(detectors.stream(), codeDetectors.stream())
                                .map(ContentDetector::id)
                                .distinct()
                                .toList());
        this.clock = Objects.requireNonNull(clock, "clock");
        this.log = Objects.requireNonNull(log, "log");
    }

    /**
     * How a log line names a file: its safe name when it has a message name's shape and the
     * detectors found nothing in it, else its hash.
     */
    String displayName(final String name) {
        return checkName(name).display();
    }

    /** One file, or {@code null} if it was gone before its turn came. */
    @Nullable FileResult process(final Path file, final MessageArchive archive, final boolean dry) {
        final String name = file.getFileName().toString();
        // Until the name has been checked it is not shown.
        String display = hashedName(name);
        final Instant now = clock.instant();
        try {
            final FileOps.Stamp stamp = FileOps.stamp(file);
            if (stamp == null) {
                return null;
            }
            if (!stamp.plain()) {
                final NameCheck checked = checkName(name);
                display = checked.display();
                return refuseNonPlainFile(file, checked, now, dry);
            }
            final FileOps.Content content;
            try {
                content = FileOps.read(file, config.check().maxFileSizeBytes());
            } catch (final NoSuchFileException ex) {
                return null;
            }
            if (!stamp.equals(FileOps.stamp(file))) {
                final FileResult result =
                        new FileResult(
                                display,
                                Outcome.SET_ASIDE,
                                List.of(),
                                null,
                                "changed while being read");
                log.accept(result.describe());
                return result;
            }
            final NameCheck checked = checkName(name);
            display = checked.display();
            if (!checked.plain()) {
                return unprocessable(
                        file,
                        stamp,
                        checked.kept(),
                        display,
                        content,
                        null,
                        new Unprocessable(
                                "UNPROCESSABLE/FILE_NAME",
                                "The file name is not 1 to "
                                        + MAX_NAME_LENGTH
                                        + " letters, digits, '.', '_' and '-' starting with a letter or digit and ending "
                                        + "in .json."),
                        now,
                        dry);
            }

            final Path signaturePath = file.resolveSibling(name + FileOps.SIGNATURE_SUFFIX);
            final FileOps.Stamp signatureStamp = FileOps.stamp(signaturePath);
            byte[] signature = null;
            if (signatureStamp != null) {
                final FileOps.Content read =
                        signatureStamp.plain() && signatureStamp.size() <= SshSignature.MAX_BYTES
                                ? FileOps.read(signaturePath, SshSignature.MAX_BYTES)
                                : null;
                // It is filed beside an accepted message, so it must be a signature and nothing
                // else.
                if (read == null
                        || read.bytes() == null
                        || !signatureStamp.equals(FileOps.stamp(signaturePath))
                        || !SshSignature.isPorelos(read.bytes())) {
                    return unprocessable(
                            file,
                            stamp,
                            checked.kept(),
                            display,
                            content,
                            null,
                            new Unprocessable(
                                    "UNPROCESSABLE/SIGNATURE_UNUSABLE",
                                    "The file beside the message is not a plain file "
                                            + "holding an SSH signature as Porelo writes it."),
                            now,
                            dry);
                }
                signature = read.bytes();
            }

            final byte[] bytes = content.bytes();
            if (bytes == null) {
                return unprocessable(
                        file,
                        stamp,
                        checked.kept(),
                        display,
                        content,
                        null,
                        new Unprocessable(
                                "UNPROCESSABLE/FILE_TOO_LARGE",
                                "The file has "
                                        + content.size()
                                        + " bytes; at most "
                                        + config.check().maxFileSizeBytes()
                                        + " are read."),
                        now,
                        dry);
            }
            final EnvelopeResult result;
            try {
                final JsonNode root = reader.parse(bytes);
                result = envelope.check(root);
            } catch (final Unprocessable ex) {
                return unprocessable(
                        file,
                        stamp,
                        checked.kept(),
                        display,
                        content,
                        recoverMessageId(bytes),
                        ex,
                        now,
                        dry);
            }

            final List<Finding> findings = new ArrayList<>(result.findings());
            final String messageId = result.facts().messageId();
            if (messageId != null
                    && archive.contains(messageId)
                    && !dry
                    && filedBefore(name, bytes, signature)) {
                return finishFiledMessage(file, stamp, signatureStamp, display);
            }
            if (messageId != null && archive.contains(messageId)) {
                findings.add(
                        Finding.envelope(
                                "ENVELOPE/DUPLICATE_MESSAGE_ID",
                                Severity.BLOCKING,
                                "messageId",
                                -1,
                                "A message with this id was processed already. A new message needs a new id."));
            }
            final Assessment assessment = assess(result, findings, checked, now);
            final Verdict verdict = assessment.verdict();
            final Answers.Answer answer = assessment.answer();

            String answerFile = null;
            String note =
                    verdict.accepted() && verdict.wouldReject()
                            ? "reporting: blocking mode would refuse it"
                            : "";
            if (!dry) {
                final String key = name + "\n" + content.sha256();
                // A message blocking would have refused is always answered: the answer is how the
                // host learns it
                // was flagged, and switching receipts off is about clean messages only.
                if (!verdict.accepted() || verdict.wouldReject() || config.receiptOnApproval()) {
                    answerFile = answerOnce(key, answer);
                }
                // What passes, passes as it came, name included; what is refused keeps no name a
                // rule matched.
                FileOps.writeWithSignature(
                        verdict.accepted() ? config.accepted() : config.rejected(),
                        verdict.accepted() ? name : checked.kept(),
                        bytes,
                        signature);
                answered.remove(key);
                if (messageId != null) {
                    archive.add(messageId);
                }
                final boolean removed =
                        FileOps.deleteWithSignatureIfUnchanged(file, stamp, signatureStamp);
                if (!removed) {
                    note =
                            (note.isEmpty() ? "" : note + "; ")
                                    + "changed after it was checked, so the original stays for the next pass";
                }
            }
            final FileResult fileResult =
                    new FileResult(
                            display,
                            verdict.accepted() ? Outcome.ACCEPTED : Outcome.REJECTED,
                            verdict.findings(),
                            answerFile,
                            note);
            log.accept(fileResult.describe());
            return fileResult;
        } catch (final IOException | RuntimeException ex) {
            // The exception's message may name a path, never content; still, only its type goes to
            // the log.
            final FileResult fileResult =
                    new FileResult(
                            display,
                            Outcome.ERROR,
                            List.of(),
                            null,
                            "technical error: " + ex.getClass().getSimpleName());
            log.accept(fileResult.describe());
            return fileResult;
        }
    }

    /** Refuses a link, a file with a second name or a special file without reading it. */
    private FileResult refuseNonPlainFile(
            final Path file, final NameCheck checked, final Instant now, final boolean dry)
            throws IOException {
        // Neither a link's target nor a second name's inode was put here by the host, so
        // neither is read.
        return unprocessable(
                file,
                null,
                checked.kept(),
                checked.display(),
                new FileOps.Content(new byte[0], 0, NOTHING_READ),
                null,
                new Unprocessable(
                        "UNPROCESSABLE/NOT_A_PLAIN_FILE",
                        "It is not a plain file. A link, a "
                                + "file with a second name or a special file is not read."),
                now,
                dry);
    }

    /** Finishes a message that a pass filed already but did not remove from incoming/. */
    private FileResult finishFiledMessage(
            final Path file,
            final FileOps.Stamp stamp,
            final FileOps.@Nullable Stamp signatureStamp,
            final String display)
            throws IOException {
        // A pass ended between filing and removing it: what is in accepted/ is this very
        // message, so it is finished, not refused as its own duplicate.
        final boolean removed = FileOps.deleteWithSignatureIfUnchanged(file, stamp, signatureStamp);
        final FileResult fileResult =
                new FileResult(
                        display,
                        Outcome.ACCEPTED,
                        List.of(),
                        null,
                        removed
                                ? "filed already by a pass that ended before removing it"
                                : "filed already; changed since, so the original stays for the next pass");
        log.accept(fileResult.describe());
        return fileResult;
    }

    private record Assessment(Verdict verdict, Answers.Answer answer) {}

    /**
     * Runs the detectors unless a finding so far already refuses, decides the verdict and builds
     * the answer.
     *
     * @param findings the findings so far; the name's findings and the detectors' are added to it
     */
    private Assessment assess(
            final EnvelopeResult result,
            final List<Finding> findings,
            final NameCheck checked,
            final Instant now) {
        findings.addAll(checked.findings());
        // With a blocking envelope finding the verdict stands before a character of text is
        // analyzed.
        final boolean detectorsRun =
                findings.stream()
                        .noneMatch(
                                f ->
                                        f.stage().alwaysRefuses()
                                                && f.severity() == Severity.BLOCKING);
        if (detectorsRun) {
            findings.addAll(detectors.run(result.texts()));
        }
        final List<Finding> judged = result.withKeysHidden(findings, detectorsRun);
        final Verdict verdict = decisionModel.decide(judged, config.blocking());
        final Answers.Answer answer =
                answers.verdict(
                        result.echoable(detectorsRun ? judged : withIdsChecked(judged, result)),
                        verdict,
                        config.blocking(),
                        now);

        return new Assessment(verdict, answer);
    }

    /**
     * A message's file name travels with it, so it is checked like any text in it: it must be
     * plain, and the detectors must find nothing in it before it is repeated anywhere.
     *
     * @param plain whether it matches the pattern of a message file name
     * @param findings what the detectors found in it
     * @param kept the name it is kept under when refused
     * @param display how a log line names it
     */
    private record NameCheck(boolean plain, List<Finding> findings, String kept, String display) {}

    private NameCheck checkName(final String name) {
        final boolean plain = MESSAGE_FILE_NAME.matcher(name).matches();
        final List<Finding> findings =
                plain
                        ? detectors.run(List.of(new TextUnderCheck(FILE_NAME_LOCATION, -1, name)))
                        : List.of();
        final boolean shown = plain && findings.isEmpty();
        return new NameCheck(
                plain,
                findings,
                shown ? name : hashedName(name),
                shown ? Answers.safeFileName(name) : hashedName(name));
    }

    /**
     * @param stamp the file's stamp when it was read, or {@code null} for one that was not read at
     *     all
     * @param keptName the name it is kept under in {@code error/} and shown under in the answer:
     *     its own, unless that is what must not be repeated
     */
    private FileResult unprocessable(
            final Path file,
            final FileOps.@Nullable Stamp stamp,
            final String keptName,
            final String display,
            final FileOps.Content content,
            final @Nullable String recoveredId,
            final Unprocessable ex,
            final Instant now,
            final boolean dry)
            throws IOException {
        final Answers.Answer answer =
                answers.unprocessable(
                        ex.ruleId(),
                        ex.reason(),
                        keptName,
                        content.sha256(),
                        content.size(),
                        recoveredId,
                        MessageFacts.NONE,
                        now);
        String answerFile = null;
        if (!dry) {
            final String key = file.getFileName() + "\n" + content.sha256();
            answerFile = answerOnce(key, answer);
            final Path moved = keep(file, stamp, keptName, content);
            answered.remove(key);
            FileOps.writeAtomically(
                    config.error(),
                    moved.getFileName() + ".error.txt",
                    (ex.ruleId() + "\n" + ex.reason() + "\nsha256 " + content.sha256() + "\n")
                            .getBytes(StandardCharsets.UTF_8));
        }
        final FileResult result =
                new FileResult(
                        display,
                        Outcome.UNPROCESSABLE,
                        List.of(
                                Finding.envelope(
                                        ex.ruleId(), Severity.BLOCKING, null, -1, ex.reason())),
                        answerFile,
                        "");
        log.accept(result.describe());
        return result;
    }

    /**
     * Keeps a file that is no message in {@code error/}. What was read is kept as it was read - the
     * bytes, never the file they came from, which may have been changed or replaced by a link since
     * - and the original goes only if it is still what was read; changed, it stays for the next
     * pass. A file that was not read - a link, a second name, a special file - or not read whole is
     * moved as it is, a link as a link, never followed.
     */
    private Path keep(
            final Path file,
            final FileOps.@Nullable Stamp stamp,
            final String keptName,
            final FileOps.Content content)
            throws IOException {
        final byte[] bytes = content.bytes();
        if (stamp == null || bytes == null) {
            return FileOps.moveWithSignature(file, config.error(), keptName);
        }
        return FileOps.keepAsRead(file, stamp, bytes, config.error(), keptName);
    }

    /**
     * Writes an answer unless this process already wrote one for the same name and bytes that is
     * still there. A message that cannot be filed is tried again on every pass, and would otherwise
     * be answered on every pass.
     */
    private String answerOnce(final String key, final Answers.Answer answer) throws IOException {
        final String earlier = answered.get(key);
        if (earlier != null
                && Files.exists(config.feedback().resolve(earlier), LinkOption.NOFOLLOW_LINKS)) {
            return earlier;
        }
        final String written = write(answer);
        answered.put(key, written);
        return written;
    }

    /**
     * Whether {@code accepted/} holds exactly these bytes under this name, with exactly this
     * signature or none: what a pass that ended between filing and removing the original leaves.
     */
    private boolean filedBefore(
            final String name, final byte[] bytes, final byte @Nullable [] signature)
            throws IOException {
        final Path filed = config.accepted().resolve(name);
        final Path filedSignature = config.accepted().resolve(name + FileOps.SIGNATURE_SUFFIX);
        return sameBytes(filed, bytes)
                && (signature == null
                        ? !Files.exists(filedSignature, LinkOption.NOFOLLOW_LINKS)
                        : sameBytes(filedSignature, signature));
    }

    private static boolean sameBytes(final Path file, final byte[] bytes) throws IOException {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                && Files.size(file) == bytes.length
                && Arrays.equals(Files.readAllBytes(file), bytes);
    }

    /**
     * The findings and what the detectors find in the ids, for an envelope refused before they ran:
     * an id the answer echoes is checked as text either way, since it could be a payload too.
     */
    private List<Finding> withIdsChecked(
            final List<Finding> findings, final EnvelopeResult result) {
        final List<TextUnderCheck> ids = new ArrayList<>();
        final MessageFacts facts = result.facts();
        final String messageId = facts.messageId();
        final String contextId = facts.contextId();
        final String taskId = facts.taskId();
        if (messageId != null) {
            ids.add(new TextUnderCheck("messageId", -1, messageId));
        }
        if (contextId != null) {
            ids.add(new TextUnderCheck("contextId", -1, contextId));
        }
        if (taskId != null) {
            ids.add(new TextUnderCheck("taskId", -1, taskId));
        }
        final List<Finding> all = new ArrayList<>(findings);
        all.addAll(detectors.run(ids));
        return all;
    }

    /**
     * A recovered id is echoed only if no detector finds anything in it and it holds no pin, whose
     * hash the detectors pass unchecked: it could be a payload too.
     */
    private @Nullable String recoverMessageId(final byte[] bytes) {
        final String id = A2aReader.recoverMessageId(bytes);
        return id == null
                        || Masked.holdsPin(id)
                        || !detectors
                                .run(List.of(new TextUnderCheck("messageId", -1, id)))
                                .isEmpty()
                ? null
                : id;
    }

    private String write(final Answers.Answer answer) throws IOException {
        final byte[] bytes =
                reader.mapper()
                        .writerWithDefaultPrettyPrinter()
                        .writeValueAsBytes(answer.message());
        return FileOps.writeAtomically(config.feedback(), answer.fileName(), bytes)
                .getFileName()
                .toString();
    }
}
