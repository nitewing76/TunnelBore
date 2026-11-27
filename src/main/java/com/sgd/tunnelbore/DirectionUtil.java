package com.sgd.tunnelbore;

import org.bukkit.block.BlockFace;

/**
 * Handles 90-degree clockwise Y-axis rotations from canonical SOUTH (+Z).
 * steps = 0: SOUTH (+Z)
 * steps = 1: WEST  (-X)
 * steps = 2: NORTH (-Z)
 * steps = 3: EAST  (+X)
 */
public final class DirectionUtil {

    private DirectionUtil() {}

    public static int rotationSteps(BlockFace forward) {
        return switch (forward) {
            case WEST -> 1;
            case NORTH -> 2;
            case EAST -> 3;
            default -> 0;
        };
    }

    public static BlockFace[] cardinalFaces() {
        return new BlockFace[]{BlockFace.SOUTH, BlockFace.WEST, BlockFace.NORTH, BlockFace.EAST};
    }

    public static int rotateX(int dx, int dz, int steps) {
        return switch (steps & 3) {
            case 1 -> -dz;
            case 2 -> -dx;
            case 3 -> dz;
            default -> dx;
        };
    }

    public static int rotateZ(int dx, int dz, int steps) {
        return switch (steps & 3) {
            case 1 -> dx;
            case 2 -> -dz;
            case 3 -> -dx;
            default -> dz;
        };
    }

    public static double rotateDoubleX(double dx, double dz, int steps) {
        return switch (steps & 3) {
            case 1 -> -dz;
            case 2 -> -dx;
            case 3 -> dz;
            default -> dx;
        };
    }

    public static double rotateDoubleZ(double dx, double dz, int steps) {
        return switch (steps & 3) {
            case 1 -> dx;
            case 2 -> -dz;
            case 3 -> -dx;
            default -> dz;
        };
    }

    public static BlockFace rotateFace(BlockFace face, int steps) {
        if (face == BlockFace.UP || face == BlockFace.DOWN) {
            return face;
        }
        BlockFace[] ring = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};
        int idx = switch (face) {
            case NORTH -> 0;
            case EAST -> 1;
            case SOUTH -> 2;
            case WEST -> 3;
            default -> -1;
        };
        if (idx < 0) {
            return face;
        }
        return ring[(idx + (steps & 3)) & 3];
    }

    public static BlockFace playerCardinalFacing(float yaw) {
        float rot = ((yaw % 360) + 360) % 360;
        if (rot >= 315 || rot < 45) return BlockFace.SOUTH;
        if (rot < 135) return BlockFace.WEST;
        if (rot < 225) return BlockFace.NORTH;
        return BlockFace.EAST;
    }
}
