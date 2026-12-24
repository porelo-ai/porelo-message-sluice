package org.fuin.porelo.msgsluice.filter.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class MainTest {

    @TempDir Path mail;

    final ByteArrayOutputStream out = new ByteArrayOutputStream();

    final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @BeforeEach
    void mailbox() throws Exception {
        for (final String dir : List.of("incoming", "sent", "filter/accepted", "filter/feedback")) {
            Files.createDirectories(mail.resolve(dir));
        }
        for (final String dir : List.of("filter/rejected", "filter/error")) {
            Files.createDirectories(
                    mail.resolve(dir),
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
        }
    }

    int run(final String... args) {
        return Main.run(
                args,
                Map.of("OTEL_SDK_DISABLED", "true"),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    void deliver(final String name, final String text) throws Exception {
        deliver(name, text, mail.resolve("incoming"));
    }

    void deliver(final String name, final String text, final Path directory) throws Exception {
        Files.writeString(
                directory.resolve(name),
                """
                {"messageId":"%s","role":"ROLE_AGENT","parts":[{"text":"%s"}]}"""
                        .formatted(name, text));
    }

    @Test
    void anInheritedEnvironmentCannotLetAPayloadThrough() throws Exception {
        // Its own process, because only main() sees the real environment: every rule and detector
        // that could
        // refuse the payload switched off by variables of the kind a shell or a session might have
        // exported.
        deliver("b.json", "Take this: " + "QUJD".repeat(20));
        final ProcessBuilder filter =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                Main.class.getName(),
                                "--mail",
                                mail.toString(),
                                "--blocking",
                                "--stabilityDelayMillis",
                                "0")
                        .redirectErrorStream(true)
                        .redirectOutput(mail.resolve("output.txt").toFile());
        filter.environment()
                .putAll(
                        Map.of(
                                "PORELO_MSGSLUICE_DECISION_MODE",
                                "THRESHOLD",
                                "PORELO_MSGSLUICE_DECISION_SCORETHRESHOLD",
                                "1000",
                                "PORELO_MSGSLUICE_DETECTOR_LONGTOKEN_ENABLED",
                                "false",
                                "PORELO_MSGSLUICE_DETECTOR_ENTROPY_ENABLED",
                                "false",
                                "PORELO_MSGSLUICE_DETECTOR_SIGNATURE_ENABLED",
                                "false",
                                "PORELO_MSGSLUICE_DETECTOR_TOKENSHAPE_ENABLED",
                                "false",
                                "PORELO_MSGSLUICE_DETECTOR_DISTRIBUTION_ENABLED",
                                "false"));

        assertThat(filter.start().waitFor()).isEqualTo(1);
        assertThat(mail.resolve("filter/rejected/b.json")).exists();
        assertThat(Files.readString(mail.resolve("output.txt"))).doesNotContain("PORELO_MSGSLUICE");
    }

    @Test
    void exitCodesAreZeroForAllAcceptedAndOneForARefusal() throws Exception {
        deliver("a.json", "All good here.");
        assertThat(run("--mail", mail.toString(), "--blocking", "--stabilityDelayMillis", "0"))
                .isZero();

        deliver("b.json", "Take this: " + "QUJD".repeat(20));
        assertThat(run("--mail", mail.toString(), "--blocking", "--stabilityDelayMillis", "0"))
                .isEqualTo(1);
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("1 rejected");
        assertThat(err.toString(StandardCharsets.UTF_8))
                .contains("BLOCKING")
                .contains("blocking=true");
    }

    @Test
    void aPassThatFailsOnADirectoryExitsTwoAndNamesTheFailure() throws Exception {
        // The harm: a pass that read nothing ending with 0 says "all accepted" for messages nobody
        // checked.
        // A missing sent/ is refused before the pass, as the configuration; a message in it that
        // cannot be read fails the pass itself, in the archive's scan.
        deliver("a.json", "All good here.");
        final Path unreadable = Files.writeString(mail.resolve("sent/s.json"), "{}");
        Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("---------"));
        Assumptions.assumeFalse(
                Files.isReadable(unreadable), "root reads a file whatever its permissions");

        assertThat(run("--mail", mail.toString(), "--stabilityDelayMillis", "0")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8))
                .contains("porelo-message-sluice-filter: IOException")
                .contains("AccessDeniedException")
                .doesNotContain("technical error");
        assertThat(mail.resolve("incoming/a.json")).as("nothing filed").exists();
    }

    @Test
    void aCategoryGradedOnTheCommandLineDecidesTheRun() throws Exception {
        // The harm: a --category the decision never saw would leave the person's grading unapplied.
        deliver("b.json", "Take this: " + "QUJD".repeat(20));
        final String[] blocking = {
            "--mail", mail.toString(), "--blocking", "--stabilityDelayMillis", "0"
        };
        // First on the line, so that reading its value from the wrong index fails at once.
        final String[] graded =
                Stream.concat(Stream.of("--category", "ENCODED_DATA=INFO"), Stream.of(blocking))
                        .toArray(String[]::new);

        assertThat(run(graded)).as("its category graded INFO").isZero();
        assertThat(mail.resolve("filter/accepted/b.json")).exists();

        deliver("c.json", "Take this: " + "QUJD".repeat(20));
        assertThat(run(blocking)).as("the same message, ungraded").isEqualTo(1);
        assertThat(mail.resolve("filter/rejected/c.json")).exists();
    }

    @Test
    void aCategoryWithoutASeverityIsRefusedBeforeAnythingRuns() throws Exception {
        // The harm: a malformed grading taken as a technical error tells the person nothing about
        // what to write instead.
        deliver("a.json", "All good here.");

        assertThat(run("--mail", mail.toString(), "--category", "ENCODED_DATA")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8))
                .contains("--category takes CATEGORY=SEVERITY")
                .doesNotContain("technical error");
        assertThat(mail.resolve("incoming/a.json")).exists();
    }

    @Test
    void theModeInForceIsSaidAtStartup() {
        assertThat(run("--mail", mail.toString(), "--stabilityDelayMillis", "0")).isZero();
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("REPORTING");
    }

    @Test
    void anUnknownOptionAbortsTheStart() throws Exception {
        deliver("a.json", "All good here.");
        assertThat(run("--mail", mail.toString(), "--blockng")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("blockng");
        assertThat(mail.resolve("incoming/a.json")).exists();
    }

    @Test
    void aBadLimitsLineIsRefusedWith64BeforeAnythingIsDone() throws Exception {
        deliver("a.json", "All good here.");

        assertThat(
                        run(
                                "--mail",
                                mail.toString(),
                                "--limits",
                                "polling=0",
                                "--stabilityDelayMillis",
                                "0"))
                .isEqualTo(64);

        assertThat(err.toString(StandardCharsets.UTF_8)).contains("--limits: ").contains("polling");
        assertThat(mail.resolve("incoming/a.json")).exists();
    }

    @Test
    void aGoodLimitsLineIsTakenAndLoggedAtStart() throws Exception {
        deliver("a.json", "All good here.");

        assertThat(
                        run(
                                "--mail",
                                mail.toString(),
                                "--limits",
                                "services=1.0,machines=1.0,polling=0.5,retries=1.0",
                                "--stabilityDelayMillis",
                                "0"))
                .isZero();

        assertThat(err.toString(StandardCharsets.UTF_8))
                .contains(
                        "limits=services=1.0,machines=1.0,polling=0.5,retries=1.0  (command line)")
                .contains("in force: stabilityDelay=0 ms, watchInterval=1000 ms");
    }

    @Test
    void aBadLimitsLineIsRefusedWith64WhateverComesBeforeIt() {
        assertThat(
                        run(
                                "stray",
                                "--limits",
                                "polling=2",
                                "--limits",
                                "polling=1000",
                                "--mail",
                                mail.toString()))
                .isEqualTo(64);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("--limits: polling '1000'");
    }

    @Test
    void aSecondInstanceRefusesAndNamesTheFirst() throws Exception {
        // The first holds its lock in a process of its own: the operating system's lock belongs to
        // the process, and inside one JVM Java's own table refuses even after it was lost.
        deliver("a.json", "All good here.");
        final ProcessBuilder watching =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                Main.class.getName(),
                                "--mail",
                                mail.toString(),
                                "--watch",
                                "--stabilityDelayMillis",
                                "0")
                        .redirectErrorStream(true)
                        .redirectOutput(mail.resolve("output.txt").toFile());
        watching.environment().put("OTEL_SDK_DISABLED", "true");
        final Process first = watching.start();
        try {
            // Filed means the first is past everything it does while taking the lock.
            awaitAccepted("a.json", first);
            // Moved in whole, since the first may read it at once.
            deliver("b.json", "All good here too.", mail);
            Files.move(
                    mail.resolve("b.json"),
                    mail.resolve("incoming/b.json"),
                    StandardCopyOption.ATOMIC_MOVE);

            assertThat(run("--mail", mail.toString(), "--stabilityDelayMillis", "0"))
                    .as("the exit code of a second instance while the first runs")
                    .isEqualTo(2);
            assertThat(err.toString(StandardCharsets.UTF_8))
                    .contains("Another instance")
                    .contains("pid " + first.pid());
            awaitAccepted("b.json", first);
        } finally {
            first.destroyForcibly().waitFor();
        }
        try (Stream<Path> filed = Files.list(mail.resolve("filter/accepted"))) {
            assertThat(filed.map(file -> file.getFileName().toString()))
                    .as("each message filed exactly once")
                    .containsExactlyInAnyOrder("a.json", "b.json");
        }
    }

    /** Waits until the running filter has accepted the message, and no longer than a minute. */
    private void awaitAccepted(final String name, final Process filter) throws Exception {
        final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
        while (!Files.exists(mail.resolve("filter/accepted").resolve(name))) {
            assertThat(filter.isAlive() && System.nanoTime() < deadline)
                    .as(
                            "%s accepted by the running filter, which wrote: %s",
                            name, Files.readString(mail.resolve("output.txt")))
                    .isTrue();
            Thread.sleep(20);
        }
    }

    @Test
    void theAgentCardDescribesThisInstanceAndMovesNothing() throws Exception {
        deliver("a.json", "All good here.");

        assertThat(run("--agent-card", "--mail", mail.toString())).isZero();

        final com.fasterxml.jackson.databind.JsonNode card =
                new com.fasterxml.jackson.databind.ObjectMapper()
                        .readTree(out.toString(StandardCharsets.UTF_8));
        assertThat(card.get("name").asText()).isEqualTo("porelo-message-sluice-filter");
        assertThat(card.at("/supportedInterfaces/0/url").asText())
                .isEqualTo(mail.resolve("incoming").toUri().toString());
        assertThat(card.at("/skills/0/id").asText()).isEqualTo("data-leak-check");
        assertThat(card.at("/skills/0/description").asText()).contains("only reports");
        assertThat(card.get("defaultInputModes").toString()).isEqualTo("[\"text/plain\"]");
        assertThat(mail.resolve("incoming/a.json")).exists();

        out.reset();
        assertThat(run("--agent-card", "--mail", mail.toString(), "--blocking")).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("This instance refuses.");
    }

    @Test
    void anUncheckedFailureIsATechnicalErrorAndNamesOnlyItsType() throws Exception {
        deliver("a.json", "All good here.");

        final int code =
                Main.run(
                        new String[] {"--mail", mail.toString(), "--stabilityDelayMillis", "0"},
                        Map.of("OTEL_SDK_DISABLED", "true"),
                        failingOnPrintln(new IllegalStateException("content QUJDQUJDQUJD")),
                        new PrintStream(err, true, StandardCharsets.UTF_8));

        assertThat(code).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8))
                .contains("IllegalStateException")
                .doesNotContain("QUJDQUJDQUJD");
    }

    @Test
    void anErrorIsATechnicalErrorAndNotARefusal() throws Exception {
        deliver("a.json", "All good here.");

        final int code =
                Main.run(
                        new String[] {"--mail", mail.toString(), "--stabilityDelayMillis", "0"},
                        Map.of("OTEL_SDK_DISABLED", "true"),
                        failingOnPrintln(new StackOverflowError("content QUJDQUJDQUJD")),
                        new PrintStream(err, true, StandardCharsets.UTF_8));

        assertThat(code).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8))
                .contains("StackOverflowError")
                .doesNotContain("QUJDQUJDQUJD");
    }

    /** Stands in for any component that fails unchecked in the middle of a run. */
    static PrintStream failingOnPrintln(final Throwable failure) {
        return new PrintStream(java.io.OutputStream.nullOutputStream()) {

            @Override
            public void println(final String line) {
                if (failure instanceof RuntimeException ex) {
                    throw ex;
                }
                throw (Error) failure;
            }
        };
    }

    /** Two modes, or an option without its mode: neither may run as the first mode alone. */
    static Stream<Arguments> whatCannotRunTogether() {
        return Stream.of(
                Arguments.of(
                        List.of("--agent-card", "--calibrate"),
                        List.of("--agent-card", "--calibrate")),
                Arguments.of(
                        List.of("--agent-card", "--dry-run", "--file", "F"),
                        List.of("--agent-card", "--dry-run")),
                Arguments.of(
                        List.of("--agent-card", "--watch"), List.of("--agent-card", "--watch")),
                Arguments.of(
                        List.of("--calibrate", "--dry-run", "--file", "F"),
                        List.of("--calibrate", "--dry-run")),
                Arguments.of(List.of("--calibrate", "--watch"), List.of("--calibrate", "--watch")),
                Arguments.of(
                        List.of("--dry-run", "--file", "F", "--watch"),
                        List.of("--dry-run", "--watch")),
                Arguments.of(List.of("--calibrate", "--file", "F"), List.of("--file", "--dry-run")),
                Arguments.of(
                        List.of("--agent-card", "--file", "F"), List.of("--file", "--dry-run")),
                Arguments.of(
                        List.of("--agent-card", "--dir", "D"), List.of("--dir", "--calibrate")));
    }

    @ParameterizedTest
    @MethodSource("whatCannotRunTogether")
    void aCommandLineAskingForWhatCannotRunTogetherRunsNothing(
            final List<String> given, final List<String> named) throws Exception {
        deliver("a.json", "Take this: " + "QUJD".repeat(20));
        final String file = mail.resolve("incoming/a.json").toString();
        final List<String> args = new ArrayList<>();
        final String dir = mail.resolve("incoming").toString();
        given.forEach(arg -> args.add(arg.equals("F") ? file : arg.equals("D") ? dir : arg));
        args.addAll(List.of("--mail", mail.toString(), "--stabilityDelayMillis", "0"));

        assertThat(run(args.toArray(String[]::new)))
                .as(
                        "a command line asking for what cannot run together is a configuration that cannot be used")
                .isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8))
                .as("the refusal names what was asked for")
                .contains(named);
        assertThat(out.toString(StandardCharsets.UTF_8))
                .as("no mode ran, so none printed a verdict, a card or a configuration")
                .isEmpty();
        assertThat(mail.resolve("incoming/a.json")).as("nothing was moved").exists();
        assertThat(mail.resolve("filter/feedback")).as("nothing was answered").isEmptyDirectory();
    }

    @Test
    void aDryRunMovesNothing() throws Exception {
        deliver("b.json", "Take this: " + "QUJD".repeat(20));
        assertThat(
                        run(
                                "--dry-run",
                                "--file",
                                mail.resolve("incoming/b.json").toString(),
                                "--blocking"))
                .isEqualTo(1);
        assertThat(mail.resolve("incoming/b.json")).exists();
        assertThat(mail.resolve("filter/feedback")).isEmptyDirectory();
        assertThat(out.toString(StandardCharsets.UTF_8))
                .contains("ENCODING/LONG_TOKEN")
                .doesNotContain("QUJDQUJD");
    }

    /** A fixture's message, copied into the mailbox for a dry run. */
    String fixture(final String resource) throws Exception {
        final Path file = mail.resolve("incoming").resolve(Path.of(resource).getFileName());
        Files.copy(Path.of("src/test/resources").resolve(resource), file);
        return file.toString();
    }

    @Test
    void aForgePagePassesOnlyWhenTheCommandLineNamesItInbound() throws Exception {
        final String page = fixture("inbound/accept-forge-page.json");

        assertThat(run("--dry-run", "--file", page, "--inbound"))
                .as("a forge's page, named inbound")
                .isZero();
        out.reset();
        assertThat(run("--dry-run", "--file", page))
                .as("the same page, as if a task had sent it")
                .isEqualTo(1);
        assertThat(out.toString(StandardCharsets.UTF_8))
                .as("refused for its direction")
                .contains("PROFILE/WRONG_DIRECTION");
    }

    @Test
    void aSubmissionPassesOnlyWithoutInbound() throws Exception {
        final String submission = fixture("fixtures/accept-comment-submitted.json");

        assertThat(run("--dry-run", "--file", submission)).as("a task's submission").isZero();
        out.reset();
        assertThat(run("--dry-run", "--file", submission, "--inbound"))
                .as("the same submission, named inbound")
                .isEqualTo(1);
        assertThat(out.toString(StandardCharsets.UTF_8))
                .as("refused for its direction")
                .contains("PROFILE/WRONG_DIRECTION");
    }

    @Test
    void theDirectionSwitchTakesNoValue() throws Exception {
        final String page = fixture("inbound/accept-forge-page.json");

        assertThat(run("--dry-run", "--file", page, "--inbound", "true"))
                .as("one form of the switch only")
                .isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8))
                .as("the value is named as unexpected")
                .contains("Unexpected argument 'true'");
    }

    @Test
    void aConfigurationFileCannotNameTheDirection() throws Exception {
        final String page = fixture("inbound/accept-forge-page.json");
        final Path config = mail.resolve("filter.properties");
        Files.writeString(config, "inbound=true\n");

        assertThat(run("--dry-run", "--file", page, "--config", config.toString()))
                .as("a configuration file serves every direction")
                .isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8))
                .as("the start names the switch that does")
                .contains("--inbound");
    }
}
