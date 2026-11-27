package com.sgd.tunnelbore;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.Dropper;
import org.bukkit.block.data.type.Switch;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class BoreSessionManager {

    public enum State {
        ARMED,      // Lever flipped on, player still in Overworld/portal area
        PRIMING,    // Player left via Nether portal or switched to Spectator; machine halted, carving paced
        READY,      // Carving finished in background; waiting for player to return to Overworld to drop items
        PAUSED      // Paused due to server shutdown / disconnect
    }

    public static class BoreSession {
        public final String id;
        public final Location dropperLoc;
        public final BlockFace forward;
        public final int rotationSteps;
        public final int initialItems;
        public final int totalPlannedBlocks;
        public int prePortalExplosions;
        public long remainingPrimingTicks;
        public State state;
        public int carvedCenterIndex;
        public TunnelCarver.ActiveCarveJob carveJob;
        public BukkitTask primingTickTask;
        public final List<TunnelCarver.PendingDrop> readyDrops = new ArrayList<>();

        public BoreSession(String id, Location dropperLoc, BlockFace forward, int initialItems,
                           int totalPlannedBlocks, long totalPrimingTicks) {
            this.id = id;
            this.dropperLoc = dropperLoc;
            this.forward = forward;
            this.rotationSteps = DirectionUtil.rotationSteps(forward);
            this.initialItems = initialItems;
            this.totalPlannedBlocks = totalPlannedBlocks;
            this.remainingPrimingTicks = totalPrimingTicks;
            this.state = State.ARMED;
            this.carvedCenterIndex = 0;
        }
    }

    private final TunnelBorePlugin plugin;
    private final Map<String, BoreSession> sessions = new HashMap<>();
    private final File saveFile;

    public BoreSessionManager(TunnelBorePlugin plugin) {
        this.plugin = plugin;
        this.saveFile = new File(plugin.getDataFolder(), "sessions.yml");
    }

    public String keyFor(Location loc) {
        return loc.getWorld().getName() + ":" + loc.getBlockX() + ":" + loc.getBlockY() + ":" + loc.getBlockZ();
    }

    public void startArmedSession(Location dropperLoc, BlockFace forward, int itemCount) {
        int blocksPerItem = plugin.getConfig().getInt("overworld-1d.blocks-per-item", 750);
        double minsPerItem = plugin.getConfig().getDouble("overworld-1d.priming-minutes-per-item", 10.0);
        int effectiveItems = Math.max(1, itemCount - 1);
        int plannedLength = effectiveItems * blocksPerItem;
        long totalTicks = Math.round(effectiveItems * minsPerItem * 60.0 * 20.0);

        String key = keyFor(dropperLoc);
        cancelSession(key);

        BoreSession session = new BoreSession(key, dropperLoc.clone(), forward, itemCount, plannedLength, totalTicks);
        sessions.put(key, session);
    }

    public BoreSession findArmedNear(Location loc, double radius) {
        double rSq = radius * radius;
        for (BoreSession s : sessions.values()) {
            if (s.state == State.ARMED
                    && s.dropperLoc.getWorld().equals(loc.getWorld())
                    && s.dropperLoc.distanceSquared(loc) <= rSq) {
                return s;
            }
        }
        return null;
    }

    public BoreSession findAnyArmedInWorld(World world) {
        for (BoreSession s : sessions.values()) {
            if (s.state == State.ARMED && s.dropperLoc.getWorld().equals(world)) {
                return s;
            }
        }
        return null;
    }

    public boolean isInsidePausedMachine(Location blockLoc) {
        Blueprint bp = plugin.getOverworld1DBlueprint();
        for (BoreSession s : sessions.values()) {
            if (s.state != State.PRIMING && s.state != State.PAUSED) {
                continue;
            }
            if (!s.dropperLoc.getWorld().equals(blockLoc.getWorld())) {
                continue;
            }
            int relX = blockLoc.getBlockX() - s.dropperLoc.getBlockX();
            int relY = blockLoc.getBlockY() - s.dropperLoc.getBlockY();
            int relZ = blockLoc.getBlockZ() - s.dropperLoc.getBlockZ();
            int invSteps = (4 - (s.rotationSteps & 3)) & 3;
            int cdx = DirectionUtil.rotateX(relX, relZ, invSteps);
            int cdz = DirectionUtil.rotateZ(relX, relZ, invSteps);
            if (cdx >= bp.boundingBox.minDx - 2 && cdx <= bp.boundingBox.maxDx + 2
                    && relY >= bp.boundingBox.minDy - 2 && relY <= bp.boundingBox.maxDy + 2
                    && cdz >= bp.boundingBox.minDz - 2 && cdz <= bp.boundingBox.maxDz + 2) {
                return true;
            }
        }
        return false;
    }

    /**
     * Stops the machine's redstone & TNT duping (flips lever OFF, removes stray TNT,
     * moves remaining dropper items to chest), and starts spread-out carving timed to
     * finish within 10 * (items - 1) minutes.
     */
    public void transitionToPriming(BoreSession session) {
        if (session.state != State.ARMED) {
            return;
        }
        session.state = State.PRIMING;
        plugin.getLogger().info("TunnelBore entering PRIMING for " + session.id
                + " (plannedLength=" + session.totalPlannedBlocks + ", prePortalExplosions=" + session.prePortalExplosions + ").");
        turnOffLeverAndClearTnt(session);
        moveDropperItemsToChest(session);
        schedulePrimingAndCarving(session);
        saveAll();
    }

    private void turnOffLeverAndClearTnt(BoreSession session) {
        Blueprint bp = plugin.getOverworld1DBlueprint();
        World world = session.dropperLoc.getWorld();

        // Flip lever back to powered=true (IDLE/LOCKED in Dark's 1D design) so the clock halts physically
        int lx = session.dropperLoc.getBlockX() + DirectionUtil.rotateX(bp.leverOffset.dx, bp.leverOffset.dz, session.rotationSteps);
        int ly = session.dropperLoc.getBlockY() + bp.leverOffset.dy;
        int lz = session.dropperLoc.getBlockZ() + DirectionUtil.rotateZ(bp.leverOffset.dx, bp.leverOffset.dz, session.rotationSteps);
        Block leverBlock = world.getBlockAt(lx, ly, lz);
        if (leverBlock.getType() == Material.LEVER && leverBlock.getBlockData() instanceof Switch lever) {
            lever.setPowered(true);
            leverBlock.setBlockData(lever, true);
        }

        // Remove any stray primed TNT entities inside the machine cuboid
        for (Entity entity : world.getNearbyEntities(session.dropperLoc, 16, 24, 16)) {
            if (entity instanceof TNTPrimed tnt && isInsidePausedMachine(tnt.getLocation())) {
                tnt.remove();
            }
        }
    }

    private void moveDropperItemsToChest(BoreSession session) {
        Block dropperBlock = session.dropperLoc.getBlock();
        if (!(dropperBlock.getState() instanceof Dropper dropper)) {
            return;
        }
        Inventory dropperInv = dropper.getInventory();
        Blueprint bp = plugin.getOverworld1DBlueprint();

        Inventory targetChestInv = null;
        for (Blueprint.Offset off : bp.outputChestOffsets) {
            int cx = session.dropperLoc.getBlockX() + DirectionUtil.rotateX(off.dx, off.dz, session.rotationSteps);
            int cy = session.dropperLoc.getBlockY() + off.dy;
            int cz = session.dropperLoc.getBlockZ() + DirectionUtil.rotateZ(off.dx, off.dz, session.rotationSteps);
            Block b = session.dropperLoc.getWorld().getBlockAt(cx, cy, cz);
            if (b.getState() instanceof Chest chest) {
                targetChestInv = chest.getInventory();
                break;
            }
        }

        if (targetChestInv != null) {
            for (int i = 0; i < dropperInv.getSize(); i++) {
                ItemStack stack = dropperInv.getItem(i);
                if (stack != null && !stack.getType().isAir()) {
                    targetChestInv.addItem(stack.clone());
                    dropperInv.setItem(i, null);
                }
            }
        }
    }

    private void schedulePrimingAndCarving(BoreSession session) {
        Blueprint bp = plugin.getOverworld1DBlueprint();
        double spacing = TunnelCarver.VANILLA_DETONATION_SPACING;
        int realTntEnd = plugin.getConfig().getInt("overworld-1d.real-tnt-end-blocks", 30);

        // 1 TNT per 0.931-block step (from vanilla tnt_explosions.csv)
        double prePortalBlocks = session.prePortalExplosions * spacing;
        int adjustedLength = Math.max(16, (int) Math.round(session.totalPlannedBlocks - prePortalBlocks));

        Location tunnelStart = computeTunnelStart(session, bp);

        List<TunnelCarver.BlastPoint> points = plugin.getTunnelCarver()
                .buildBlastPoints(tunnelStart, session.forward, adjustedLength, spacing, realTntEnd);

        int remainingBlasts = Math.max(1, points.size() - session.carvedCenterIndex);
        long windowTicks = Math.max(20L, (long) (session.remainingPrimingTicks * 0.90));

        // Spread carving across the 10-minute window so it finishes cleanly BEFORE the player returns
        long periodTicks = Math.max(2L, windowTicks / remainingBlasts);
        long totalCarveDuration = periodTicks * remainingBlasts;
        long startDelayTicks = Math.max(20L, session.remainingPrimingTicks - totalCarveDuration - 100L);

        plugin.getLogger().info("TunnelBore carving scheduled for " + session.id
                + ": start=" + formatLoc(tunnelStart) + ", forward=" + session.forward
                + ", length=" + adjustedLength + " blocks, blasts=" + remainingBlasts
                + ", delayTicks=" + startDelayTicks + ", periodTicks=" + periodTicks + ".");

        TunnelCarver.ActiveCarveJob job = new TunnelCarver.ActiveCarveJob(
                session.dropperLoc.getWorld(), points, session.carvedCenterIndex, true);
        session.carveJob = job;

        plugin.getTunnelCarver().startJob(job, startDelayTicks, periodTicks, 1, () -> {
            plugin.getLogger().info("TunnelBore carving complete for " + session.id + " (" + adjustedLength + " blocks).");
            session.readyDrops.addAll(job.flushAllSurvivingDrops());
            session.state = State.READY;
            // If player is already back in this world (e.g. spectator test), release drops immediately
            if (!session.dropperLoc.getWorld().getPlayers().isEmpty()) {
                releaseReadyDropsForWorld(session.dropperLoc.getWorld());
            }
        });

        session.primingTickTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (session.state != State.PRIMING) {
                return;
            }
            session.remainingPrimingTicks = Math.max(0L, session.remainingPrimingTicks - 20L);
            if (session.carveJob != null) {
                session.carvedCenterIndex = session.carveJob.getNextIndex();
            }
        }, 20L, 20L);
    }

    private static String formatLoc(Location loc) {
        return String.format("%.1f,%.1f,%.1f", loc.getX(), loc.getY(), loc.getZ());
    }

    /**
     * Releases deferred ground drops when the player returns to the Overworld so no items despawn during priming.
     */
    public void releaseReadyDropsForWorld(World world) {
        List<String> completedIds = new ArrayList<>();
        for (BoreSession s : sessions.values()) {
            if (s.state == State.READY && s.dropperLoc.getWorld().equals(world)) {
                plugin.getTunnelCarver().spawnPendingDrops(world, new ArrayList<>(s.readyDrops));
                s.readyDrops.clear();
                completedIds.add(s.id);
            }
        }
        for (String id : completedIds) {
            cancelSession(id);
        }
        if (!completedIds.isEmpty()) {
            saveAll();
        }
    }

    private Location computeTunnelStart(BoreSession session, Blueprint bp) {
        double expX = session.dropperLoc.getBlockX() + 0.5
                + DirectionUtil.rotateDoubleX(bp.expulsionOffset.dx + bp.centroidOffsetX, bp.expulsionOffset.dz, session.rotationSteps);
        double expY = session.dropperLoc.getBlockY() + 0.5 + bp.expulsionOffset.dy + bp.centroidOffsetY;
        double expZ = session.dropperLoc.getBlockZ() + 0.5
                + DirectionUtil.rotateDoubleZ(bp.expulsionOffset.dx + bp.centroidOffsetX, bp.expulsionOffset.dz, session.rotationSteps);
        return new Location(
                session.dropperLoc.getWorld(),
                expX + session.forward.getModX() * bp.tunnelStartDistance,
                expY,
                expZ + session.forward.getModZ() * bp.tunnelStartDistance
        );
    }

    public void pauseAllForDisconnectOrShutdown() {
        for (BoreSession s : sessions.values()) {
            if (s.state == State.PRIMING) {
                s.state = State.PAUSED;
                if (s.carveJob != null) {
                    s.carvedCenterIndex = s.carveJob.getNextIndex();
                    s.carveJob.cancel();
                }
                if (s.primingTickTask != null) {
                    s.primingTickTask.cancel();
                    s.primingTickTask = null;
                }
            }
        }
        saveAll();
    }

    public void resumePausedSessions() {
        for (BoreSession s : sessions.values()) {
            if (s.state == State.PAUSED && s.remainingPrimingTicks > 0) {
                s.state = State.PRIMING;
                schedulePrimingAndCarving(s);
            }
        }
    }

    public void cancelSession(String id) {
        BoreSession removed = sessions.remove(id);
        if (removed != null) {
            if (removed.carveJob != null) removed.carveJob.cancel();
            if (removed.primingTickTask != null) removed.primingTickTask.cancel();
        }
    }

    public void saveAll() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (BoreSession s : sessions.values()) {
            if (s.state == State.ARMED || s.state == State.READY) continue;
            String base = "sessions." + s.id.replace(":", "_");
            yaml.set(base + ".world", s.dropperLoc.getWorld().getName());
            yaml.set(base + ".x", s.dropperLoc.getBlockX());
            yaml.set(base + ".y", s.dropperLoc.getBlockY());
            yaml.set(base + ".z", s.dropperLoc.getBlockZ());
            yaml.set(base + ".forward", s.forward.name());
            yaml.set(base + ".initialItems", s.initialItems);
            yaml.set(base + ".totalPlannedBlocks", s.totalPlannedBlocks);
            yaml.set(base + ".prePortalExplosions", s.prePortalExplosions);
            yaml.set(base + ".remainingPrimingTicks", s.remainingPrimingTicks);
            yaml.set(base + ".carvedCenterIndex", s.carvedCenterIndex);
        }
        try {
            Files.createDirectories(plugin.getDataFolder().toPath());
            yaml.save(saveFile);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save sessions.yml: " + e.getMessage());
        }
    }

    public void loadSavedSessions() {
        if (!saveFile.exists()) return;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(saveFile);
        ConfigurationSection section = yaml.getConfigurationSection("sessions");
        if (section == null) return;
        for (String k : section.getKeys(false)) {
            String base = "sessions." + k;
            World w = Bukkit.getWorld(yaml.getString(base + ".world", ""));
            if (w == null) continue;
            Location loc = new Location(w, yaml.getInt(base + ".x"), yaml.getInt(base + ".y"), yaml.getInt(base + ".z"));
            BlockFace forward = BlockFace.valueOf(yaml.getString(base + ".forward", "SOUTH"));
            BoreSession s = new BoreSession(
                    keyFor(loc), loc, forward,
                    yaml.getInt(base + ".initialItems", 2),
                    yaml.getInt(base + ".totalPlannedBlocks", 750),
                    yaml.getLong(base + ".remainingPrimingTicks", 0L)
            );
            s.prePortalExplosions = yaml.getInt(base + ".prePortalExplosions", 0);
            s.carvedCenterIndex = yaml.getInt(base + ".carvedCenterIndex", 0);
            s.state = State.PAUSED;
            sessions.put(s.id, s);
        }
    }
}
