package org.fuin.porelo.msgsluice.filter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchService;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.fuin.porelo.msgsluice.filter.decision.Redactor;
import org.fuin.porelo.msgsluice.filter.detect.ContentDetector;
import org.fuin.porelo.msgsluice.filter.io.DirectoryLock;
import org.fuin.porelo.msgsluice.filter.io.FileOps;
import org.fuin.porelo.msgsluice.filter.io.MessageArchive;
import org.jspecify.annotations.Nullable;

/**
 * The filter: reads every message in {@code incoming/}, judges it, answers, and files it - into
 * {@code accepted/}, {@code rejected/} or {@code error/}. It owns no queue and never learns which
 * transport carries a message.
 *
 * <p>What is filed into {@code accepted/} or {@code rejected/} is written from the bytes that were
 * checked, and the original is deleted only if it is unchanged since: a file in {@code incoming/}
 * can be rewritten, or be a second name for another file, after it was read.
 *
 * <p>Per message the answer is written before the message is filed. A crash in between leaves the
 * message to be processed again - at worst a second answer, never a message silently swallowed. A
 * message that cannot be filed is answered once by this process however often it is tried.
 */
public final class MessageSluice {

    /**
     * How long a message file name may be. The name travels with the message to the peer, so it is
     * kept short and plain; the length leaves room for a transport's {@code <account>--} in front
     * of a timestamp and a UUID.
     */
    static final int MAX_NAME_LENGTH = 128;

    static final String FILE_NAME_LOCATION = "fileName";

    private final FilterConfig config;

    private final MailboxLayout layout;

    private final MessagePipeline pipeline;

    private final Pause pause;

    /** Judges prose and source code with the same detectors. */
    public MessageSluice(
            final FilterConfig config,
            final List<ContentDetector> detectors,
            final Clock clock,
            final Consumer<String> log) {
        this(config, detectors, detectors, clock, log, Thread::sleep);
    }

    /**
     * @param detectors those that judge prose
     * @param codeDetectors those that judge source code
     */
    public MessageSluice(
            final FilterConfig config,
            final List<ContentDetector> detectors,
            final List<ContentDetector> codeDetectors,
            final Clock clock,
            final Consumer<String> log) {
        this(config, detectors, codeDetectors, clock, log, Thread::sleep);
    }

    MessageSluice(
            final FilterConfig config,
            final List<ContentDetector> detectors,
            final Clock clock,
            final Consumer<String> log,
            final Pause pause) {
        this(config, detectors, detectors, clock, log, pause);
    }

    MessageSluice(
            final FilterConfig config,
            final List<ContentDetector> detectors,
            final List<ContentDetector> codeDetectors,
            final Clock clock,
            final Consumer<String> log,
            final Pause pause) {
        this.config = Objects.requireNonNull(config, "config");
        this.pipeline = new MessagePipeline(config, detectors, codeDetectors, clock, log);
        this.layout = new MailboxLayout(config);
        this.pause = Objects.requireNonNull(pause, "pause");
    }

    /**
     * The version this build carries, or {@code development} when run from classes rather than a
     * jar.
     */
    public static String version() {
        final String version = MessageSluice.class.getPackage().getImplementationVersion();
        return version == null ? "development" : version;
    }

    /**
     * Every directory must exist and be a directory, not a link to one, and the two that hold
     * clear-text secrets must be readable by their owner only. The filter creates nothing: a
     * directory that is missing means the host set it up wrongly. What each one is - its device and
     * inode - is remembered, and every pass checks it again, so a directory replaced since, or
     * reached through a parent that was, is never written into.
     */
    public void checkDirectories() throws ConfigException {
        layout.checkDirectories();
    }

