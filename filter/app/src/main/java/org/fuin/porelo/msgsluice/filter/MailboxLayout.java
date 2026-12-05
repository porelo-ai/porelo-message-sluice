package org.fuin.porelo.msgsluice.filter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.msgsluice.filter.io.FileOps;

/** Checks mailbox directories and remembers their identities across passes. */
final class MailboxLayout {

    private final FilterConfig config;

    /**
     * Each mailbox directory's device and inode when it was checked; a pass refuses to run on
     * another.
     */
    private final Map<Path, List<Object>> directories = new HashMap<>();

    MailboxLayout(final FilterConfig config) {
        this.config = config;
    }

    /**
     * Every directory must exist and be a directory, not a link to one, and the two that hold
     * clear-text secrets must be readable by their owner only. The filter creates nothing: a
     * directory that is missing means the host set it up wrongly. What each one is - its device and
     * inode - is remembered, and every pass checks it again, so a directory replaced since, or
     * reached through a parent that was, is never written into.
     */
    void checkDirectories() throws ConfigException {
        for (final Path dir : mailboxDirectories()) {
            if (!Files.isDirectory(dir)) {
                throw new ConfigException("Not a directory: " + dir);
            }
            // A link would read from or file into wherever it points: an accepted message outside
            // the mailbox.
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                throw new ConfigException(dir + " must be a directory, not a link");
            }
        }
        for (final Path dir : List.of(config.rejected(), config.error())) {
            // A link would put the refused originals wherever it points, under whatever permissions
            // are there.
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                throw new ConfigException(
                        dir
                                + " holds refused originals in clear text and must be a directory, "
                                + "not a link");
            }
            final PosixFileAttributeView view =
                    Files.getFileAttributeView(
                            dir, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (view == null) {
                // Without permissions nobody can say who may read the refused originals.
                throw new ConfigException(
                        dir
                                + " holds refused originals in clear text, and its filesystem has "
                                + "no POSIX permissions to keep them to their owner");
            }
            try {
                final PosixFileAttributes attributes = view.readAttributes();
                final UserPrincipal me =
                        dir.getFileSystem()
                                .getUserPrincipalLookupService()
                                .lookupPrincipalByName(System.getProperty("user.name"));
                if (!attributes.owner().equals(me)) {
                    throw new ConfigException(
                            dir
                                    + " holds refused originals in clear text and must be owned by "
                                    + "the user the filter runs as");
                }
                final Set<PosixFilePermission> permissions = attributes.permissions();
                final Set<PosixFilePermission> others =
                        EnumSet.of(
                                PosixFilePermission.GROUP_READ,
                                PosixFilePermission.GROUP_WRITE,
                                PosixFilePermission.GROUP_EXECUTE,
                                PosixFilePermission.OTHERS_READ,
                                PosixFilePermission.OTHERS_WRITE,
                                PosixFilePermission.OTHERS_EXECUTE);
                others.retainAll(permissions);
                if (!others.isEmpty()) {
                    throw new ConfigException(
                            dir + " holds refused originals in clear text and must be 0700");
                }
            } catch (final IOException ex) {
                throw new ConfigException(
                        "Cannot read the owner and permissions of "
                                + dir
                                + ": "
                                + ex.getClass().getSimpleName()
                                + " "
                                + ex.getMessage());
            }
        }
        for (final Path dir : mailboxDirectories()) {
            try {
                directories.put(dir, identity(dir));
            } catch (final IOException | UnsupportedOperationException ex) {
                throw new ConfigException(
                        "Cannot read what "
                                + dir
                                + " is, so a replaced one could not be told "
                                + "apart: "
                                + ex.getClass().getSimpleName());
            }
        }
    }

    private List<Path> mailboxDirectories() {
        return List.of(
                config.incoming(),
                config.accepted(),
                config.corpus(),
                config.feedback(),
                config.rejected(),
                config.error());
    }

    private static List<Object> identity(final Path dir) throws IOException {
        final FileOps.Stamp stamp = FileOps.stamp(dir);
        if (stamp == null || !stamp.directory()) {
            throw new IOException(
                    dir
                            + " was replaced since the filter checked it, or is gone: it is no longer a "
                            + "directory; nothing is read from or filed into it");
        }
        return List.of(stamp.device(), stamp.inode());
    }

    /**
     * Stops a pass on a mailbox whose directories are not the ones checked at the start, and checks
     * them first if nobody did: a pass never files into directories nothing looked at.
     */
    void sameDirectories() throws IOException {
        if (directories.isEmpty()) {
            try {
                checkDirectories();
            } catch (final ConfigException ex) {
                throw new IOException(ex.getMessage(), ex);
            }
        }
        for (final Map.Entry<Path, List<Object>> dir : directories.entrySet()) {
            if (!dir.getValue().equals(identity(dir.getKey()))) {
                throw new IOException(
                        dir.getKey()
                                + " was replaced since the filter checked it; nothing is read "
                                + "from or filed into it");
            }
        }
    }
}
