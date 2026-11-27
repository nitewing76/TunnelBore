package com.sgd.tunnelbore;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public class TunnelBorePlugin extends JavaPlugin {

    private Blueprint overworld1DBlueprint;
    private BlueprintValidator blueprintValidator;
    private TunnelCarver tunnelCarver;
    private BoreSessionManager sessionManager;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        this.overworld1DBlueprint = Blueprint.loadFromResource(this, "blueprints/overworld_1d.json");
        this.blueprintValidator = new BlueprintValidator();
        this.tunnelCarver = new TunnelCarver(this);
        this.sessionManager = new BoreSessionManager(this);
        this.sessionManager.loadSavedSessions();

        getServer().getPluginManager().registerEvents(new MachineListener(this), this);

        PluginCommand cmd = getCommand("tunnelbore");
        if (cmd != null) {
            TunnelBoreCommand handler = new TunnelBoreCommand(this);
            cmd.setExecutor(handler);
            cmd.setTabCompleter(handler);
        }
    }

    @Override
    public void onDisable() {
        if (sessionManager != null) {
            sessionManager.pauseAllForDisconnectOrShutdown();
        }
        if (tunnelCarver != null) {
            tunnelCarver.releaseAllChunkTickets();
        }
    }

    public boolean isPluginDisabled() {
        return !getConfig().getBoolean("enabled", true);
    }

    public void setPluginEnabled(boolean enabled) {
        getConfig().set("enabled", enabled);
        saveConfig();
    }

    public Blueprint getOverworld1DBlueprint() {
        return overworld1DBlueprint;
    }

    public BlueprintValidator getBlueprintValidator() {
        return blueprintValidator;
    }

    public TunnelCarver getTunnelCarver() {
        return tunnelCarver;
    }

    public BoreSessionManager getSessionManager() {
        return sessionManager;
    }
}
