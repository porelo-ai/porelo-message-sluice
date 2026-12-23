package org.fuin.porelo.msgsluice.filter.telemetry;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.logs.Logger;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.exporter.otlp.http.logs.OtlpHttpLogRecordExporter;
import io.opentelemetry.exporter.otlp.http.metrics.OtlpHttpMetricExporter;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.export.ProxyOptions;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.export.BatchLogRecordProcessor;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.export.AggregationTemporalitySelector;
import io.opentelemetry.sdk.metrics.export.PeriodicMetricReader;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** Sends over OTLP, HTTP with protobuf, through the JDK's own HTTP client. */
final class OtlpRecorder implements Recorder {

    /** The library says each failed send on standard error; kept here, or its level is lost. */
    private static final java.util.logging.Logger LIBRARY =
            java.util.logging.Logger.getLogger("io.opentelemetry");

    static {
        LIBRARY.setLevel(Level.OFF);
    }

    private static final String SCOPE = "porelo-sluice";

    private static final AttributeKey<String> OUTCOME = AttributeKey.stringKey("sluice.outcome");

    private static final AttributeKey<String> ERROR_TYPE = AttributeKey.stringKey("error.type");

    /**
     * Seconds: a short message takes about a millisecond, one of the largest size about two
     * seconds.
     */
    private static final List<Double> BOUNDS =
            List.of(0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0);

    /**
     * Holds a mailbox of some thousand messages; what is beyond it is dropped, never waited for.
     */
    private static final int QUEUE = 8192;

    /** Longer than any pass: measures go out with the pass that made them. */
    private static final Duration NEVER = Duration.ofDays(1);

    private final Context parent;

    private final SdkTracerProvider traces;

    private final SdkMeterProvider measures;

    private final SdkLoggerProvider logs;

    private final Tracer tracer;

    private final DoubleHistogram duration;

    private final Logger logger;

    OtlpRecorder(final URI collector, final @Nullable String traceparent, final String version) {
        this.parent = parent(traceparent);
        final Resource resource =
                Resource.getDefault()
                        .merge(
                                Resource.create(
                                        Attributes.of(
                                                AttributeKey.stringKey("service.name"),
                                                "porelo-sluice",
                                                AttributeKey.stringKey("service.version"),
                                                version)));
        // A proxy named by a system property would be sent what is meant for the collector.
        final ProxyOptions direct = ProxyOptions.create(HttpClient.Builder.NO_PROXY);
        this.traces =
                SdkTracerProvider.builder()
                        .setResource(resource)
                        .addSpanProcessor(
                                BatchSpanProcessor.builder(
                                                OtlpHttpSpanExporter.builder()
                                                        .setEndpoint(collector + "/v1/traces")
                                                        .setTimeout(Telemetry.SENDING)
                                                        .setConnectTimeout(Telemetry.SENDING)
                                                        .setRetryPolicy(null)
                                                        .setProxy(direct)
                                                        .setMeterProvider(MeterProvider.noop())
                                                        .build())
                                        .setMaxQueueSize(QUEUE)
                                        .build())
                        .build();
        this.measures =
                SdkMeterProvider.builder()
                        .setResource(resource)
                        .registerMetricReader(
                                PeriodicMetricReader.builder(
                                                OtlpHttpMetricExporter.builder()
                                                        .setEndpoint(collector + "/v1/metrics")
                                                        .setTimeout(Telemetry.SENDING)
                                                        .setConnectTimeout(Telemetry.SENDING)
                                                        .setRetryPolicy(null)
                                                        .setProxyOptions(direct)
                                                        .setMeterProvider(MeterProvider.noop())
                                                        .setAggregationTemporalitySelector(
                                                                AggregationTemporalitySelector
                                                                        .deltaPreferred())
                                                        .build())
                                        .setInterval(NEVER)
                                        .build())
                        .build();
        this.logs =
                SdkLoggerProvider.builder()
                        .setResource(resource)
                        .addLogRecordProcessor(
                                BatchLogRecordProcessor.builder(
                                                OtlpHttpLogRecordExporter.builder()
                                                        .setEndpoint(collector + "/v1/logs")
                                                        .setTimeout(Telemetry.SENDING)
                                                        .setConnectTimeout(Telemetry.SENDING)
                                                        .setRetryPolicy(null)
                                                        .setProxyOptions(direct)
                                                        .setMeterProvider(MeterProvider.noop())
                                                        .build())
                                        .setMaxQueueSize(QUEUE)
                                        .build())
                        .build();
        this.tracer = traces.get(SCOPE);
        this.duration =
                measures.get(SCOPE)
                        .histogramBuilder("sluice.judge.duration")
                        .setUnit("s")
                        .setExplicitBucketBoundariesAdvice(BOUNDS)
                        .build();
        this.logger = logs.get(SCOPE);
    }

    @Override
    public void record(
            final long elapsedNanos,
            final String outcome,
            final boolean failed,
            final List<String> findings) {
        final Instant end = Instant.now();
        final Span span =
                tracer.spanBuilder("sluice.judge")
                        .setParent(parent)
                        .setStartTimestamp(end.minusNanos(elapsedNanos))
                        .setAttribute(OUTCOME, outcome)
                        .startSpan();
        if (failed) {
            span.setStatus(StatusCode.ERROR);
            span.setAttribute(ERROR_TYPE, "technical_error");
        }
        span.end(end);
        duration.record(elapsedNanos / 1e9, Attributes.of(OUTCOME, outcome), parent);
        logger.logRecordBuilder()
                .setContext(span.storeInContext(parent))
                .setTimestamp(end)
                .setSeverity(failed ? Severity.ERROR : Severity.INFO)
                .setBody(line(outcome, findings))
                .emit();
    }

    @Override
    public boolean flush() {
        return CompletableResultCode.ofAll(
                        List.of(traces.forceFlush(), measures.forceFlush(), logs.forceFlush()))
                .join(Telemetry.SENDING.toMillis(), TimeUnit.MILLISECONDS)
                .isSuccess();
    }

    /** Equal findings are counted, so a message full of them makes no line of its own size. */
    static String line(final String outcome, final List<String> findings) {
        final Map<String, Long> counted =
                findings.stream()
                        .collect(
                                Collectors.groupingBy(
                                        each -> each, TreeMap::new, Collectors.counting()));
        return outcome
                + ", findings: "
                + findings.size()
                + counted.entrySet().stream()
                        .map(each -> "\n" + each.getKey() + " x" + each.getValue())
                        .collect(Collectors.joining());
    }

    /** The caller's span, or none when what was given cannot be read. */
    private static Context parent(final @Nullable String traceparent) {
        if (traceparent == null) {
            return Context.root();
        }
        return W3CTraceContextPropagator.getInstance()
                .extract(
                        Context.root(),
                        traceparent,
                        new TextMapGetter<>() {
                            @Override
                            public Iterable<String> keys(final String carrier) {
                                return List.of("traceparent");
                            }

                            @Override
                            public @Nullable String get(
                                    final @Nullable String carrier, final String key) {
                                return "traceparent".equals(key) ? carrier : null;
                            }
                        });
    }
}
