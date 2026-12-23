package org.fuin.porelo.msgsluice.filter;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.fuin.porelo.msgsluice.filter.decision.DecisionModel;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.fuin.porelo.msgsluice.filter.decision.Redactor;
import org.fuin.porelo.msgsluice.filter.decision.Verdict;
import org.fuin.porelo.msgsluice.filter.detect.ContentDetector;
import org.fuin.porelo.msgsluice.filter.detect.DetectorRunner;
import org.fuin.porelo.msgsluice.filter.detect.Masked;
import org.fuin.porelo.msgsluice.filter.detect.TextUnderCheck;
import org.fuin.porelo.msgsluice.filter.io.FileOps;
import org.fuin.porelo.msgsluice.filter.telemetry.Telemetry;
import org.jspecify.annotations.Nullable;

/**
 * Screens the files given to a task before it starts: each file's name and text pass the detectors
 * a message's text meets, and a finding refuses as it would in blocking mode, whatever the
 * configuration says, since nobody holds a given file for a person to release. It moves, copies and
 * writes nothing.
 */
public final class FileScreening {

    /** The most files one call screens: the most files porelo gives one task. */
    public static final int MOST_FILES = 16;

    /** The most bytes of one file: the most porelo gives in one file. */
    public static final int MOST_BYTES = 1024 * 1024;

    /** Where a finding in the file's name sits. */
    static final String NAME_LOCATION = "fileName";

    /** The rule that refuses a file whose name cannot be shown as it is. */
    static final String NAME_NOT_SHOWN = "FRAME/FILE_NAME_NOT_SHOWN";

    /** Where a finding in the file's text sits. */
    static final String TEXT_LOCATION = "text";

    /** A file that could not be screened, so no verdict exists for it. */
    public static final class Unscreened extends Exception {

        private static final long serialVersionUID = 1L;

        Unscreened(final String reason) {
            super(reason);
        }
    }

    /**
     * One file's verdict, safe to print.
     *
     * @param name the name as it may be shown: the base name, or its hash when a rule matched it
     * @param accepted whether the file may be given
     * @param findings every finding that counted, each excerpt redacted
     */
    public record Screened(String name, boolean accepted, List<Finding> findings) {

        /** Checks that nothing is missing. */
        public Screened {
            Objects.requireNonNull(name, "name");
            findings = List.copyOf(findings);
        }

        /**
         * The verdict line porelo reads, then one indented line per finding, which it never reads.
         *
         * @return The lines, without a final line break.
         */
        public String describe() {
            final StringBuilder sb = new StringBuilder(name).append('\t');
            sb.append(accepted ? "ACCEPTED" : "REJECTED\t" + findings.size());
            for (final Finding f : findings) {
                sb.append("\n  [").append(f.severity()).append("] ").append(f.ruleId());
                if (f.location() != null) {
                    sb.append("  ").append(f.location());
                }
                if (f.start() >= 0) {
                    sb.append(' ').append(f.start()).append('-').append(f.end());
                }
                if (f.redactedExcerpt() != null) {
                    sb.append("  ").append(f.redactedExcerpt());
                }
            }
            return sb.toString();
        }
    }

    private final DetectorRunner detectors;

    private final DecisionModel decisionModel;

    private final Telemetry telemetry;

    /**
     * Constructor.
     *
     * @param config The configuration whose decision rules and redaction apply.
     * @param detectors The detectors for prose, which a given file is.
     * @param telemetry Records each file judged, and one that cannot be screened.
     */
    public FileScreening(
            final FilterConfig config,
            final List<ContentDetector> detectors,
            final Telemetry telemetry) {
        Objects.requireNonNull(config, "config");
        this.detectors = new DetectorRunner(detectors, new Redactor(config.redaction()));
        this.decisionModel = new DecisionModel(config.decision());
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
    }

