package io.github.oqydhygf.pocket;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Replaces files in one step: the new content goes to a temporary file beside the target, which is
 * then moved over it, so a crash or full disk never leaves a half-written file behind.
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
     * Writes {@code path} through {@code content}, creating its directory if needed. The temporary
     * file is named {@code prefix…suffix}, so leftovers from a crash can be found and cleaned up,
     * and is removed when anything fails.
     */
    public static void write(
            Path path, String prefix, String suffix, IoConsumer<OutputStream> content)
            throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, prefix, suffix);
        try {
            try (OutputStream out = Files.newOutputStream(temporary)) {
                content.accept(out);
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
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // The move already succeeded or the write failed; a stray temporary file is
                // harmless and the callers that name theirs clean stale ones up.
            }
        }
    }
}
