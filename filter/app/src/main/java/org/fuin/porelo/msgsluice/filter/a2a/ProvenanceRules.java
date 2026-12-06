package org.fuin.porelo.msgsluice.filter.a2a;

import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.COMMIT;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MALFORMED;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_HOST;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_PORT;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.PORELO_REPOSITORY;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.REPOSITORY;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import org.fuin.porelo.msgsluice.filter.a2a.WalkContext.Fields;
import org.jspecify.annotations.Nullable;

/** Checks repository provenance subtrees for pull request and push runs. */
final class ProvenanceRules {

    private final WalkContext context;

    ProvenanceRules(final WalkContext context) {
        this.context = context;
    }

    /** A push run's repository: Porelo's, by its project and name, each judged as code. */
    void poreloProvenance(final JsonNode vcp, final String at) {
        final @Nullable Fields v = provenanceEntry(vcp, at);
        if (v == null) {
            return;
        }
        final JsonNode uri = v.get("repositoryUri");
        final String uat = at + "[0].repositoryUri";
        final Matcher m = PORELO_REPOSITORY.matcher(uri.asText(""));
        if (!uri.isTextual() || !m.matches()) {
            context.refuse(
                    MALFORMED,
                    uat,
                    "A push run's repository is urn:porelo:repository:<project>:<repository>,"
                            + " each of letters, digits, '.', '_', '~', '%' or '-'.");
            return;
        }
        context.code(Objects.requireNonNullElse(m.group(1), ""), uat + "(project)");
        context.code(Objects.requireNonNullElse(m.group(2), ""), uat + "(repository)");
    }

    /** The repository's URL, when it has the profile's shape. */
    @Nullable String provenance(final JsonNode vcp, final String at) {
        final @Nullable Fields v = provenanceEntry(vcp, at);
        if (v == null) {
            return null;
        }
        final String vat = at + "[0]";
        final JsonNode uri = v.get("repositoryUri");
        final String uat = vat + ".repositoryUri";
        final Matcher m = REPOSITORY.matcher(uri.asText(""));
        final boolean shaped = uri.isTextual() && m.matches();
        final String host = shaped ? Objects.requireNonNullElse(m.group(1), "") : "";
        final String path = shaped ? Objects.requireNonNullElse(m.group(3), "") : "";
        if (!shaped
                || host.length() > MAX_HOST
                || !port(m.group(2))
                || !context.segments(path, uat)) {
            context.refuse(
                    MALFORMED,
                    uat,
                    "A repository is https://<host>[:<port>] and 2 to 8 path segments of 1 to"
                            + " 100 letters, digits, '.', '_', '~' or '-', none '.' or '..'.");
            return null;
        }
        context.code(host, uat + "(host)");
        context.code(host + path, uat + "(host and path)");
        return uri.asText();
    }

    /** The one repository a document names, with its commit held to its grammar. */
    @Nullable Fields provenanceEntry(final JsonNode vcp, final String at) {
        if (!vcp.isArray() || vcp.size() != 1) {
            context.refuse(MALFORMED, at, "A review document names exactly one repository.");
            return null;
        }
        final String vat = at + "[0]";
        final @Nullable Fields v =
                context.object(vcp.get(0), vat, Set.of("repositoryUri", "revisionId"), Set.of());
        if (v != null) {
            context.grammar(v, "revisionId", COMMIT, vat, "a full commit id");
        }
        return v;
    }

    /** A port, when there is one, is 1 to 65535; the pattern already refuses a leading zero. */
    static boolean port(final @Nullable String digits) {
        return digits == null || Integer.parseInt(digits) <= MAX_PORT;
    }
}
