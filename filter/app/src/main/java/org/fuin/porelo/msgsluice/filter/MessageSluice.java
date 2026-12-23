package org.fuin.porelo.msgsluice.filter;

import java.io.IOException;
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
import org.fuin.porelo.msgsluice.filter.detect.ContentDetector;
import org.fuin.porelo.msgsluice.filter.io.DirectoryLock;
import org.fuin.porelo.msgsluice.filter.io.FileOps;
import org.fuin.porelo.msgsluice.filter.io.MessageArchive;
import org.fuin.porelo.msgsluice.filter.telemetry.Telemetry;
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

    private final FilterConfig config;

    private final MailboxLayout layout;

    private final MessagePipeline pipeline;

    private final Pause pause;

    private final NextEvent nextEvent;

    private final Telemetry telemetry;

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
        this(config, detectors, codeDetectors, clock, log, Telemetry.off());
    }

    /**
     * @param detectors those that judge prose
     * @param codeDetectors those that judge source code
     * @param telemetry records each message judged
     */
    public MessageSluice(
            final FilterConfig config,
            final List<ContentDetector> detectors,
            final List<ContentDetector> codeDetectors,
            final Clock clock,
            final Consumer<String> log,
            final Telemetry telemetry) {
        this(
                config,
                detectors,
                codeDetectors,
                clock,
                log,
                Thread::sleep,
                MessageSluice::pollOnce,
                telemetry);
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
        this(
                config,
                detectors,
                codeDetectors,
                clock,
                log,
                pause,
                MessageSluice::pollOnce,
                Telemetry.off());
    }

    MessageSluice(
            final FilterConfig config,
            final List<ContentDetector> detectors,
            final List<ContentDetector> codeDetectors,
            final Clock clock,
            final Consumer<String> log,
            final Pause pause,
            final NextEvent nextEvent,
            final Telemetry telemetry) {
        this.config = Objects.requireNonNull(config, "config");
        this.pipeline = new MessagePipeline(config, detectors, codeDetectors, clock, log);
        this.layout = new MailboxLayout(config);
        this.pause = Objects.requireNonNull(pause, "pause");
        this.nextEvent = Objects.requireNonNull(nextEvent, "nextEvent");
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
    }

    /**
     * The version this build carries, or {@code development} when run from classes rather than a
     * jar.
     */
    public static String version() {
        return FilterVersion.version();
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
            final long begun = telemetry.begin();
            final FileResult result = pipeline.process(file, archive, false);
            if (result != null) {
                telemetry.judged(
                        begun,
                        result.outcome().name(),
                        result.outcome() == Outcome.ERROR,
                        Finding.rules(result.findings()));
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
                telemetry.beforePass();
                final RunSummary summary = runOnce();
                if (!summary.results().isEmpty()) {
                    each.accept(summary);
                }
                telemetry.afterPass();
                nextEvent.await(watcher, config.watchInterval());
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** Waits until something arrives in the watched directory, or at most {@code most}. */
    @FunctionalInterface
    interface NextEvent {
        void await(WatchService watcher, Duration most) throws InterruptedException;
    }

    private static void pollOnce(final WatchService watcher, final Duration most)
            throws InterruptedException {
        final var key = watcher.poll(most.toMillis(), TimeUnit.MILLISECONDS);
        if (key != null) {
            key.pollEvents();
            key.reset();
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

    /** Waits out the stability delay; a test puts a change to a file at exactly that moment. */
    interface Pause {
        void pause(Duration delay) throws InterruptedException;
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
