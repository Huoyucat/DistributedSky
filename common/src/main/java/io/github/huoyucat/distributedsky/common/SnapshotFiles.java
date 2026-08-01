package io.github.huoyucat.distributedsky.common;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class SnapshotFiles {
    private SnapshotFiles() {
    }

    public static void copyTree(Path source, Path target) throws IOException, ProtocolException {
        if (!Files.exists(source)) {
            return;
        }
        try (var paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                SnapshotLayout.requireNoSymbolicLinks(source, path);
                Path relative = source.relativize(path);
                Path destination = target.resolve(relative).normalize();
                if (Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(destination);
                } else if (Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    AtomicFiles.copy(path, destination);
                } else {
                    throw new ProtocolException("Unsupported snapshot entry: " + path);
                }
            }
        }
    }

    public static Map<String, String> hashTree(Path root, List<String> exclusions) throws IOException {
        Map<String, String> hashes = new TreeMap<>();
        if (!Files.exists(root)) {
            return hashes;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                String relative = root.relativize(path).toString().replace('\\', '/');
                if (!exclusions.contains(relative)) {
                    hashes.put(relative, SnapshotHash.sha256(path));
                }
            }
        }
        return hashes;
    }
}
