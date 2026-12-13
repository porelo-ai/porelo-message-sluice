package org.fuin.porelo.msgsluice.packages;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The packages' prerm, which deb runs as prerm and rpm as %preun, run in sh with porelo replaced by
 * a stub: a removal must not go on while a task holds the filter or the lock cannot be checked, and
 * an upgrade must not be stopped by a task that holds it.
 */
class RemovalScriptTest {

    private static final Path SCRIPT = Path.of("../../dist-common/package/prerm");

    private static final String PORELO = "/usr/bin/porelo";

    private static final String LOCK = "/run/porelo-features/filter.lock";

    @TempDir Path tmp;

    @ParameterizedTest
    @ValueSource(strings = {"remove", "0"})
    void aRemovalTakesTheLockUntilThePackageManagerEnds(final String argument) throws Exception {
        final Run run = run(argument, 0);

        assertThat(run.exit()).as("a free lock lets the removal go on: " + run.output()).isZero();
        assertThat(run.porelo())
                .as("porelo takes the filter's lock until the script's parent, the package manager, ends")
                .isEqualTo("feature take filter --until-pid " + ProcessHandle.current().pid());
    }

    @ParameterizedTest
    @CsvSource({"75, 75", "69, 69", "64, 69", "127, 69", "126, 69", "1, 69"})
    void aRemovalStopsWhenTheLockIsNotTaken(final int poreloExit, final int exit) throws Exception {
        final Run run = run("remove", poreloExit);

        assertThat(run.exit())
                .as("held stops with 75, anything else as cannot check with 69: " + run.output())
                .isEqualTo(exit);
    }

    @ParameterizedTest
    @ValueSource(strings = {"upgrade", "failed-upgrade", "deconfigure", "1", "2", "12"})
    void anUpgradeTakesNoLock(final String argument) throws Exception {
        final Run run = run(argument, 75);

        assertThat(run.exit()).as("a held filter does not stop an upgrade: " + run.output()).isZero();
        assertThat(run.porelo()).as("porelo was not called").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "uninstall", "-1", "00", "purge now"})
    void anUnknownCallStopsAsCannotCheck(final String argument) throws Exception {
        final Run run = run(argument, 0);

        assertThat(run.exit()).as("a call that is neither a removal nor an upgrade stops: " + run.output())
                .isEqualTo(69);
        assertThat(run.porelo()).as("porelo was not called").isEmpty();
    }

    @Test
    void withoutPoreloAFreeLockLetsTheRemovalGoOn() throws Exception {
        final Run run = runWithoutPorelo(lock(), false);

        assertThat(run.exit()).as("nothing holds the lock: " + run.output()).isZero();
    }

    @Test
    void withoutPoreloAHeldLockStopsTheRemoval() throws Exception {
        final Run run = runWithoutPorelo(lock(), true);

        assertThat(run.exit()).as("a shared holder stops the removal as held: " + run.output()).isEqualTo(75);
    }

    @Test
    void withoutPoreloAMissingLockStopsAsCannotCheck() throws Exception {
        final Path missing = tmp.resolve("missing.lock");

        final Run run = runWithoutPorelo(missing, false);

        assertThat(run.exit()).as("no lock file cannot be checked: " + run.output()).isEqualTo(69);
        assertThat(missing).as("the check made no lock file").doesNotExist();
    }

    private Path lock() throws Exception {
        final Path lock = tmp.resolve("filter.lock");
        Files.writeString(lock, "", StandardCharsets.UTF_8);
        return lock;
    }

    /** The script with porelo at a path where it is not, and the lock at {@code lock}, held shared or not. */
    private Run runWithoutPorelo(final Path lock, final boolean held) throws Exception {
        final String text = Files.readString(SCRIPT, StandardCharsets.UTF_8);
        assertThat(text).as("the script names the lock's path").contains(LOCK);
        final Path script = tmp.resolve("prerm");
        Files.writeString(
                script,
                text.replace(PORELO, tmp.resolve("absent/porelo").toString()).replace(LOCK, lock.toString()),
                StandardCharsets.UTF_8);
        Process holder = null;
        if (held) {
            // -o keeps the lock in flock alone, so it ends with the process destroyed below.
            holder = new ProcessBuilder("flock", "-o", "-s", lock.toString(), "sleep", "60").start();
            boolean taken = false;
            for (int i = 0; i < 100 && !taken; i++) {
                taken = new ProcessBuilder("flock", "-x", "-n", lock.toString(), "true").start().waitFor() == 1;
                if (!taken) {
                    Thread.sleep(50);
                }
            }
            assertThat(taken).as("the shared holder took the lock").isTrue();
        }
        try {
            return start(script, "remove");
        } finally {
            if (holder != null) {
                holder.destroyForcibly();
            }
        }
    }

    private Run run(final String argument, final int poreloExit) throws Exception {
        final Path stub = tmp.resolve("porelo");
        Files.writeString(
                stub,
                "#!/bin/sh\nprintf '%s ' \"$@\" >>\"$(dirname \"$0\")/calls\"\nexit " + poreloExit + "\n",
                StandardCharsets.UTF_8);
        assertThat(stub.toFile().setExecutable(true)).as("the stub is executable").isTrue();
        final String text = Files.readString(SCRIPT, StandardCharsets.UTF_8);
        assertThat(text).as("the script calls porelo by its path").contains(PORELO);
        final Path script = tmp.resolve("prerm");
        Files.writeString(script, text.replace(PORELO, stub.toString()), StandardCharsets.UTF_8);
        return start(script, argument);
    }

    private Run start(final Path script, final String argument) throws Exception {
        final Path calls = tmp.resolve("calls");
        final Path output = tmp.resolve("output");

        final Process process = new ProcessBuilder("sh", script.toString(), argument)
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start();
        final boolean ended = process.waitFor(60, TimeUnit.SECONDS);
        if (!ended) {
            process.destroyForcibly();
        }
        assertThat(ended).as("the script ended").isTrue();
        final String porelo = Files.exists(calls) ? Files.readString(calls, StandardCharsets.UTF_8).strip() : "";
        return new Run(process.exitValue(), Files.readString(output, StandardCharsets.UTF_8), porelo);
    }

    private record Run(int exit, String output, String porelo) {}
}
