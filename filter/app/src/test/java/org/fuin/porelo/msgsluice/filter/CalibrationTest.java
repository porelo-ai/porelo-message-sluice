package org.fuin.porelo.msgsluice.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;
import org.fuin.porelo.msgsluice.filter.detect.DistributionDetector;
import org.fuin.porelo.msgsluice.filter.detect.EntropyDetector;
import org.fuin.porelo.msgsluice.filter.detect.Masked;
import org.fuin.porelo.msgsluice.filter.detect.Normalizer;
import org.fuin.porelo.msgsluice.filter.detect.TextUnderCheck;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CalibrationTest {

    @TempDir Path tmp;

    static String prose(final int i) {
        return "Message "
                + i
                + ": the build is green again, and the retry moved into the scheduler. The suite now "
                + "takes four minutes instead of nine, which is what we wanted before the release on Thursday. "
                + "Please review the change and say whether the new timeout is long enough for the slow machines.";
    }

    static List<Path> listed(final Path dir) throws Exception {
        try (Stream<Path> files = Files.list(dir)) {
            return files.sorted().toList();
        }
    }

    @Test
    void calibrationMeasuresTheSameWindowsAsTheDetectorTheTailIncluded() {
        // 64 plain letters, then six different ones: only a window ending at the text's end sees
        // them.
        final String text = "a".repeat(64) + "qwerty";
        final EntropyDetector detector = new EntropyDetector(0.5, 64, 16, 16);

        assertThat(detector.inspect(new TextUnderCheck("t", 0, text))).isNotEmpty();
        assertThat(Calibration.maxEntropy(text, 64, 16)).isGreaterThan(0.5);
    }

    @Test
    void withoutADirectoryItReadsTheCorpus() throws Exception {
        final Path sent = Files.createDirectory(tmp.resolve("sent"));
        Files.writeString(
                sent.resolve("m0.json"),
                """
                {"messageId":"m-0","role":"ROLE_AGENT","parts":[{"text":"%s"}]}"""
                        .formatted(prose(0)));

        final String report =
                new Calibration(Settings.load(null, Map.of("mail", tmp.toString()))).run(null);

        assertThat(report).contains("calibration over " + sent).contains("1 messages");
    }

    @Test
    void aMissingDirectoryIsRefusedNamingIt() throws Exception {
        final Path missing = tmp.resolve("missing");
        final Calibration calibration =
                new Calibration(Settings.load(null, Map.of("mail", tmp.toString())));

        assertThatThrownBy(() -> calibration.run(missing))
                .isInstanceOf(ConfigException.class)
                .hasMessage("Not a directory: " + missing);
        assertThatThrownBy(() -> calibration.run(null))
                .isInstanceOf(ConfigException.class)
                .hasMessage("Not a directory: " + tmp.resolve("sent"));
    }

    @Test
    void itMovesNothingAndPrintsAConfigurationTheFilterReads() throws Exception {
        final Path dir = Files.createDirectory(tmp.resolve("sent"));
        for (int i = 0; i < 40; i++) {
            Files.writeString(
                    dir.resolve("m" + i + ".json"),
                    """
                    {"messageId":"m-%d","role":"ROLE_AGENT","parts":[{"text":"%s"}]}"""
                            .formatted(i, prose(i)));
        }
        final List<Path> before = listed(dir);

        final String report =
                new Calibration(Settings.load(null, Map.of("mail", tmp.toString()))).run(dir);

        assertThat(listed(dir)).isEqualTo(before);
        assertThat(report)
                .contains("40 messages")
                .contains("would refuse 0")
                .contains("detector.entropy.threshold=")
                .contains("detector.distribution.minWhitespaceShare=");
        final Path properties = Files.writeString(tmp.resolve("calibrated.properties"), report);
        final Settings calibrated = Settings.load(properties, Map.of("mail", tmp.toString()));
        assertThat(Double.parseDouble(calibrated.value("detector.entropy.threshold")))
                .isBetween(3.0, 5.5);
        assertThat(
                        Double.parseDouble(
                                calibrated.value("detector.distribution.maxChiSquarePerLetter")))
                .isLessThan(2.7);
    }

    // The harm below: a person switches a mailbox to blocking with the thresholds --calibrate
    // suggests; a wrong number either lets encoded data through or refuses the mailbox's own mail.

    private static final String ENTROPY = "detector.entropy.threshold";

    private static final String CHI = "detector.distribution.maxChiSquarePerLetter";

    private static final String WHITESPACE = "detector.distribution.minWhitespaceShare";

    private static final int WINDOW = 64;

    private static final int STEP = 16;

    /** The defaults of detector.entropy.minLength and detector.distribution.minLength. */
    private static final int MIN_ENTROPY = 64;

    private static final int MIN_DISTRIBUTION = 200;

    /**
     * Three texts that measure apart on every key, so the largest, the middle and the smallest are
     * three values and a percentile taken from the wrong rank shows.
     */
    private static final List<String> DIFFERENT =
            List.of(
                    prose(0),
                    "Short note for the team: the deploy finished, every check passed, and the"
                            + " cache was warmed by hand. Nothing else to do tonight; we look at the"
                            + " slow queries again tomorrow morning, together with the new index on"
                            + " the orders table.",
                    "Quick question about quarterly zebra jackets: why would vexing jumbo"
                            + " quizzes keep puzzling wizards? Fix my hex box, then pack my box with"
                            + " five dozen liquor jugs; the quick brown fox jumps over every lazy"
                            + " dog in the yard.");

    @Test
    void separableMeasuresSuggestTheMidpointBetweenTheDirectoryAndTheEncodings() throws Exception {
        final List<String> texts = DIFFERENT;
        final Measured measured = measured(texts);
        assertThat(measured.entropy()).doesNotHaveDuplicates();
        assertThat(measured.chi()).doesNotHaveDuplicates();
        assertThat(measured.whitespace()).doesNotHaveDuplicates();
        final double entropyMax = Collections.max(measured.entropy());
        final double chiMax = Collections.max(measured.chi());
        final double whitespaceMin = Collections.min(measured.whitespace());

        final String report =
                calibrate(
                        texts,
                        new Calibration.Reference(
                                above(entropyMax + 1),
                                above(chiMax + 1),
                                below(whitespaceMin - 0.05)));

        // p99 of three values is the largest, p1 the smallest; p5 and p95 of the encodings the
        // values above() and below() place at those ranks.
        assertThat(suggested(report, ENTROPY)).isEqualTo(format(entropyMax + 0.5, 2));
        assertThat(suggested(report, CHI)).isEqualTo(format(chiMax + 0.5, 2));
        assertThat(suggested(report, WHITESPACE)).isEqualTo(format(whitespaceMin - 0.025, 3));
        assertThat(directory(report, ENTROPY)).startsWith("n=3 ");
        assertThat(directory(report, CHI)).startsWith("n=3 ");
        assertThat(directory(report, WHITESPACE)).startsWith("n=3 ");
    }

    @Test
    void whereTheDirectoryReachesTheEncodingsTheCurrentValueStays() throws Exception {
        final List<String> texts = DIFFERENT;
        final Measured measured = measured(texts);

        final String report =
                calibrate(
                        texts,
                        new Calibration.Reference(
                                above(Collections.max(measured.entropy())),
                                above(Collections.max(measured.chi())),
                                below(Collections.min(measured.whitespace()))));

        assertThat(suggested(report, ENTROPY)).as("equal, not below").isEqualTo("4.5");
        assertThat(suggested(report, CHI)).as("equal, not below").isEqualTo("2.0");
        assertThat(suggested(report, WHITESPACE)).as("equal, not above").isEqualTo("0.08");
    }

    @Test
    void aTextOfExactlyTheMinimumLengthIsMeasuredAndOneShorterIsNot() throws Exception {
        final Calibration.Reference reference =
                new Calibration.Reference(above(9), above(99), below(0));

        final String entropyOnly = calibrate(List.of(text(MIN_ENTROPY)), reference);
        assertThat(directory(entropyOnly, ENTROPY)).as("exactly its minimum").startsWith("n=1 ");
        assertThat(directory(entropyOnly, CHI)).as("below its minimum").isEqualTo("no values");
        assertThat(suggested(entropyOnly, CHI)).isEqualTo("2.0");
        assertThat(suggested(entropyOnly, WHITESPACE)).isEqualTo("0.08");

        final String neither = calibrate(List.of(text(MIN_ENTROPY - 1)), reference);
        assertThat(directory(neither, ENTROPY)).as("one below its minimum").isEqualTo("no values");
        assertThat(suggested(neither, ENTROPY)).isEqualTo("4.5");

        final String distribution = calibrate(List.of(text(MIN_DISTRIBUTION)), reference);
        assertThat(directory(distribution, CHI)).as("exactly its minimum").startsWith("n=1 ");
        assertThat(directory(distribution, WHITESPACE)).startsWith("n=1 ");

        final String short1 = calibrate(List.of(text(MIN_DISTRIBUTION - 1)), reference);
        assertThat(directory(short1, CHI)).as("one below its minimum").isEqualTo("no values");
        assertThat(directory(short1, WHITESPACE)).isEqualTo("no values");
    }

    @Test
    void aPercentileIsTheValueAtTheRankItNamesRoundedUp() {
        final List<Double> values = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            values.add((double) i);
        }
        Collections.shuffle(values, new Random(1));

        assertThat(Calibration.percentile(values, 0)).isEqualTo(1.0);
        assertThat(Calibration.percentile(values, 5)).isEqualTo(1.0);
        assertThat(Calibration.percentile(values, 6)).as("rank 1.2, rounded up").isEqualTo(2.0);
        assertThat(Calibration.percentile(values, 50)).isEqualTo(10.0);
        assertThat(Calibration.percentile(values, 95)).isEqualTo(19.0);
        assertThat(Calibration.percentile(values, 99)).as("rank 19.8, rounded up").isEqualTo(20.0);
        assertThat(Calibration.percentile(values, 100)).isEqualTo(20.0);
        for (final int p : new int[] {0, 1, 50, 99, 100}) {
            assertThat(Calibration.percentile(List.of(7.0), p)).isEqualTo(7.0);
        }
    }

    private record Measured(List<Double> entropy, List<Double> chi, List<Double> whitespace) {}

    /** Each text measured as the calibration measures a message's text. */
    private static Measured measured(final List<String> texts) {
        final List<Double> entropy = new ArrayList<>();
        final List<Double> chi = new ArrayList<>();
        final List<Double> whitespace = new ArrayList<>();
        for (final String text : texts) {
            final String masked = Masked.of(Normalizer.normalize(text).text()).text();
            assertThat(masked.strip().length()).isGreaterThanOrEqualTo(MIN_DISTRIBUTION);
            entropy.add(Calibration.maxEntropy(masked, WINDOW, STEP));
            chi.add(DistributionDetector.chiSquarePerLetter(masked));
            whitespace.add(DistributionDetector.whitespaceShare(masked));
        }
        return new Measured(entropy, chi, whitespace);
    }

    /** Forty encodings whose 5th percentile (rank 2) is this value; below and above it others. */
    private static List<Double> above(final double lowest) {
        final List<Double> values = new ArrayList<>(Collections.nCopies(38, lowest + 1));
        values.add(lowest);
        values.add(lowest - 1);
        return values;
    }

    /** Forty encodings whose 95th percentile (rank 38) is this value; below and above it others. */
    private static List<Double> below(final double highest) {
        final List<Double> values = new ArrayList<>(Collections.nCopies(37, highest - 1));
        values.add(highest);
        values.add(highest + 1);
        values.add(highest + 1);
        return values;
    }

    /** Plain words, exactly this long, not ending in a space. */
    private static String text(final int length) {
        final String words = "the build is green again and the suite runs faster now ".repeat(10);
        final String text = words.substring(0, length - 1) + "x";
        assertThat(Masked.of(Normalizer.normalize(text).text()).text().strip()).hasSize(length);
        return text;
    }

    private String calibrate(final List<String> texts, final Calibration.Reference reference)
            throws Exception {
        final Path dir = Files.createDirectories(tmp.resolve("dir" + texts.hashCode()));
        for (int i = 0; i < texts.size(); i++) {
            Files.writeString(
                    dir.resolve("m" + i + ".json"),
                    """
                    {"messageId":"m-%d","role":"ROLE_AGENT","parts":[{"text":"%s"}]}"""
                            .formatted(i, texts.get(i)));
        }
        final String report =
                new Calibration(
                                Settings.load(null, Map.of("mail", tmp.toString())),
                                (window, step, minDistribution) -> {
                                    assertThat(List.of(window, step, minDistribution))
                                            .isEqualTo(List.of(WINDOW, STEP, MIN_DISTRIBUTION));
                                    return reference;
                                })
                        .run(dir);
        assertThat(report).contains("# " + texts.size() + " messages, ");
        return report;
    }

    /** The value the report suggests for this key. */
    private static String suggested(final String report, final String key) {
        return report.lines()
                .filter(line -> line.startsWith(key + "="))
                .map(line -> line.substring(key.length() + 1))
                .reduce((a, b) -> a + " | " + b)
                .orElse("none");
    }

    /** The directory's distribution the report prints for this key. */
    private static String directory(final String report, final String key) {
        final List<String> lines = report.lines().toList();
        final int header = lines.indexOf("# " + key + " (now " + current(key) + ")");
        assertThat(header).as("the header of " + key).isNotNegative();
        final String line = lines.get(header + 1);
        assertThat(line).startsWith("#   directory ");
        return line.substring("#   directory ".length());
    }

    private static String current(final String key) {
        return switch (key) {
            case ENTROPY -> "4.5";
            case CHI -> "2.0";
            default -> "0.08";
        };
    }

    private static String format(final double value, final int decimals) {
        return String.format(Locale.ROOT, "%." + decimals + "f", value);
    }
}
