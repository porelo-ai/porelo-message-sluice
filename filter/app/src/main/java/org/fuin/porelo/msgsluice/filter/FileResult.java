package org.fuin.porelo.msgsluice.filter;

import java.util.List;
import org.fuin.porelo.msgsluice.filter.decision.Finding;
import org.jspecify.annotations.Nullable;

/**
 * One file's result, safe to log: the name is shown only if it is plain, and every excerpt is
 * redacted.
 *
 * @param name the file's name as it may be shown
 * @param outcome what became of it
 * @param findings the findings that counted
 * @param answerFile the answer written to {@code feedback/}, or {@code null}
 * @param note anything else worth a line
 */
public record FileResult(
        String name,
        Outcome outcome,
        List<Finding> findings,
        @Nullable String answerFile,
        String note) {

    public FileResult {
        findings = List.copyOf(findings);
    }

    /** The log line: outcome, then one indented line per finding. */
    public String describe() {
        final StringBuilder sb = new StringBuilder();
        sb.append(name).append("   ").append(outcome);
        if (!findings.isEmpty()) {
            sb.append("  (")
                    .append(findings.size())
                    .append(findings.size() == 1 ? " finding)" : " findings)");
        }
        if (!note.isEmpty()) {
            sb.append("  ").append(note);
        }
        for (final Finding f : findings) {
            sb.append("\n  [").append(f.severity()).append("] ").append(f.ruleId());
            if (f.location() != null) {
                sb.append("  ").append(f.location());
            }
            if (f.start() >= 0) {
                sb.append(' ').append(f.start()).append('-').append(f.end());
            }
            if (f.redactedExcerpt() != null) {
                sb.append("  ").append(f.redactedExcerpt());
            }
        }
        if (answerFile != null) {
            sb.append("\n  answer → feedback/").append(answerFile);
        }
        return sb.toString();
    }
}
