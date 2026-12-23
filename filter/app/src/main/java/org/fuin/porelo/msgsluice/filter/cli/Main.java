package org.fuin.porelo.msgsluice.filter.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.fuin.porelo.msgsluice.filter.AgentCard;
import org.fuin.porelo.msgsluice.filter.Calibration;
import org.fuin.porelo.msgsluice.filter.ConfigException;
import org.fuin.porelo.msgsluice.filter.FileResult;
import org.fuin.porelo.msgsluice.filter.FileScreening;
import org.fuin.porelo.msgsluice.filter.LimitFactors;
import org.fuin.porelo.msgsluice.filter.MessageSluice;
import org.fuin.porelo.msgsluice.filter.Settings;
import org.fuin.porelo.msgsluice.filter.io.DirectoryLock;
import org.fuin.porelo.msgsluice.filter.telemetry.Telemetry;
import org.jspecify.annotations.Nullable;

/**
 * The command line.
 *
 * <pre>
 * porelo-message-sluice --mail &lt;task state&gt;/mail [--blocking] [--inbound] [--watch] [--config file] [--limits line] [--&lt;key&gt; value ...]
 * porelo-message-sluice --dry-run --file msg.json [--inbound] [--&lt;key&gt; value ...]
 * porelo-message-sluice --calibrate [--dir &lt;messages&gt;] [--&lt;key&gt; value ...]   prints a properties file
 * porelo-message-sluice --agent-card --mail &lt;dir&gt;                                  prints its A2A agent card
 * porelo-message-sluice --screen &lt;file&gt; [--screen &lt;file&gt; ...] [--config file] [--limits line]   screens files given to a task
 * porelo-message-sluice describe                                                      prints what porelo finds it as
 * </pre>
 *
 * {@code --inbound} says the messages come from a peer the host does not vouch for, such as a
 * forge; without it they are what a task sends.
 *
 * <p>Exit codes: 0 everything accepted, 1 something refused, 2 a technical error or a configuration
 * that cannot be used, 64 a limits line given with {@code --limits} that cannot be read, or {@code
 * describe} given anything more.
 */
public final class Main {

    private Main() {}

    public static void main(final String[] args) {
        System.exit(run(args, System.getenv(), System.out, System.err));
    }

    /**
     * Everything but {@code System.exit}, so a test can run it.
     *
     * @param environment only {@link Telemetry} reads it, never a setting
     */
    public static int run(
            final String[] args,
            final Map<String, String> environment,
            final PrintStream out,
            final PrintStream err) {
        try {
            return runChecked(args, environment, out, err);
        } catch (final RuntimeException | Error ex) {
            // Escaping, it would end the JVM with 1, which says "something refused" rather than
            // "not checked".
            // Only the type: a message may quote what was being read.
            err.println(
                    "porelo-message-sluice-filter: technical error: " + ex.getClass().getName());
            return 2;
        }
    }

