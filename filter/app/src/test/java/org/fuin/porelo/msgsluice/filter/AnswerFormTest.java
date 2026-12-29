package org.fuin.porelo.msgsluice.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.messaging.filter.Refusal;
import org.fuin.porelo.msgsluice.filter.a2a.MessageFacts;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.fuin.porelo.msgsluice.filter.decision.Severity;
import org.fuin.porelo.msgsluice.filter.decision.Stage;
import org.fuin.porelo.msgsluice.filter.decision.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The data of every answer the fixtures produce is what the contract Filter names: read into its
 * record and written again, it is the same document. A member the contract lacks is lost on the
 * way, although the record's reader ignores it.
 */
class AnswerFormTest {

    static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir Path tmp;

    @Test
    void everyAnswersDataIsWhatTheContractNames() throws Exception {
        final List<JsonNode> all = answers();

        assertThat(all).as("the answers of both fixture folders").hasSizeGreaterThan(100);
        assertThat(all)
                .as("both documents of the contract are among them")
                .anyMatch(AnswerFormTest::unprocessable)
                .anyMatch(each -> each.path("findings").size() > 0);
        for (final JsonNode data : all) {
            assertThat(throughTheContract(data)).isEqualTo(data);
        }
    }

    @Test
    void aMemberTheContractLacksIsSeen() throws Exception {
        for (final JsonNode data : answers()) {
            final ObjectNode planted = data.deepCopy();
            planted.put("planted", "x");
            assertThat(throughTheContract(planted)).isNotEqualTo(planted);
        }
    }

    /** Each value stands under its own name; the fixtures' round trip cannot see two swapped. */
    @Test
    void aRefusedMessagesDataHoldsEachValueUnderItsName() throws Exception {
        final Finding first =
                new Finding(
                        "ENCODING/BASE64",
                        Stage.TEXT,
                        Severity.BLOCKING,
                        "ENCODED_DATA",
                        "parts[0].text",
                        0,
                        11,
                        91,
                        "QUJD****",
                        "Encoded data.",
                        List.of("msg-1", "msg-2"),
                        "base64");
        final Finding second =
                Finding.envelope(
                        "ENVELOPE/RAW_PART_NOT_ALLOWED", Severity.SUSPICIOUS, null, -1, "A part.");

        assertThat(data(new Verdict(false, true, "ENCODING/BASE64", List.of(first, second)), true))
                .isEqualTo(
                        MAPPER.readTree(
                                """
                                {"decision":"rejected","mode":"blocking","wouldReject":true,
                                 "decidingRule":"ENCODING/BASE64","rejectedMessageId":"msg-9",
                                 "checkedAt":"2026-09-18T06:00:00Z",
                                 "tool":{"name":"porelo-message-sluice-filter","version":"1.2.3"},
                                 "detectors":["base64","entropy"],
                                 "findings":[
                                  {"ruleId":"ENCODING/BASE64","stage":"TEXT","severity":"BLOCKING",
                                   "category":"ENCODED_DATA","location":"parts[0].text","partIndex":0,
                                   "start":11,"end":91,"redactedExcerpt":"QUJD****",
                                   "summary":"It looks like encoded data, which could hide a secret.",
                                   "reason":"Encoded data.","detector":"base64",
                                   "relatedMessageIds":["msg-1","msg-2"]},
                                  {"ruleId":"ENVELOPE/RAW_PART_NOT_ALLOWED","stage":"ENVELOPE",
                                   "severity":"SUSPICIOUS","category":"ENVELOPE","partIndex":-1,
                                   "start":-1,"end":-1,
                                   "summary":"It carries something other than plain text, such as a file.",
                                   "reason":"A part.","detector":"envelope"}]}
                                """));
    }

    @Test
    void anAcceptedMessagesDataNamesItAndLeavesOutWhatIsAbsent() throws Exception {
        assertThat(data(new Verdict(true, false, null, List.of()), false))
                .isEqualTo(
                        MAPPER.readTree(
                                """
                                {"decision":"approved","mode":"reporting","wouldReject":false,
                                 "messageId":"msg-9","checkedAt":"2026-09-18T06:00:00Z",
                                 "tool":{"name":"porelo-message-sluice-filter","version":"1.2.3"},
                                 "detectors":["base64","entropy"],"findings":[]}
                                """));
    }

    private static JsonNode data(final Verdict verdict, final boolean blocking) throws Exception {
        final Answers.Answer answer =
                new Answers(MAPPER, "1.2.3", List.of("base64", "entropy"))
                        .verdict(
                                new MessageFacts("msg-9", null, null),
                                verdict,
                                blocking,
                                Mailbox.clock().instant());
        return MAPPER.readTree(answer.message().toString()).path("parts").path(1).path("data");
    }

    private static boolean unprocessable(final JsonNode data) {
        return data.has("rejectionKind");
    }

    private static JsonNode throughTheContract(final JsonNode data) throws Exception {
        final Object document = Json.parse(MAPPER.writeValueAsString(data));
        final WireRecord record =
                unprocessable(data)
                        ? Refusal.read(document).orThrow()
                        : org.fuin.porelo.contracts.messaging.filter.Verdict.read(document)
                                .orThrow();
        return MAPPER.readTree(record.toJson());
    }

    /** The data of each answer to each fixture, reporting and blocking, both directions. */
    private List<JsonNode> answers() throws Exception {
        final List<JsonNode> all = new ArrayList<>();
        for (final boolean blocking : new boolean[] {false, true}) {
            for (final boolean inbound : new boolean[] {false, true}) {
                final Mailbox mail =
                        new Mailbox(Files.createTempDirectory(tmp, "mail" + blocking + inbound));
                deliverMessages(mail);
                deliverReviews(mail);
                mail.sluice(
                                "blocking",
                                String.valueOf(blocking),
                                Settings.INBOUND,
                                String.valueOf(inbound))
                        .runOnce();
                for (final Path answer : mail.files(mail.feedback())) {
                    all.add(MAPPER.readTree(answer.toFile()).path("parts").path(1).path("data"));
                }
            }
        }
        return all;
    }

    private static void deliverMessages(final Mailbox mail) throws Exception {
        try (Stream<Path> files = Files.list(FixturesTest.FIXTURES)) {
            for (final Path each : files.filter(p -> p.toString().endsWith(".json")).toList()) {
                Files.copy(each, mail.incoming().resolve(each.getFileName()));
            }
        }
    }

    private static void deliverReviews(final Mailbox mail) throws Exception {
        try (Stream<Path> files = Files.walk(ReviewFixturesTest.REVIEW)) {
            for (final Path each :
                    files.filter(p -> p.toString().endsWith(".sarif.json")).toList()) {
                final String name = each.getFileName().toString().replace(".sarif.json", "");
                mail.deliver(
                        "review-" + name + ".json",
                        ReviewFixturesTest.comment(name, Files.readString(each)));
            }
        }
    }
}