    /**
     * Screens files, all of them read before any verdict is given.
     *
     * @param files The files, in the order their verdicts are given.
     * @return One verdict per file, in that order.
     * @throws Unscreened When a file cannot be screened; the reason names it by its position only.
     */
    public List<Screened> screen(final List<Path> files) throws Unscreened {
        Objects.requireNonNull(files, "files");
        if (files.size() > MOST_FILES) {
            throw new Unscreened("at most " + MOST_FILES + " files are screened at once");
        }
        final List<String> texts = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            final long begun = telemetry.begin();
            try {
                texts.add(read(files.get(i), i + 1));
            } catch (final Unscreened ex) {
                telemetry.judged(begun, Outcome.ERROR.name(), true, List.of());
                throw ex;
            }
        }
        final List<Screened> screened = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            final long begun = telemetry.begin();
            final Screened verdict =
                    screened(String.valueOf(files.get(i).getFileName()), texts.get(i));
            telemetry.judged(
                    begun,
                    (verdict.accepted() ? Outcome.ACCEPTED : Outcome.REJECTED).name(),
                    false,
                    Finding.rules(verdict.findings()));
            screened.add(verdict);
        }
        return screened;
    }

    private Screened screened(final String name, final String text) {
        final List<Finding> inName =
                detectors.run(List.of(new TextUnderCheck(NAME_LOCATION, -1, name)));
        // A pin's hash passes the detectors unchecked, so it is never repeated either.
        final boolean shown = inName.isEmpty() && showable(name) && !Masked.holdsPin(name);
        final List<Finding> findings = new ArrayList<>(inName);
        if (!shown) {
            findings.add(
                    Finding.frame(
                            NAME_NOT_SHOWN,
                            NAME_LOCATION,
                            -1,
                            "The file name cannot be shown as it is, so the file is refused.",
                            "screening"));
        }
        findings.addAll(detectors.run(List.of(new TextUnderCheck(TEXT_LOCATION, -1, text))));
        final Verdict verdict = decisionModel.decide(findings, true);
        return new Screened(shown ? name : hashed(name), verdict.accepted(), verdict.findings());
    }

    /**
     * Whether a name can stand at the start of its verdict line as it is: no leading blank, which
     * would read as a finding's line, and no control, format or line-breaking character.
     */
    static boolean showable(final String name) {
        return !name.isEmpty()
                && !Character.isWhitespace(name.codePointAt(0))
                && name.codePoints()
                        .noneMatch(
                                c ->
                                        Character.isISOControl(c)
                                                || Character.getType(c) == Character.FORMAT
                                                || (Character.isWhitespace(c) && c != ' '));
    }

    private static String hashed(final String name) {
        return "sha256-" + Redactor.sha256(name.getBytes(StandardCharsets.UTF_8)).substring(0, 12);
    }

    /** One file's text, read only from a plain file with one name, whole and strict UTF-8. */
    private static String read(final Path file, final int position) throws Unscreened {
        final String which = "--screen " + position;
        try {
            return readChecked(file, which);
        } catch (final IOException ex) {
            // Its message names the path, and a name is text a rule may match.
            throw new Unscreened(which + " could not be read: " + ex.getClass().getSimpleName());
        }
    }

    private static String readChecked(final Path file, final String which)
            throws Unscreened, IOException {
        final FileOps.Stamp stamp = FileOps.stamp(file);
        if (stamp == null) {
            throw new Unscreened(which + " names no file");
        }
        if (!stamp.plain()) {
            throw new Unscreened(which + " is not a plain file with one name, so it is not read");
        }
        final byte[] bytes = stamp.size() > MOST_BYTES ? null : readAtMost(file, MOST_BYTES);
        if (bytes == null) {
            throw new Unscreened(which + " has more than " + MOST_BYTES + " bytes");
        }
        if (!stamp.equals(FileOps.stamp(file))) {
            throw new Unscreened(which + " changed while it was read");
        }
        return strictUtf8(bytes, which);
    }

    /**
     * The file's bytes through one channel opened without following a link, or {@code null} once it
     * holds more than {@code max}: reading stops there, so a file that keeps growing ends it.
     */
    private static byte @Nullable [] readAtMost(final Path file, final int max) throws IOException {
        final ByteBuffer buffer = ByteBuffer.allocate(max + 1);
        try (FileChannel channel =
                FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
                // Read on until the end, or one byte past the most.
            }
        }
        if (buffer.position() > max) {
            return null;
        }
        return java.util.Arrays.copyOf(buffer.array(), buffer.position());
    }

    /**
     * Strict UTF-8, as a message is read: no byte-order mark and no NUL, which is how UTF-16 and
     * UTF-32 text look when read as UTF-8 and which would split every token a detector looks for.
     */
    private static String strictUtf8(final byte[] bytes, final String which) throws Unscreened {
        final boolean bom =
                bytes.length >= 3
                        && (bytes[0] & 0xff) == 0xEF
                        && (bytes[1] & 0xff) == 0xBB
                        && (bytes[2] & 0xff) == 0xBF;
        boolean nul = false;
        for (final byte b : bytes) {
            nul |= b == 0;
        }
        if (bom || nul) {
            throw new Unscreened(which + " is not UTF-8 text");
        }
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (final CharacterCodingException ex) {
            throw new Unscreened(which + " is not UTF-8 text");
        }
    }
}
