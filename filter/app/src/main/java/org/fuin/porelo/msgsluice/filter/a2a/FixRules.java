package org.fuin.porelo.msgsluice.filter.a2a;

import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MALFORMED;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_EXTRA_LINES;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_LINE_CODE_POINTS;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.MAX_REPLACEMENT_BYTES;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.REPLACEMENT;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileLimits.TEXT;
import static org.fuin.porelo.msgsluice.filter.a2a.ReviewProfileText.utf8;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;
import org.fuin.porelo.msgsluice.filter.a2a.WalkContext.Fields;
import org.fuin.porelo.msgsluice.filter.a2a.WalkContext.Region;
import org.fuin.porelo.msgsluice.filter.detect.TextUnderCheck;
import org.jspecify.annotations.Nullable;

/** Checks suggestion subtrees and their replacement text. */
final class FixRules {

    private final WalkContext context;

    FixRules(final WalkContext context) {
        this.context = context;
    }

    void fixes(final JsonNode fixes, final String at, final @Nullable Region anchor) {
        if (!fixes.isArray() || fixes.size() != 1) {
            context.refuse(MALFORMED, at, "A comment carries at most one suggestion.");
            return;
        }
        final String fat = at + "[0]";
        final @Nullable Fields f =
                context.object(fixes.get(0), fat, Set.of("artifactChanges"), Set.of());
        if (f == null) {
            return;
        }
        final JsonNode changes = f.get("artifactChanges");
        if (!changes.isArray() || changes.size() != 1) {
            context.refuse(
                    MALFORMED, fat + ".artifactChanges", "A suggestion changes exactly one file.");
            return;
        }
        final String cat = fat + ".artifactChanges[0]";
        final @Nullable Fields c =
                context.object(
                        changes.get(0), cat, Set.of("artifactLocation", "replacements"), Set.of());
        if (c == null) {
            return;
        }
        final @Nullable String uri =
                context.artifact(c.get("artifactLocation"), cat + ".artifactLocation");
        final JsonNode replacements = c.get("replacements");
        if (!replacements.isArray() || replacements.size() != 1) {
            context.refuse(
                    MALFORMED, cat + ".replacements", "A suggestion is exactly one replacement.");
            return;
        }
        final String rat = cat + ".replacements[0]";
        final @Nullable Fields r =
                context.object(
                        replacements.get(0),
                        rat,
                        Set.of("deletedRegion", "insertedContent"),
                        Set.of());
        if (r == null) {
            return;
        }
        final @Nullable Region deleted =
                context.region(r.get("deletedRegion"), rat + ".deletedRegion");
        if (anchor != null && deleted != null && !anchor.equals(deleted.in(uri))) {
            context.refuse(
                    REPLACEMENT,
                    rat,
                    "A suggestion replaces exactly the lines its comment is anchored to, in"
                            + " the same file.");
        }
        final @Nullable Fields inserted =
                context.object(
                        r.get("insertedContent"),
                        rat + ".insertedContent",
                        Set.of("text"),
                        Set.of());
        if (inserted != null) {
            replacement(inserted.get("text"), rat + ".insertedContent.text", deleted);
        }
    }

    void replacement(final JsonNode node, final String at, final @Nullable Region deleted) {
        if (!node.isTextual()) {
            context.refuse(MALFORMED, at, "The suggested text is a string.");
            return;
        }
        final String text = node.asText();
        if (utf8(text) > MAX_REPLACEMENT_BYTES) {
            context.refuse(
                    TEXT,
                    at,
                    "A suggestion is at most " + MAX_REPLACEMENT_BYTES + " bytes of UTF-8.");
        }
        final String[] lines = text.split("\n", -1);
        final int count = text.endsWith("\n") ? lines.length - 1 : lines.length;
        if (deleted != null && count > deleted.end() - deleted.start() + 1 + MAX_EXTRA_LINES) {
            context.refuse(
                    REPLACEMENT,
                    at,
                    "A suggestion replaces its anchor's lines with at most "
                            + MAX_EXTRA_LINES
                            + " lines more.");
        }
        for (final String line : lines) {
            if (line.codePointCount(0, line.length()) > MAX_LINE_CODE_POINTS) {
                context.refuse(
                        TEXT,
                        at,
                        "A suggested line is at most " + MAX_LINE_CODE_POINTS + " characters.");
                break;
            }
        }
        context.texts.add(TextUnderCheck.code(at, context.partIndex, text));
    }
}
