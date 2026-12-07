package org.fuin.porelo.msgsluice.filter.cli;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;

/**
 * {@code describe}: what porelo finds this program as among its installed adapters, as one JSON
 * object. It reads nothing - no configuration, no mailbox - so it answers the same wherever it
 * runs.
 */
final class Describe {

    /** The argument that asks for it. */
    static final String ARGUMENT = "describe";

    /** The adapter's name: the directory porelo finds it in. */
    static final String ADAPTER = "sluice";

    /**
     * The functions of the contract Filter 1, every one mandatory: a pass over a task's mailbox,
     * the pass with {@code --inbound}, and {@code --screen}.
     */
    static final List<String> FUNCTIONS = List.of("mailbox", "inbound", "screen");

    private Describe() {}

    /** The describe answer, on one line. */
    static String json() {
        final ObjectMapper mapper = new ObjectMapper();
        final ObjectNode description = mapper.createObjectNode().put("adapter", ADAPTER);
        final ObjectNode service =
                description
                        .putArray("services")
                        .addObject()
                        .put("name", "filter")
                        .put("contract", "Filter")
                        .put("version", 1);
        FUNCTIONS.forEach(service.putArray("functions")::add);
        // It is lent nothing: a message's or a file's text is all it reads.
        service.putArray("credentialKinds");
        try {
            return mapper.writeValueAsString(description);
        } catch (final JsonProcessingException ex) {
            throw new IllegalStateException("A JSON tree could not be written", ex);
        }
    }
}
