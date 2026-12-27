package org.fuin.porelo.msgsluice.filter.a2a;

import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.COMMIT;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.JUDGMENT;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MALFORMED;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_MESSAGE_BYTES;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_MESSAGE_WRITTEN;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_REASON;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MISSING_FIELD;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.ORIGINAL_REVISION;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.OUTDATED;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.PAGE_ONLY;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.PRODUCER;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.TEXT;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.UUID;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileText.blank;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileText.escaped;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileText.instant;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileText.unescape;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileText.utf8;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.fuin.porelo.msgsluice.filter.a2a.WalkContext.Fields;
import org.fuin.porelo.msgsluice.filter.a2a.WalkContext.Region;
import org.jspecify.annotations.Nullable;

/** Checks result subtrees, including rejects and comment messages. */
final class ResultRules {

    private final WalkContext context;

    private final FixRules fixRules;

    ResultRules(final WalkContext context) {
        this.context = context;
        this.fixRules = new FixRules(context);
    }

    void result(final JsonNode r, final String at, final boolean submission) {
        if (submission && r.path("properties").has(JUDGMENT)) {
            reject(r, at);
            return;
        }
        final @Nullable Fields f =
                context.object(
                        r,
                        at,
                        Set.of("kind", "level", "message", "locations", "properties"),
                        Set.of("guid", "fixes"));
        if (f == null) {
            return;
        }
        if (submission && f.containsKey("guid")) {
            context.refuse(
                    PRODUCER,
                    at + ".guid",
                    "A submission carries no guid: Porelo gives each item its own.");
        } else if (!submission && !f.containsKey("guid")) {
            context.refuse(MISSING_FIELD, at + ".guid", "Each result of a page has its guid.");
        } else {
            context.grammar(f, "guid", UUID, at, "a UUID of version 4");
        }
        context.constant(f, "kind", "review", at);
        context.constant(f, "level", "none", at);
        final @Nullable Fields message =
                context.object(f.get("message"), at + ".message", Set.of("text"), Set.of());
        if (message != null) {
            message(message.get("text"), at + ".message.text");
        }
        final @Nullable Region anchor = locations(f.get("locations"), at + ".locations");
        final @Nullable Fields props =
                properties(f.get("properties"), at + ".properties", submission);
        if (f.containsKey("fixes")) {
            final boolean reply = props != null && props.containsKey("porelo/replyTo");
            final boolean newSide =
                    props != null && "new".equals(props.get("porelo/diffSide").asText(""));
            if (!submission && props != null && props.containsKey(OUTDATED)) {
                context.refuse(
                        MALFORMED,
                        at + ".fixes",
                        "An outdated thread carries no suggestion: its lines have changed.");
            } else if (reply || !newSide) {
                context.refuse(
                        MALFORMED,
                        at + ".fixes",
                        "Only a new comment on the new side carries a suggestion.");
            } else {
                fixRules.fixes(f.get("fixes"), at + ".fixes", anchor);
            }
        }
    }

    /**
     * A reject: its reason alone, at most {@value ReviewProfileLimits#MAX_REASON} characters,
     * judged as prose. It names no line, file, thread or fix; the run says where it may stand,
     * which {@link RunRules#run} holds.
     */
    void reject(final JsonNode r, final String at) {
        final @Nullable Fields f =
                context.object(
                        r,
                        at,
                        Set.of("kind", "level", "message", "properties"),
                        Set.of("guid", "locations", "fixes"));
        if (f == null) {
            return;
        }
        if (f.containsKey("guid")) {
            context.refuse(
                    PRODUCER,
                    at + ".guid",
                    "A submission carries no guid: Porelo gives each item its own.");
        }
        for (final String name : List.of("locations", "fixes")) {
            if (f.containsKey(name)) {
                context.refuse(
                        MALFORMED,
                        at + "." + name,
                        "A reject names no line and suggests nothing: its place is the push.");
            }
        }
        context.constant(f, "kind", "review", at);
        context.constant(f, "level", "none", at);
        final String pat = at + ".properties";
        final JsonNode props = f.get("properties");
        if (!props.isObject() || props.size() != 1) {
            context.refuse(
                    MALFORMED,
                    pat,
                    "A reject's properties are its judgment alone: no line, side, thread or"
                            + " producer.");
        }
        final JsonNode judgment = props.path(JUDGMENT);
        if (!judgment.isTextual() || !"reject".equals(judgment.asText())) {
            context.refuse(MALFORMED, pat + "." + JUDGMENT, "The field must be 'reject'.");
        }
        final @Nullable Fields message =
                context.object(f.get("message"), at + ".message", Set.of("text"), Set.of());
        if (message == null) {
            return;
        }
        final JsonNode text = message.get("text");
        message(text, at + ".message.text");
        final String given = unescape(text.asText(""));
        if (text.isTextual() && given.codePointCount(0, given.length()) > MAX_REASON) {
            context.refuse(
                    TEXT,
                    at + ".message.text",
                    "A reject's reason is at most " + MAX_REASON + " characters.");
        }
    }

