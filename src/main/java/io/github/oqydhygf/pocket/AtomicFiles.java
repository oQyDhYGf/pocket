package io.github.oqydhygf.pocket;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.jspecify.annotations.Nullable;

/**
 * Replaces files in one step: the new content goes to a temporary file beside the target, which is
 * then moved over it, so a crash or full disk never leaves a half-written file behind.
 *
 * <p>{@link #write} also forces the new content to disk before the move and the directory entry
 * after it, so a power cut leaves either the old file or the new one, never an empty or truncated
 * one, and the new one once it returns. Files written often, such as map tiles, use {@link
 * #writeContentSynced}, which skips the directory: a power cut may then undo the last replacement,
 * but still leaves a whole file. Data that can be rebuilt, such as the map's zoomed-out levels,
 * uses {@link #writeUnsynced}, which skips both (a power cut can then cost the file, but never a
 * process crash).
 */
public final class AtomicFiles {
    /** Writes content; anything it wraps around the stream must be closed (or finished) by it. */
    @FunctionalInterface
    public interface IoConsumer<T> {
        void accept(T value) throws IOException;
    }

    private AtomicFiles() {}

    /**
     * {@link #write(Path, String, String, IoConsumer)} with a temporary file named after the
     * target.
     */
    public static void write(Path path, IoConsumer<OutputStream> content) throws IOException {
        write(path, "." + path.getFileName() + "-", ".tmp", content);
    }

    /**
     * Writes {@code path} through {@code content}, creating its directory if needed, and makes the
     * result durable before returning. The temporary file is named {@code prefix…suffix}, so
     * leftovers from a crash can be found and cleaned up, and is removed when anything fails. A
     * file replaced keeps its permissions, and a new one gets those of any new file.
     */
    public static void write(
            Path path, String prefix, String suffix, IoConsumer<OutputStream> content)
            throws IOException {
        write(path, prefix, suffix, Sync.ALL, content);
    }

    /**
     * {@link #write(Path, String, String, IoConsumer)} without forcing the directory entry to disk:
     * after a power cut the target holds the old content or the new, both whole.
     */
    public static void writeContentSynced(
            Path path, String prefix, String suffix, IoConsumer<OutputStream> content)
            throws IOException {
        write(path, prefix, suffix, Sync.CONTENT, content);
    }

    /**
     * {@link #write(Path, String, String, IoConsumer)} without forcing anything to disk, for data
     * that is cheap to lose and rebuild, written often enough that the syncs would cost.
     */
    public static void writeUnsynced(
            Path path, String prefix, String suffix, IoConsumer<OutputStream> content)
            throws IOException {
        write(path, prefix, suffix, Sync.NONE, content);
    }

    private enum Sync {
        NONE,
        CONTENT,
        ALL
    }

    private static void write(
            Path path, String prefix, String suffix, Sync sync, IoConsumer<OutputStream> content)
            throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        // Kept so that replacing the file changes no one's access. Files.createTempFile would make
        // it its owner's alone.
        Set<PosixFilePermission> permissions = permissions(path);
        Path temporary = createTemporary(parent, prefix, suffix, permissions);
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                // Only once open: a target its owner may not write would refuse the opening.
                if (permissions != null) setPermissions(temporary, permissions);
                // Not closed here: the content closes its own streams, and with them this one,
                // which would close the channel before it could be forced.
                OutputStream out = new UnclosableOutput(Channels.newOutputStream(channel));
                content.accept(out);
                out.flush();
                if (sync != Sync.NONE) channel.force(true);
            }
            try {
                Files.move(
                        temporary,
                        path,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
            if (sync == Sync.ALL) syncDirectory(parent);
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // The move already succeeded or the write failed; a stray temporary file is
                // harmless and the callers that name theirs clean stale ones up.
            }
        }
    }

    /**
     * Creates an empty file named {@code prefix…suffix} in {@code parent}, which its owner may
     * write, with at most the given permissions, or those of any new file when there are none.
     */
    private static Path createTemporary(
            Path parent,
            String prefix,
            String suffix,
            @Nullable Set<PosixFilePermission> permissions)
            throws IOException {
        FileAttribute<?>[] attributes = new FileAttribute<?>[0];
        if (permissions != null) {
            Set<PosixFilePermission> writable = EnumSet.of(PosixFilePermission.OWNER_WRITE);
            writable.addAll(permissions);
            attributes = new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(writable)};
        }
        while (true) {
            long name = ThreadLocalRandom.current().nextLong();
            try {
                return Files.createFile(
                        parent.resolve(prefix + Long.toUnsignedString(name) + suffix), attributes);
            } catch (FileAlreadyExistsException taken) {
                // Another write's: try another name.
            }
        }
    }

    /** Gives a file exactly these permissions, which the umask may have narrowed at creation. */
    private static void setPermissions(Path file, Set<PosixFilePermission> permissions) {
        try {
            Files.setPosixFilePermissions(file, permissions);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best effort: the file is written all the same.
        }
    }

    /** The target's POSIX permissions, or null when it does not exist or the system has none. */
    private static @Nullable Set<PosixFilePermission> permissions(Path target) {
        try {
            return Files.getPosixFilePermissions(target);
        } catch (IOException | UnsupportedOperationException none) {
            return null;
        }
    }

    /**
     * Forces the directory entry of a renamed file to disk. Not every system can open a directory
     * (Windows cannot, and its renames need no such step), so failing to is not an error.
     */
    private static void syncDirectory(Path directory) {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Best effort: the file's own content is already on disk.
        }
    }

    /**
     * Deletes the temporary files named {@code prefix…suffix} in {@code folder} that last changed
     * longer than {@code age} ago, left by writes a crash interrupted. Newer ones are kept: another
     * game sharing the folder may still be writing them. Anything that fails is skipped.
     */
    public static void deleteStaleTemporaries(
            Path folder, String prefix, String suffix, Duration age) {
        long cutoff = System.currentTimeMillis() - age.toMillis();
        DirectoryStream.Filter<Path> named =
                path -> {
                    String name = path.getFileName().toString();
                    return name.length() > prefix.length() + suffix.length()
                            && name.startsWith(prefix)
                            && name.endsWith(suffix)
                            && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
                };
        try (DirectoryStream<Path> temporaries = Files.newDirectoryStream(folder, named)) {
            for (Path temporary : temporaries) {
                try {
                    if (Files.getLastModifiedTime(temporary).toMillis() < cutoff)
                        Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // Gone already, or not ours to delete.
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // No folder yet, or one that cannot be listed: nothing to clean.
        }
    }

    /** Passes writes through but ignores close, which the caller handles for the channel. */
    private static final class UnclosableOutput extends OutputStream {
        private final OutputStream out;

        UnclosableOutput(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.flush();
        }
    }
}
