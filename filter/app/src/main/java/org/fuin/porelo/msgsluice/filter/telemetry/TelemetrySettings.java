package org.fuin.porelo.msgsluice.filter.telemetry;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The three variables of the environment that say where telemetry goes. None of them reaches a
 * rule.
 *
 * @param disabled whether telemetry is switched off
 * @param given whether an address was given
 * @param collector the collector's address, or {@code null} when the one given cannot be used
 * @param traceparent the caller's trace as it was given, or {@code null}
 */
record TelemetrySettings(
        boolean disabled, boolean given, @Nullable URI collector, @Nullable String traceparent) {

    static final String TRACEPARENT = "TRACEPARENT";

    static final String ENDPOINT = "OTEL_EXPORTER_OTLP_ENDPOINT";

    static final String DISABLED = "OTEL_SDK_DISABLED";

    private static final URI LOCAL = URI.create("http://127.0.0.1:4318");

    static TelemetrySettings of(final Map<String, String> environment) {
        final String address = environment.getOrDefault(ENDPOINT, "").strip();
        return new TelemetrySettings(
                "true".equalsIgnoreCase(environment.getOrDefault(DISABLED, "").strip()),
                !address.isEmpty(),
                address.isEmpty() ? LOCAL : address(address),
                environment.get(TRACEPARENT));
    }

    /** The port the collector listens on, the scheme's own when the address names none. */
    static int port(final URI collector) {
        if (collector.getPort() >= 0) {
            return collector.getPort();
        }
        return "https".equals(collector.getScheme()) ? 443 : 80;
    }

    private static @Nullable URI address(final String text) {
        final URI uri;
        try {
            uri = new URI(text.replaceAll("/+$", ""));
        } catch (final URISyntaxException ex) {
            return null;
        }
        final boolean usable =
                uri.getScheme() != null
                        && Set.of("http", "https").contains(uri.getScheme())
                        && uri.getHost() != null
                        && uri.getPort() <= 65535
                        && uri.getRawUserInfo() == null
                        && uri.getRawQuery() == null
                        && uri.getRawFragment() == null;
        return usable ? uri : null;
    }
}
