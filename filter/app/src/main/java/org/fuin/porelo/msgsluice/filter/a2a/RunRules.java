package org.fuin.porelo.msgsluice.filter.a2a;

import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.COMMIT;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.DIRECTION;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.JUDGMENT;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MALFORMED;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_PUSH_NAME;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_RESOLVES;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MISSING_FIELD;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.PAGE;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.PULL_REQUEST;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.PUSH_NAMES;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.RESOLVE;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.SUBMISSION;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.THREAD;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import org.fuin.porelo.msgsluice.filter.a2a.WalkContext.Fields;
import org.jspecify.annotations.Nullable;

/** Checks the review document root and its run subtree. */
final class RunRules {

    private final WalkContext context;

    private final ProvenanceRules provenanceRules;

    private final ResultRules resultRules;

    RunRules(final WalkContext context) {
        this.context = context;
        this.provenanceRules = new ProvenanceRules(context);
        this.resultRules = new ResultRules(context);
    }

    // The tree, as the profile's schema closes it.

    void root(final JsonNode doc, final String at) {
        final @Nullable Fields f =
                context.object(
                        doc, at, Set.of("version", "$schema", "properties", "runs"), Set.of());
        if (f == null) {
            return;
        }
        context.constant(f, "version", "2.1.0", at);
        context.constant(f, "$schema", "https://json.schemastore.org/sarif-2.1.0.json", at);
        final String pat = at + ".properties";
        final @Nullable Fields props =
                context.object(
                        f.get("properties"),
                        pat,
                        Set.of("porelo/profileVersion", "porelo/documentKind"),
                        Set.of());
        if (props == null) {
            return;
        }
        context.constant(props, "porelo/profileVersion", "2", pat);
        context.oneOf(props, "porelo/documentKind", Set.of(PAGE, SUBMISSION), pat);
        final String kind = props.get("porelo/documentKind").asText("");
        final boolean submission = SUBMISSION.equals(kind);
        if (!PAGE.equals(kind) && !submission) {
            return;
        }
        if (submission == context.inbound) {
            context.refuse(
                    DIRECTION,
                    pat + ".porelo/documentKind",
                    context.inbound
                            ? "A message the host names inbound carries a page, never a submission."
                            : "A task sends a submission; a page passes only when the host names"
                                    + " the message inbound.");
            return;
        }
        final JsonNode runs = f.get("runs");
        if (!runs.isArray() || runs.size() != 1) {
            context.refuse(MALFORMED, at + ".runs", "A review document holds exactly one run.");
            return;
        }
        run(runs.get(0), at + ".runs[0]", submission);
    }

