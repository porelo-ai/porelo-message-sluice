package org.fuin.porelo.msgsluice.filter.a2a;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.fuin.porelo.msgsluice.filter.detect.TextUnderCheck;
import org.jspecify.annotations.Nullable;

/**
 * A comment's data part: one review profile 2 document, walked as a closed tree to Porelo's written
 * profile and its schema. No data binding and no SARIF library: a field the profile does not list
 * is refused, never ignored, and nothing is reached by reflection. Every rule is {@code BLOCKING}
 * and an envelope rule, so it refuses also when the host runs the check reporting only.
 *
 * <p>The direction the host names decides the document's kind: what a task sends must be a
 * submission, which names no producer; what the host names inbound must be a page, whose every
 * result names its producer as the profile requires.
 */
public final class ReviewProfileCheck {

    /** A document of the wrong kind for the direction the host named. */
    static final String DIRECTION = ReviewProfileLimits.DIRECTION;

    /** Every rule this check reports. */
    public static final Set<String> RULE_IDS =
            Set.of(
                    ReviewProfileLimits.BUDGET,
                    ReviewProfileLimits.UNKNOWN_FIELD,
                    ReviewProfileLimits.MISSING_FIELD,
                    ReviewProfileLimits.MALFORMED,
                    ReviewProfileLimits.CHARACTER,
                    ReviewProfileLimits.DIRECTION,
                    ReviewProfileLimits.PRODUCER,
                    ReviewProfileLimits.REGION,
                    ReviewProfileLimits.REPLACEMENT,
                    ReviewProfileLimits.TEXT);

    private final boolean inbound;

    /**
     * @param inbound whether the host named the message inbound, from a peer it does not vouch for
     */
    public ReviewProfileCheck(final boolean inbound) {
        this.inbound = inbound;
    }

    /**
     * What the check found, and the texts the detectors judge: the prose as prose; a suggested
     * replacement, a path, a URL and a free name as code. A value its grammar fixes is not among
     * them.
     *
     * @param findings every rule that fired, each {@code BLOCKING}
     * @param texts the texts for the detectors
     */
    public record Result(List<Finding> findings, List<TextUnderCheck> texts) {

        public Result {
            findings = List.copyOf(findings);
            texts = List.copyOf(texts);
        }
    }

    /**
     * @param document the data part's value
     * @param path where it sits in the message
     * @param partIndex its part's index
     */
    public Result check(final JsonNode document, final String path, final int partIndex) {
        final WalkContext walk = new WalkContext(inbound, partIndex);
        final @Nullable String over = WalkContext.Budget.over(document);
        if (over != null) {
            walk.refuse(
                    ReviewProfileLimits.BUDGET,
                    path,
                    "The review document exceeds a bound: " + over + ".");
            return new Result(walk.findings(), walk.texts);
        }
        walk.characters(document, path);
        new RunRules(walk).root(document, path);
        return new Result(walk.findings(), walk.texts);
    }

    /**
     * Whether the text is the profile's instant: whole seconds, UTC, a real calendar date, no hour
     * 24 and no second 60.
     */
    static boolean instant(final String text) {
        return ReviewProfileText.instant(text);
    }

    /** Whether a message's text is written as SARIF reads it. */
    static boolean escaped(final String written) {
        return ReviewProfileText.escaped(written);
    }
}