    private static int runChecked(
            final String[] args,
            final Map<String, String> environment,
            final PrintStream out,
            final PrintStream err) {
        final Map<String, String> cli = new LinkedHashMap<>();
        Path configFile = null;
        Path dryRunFile = null;
        final Set<String> modes = new LinkedHashSet<>();
        final List<Path> screened = new ArrayList<>();
        Path calibrateDir = null;
        if (args.length > 0 && Describe.ARGUMENT.equals(args[0])) {
            if (args.length != 1) {
                err.println("porelo-message-sluice-filter: usage: describe");
                return 64;
            }
            out.println(Describe.json());
            return 0;
        }
        // Porelo's contract: a bad limits line is refused with 64 before anything else is read.
        for (int i = 0; i + 1 < args.length; i++) {
            if ("--limits".equals(args[i])) {
                try {
                    LimitFactors.parse(args[i + 1]);
                } catch (final ConfigException ex) {
                    err.println("porelo-message-sluice-filter: --limits: " + ex.getMessage());
                    return 64;
                }
            }
        }
        try {
            for (int i = 0; i < args.length; i++) {
                final String arg = args[i];
                switch (arg) {
                    case "--watch", "--dry-run", "--calibrate", "--agent-card" -> modes.add(arg);
                    case "--dir" -> calibrateDir = Path.of(value(args, ++i, arg));
                    case "--blocking" -> cli.put("blocking", "true");
                    case "--inbound" -> cli.put(Settings.INBOUND, "true");
                    case "--no-receipt" -> cli.put("receiptOnApproval", "false");
                    case "--config" -> configFile = Path.of(value(args, ++i, arg));
                    case "--file" -> dryRunFile = Path.of(value(args, ++i, arg));
                    case "--screen" -> {
                        modes.add(arg);
                        screened.add(Path.of(value(args, ++i, arg)));
                    }
                    case "--limits" -> cli.put("limits", value(args, ++i, arg));
                    case "--category" -> {
                        final String[] kv = value(args, ++i, arg).split("=", 2);
                        if (kv.length != 2) {
                            throw new ConfigException("--category takes CATEGORY=SEVERITY");
                        }
                        cli.put("decision.severity." + kv[0], kv[1]);
                    }
                    default -> {
                        if (!arg.startsWith("--") || arg.length() == 2) {
                            throw new ConfigException("Unexpected argument '" + arg + "'");
                        }
                        cli.put(arg.substring(2), value(args, ++i, arg));
                    }
                }
            }
            // Before anything runs: taking the first mode would silently drop what else was asked.
            if (modes.size() > 1) {
                throw new ConfigException(String.join(" and ", modes) + " cannot run together");
            }
            final boolean watch = modes.contains("--watch");
            final boolean dryRun = modes.contains("--dry-run");
            final boolean calibrate = modes.contains("--calibrate");
            if (calibrateDir != null && !calibrate) {
                throw new ConfigException("--dir is only for --calibrate");
            }
            if (dryRunFile != null && !dryRun) {
                throw new ConfigException("--file is only for --dry-run");
            }
            if (modes.contains("--screen")) {
                return screen(screened, configFile, cli, environment, out, err);
            }
            if (modes.contains("--agent-card")) {
                final Settings settings = Settings.load(configFile, cli);
                out.println(
                        new ObjectMapper()
                                .writerWithDefaultPrettyPrinter()
                                .writeValueAsString(
                                        AgentCard.of(
                                                new ObjectMapper(),
                                                settings.config(),
                                                MessageSluice.version())));
                return 0;
            }
            if (calibrate) {
                return calibrate(calibrateDir, configFile, cli, out);
            }
            if (dryRun) {
                if (dryRunFile == null) {
                    throw new ConfigException("--dry-run needs --file");
                }
                return dryRun(dryRunFile, configFile, cli, out);
            }
            final Settings settings = Settings.load(configFile, cli);
            final Telemetry telemetry = telemetry(environment, err);
            try {
                final MessageSluice.RunSummary summary =
                        sluice(settings, err::println, telemetry)
                                .serve(
                                        watch,
                                        () -> started(settings, err),
                                        each -> out.println(each.describe()));
                return summary == null ? 0 : summary.exitCode();
            } finally {
                telemetry.afterPass();
            }
        } catch (final ConfigException | DirectoryLock.LockedException ex) {
            err.println("porelo-message-sluice-filter: " + ex.getMessage());
            return 2;
        } catch (final IOException ex) {
            err.println(
                    "porelo-message-sluice-filter: "
                            + ex.getClass().getSimpleName()
                            + ": "
                            + ex.getMessage());
            return 2;
        }
    }

    private static void started(final Settings settings, final PrintStream err) {
        err.println(
                "porelo-message-sluice-filter "
                        + MessageSluice.version()
                        + " - "
                        + (settings.config().blocking()
                                ? "BLOCKING: refused messages are refused"
                                : "REPORTING: nothing is refused for its content until blocking is switched on"));
        settings.describe().forEach(line -> err.println("  " + line));
    }

