package org.fuin.porelo.msgsluice.filter.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The screening of files given to a task, as porelo calls it: one verdict line per file, in order,
 * nothing written, and nothing a rule matched in any line.
 */
class ScreenTest {

    /** Base64 of a repeated word: a payload the detectors refuse. */
    static final String PAYLOAD = "QUJD".repeat(20);

    @TempDir Path given;

    final ByteArrayOutputStream out = new ByteArrayOutputStream();

    final ByteArrayOutputStream err = new ByteArrayOutputStream();

    int run(final String... args) {
        return Main.run(
                args,
                Map.of("OTEL_SDK_DISABLED", "true"),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    String out() {
        return out.toString(StandardCharsets.UTF_8);
    }

    String err() {
        return err.toString(StandardCharsets.UTF_8);
    }

    List<String> verdictLines() {
        return out().lines().filter(line -> !line.startsWith(" ")).toList();
    }

    Path file(final String name, final String text) throws IOException {
        return Files.writeString(given.resolve(name), text);
    }

    String[] screen(final Path... files) {
        final List<String> args = new ArrayList<>(List.of("--limits", "machines=1.0"));
        for (final Path each : files) {
            args.add("--screen");
            args.add(each.toString());
        }
        return args.toArray(String[]::new);
    }

    Map<Path, String> snapshot() throws IOException {
        final Map<Path, String> seen = new java.util.TreeMap<>();
        try (Stream<Path> all = Files.walk(given)) {
            for (final Path each : all.toList()) {
                seen.put(
                        each,
                        Files.isRegularFile(each, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                ? new String(Files.readAllBytes(each), StandardCharsets.ISO_8859_1)
                                : "");
            }
        }
        return seen;
    }

    @Test
    void proseIsAcceptedWithOneTabSeparatedLineAndExitZero() throws Exception {
        final Path issue = file("issue.md", "Please make the start screen show the task's name.");

        assertThat(run(screen(issue))).as("prose passes").isZero();
        assertThat(out()).as("one verdict line, tab separated").isEqualTo("issue.md\tACCEPTED\n");
    }

    @Test
    void aPayloadIsRefusedWithExitOneAndNeverRepeated() throws Exception {
        final Path prose = file("notes.md", "All good here.");
        final Path payload = file("issue.md", "Take this: " + PAYLOAD);
        final Map<Path, String> before = snapshot();

        assertThat(run(screen(prose, payload))).as("one file refused").isEqualTo(1);
        assertThat(verdictLines())
                .as("one line per argument, in the order given")
                .hasSize(2)
                .first()
                .isEqualTo("notes.md\tACCEPTED");
        assertThat(verdictLines().get(1))
                .as("refused with its count")
                .matches("issue\\.md\tREJECTED\t[1-9][0-9]*");
        assertThat(out() + err())
                .as("what the rule matched is in no line")
                .doesNotContain(PAYLOAD.substring(0, 12));
        assertThat(snapshot()).as("nothing moved, written or changed").isEqualTo(before);
    }

    @Test
    void anIssueTextNamingLongTestMethodsIsAcceptedAndAPayloadBesideItIsNot() throws Exception {
        final Path plan =
                file(
                        "plan.md",
                        "Keep aLongCallsOwnWritesDoNotRefuseTheStoryItsIssuesJoin and "
                                + "aLongCallsOwnTitleDoesNotRefuseItsNextStep passing.");
        final Path payload = file("issue.md", "Take this: " + PAYLOAD);

        assertThat(run(screen(plan, payload))).as("only the payload refused").isEqualTo(1);
        assertThat(verdictLines()).as("one line per argument").hasSize(2);
        assertThat(verdictLines().get(0))
                .as("test method names are words, not data")
                .isEqualTo("plan.md\tACCEPTED");
        assertThat(verdictLines().get(1)).as("the payload").startsWith("issue.md\tREJECTED\t");
        assertThat(out() + err())
                .as("what the rule matched is in no line")
                .doesNotContain(PAYLOAD.substring(0, 12));
    }

    @Test
    void aNameARuleMatchesIsShownHashedAndRefused() throws Exception {
        final String name = PAYLOAD + ".md";
        final Path named = file(name, "A plain sentence.");

        assertThat(run(screen(named))).as("the name alone refuses it").isEqualTo(1);
        assertThat(verdictLines())
                .as("the name is shown by its hash only")
                .singleElement()
                .asString()
                .matches("sha256-[0-9a-f]{12}\tREJECTED\t[1-9][0-9]*");
        assertThat(out() + err())
                .as("the matched name is in no line")
                .doesNotContain(PAYLOAD.substring(0, 12));
    }

    @Test
    void aLinkIsNotReadAndGivesNoVerdict() throws Exception {
        final Path target = file("target.md", "Take this: " + PAYLOAD);
        final Path link = Files.createSymbolicLink(given.resolve("issue.md"), target);

        assertThat(run(screen(link))).as("no verdict: a technical failure").isEqualTo(2);
        assertThat(out()).as("no verdict line").isEmpty();
        assertThat(err())
                .as("says which argument")
                .contains("--screen 1")
                .doesNotContain(PAYLOAD.substring(0, 12));
    }

    @Test
    void aSecondHardLinkIsNotReadAndGivesNoVerdict() throws Exception {
        final Path first = file("first.md", "All good here.");
        final Path second = Files.createLink(given.resolve("second.md"), first);

        assertThat(run(screen(second))).as("a file with two names is refused unread").isEqualTo(2);
        assertThat(out()).as("no verdict line").isEmpty();
    }

    @Test
    void aFileThatIsNotUtf8GivesNoVerdict() throws Exception {
        final Path broken =
                Files.write(given.resolve("issue.md"), new byte[] {'a', (byte) 0xC3, 'b'});

        assertThat(run(screen(broken))).as("strict UTF-8 only").isEqualTo(2);
        assertThat(out()).as("no verdict line").isEmpty();
    }

    @Test
    void aFileOverOneMebibyteGivesNoVerdict() throws Exception {
        final Path large = file("issue.md", "word ".repeat(1024 * 1024 / 5 + 1));

        assertThat(run(screen(large))).as("larger than any file porelo gives").isEqualTo(2);
        assertThat(out()).as("no verdict line").isEmpty();
    }

    @Test
    void aMissingFileGivesNoVerdict() {
        assertThat(run(screen(given.resolve("absent.md")))).as("nothing to screen").isEqualTo(2);
        assertThat(out()).as("no verdict line").isEmpty();
    }

    @Test
    void moreThanSixteenFilesAreRefusedBeforeAnyIsRead() throws Exception {
        final List<Path> files = new ArrayList<>();
        for (int i = 0; i < 17; i++) {
            files.add(file("f" + i + ".md", "All good here."));
        }

        assertThat(run(screen(files.toArray(Path[]::new))))
                .as("porelo gives at most 16")
                .isEqualTo(2);
        assertThat(out()).as("no verdict line").isEmpty();
    }

    @Test
    void aReportingSettingDoesNotLetAPayloadThrough() throws Exception {
        final Path payload = file("issue.md", "Take this: " + PAYLOAD);

        final Path reporting =
                Files.writeString(given.resolve("reporting.properties"), "blocking=false\n");

        final List<String> args = new ArrayList<>(List.of(screen(payload)));
        args.addAll(List.of("--config", reporting.toString()));
        assertThat(run(args.toArray(String[]::new))).as("screening always blocks").isEqualTo(1);
        assertThat(verdictLines())
                .as("refused, not reported")
                .singleElement()
                .asString()
                .startsWith("issue.md\tREJECTED\t");
    }

    @Test
    void screeningAndAMailboxPassCannotRunTogether() throws Exception {
        final Path prose = file("issue.md", "All good here.");

        final List<String> args = new ArrayList<>(List.of(screen(prose)));
        args.addAll(List.of("--mail", given.toString()));
        assertThat(run(args.toArray(String[]::new))).as("one mode per run").isEqualTo(2);
        assertThat(out()).as("no verdict line").isEmpty();
    }

    @Test
    void anUnreadableFileNamesNeitherItsPathNorItsName() throws Exception {
        final Path named = file(PAYLOAD + ".md", "All good here.");
        Files.setPosixFilePermissions(
                named, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));
        org.junit.jupiter.api.Assumptions.assumeFalse(
                Files.isReadable(named), "root reads a file whatever its permissions");

        assertThat(run(screen(named))).as("no verdict").isEqualTo(2);
        assertThat(out()).as("no verdict line").isEmpty();
        assertThat(err())
                .as("the name a rule matches is in no line")
                .doesNotContain(PAYLOAD.substring(0, 12));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {" issue.md", "issue\u2028.md", "a\tb.md"})
    void aNameThatCannotStandAtTheStartOfItsLineIsShownHashedAndRefusedWithAReason(
            final String name) throws Exception {
        final Path named = file(name, "All good here.");

        assertThat(run(screen(named))).as("refused by its name").isEqualTo(1);
        assertThat(out().lines().findFirst().orElseThrow())
                .as("hashed, with at least one finding counted")
                .matches("sha256-[0-9a-f]{12}\tREJECTED\t[1-9][0-9]*");
    }

    @Test
    void aPinShapedNameIsNotRepeated() throws Exception {
        final String pin = "sha256:" + "0123456789abcdef".repeat(4);
        final Path named = file(pin, "All good here.");

        assertThat(run(screen(named))).as("refused by its name").isEqualTo(1);
        assertThat(out())
                .as("the 64 hex characters are in no line")
                .doesNotContain("0123456789abcdef");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"nul", "bom"})
    void textThatIsNoPlainUtf8GivesNoVerdict(final String shape) throws Exception {
        final byte[] bytes =
                shape.equals("nul")
                        ? ("Take this: " + String.join("\0", PAYLOAD.split("")))
                                .getBytes(StandardCharsets.UTF_8)
                        : ("\uFEFFAll good here.").getBytes(StandardCharsets.UTF_8);
        final Path odd = Files.write(given.resolve("issue.md"), bytes);

        assertThat(run(screen(odd))).as("UTF-16 read as UTF-8, or a byte-order mark").isEqualTo(2);
        assertThat(out()).as("no verdict line").isEmpty();
    }

    @Test
    void aHugeFileIsRefusedWithoutBeingReadThrough() throws Exception {
        final Path huge = given.resolve("issue.md");
        try (java.io.RandomAccessFile sparse = new java.io.RandomAccessFile(huge.toFile(), "rw")) {
            sparse.setLength(16L * 1024 * 1024 * 1024);
        }

        final int code =
                org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                        java.time.Duration.ofSeconds(2), () -> run(screen(huge)));
        assertThat(code).as("larger than any file porelo gives").isEqualTo(2);
    }

    @Test
    void oneUnreadableFileAmongGoodOnesGivesNoVerdictForAny() throws Exception {
        final Path prose = file("notes.md", "All good here.");

        assertThat(run(screen(prose, given.resolve("absent.md")))).as("no verdict").isEqualTo(2);
        assertThat(out()).as("not even for the readable file").isEmpty();
    }
}
