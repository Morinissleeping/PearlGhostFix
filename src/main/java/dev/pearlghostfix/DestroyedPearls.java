package dev.pearlghostfix;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * UUIDs of pearls that are gone for good, kept in an append-only file.
 *
 * <p>Entries are written the moment a pearl is destroyed, because the bug only shows after the
 * server died without saving. Each line is {@code <epoch millis> <P|S> <uuid>}.
 */
final class DestroyedPearls {
    /** A pearl thrown in this run has no stale copy left once its owner and chunk were saved again. */
    private static final Duration THIS_RUN_RETENTION = Duration.ofDays(1);

    private record Entry(long time, boolean previousRun) {}

    private final Map<UUID, Entry> entries = new HashMap<>();
    private final Path file;
    private final Duration previousRunRetention;
    private BufferedWriter writer;

    DestroyedPearls(Path file, Duration previousRunRetention) {
        this.file = file;
        this.previousRunRetention = previousRunRetention;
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
        writer = Files.newBufferedWriter(file, StandardOpenOption.APPEND);
    }

    boolean contains(UUID pearl) {
        return entries.containsKey(pearl);
    }

    void add(UUID pearl, boolean previousRun) throws IOException {
        Entry entry = new Entry(System.currentTimeMillis(), previousRun);
        entries.put(pearl, entry);
        writer.write(format(pearl, entry));
        writer.flush();
    }

    void prune() {
        long now = System.currentTimeMillis();
        entries.values().removeIf(entry ->
            now - entry.time > (entry.previousRun ? previousRunRetention : THIS_RUN_RETENTION).toMillis());
    }

    void close() throws IOException {
        if (writer != null) {
            writer.close();
        }
    }

    private void rewrite() throws IOException {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try (BufferedWriter out = Files.newBufferedWriter(temp)) {
            for (Map.Entry<UUID, Entry> entry : entries.entrySet()) {
                out.write(format(entry.getKey(), entry.getValue()));
            }
        }
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String format(UUID pearl, Entry entry) {
        return entry.time + " " + (entry.previousRun ? "P" : "S") + " " + pearl + "\n";
    }
}
