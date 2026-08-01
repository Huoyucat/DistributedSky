package io.github.huoyucat.distributedsky.common;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.UUID;

public final class AtomicFiles {
    private AtomicFiles() {
    }

    public static void requireAtomicMove(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path source = temporarySibling(directory.resolve(".dsky-atomic-probe"));
        Path target = directory.resolve(".dsky-atomic-target-" + UUID.randomUUID());
        try {
            writeAndForce(source, new byte[]{1});
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            throw new IOException("File system does not support atomic move in " + directory, exception);
        } finally {
            Files.deleteIfExists(source);
            Files.deleteIfExists(target);
        }
    }

    public static void writeString(Path target, String value) throws IOException {
        Objects.requireNonNull(value, "value");
        writeBytes(target, value.getBytes(StandardCharsets.UTF_8));
    }

    public static void writeBytes(Path target, byte[] value) throws IOException {
        Path normalized = normalizeTarget(target);
        Files.createDirectories(normalized.getParent());
        Path temporary = temporarySibling(normalized);
        try {
            writeAndForce(temporary, value);
            moveReplace(temporary, normalized);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static void copy(Path source, Path target) throws IOException {
        Path normalized = normalizeTarget(target);
        Files.createDirectories(normalized.getParent());
        Path temporary = temporarySibling(normalized);
        try {
            Files.copy(source, temporary, StandardCopyOption.COPY_ATTRIBUTES);
            force(temporary);
            moveReplace(temporary, normalized);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static void createMarker(Path target, String contents) throws IOException {
        Path normalized = normalizeTarget(target);
        Files.createDirectories(normalized.getParent());
        if (Files.exists(normalized)) {
            throw new IOException("Marker already exists: " + normalized);
        }
        Path temporary = temporarySibling(normalized);
        try {
            writeAndForce(temporary, contents.getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(temporary, normalized, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                throw new IOException("Atomic marker creation is not supported for " + normalized, exception);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static void moveDirectory(Path source, Path target) throws IOException {
        Path normalizedTarget = normalizeTarget(target);
        if (Files.exists(normalizedTarget)) {
            throw new IOException("Refusing to replace existing directory: " + normalizedTarget);
        }
        try {
            Files.move(source, normalizedTarget, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            throw new IOException("Atomic directory move is not supported from "
                    + source + " to " + normalizedTarget, exception);
        }
    }

    public static void deleteTree(Path root) throws IOException {
        Path normalized = root.toAbsolutePath().normalize();
        if (normalized.getNameCount() < 3 || normalized.getParent() == null) {
            throw new IOException("Refusing to recursively delete broad path: " + normalized);
        }
        if (!Files.exists(normalized)) {
            return;
        }
        Files.walkFileTree(normalized, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException exception) throws IOException {
                if (exception != null) {
                    throw exception;
                }
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void moveReplace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException exception) {
            throw new IOException("Atomic replacement is not supported for " + target, exception);
        }
    }

    private static void writeAndForce(Path path, byte[] value) throws IOException {
        try (FileChannel channel = FileChannel.open(path,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(value);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
    }

    private static void force(Path path) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    private static Path normalizeTarget(Path target) throws IOException {
        Path normalized = target.toAbsolutePath().normalize();
        if (normalized.getParent() == null) {
            throw new IOException("Target has no parent: " + target);
        }
        return normalized;
    }

    private static Path temporarySibling(Path target) {
        return target.resolveSibling("." + target.getFileName() + ".tmp-" + UUID.randomUUID());
    }
}
