package dev.pearlghostfix;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Entity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Fixes MC-306936.
 *
 * <p>A thrown pearl is saved in its owner's player data and in its chunk. If the server dies while
 * both copies are on disk, they come back independently: destroying one leaves the other to respawn
 * later. A pearl keeps its UUID in both copies, so this plugin remembers the UUID of every
 * destroyed pearl and refuses to let any stale copy back into the world.
 */
public final class PearlGhostFix extends JavaPlugin implements Listener {
    private static final long HOUR_IN_TICKS = 20L * 60 * 60;
    private static final String LIST_FILE = "destroyed-pearls.txt";
    private static final String MARKER_FILE = "running";

    private DestroyedPearls destroyed;
    /** Live pearls that were read from disk rather than thrown since the plugin was enabled. */
    private final Set<UUID> fromDisk = new HashSet<>();
    /** Set while this plugin removes a stale copy, which must not count as destroying the pearl. */
    private boolean removingCopy;
    private Path runningMarker;
    private boolean logBlocked;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        logBlocked = getConfig().getBoolean("log-blocked", true);
        Path folder = worldRoot().resolve("pearlghostfix");
        runningMarker = folder.resolve(MARKER_FILE);
        destroyed = new DestroyedPearls(folder.resolve(LIST_FILE),
            Duration.ofDays(Math.max(1, getConfig().getInt("retention-days", 365))),
            e -> getLogger().log(Level.WARNING, "Cannot force the destroyed pearl list to disk", e));
        try {
            Files.createDirectories(folder);
            moveFromPluginFolder(folder);
            boolean afterCrash = Files.exists(runningMarker);
            destroyed.open(afterCrash);
            if (!afterCrash) {
                Files.createFile(runningMarker);
            }
        } catch (IOException e) {
            getLogger().log(Level.SEVERE, "Cannot open the destroyed pearl list, disabling", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, destroyed::prune, HOUR_IN_TICKS, HOUR_IN_TICKS);

        // Spawn and force-loaded chunks are loaded before plugins are enabled.
        for (World world : Bukkit.getWorlds()) {
            world.getEntitiesByClass(EnderPearl.class).forEach(this::checkChunkCopy);
        }
    }

    @Override
    public void onDisable() {
        try {
            destroyed.close();
            if (Bukkit.isStopping()) {
                Files.deleteIfExists(runningMarker);
            }
        } catch (IOException e) {
            getLogger().log(Level.WARNING, "Cannot close the destroyed pearl list", e);
        }
    }

    /**
     * The main world's top folder, which also holds the player data. The list lives there so that
     * restoring a world backup also restores the list that belongs to it. World#getWorldFolder is
     * no use here: since 26.x it can point at the overworld's own subfolder.
     */
    private static Path worldRoot() {
        return Bukkit.getWorldContainer().toPath().resolve(Bukkit.getWorlds().getFirst().getName());
    }

    /** Version 1.0.0 kept its files in the plugin folder. */
    private void moveFromPluginFolder(Path folder) throws IOException {
        for (String name : new String[] {LIST_FILE, MARKER_FILE}) {
            Path old = getDataFolder().toPath().resolve(name);
            if (Files.exists(old)) {
                Files.move(old, folder.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent event) {
        // isDead: the event fires again if something removes an already removed entity.
        if (removingCopy || !(event.getEntity() instanceof EnderPearl pearl) || pearl.isDead()) {
            return;
        }
        boolean previousRun = fromDisk.remove(pearl.getUniqueId());
        switch (event.getCause()) {
            case UNLOAD, PLAYER_QUIT -> { } // Saved, not destroyed.
            default -> {
                try {
                    destroyed.add(pearl.getUniqueId(), previousRun);
                } catch (IOException e) {
                    getLogger().log(Level.WARNING, "Cannot record destroyed pearl " + pearl.getUniqueId(), e);
                }
            }
        }
    }

    /** Chunk copies. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) {
            if (entity instanceof EnderPearl pearl) {
                checkChunkCopy(pearl);
            }
        }
    }

    /** Player data copies: the server fires this for them on login, as well as for new throws. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onLaunch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof EnderPearl pearl)) {
            return;
        }
        if (isStale(pearl, "player data")) {
            event.setCancelled(true);
        } else if (pearl.getTicksLived() > 0) {
            fromDisk.add(pearl.getUniqueId());
        }
    }

    private void checkChunkCopy(EnderPearl pearl) {
        if (isStale(pearl, "chunk")) {
            removingCopy = true;
            try {
                pearl.remove();
            } finally {
                removingCopy = false;
            }
        } else {
            fromDisk.add(pearl.getUniqueId());
        }
    }

    private boolean isStale(EnderPearl pearl, String source) {
        UUID id = pearl.getUniqueId();
        String reason;
        if (destroyed.contains(id)) {
            reason = "it was already destroyed";
        } else if (hasLiveTwin(pearl)) {
            reason = "the same pearl is already in the world";
        } else {
            return false;
        }
        if (logBlocked) {
            getLogger().info("Blocked ender pearl " + id + " of " + pearl.getOwnerUniqueId()
                + " from " + source + ": " + reason);
        }
        return true;
    }

    /** The server only rejects duplicate UUIDs within one world, so look in all of them. */
    private static boolean hasLiveTwin(EnderPearl pearl) {
        for (World world : Bukkit.getWorlds()) {
            Entity other = world.getEntity(pearl.getUniqueId());
            if (other != null && other.getEntityId() != pearl.getEntityId()) {
                return true;
            }
        }
        return false;
    }
}