    /**
     * The mailbox's use case: checks the directories, says it {@code started}, takes the instance
     * lock and runs one pass, or a watch that ends once the lock is lost.
     *
     * @param watch whether to watch, as {@link #watch(Consumer, PassCheck)} does, rather than run
     *     one pass
     * @param started called once the directories passed, before the lock is taken
     * @param each the single pass, or every pass of a watch that found something, while the lock is
     *     still held
     * @return the single pass's summary, or {@code null} after a watch
     * @throws ConfigException when a directory is not what {@link #checkDirectories} requires
     * @throws DirectoryLock.LockedException when another instance holds the lock; nothing moved
     * @throws IOException when a pass fails on a directory or a watch loses the lock
     */
    public @Nullable RunSummary serve(
            final boolean watch, final Runnable started, final Consumer<RunSummary> each)
            throws ConfigException, IOException, DirectoryLock.LockedException {
        checkDirectories();
        started.run();
        try (DirectoryLock lock = DirectoryLock.acquire(config.lock())) {
            if (watch) {
                watch(each, lock::stillHeld);
                return null;
            }
            final RunSummary summary = runOnce();
            each.accept(summary);
            return summary;
        }
    }

    /** One pass over everything in {@code incoming/}. */
    public RunSummary runOnce() throws IOException {
        layout.sameDirectories();
        final long started = System.nanoTime();
        final List<FileResult> results = new ArrayList<>();
        final MessageArchive archive =
                MessageArchive.scan(
                        List.of(config.accepted(), config.rejected(), config.corpus()),
                        config.check().maxFileSizeBytes());
        for (final Path file : stableFiles(results)) {
            final FileResult result = pipeline.process(file, archive, false);
            if (result != null) {
                results.add(result);
            }
        }
        return new RunSummary(results, Duration.ofNanos(System.nanoTime() - started));
    }

    /** Checks one file and moves nothing, writes nothing. For diagnosis. */
    public FileResult dryRun(final Path file) throws IOException {
        final FileResult result =
                pipeline.process(
                        file,
                        MessageArchive.scan(List.of(), config.check().maxFileSizeBytes()),
                        true);
        if (result == null) {
            throw new NoSuchFileException(file.toString());
        }
        return result;
    }

    /**
     * Runs a pass whenever something arrives, and at least every {@code watchInterval}, until the
     * thread is interrupted. A pass that fails on a directory ends the watch: a filter that
     * silently checks less is indistinguishable from one that works.
     */
    public void watch(final Consumer<RunSummary> each) throws IOException {
        watch(each, () -> {});
    }

    /** What must still hold before each pass of a watch, or the watch ends. */
    @FunctionalInterface
    public interface PassCheck {
        void check() throws IOException;
    }

