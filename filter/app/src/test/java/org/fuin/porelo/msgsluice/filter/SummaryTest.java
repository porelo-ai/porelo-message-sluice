package org.fuin.porelo.msgsluice.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.fuin.porelo.msgsluice.filter.a2a.EnvelopeCheck;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.fuin.porelo.msgsluice.filter.decision.Severity;
import org.fuin.porelo.msgsluice.filter.decision.Stage;
import org.fuin.porelo.msgsluice.filter.decision.Verdict;
import org.fuin.porelo.msgsluice.filter.detect.ContentDetector;
import org.fuin.porelo.msgsluice.filter.detect.Normalizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The sentences a person decides by. Harm: a secret key called a mere ID, a kind of finding nobody
 * is told about, or a part of the message in a line that lists and logs show.
 */
class SummaryTest {

    @TempDir Path tmp;

    @Test
    void everyKindOfFindingHasItsWords() throws Exception {
        final Set<String> kinds = new TreeSet<>(Set.of(Normalizer.CATEGORY));
        final Settings settings = new Mailbox(tmp).settings();
        Stream.concat(settings.detectors().stream(), settings.codeDetectors().stream())
                .map(ContentDetector::categories)
                .forEach(kinds::addAll);
        assertThat(kinds).as("the kinds the detectors report").contains("JWT", "IBAN");
        kinds.add(Finding.envelope("ENVELOPE/X", Severity.BLOCKING, null, -1, "r").category());
        kinds.add(Finding.frame("FRAME/X", null, -1, "r", "d").category());

        assertThat(new TreeSet<>(Summary.categories()))
                .as("the kinds with words are exactly the kinds there are")
                .isEqualTo(kinds);
    }

    /** A misspelled rule would silently get the general sentence. */
    @Test
    void everyEnvelopeRuleWithWordsIsOneTheEnvelopeReports() {
        assertThat(EnvelopeCheck.RULE_IDS).containsAll(Summary.envelopeRules());
    }

    @Test
    void anAccessKeyIdIsNoSecretAndTheOtherCloudKeysAre() throws Exception {
        assertThat(summary("a", "Use " + "AKIA" + "Q7RZ2MWX5TBN8KLD" + " for it."))
                .as("an AWS key ID")
                .contains("an access key ID")
                .doesNotContain("secret key");
        assertThat(summary("t", "Use " + "AKIA" + "IOSFODNN7EXAMPLE" + " for it."))
                .as("a known test value of one, graded higher")
                .contains("an access key ID")
                .doesNotContain("secret key");
        assertThat(summary("b", "AccountKey=" + "q8Zr3Lw9".repeat(5) + "=="))
                .as("the key of an Azure account")
                .contains("the secret key of a cloud account")
                .doesNotContain("access key ID");
    }

    @Test
    void eachFindingOfARefusedMessageSaysWhatItMeans() {
        assertThat(
                        refused(
                                of("PASSWORD"),
                                of("SSH_AUTH"),
                                Finding.frame("FRAME/X", null, -1, "r", "d")))
                .containsExactly(
                        "It looks like a password, which could give others access.",
                        "It looks like a password, which could give others access.",
                        "The filter could not finish checking it.");
    }

    @Test
    void whatStopsNothingSaysNothing() {
        final Finding test = of("IBAN").withSeverity(Severity.INFO);

        assertThat(refused(test, of("PASSWORD")))
                .as("a known test value beside a password")
                .containsExactly("", "It looks like a password, which could give others access.");
        assertThat(refused(test))
                .as("a sign too small by itself is not named as the fault")
                .containsExactly("Several small signs together speak against it.");
        assertThat(sentences(new Verdict(true, false, null, List.of(of("EMAIL")))))
                .as("a message let through without a warning")
                .containsExactly("");
        assertThat(sentences(new Verdict(true, true, "R/R", List.of(of("EMAIL")))))
                .as("a message only reported")
                .containsExactly("It looks like an email address, which is personal data.");
    }

    /** Every refused fixture has its sentences, none with a masked part of it. */
    @Test
    void theFixturesLinesHoldNothingOfTheirMessages() throws Exception {
        final Mailbox mail = new Mailbox(tmp);
        try (Stream<Path> files = Files.list(FixturesTest.FIXTURES)) {
            for (final Path each : files.filter(p -> p.toString().endsWith(".json")).toList()) {
                Files.copy(each, mail.incoming().resolve(each.getFileName()));
            }
        }
        mail.sluice("blocking", "true").runOnce();
        int sentences = 0;
        for (final Path answer : mail.files(mail.feedback())) {
            final JsonNode data = data(answer);
            for (final JsonNode f : data.path("findings")) {
                final boolean meant =
                        data.path("wouldReject").asBoolean()
                                && !f.path("severity").asText().equals("INFO");
                assertThat(f.has("summary")).as("a sentence for %s", f).isEqualTo(meant);
                if (meant) {
                    sentences++;
                    final String sentence = f.path("summary").asText();
                    assertThat(sentence).as("one line of plain English").matches("[A-Za-z ,-]+\\.");
                    if (f.has("redactedExcerpt")) {
                        assertThat(sentence)
                                .as("not even a masked part")
                                .doesNotContain(f.path("redactedExcerpt").asText());
                    }
                }
            }
        }
        assertThat(sentences).as("the sentences of the refused fixtures").isGreaterThan(20);
    }

    private String summary(final String id, final String text) throws Exception {
        final Mailbox mail = new Mailbox(tmp.resolve(id));
        mail.deliver("m.json", Mailbox.message(text));
        mail.sluice("blocking", "true", "decision.severity.CLOUD_KEY", "BLOCKING").runOnce();
        return data(mail.files(mail.feedback()).get(0)).path("findings").toString();
    }

    private static JsonNode data(final Path answer) throws Exception {
        return new ObjectMapper().readTree(answer.toFile()).path("parts").path(1).path("data");
    }

    private static List<String> refused(final Finding... findings) {
        return sentences(new Verdict(false, true, "R/R", List.of(findings)));
    }

    /** Each finding's sentence, empty for none. */
    private static List<String> sentences(final Verdict verdict) {
        return verdict.findings().stream()
                .map(f -> Objects.requireNonNullElse(Summary.of(f, verdict), ""))
                .toList();
    }

    private static Finding of(final String category) {
        return new Finding(
                "R/" + category,
                Stage.TEXT,
                Severity.BLOCKING,
                category,
                null,
                0,
                0,
                4,
                "****",
                "r",
                List.of(),
                "test");
    }
}
