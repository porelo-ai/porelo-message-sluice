package org.fuin.porelo.msgsluice.filter.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.ByteString;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.metrics.v1.AggregationTemporality;
import io.opentelemetry.proto.metrics.v1.HistogramDataPoint;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.trace.v1.Span;
import io.opentelemetry.proto.trace.v1.Status;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.fuin.porelo.msgsluice.filter.MessageSluice;
import org.fuin.porelo.msgsluice.filter.Settings;
import org.fuin.porelo.msgsluice.filter.cli.Main;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a collector receives of a pass, and that nothing about a collector changes the pass. Harm: a
 * secret that leaves by the telemetry, or a verdict that depends on it.
 */
class TelemetryTest {

    @TempDir Path dir;

    /** What one run did: everything a caller can see of it. */
    private record Ran(int code, String out, String err, Map<String, String> files) {}

    private Ran run(final Map<String, String> environment, final String... args)
            throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final ByteArrayOutputStream err = new ByteArrayOutputStream();
        final int code =
                Main.run(
                        args,
                        environment,
                        new PrintStream(out, true, StandardCharsets.UTF_8),
                        new PrintStream(err, true, StandardCharsets.UTF_8));
        final Map<String, String> files = new TreeMap<>();
        try (Stream<Path> all = Files.walk(dir)) {
            for (final Path each : all.filter(Files::isRegularFile).toList()) {
                files.merge(
                        sameName(dir.relativize(each).toString()),
                        each.toString().contains("feedback") || each.endsWith(".lock")
                                ? "."
                                : Files.readString(each, StandardCharsets.ISO_8859_1),
                        String::concat);
            }
        }
        return new Ran(
                code,
                out.toString(StandardCharsets.UTF_8).replaceAll("\\(\\d+ ms\\)", ""),
                sameName(err.toString(StandardCharsets.UTF_8)),
                files);
    }

    /** An answer's file name carries the time and an id of its own. */
    private static String sameName(final String text) {
        return text.replaceAll("\\d{8}T\\d+Z--sluice-[0-9a-f-]+", "ANSWER");
    }

    private static String hex(final ByteString id) {
        return HexFormat.of().formatHex(id.toByteArray());
    }

    @Test
    void aPassSendsOneSpanOneLogLineAndOneDurationPerMessageUnderTheCallersSpan() throws Exception {
        try (Collector collector = new Collector()) {
            final Ran ran =
                    run(
                            Collector.environment(collector.address(), Planted.TRACEPARENT),
                            Planted.mailbox(dir));

            assertThat(ran.code()).as("one refused, one unprocessable").isEqualTo(1);
            assertThat(collector.spans())
                    .as("one span per message, each directly under the caller's")
                    .hasSize(3)
                    .allSatisfy(
                            span -> {
                                assertThat(span.getName()).isEqualTo("sluice.judge");
                                assertThat(hex(span.getTraceId())).isEqualTo(Planted.TRACE);
                                assertThat(hex(span.getParentSpanId())).isEqualTo(Planted.SPAN);
                                assertThat(span.getAttributesList()).hasSize(1);
                                assertThat(span.getStatus()).isEqualTo(Status.getDefaultInstance());
                            })
                    .extracting(span -> Collector.outcome(span.getAttributesList()))
                    .containsExactly("ACCEPTED", "REJECTED", "UNPROCESSABLE");
            assertThat(collector.logs())
                    .as("one log line per span, by its id")
                    .extracting(LogRecord::getSpanId)
                    .containsExactlyElementsOf(
                            collector.spans().stream().map(Span::getSpanId).toList());
            assertThat(collector.logs().get(1).getBody().getStringValue())
                    .as("the refused message's line")
                    .startsWith("REJECTED, findings: ")
                    .contains("\n[BLOCKING] ");
            assertThat(collector.metrics())
                    .as("one measure, sent as added amounts")
                    .hasSize(1)
                    .extracting(m -> m.getHistogram().getAggregationTemporality())
                    .containsOnly(AggregationTemporality.AGGREGATION_TEMPORALITY_DELTA);
            assertThat(collector.durations())
                    .as("one series per outcome")
                    .hasSize(3)
                    .extracting(HistogramDataPoint::getCount)
                    .containsOnly(1L);
        }
    }

    @Test
    void screeningSendsOneOfEachPerFileAndOneFailedSpanWhenAFileCannotBeScreened()
            throws Exception {
        final Path prose = Files.writeString(dir.resolve("plantedname.md"), "All good here.");
        final Path payload =
                Files.writeString(dir.resolve("b.md"), "plantedtext " + Planted.CREDENTIAL);
        try (Collector collector = new Collector()) {
            final Map<String, String> environment =
                    Collector.environment(collector.address(), Planted.TRACEPARENT);

            assertThat(
                            run(
                                            environment,
                                            "--screen",
                                            prose.toString(),
                                            "--screen",
                                            payload.toString())
                                    .code())
                    .isEqualTo(1);
            assertThat(collector.spans())
                    .extracting(span -> Collector.outcome(span.getAttributesList()))
                    .containsExactly("ACCEPTED", "REJECTED");
            assertThat(collector.logs()).hasSize(2);
            assertThat(collector.durations()).hasSize(2);
            assertThat(collector.everything()).doesNotContain(Planted.WORDS);

            assertThat(
                            run(
                                            environment,
                                            "--screen",
                                            prose.toString(),
                                            "--screen",
                                            dir.resolve("plantedname-gone.md").toString())
                                    .code())
                    .isEqualTo(2);
            assertThat(collector.spans()).as("the failed call adds one span").hasSize(3);
            final Span failed = collector.spans().get(2);
            assertThat(Collector.outcome(failed.getAttributesList())).isEqualTo("ERROR");
            assertThat(failed.getStatus())
                    .as("failed, without a text")
                    .isEqualTo(
                            Status.newBuilder()
                                    .setCode(Status.StatusCode.STATUS_CODE_ERROR)
                                    .build());
            assertThat(failed.getAttributesList())
                    .extracting(each -> each.getKey() + "=" + each.getValue().getStringValue())
                    .containsExactlyInAnyOrder(
                            "sluice.outcome=ERROR", "error.type=technical_error");
            assertThat(collector.everything()).doesNotContain(Planted.WORDS);
        }
    }

    @Test
    void nothingOfAMessageIsInAnyByteACollectorReceives() throws Exception {
        try (Collector collector = new Collector()) {
            final Ran ran =
                    run(
                            Collector.environment(collector.address(), Planted.TRACEPARENT),
                            Planted.mailbox(dir));

            assertThat(ran.err())
                    .as("the printed lines do show what must not leave here")
                    .contains("b-plantedname.json", Planted.EXCERPT);
            assertThat(collector.requests()).as("spans, measures and log lines").isEqualTo(3);
            assertThat(collector.everything())
                    .as("the received bytes hold what was recorded")
                    .contains("sluice.judge", "REJECTED")
                    .doesNotContain(Planted.WORDS);
            assertThat(collector.logs())
                    .as("a log line's text, which no list of keys guards")
                    .allSatisfy(
                            each ->
                                    assertThat(each.getBody().getStringValue())
                                            .matches(
                                                    "[A-Z_]+, findings: \\d+"
                                                            + "(\n\\[[A-Z]+] [A-Z0-9_]+/[A-Z0-9_]+ x\\d+)*"));
        }
    }

    @Test
    void everyKeyAndMeasureIsInTheOneList() throws Exception {
        try (Collector collector = new Collector()) {
            final Map<String, String> environment =
                    Collector.environment(collector.address(), Planted.TRACEPARENT);
            run(environment, Planted.mailbox(dir));
            run(environment, "--screen", dir.resolve("gone.md").toString());

            assertThat(collector.keys())
                    .as("the keys sent, each of which the collector lets pass")
                    .containsExactly(
                            "error.type",
                            "service.name",
                            "service.version",
                            "sluice.outcome",
                            "telemetry.sdk.language",
                            "telemetry.sdk.name",
                            "telemetry.sdk.version")
                    .isSubsetOf(list("attribute-keys.txt"));
            assertThat(collector.metrics())
                    .extracting(TelemetryTest::listed)
                    .isNotEmpty()
                    .isSubsetOf(list("metric-names.txt"));
        }
    }

    private static String listed(final Metric metric) {
        return metric.getName()
                + " "
                + metric.getUnit()
                + " "
                + metric.getDataCase().name().toLowerCase(java.util.Locale.ROOT);
    }

    private static List<String> list(final String name) throws IOException {
        try (var in = TelemetryTest.class.getResourceAsStream("/telemetry/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
    }

    @Test
    void aCollectorThatIsGoneIsSaidOnceWithoutItsAddressAndChangesNothingElse() throws Exception {
        final int port = freePort();
        final Ran off = off();

        final Ran ran =
                run(
                        Collector.environment("http://127.0.0.1:" + port, Planted.TRACEPARENT),
                        Planted.mailbox(dir));

        assertThat(ran.err()).as("no address").doesNotContain(String.valueOf(port), "127.0.0.1");
        final List<String> lines = new ArrayList<>(ran.err().lines().toList());
        assertThat(lines.removeIf(each -> each.contains("telemetry is off"))).isTrue();
        assertThat(lines).as("exactly one more line").isEqualTo(off.err().lines().toList());
        assertThat(ran.err().lines().count()).isEqualTo(off.err().lines().count() + 1);
        assertThat(new Ran(ran.code(), ran.out(), off.err(), ran.files())).isEqualTo(off);
    }

    @Test
    void aCollectorThatNeverAnswersHoldsThePassUpBrieflyAndChangesNothing() throws Exception {
        off();
        final long startedOff = System.nanoTime();
        final Ran off = off();
        final long withoutTelemetry = System.nanoTime() - startedOff;
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            final String[] args = Planted.mailbox(dir);
            final long started = System.nanoTime();

            final Ran ran =
                    run(
                            Collector.environment(
                                    "http://127.0.0.1:" + silent.getLocalPort(),
                                    Planted.TRACEPARENT),
                            args);

            // 200 ms to ask and 500 to send, and what a loaded machine adds.
            assertThat(Duration.ofNanos(System.nanoTime() - started - withoutTelemetry))
                    .as("how much longer the pass took")
                    .isLessThan(Duration.ofMillis(1300));
            assertThat(ran).isEqualTo(off);
        }
    }

    @Test
    void aCollectorThatAnswersWithAnErrorChangesNothing() throws Exception {
        final Ran off = off();
        try (Collector failing = new Collector(0, 500)) {
            final Ran ran =
                    run(
                            Collector.environment(failing.address(), Planted.TRACEPARENT),
                            Planted.mailbox(dir));

            assertThat(failing.requests()).as("it was sent to").isPositive();
            assertThat(ran).isEqualTo(off);
        }
    }

    /** The same mailbox judged with telemetry switched off, cleared again after. */
    private Ran off() throws IOException {
        final Ran off = run(Map.of("OTEL_SDK_DISABLED", "true"), Planted.mailbox(dir));
        assertThat(off.code()).isEqualTo(1);
        try (Stream<Path> all = Files.walk(dir)) {
            for (final Path each : all.filter(Files::isRegularFile).toList()) {
                Files.delete(each);
            }
        }
        return off;
    }

    @Test
    void aCollectorNobodyNamedGetsTheSpansAndAMissingOneIsNotMentioned() throws Exception {
        final List<String> said = new ArrayList<>();
        try (Collector collector = new Collector()) {
            final Telemetry telemetry =
                    Telemetry.start(
                            new TelemetrySettings(
                                    false, false, URI.create(collector.address()), null),
                            "1",
                            said::add,
                            System::nanoTime);
            telemetry.judged(telemetry.begin(), "ACCEPTED", false, List.of());
            telemetry.afterPass();

            assertThat(collector.spans())
                    .as("a trace of its own")
                    .singleElement()
                    .satisfies(span -> assertThat(span.getParentSpanId().isEmpty()).isTrue());
        }
        Telemetry.start(
                new TelemetrySettings(
                        false, false, URI.create("http://127.0.0.1:" + freePort()), null),
                "1",
                said::add,
                System::nanoTime);
        assertThat(said).isEmpty();
        assertThat(TelemetrySettings.of(Map.of()))
                .as("the address asked when none is given")
                .isEqualTo(
                        new TelemetrySettings(
                                false, false, URI.create("http://127.0.0.1:4318"), null));
    }

    @Test
    void switchedOffACollectorIsNotEvenAsked() throws Exception {
        try (ServerSocketChannel port = ServerSocketChannel.open()) {
            port.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            port.configureBlocking(false);
            final String address = "http://127.0.0.1:" + port.socket().getLocalPort();
            final String[] args = Planted.mailbox(dir);

            run(Map.of("OTEL_SDK_DISABLED", "true", "OTEL_EXPORTER_OTLP_ENDPOINT", address), args);
            assertThat(port.accept()).as("a connection with telemetry off").isNull();

            run(Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", address), args);
            try (var asked = port.accept()) {
                assertThat(asked).as("a connection with telemetry on").isNotNull();
            }
        }
    }

    @Test
    void theModesThatJudgeNoMailAskNoCollector() throws Exception {
        try (Collector collector = new Collector()) {
            final Map<String, String> environment =
                    Collector.environment(collector.address(), Planted.TRACEPARENT);
            Planted.mailbox(dir);
            final String message = dir.resolve("incoming/a-plantedname.json").toString();

            run(environment, "describe");
            run(environment, "--dry-run", "--file", message);
            run(environment, "--calibrate", "--dir", dir.resolve("incoming").toString());
            run(environment, "--agent-card", "--mail", dir.toString());

            assertThat(collector.requests()).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aFailureInsideTheTelemetryChangesNeitherVerdictNorExitCode(final boolean error)
            throws Exception {
        final AtomicInteger thrown = new AtomicInteger();
        final Recorder failing =
                new Recorder() {
                    @Override
                    public void record(
                            final long elapsedNanos,
                            final String outcome,
                            final boolean failed,
                            final List<String> findings) {
                        thrown.incrementAndGet();
                        if (error) {
                            throw new java.util.ServiceConfigurationError("planted");
                        }
                        throw new IllegalStateException("planted");
                    }

                    @Override
                    public boolean flush() {
                        throw new IllegalStateException("planted");
                    }
                };
        try (Collector collector = new Collector()) {
            final Telemetry telemetry =
                    new Telemetry(
                            new TelemetrySettings(
                                    false, true, URI.create(collector.address()), null),
                            () -> failing,
                            // Past the time to ask again, so the collector is found before the
                            // pass.
                            stepping(Telemetry.ASK_AGAIN.toNanos()));
            telemetry.beforePass();

            final MessageSluice.RunSummary summary = sluice(telemetry).runOnce();
            telemetry.afterPass();

            assertThat(thrown).as("the telemetry failed").hasValue(1);
            assertThat(summary.exitCode()).isEqualTo(1);
            assertThat(summary.results()).hasSize(3);
        }
    }

    /** A clock that moves on by {@code step} each time it is read. */
    private static java.util.function.LongSupplier stepping(final long step) {
        final AtomicLong now = new AtomicLong();
        return () -> now.addAndGet(step);
    }

    private MessageSluice sluice(final Telemetry telemetry) throws Exception {
        final Settings settings =
                Settings.load(
                        null,
                        Map.of(
                                "mail",
                                Planted.mailbox(dir)[1],
                                "blocking",
                                "true",
                                "stabilityDelayMillis",
                                "0",
                                "watchIntervalMillis",
                                "100"));
        return new MessageSluice(
                settings.config(),
                settings.detectors(),
                settings.codeDetectors(),
                Clock.systemUTC(),
                line -> {},
                telemetry);
    }

    @Test
    void aWatchFindsACollectorThatCameLaterOnceTheIntervalHasPassed() throws Exception {
        final int port = freePort();
        final AtomicLong now = new AtomicLong();
        final List<String> said = new ArrayList<>();
        final Telemetry telemetry =
                Telemetry.start(
                        TelemetrySettings.of(
                                Collector.environment(
                                        "http://127.0.0.1:" + port, Planted.TRACEPARENT)),
                        "1",
                        said::add,
                        now::get);
        final MessageSluice sluice = sluice(telemetry);
        final AtomicInteger passes = new AtomicInteger();
        try (Collector collector = new Collector(port, 200)) {
            assertThatThrownBy(
                            () ->
                                    sluice.watch(
                                            each -> {},
                                            () -> {
                                                switch (passes.incrementAndGet()) {
                                                    case 1 -> {}
                                                    case 2 -> {
                                                        assertThat(collector.requests())
                                                                .as("before the interval passed")
                                                                .isZero();
                                                        now.addAndGet(
                                                                Telemetry.ASK_AGAIN.toNanos());
                                                        Planted.deliver(
                                                                dir,
                                                                "d.json",
                                                                Planted.message("d", "Fine."));
                                                    }
                                                    default -> throw new IOException("enough");
                                                }
                                            }))
                    .hasMessage("enough");

            assertThat(collector.spans())
                    .as("the message judged once the collector was found")
                    .extracting(span -> Collector.outcome(span.getAttributesList()))
                    .containsExactly("ACCEPTED");
            assertThat(said).as("said at the start alone").hasSize(1);
        }
    }

    @Test
    void aCollectorThatDoesNotTakeWhatItIsSentIsLeftAloneUntilTheIntervalHasPassed() {
        final AtomicLong now = new AtomicLong();
        try (Collector failing = new Collector(0, 500)) {
            final Telemetry telemetry =
                    Telemetry.start(
                            TelemetrySettings.of(
                                    Collector.environment(failing.address(), Planted.TRACEPARENT)),
                            "1",
                            line -> {},
                            now::get);
            pass(telemetry);
            assertThat(failing.requests()).as("spans, measures and log lines").isEqualTo(3);

            pass(telemetry);
            assertThat(failing.requests()).as("before the interval passed").isEqualTo(3);

            now.addAndGet(Telemetry.ASK_AGAIN.toNanos());
            pass(telemetry);
            assertThat(failing.requests()).as("once it passed").isEqualTo(6);
        }
    }

    private static void pass(final Telemetry telemetry) {
        telemetry.beforePass();
        telemetry.judged(telemetry.begin(), "ACCEPTED", false, List.of());
        telemetry.afterPass();
    }

    @Test
    void aFailureWhileSendingIsSwallowed() {
        final AtomicInteger flushed = new AtomicInteger();
        final Recorder failing =
                new Recorder() {
                    @Override
                    public void record(
                            final long elapsedNanos,
                            final String outcome,
                            final boolean failed,
                            final List<String> findings) {}

                    @Override
                    public boolean flush() {
                        flushed.incrementAndGet();
                        throw new IllegalStateException("planted");
                    }
                };
        try (Collector collector = new Collector()) {
            final Telemetry telemetry =
                    new Telemetry(
                            new TelemetrySettings(
                                    false, true, URI.create(collector.address()), null),
                            () -> failing,
                            stepping(Telemetry.ASK_AGAIN.toNanos()));

            pass(telemetry);
            pass(telemetry);

            assertThat(flushed).as("failed once, then left alone").hasValue(1);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "not an address",
                "127.0.0.1:4318",
                "ftp://127.0.0.1:4318",
                "http://",
                "http://plantedname:secret@127.0.0.1:4318",
                "http://127.0.0.1:4318/?key=secret",
                "http://127.0.0.1:99999"
            })
    void anAddressThatCannotBeUsedCountsAsACollectorThatDoesNotAnswer(final String address) {
        final List<String> said = new ArrayList<>();

        Telemetry.start(Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", address), "1", said::add);

        assertThat(said).singleElement().asString().doesNotContain(address, "secret");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "x", "00-0-0-01", "plantedname\r\nplantedkey: plantedvalue"})
    void aTraceThatCannotBeReadCountsAsNone(final String traceparent) throws Exception {
        try (Collector collector = new Collector()) {
            run(Collector.environment(collector.address(), traceparent), Planted.mailbox(dir));

            assertThat(collector.spans())
                    .hasSize(3)
                    .allSatisfy(span -> assertThat(span.getParentSpanId().isEmpty()).isTrue());
            assertThat(collector.spans().stream().map(Span::getTraceId).distinct())
                    .as("each message in a trace of its own")
                    .hasSize(3);
            assertThat(collector.everything()).doesNotContain(Planted.WORDS);
        }
    }

    @Test
    void aMessageFullOfFindingsMakesNoLineOfItsOwnSize() {
        final List<String> findings = java.util.Collections.nCopies(100_000, "[BLOCKING] A/B");

        assertThat(OtlpRecorder.line("REJECTED", findings))
                .isEqualTo("REJECTED, findings: 100000\n[BLOCKING] A/B x100000");
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
