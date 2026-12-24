package org.fuin.porelo.msgsluice.filter.io;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * One instance at a time. The lock is the operating system's, so it dies with the process and a
 * crashed run never leaves a stale lock behind; the file says who holds it. The lock is on the
 * file, not its name: removed or replaced, it lets a second instance lock a new one, so a holder
 * asks {@link #stillHeld()} before each pass.
 *
 * <p>It also belongs to the process, which loses it as soon as it closes any channel to the file.
 * So the second channel, which reads the file by its name while it is locked, stays open until the
 * lock is released. A second {@code acquire} in the same process is refused, but closes its own
 * channel and so drops the first one's lock: a process takes the lock of a mailbox only once.
 */
public final class DirectoryLock implements AutoCloseable {

    /** More than a pid line needs; a holder file is never read further than this. */
    private static final int MAX_HOLDER_BYTES = 64;

    private final Path file;

    private final FileChannel channel;

    private final FileLock lock;

    /** Opened by name to check the file; closing it early would drop the lock. */
    private final FileChannel named;

    /** The locked file's identity, read by its name once it was locked. */
    private final Object key;

    private DirectoryLock(
            final Path file,
            final FileChannel channel,
            final FileLock lock,
            final FileChannel named,
            final Object key) {
        this.file = file;
        this.channel = channel;
        this.lock = lock;
        this.named = named;
        this.key = key;
    }

    /**
     * @throws LockedException when another instance holds it
     */
    public static DirectoryLock acquire(final Path file) throws IOException, LockedException {
        return acquire(file, () -> {});
    }

    /**
     * @param afterWrite run once the pid is written and before the file's identity is checked; a
     *     test changes the file there
     */
    static DirectoryLock acquire(final Path file, final Runnable afterWrite)
            throws IOException, LockedException {
        // A link planted at the lock's name would otherwise have its target overwritten with our
        // pid.
        final FileChannel channel =
                FileChannel.open(
                        file,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.READ,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS);
        try {
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (final OverlappingFileLockException ex) {
                // Held by this very process: another instance all the same.
                lock = null;
            }
            if (lock == null) {
                final String holder = holder(channel);
                throw new LockedException(
                        "Another instance holds "
                                + file
                                + (holder.isEmpty() ? "" : " (" + holder + ")"));
            }
            try {
                final byte[] written =
                        ("pid " + ProcessHandle.current().pid()).getBytes(StandardCharsets.UTF_8);
                channel.truncate(0);
                channel.write(ByteBuffer.wrap(written), 0);
                channel.force(true);
                afterWrite.run();
                return checked(file, channel, lock, written);
            } catch (final IOException | RuntimeException ex) {
                lock.release();
                throw ex;
            }
        } catch (final IOException | RuntimeException | LockedException ex) {
            channel.close();
            throw ex;
        }
    }

    /**
     * Who holds it, for the message: read through the channel already open rather than by name
     * again, and reduced to printable ASCII, because anybody who can write the directory can write
     * this file.
     */
    private static String holder(final FileChannel channel) throws IOException {
        final ByteBuffer buffer = ByteBuffer.allocate(MAX_HOLDER_BYTES);
        channel.read(buffer, 0);
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < buffer.position(); i++) {
            final byte b = buffer.get(i);
            sb.append(b >= 0x20 && b < 0x7f ? (char) b : '?');
        }
        return sb.toString().strip();
    }

    /**
     * Whether the lock's file is still the one locked. The lock is on the file, not on its name:
     * once the file is removed or replaced, a second instance locks a new one and both run.
     *
     * @throws IOException when the name no longer leads to the locked file
     */
    public void stillHeld() throws IOException {
        if (!key.equals(key(file))) {
            throw new IOException(
                    file + " was removed or replaced while held; another instance may now run");
        }
    }

    /**
     * The lock with the identity of the file at the name, accepted only once it is shown to be the
     * locked one: Java reads no identity from an open channel, so the name must hold exactly what
     * was written through it, and its identity must be the same before it is opened and after it is
     * read. Another instance writes its own pid, so its replacement is seen; a copy holding this
     * very pid line is not.
     *
     * @throws IOException when the file was removed or replaced since it was opened
     */
    private static DirectoryLock checked(
            final Path file, final FileChannel channel, final FileLock lock, final byte[] written)
            throws IOException {
        final @Nullable Object before = key(file);
        final FileChannel named;
        try {
            named = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        } catch (final NoSuchFileException ex) {
            throw replacedWhileLocking(file);
        }
        try {
            final byte[] found = content(named);
            if (before == null || !before.equals(key(file)) || !Arrays.equals(written, found)) {
                throw replacedWhileLocking(file);
            }
            return new DirectoryLock(file, channel, lock, named, before);
        } catch (final IOException | RuntimeException ex) {
            named.close();
            throw ex;
        }
    }

    private static IOException replacedWhileLocking(final Path file) {
        return new IOException(
                file
                        + " was removed or replaced while being locked; another instance may"
                        + " now run");
    }

    /** At most {@link #MAX_HOLDER_BYTES} of the file. */
    private static byte[] content(final FileChannel named) throws IOException {
        final ByteBuffer buffer = ByteBuffer.allocate(MAX_HOLDER_BYTES);
        int read = 0;
        while (read >= 0 && buffer.hasRemaining()) {
            read = named.read(buffer);
        }
        return Arrays.copyOf(buffer.array(), buffer.position());
    }

    private static @Nullable Object key(final Path file) throws IOException {
        try {
            return Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                    .fileKey();
        } catch (final NoSuchFileException ex) {
            return null;
        }
    }

    @Override
    public void close() throws IOException {
        try (channel;
                named) {
            lock.release();
        }
    }

    /** Another instance is running. */
    public static final class LockedException extends Exception {

        private static final long serialVersionUID = 1L;

        public LockedException(final String message) {
            super(message);
        }
    }
}
