package org.fuin.porelo.msgsluice.filter.a2a;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.fuin.porelo.msgsluice.filter.decision.Severity;
import org.fuin.porelo.msgsluice.filter.detect.TextUnderCheck;
import org.jspecify.annotations.Nullable;

/**
 * What one envelope check found, and the checks of single fields that every part of the walk
 * shares: ids, free-form metadata, extensions and fields A2A does not define. It holds the
 * findings, the texts for the detectors and the keys shown; {@link EnvelopeWalk} judges the
 * structure and adds what it finds here.
 */
final class EnvelopeFields {

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9._:-]+");

    /**
     * Porelo's own rule for a peer name, character for character, so a name it gives is never
     * refused here: a plain name such as user@host, or a task of another project by its
     * certificate's principal.
     */
    private static final Pattern PEER =
            Pattern.compile(
                    "[a-zA-Z0-9][a-zA-Z0-9_.@-]*|task:(?=[a-z0-9:-]{3,57}\\z)[a-z0-9][a-z0-9-]{0,62}"
                            + ":(?!(?:people|person|[0-9]+)\\z|porelo-)[a-z0-9]([a-z0-9-]*[a-z0-9])?");

    private static final Pattern URI = Pattern.compile("[A-Za-z][A-Za-z0-9+.-]*:\\S+");

    private final CheckConfig config;

    private final List<Finding> findings = new ArrayList<>();

    private final List<TextUnderCheck> texts = new ArrayList<>();

    /** Every location that names a key in clear, and the same location naming it by position. */
    private final Map<String, String> shownKeys = new java.util.LinkedHashMap<>();

    EnvelopeFields(final CheckConfig config) {
        this.config = config;
    }

    void add(final Finding finding) {
        findings.add(finding);
    }

    void add(final TextUnderCheck text) {
        texts.add(text);
    }

    /** What another check found, taken over as found. */
    void addAll(final List<Finding> found, final List<TextUnderCheck> foundTexts) {
        findings.addAll(found);
        texts.addAll(foundTexts);
    }

    /** What the walk found, with the facts it read. */
    EnvelopeResult result(final MessageFacts facts) {
        return new EnvelopeResult(facts, findings, texts, shownKeys);
    }

    void metadata(final @Nullable JsonNode metadata, final String path) throws Unprocessable {
        if (metadata == null || metadata.isNull()) {
            return;
        }
        if (!metadata.isObject()) {
            throw EnvelopeRules.schema(path, "is not an object");
        }
        for (final String peer : List.of("to", "from")) {
            final JsonNode name = metadata.get(peer);
            if (name != null
                    && (!name.isTextual()
                            || name.asText().length() > config.maxIdLength()
                            || !PEER.matcher(name.asText()).matches())) {
                // A peer name is checked as a name and never resolved: who a peer is belongs to
                // the host.
                findings.add(
                        Finding.envelope(
                                "ENVELOPE/PEER_NAME_MALFORMED",
                                Severity.BLOCKING,
                                path + "." + peer,
                                -1,
                                "The peer name is neither a plain name of at most "
                                        + config.maxIdLength()
                                        + " letters, digits, '.', '_', '@' or '-', nor a task "
                                        + "of another project, task:<project>:<task>."));
            }
        }
        freeForm(metadata, path, "metadata");
    }

    /**
     * Free-form JSON - metadata, or a field A2A does not define - held to the metadata's depth and
     * size, with every key and every scalar handed to the detectors, however deep.
     */
    void freeForm(final JsonNode value, final String path, final String what) {
        final int[] chars = {0};
        final boolean[] tooDeep = {false};
        walkValue(value, path, 1, chars, tooDeep);
        if (tooDeep[0]) {
            findings.add(
                    Finding.envelope(
                            "ENVELOPE/METADATA_TOO_DEEP",
                            Severity.BLOCKING,
                            path,
                            -1,
                            "The "
                                    + what
                                    + " is nested deeper than "
                                    + config.maxMetadataDepth()
                                    + " levels."));
        }
        if (chars[0] > config.maxMetadataChars()) {
            findings.add(
                    Finding.envelope(
                            "ENVELOPE/METADATA_TOO_LARGE",
                            Severity.BLOCKING,
                            path,
                            -1,
                            "The "
                                    + what
                                    + " holds "
                                    + chars[0]
                                    + " characters; at most "
                                    + config.maxMetadataChars()
                                    + " are allowed."));
        }
    }

    /**
     * Every key and every scalar goes to the detectors: free-form JSON is an ideal hiding place.
     * The walk goes on below the depth limit, which the reader's nesting limit bounds, so nothing
     * deep goes unread.
     */
    private void walkValue(
            final JsonNode node,
            final String path,
            final int depth,
            final int[] chars,
            final boolean[] tooDeep) {
        if (depth > config.maxMetadataDepth()) {
            tooDeep[0] = true;
        }
        if (node.isObject()) {
            int i = 0;
            for (final Iterator<Map.Entry<String, JsonNode>> it = node.fields();
                    it.hasNext();
                    i++) {
                final Map.Entry<String, JsonNode> field = it.next();
                final String child = path + "." + name(path + ".", field.getKey(), i);
                chars[0] += field.getKey().length();
                texts.add(new TextUnderCheck(child + "(key)", -1, field.getKey()));
                walkValue(field.getValue(), child, depth + 1, chars, tooDeep);
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                walkValue(node.get(i), path + "[" + i + "]", depth + 1, chars, tooDeep);
            }
        } else if (!node.isNull()) {
            // Numbers too: three hundred digits are a payload whatever their JSON type.
            final String value = node.asText();
            chars[0] += value.length();
            texts.add(new TextUnderCheck(path, -1, value));
        }
    }

    void extensions(final @Nullable JsonNode extensions, final String path) throws Unprocessable {
        if (extensions == null) {
            return;
        }
        if (!extensions.isArray()) {
            throw EnvelopeRules.schema(path, "is not an array");
        }
        for (int i = 0; i < extensions.size(); i++) {
            final JsonNode uri = extensions.get(i);
            final String location = path + "[" + i + "]";
            if (!uri.isTextual()) {
                throw EnvelopeRules.schema(location, "is not a string");
            }
            if (uri.asText().length() > 256 || !URI.matcher(uri.asText()).matches()) {
                findings.add(
                        Finding.envelope(
                                "ENVELOPE/EXTENSION_MALFORMED",
                                Severity.SUSPICIOUS,
                                location,
                                -1,
                                "An extension is expected to be a URI of at most 256 characters."));
            }
            texts.add(new TextUnderCheck(location, -1, uri.asText()));
        }
    }

    void unknownFields(final JsonNode node, final Set<String> known, final String path) {
        int i = 0;
        for (final Iterator<Map.Entry<String, JsonNode>> it = node.fields(); it.hasNext(); i++) {
            final Map.Entry<String, JsonNode> field = it.next();
            if (!known.contains(field.getKey())) {
                final String location = path + name(path, field.getKey(), i);
                // A schema that ignores what it does not know is a smuggling channel.
                findings.add(
                        Finding.envelope(
                                "ENVELOPE/UNKNOWN_FIELD",
                                Severity.SUSPICIOUS,
                                location,
                                -1,
                                "The field is not part of A2A 1.0."));
                texts.add(new TextUnderCheck(location + "(key)", -1, field.getKey()));
                freeForm(field.getValue(), location, "field");
            }
        }
    }

    @Nullable String id(
            final JsonNode node, final String field, final String path, final boolean required)
            throws Unprocessable {
        final JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            if (required) {
                throw EnvelopeRules.schema(path + field, "is missing");
            }
            return null;
        }
        return idValue(value, path + field);
    }

    @Nullable String idValue(final JsonNode value, final String location) throws Unprocessable {
        if (!value.isTextual()) {
            throw EnvelopeRules.schema(location, "is not a string");
        }
        final String id = value.asText();
        // An id's alphabet is base64url's and hex's, so its shape says nothing about what it
        // carries.
        texts.add(new TextUnderCheck(location, -1, id));
        if (id.isEmpty() || id.length() > config.maxIdLength() || !ID.matcher(id).matches()) {
            // A 4 KB base64 "id" is not an id.
            findings.add(
                    Finding.envelope(
                            "ENVELOPE/ID_MALFORMED",
                            Severity.BLOCKING,
                            location,
                            -1,
                            "An id must be 1 to "
                                    + config.maxIdLength()
                                    + " letters, digits, '.', '_', ':' or '-'."));
            return null;
        }
        return id;
    }

    /**
     * A key's name in a location, remembering its positional form in case a rule matches the key.
     */
    String name(final String prefix, final String key, final int index) {
        final String shown = EnvelopeRules.printable(key, index);
        if (shown.equals(key)) {
            shownKeys.put(prefix + shown, prefix + "#" + index);
        }
        return shown;
    }

    void text(final JsonNode value, final String location, final int partIndex)
            throws Unprocessable {
        if (!value.isTextual()) {
            throw EnvelopeRules.schema(location, "is not a string");
        }
        texts.add(new TextUnderCheck(location, partIndex, value.asText()));
    }
}