    @Nullable Fields properties(final JsonNode node, final String at, final boolean submission) {
        final Set<String> optional = new HashSet<>(PAGE_ONLY);
        optional.add("porelo/replyTo");
        optional.add(JUDGMENT);
        final @Nullable Fields f =
                context.object(node, at, Set.of("porelo/anchorKind", "porelo/diffSide"), optional);
        if (f == null) {
            return null;
        }
        if (f.containsKey(JUDGMENT)) {
            // A submission's reject takes its own walk; only a page reaches here with one.
            context.refuse(MALFORMED, at + "." + JUDGMENT, "A page holds no reject.");
        }
        context.oneOf(f, "porelo/anchorKind", Set.of("line"), at);
        context.oneOf(f, "porelo/diffSide", Set.of("old", "new"), at);
        context.opaque(f, "porelo/replyTo", at);
        if (submission) {
            for (final String name : new TreeSet<>(PAGE_ONLY)) {
                if (f.containsKey(name)) {
                    context.refuse(
                            PRODUCER,
                            at + "." + name,
                            "A submission names no producer, thread, thread state, time of"
                                    + " writing or outdated mark: the channel it comes through"
                                    + " stamps them.");
                }
            }
            return f;
        }
        for (final String name :
                List.of("porelo/threadId", "porelo/threadState", "porelo/sourceKind")) {
            if (!f.containsKey(name)) {
                context.refuse(MISSING_FIELD, at + "." + name, "Each result of a page names it.");
            }
        }
        context.opaque(f, "porelo/threadId", at);
        context.oneOf(f, "porelo/threadState", Set.of("open", "resolved"), at);
        context.oneOf(f, "porelo/sourceKind", Set.of("owner-account", "task", "forge-account"), at);
        producer(f, at);
        outdated(f, at);
        return f;
    }

    /**
     * A page comes from a forge's adapter, which knows no task and no owner account: every result
     * is a forge account's, with its id and name, and names no task.
     */
    void producer(final Fields f, final String at) {
        if (f.containsKey("porelo/sourceKind")
                && !"forge-account".equals(f.get("porelo/sourceKind").asText(""))) {
            context.refuse(
                    PRODUCER,
                    at + ".porelo/sourceKind",
                    "A forge's page holds only forge accounts' comments.");
        }
        if (f.containsKey("porelo/taskId")) {
            context.refuse(PRODUCER, at + ".porelo/taskId", "A forge's page names no task.");
        }
        for (final String name : List.of("porelo/forgeAccountId", "porelo/forgeAccountName")) {
            if (!f.containsKey(name)) {
                context.refuse(
                        PRODUCER,
                        at + "." + name,
                        "Each result of a forge's page names the forge account that wrote it.");
            }
        }
        context.opaque(f, "porelo/forgeAccountId", at);
        context.name(f, "porelo/forgeAccountName", 256, at);
        createdAt(f, at);
    }

    /** When the forge says its account wrote the result: a real instant, in UTC. */
    void createdAt(final Fields f, final String at) {
        final JsonNode node = f.get("porelo/createdAt");
        if (node.isMissingNode()) {
            context.refuse(
                    MISSING_FIELD,
                    at + ".porelo/createdAt",
                    "Each result of a forge's page says when it was written.");
            return;
        }
        if (!node.isTextual() || !instant(node.asText())) {
            context.refuse(
                    MALFORMED,
                    at + ".porelo/createdAt",
                    "The field must be an instant in UTC in whole seconds,"
                            + " YYYY-MM-DDTHH:MM:SSZ.");
        }
    }

    /** The mark of an outdated thread and the commit it was written against: both or neither. */
    void outdated(final Fields f, final String at) {
        if (f.containsKey(OUTDATED) != f.containsKey(ORIGINAL_REVISION)) {
            context.refuse(
                    MISSING_FIELD,
                    at + "." + (f.containsKey(OUTDATED) ? ORIGINAL_REVISION : OUTDATED),
                    "An outdated thread is marked and names its original commit, both or neither.");
        }
        final JsonNode mark = f.get(OUTDATED);
        if (!mark.isMissingNode() && !(mark.isBoolean() && mark.booleanValue())) {
            context.refuse(MALFORMED, at + "." + OUTDATED, "The field is only ever true.");
        }
        context.grammar(f, ORIGINAL_REVISION, COMMIT, at, "a full commit id");
    }

    @Nullable Region locations(final JsonNode locations, final String at) {
        if (!locations.isArray() || locations.size() != 1) {
            context.refuse(MALFORMED, at, "A result has exactly one location.");
            return null;
        }
        final String lat = at + "[0]";
        final @Nullable Fields f =
                context.object(locations.get(0), lat, Set.of("physicalLocation"), Set.of());
        if (f == null) {
            return null;
        }
        final String pat = lat + ".physicalLocation";
        final @Nullable Fields p =
                context.object(
                        f.get("physicalLocation"),
                        pat,
                        Set.of("artifactLocation", "region"),
                        Set.of());
        if (p == null) {
            return null;
        }
        final @Nullable String uri =
                context.artifact(p.get("artifactLocation"), pat + ".artifactLocation");
        final @Nullable Region region = context.region(p.get("region"), pat + ".region");
        return uri == null || region == null ? null : region.in(uri);
    }

    /**
     * A comment's text: plain text with something in it, bounded by its written form and by its
     * bytes as given, before SARIF's escaping.
     */
    void message(final JsonNode node, final String at) {
        if (!node.isTextual()
                || blank(node.asText())
                || node.asText().length() > MAX_MESSAGE_WRITTEN) {
            context.refuse(
                    MALFORMED,
                    at,
                    "A comment's text is a string of 1 to "
                            + MAX_MESSAGE_WRITTEN
                            + " characters as written, not only white space.");
            return;
        }
        final String text = node.asText();
        if (!escaped(text)) {
            context.refuse(
                    MALFORMED,
                    at,
                    "A comment's text escapes each backslash and square bracket with a"
                            + " backslash and doubles each brace, as SARIF reads a message.");
        }
        if (utf8(unescape(text)) > MAX_MESSAGE_BYTES) {
            context.refuse(
                    TEXT,
                    at,
                    "A comment's text is at most "
                            + MAX_MESSAGE_BYTES
                            + " bytes of UTF-8 as given.");
        }
        context.prose(text, at);
    }
}
