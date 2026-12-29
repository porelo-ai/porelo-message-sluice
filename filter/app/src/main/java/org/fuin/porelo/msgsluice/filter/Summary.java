package org.fuin.porelo.msgsluice.filter;

import java.util.Map;
import java.util.Set;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.fuin.porelo.msgsluice.filter.decision.Severity;
import org.fuin.porelo.msgsluice.filter.decision.Verdict;
import org.fuin.porelo.msgsluice.filter.detect.CredentialDetector;
import org.jspecify.annotations.Nullable;

/**
 * What a finding means, in one short sentence for a person. It is one of the fixed ones below,
 * chosen by the finding's category and rule, so nothing of a message can be in it.
 */
final class Summary {

    private static final String PASSWORD =
            "It looks like a password, which could give others access.";

    private static final String ACCESS_TOKEN =
            "It looks like an access token, which could give others access.";

    private static final String ACCESS_KEY_ID =
            "It looks like an access key ID, which tells which account is used.";

    /** The sentence of each category. */
    private static final Map<String, String> CATEGORIES =
            Map.ofEntries(
                    Map.entry(
                            "ENCODED_DATA",
                            "It looks like encoded data, which could hide a secret."),
                    Map.entry(
                            "CLOUD_KEY",
                            "It looks like the secret key of a cloud account, which could give others access."),
                    Map.entry(
                            "PRIVATE_KEY",
                            "It looks like a private key, which could give others access."),
                    Map.entry("PASSWORD", PASSWORD),
                    Map.entry("CONNECTION_STRING", PASSWORD),
                    Map.entry("SSH_AUTH", PASSWORD),
                    Map.entry("VCS_TOKEN", ACCESS_TOKEN),
                    Map.entry("JWT", ACCESS_TOKEN),
                    Map.entry(
                            "API_KEY_GENERIC",
                            "It looks like an API key, which could give others access."),
                    Map.entry(
                            "HASH",
                            "It looks like the hash of a password, which could help others guess the password."),
                    Map.entry(
                            "CERTIFICATE",
                            "It looks like a certificate, which could tell others about the system it belongs to."),
                    Map.entry(
                            "IP_ADDRESS",
                            "It looks like the public network address of a computer, which could tell others about that computer."),
                    Map.entry(
                            "CREDIT_CARD",
                            "It looks like a payment card number, which is personal data."),
                    Map.entry(
                            "IBAN", "It looks like a bank account number, which is personal data."),
                    Map.entry(
                            "NATIONAL_ID",
                            "It looks like a social security number, which is personal data."),
                    Map.entry(
                            "DATE_OF_BIRTH",
                            "It looks like a date of birth, which is personal data."),
                    Map.entry("EMAIL", "It looks like an email address, which is personal data."),
                    Map.entry("PHONE", "It looks like a phone number, which is personal data."),
                    Map.entry(
                            "POSTAL_ADDRESS",
                            "It looks like a postal address, which is personal data."),
                    Map.entry(
                            "OBFUSCATION",
                            "It contains hidden or look-alike characters, which could hide what it really says."),
                    Map.entry("FRAME", "The filter could not finish checking it."),
                    Map.entry("ENVELOPE", "It is not built the way a message must be."));

    private static final String NOT_TEXT =
            "It carries something other than plain text, such as a file.";

    private static final String MARKED_AS_FILE =
            "It is marked as something other than plain text, such as a file.";

    private static final String TOO_LARGE = "It is larger than a message may be.";

    /** The envelope rules a person can be told more about than {@link #CATEGORIES} says. */
    private static final Map<String, String> ENVELOPE_RULES =
            Map.ofEntries(
                    Map.entry("ENVELOPE/RAW_PART_NOT_ALLOWED", NOT_TEXT),
                    Map.entry("ENVELOPE/URL_PART_NOT_ALLOWED", NOT_TEXT),
                    Map.entry("ENVELOPE/DATA_PART_NOT_ALLOWED", NOT_TEXT),
                    Map.entry("ENVELOPE/FILENAME_ON_TEXT_PART", MARKED_AS_FILE),
                    Map.entry("ENVELOPE/UNEXPECTED_MEDIA_TYPE", MARKED_AS_FILE),
                    Map.entry("ENVELOPE/TEXT_TOO_LONG", TOO_LARGE),
                    Map.entry("ENVELOPE/TOO_MANY_PARTS", TOO_LARGE),
                    Map.entry("ENVELOPE/TOO_MANY_REFERENCES", TOO_LARGE),
                    Map.entry("ENVELOPE/METADATA_TOO_DEEP", TOO_LARGE),
                    Map.entry("ENVELOPE/METADATA_TOO_LARGE", TOO_LARGE),
                    Map.entry(
                            "ENVELOPE/DUPLICATE_MESSAGE_ID",
                            "It has the same ID as an earlier message."),
                    Map.entry(
                            "ENVELOPE/COMMENT_NOT_TO_REVIEW",
                            "It is a review comment, but it is not addressed to the review."));

    private static final String REVIEW_FORM =
            "The review in it does not have the form it must have.";

    /** What each finding says where only the sum of small ones refused. */
    private static final String SMALL_SIGNS = "Several small signs together speak against it.";

    private Summary() {}

    /**
     * The sentence of one finding of a message that was or would have been refused; {@code null}
     * for a message that passes, and for a finding that stopped nothing.
     */
    static @Nullable String of(final Finding finding, final Verdict verdict) {
        if (verdict.accepted() && !verdict.wouldReject()) {
            return null;
        }
        if (finding.severity() != Severity.INFO) {
            return sentence(finding);
        }
        // Alone they refused by their sum, and none of them is the fault by itself.
        return verdict.findings().stream().allMatch(f -> f.severity() == Severity.INFO)
                ? SMALL_SIGNS
                : null;
    }

    /** Every category that has a sentence of its own. */
    static Set<String> categories() {
        return CATEGORIES.keySet();
    }

    /** Every envelope rule that has a sentence of its own. */
    static Set<String> envelopeRules() {
        return ENVELOPE_RULES.keySet();
    }

    private static @Nullable String sentence(final Finding finding) {
        // One category for an ID, which opens nothing, and for the secret keys, which do. A known
        // test value's reason has words before it.
        if (finding.category().equals("CLOUD_KEY")
                && finding.reason().endsWith(CredentialDetector.ACCESS_KEY_ID)) {
            return ACCESS_KEY_ID;
        }
        if (finding.ruleId().startsWith("PROFILE/")) {
            return REVIEW_FORM;
        }
        final String envelope = ENVELOPE_RULES.get(finding.ruleId());
        return envelope != null ? envelope : CATEGORIES.get(finding.category());
    }
}
