package dev.pearlghostfix;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * UUIDs of pearls that are gone for good, kept in an append-only file.
 *
 * <p>Entries are written the moment a pearl is destroyed, because the bug only shows after the
 * server died without saving. The main thread hands the line to the operating system, which covers a
 * killed process; a background thread then forces it to the disk, which covers a power cut.
 *
 * <p>Each line is {@code <epoch millis> <P|S> <uuid>}.
 */
final class DestroyedPearls {
    /** A pearl thrown in this run has no stale copy left once its owner and chunk were saved again. */
    private static final Duration THIS_RUN_RETENTION = Duration.ofDays(1);

    private record Entry(long time, boolean previousRun) {}

    private final Map<UUID, Entry> entries = new HashMap<>();
    private final Path file;
    private final Duration previousRunRetention;
    private final Consumer<IOException> syncFailed;
    private final ExecutorService syncThread =
        Executors.newSingleThreadExecutor(Thread.ofPlatform().name("PearlGhostFix sync").daemon().factory());
    private final AtomicBoolean syncQueued = new AtomicBoolean();
    private FileChannel channel;

    DestroyedPearls(Path file, Duration previousRunRetention, Consumer<IOException> syncFailed) {
        this.file = file;
        this.previousRunRetention = previousRunRetention;
        this.syncFailed = syncFailed;
    }

    /**
     * @param afterCrash the last run did not shut down cleanly, so copies of any pearl it destroyed
     *                   may still be on disk; keep all of them for the long retention
     */
    void open(boolean afterCrash) throws IOException {
        if (Files.exists(file)) {
            for (String line : Files.readAllLines(file)) {
                String[] parts = line.split(" ");
                try {
                    entries.put(UUID.fromString(parts[2]),
                        new Entry(Long.parseLong(parts[0]), afterCrash || parts[1].equals("P")));
                } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException ignored) {
                    // A crash can cut the last line short.
                }
            }
        }
        prune();
        rewrite();
        channel = FileChannel.open(file, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
    }

    boolean contains(UUID pearl) {
        return entries.containsKey(pearl);
    }

    void add(UUID pearl, boolean previousRun) throws IOException {
        Entry entry = new Entry(System.currentTimeMillis(), previousRun);
        entries.put(pearl, entry);
        write(channel, format(pearl, entry));
        if (syncQueued.compareAndSet(false, true)) {
            syncThread.execute(this::sync);
        }
    }

    void prune() {
        long now = System.currentTimeMillis();
        entries.values().removeIf(entry ->
            now - entry.time > (entry.previousRun ? previousRunRetention : THIS_RUN_RETENTION).toMillis());
    }

    void close() throws IOException {
        syncThread.shutdown();
        try {
            syncThread.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (channel != null) {
            channel.close();
        }
    }

    private void sync() {
        syncQueued.set(false); // Before forcing, so a line written meanwhile queues another run.
        try {
            channel.force(false);
        } catch (IOException e) {
            syncFailed.accept(e);
        }
    }

    private void rewrite() throws IOException {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        StringBuilder lines = new StringBuilder();
        entries.forEach((pearl, entry) -> lines.append(format(pearl, entry)));
        try (FileChannel out = FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            write(out, lines.toString());
            out.force(true); // Otherwise a power cut after the move could leave an empty list.
        }
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void write(FileChannel channel, String text) throws IOException {
        ByteBuffer bytes = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
        while (bytes.hasRemaining()) {
            channel.write(bytes);
        }
    }

    private static String format(UUID pearl, Entry entry) {
        return entry.time + " " + (entry.previousRun ? "P" : "S") + " " + pearl + "\n";
    }
}
