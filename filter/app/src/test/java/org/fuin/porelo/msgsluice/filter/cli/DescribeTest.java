package org.fuin.porelo.msgsluice.filter.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.contracts.messaging.filter.FilterContract;
import org.junit.jupiter.api.Test;

/**
 * What porelo reads to find the filter among its installed adapters: the service filter of the
 * contract Filter with every function porelo holds mandatory, and no credential.
 */
class DescribeTest {

    final ByteArrayOutputStream out = new ByteArrayOutputStream();

    final ByteArrayOutputStream err = new ByteArrayOutputStream();

    int run(final String... args) {
        return Main.run(
                args,
                Map.of("OTEL_SDK_DISABLED", "true"),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @Test
    void describeNamesTheFilterServiceAsPoreloHoldsIt() throws Exception {
        assertThat(run("describe")).as("describe succeeds").isZero();

        final JsonNode description =
                new ObjectMapper().readTree(out.toString(StandardCharsets.UTF_8));
        assertThat(description.path("adapter").asText())
                .as("the adapter's directory name")
                .isEqualTo("sluice");
        assertThat(description.path("services").size()).as("one service").isEqualTo(1);
        final JsonNode service = description.path("services").get(0);
        assertThat(service.path("name").asText())
                .as("service")
                .isEqualTo(FilterContract.CONTRACT.service());
        assertThat(service.path("contract").asText())
                .as("contract")
                .isEqualTo(FilterContract.CONTRACT.contract());
        assertThat(service.path("version").isTextual())
                .as("the version is MAJOR.MINOR, a text")
                .isTrue();
        assertThat(service.path("version").asText())
                .as("version")
                .isEqualTo(FilterContract.CONTRACT.version());
        final List<String> functions = new ArrayList<>();
        service.path("functions").forEach(each -> functions.add(each.asText()));
        assertThat(functions)
                .as("the functions of the contract, every mandatory one among them")
                .containsExactlyElementsOf(
                        FilterContract.CONTRACT.functions().stream().map(Function::name).toList());
        assertThat(
                        service.path("credentialKinds").isArray()
                                && service.path("credentialKinds").isEmpty())
                .as("present, and empty: the filter is lent nothing")
                .isTrue();
        assertThat(description.has("git")).as("it hosts no git").isFalse();
        assertThat(out.size()).as("within the 64 KiB porelo reads").isLessThan(64 * 1024);
    }

    @Test
    void describeTakesNoOtherArgument() {
        assertThat(run("describe", "--mail", "/nonexistent")).as("a usage error").isEqualTo(64);
        assertThat(out.size()).as("no describe printed").isZero();
    }
}
