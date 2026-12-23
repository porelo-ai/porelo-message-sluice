package org.fuin.porelo.msgsluice.filter.telemetry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

/** A mailbox whose three messages carry, in every place there is, words that must never leave. */
final class Planted {

    /** A caller's span, as the variable carries it. */
    static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";

    static final String SPAN = "00f067aa0ba902b7";

    static final String TRACEPARENT = "00-" + TRACE + "-" + SPAN + "-01";

    /** The shape of a forge's token. */
    static final String CREDENTIAL = "gh" + "p_" + "x7Kq2Vn9Rt4Lm8Wc3Zb6Yd1Hs5Jf0Gp2Aa9b";

    /** How a printed line begins what it shows of the token. */
    static final String EXCERPT = "gh" + "p?";

    /** None of these may be in anything a collector receives. */
    static final List<String> WORDS =
            List.of(
                    "plantedname",
                    "plantedtext",
                    "plantedid",
                    "plantedkey",
                    "plantedvalue",
                    CREDENTIAL,
                    CREDENTIAL.substring(0, 4),
                    EXCERPT);

    private Planted() {}

    static String[] mailbox(final Path mail) throws IOException {
        for (final String dir : List.of("incoming", "sent", "filter/accepted", "filter/feedback")) {
            Files.createDirectories(mail.resolve(dir));
        }
        for (final String dir : List.of("filter/rejected", "filter/error")) {
            Files.createDirectories(
                    mail.resolve(dir),
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
        }
        deliver(mail, "a-plantedname.json", message("a", "All good here, says plantedtext."));
        deliver(mail, "b-plantedname.json", message("b", "plantedtext " + CREDENTIAL));
        deliver(mail, "c-plantedname.json", "plantedtext, and no message");
        return new String[] {
            "--mail", mail.toString(), "--blocking", "--stabilityDelayMillis", "0"
        };
    }

    static void deliver(final Path mail, final String name, final String content)
            throws IOException {
        Files.writeString(mail.resolve("incoming").resolve(name), content);
    }

    static String message(final String id, final String text) {
        return """
        {"messageId":"plantedid-%s","role":"ROLE_AGENT","metadata":{"plantedkey":"plantedvalue"},
         "parts":[{"text":"%s"}]}"""
                .formatted(id, text);
    }
}
