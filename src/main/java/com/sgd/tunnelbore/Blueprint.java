package com.sgd.tunnelbore;

import com.google.gson.Gson;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public class Blueprint {

    public String id;
    public String dimension;
    public String canonicalForward;
    public Offset leverOffset;
    public Offset expulsionOffset;
    public int tunnelStartDistance;
    public double centroidOffsetX;
    public double centroidOffsetY;
    public List<Offset> outputChestOffsets;
    public BoundingBox boundingBox;
    public List<BlockSpec> blocks;
    public List<Offset> requiredAir;

    public static class Offset {
        public int dx;
        public int dy;
        public int dz;
    }

    public static class BoundingBox {
        public int minDx, maxDx;
        public int minDy, maxDy;
        public int minDz, maxDz;
    }

    public static class BlockSpec {
        public int dx;
        public int dy;
        public int dz;
        public String material;
        public String matcher;
        public Map<String, String> properties;
    }

    public static Blueprint loadFromResource(TunnelBorePlugin plugin, String resourcePath) {
        try (InputStream in = plugin.getResource(resourcePath)) {
            if (in == null) {
                throw new IllegalStateException("Missing bundled blueprint: " + resourcePath);
            }
            try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return new Gson().fromJson(reader, Blueprint.class);
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to load blueprint " + resourcePath, e);
        }
    }
}
