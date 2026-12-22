package org.fuin.porelo.msgsluice.filter.cli;

import java.util.List;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.messaging.common.Service;
import org.fuin.porelo.contracts.messaging.filter.DescribeAnswer;
import org.fuin.porelo.contracts.messaging.filter.FilterContract;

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
     * The functions of the contract Filter this program offers: a pass over a task's mailbox, the
     * pass with {@code --inbound}, and {@code --screen}.
     */
    static final List<String> FUNCTIONS = List.of("mailbox", "inbound", "screen");

    private Describe() {}

    /** The describe answer, on one line. */
    static String json() {
        final Contract contract = FilterContract.CONTRACT;
        return DescribeAnswer.builder()
                .adapter(ADAPTER)
                .services(
                        List.of(
                                Service.builder()
                                        .name(contract.service())
                                        .contract(contract.contract())
                                        .version(contract.version())
                                        .functions(FUNCTIONS)
                                        // It is lent nothing: a message's or a file's text is all
                                        // it reads.
                                        .credentialKinds(List.of())
                                        .build()))
                .build()
                .toJson();
    }
}
