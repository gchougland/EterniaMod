package com.hexvane.eterniamod.housing.relocation;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Immutable, forced-to-disk snapshots. A failed or corrupted read never becomes an empty template. */
public final class SnapshotFiles {
    private final Path root;
    public SnapshotFiles(Path root) { this.root=root.toAbsolutePath().normalize(); }
    public record Saved(String reference,String sha256) {}
    public Saved write(String name,byte[] bytes) throws IOException {
        if(!name.matches("[A-Za-z0-9_.-]{1,180}")) throw new IOException("Invalid snapshot name");
        Files.createDirectories(root);
        Path target=resolve(name), temporary=root.resolve(name+".pending");
        if(Files.exists(target)) {
            if(!MessageDigest.isEqual(Files.readAllBytes(target),bytes)) throw new IOException("Immutable snapshot already exists with different contents");
            return new Saved(name,hash(bytes));
        }
        try(FileChannel channel=FileChannel.open(temporary,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)) {
            ByteBuffer buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining()) channel.write(buffer);channel.force(true);
        }
        Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE);
        Saved saved=new Saved(name,hash(bytes));read(saved);return saved;
    }
    /** Server startup only, before any restore can stage terrain. Published files have separate names. */
    void discardAbandonedStages() throws IOException {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return;
        try (var files = Files.newDirectoryStream(root, "restore-*.stage")) {
            for (Path path : files) {
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(path);
            }
        }
    }

    /** Force and verify a private file on the storage worker. The final name stays available
     * for a different image if the world changes before the restore commits. */
    public Staged stage(String name, byte[] bytes) throws IOException {
        if (!name.matches("[A-Za-z0-9_.-]{1,180}")) throw new IOException("Invalid snapshot name");
        Path target = resolve(name);
        Files.createDirectories(root);
        Path temporary = Files.createTempFile(root, "restore-", ".stage");
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Saved saved = new Saved(name, hash(bytes));
            read(new Saved(temporary.getFileName().toString(), saved.sha256()));
            return new Staged(temporary, target, saved);
        } catch (IOException | RuntimeException failure) {
            Files.deleteIfExists(temporary);
            throw failure;
        }
    }

    public final class Staged implements AutoCloseable {
        private final Path temporary;
        private final Path target;
        private final Saved saved;
        private boolean discardPublication;

        private Staged(Path temporary, Path target, Saved saved) {
            this.temporary = temporary;
            this.target = target;
            this.saved = saved;
        }

        /** Linking exposes the complete verified file at once and cannot overwrite a prior restore. */
        public Saved publish() throws IOException {
            try {
                Files.createLink(target, temporary);
            } catch (FileAlreadyExistsException existing) {
                read(saved);
            } catch (UnsupportedOperationException | FileSystemException unsupported) {
                // Some hosts do not support hard links. Preserve the ordinary verified write there.
                return write(saved.reference(), read(new Saved(temporary.getFileName().toString(), saved.sha256())));
            }
            return saved;
        }

        /** Only for private, attempt-specific names. A refused reservation releases its published copies. */
        Saved publishForAttempt() throws IOException {
            Saved result = publish();
            discardPublication = true;
            return result;
        }

        void retainPublication() { discardPublication = false; }

        @Override public void close() throws IOException {
            try {
                if (discardPublication) Files.deleteIfExists(target);
            } finally { Files.deleteIfExists(temporary); }
        }
    }

    public byte[] read(Saved saved) throws IOException {
        byte[] bytes=Files.readAllBytes(resolve(saved.reference()));
        if(!hash(bytes).equals(saved.sha256())) throw new IOException("Snapshot SHA-256 verification failed: "+saved.reference());
        return bytes;
    }
    /** The latest published file named {@code prefix…suffix}, or null. */
    Saved newest(String prefix, String suffix) throws IOException {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return null;
        Path latest = null;
        try (var files = Files.newDirectoryStream(root, path -> {
            String name = path.getFileName().toString();
            return name.startsWith(prefix) && name.endsWith(suffix);
        })) {
            for (Path path : files)
                if (latest == null || Files.getLastModifiedTime(path).compareTo(Files.getLastModifiedTime(latest)) > 0) latest = path;
        }
        return latest == null ? null : existing(latest.getFileName().toString());
    }
    Saved existing(String reference) throws IOException { return new Saved(reference, hash(Files.readAllBytes(resolve(reference)))); }
    public Path resolve(String reference) throws IOException {
        Path result=root.resolve(reference).normalize();
        if(!result.getParent().equals(root)||Files.isSymbolicLink(result)||Files.isSymbolicLink(root)) throw new IOException("Snapshot path escapes its directory");
        return result;
    }
    public static String hash(byte[] bytes) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
}
