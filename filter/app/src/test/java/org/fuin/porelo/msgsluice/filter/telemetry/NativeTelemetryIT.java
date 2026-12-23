package org.fuin.porelo.msgsluice.filter.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The built program sends what the classes do. Harm: a class the native image leaves out ends the
 * telemetry without a word, since a failure in there is swallowed.
 */
class NativeTelemetryIT {

    @TempDir Path mail;

    @TempDir Path said;

    @Test
    void theBuiltProgramSendsItsSpansDurationsAndLogLines() throws Exception {
        try (Collector collector = new Collector()) {
            final List<String> command = new ArrayList<>();
            command.add(System.getProperty("sluice.binary"));
            command.addAll(List.of(Planted.mailbox(mail)));
            final Path output = said.resolve("output.txt");
            final ProcessBuilder filter =
                    new ProcessBuilder(command)
                            .redirectErrorStream(true)
                            .redirectOutput(output.toFile());
            filter.environment().clear();
            filter.environment()
                    .putAll(Collector.environment(collector.address(), Planted.TRACEPARENT));

            assertThat(filter.start().waitFor()).as(Files.readString(output)).isEqualTo(1);
            assertThat(collector.spans())
                    .extracting(span -> Collector.outcome(span.getAttributesList()))
                    .containsExactly("ACCEPTED", "REJECTED", "UNPROCESSABLE");
            assertThat(collector.logs()).hasSize(3);
            assertThat(collector.durations()).hasSize(3);
            assertThat(collector.everything()).doesNotContain(Planted.WORDS);
        }
    }
}
