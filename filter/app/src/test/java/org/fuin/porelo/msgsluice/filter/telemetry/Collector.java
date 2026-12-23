package org.fuin.porelo.msgsluice.filter.telemetry;

import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.metrics.v1.HistogramDataPoint;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.trace.v1.Span;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

/** An OTLP collector on 127.0.0.1 that keeps every byte it is sent. */
final class Collector implements AutoCloseable {

    private record Request(String path, String headers, byte[] body) {}

    private final HttpServer server;

    private final ExecutorService threads = Executors.newCachedThreadPool();

    private final List<Request> requests = new CopyOnWriteArrayList<>();

    Collector() {
        this(0, 200);
    }

    Collector(final int port, final int status) {
        try {
            server =
                    HttpServer.create(
                            new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
        server.setExecutor(threads);
        server.createContext(
                "/",
                exchange -> {
                    requests.add(
                            new Request(
                                    exchange.getRequestURI().toString(),
                                    exchange.getRequestHeaders().entrySet().toString(),
                                    exchange.getRequestBody().readAllBytes()));
                    exchange.sendResponseHeaders(status, -1);
                    exchange.close();
                });
        server.start();
    }

    int port() {
        return server.getAddress().getPort();
    }

    String address() {
        return "http://127.0.0.1:" + port();
    }

    int requests() {
        return requests.size();
    }

    /** Paths, headers and bodies, each byte one character. */
    String everything() {
        final StringBuilder sb = new StringBuilder();
        for (final Request each : requests) {
            sb.append(each.path()).append('\n').append(each.headers()).append('\n');
            sb.append(new String(each.body(), StandardCharsets.ISO_8859_1)).append('\n');
        }
        return sb.toString();
    }

    List<Span> spans() {
        return traces().flatMap(r -> r.getResourceSpansList().stream())
                .flatMap(r -> r.getScopeSpansList().stream())
                .flatMap(s -> s.getSpansList().stream())
                .toList();
    }

    List<LogRecord> logs() {
        return logRequests()
                .flatMap(r -> r.getResourceLogsList().stream())
                .flatMap(r -> r.getScopeLogsList().stream())
                .flatMap(s -> s.getLogRecordsList().stream())
                .toList();
    }

    List<Metric> metrics() {
        return metricRequests()
                .flatMap(r -> r.getResourceMetricsList().stream())
                .flatMap(r -> r.getScopeMetricsList().stream())
                .flatMap(s -> s.getMetricsList().stream())
                .toList();
    }

    List<HistogramDataPoint> durations() {
        return metrics().stream()
                .flatMap(m -> m.getHistogram().getDataPointsList().stream())
                .toList();
    }

    /** Every key on a resource, a scope, a span, its events and links, a log line or a measure. */
    Set<String> keys() {
        final List<KeyValue> all = new ArrayList<>();
        traces().flatMap(r -> r.getResourceSpansList().stream())
                .forEach(
                        r -> {
                            all.addAll(r.getResource().getAttributesList());
                            r.getScopeSpansList()
                                    .forEach(s -> all.addAll(s.getScope().getAttributesList()));
                        });
        logRequests()
                .flatMap(r -> r.getResourceLogsList().stream())
                .forEach(
                        r -> {
                            all.addAll(r.getResource().getAttributesList());
                            r.getScopeLogsList()
                                    .forEach(s -> all.addAll(s.getScope().getAttributesList()));
                        });
        metricRequests()
                .flatMap(r -> r.getResourceMetricsList().stream())
                .forEach(
                        r -> {
                            all.addAll(r.getResource().getAttributesList());
                            r.getScopeMetricsList()
                                    .forEach(s -> all.addAll(s.getScope().getAttributesList()));
                        });
        for (final Span span : spans()) {
            all.addAll(span.getAttributesList());
            span.getEventsList().forEach(e -> all.addAll(e.getAttributesList()));
            span.getLinksList().forEach(l -> all.addAll(l.getAttributesList()));
        }
        logs().forEach(l -> all.addAll(l.getAttributesList()));
        for (final HistogramDataPoint point : durations()) {
            all.addAll(point.getAttributesList());
            point.getExemplarsList().forEach(e -> all.addAll(e.getFilteredAttributesList()));
        }
        final Set<String> keys = new TreeSet<>();
        all.forEach(each -> keys.add(each.getKey()));
        return keys;
    }

    static String outcome(final List<KeyValue> attributes) {
        return attributes.stream()
                .filter(each -> each.getKey().equals("sluice.outcome"))
                .map(each -> each.getValue().getStringValue())
                .findFirst()
                .orElseThrow();
    }

    static Map<String, String> environment(final String address, final String traceparent) {
        return Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", address, "TRACEPARENT", traceparent);
    }

    private Stream<ExportTraceServiceRequest> traces() {
        return parsed("/v1/traces", ExportTraceServiceRequest::parseFrom);
    }

    private Stream<ExportLogsServiceRequest> logRequests() {
        return parsed("/v1/logs", ExportLogsServiceRequest::parseFrom);
    }

    private Stream<ExportMetricsServiceRequest> metricRequests() {
        return parsed("/v1/metrics", ExportMetricsServiceRequest::parseFrom);
    }

    private interface Parser<T> {
        T parse(byte[] body) throws IOException;
    }

    private <T> Stream<T> parsed(final String path, final Parser<T> parser) {
        return requests.stream()
                .filter(each -> each.path().equals(path))
                .map(
                        each -> {
                            try {
                                return parser.parse(each.body());
                            } catch (final IOException ex) {
                                throw new UncheckedIOException(ex);
                            }
                        });
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }
}
