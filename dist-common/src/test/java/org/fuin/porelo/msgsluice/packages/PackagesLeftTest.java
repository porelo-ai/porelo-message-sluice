package org.fuin.porelo.msgsluice.packages;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The workflow's script that names what is left to upload, run in bash with a stand-in for
 * porelo-release. Harm: a release stays published for one architecture alone, or goes up although
 * porelo-release refused it.
 */
class PackagesLeftTest {

    private static final Path SCRIPT = Path.of("../../.github/scripts/packages-left.sh");

    /** Each package below the directory, and where the channel releases holds it. */
    private static final List<String> PACKAGES =
            List.of(
                    "amd64/dist-deb/target/f_1.0.0_amd64.deb",
                    "arm64/dist-deb/target/f_1.0.0_arm64.deb",
                    "amd64/dist-rpm/target/f-1.0.0-1.x86_64.rpm",
                    "arm64/dist-rpm/target/f-1.0.0-1.aarch64.rpm");

    private static final String DEB_TARGET = "porelo-dist-deb/pool/main/p/f/";

    /** Notes each call; "left" answers the file ANSWER and exits LEFT, the other command UNRELEASED. */
    private static final String TOOL =
            """
            #!/bin/bash
            echo "$*" >> "$HOME/calls"
            if [ "$2" = left ]; then
                cat "$HOME/answer"
                exit "$LEFT"
            fi
            exit "$UNRELEASED"
            """;

    @TempDir Path tmp;

    @BeforeEach
    void writeThePackagesAndTheStandIns() throws IOException {
        for (final String each : PACKAGES) {
            Files.createDirectories(tmp.resolve(each).getParent());
            Files.writeString(tmp.resolve(each), each);
        }
        Files.createFile(tmp.resolve("calls"));
        Files.createDirectories(tmp.resolve("bin"));
        program("porelo-release", TOOL);
        program("dpkg-deb", "#!/bin/bash\necho f\n");
    }

    @Test
    void aSnapshotIsUploadedWholeWithoutAsking() throws Exception {
        final Run run = run("snapshots", List.of(), 1, 1);

        assertThat(run.exit()).as(run.errors()).isZero();
        assertThat(run.left()).as("what is left of a snapshot").isEqualTo(paths(PACKAGES));
        assertThat(calls()).as("calls of porelo-release").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void aReleaseThatBrokeOffIsLeftWithWhatTheChannelLacks(final int published) throws Exception {
        final List<String> missing = PACKAGES.subList(published, PACKAGES.size());

        final Run run = run("releases", missing, 0, 1);

        assertThat(run.exit()).as(run.errors()).isZero();
        assertThat(run.left()).as("left after %d of 4 uploads", published).isEqualTo(paths(missing));
        assertThat(calls())
                .as("every package asked after, each with the folder it is uploaded to")
                .containsExactly(
                        "artifactory left "
                                + String.join(
                                        " ",
                                        path(0), DEB_TARGET,
                                        path(1), DEB_TARGET,
                                        path(2), "porelo-dist-rpm/releases/",
                                        path(3), "porelo-dist-rpm/releases/"));
    }

    @Test
    void aNewReleaseIsUploadedWholeOnceTheIndexesLackIt() throws Exception {
        final Run run = run("releases", PACKAGES, 0, 0);

        assertThat(run.exit()).as(run.errors()).isZero();
        assertThat(run.left()).as("what is left of a new release").isEqualTo(paths(PACKAGES));
        assertThat(calls().getLast())
                .as("the indexes asked for both architectures")
                .isEqualTo("artifactory unreleased " + path(0) + " " + path(1));
    }

    @Test
    void aVersionAnIndexNamesIsRefusedAlthoughNoPackageIsThere() throws Exception {
        final Run run = run("releases", PACKAGES, 0, 1);

        assertThat(run.exit()).as("exit when an index names the version").isNotZero();
        assertThat(run.left()).as("nothing to upload").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void aRefusalOfPoreloReleaseLeavesNothingToUpload(final int exit) throws Exception {
        final Run run = run("releases", PACKAGES, exit, 0);

        assertThat(run.exit()).as("exit when porelo-release answers %d", exit).isNotZero();
        assertThat(run.left()).as("nothing to upload").isEmpty();
    }

    @Test
    void anEmptyAnswerIsRefusedAndNotTakenForAnUploadThatIsDone() throws Exception {
        final Run run = run("releases", List.of(), 0, 0);

        assertThat(run.exit()).as("exit when porelo-release names no package").isNotZero();
        assertThat(run.left()).as("nothing to upload").isEmpty();
    }

    private String path(final int index) {
        return tmp.resolve(PACKAGES.get(index)).toString();
    }

    private List<String> paths(final List<String> packages) {
        return packages.stream().map(each -> tmp.resolve(each).toString()).toList();
    }

    private List<String> calls() throws IOException {
        return Files.readAllLines(tmp.resolve("calls"));
    }

    private void program(final String name, final String text) throws IOException {
        final Path file = Files.writeString(tmp.resolve("bin").resolve(name), text);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }

    private Run run(
            final String channel, final List<String> answer, final int left, final int unreleased)
            throws Exception {
        Files.write(tmp.resolve("answer"), paths(answer));
        final Path out = tmp.resolve("out");
        final Path errors = tmp.resolve("errors");
        final ProcessBuilder builder =
                new ProcessBuilder(
                                "bash",
                                SCRIPT.toString(),
                                tmp.toString(),
                                channel,
                                tmp.resolve("bin/porelo-release").toString())
                        .redirectOutput(out.toFile())
                        .redirectError(errors.toFile());
        builder.environment().merge("PATH", tmp.resolve("bin").toString(), (old, bin) -> bin + ":" + old);
        builder.environment().put("HOME", tmp.toString());
        builder.environment().put("LEFT", Integer.toString(left));
        builder.environment().put("UNRELEASED", Integer.toString(unreleased));
        final Process process = builder.start();
        try {
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("the script ended").isTrue();
        } finally {
            process.destroyForcibly();
        }
        return new Run(process.exitValue(), Files.readAllLines(out), Files.readString(errors));
    }

    private record Run(int exit, List<String> left, String errors) {}
}
