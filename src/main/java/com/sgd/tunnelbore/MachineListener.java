package com.sgd.tunnelbore;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Dropper;
import org.bukkit.block.data.type.Switch;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class MachineListener implements Listener {

    private final TunnelBorePlugin plugin;
    private final Map<UUID, Location> lastPortalOrigin = new HashMap<>();

    public MachineListener(TunnelBorePlugin plugin) {
        this.plugin = plugin;
    }

    public static boolean is1DTriggerItem(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        Component displayName = meta.displayName();
        if (displayName == null || meta.hasLore()) {
            return false;
        }
        String plain = PlainTextComponentSerializer.plainText().serialize(displayName).trim();
        return plain.equalsIgnoreCase("TunnelBore") || plain.equalsIgnoreCase("tunnel bore");
    }

    public static int count1DTriggerItems(Dropper dropper) {
        int total = 0;
        for (ItemStack item : dropper.getInventory().getContents()) {
            if (is1DTriggerItem(item)) {
                total += item.getAmount();
            }
        }
        return total;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDropperInventoryClick(InventoryClickEvent event) {
        if (plugin.isPluginDisabled()) return;
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!(event.getView().getTopInventory().getHolder() instanceof Dropper dropper)) return;
        scheduleDropperDetectionCheck(player, dropper);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDropperInventoryDrag(InventoryDragEvent event) {
        if (plugin.isPluginDisabled()) return;
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!(event.getView().getTopInventory().getHolder() instanceof Dropper dropper)) return;
        scheduleDropperDetectionCheck(player, dropper);
    }

    private void scheduleDropperDetectionCheck(Player player, Dropper dropper) {
        int beforeCount = count1DTriggerItems(dropper);
        Block block = dropper.getBlock();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) return;
            if (block.getType() != Material.DROPPER || !(block.getState() instanceof Dropper liveDropper)) {
                return;
            }
            int afterCount = count1DTriggerItems(liveDropper);
            if (afterCount > beforeCount) {
                player.sendMessage(Component.text(
                        "TunnelBore dropper detected at " + block.getX() + ", " + block.getY() + ", " + block.getZ()
                                + " (" + afterCount + " items).",
                        NamedTextColor.GREEN
                ));
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLeverFlip(PlayerInteractEvent event) {
        if (plugin.isPluginDisabled()) return;
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block clicked = event.getClickedBlock();
        if (clicked == null || clicked.getType() != Material.LEVER) return;
        if (!(clicked.getBlockData() instanceof Switch lever)) return;

        // In Dark's 1D build, lever powered=true is IDLE/LOCKED; flipping to powered=false STARTS the machine
        if (!lever.isPowered()) return;

        BlockFace attachedFace = lever.getFacing().getOppositeFace();
        Block attached = clicked.getRelative(attachedFace);
        if (attached.getType() != Material.DROPPER || !(attached.getState() instanceof Dropper dropper)) {
            return;
        }

        if (attached.getWorld().getEnvironment() != World.Environment.NORMAL) {
            return;
        }

        int itemCount = count1DTriggerItems(dropper);
        if (itemCount < 2) {
            return;
        }

        BlueprintValidator.ValidationResult result = plugin.getBlueprintValidator()
                .validateBestOrientation(plugin.getOverworld1DBlueprint(), attached.getLocation());

        if (!result.isValid()) {
            plugin.getLogger().warning("TunnelBore validation failed at " + attached.getX() + "," + attached.getY() + "," + attached.getZ()
                    + " (" + result.problems().size() + " problems). Triggering misbuild explosion.");
            // Explode at the upper TNT assembly (outside lava so block damage actually occurs)
            Location blastLoc = attached.getLocation().add(0.5, -1.0, 0.5);
            attached.getWorld().createExplosion(blastLoc, 4.0f, false, true);
            return;
        }

        plugin.getLogger().info("TunnelBore armed at " + attached.getX() + "," + attached.getY() + "," + attached.getZ()
                + " facing " + result.forward() + " (" + itemCount + " items).");
        plugin.getSessionManager().startArmedSession(attached.getLocation(), result.forward(), itemCount);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntitySpawn(EntitySpawnEvent event) {
        if (plugin.isPluginDisabled()) return;
        if (event.getEntity() instanceof TNTPrimed tnt
                && plugin.getSessionManager().isInsidePausedMachine(tnt.getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTntExplode(EntityExplodeEvent event) {
        if (plugin.isPluginDisabled()) return;
        if (!(event.getEntity() instanceof TNTPrimed tnt)) return;

        BoreSessionManager.BoreSession armed = plugin.getSessionManager().findArmedNear(tnt.getLocation(), 32.0);
        if (armed != null) {
            armed.prePortalExplosions++;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPortalUse(PlayerPortalEvent event) {
        if (plugin.isPluginDisabled()) return;
        if (event.getFrom().getWorld().getEnvironment() == World.Environment.NORMAL) {
            lastPortalOrigin.put(event.getPlayer().getUniqueId(), event.getFrom().clone());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        if (plugin.isPluginDisabled()) return;
        World from = event.getFrom();
        World to = event.getPlayer().getWorld();

        // Leaving Overworld -> Nether: halt machine & begin simulated priming
        if (from.getEnvironment() == World.Environment.NORMAL && to.getEnvironment() == World.Environment.NETHER) {
            Location origin = lastPortalOrigin.remove(event.getPlayer().getUniqueId());
            double radius = plugin.getConfig().getDouble("portal-detection-radius", 48.0);
            BoreSessionManager.BoreSession armed = (origin != null)
                    ? plugin.getSessionManager().findArmedNear(origin, radius)
                    : plugin.getSessionManager().findAnyArmedInWorld(from);
            if (armed != null) {
                plugin.getSessionManager().transitionToPriming(armed);
            }
            return;
        }

        // Returning to Overworld: release any deferred ground drops so nothing despawned
        if (to.getEnvironment() == World.Environment.NORMAL) {
            plugin.getSessionManager().releaseReadyDropsForWorld(to);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        if (plugin.isPluginDisabled()) return;
        if (event.getNewGameMode() != GameMode.SPECTATOR) return;
        triggerSpectatorStopNear(event.getPlayer().getLocation());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommandPreprocess(PlayerCommandPreprocessEvent event) {
        if (plugin.isPluginDisabled()) return;
        String msg = event.getMessage().trim().toLowerCase();
        if (msg.equals("/gmsp") || msg.startsWith("/gmsp ")
                || msg.equals("/cmi gm spectator") || msg.equals("/cmi gm sp") || msg.equals("/cmi gm 3")) {
            triggerSpectatorStopNear(event.getPlayer().getLocation());
        }
    }

    private void triggerSpectatorStopNear(Location loc) {
        double radius = plugin.getConfig().getDouble("portal-detection-radius", 48.0);
        BoreSessionManager.BoreSession armed = plugin.getSessionManager().findArmedNear(loc, radius);
        if (armed != null) {
            plugin.getSessionManager().transitionToPriming(armed);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRedstone(BlockRedstoneEvent event) {
        if (plugin.isPluginDisabled()) return;
        if (plugin.getSessionManager().isInsidePausedMachine(event.getBlock().getLocation())) {
            event.setNewCurrent(0);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (plugin.isPluginDisabled()) return;
        if (plugin.getSessionManager().isInsidePausedMachine(event.getBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (plugin.isPluginDisabled()) return;
        if (plugin.getSessionManager().isInsidePausedMachine(event.getBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        plugin.getSessionManager().pauseAllForDisconnectOrShutdown();
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        plugin.getSessionManager().resumePausedSessions();
    }
}
