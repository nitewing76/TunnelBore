package com.sgd.tunnelbore;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Dropper;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

public class TunnelBoreCommand implements CommandExecutor, TabCompleter {

    private final TunnelBorePlugin plugin;

    public TunnelBoreCommand(TunnelBorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String @NotNull [] args) {
        if (!sender.hasPermission("tunnelbore.admin")) {
            return true;
        }
        if (args.length == 0) {
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "toggle" -> {
                boolean next = plugin.isPluginDisabled();
                plugin.setPluginEnabled(next);
                sender.sendMessage(Component.text(
                        next ? "TunnelBore enabled." : "TunnelBore disabled.",
                        next ? NamedTextColor.GREEN : NamedTextColor.RED
                ));
                return true;
            }
            case "reload" -> {
                plugin.reloadConfig();
                sender.sendMessage(Component.text("TunnelBore config reloaded.", NamedTextColor.GREEN));
                return true;
            }
            case "test" -> {
                if (!(sender instanceof Player player)) return true;
                if (plugin.isPluginDisabled()) return true;
                handleTest(player, args);
                return true;
            }
            case "check" -> {
                if (!(sender instanceof Player player)) return true;
                handleCheck(player);
                return true;
            }
            default -> {
                return true;
            }
        }
    }

    private void handleTest(Player player, String[] args) {
        Block target = player.getTargetBlockExact(32);
        if (target == null) {
            player.sendMessage(Component.text("No target block in crosshair.", NamedTextColor.RED));
            return;
        }

        int length = 150;
        if (args.length >= 2) {
            try {
                length = Math.max(30, Integer.parseInt(args[1]));
            } catch (NumberFormatException ignored) {
            }
        }
        double spacing = TunnelCarver.VANILLA_DETONATION_SPACING;
        int realTntEnd = plugin.getConfig().getInt("overworld-1d.real-tnt-end-blocks", 30);

        BlockFace forward = DirectionUtil.playerCardinalFacing(player.getLocation().getYaw());
        Location start = new Location(
                target.getWorld(),
                target.getX() + 0.5,
                target.getY() + 0.061,
                target.getZ() + 0.5
        );

        List<TunnelCarver.BlastPoint> points = plugin.getTunnelCarver()
                .buildBlastPoints(start, forward, length, spacing, realTntEnd);

        plugin.getLogger().info("TunnelBore test started at " + target.getX() + "," + target.getY() + "," + target.getZ()
                + " facing " + forward + " (" + length + " blocks, " + points.size() + " blasts).");
        player.sendMessage(Component.text(
                "Test tunnel started at " + target.getX() + ", " + target.getY() + ", " + target.getZ()
                        + " facing " + forward + " (" + length + " blocks).",
                NamedTextColor.GREEN
        ));

        final int finalLength = length;
        TunnelCarver.ActiveCarveJob job = new TunnelCarver.ActiveCarveJob(target.getWorld(), points, 0, false);
        plugin.getTunnelCarver().startJob(job, 1L, 2L, 3, () -> {
            plugin.getLogger().info("TunnelBore test complete (" + finalLength + " blocks).");
            if (player.isOnline()) {
                player.sendMessage(Component.text("Test tunnel complete (" + finalLength + " blocks).", NamedTextColor.GREEN));
            }
        });
    }

    private void handleCheck(Player player) {
        World world = player.getWorld();
        Location pLoc = player.getLocation();
        int px = pLoc.getBlockX();
        int py = pLoc.getBlockY();
        int pz = pLoc.getBlockZ();

        Location dropperLoc = null;
        double bestDist = Double.MAX_VALUE;
        for (int dx = -16; dx <= 16; dx++) {
            for (int dy = -16; dy <= 16; dy++) {
                for (int dz = -16; dz <= 16; dz++) {
                    Block b = world.getBlockAt(px + dx, py + dy, pz + dz);
                    if (b.getType() == Material.DROPPER && b.getState() instanceof Dropper d
                            && MachineListener.count1DTriggerItems(d) > 0) {
                        double dist = dx * dx + dy * dy + dz * dz;
                        if (dist < bestDist) {
                            bestDist = dist;
                            dropperLoc = b.getLocation();
                        }
                    }
                }
            }
        }

        if (dropperLoc == null) {
            player.sendMessage(Component.text("Dropper location not identified.", NamedTextColor.RED));
            return;
        }

        player.sendMessage(Component.text("Dropper location identified.", NamedTextColor.GREEN));
        BlueprintValidator.ValidationResult result = plugin.getBlueprintValidator()
                .validateBestOrientation(plugin.getOverworld1DBlueprint(), dropperLoc);
        plugin.getBlueprintValidator().writeDebugLogAndPlaceMarkers(plugin, dropperLoc, result);
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String @NotNull [] args) {
        List<String> out = new ArrayList<>();
        if (!sender.hasPermission("tunnelbore.admin")) return out;
        if (args.length == 1) {
            for (String sub : List.of("toggle", "reload", "test", "check")) {
                if (sub.startsWith(args[0].toLowerCase())) out.add(sub);
            }
        }
        return out;
    }
}
