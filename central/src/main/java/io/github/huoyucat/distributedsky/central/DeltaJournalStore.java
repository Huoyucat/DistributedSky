package io.github.huoyucat.distributedsky.central;

import io.github.huoyucat.distributedsky.common.AtomicFiles;
import io.github.huoyucat.distributedsky.common.DurableBatchManifest;
import io.github.huoyucat.distributedsky.common.DurableFrameRef;
import io.github.huoyucat.distributedsky.common.DurablePayloadRef;
import io.github.huoyucat.distributedsky.common.JsonCodec;
import io.github.huoyucat.distributedsky.common.ProtocolConstants;
import io.github.huoyucat.distributedsky.common.ProtocolException;
import io.github.huoyucat.distributedsky.common.SnapshotHash;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public final class DeltaJournalStore {

    private static final String HEAD_FILE_NAME = "HEAD.json";
    private static final String BATCHES_DIRECTORY = "batches";
    private static final String TMP_DIRECTORY = ".tmp";
    private static final String MANIFEST_FILE = "manifest.json";

    private static final Set<String> HEAD_FIELDS = Set.of(
            "protocolVersion", "worldId", "shardId", "baseSnapshotId",
            "durableRevision", "durableTick", "lastBatchId", "lastBatchHash",
            "batchCount", "journalBytes", "updatedAt"
    );

    private static final Set<String> MANIFEST_FIELDS = Set.of(
            "protocolVersion", "batchId", "worldId", "shardId", "baseSnapshotId",
            "baseRevision", "endRevision", "startTick", "endTick",
            "previousBatchHash", "frames", "createdAt", "manifestHash"
    );

    private final Path journalRoot;
    private final Path batchesDirectory;
    private final Path tmpDirectory;
    private final Path headFile;
    private final FaultInjector injector;

    public DeltaJournalStore(Path journalRoot) {
        this(journalRoot, new FaultInjector());
    }

    DeltaJournalStore(Path journalRoot, FaultInjector injector) {
        this.journalRoot = journalRoot.toAbsolutePath().normalize();
        this.batchesDirectory = this.journalRoot.resolve(BATCHES_DIRECTORY);
        this.tmpDirectory = this.journalRoot.resolve(TMP_DIRECTORY);
        this.headFile = this.journalRoot.resolve(HEAD_FILE_NAME);
        this.injector = Objects.requireNonNull(injector, "injector");
    }

    public JournalHead initialize(JournalHead genesis) throws IOException, ProtocolException {
        Objects.requireNonNull(genesis, "genesis");
        AtomicFiles.requireAtomicMove(journalRoot);
        Files.createDirectories(batchesDirectory);
        AtomicFiles.requireAtomicMove(batchesDirectory);
        Files.createDirectories(tmpDirectory);
        if (Files.exists(headFile)) {
            JournalHead existing = loadHead();
            if (!existing.worldId().equals(genesis.worldId())) {
                throw new ProtocolException(
                        "HEAD worldId mismatch: expected " + genesis.worldId()
                                + " but was " + existing.worldId());
            }
            if (!existing.shardId().equals(genesis.shardId())) {
                throw new ProtocolException(
                        "HEAD shardId mismatch: expected " + genesis.shardId()
                                + " but was " + existing.shardId());
            }
            if (!existing.baseSnapshotId().equals(genesis.baseSnapshotId())) {
                throw new ProtocolException(
                        "HEAD baseSnapshotId mismatch: expected " + genesis.baseSnapshotId()
                                + " but was " + existing.baseSnapshotId());
            }
            return existing;
        }
        writeHead(genesis);
        return genesis;
    }

    public JournalHead loadHead() throws IOException, ProtocolException {
        if (!Files.isRegularFile(headFile, LinkOption.NOFOLLOW_LINKS)) {
            throw new ProtocolException("HEAD.json missing or not a regular file: " + headFile);
        }
        requireNoSymlinks(journalRoot, headFile);
        return JsonCodec.readStrict(headFile, JournalHead.class, HEAD_FIELDS);
    }

    public JournalHead publish(JournalHead expected, DurableBatchManifest manifest,
                                Map<String, byte[]> files, Instant now)
            throws IOException, ProtocolException {
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(files, "files");
        Objects.requireNonNull(now, "now");

        manifest.verifyHash();
        requireManifestMatchesExpected(expected, manifest);

        JournalHead current = loadHead();

        if (current.lastBatchId() != null
                && current.lastBatchId().equals(manifest.batchId())
                && current.lastBatchHash().equals(manifest.manifestHash())) {
            LoadedBatch loaded = verifyBatchDirectory(
                    batchesDirectory.resolve(manifest.batchId().toString()));
            if (!loaded.manifest().equals(manifest)) {
                throw new ProtocolException(
                        "HEAD references a batch whose manifest differs from the retry");
            }
            return current;
        }

        if (!expected.equals(current)) {
            throw new ProtocolException(
                    "expected head does not match current HEAD: expected " + expected
                            + " but current is " + current);
        }

        Path batchDir = batchesDirectory.resolve(manifest.batchId().toString());
        if (Files.exists(batchDir)) {
            LoadedBatch loaded = verifyBatchDirectory(batchDir);
            if (!loaded.manifest().manifestHash().equals(manifest.manifestHash())) {
                throw new ProtocolException(
                        "batchId already published with different manifest: " + manifest.batchId());
            }
            JournalHead next = expected.advance(manifest, loaded.bytes(), now);
            writeHead(next);
            return next;
        }

        validateFileMap(manifest, files);

        Path staging = tmpDirectory.resolve(manifest.batchId().toString() + "-" + UUID.randomUUID());
        Files.createDirectories(staging);
        try {
            for (DurableFrameRef frame : manifest.frames()) {
                writeAndForce(resolveWithin(staging, frame.metadataPath()),
                        files.get(frame.metadataPath()));
                for (DurablePayloadRef ref : frame.worldPayloads()) {
                    writeAndForce(resolveWithin(staging, ref.relativePath()),
                            files.get(ref.relativePath()));
                }
                for (DurablePayloadRef ref : frame.playerPayloads()) {
                    writeAndForce(resolveWithin(staging, ref.relativePath()),
                            files.get(ref.relativePath()));
                }
            }
            JsonCodec.write(staging.resolve(MANIFEST_FILE), manifest);
            forceTree(staging);

            injector.trigger(PublishPhase.BEFORE_BATCH_MOVE);
            AtomicFiles.moveDirectory(staging, batchDir);
            forceDir(batchesDirectory);
            forceDir(batchDir);
            injector.trigger(PublishPhase.AFTER_BATCH_MOVE);

            long publishedBytes = computeDirectoryBytes(batchDir);
            JournalHead next = expected.advance(manifest, publishedBytes, now);

            injector.trigger(PublishPhase.BEFORE_HEAD_REPLACE);
            writeHead(next);
            injector.trigger(PublishPhase.AFTER_HEAD_REPLACE);
            return next;
        } finally {
            if (Files.exists(staging)) {
                AtomicFiles.deleteTree(staging);
            }
        }
    }

    public List<LoadedBatch> loadChain(JournalHead head) throws IOException, ProtocolException {
        Objects.requireNonNull(head, "head");
        if (head.batchCount() == 0L) {
            return List.of();
        }

        Map<String, LoadedBatch> byHash = scanBatches();
        List<LoadedBatch> chain = new ArrayList<>();
        Set<String> seenHash = new HashSet<>();
        Set<UUID> seenBatchId = new HashSet<>();
        String currentHash = head.lastBatchHash();
        UUID expectedBatchId = head.lastBatchId();

        while (!currentHash.equals(ProtocolConstants.ABSENT_HASH)) {
            LoadedBatch loaded = byHash.get(currentHash);
            if (loaded == null) {
                throw new ProtocolException("missing batch for hash " + currentHash);
            }
            if (!seenHash.add(currentHash)) {
                throw new ProtocolException("duplicate hash in chain: " + currentHash);
            }
            if (!seenBatchId.add(loaded.manifest().batchId())) {
                throw new ProtocolException(
                        "duplicate batchId in chain: " + loaded.manifest().batchId());
            }
            if (expectedBatchId != null
                    && !expectedBatchId.equals(loaded.manifest().batchId())) {
                throw new ProtocolException(
                        "lastBatchId mismatch: expected " + expectedBatchId
                                + " but batch has " + loaded.manifest().batchId());
            }
            if (!loaded.manifest().worldId().equals(head.worldId())) {
                throw new ProtocolException(
                        "worldId mismatch in batch " + loaded.manifest().batchId());
            }
            if (!loaded.manifest().shardId().equals(head.shardId())) {
                throw new ProtocolException(
                        "shardId mismatch in batch " + loaded.manifest().batchId());
            }
            if (!loaded.manifest().baseSnapshotId().equals(head.baseSnapshotId())) {
                throw new ProtocolException(
                        "baseSnapshotId mismatch in batch " + loaded.manifest().batchId());
            }
            chain.add(loaded);
            expectedBatchId = null;
            currentHash = loaded.manifest().previousBatchHash();
        }

        if (chain.size() != head.batchCount()) {
            throw new ProtocolException(
                    "batchCount mismatch: expected " + head.batchCount()
                            + " but chain has " + chain.size());
        }

        Collections.reverse(chain);

        LoadedBatch newest = chain.get(chain.size() - 1);
        if (!newest.manifest().manifestHash().equals(head.lastBatchHash())) {
            throw new ProtocolException("lastBatchHash mismatch");
        }
        if (!newest.manifest().batchId().equals(head.lastBatchId())) {
            throw new ProtocolException("lastBatchId mismatch");
        }
        if (newest.manifest().endRevision() != head.durableRevision()) {
            throw new ProtocolException(
                    "durableRevision mismatch: expected " + head.durableRevision()
                            + " but batch ends at " + newest.manifest().endRevision());
        }
        if (newest.manifest().endTick() != head.durableTick()) {
            throw new ProtocolException(
                    "durableTick mismatch: expected " + head.durableTick()
                            + " but batch ends at " + newest.manifest().endTick());
        }

        for (int i = 1; i < chain.size(); i++) {
            LoadedBatch older = chain.get(i - 1);
            LoadedBatch newer = chain.get(i);
            if (older.manifest().endRevision() != newer.manifest().baseRevision()) {
                throw new ProtocolException(
                        "revision discontinuous at batch " + newer.manifest().batchId());
            }
            if (older.manifest().endTick() != newer.manifest().startTick()) {
                throw new ProtocolException(
                        "tick discontinuous at batch " + newer.manifest().batchId());
            }
            if (!older.manifest().manifestHash().equals(newer.manifest().previousBatchHash())) {
                throw new ProtocolException(
                        "hash chain discontinuous at batch " + newer.manifest().batchId());
            }
        }

        LoadedBatch oldest = chain.get(0);
        if (!oldest.manifest().previousBatchHash().equals(ProtocolConstants.ABSENT_HASH)) {
            throw new ProtocolException(
                    "oldest batch is not anchored to ABSENT_HASH: "
                            + oldest.manifest().batchId());
        }

        long sum = 0L;
        for (LoadedBatch loaded : chain) {
            sum = Math.addExact(sum, loaded.bytes());
        }
        if (sum != head.journalBytes()) {
            throw new ProtocolException(
                    "journalBytes mismatch: expected " + head.journalBytes()
                            + " but chain sums to " + sum);
        }

        return chain;
    }

    private void requireManifestMatchesExpected(JournalHead expected, DurableBatchManifest manifest)
            throws ProtocolException {
        if (!manifest.worldId().equals(expected.worldId())) {
            throw new ProtocolException("manifest worldId does not match expected head");
        }
        if (!manifest.shardId().equals(expected.shardId())) {
            throw new ProtocolException("manifest shardId does not match expected head");
        }
        if (!manifest.baseSnapshotId().equals(expected.baseSnapshotId())) {
            throw new ProtocolException("manifest baseSnapshotId does not match expected head");
        }
        if (manifest.baseRevision() != expected.durableRevision()) {
            throw new ProtocolException(
                    "manifest baseRevision " + manifest.baseRevision()
                            + " does not match expected " + expected.durableRevision());
        }
        if (manifest.startTick() != expected.durableTick()) {
            throw new ProtocolException(
                    "manifest startTick " + manifest.startTick()
                            + " does not match expected " + expected.durableTick());
        }
        if (!manifest.previousBatchHash().equals(expected.lastBatchHash())) {
            throw new ProtocolException(
                    "manifest previousBatchHash does not match expected lastBatchHash");
        }
    }

    private void validateFileMap(DurableBatchManifest manifest, Map<String, byte[]> files)
            throws ProtocolException {
        Set<String> expected = new HashSet<>();
        for (DurableFrameRef frame : manifest.frames()) {
            reservePath(frame.metadataPath(), expected);
            for (DurablePayloadRef ref : frame.worldPayloads()) {
                reservePath(ref.relativePath(), expected);
            }
            for (DurablePayloadRef ref : frame.playerPayloads()) {
                reservePath(ref.relativePath(), expected);
            }
        }
        if (!files.keySet().equals(expected)) {
            throw new ProtocolException(
                    "files keys do not match manifest paths: expected " + expected
                            + " but got " + files.keySet());
        }
        for (DurableFrameRef frame : manifest.frames()) {
            checkBytes(files.get(frame.metadataPath()),
                    frame.metadataHash(), frame.metadataLength(), frame.metadataPath());
            for (DurablePayloadRef ref : frame.worldPayloads()) {
                checkBytes(files.get(ref.relativePath()),
                        ref.payloadHash(), ref.payloadLength(), ref.relativePath());
            }
            for (DurablePayloadRef ref : frame.playerPayloads()) {
                checkBytes(files.get(ref.relativePath()),
                        ref.payloadHash(), ref.payloadLength(), ref.relativePath());
            }
        }
    }

    private static void reservePath(String relative, Set<String> expected) throws ProtocolException {
        if (relative.equals(MANIFEST_FILE)) {
            throw new ProtocolException(
                    "manifest paths must not collide with reserved file: " + MANIFEST_FILE);
        }
        if (!expected.add(relative)) {
            throw new ProtocolException("duplicate path in manifest: " + relative);
        }
    }

    private static void checkBytes(byte[] data, String hash, long length, String path)
            throws ProtocolException {
        if (data == null) {
            throw new ProtocolException("missing file content: " + path);
        }
        if (data.length != length) {
            throw new ProtocolException(
                    "length mismatch for " + path + ": expected " + length
                            + " but was " + data.length);
        }
        String actual = SnapshotHash.sha256(data);
        if (!actual.equals(hash)) {
            throw new ProtocolException(
                    "hash mismatch for " + path + ": expected " + hash + " but was " + actual);
        }
    }

    private LoadedBatch verifyBatchDirectory(Path batchDir)
            throws IOException, ProtocolException {
        Path manifestFile = batchDir.resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(manifestFile, LinkOption.NOFOLLOW_LINKS)) {
            throw new ProtocolException("manifest.json missing in batch: " + batchDir);
        }
        requireNoSymlinks(batchDir, manifestFile);
        DurableBatchManifest manifest = JsonCodec.readStrict(
                manifestFile, DurableBatchManifest.class, MANIFEST_FIELDS);
        manifest.verifyHash();
        verifyFiles(batchDir, manifest);
        long bytes = computeDirectoryBytes(batchDir);
        return new LoadedBatch(manifest, batchDir.toAbsolutePath().normalize(), bytes);
    }

    private void verifyFiles(Path batchDir, DurableBatchManifest manifest)
            throws IOException, ProtocolException {
        Set<String> expected = new HashSet<>();
        for (DurableFrameRef frame : manifest.frames()) {
            expected.add(frame.metadataPath());
            for (DurablePayloadRef ref : frame.worldPayloads()) {
                expected.add(ref.relativePath());
            }
            for (DurablePayloadRef ref : frame.playerPayloads()) {
                expected.add(ref.relativePath());
            }
        }
        Path normalizedRoot = batchDir.toAbsolutePath().normalize();
        for (DurableFrameRef frame : manifest.frames()) {
            verifyOneFile(normalizedRoot, frame.metadataPath(),
                    frame.metadataHash(), frame.metadataLength());
            for (DurablePayloadRef ref : frame.worldPayloads()) {
                verifyOneFile(normalizedRoot, ref.relativePath(),
                        ref.payloadHash(), ref.payloadLength());
            }
            for (DurablePayloadRef ref : frame.playerPayloads()) {
                verifyOneFile(normalizedRoot, ref.relativePath(),
                        ref.payloadHash(), ref.payloadLength());
            }
        }
        try (var stream = Files.walk(batchDir)) {
            List<Path> entries = stream.toList();
            for (Path entry : entries) {
                if (Files.isSymbolicLink(entry)) {
                    throw new ProtocolException(
                            "symbolic links are forbidden in a batch directory: " + entry);
                }
            }
            for (Path entry : entries) {
                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                Path relative = normalizedRoot.relativize(entry.toAbsolutePath().normalize());
                String relativePath = relative.toString().replace('\\', '/');
                if (relativePath.equals(MANIFEST_FILE)) {
                    continue;
                }
                if (!expected.contains(relativePath)) {
                    throw new ProtocolException("unknown file in batch: " + relativePath);
                }
            }
        }
    }

    private static void verifyOneFile(Path root, String relative, String hash, long length)
            throws IOException, ProtocolException {
        Path resolved = resolveWithin(root, relative);
        requireNoSymlinks(root, resolved);
        if (!Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) {
            throw new ProtocolException("missing batch file: " + relative + " at " + resolved);
        }
        long size = Files.size(resolved);
        if (size != length) {
            throw new ProtocolException(
                    "length mismatch for " + relative + ": expected " + length
                            + " but was " + size);
        }
        String actual = SnapshotHash.sha256(resolved);
        if (!actual.equals(hash)) {
            throw new ProtocolException(
                    "hash mismatch for " + relative + ": expected " + hash + " but was " + actual);
        }
    }

    private Map<String, LoadedBatch> scanBatches() throws IOException, ProtocolException {
        Map<String, LoadedBatch> byHash = new HashMap<>();
        if (!Files.isDirectory(batchesDirectory)) {
            return byHash;
        }
        try (var entries = Files.newDirectoryStream(batchesDirectory)) {
            for (Path entry : entries) {
                if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String name = entry.getFileName().toString();
                try {
                    UUID.fromString(name);
                } catch (IllegalArgumentException notABatchId) {
                    continue;
                }
                Path manifestFile = entry.resolve(MANIFEST_FILE);
                if (!Files.isRegularFile(manifestFile, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                LoadedBatch loaded;
                try {
                    loaded = verifyBatchDirectory(entry);
                } catch (ProtocolException orphan) {
                    continue;
                }
                if (byHash.put(loaded.manifest().manifestHash(), loaded) != null) {
                    throw new ProtocolException(
                            "duplicate batch manifest hash: "
                                    + loaded.manifest().manifestHash());
                }
            }
        }
        return byHash;
    }

    private static Path resolveWithin(Path root, String relative) throws ProtocolException {
        Path candidate = Path.of(relative);
        if (candidate.isAbsolute()) {
            throw new ProtocolException("absolute path is forbidden: " + relative);
        }
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path resolved = normalizedRoot.resolve(candidate).normalize();
        if (!resolved.startsWith(normalizedRoot)) {
            throw new ProtocolException("path escapes its root: " + relative);
        }
        return resolved;
    }

    private static void requireNoSymlinks(Path root, Path file)
            throws IOException, ProtocolException {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path cursor = file.toAbsolutePath().normalize();
        if (!cursor.startsWith(normalizedRoot)) {
            throw new ProtocolException("path escapes root: " + file);
        }
        while (cursor != null && cursor.startsWith(normalizedRoot)) {
            if (Files.isSymbolicLink(cursor)) {
                throw new ProtocolException("symbolic links are forbidden: " + cursor);
            }
            if (cursor.equals(normalizedRoot)) {
                break;
            }
            cursor = cursor.getParent();
        }
    }

    private static long computeDirectoryBytes(Path directory) throws IOException {
        long total = 0L;
        try (var stream = Files.walk(directory)) {
            for (Path entry : stream.toList()) {
                if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    total = Math.addExact(total, Files.size(entry));
                }
            }
        }
        return total;
    }

    private static void writeAndForce(Path target, byte[] data) throws IOException {
        Files.createDirectories(target.getParent());
        try (FileChannel channel = FileChannel.open(target,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(data);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
    }

    private static void forceTree(Path root) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                    throws IOException {
                forceRegular(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException exception)
                    throws IOException {
                if (exception != null) {
                    throw exception;
                }
                forceDir(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void forceRegular(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    private static void forceDir(Path directory) throws IOException {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }

    private void writeHead(JournalHead head) throws IOException {
        JsonCodec.write(headFile, head);
        forceDir(journalRoot);
    }

    public enum PublishPhase {
        BEFORE_BATCH_MOVE,
        AFTER_BATCH_MOVE,
        BEFORE_HEAD_REPLACE,
        AFTER_HEAD_REPLACE
    }

    public static final class FaultInjector {
        private final PublishPhase failPhase;

        public FaultInjector() {
            this(null);
        }

        FaultInjector(PublishPhase failPhase) {
            this.failPhase = failPhase;
        }

        void trigger(PublishPhase phase) throws IOException {
            if (failPhase == phase) {
                throw new IOException("injected fault at " + phase);
            }
        }
    }

    public record LoadedBatch(DurableBatchManifest manifest, Path directory, long bytes) {
    }
}
