package org.fuin.porelo.msgsluice.filter.a2a;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Review profile 2's rule ids, bounds and grammars, as Porelo's written profile fixes them. */
final class ReviewProfileLimits {

    static final String BUDGET = "PROFILE/BUDGET_EXCEEDED";

    static final String UNKNOWN_FIELD = "PROFILE/UNKNOWN_FIELD";

    static final String MISSING_FIELD = "PROFILE/MISSING_FIELD";

    static final String MALFORMED = "PROFILE/VALUE_MALFORMED";

    static final String CHARACTER = "PROFILE/FORBIDDEN_CHARACTER";

    static final String DIRECTION = "PROFILE/WRONG_DIRECTION";

    static final String PRODUCER = "PROFILE/PRODUCER_NOT_ALLOWED";

    static final String REGION = "PROFILE/REGION_TOO_LARGE";

    static final String REPLACEMENT = "PROFILE/REPLACEMENT_OUTSIDE_ANCHOR";

    static final String TEXT = "PROFILE/TEXT_TOO_LONG";

    static final int MAX_DOCUMENT_BYTES = 1024 * 1024;

    static final int MAX_RESULT_BYTES = 32 * 1024;

    static final int MAX_RESULTS = 100;

    static final int MAX_NESTING = 24;

    static final int MAX_TOKENS = 100_000;

    static final int MAX_STRING = 16_384;

    static final int MAX_NAME = 128;

    static final int MAX_NUMBER = 20;

    static final int MAX_REGION_LINES = 100;

    static final int MAX_EXTRA_LINES = 10;

    static final int MAX_LINE_CODE_POINTS = 400;

    static final int MAX_REPLACEMENT_BYTES = 8 * 1024;

    static final int MAX_MESSAGE_BYTES = 8192;

    static final int MAX_MESSAGE_WRITTEN = 16_384;

    /** The most characters a reject's reason holds, as Porelo reads a task's reject. */
    static final int MAX_REASON = 2000;

    static final int MAX_RESOLVES = 100;

    /**
     * The most characters of a push run's project, repository and push, as the schema bounds them.
     */
    static final int MAX_PUSH_NAME = 256;

    static final String SUBMISSION = "submission";

    static final String JUDGMENT = "porelo/judgment";

    static final String RESOLVE = "porelo/resolveThreads";

    /** A push run's names: their presence makes a run a push's. */
    static final List<String> PUSH_NAMES =
            List.of("porelo/project", "porelo/repository", "porelo/push");

    /** A Porelo repository, which a push run names: its project and its name. */
    static final Pattern PORELO_REPOSITORY =
            Pattern.compile("urn:porelo:repository:([A-Za-z0-9._~%-]+):([A-Za-z0-9._~%-]+)");

    /** A thread to resolve, as the conversation gave its id: tighter than {@link #OPAQUE}. */
    static final Pattern THREAD = Pattern.compile("[A-Za-z0-9-]{1,64}");

    static final String PAGE = "page";

    /**
     * A forge's repository, as profile 2 bounds it without naming a forge: a host of DNS labels, a
     * port, and 2 to 8 plain path segments.
     */
    static final Pattern REPOSITORY =
            Pattern.compile(
                    "https://([A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
                            + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*)"
                            + "(?::([1-9][0-9]{0,4}))?((?:/[A-Za-z0-9._~-]{1,100}){2,8})");

    static final int MAX_HOST = 253;

    static final int MAX_PORT = 65535;

    /** A pull request below its repository: 1 to 3 segments, the last its number. */
    static final Pattern PULL_REQUEST =
            Pattern.compile("((?:/[A-Za-z0-9._~-]{1,100}){0,2})/[0-9]{1,100}");

    static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    /**
     * A thread's or a forge account's id: opaque to the profile, a forge's native id or a UUID in
     * practice, so held to an id's alphabet rather than handed to the detectors.
     */
    static final Pattern OPAQUE = Pattern.compile("[A-Za-z0-9_.:=-]{1,64}");

    static final Pattern UUID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");

    /** Marks a thread whose lines changed since it was written; only ever true. */
    static final String OUTDATED = "porelo/outdated";

    /** The commit an outdated thread was written against. */
    static final String ORIGINAL_REVISION = "porelo/originalRevisionId";

    static final Set<String> PAGE_ONLY =
            Set.of(
                    "porelo/threadId",
                    "porelo/threadState",
                    "porelo/sourceKind",
                    "porelo/taskId",
                    "porelo/forgeAccountId",
                    "porelo/forgeAccountName",
                    "porelo/createdAt",
                    OUTDATED,
                    ORIGINAL_REVISION);

    private ReviewProfileLimits() {}
}
