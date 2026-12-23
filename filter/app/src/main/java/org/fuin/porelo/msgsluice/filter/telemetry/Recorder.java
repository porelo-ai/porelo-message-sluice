package org.fuin.porelo.msgsluice.filter.telemetry;

import java.util.List;

/** Takes what was judged and sends it. */
interface Recorder {

    /**
     * Keeps one judgment until the next {@link #flush()}.
     *
     * @param elapsedNanos how long it took, ending now
     * @param outcome what became of the message or file
     * @param failed whether that outcome is a technical error
     * @param findings each finding's severity and rule id
     */
    void record(long elapsedNanos, String outcome, boolean failed, List<String> findings);

    /**
     * Sends what was kept and waits for it no longer than {@link Telemetry#SENDING}.
     *
     * @return whether the collector took the durations in that time; for spans and log lines the
     *     library reports only that they were sent
     */
    boolean flush();
}