    private static Telemetry telemetry(
            final Map<String, String> environment, final PrintStream err) {
        return Telemetry.start(
                environment,
                MessageSluice.version(),
                line -> err.println("porelo-message-sluice-filter: " + line));
    }

    private static MessageSluice sluice(
            final Settings settings, final Consumer<String> log, final Telemetry telemetry) {
        return new MessageSluice(
                settings.config(),
                settings.detectors(),
                settings.codeDetectors(),
                Clock.systemUTC(),
                log,
                telemetry);
    }

    private static int dryRun(
            final Path file,
            final @Nullable Path configFile,
            final Map<String, String> cli,
            final PrintStream out)
            throws ConfigException, IOException {
        final Path absolute = file.toAbsolutePath();
        final Path parent = absolute.getParent();
        final FileResult result =
                sluice(
                                Settings.forDirectory(
                                        configFile, cli, parent == null ? absolute : parent),
                                line -> {},
                                Telemetry.off())
                        .dryRun(file);
        out.println(result.describe());
        return switch (result.outcome()) {
            case ACCEPTED -> 0;
            case REJECTED, UNPROCESSABLE -> 1;
            default -> 2;
        };
    }

    /**
     * Screens the files given to a task: one verdict line per file, in order, or none at all when a
     * file cannot be screened. Only a configuration file and the limits apply; nothing else of a
     * mailbox pass does.
     */
    private static int screen(
            final List<Path> files,
            final @Nullable Path configFile,
            final Map<String, String> cli,
            final Map<String, String> environment,
            final PrintStream out,
            final PrintStream err)
            throws ConfigException, IOException {
        final Set<String> other = new LinkedHashSet<>(cli.keySet());
        other.remove("limits");
        if (!other.isEmpty()) {
            throw new ConfigException(
                    "--screen takes only --config and --limits, not --"
                            + String.join(", --", other));
        }
        // The mailbox's directories are named under the first file's, as a dry run's are, and
        // never used: screening reads only the files it is given.
        final Path first = files.get(0).toAbsolutePath();
        final Path parent = first.getParent();
        final Settings settings =
                Settings.forDirectory(configFile, cli, parent == null ? first : parent);
        final Telemetry telemetry = telemetry(environment, err);
        try {
            final List<FileScreening.Screened> verdicts =
                    new FileScreening(settings.config(), settings.detectors(), telemetry)
                            .screen(files);
            verdicts.forEach(each -> out.println(each.describe()));
            return verdicts.stream().allMatch(FileScreening.Screened::accepted) ? 0 : 1;
        } catch (final FileScreening.Unscreened ex) {
            err.println("porelo-message-sluice-filter: " + ex.getMessage());
            return 2;
        } finally {
            telemetry.afterPass();
        }
    }

    /** Reads a directory, moves nothing, and prints a properties file. */
    private static int calibrate(
            final @Nullable Path dir,
            final @Nullable Path configFile,
            final Map<String, String> cli,
            final PrintStream out)
            throws ConfigException, IOException {
        out.print(new Calibration(Settings.forDirectory(configFile, cli, dir)).run(dir));
        return 0;
    }

    private static String value(final String[] args, final int i, final String option)
            throws ConfigException {
        if (i >= args.length) {
            throw new ConfigException(option + " needs a value");
        }
        return args[i];
    }

    /** For a test: the options this command line knows beside the configuration keys. */
    static List<String> flags() {
        return List.of(
                "--watch",
                "--dry-run",
                "--calibrate",
                "--agent-card",
                "--dir",
                "--blocking",
                "--inbound",
                "--no-receipt",
                "--config",
                "--file",
                "--category",
                "--limits",
                "--screen");
    }
}
