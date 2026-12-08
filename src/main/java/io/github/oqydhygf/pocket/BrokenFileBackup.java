package io.github.oqydhygf.pocket;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Keeps one copy of each unreadable file version instead of a new copy on every load. */
public final class BrokenFileBackup {
    private BrokenFileBackup() {}

    public static void copy(Path path) throws IOException {
        String prefix = path.getFileName() + ".broken-";
        Path parent = path.toAbsolutePath().getParent();
        try (var siblings = Files.newDirectoryStream(parent, prefix + "*")) {
            for (Path sibling : siblings) {
                // A copy that cannot be compared is simply not a match.
                try {
                    if (Files.isRegularFile(sibling) && Files.mismatch(path, sibling) == -1) return;
                } catch (IOException ignored) {
                }
            }
        }
        long time = System.currentTimeMillis();
        for (int i = 0; ; i++) {
            Path target = path.resolveSibling(prefix + time + (i == 0 ? "" : "-" + i));
            try {
                Files.copy(path, target);
                return;
            } catch (FileAlreadyExistsException taken) {
                // Another backup took this name first; try the next one.
            }
        }
    }
}
