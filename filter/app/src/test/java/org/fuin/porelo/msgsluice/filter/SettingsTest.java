package org.fuin.porelo.msgsluice.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.fuin.porelo.msgsluice.filter.detect.LongTokenDetector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsTest {

    @TempDir Path tmp;

    @Test
    void anUnknownKeyAbortsTheStartWhereverItComesFrom() throws Exception {
        final Path file = tmp.resolve("sluice.properties");
        Files.writeString(file, "mail=/x\ncheck.maxPart=3\n");

        assertThatThrownBy(() -> Settings.load(file, Map.of()))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("check.maxPart");
        assertThatThrownBy(
                        () ->
                                Settings.load(
                                        null, Map.of("mail", "/x", "decision.weight.NO/SUCH", "1")))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("NO/SUCH");
    }

    @Test
    void aDryRunNeedsNoMailDirectoriesAndAGivenMailboxStillWins() throws Exception {
        final Path dir = tmp.resolve("messages");

        assertThat(Settings.forDirectory(null, Map.of(), dir).config().incoming())
                .isEqualTo(dir.toAbsolutePath().resolve("incoming"));
        assertThat(
                        Settings.forDirectory(null, Map.of("mail", "/srv/mail"), dir)
                                .config()
                                .incoming())
                .isEqualTo(Path.of("/srv/mail/incoming"));
        assertThatThrownBy(() -> Settings.forDirectory(null, Map.of(), null))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("no 'mail' directory");
    }

    @Test
    void laterSourcesWinAndTheMailRootSuppliesTheDirectories() throws Exception {
        final Path file = tmp.resolve("sluice.properties");
        Files.writeString(file, "mail=/srv/mail\ncheck.maxParts=10\nblocking=true\n");

        final Settings settings =
                Settings.load(file, Map.of("check.maxParts", "30", "rejected", "/elsewhere"));

        assertThat(settings.config().check().maxParts()).isEqualTo(30);
        assertThat(settings.config().blocking()).isTrue();
        assertThat(settings.config().incoming()).isEqualTo(Path.of("/srv/mail/incoming"));
        assertThat(settings.config().accepted()).isEqualTo(Path.of("/srv/mail/filter/accepted"));
        assertThat(settings.config().rejected()).isEqualTo(Path.of("/elsewhere"));
        assertThat(settings.describe())
                .anySatisfy(l -> assertThat(l).startsWith("check.maxParts=30"));
    }

    @Test
    void thePollingFactorScalesBothIntervalsAsConfigured() throws Exception {
        final Path file = tmp.resolve("sluice.properties");
        Files.writeString(file, "mail=/m\nlimits=polling=2.5,retries=4\n");

        final FilterConfig config =
                Settings.load(file, Map.of("watchIntervalMillis", "1000")).config();

        assertThat(config.stabilityDelay()).isEqualTo(Duration.ofMillis(500));
        assertThat(config.watchInterval()).isEqualTo(Duration.ofMillis(2500));
        assertThat(Settings.load(null, Map.of("mail", "/m")).config().watchInterval())
                .as("no limits line: the configured value")
                .isEqualTo(Duration.ofMillis(2000));
    }

    @Test
    void aBadLimitsLineInTheFileAbortsTheStartNamingTheKey() throws Exception {
        final Path file = tmp.resolve("sluice.properties");
        Files.writeString(file, "mail=/m\nlimits=polling=0\n");

        assertThatThrownBy(() -> Settings.load(file, Map.of()))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("'limits'")
                .hasMessageContaining("polling");
    }

    @Test
    void anEmptyLimitsLineGivenIsRefusedWhileNoneGivenIsTheDefaults() throws Exception {
        final Path file = tmp.resolve("sluice.properties");
        Files.writeString(file, "mail=/m\nlimits=\n");

        assertThatThrownBy(() -> Settings.load(file, Map.of()))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("an empty line names no factor");
        assertThat(Settings.load(null, Map.of("mail", "/m")).config().stabilityDelay())
                .isEqualTo(Duration.ofMillis(200));
    }

    @Test
    void theDefaultsWorkAndReportRatherThanBlock() throws Exception {
        final Settings settings = Settings.load(null, Map.of("mail", "/m"));
        assertThat(settings.config().blocking()).isFalse();
        assertThat(settings.detectors())
                .as("the detectors the defaults build, the length rule first")
                .hasSize(7)
                .first()
                .isInstanceOf(LongTokenDetector.class);
    }

    @Test
    void aProseDetectorsSwitchTurnsItsCodeTwinOffToo() throws Exception {
        final Settings settings =
                Settings.load(
                        null,
                        Map.of(
                                "mail",
                                "/m",
                                "detector.signature.enabled",
                                "false",
                                "detector.entropy.enabled",
                                "false"));

        assertThat(settings.codeDetectors())
                .as("code detectors with the signature and entropy checks switched off")
                .extracting(d -> d.getClass().getSimpleName())
                .containsExactly("LongTokenDetector", "CredentialDetector", "PersonalDataDetector");
    }

    @Test
    void aCodeThresholdIsValidatedLikeItsProseSiblingAndACodeSwitchIsUnknown() {
        for (final Map.Entry<String, String> bad :
                Map.of(
                                "detector.longToken.code.maxTokenLength", "0",
                                "detector.signature.code.minLength", "8",
                                "detector.entropy.code.windowSize", "8",
                                "detector.entropy.code.threshold", "-1",
                                "detector.longToken.code.enabled", "false")
                        .entrySet()) {
            assertThatThrownBy(
                            () ->
                                    Settings.load(
                                            null,
                                            Map.of("mail", "/m", bad.getKey(), bad.getValue())))
                    .as("%s=%s", bad.getKey(), bad.getValue())
                    .isInstanceOf(ConfigException.class);
        }
    }

    @Test
    void theEnvelopeCannotBeDisabledOrRegraded() {
        assertThatThrownBy(
                        () ->
                                Settings.load(
                                        null,
                                        Map.of(
                                                "mail",
                                                "/m",
                                                "decision.disabledRules",
                                                "ENVELOPE/RAW_PART_NOT_ALLOWED")))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("always apply");
        assertThatThrownBy(
                        () ->
                                Settings.load(
                                        null,
                                        Map.of("mail", "/m", "decision.severity.ENVELOPE", "INFO")))
                .isInstanceOf(ConfigException.class);
    }

    @Test
    void aWeightIsRefusedWhereItWouldHaveNoEffect() throws Exception {
        assertThatThrownBy(
                        () ->
                                Settings.load(
                                        null,
                                        Map.of(
                                                "mail",
                                                "/m",
                                                "decision.weight.ENCODING/LONG_TOKEN",
                                                "2")))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("decision.weight.ENCODING/LONG_TOKEN")
                .hasMessageContaining("SCORE");

        final Settings score =
                Settings.load(
                        null,
                        Map.of(
                                "mail",
                                "/m",
                                "decision.mode",
                                "SCORE",
                                "decision.weight.ENCODING/LONG_TOKEN",
                                "2"));
        assertThat(score.config().decision().weights()).containsEntry("ENCODING/LONG_TOKEN", 2.0);
    }

    @Test
    void aScoreThresholdIsRefusedWhereItWouldHaveNoEffect() throws Exception {
        assertThatThrownBy(
                        () ->
                                Settings.load(
                                        null, Map.of("mail", "/m", "decision.scoreThreshold", "7")))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("decision.scoreThreshold")
                .hasMessageContaining("SCORE");

        final Settings score =
                Settings.load(
                        null,
                        Map.of(
                                "mail",
                                "/m",
                                "decision.mode",
                                "SCORE",
                                "decision.scoreThreshold",
                                "7"));
        assertThat(score.config().decision().scoreThreshold()).isEqualTo(7.0);
    }

    @Test
    void withoutDirectoriesThereIsNoStart() {
        assertThatThrownBy(() -> Settings.load(null, Map.of()))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("incoming");
    }
}