    /**
     * Runs a pass as {@link #watch(Consumer)} does, each one only after {@code beforeEachPass}
     * passed - the instance lock still held.
     */
    public void watch(final Consumer<RunSummary> each, final PassCheck beforeEachPass)
            throws IOException {
        try (WatchService watcher = config.incoming().getFileSystem().newWatchService()) {
            config.incoming()
                    .register(
                            watcher,
                            StandardWatchEventKinds.ENTRY_CREATE,
                            StandardWatchEventKinds.ENTRY_MODIFY);
            while (!Thread.currentThread().isInterrupted()) {
                beforeEachPass.check();
                final RunSummary summary = runOnce();
                if (!summary.results().isEmpty()) {
                    each.accept(summary);
                }
                final var key =
                        watcher.poll(config.watchInterval().toMillis(), TimeUnit.MILLISECONDS);
                if (key != null) {
                    key.pollEvents();
                    key.reset();
                }
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * The {@code *.json} entries whose size did not change over {@code stabilityDelay}. A file
     * still growing is set aside for the next pass rather than parsed half-written. Dot files and
     * other suffixes are ignored, which is where a deliverer's {@code .tmp} and {@code .part} files
     * are. A link or a special file is kept, so that it is refused rather than silently left lying;
     * a file gone meanwhile is simply gone.
     */
    private List<Path> stableFiles(final List<FileResult> results) throws IOException {
        final Map<Path, Long> sizes = new LinkedHashMap<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(config.incoming(), "*.json")) {
            final List<Path> sorted = new ArrayList<>();
            files.forEach(sorted::add);
            sorted.sort(null);
            for (final Path file : sorted) {
                if (file.getFileName().toString().startsWith(".")) {
                    continue;
                }
                final FileOps.Stamp stamp = FileOps.stamp(file);
                if (stamp != null && !stamp.directory()) {
                    sizes.put(file, stamp.size());
                }
            }
        }
        if (sizes.isEmpty() || config.stabilityDelay().isZero()) {
            return List.copyOf(sizes.keySet());
        }
        try {
            pause.pause(config.stabilityDelay());
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return List.of();
        }
        final List<Path> stable = new ArrayList<>();
        for (final Map.Entry<Path, Long> e : sizes.entrySet()) {
            final FileOps.Stamp stamp = FileOps.stamp(e.getKey());
            if (stamp == null) {
                continue;
            }
            if (stamp.size() == e.getValue()) {
                stable.add(e.getKey());
            } else {
                results.add(
                        new FileResult(
                                pipeline.displayName(e.getKey().getFileName().toString()),
                                Outcome.SET_ASIDE,
                                List.of(),
                                null,
                                "still being written"));
            }
        }
        return stable;
    }

    /**
     * A name that says which file it was to whoever has the original, and nothing to anybody else.
     */
    static String hashedName(final String name) {
        return "sha256-"
                + Redactor.sha256(name.getBytes(StandardCharsets.UTF_8)).substring(0, 12)
                + ".json";
    }

    /** Waits out the stability delay; a test puts a change to a file at exactly that moment. */
    interface Pause {
        void pause(Duration delay) throws InterruptedException;
    }

    /** What became of one file. */
    public enum Outcome {
        ACCEPTED,
        REJECTED,
        UNPROCESSABLE,
        ERROR,
        SET_ASIDE
    }

    /**
     * One file's result, safe to log: the name is shown only if it is plain, and every excerpt is
     * redacted.
     *
     * @param name the file's name as it may be shown
     * @param outcome what became of it
     * @param findings the findings that counted
     * @param answerFile the answer written to {@code feedback/}, or {@code null}
     * @param note anything else worth a line
     */
    public record FileResult(
            String name,
            Outcome outcome,
            List<Finding> findings,
            @Nullable String answerFile,
            String note) {

        public FileResult {
            findings = List.copyOf(findings);
        }

        /** The log line: outcome, then one indented line per finding. */
        public String describe() {
            final StringBuilder sb = new StringBuilder();
            sb.append(name).append("   ").append(outcome);
            if (!findings.isEmpty()) {
                sb.append("  (")
                        .append(findings.size())
                        .append(findings.size() == 1 ? " finding)" : " findings)");
            }
            if (!note.isEmpty()) {
                sb.append("  ").append(note);
            }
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
            if (answerFile != null) {
                sb.append("\n  answer → feedback/").append(answerFile);
            }
            return sb.toString();
        }
    }

    /**
     * One pass.
     *
     * @param results every file's result, in the order they were processed
     * @param elapsed how long the pass took
     */
    public record RunSummary(List<FileResult> results, Duration elapsed) {

        public RunSummary {
            results = List.copyOf(results);
        }

        public long count(final Outcome outcome) {
            return results.stream().filter(r -> r.outcome() == outcome).count();
        }

        /** 0 when everything was accepted, 1 when something was refused, 2 on a technical error. */
        public int exitCode() {
            if (count(Outcome.ERROR) > 0) {
                return 2;
            }
            return count(Outcome.REJECTED) + count(Outcome.UNPROCESSABLE) > 0 ? 1 : 0;
        }

        public String describe() {
            return "Summary: "
                    + results.size()
                    + " files - "
                    + count(Outcome.ACCEPTED)
                    + " accepted, "
                    + count(Outcome.REJECTED)
                    + " rejected, "
                    + count(Outcome.UNPROCESSABLE)
                    + " unprocessable, "
                    + count(Outcome.ERROR)
                    + " errors, "
                    + count(Outcome.SET_ASIDE)
                    + " set aside   ("
                    + elapsed.toMillis()
                    + " ms)";
        }
    }
}
