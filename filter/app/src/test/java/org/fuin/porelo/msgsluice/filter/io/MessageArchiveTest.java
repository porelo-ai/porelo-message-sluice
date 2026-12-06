package org.fuin.porelo.msgsluice.filter.io;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class MessageArchiveTest {

    private static final long MAX = 1024;

    @TempDir Path tmp;

    @Test
    void aFileMovedOnDuringTheScanIsCountedWhereItWentAndStopsNothing() throws Exception {
        // The harm: Porelo moves accepted messages on to sent/ while the filter watches; a file
        // gone between its stamp and its read ended the pass, and with it the watch.
        final Path accepted = Files.createDirectory(tmp.resolve("accepted"));
        final Path sent = Files.createDirectory(tmp.resolve("sent"));
        Files.writeString(accepted.resolve("a.json"), "{\"messageId\":\"moved-on\"}");
        Files.writeString(accepted.resolve("b.json"), "{\"messageId\":\"stayed\"}");

        final MessageArchive archive =
                MessageArchive.scan(
                        List.of(accepted, sent),
                        MAX,
                        (file, max) -> {
                            if (file.getFileName().toString().equals("a.json")) {
                                Files.move(file, sent.resolve("a.json"));
                            }
                            return FileOps.read(file, max);
                        });

        assertThat(archive.contains("moved-on")).isTrue();
        assertThat(archive.contains("stayed")).isTrue();
    }

    /**
     * Codex's review: the scan followed links, opened special files and read without a limit. Only
     * a plain file with one name, of at most a message's size, counts now - each of the others
     * would carry an id that is not the filter's.
     */
    @Test
    @Timeout(10)
    void onlyAPlainFileOfAMessagesSizeCounts() throws Exception {
        final Path outside = Files.createDirectory(tmp.resolve("outside"));
        final Path mailbox = Files.createDirectory(tmp.resolve("accepted"));
        Files.writeString(outside.resolve("x.json"), "{\"messageId\":\"via-link\"}");
        Files.createSymbolicLink(mailbox.resolve("link.json"), outside.resolve("x.json"));
        Files.writeString(outside.resolve("y.json"), "{\"messageId\":\"via-hard-link\"}");
        Files.createLink(mailbox.resolve("hard.json"), outside.resolve("y.json"));
        Files.writeString(
                mailbox.resolve("big.json"),
                "{\"messageId\":\"too-large\",\"x\":\"" + "a".repeat(2000) + "\"}");
        Files.writeString(mailbox.resolve("ok.json"), "{\"messageId\":\"plain\"}");
        final Process fifo =
                new ProcessBuilder("mkfifo", mailbox.resolve("fifo.json").toString()).start();
        assertThat(fifo.waitFor()).isZero();

        final MessageArchive archive = MessageArchive.scan(List.of(mailbox), MAX);

        assertThat(archive.contains("plain")).isTrue();
        assertThat(archive.contains("via-link")).isFalse();
        assertThat(archive.contains("via-hard-link")).isFalse();
        assertThat(archive.contains("too-large")).isFalse();
    }

    @Test
    void aMessageOfExactlyTheSizeLimitIsReadIntoTheArchive() throws Exception {
        // The harm: the pipeline takes a message of exactly the limit, so an archive that skipped
        // one of that size would let a second message with the same id be filed twice.
        Files.writeString(tmp.resolve("exact.json"), sized("exact", MAX));
        Files.writeString(tmp.resolve("over.json"), sized("over", MAX + 1));
        assertThat(Files.size(tmp.resolve("exact.json"))).isEqualTo(MAX);
        assertThat(Files.size(tmp.resolve("over.json"))).isEqualTo(MAX + 1);

        final MessageArchive archive = MessageArchive.scan(List.of(tmp), MAX);

        assertThat(archive.contains("exact")).as("exactly the limit").isTrue();
        assertThat(archive.contains("over")).as("one byte over the limit").isFalse();
    }

    @Test
    void theIdsOfEveryMessageAreCollectedAndAFileThatIsNoMessageCountsForNothing()
            throws Exception {
        Files.writeString(tmp.resolve("a.json"), "{\"role\":\"ROLE_AGENT\",\"messageId\":\"m-1\"}");
        Files.writeString(tmp.resolve("b.json"), "not json");

        final MessageArchive archive = MessageArchive.scan(List.of(tmp), MAX);

        assertThat(archive.contains("m-1")).isTrue();
    }

    @Test
    void aFileThatCannotBeReadStopsTheScanRatherThanLettingItsDuplicateThrough() throws Exception {
        Assumptions.assumeFalse(isRoot(tmp), "root reads a file whatever its permissions");
        final Path file = Files.writeString(tmp.resolve("a.json"), "{\"messageId\":\"m-1\"}");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));

        assertThatThrownBy(() -> MessageArchive.scan(List.of(tmp), MAX))
                .isInstanceOf(IOException.class)
                .hasMessageNotContaining("a.json");
    }

    @Test
    void aMissingDirectoryStopsTheScan() {
        assertThatThrownBy(() -> MessageArchive.scan(List.of(tmp.resolve("gone")), MAX))
                .isInstanceOf(NoSuchFileException.class);
    }

    /** Whether this test runs as root, for whom no permission check proves anything. */
    public static boolean isRoot(final Path dir) throws IOException {
        return Integer.valueOf(0).equals(Files.getAttribute(dir, "unix:uid"));
    }

    /** A message with this id, padded inside a JSON string to exactly this many bytes. */
    private static String sized(final String id, final long bytes) {
        final String head = "{\"messageId\":\"" + id + "\",\"x\":\"";
        final String tail = "\"}";
        return head + "a".repeat((int) bytes - head.length() - tail.length()) + tail;
    }
}
