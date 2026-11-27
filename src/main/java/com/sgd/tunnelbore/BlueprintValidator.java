package com.sgd.tunnelbore;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.FaceAttachable;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Openable;
import org.bukkit.block.data.type.Comparator;
import org.bukkit.block.data.type.Repeater;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Tripwire;
import org.bukkit.block.data.type.TripwireHook;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class BlueprintValidator {

    private static final Set<Material> COBBLE_OR_DEEPSLATE = EnumSet.of(
            Material.COBBLESTONE,
            Material.MOSSY_COBBLESTONE,
            Material.DEEPSLATE,
            Material.COBBLED_DEEPSLATE,
            Material.POLISHED_DEEPSLATE,
            Material.DEEPSLATE_BRICKS,
            Material.CRACKED_DEEPSLATE_BRICKS,
            Material.DEEPSLATE_TILES,
            Material.CRACKED_DEEPSLATE_TILES,
            Material.CHISELED_DEEPSLATE,
            Material.INFESTED_DEEPSLATE,
            Material.INFESTED_COBBLESTONE
    );

    private static final Set<Material> COBBLE_OR_DEEPSLATE_STAIRS = EnumSet.of(
            Material.COBBLESTONE_STAIRS,
            Material.MOSSY_COBBLESTONE_STAIRS,
            Material.COBBLED_DEEPSLATE_STAIRS,
            Material.POLISHED_DEEPSLATE_STAIRS,
            Material.DEEPSLATE_BRICK_STAIRS,
            Material.DEEPSLATE_TILE_STAIRS
    );

    private static final Set<Material> COBBLE_OR_DEEPSLATE_SLABS = EnumSet.of(
            Material.COBBLESTONE_SLAB,
            Material.MOSSY_COBBLESTONE_SLAB,
            Material.COBBLED_DEEPSLATE_SLAB,
            Material.POLISHED_DEEPSLATE_SLAB,
            Material.DEEPSLATE_BRICK_SLAB,
            Material.DEEPSLATE_TILE_SLAB
    );

    public record Problem(
            int worldX, int worldY, int worldZ,
            int relDx, int relDy, int relDz,
            String expected, String actual, String reason
    ) {}

    public record ValidationResult(
            BlockFace forward,
            int rotationSteps,
            List<Problem> problems
    ) {
        public boolean isValid() {
            return problems.isEmpty();
        }
    }

    /**
     * Auto-detects the machine's cardinal orientation by testing all 4 rotations
     * (preferring the rotation whose leverOffset actually contains a LEVER) and picking
     * the orientation with the fewest mismatches.
     */
    public ValidationResult validateBestOrientation(Blueprint bp, Location dropperLoc) {
        World world = dropperLoc.getWorld();
        int ox = dropperLoc.getBlockX();
        int oy = dropperLoc.getBlockY();
        int oz = dropperLoc.getBlockZ();

        // First check if a lever sits at the exact leverOffset for a specific rotation
        List<BlockFace> leverMatches = new ArrayList<>();
        for (BlockFace face : DirectionUtil.cardinalFaces()) {
            int steps = DirectionUtil.rotationSteps(face);
            int lx = ox + DirectionUtil.rotateX(bp.leverOffset.dx, bp.leverOffset.dz, steps);
            int ly = oy + bp.leverOffset.dy;
            int lz = oz + DirectionUtil.rotateZ(bp.leverOffset.dx, bp.leverOffset.dz, steps);
            if (world.getBlockAt(lx, ly, lz).getType() == Material.LEVER) {
                leverMatches.add(face);
            }
        }

        BlockFace[] candidates = leverMatches.isEmpty()
                ? DirectionUtil.cardinalFaces()
                : leverMatches.toArray(new BlockFace[0]);

        ValidationResult best = null;
        for (BlockFace face : candidates) {
            ValidationResult res = validateForDirection(bp, dropperLoc, face);
            if (best == null || res.problems().size() < best.problems().size()) {
                best = res;
            }
        }
        return best;
    }

    public ValidationResult validateForDirection(Blueprint bp, Location dropperLoc, BlockFace forward) {
        World world = dropperLoc.getWorld();
        int ox = dropperLoc.getBlockX();
        int oy = dropperLoc.getBlockY();
        int oz = dropperLoc.getBlockZ();
        int steps = DirectionUtil.rotationSteps(forward);

        List<Problem> problems = new ArrayList<>();

        // 1. Validate machine blocks
        for (Blueprint.BlockSpec spec : bp.blocks) {
            int wx = ox + DirectionUtil.rotateX(spec.dx, spec.dz, steps);
            int wy = oy + spec.dy;
            int wz = oz + DirectionUtil.rotateZ(spec.dx, spec.dz, steps);
            Block block = world.getBlockAt(wx, wy, wz);
            String mismatch = checkBlockSpec(block, spec, steps);
            if (mismatch != null) {
                problems.add(new Problem(
                        wx, wy, wz,
                        spec.dx, spec.dy, spec.dz,
                        spec.material + (spec.properties != null && !spec.properties.isEmpty() ? spec.properties : ""),
                        block.getBlockData().getAsString(),
                        mismatch
                ));
            }
        }

        // 2. Validate required air zones (TNT path, top/bottom interiors + 1-block buffer, 17-block gap, 3x17 wall hole)
        for (Blueprint.Offset air : bp.requiredAir) {
            int wx = ox + DirectionUtil.rotateX(air.dx, air.dz, steps);
            int wy = oy + air.dy;
            int wz = oz + DirectionUtil.rotateZ(air.dx, air.dz, steps);
            Block block = world.getBlockAt(wx, wy, wz);
            if (!isPassableAir(block.getType())) {
                problems.add(new Problem(
                        wx, wy, wz,
                        air.dx, air.dy, air.dz,
                        "air",
                        block.getType().name().toLowerCase(),
                        "Required clearance air block is obstructed"
                ));
            }
        }

        return new ValidationResult(forward, steps, problems);
    }

    private boolean isPassableAir(Material type) {
        return type.isAir();
    }

    private String checkBlockSpec(Block block, Blueprint.BlockSpec spec, int steps) {
        Material actualMat = block.getType();
        BlockData data = block.getBlockData();

        switch (spec.matcher) {
            case "COBBLE_OR_DEEPSLATE" -> {
                if (!COBBLE_OR_DEEPSLATE.contains(actualMat)) {
                    return "Expected cobblestone or deepslate variant";
                }
            }
            case "COBBLE_OR_DEEPSLATE_STAIRS" -> {
                if (!COBBLE_OR_DEEPSLATE_STAIRS.contains(actualMat)) {
                    return "Expected cobblestone or deepslate stairs";
                }
            }
            case "COBBLE_OR_DEEPSLATE_SLAB" -> {
                if (!COBBLE_OR_DEEPSLATE_SLABS.contains(actualMat)) {
                    return "Expected cobblestone or deepslate slab";
                }
            }
            case "ANY_TRAPDOOR" -> {
                if (!actualMat.name().endsWith("_TRAPDOOR")) {
                    return "Expected trapdoor";
                }
            }
            case "ANY_FENCE_GATE" -> {
                if (!actualMat.name().endsWith("_FENCE_GATE")) {
                    return "Expected fence gate";
                }
            }
            default -> {
                Material expectedMat = Material.matchMaterial(spec.material);
                if (expectedMat == null || actualMat != expectedMat) {
                    return "Expected material " + spec.material;
                }
            }
        }

        if (spec.properties == null || spec.properties.isEmpty()) {
            return null;
        }

        for (Map.Entry<String, String> entry : spec.properties.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();

            switch (key) {
                case "facing" -> {
                    if (data instanceof Directional dir) {
                        BlockFace expectedFace = DirectionUtil.rotateFace(BlockFace.valueOf(val.toUpperCase()), steps);
                        if (dir.getFacing() != expectedFace) {
                            return "Wrong facing (expected " + expectedFace.name().toLowerCase()
                                    + ", found " + dir.getFacing().name().toLowerCase() + ")";
                        }
                    }
                }
                case "half" -> {
                    if (data instanceof Bisected bisected) {
                        String actualHalf = bisected.getHalf().name().toLowerCase();
                        if (!actualHalf.equals(val)) {
                            return "Wrong half (expected " + val + ", found " + actualHalf + ")";
                        }
                    }
                }
                case "open" -> {
                    if (data instanceof Openable openable) {
                        boolean expectedOpen = Boolean.parseBoolean(val);
                        if (openable.isOpen() != expectedOpen) {
                            return "Wrong open state (expected " + expectedOpen + ", found " + openable.isOpen() + ")";
                        }
                    }
                }
                case "type" -> {
                    if (data instanceof Slab slab) {
                        String actualType = slab.getType().name().toLowerCase();
                        if (!actualType.equals(val)) {
                            return "Wrong slab type (expected " + val + ", found " + actualType + ")";
                        }
                    }
                }
                case "delay" -> {
                    if (data instanceof Repeater rep) {
                        int expectedDelay = Integer.parseInt(val);
                        if (rep.getDelay() != expectedDelay) {
                            return "Wrong repeater delay (expected " + expectedDelay + ", found " + rep.getDelay() + ")";
                        }
                    }
                }
                case "mode" -> {
                    if (data instanceof Comparator cmp) {
                        String expectedMode = val.toUpperCase();
                        if (!cmp.getMode().name().equals(expectedMode)) {
                            return "Wrong comparator mode (expected " + val + ", found " + cmp.getMode().name().toLowerCase() + ")";
                        }
                    }
                }
                case "face" -> {
                    if (data instanceof FaceAttachable fa) {
                        String actualFace = fa.getAttachedFace().name().toLowerCase();
                        if (!actualFace.equals(val)) {
                            return "Wrong attachment face (expected " + val + ", found " + actualFace + ")";
                        }
                    }
                }
                case "attached" -> {
                    boolean expectedAttached = Boolean.parseBoolean(val);
                    if (data instanceof TripwireHook hook && hook.isAttached() != expectedAttached) {
                        return "Tripwire hook not attached";
                    } else if (data instanceof Tripwire wire && wire.isAttached() != expectedAttached) {
                        return "Tripwire not attached";
                    }
                }
                case "level" -> {
                    if (data instanceof Levelled lvl) {
                        int expectedLvl = Integer.parseInt(val);
                        if (lvl.getLevel() != expectedLvl) {
                            return "Expected source lava (level " + expectedLvl + ", found level " + lvl.getLevel() + ")";
                        }
                    }
                }
                default -> {
                    // Other properties ignored
                }
            }
        }
        return null;
    }

    /**
     * Writes (overwriting) check-debug.log in the plugin data folder and places
     * PINK_WOOL markers with a 1-block gap from each detected problem.
     */
    public void writeDebugLogAndPlaceMarkers(TunnelBorePlugin plugin, Location dropperLoc, ValidationResult result) {
        try {
            Files.createDirectories(plugin.getDataFolder().toPath());
        } catch (IOException e) {
            plugin.getLogger().severe("Failed creating plugin data folder: " + e.getMessage());
            return;
        }
        File logFile = new File(plugin.getDataFolder(), "check-debug.log");
        World world = dropperLoc.getWorld();

        int[][] gapOffsets = {
                {0, 2, 0}, {2, 0, 0}, {-2, 0, 0}, {0, 0, 2}, {0, 0, -2}, {0, -2, 0}
        };

        try (BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(logFile, false), StandardCharsets.UTF_8))) {
            writer.write("TunnelBore Check Debug Log - " + LocalDateTime.now());
            writer.newLine();
            writer.write("World: " + world.getName()
                    + " | Dropper: (" + dropperLoc.getBlockX() + ", " + dropperLoc.getBlockY() + ", " + dropperLoc.getBlockZ() + ")"
                    + " | Detected Forward: " + result.forward().name());
            writer.newLine();
            writer.write("Total problems found: " + result.problems().size());
            writer.newLine();
            writer.write("------------------------------------------------------------");
            writer.newLine();

            if (result.problems().isEmpty()) {
                writer.write("No build problems detected. Machine matches blueprint.");
                writer.newLine();
            } else {
                int idx = 1;
                for (Problem p : result.problems()) {
                    String markerNote = "no free air slot with 1-block gap";
                    for (int[] off : gapOffsets) {
                        int midX = p.worldX() + (off[0] / 2);
                        int midY = p.worldY() + (off[1] / 2);
                        int midZ = p.worldZ() + (off[2] / 2);
                        int mx = p.worldX() + off[0];
                        int my = p.worldY() + off[1];
                        int mz = p.worldZ() + off[2];
                        Block midBlock = world.getBlockAt(midX, midY, midZ);
                        Block targetBlock = world.getBlockAt(mx, my, mz);
                        if (midBlock.getType().isAir() && targetBlock.getType().isAir()) {
                            targetBlock.setType(Material.PINK_WOOL, false);
                            markerNote = "PINK_WOOL placed at (" + mx + ", " + my + ", " + mz + ")";
                            break;
                        }
                    }

                    writer.write(String.format(
                            "#%d World(%d, %d, %d) Rel(%d, %d, %d) | %s | Expected: %s | Actual: %s | Marker: %s",
                            idx++, p.worldX(), p.worldY(), p.worldZ(),
                            p.relDx(), p.relDy(), p.relDz(),
                            p.reason(), p.expected(), p.actual(), markerNote
                    ));
                    writer.newLine();
                }
            }
        } catch (IOException e) {
            plugin.getLogger().severe("Failed writing check-debug.log: " + e.getMessage());
        }
    }
}