    void run(final JsonNode run, final String at, final boolean submission) {
        final @Nullable Fields f =
                context.object(
                        run,
                        at,
                        Set.of(
                                "tool",
                                "versionControlProvenance",
                                "columnKind",
                                "results",
                                "properties"),
                        Set.of());
        if (f == null) {
            return;
        }
        final @Nullable Fields tool =
                context.object(f.get("tool"), at + ".tool", Set.of("driver"), Set.of());
        if (tool != null) {
            final @Nullable Fields driver =
                    context.object(
                            tool.get("driver"), at + ".tool.driver", Set.of("name"), Set.of());
            if (driver != null) {
                context.constant(driver, "name", "Porelo", at + ".tool.driver");
            }
        }
        context.constant(f, "columnKind", "unicodeCodePoints", at);
        final String pat = at + ".properties";
        // A page is a pull request's: a forge has no push of Porelo's. A submission is a pull
        // request's or, from a task reading another task's waiting push, that push's. As the
        // schema reads it, a run naming its pull request is a pull request run; one naming
        // none but any of a push's names is a push run.
        final JsonNode named = f.get("properties");
        final boolean push =
                submission
                        && !named.has("porelo/pullRequest")
                        && PUSH_NAMES.stream().anyMatch(named::has);
        final String vat = at + ".versionControlProvenance";
        final @Nullable String repository;
        if (push) {
            provenanceRules.poreloProvenance(f.get("versionControlProvenance"), vat);
            repository = null;
        } else {
            repository = provenanceRules.provenance(f.get("versionControlProvenance"), vat);
        }
        final @Nullable Fields props =
                context.object(
                        named,
                        pat,
                        push ? Set.copyOf(PUSH_NAMES) : Set.of("porelo/pullRequest"),
                        Set.of("porelo/baseRevisionId", "porelo/completeness", RESOLVE));
        if (props != null) {
            if (push) {
                for (final String name : PUSH_NAMES) {
                    context.name(props, name, MAX_PUSH_NAME, pat);
                }
            } else {
                pullRequest(
                        props.get("porelo/pullRequest"), pat + ".porelo/pullRequest", repository);
            }
            resolveThreads(props, pat, submission);
            context.grammar(props, "porelo/baseRevisionId", COMMIT, pat, "a full commit id");
            if (submission && props.containsKey("porelo/completeness")) {
                context.refuse(
                        MALFORMED,
                        pat + ".porelo/completeness",
                        "A submission is no page and carries no completeness.");
            } else if (!submission && !props.containsKey("porelo/completeness")) {
                context.refuse(
                        MISSING_FIELD,
                        pat + ".porelo/completeness",
                        "A page says whether it is complete.");
            }
            context.oneOf(
                    props,
                    "porelo/completeness",
                    Set.of("complete", "partial", "failed", "unknown"),
                    pat);
        }
        final JsonNode results = f.get("results");
        if (!results.isArray()) {
            context.refuse(MALFORMED, at + ".results", "The results are a list.");
            return;
        }
        if (submission && results.isEmpty() && (props == null || !props.containsKey(RESOLVE))) {
            context.refuse(
                    MISSING_FIELD,
                    at + ".results",
                    "A submission holds at least one result or names a thread to resolve.");
        }
        int rejects = 0;
        for (int i = 0; i < results.size(); i++) {
            final String rat = at + ".results[" + i + "]";
            if (submission && results.get(i).path("properties").has(JUDGMENT)) {
                if (!push) {
                    context.refuse(
                            MALFORMED,
                            rat + ".properties." + JUDGMENT,
                            "Only a task's submission at a push carries a reject.");
                } else if (++rejects > 1) {
                    context.refuse(MALFORMED, rat, "A submission carries at most one reject.");
                }
            }
            resultRules.result(results.get(i), rat, submission);
        }
    }

    /**
     * The threads a submission marks resolved: 1 to 100 distinct ids of a thread's alphabet, each
     * judged as code, since its writer chose it. A page never names one.
     */
    void resolveThreads(final Fields props, final String pat, final boolean submission) {
        if (!props.containsKey(RESOLVE)) {
            return;
        }
        final String at = pat + "." + RESOLVE;
        if (!submission) {
            context.refuse(MALFORMED, at, "A page resolves no thread; only a submission does.");
            return;
        }
        final JsonNode ids = props.get(RESOLVE);
        if (!ids.isArray() || ids.isEmpty() || ids.size() > MAX_RESOLVES) {
            context.refuse(
                    MALFORMED,
                    at,
                    "The threads to resolve are a list of 1 to " + MAX_RESOLVES + " ids.");
            return;
        }
        final Set<String> seen = new HashSet<>();
        for (int i = 0; i < ids.size(); i++) {
            final JsonNode id = ids.get(i);
            final String iat = at + "[" + i + "]";
            if (!id.isTextual() || !THREAD.matcher(id.asText()).matches()) {
                context.refuse(
                        MALFORMED,
                        iat,
                        "A thread to resolve is 1 to 64 ASCII letters, digits or '-'.");
            } else if (!seen.add(id.asText())) {
                context.refuse(MALFORMED, iat, "A thread is named once.");
            } else {
                context.code(id.asText(), iat);
            }
        }
    }

    /**
     * The pull request: its repository's URL exactly, then 1 to 3 segments ending in its number.
     */
    void pullRequest(final JsonNode node, final String at, final @Nullable String repository) {
        if (repository == null) {
            // Its repository was refused already, so there is nothing to hold it under.
            return;
        }
        final String url = node.asText("");
        final String tail = url.startsWith(repository) ? url.substring(repository.length()) : "";
        final Matcher m = PULL_REQUEST.matcher(tail);
        if (!node.isTextual()
                || !m.matches()
                || !context.segments(Objects.requireNonNullElse(m.group(1), ""), at)) {
            context.refuse(
                    MALFORMED,
                    at,
                    "A pull request is its repository's URL, then 1 to 3 path segments, the"
                            + " last its number, none '.' or '..'.");
            return;
        }
        context.code(tail, at + "(path)");
    }
}
