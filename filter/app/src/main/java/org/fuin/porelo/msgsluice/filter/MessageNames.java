package org.fuin.porelo.msgsluice.filter;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.fuin.porelo.msgsluice.filter.decision.Redactor;

/** What a message file's name may be, and how a name that may not be shown is shown instead. */
final class MessageNames {

    /**
     * How long a message file name may be. The name travels with the message to the peer, so it is
     * kept short and plain; the length leaves room for a transport's {@code <account>--} in front
     * of a timestamp and a UUID.
     */
    static final int MAX_NAME_LENGTH = 128;

    static final String FILE_NAME_LOCATION = "fileName";

    private static final Pattern MESSAGE_FILE_NAME =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0," + (MAX_NAME_LENGTH - 6) + "}\\.json");

    private MessageNames() {}

    /** Whether the name is plain enough to be shown as it is. */
    static boolean plain(final String name) {
        return MESSAGE_FILE_NAME.matcher(name).matches();
    }

    /**
     * A name that says which file it was to whoever has the original, and nothing to anybody else.
     */
    static String hashedName(final String name) {
        return "sha256-"
                + Redactor.sha256(name.getBytes(StandardCharsets.UTF_8)).substring(0, 12)
                + ".json";
    }
}
