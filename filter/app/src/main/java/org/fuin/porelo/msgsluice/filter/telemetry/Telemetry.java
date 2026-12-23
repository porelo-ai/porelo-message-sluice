package org.fuin.porelo.msgsluice.filter.telemetry;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * The filter's spans, durations and log lines, sent to a collector when one answers.
 *
 * <p>It never changes what the filter decides, prints or exits with: whatever fails in here is
 * swallowed and ends the telemetry of this run, and each wait has a fixed limit. It takes outcomes
 * and rule ids only, so no caller can hand it a message.
 */
public final class Telemetry {

    /** The longest a pass waits to learn whether the collector's port answers. */
    static final Duration ASKING = Duration.ofMillis(200);

    /** The longest a pass waits for the collector to take what was recorded. */
    static final Duration SENDING = Duration.ofMillis(500);

    /** How long a watch leaves a collector alone that did not answer. */
    static final Duration ASK_AGAIN = Duration.ofSeconds(60);

    private final TelemetrySettings settings;

    private final Supplier<Recorder> recorders;

    private final LongSupplier nanos;

    private boolean ended;

    private boolean open;

    private boolean unsent;

    private long asked;

    /** Made for the first judgment, so that a pass over nothing does not pay for the library. */
    private @Nullable Recorder recorder;

    Telemetry(
            final TelemetrySettings settings,
            final Supplier<Recorder> recorders,
            final LongSupplier nanos) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.recorders = Objects.requireNonNull(recorders, "recorders");
        this.nanos = Objects.requireNonNull(nanos, "nanos");
        this.ended = settings.disabled();
    }

    /** Telemetry that records and asks nothing. */
    public static Telemetry off() {
        return new Telemetry(
                new TelemetrySettings(true, false, null, null),
                () -> {
                    throw new IllegalStateException("telemetry is off");
                },
                System::nanoTime);
    }

    /**
     * Reads the three variables and asks once whether the collector answers.
     *
     * @param environment the process's environment
     * @param version the filter's version
     * @param err takes the one line said when an address was given and nothing answers there
     */
    public static Telemetry start(
            final Map<String, String> environment,
            final String version,
            final Consumer<String> err) {
        try {
            return start(TelemetrySettings.of(environment), version, err, System::nanoTime);
        } catch (final RuntimeException | Error ex) {
            return off();
        }
    }

    static Telemetry start(
            final TelemetrySettings settings,
            final String version,
            final Consumer<String> err,
            final LongSupplier nanos) {
        final Telemetry telemetry =
                new Telemetry(
                        settings,
                        () ->
                                new OtlpRecorder(
                                        Objects.requireNonNull(settings.collector()),
                                        settings.traceparent(),
                                        version),
                        nanos);
        if (!telemetry.ended) {
            telemetry.ask();
            if (!telemetry.open && settings.given()) {
                err.accept(
                        "telemetry is off: no collector answers at " + TelemetrySettings.ENDPOINT);
            }
        }
        return telemetry;
    }

    /** Before a watch's pass: asks again for a collector that did not answer, once it is due. */
    public void beforePass() {
        if (!ended && !open && nanos.getAsLong() - asked >= ASK_AGAIN.toNanos()) {
            ask();
        }
    }

    /** When a judgment starts, for {@link #judged}. */
    public long begin() {
        return nanos.getAsLong();
    }

    /**
     * Records one judgment.
     *
     * @param begun what {@link #begin()} returned
     * @param outcome what became of the message or file, a fixed word
     * @param failed whether that is a technical error
     * @param findings each finding's severity and rule id, never what it matched or where
     */
    public void judged(
            final long begun,
            final String outcome,
            final boolean failed,
            final List<String> findings) {
        if (ended || !open) {
            return;
        }
        final long elapsed = nanos.getAsLong() - begun;
        try {
            if (recorder == null) {
                recorder = recorders.get();
            }
            recorder.record(elapsed, outcome, failed, findings);
            unsent = true;
        } catch (final RuntimeException | Error ex) {
            ended = true;
        }
    }

    /** After a pass: sends what it recorded. One that is not taken leaves the collector alone. */
    public void afterPass() {
        if (ended || !unsent || recorder == null) {
            return;
        }
        unsent = false;
        try {
            if (!recorder.flush()) {
                open = false;
                asked = nanos.getAsLong();
            }
        } catch (final RuntimeException | Error ex) {
            ended = true;
        }
    }

    private void ask() {
        asked = nanos.getAsLong();
        final URI collector = settings.collector();
        try {
            open = collector != null && answers(collector);
        } catch (final RuntimeException | Error ex) {
            ended = true;
        }
    }

    /** On a thread of its own, since looking up a host's name has no limit of its own. */
    private static boolean answers(final URI collector) {
        final FutureTask<Boolean> connected =
                new FutureTask<>(
                        () -> {
                            try (Socket socket = new Socket()) {
                                socket.connect(
                                        new InetSocketAddress(
                                                collector.getHost(),
                                                TelemetrySettings.port(collector)),
                                        (int) ASKING.toMillis());
                                return true;
                            } catch (final IOException ex) {
                                return false;
                            }
                        });
        try {
            Thread.ofPlatform().daemon().name("telemetry-ask").start(connected);
            return connected.get(ASKING.toMillis(), TimeUnit.MILLISECONDS);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (final ExecutionException | TimeoutException | RuntimeException ex) {
            return false;
        }
    }
}
