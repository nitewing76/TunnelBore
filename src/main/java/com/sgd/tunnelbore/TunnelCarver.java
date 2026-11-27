package com.sgd.tunnelbore;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Exact Vanilla-Measured Tunnel Carver:
 * - Fires 1 TNT blast every 0.931 blocks along the exact aligned detonation axis,
 *   progressing from the FAR END back toward the machine (matching tnt_explosions.csv).
 * - Uses real TNTPrimed entities for the final 30 blocks so the end-cap is 100% vanilla,
 *   then seamlessly continues with Option 2 vanilla 16x16x16 raycasting back to the machine.
 * - Triggers physics updates next to water, lava, or gravity blocks and holds 3x3 plugin
 *   chunk tickets for 25s (500 ticks) so fluids finish flowing before chunks unload.
 */
public class TunnelCarver {

    public static final double VANILLA_DETONATION_SPACING = 0.931;
    private static final double[][] VANILLA_RAYS;
    private static final BlockFace[] CARDINAL_6 = {
            BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
    };
    private static final long FLUID_TICKET_HOLD_TICKS = 500L; // 25s for Overworld lava/water flow
    private static final long BASE_TICKET_HOLD_TICKS = 60L;   // 3s for dry chunks

    static {
        List<double[]> rays = new ArrayList<>(1352);
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    if (x == 0 || x == 15 || y == 0 || y == 15 || z == 0 || z == 15) {
                        double dx = (x / 15.0) * 2.0 - 1.0;
                        double dy = (y / 15.0) * 2.0 - 1.0;
                        double dz = (z / 15.0) * 2.0 - 1.0;
                        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                        rays.add(new double[]{(dx / len) * 0.3, (dy / len) * 0.3, (dz / len) * 0.3});
                    }
                }
            }
        }
        VANILLA_RAYS = rays.toArray(new double[0][]);
    }

    public record BlastPoint(double x, double y, double z, boolean useRealTnt) {}

    public record PendingDrop(double x, double y, double z, ItemStack stack) {}

    private record ChunkKey(String worldName, int cx, int cz) {}

    public static class ActiveCarveJob {
        private final World world;
        private final List<BlastPoint> points; // Ordered: far end -> machine
        private int nextIndex;
        private final boolean deferDrops;
        private final Deque<List<PendingDrop>> recentDropBatches = new ArrayDeque<>();
        private final List<PendingDrop> survivingDrops = new ArrayList<>();
        private BukkitTask task;
        private final Random random = new Random();

        public ActiveCarveJob(World world, List<BlastPoint> points, int startIndex, boolean deferDrops) {
            this.world = world;
            this.points = points;
            this.nextIndex = startIndex;
            this.deferDrops = deferDrops;
        }

        public boolean isFinished() {
            return nextIndex >= points.size();
        }

        public int getNextIndex() {
            return nextIndex;
        }

        public List<PendingDrop> flushAllSurvivingDrops() {
            while (!recentDropBatches.isEmpty()) {
                survivingDrops.addAll(recentDropBatches.removeFirst());
            }
            List<PendingDrop> out = new ArrayList<>(survivingDrops);
            survivingDrops.clear();
            return out;
        }

        public void cancel() {
            if (task != null) {
                task.cancel();
                task = null;
            }
        }

        public void setTask(BukkitTask task) {
            this.task = task;
        }
    }

    private final TunnelBorePlugin plugin;
    private final Map<ChunkKey, BukkitTask> ticketReleaseTasks = new HashMap<>();

    public TunnelCarver(TunnelBorePlugin plugin) {
        this.plugin = plugin;
    }

    private void holdChunkTicket(World world, int cx, int cz, long holdTicks) {
        if (!world.isChunkLoaded(cx, cz)) {
            world.getChunkAt(cx, cz);
        }
        world.addPluginChunkTicket(cx, cz, plugin);

        ChunkKey key = new ChunkKey(world.getName(), cx, cz);
        BukkitTask prev = ticketReleaseTasks.remove(key);
        if (prev != null) {
            prev.cancel();
        }
        BukkitTask release = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            ticketReleaseTasks.remove(key);
            world.removePluginChunkTicket(cx, cz, plugin);
        }, holdTicks);
        ticketReleaseTasks.put(key, release);
    }

    private void holdChunkAreaForFluids(World world, int cx, int cz) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                holdChunkTicket(world, cx + dx, cz + dz, FLUID_TICKET_HOLD_TICKS);
            }
        }
    }

    public void releaseAllChunkTickets() {
        for (BukkitTask task : ticketReleaseTasks.values()) {
            task.cancel();
        }
        ticketReleaseTasks.clear();
        for (World world : Bukkit.getWorlds()) {
            world.removePluginChunkTickets(plugin);
        }
    }

    /**
     * Builds the exact 0.931-spaced detonation sequence from FAR END back toward the start.
     * Final realTntEndBlocks use real TNTPrimed entities; the rest use vanilla raycasting.
     */
    public List<BlastPoint> buildBlastPoints(Location startOrigin, BlockFace forward, int lengthBlocks,
                                             double spacing, int realTntEndBlocks) {
        List<BlastPoint> forwardList = new ArrayList<>();
        double step = Math.max(0.25, spacing);
        double d = 0.0;
        while (d <= lengthBlocks) {
            double bx = startOrigin.getX() + forward.getModX() * d;
            double by = startOrigin.getY();
            double bz = startOrigin.getZ() + forward.getModZ() * d;
            boolean useRealTnt = realTntEndBlocks > 0 && (lengthBlocks - d) <= realTntEndBlocks;
            forwardList.add(new BlastPoint(bx, by, bz, useRealTnt));
            d += step;
        }
        // Vanilla order: far end first, progressing back toward the machine
        Collections.reverse(forwardList);
        return forwardList;
    }

    public void startJob(ActiveCarveJob job, long delayTicks, long periodTicks, int blastsPerRun, Runnable onComplete) {
        BukkitTask task = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            int count = 0;
            while (count < blastsPerRun && !job.isFinished()) {
                BlastPoint bp = job.points.get(job.nextIndex++);
                if (bp.useRealTnt()) {
                    executeRealTnt(job.world, bp);
                    // Fire 1 real TNT per scheduler tick so each blast clears rock before the next
                    break;
                } else {
                    executeSimulatedBlast(job, bp);
                    count++;
                }
            }
            if (job.isFinished()) {
                job.cancel();
                if (!job.deferDrops) {
                    spawnPendingDrops(job.world, job.flushAllSurvivingDrops());
                }
                if (onComplete != null) {
                    onComplete.run();
                }
            }
        }, delayTicks, periodTicks);
        job.setTask(task);
    }

    private void executeRealTnt(World world, BlastPoint bp) {
        int chunkX = ((int) Math.floor(bp.x())) >> 4;
        int chunkZ = ((int) Math.floor(bp.z())) >> 4;
        holdChunkAreaForFluids(world, chunkX, chunkZ);

        Location spawnLoc = new Location(world, bp.x(), bp.y(), bp.z());
        world.spawn(spawnLoc, TNTPrimed.class, tnt -> {
            tnt.setFuseTicks(1);
            tnt.setGravity(false);
            tnt.setVelocity(new Vector(0, 0, 0));
        });
    }

    public void spawnPendingDrops(World world, List<PendingDrop> drops) {
        if (drops.isEmpty()) return;
        int batchSize = 80;
        final int[] idx = {0};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            int end = Math.min(idx[0] + batchSize, drops.size());
            for (int i = idx[0]; i < end; i++) {
                PendingDrop pd = drops.get(i);
                int cx = ((int) Math.floor(pd.x())) >> 4;
                int cz = ((int) Math.floor(pd.z())) >> 4;
                if (!world.isChunkLoaded(cx, cz)) {
                    world.getChunkAt(cx, cz);
                }
                world.dropItem(new Location(world, pd.x(), pd.y(), pd.z()), pd.stack());
            }
            idx[0] = end;
            if (idx[0] >= drops.size()) {
                task.cancel();
            }
        }, 1L, 1L);
    }

    private void executeSimulatedBlast(ActiveCarveJob job, BlastPoint bp) {
        World world = job.world;
        int chunkX = ((int) Math.floor(bp.x())) >> 4;
        int chunkZ = ((int) Math.floor(bp.z())) >> 4;
        holdChunkTicket(world, chunkX, chunkZ, BASE_TICKET_HOLD_TICKS);

        Set<Long> affectedKeys = new HashSet<>();
        List<Block> toBreak = new ArrayList<>();
        boolean touchedFluid = false;

        for (double[] ray : VANILLA_RAYS) {
            float strength = 4.0f * (0.7f + job.random.nextFloat() * 0.6f);
            double rx = bp.x();
            double ry = bp.y();
            double rz = bp.z();

            while (strength > 0.0f) {
                int ix = (int) Math.floor(rx);
                int iy = (int) Math.floor(ry);
                int iz = (int) Math.floor(rz);

                if (iy < world.getMinHeight() || iy >= world.getMaxHeight()) {
                    break;
                }

                Block block = world.getBlockAt(ix, iy, iz);
                Material mat = block.getType();
                if (!mat.isAir()) {
                    if (block.isLiquid()) {
                        touchedFluid = true;
                    }
                    float br = mat.getBlastResistance();
                    if (br >= 3600000.0f) {
                        break;
                    }
                    strength -= (br + 0.3f) * 0.3f;
                    if (strength > 0.0f && !block.isLiquid()) {
                        long key = packBlockKey(ix, iy, iz);
                        if (affectedKeys.add(key)) {
                            toBreak.add(block);
                        }
                    }
                }

                rx += ray[0];
                ry += ray[1];
                rz += ray[2];
                strength -= 0.22500001f;
            }
        }

        // Remove drops from prior nearby blasts caught inside this blast's lethal overlap radius
        double lethalRadiusSq = Math.pow(4.6, 2);
        for (List<PendingDrop> prevBatch : job.recentDropBatches) {
            prevBatch.removeIf(pd -> distSq(pd, bp.x(), bp.y(), bp.z()) <= lethalRadiusSq);
        }

        List<PendingDrop> newDrops = new ArrayList<>();
        for (Block block : toBreak) {
            Material mat = block.getType();
            if (mat.isAir() || block.isLiquid()) {
                continue;
            }
            boolean nearFluidOrGravity = hasFluidOrGravityNeighbor(block);
            if (nearFluidOrGravity) {
                touchedFluid = true;
            }
            Collection<ItemStack> drops = block.getDrops();
            block.setType(Material.AIR, nearFluidOrGravity);
            if (!drops.isEmpty()) {
                double dx = block.getX() + 0.5;
                double dy = block.getY() + 0.5;
                double dz = block.getZ() + 0.5;
                for (ItemStack stack : drops) {
                    if (stack != null && !stack.getType().isAir() && stack.getAmount() > 0) {
                        newDrops.add(new PendingDrop(dx, dy, dz, stack));
                    }
                }
            }
        }

        if (touchedFluid) {
            holdChunkAreaForFluids(world, chunkX, chunkZ);
        }

        // Sliding window of 8 steps (~7.4 blocks at 0.931 spacing) for overlap deletion
        job.recentDropBatches.addLast(newDrops);
        while (job.recentDropBatches.size() > 8) {
            List<PendingDrop> safeDrops = job.recentDropBatches.removeFirst();
            if (job.deferDrops) {
                job.survivingDrops.addAll(safeDrops);
            } else {
                for (PendingDrop pd : safeDrops) {
                    world.dropItem(new Location(world, pd.x(), pd.y(), pd.z()), pd.stack());
                }
            }
        }
    }

    private boolean hasFluidOrGravityNeighbor(Block block) {
        for (BlockFace face : CARDINAL_6) {
            Block rel = block.getRelative(face);
            if (rel.isLiquid() || rel.getType().hasGravity()) {
                return true;
            }
        }
        return false;
    }

    private static double distSq(PendingDrop pd, double x, double y, double z) {
        double dx = pd.x() - x;
        double dy = pd.y() - y;
        double dz = pd.z() - z;
        return dx * dx + dy * dy + dz * dz;
    }

    private static long packBlockKey(int x, int y, int z) {
        return (((long) (x & 0x3FFFFFF)) << 38) | (((long) (z & 0x3FFFFFF)) << 12) | (y & 0xFFFL);
    }
}
