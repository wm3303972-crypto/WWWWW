package de.novaguard.check;

import de.novaguard.NovaGuard;
import de.novaguard.Sight;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Boss;
import org.bukkit.entity.ChestBoat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.util.BoundingBox;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Anti-ESP: Spieler, Mobs und Items, die man nicht sehen kann, werden gar nicht erst an den
 * Client geschickt. Was der Client nicht kennt, kann ein ESP auch nicht anzeigen.
 */
public final class AntiEsp implements Listener, Runnable {

    private record Pair(UUID viewer, UUID target) {
    }

    private final NovaGuard plugin;
    private final Map<Pair, Long> lastSeen = new HashMap<>();
    private int ticks;
    private boolean active;

    public AntiEsp(NovaGuard plugin) {
        this.plugin = plugin;
    }

    /** Läuft jeden Tick. */
    @Override
    public void run() {
        var config = plugin.getConfig();
        if (!config.getBoolean("anti-esp.enabled", true)) {
            if (active) {
                showAll();
            }
            return;
        }
        active = true;
        ticks++;
        int playerEvery = Math.max(1, config.getInt("anti-esp.check-every-ticks", 3));
        boolean entities = config.getBoolean("anti-esp.hide-entities", true);
        double near = config.getDouble("anti-esp.always-visible-distance", 4);
        double far = config.getDouble("anti-esp.max-distance", 128);
        double entityRange = config.getDouble("anti-esp.entity-distance", 64);
        long delay = config.getLong("anti-esp.hide-delay-ms", 750);
        long now = System.currentTimeMillis();

        int index = 0;
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            boolean seesAll = plugin.isBypassing(viewer) || viewer.getGameMode() == GameMode.SPECTATOR
                    || viewer.getGameMode() == GameMode.CREATIVE;
            Location eye = viewer.getEyeLocation();
            if (ticks % playerEvery == 0) {
                for (Player target : Bukkit.getOnlinePlayers()) {
                    if (target.equals(viewer)) {
                        continue;
                    }
                    boolean visible = seesAll || target.isGlowing() || target.getWorld() != viewer.getWorld();
                    if (!visible) {
                        double distance = eye.distance(target.getLocation());
                        visible = distance <= near || distance > far || canSee(eye, target.getBoundingBox());
                    }
                    apply(viewer, target, visible, delay, now);
                }
            }
            // Mobs und Items: jeder Zuschauer alle 10 Ticks, verteilt über verschiedene Ticks
            if ((ticks + index++) % 10 == 0) {
                for (Entity target : viewer.getNearbyEntities(entityRange, entityRange, entityRange)) {
                    if (!hideable(viewer, target)) {
                        continue;
                    }
                    boolean visible = !entities || seesAll || target.isGlowing()
                            || eye.distance(target.getLocation()) <= Math.max(6, near)
                            || canSee(eye, target.getBoundingBox());
                    apply(viewer, target, visible, delay * 2, now);
                }
            }
        }
        if (ticks % 1200 == 0) {
            lastSeen.values().removeIf(time -> now - time > 60_000);
        }
    }

    private static boolean hideable(Player viewer, Entity target) {
        // Entities, die ein anderes Plugin nur für bestimmte Spieler zeigt, nie anfassen
        if (target instanceof Player || !target.isVisibleByDefault() || target instanceof Boss
                || !target.getPassengers().isEmpty() || target.isInsideVehicle()) {
            return false;
        }
        if (target instanceof ArmorStand stand) {
            return stand.isVisible(); // unsichtbare sind meist Hologramme
        }
        if (target instanceof LivingEntity living) {
            return !living.isLeashed();
        }
        return target instanceof Item || target instanceof ItemFrame || target instanceof StorageMinecart
                || target instanceof HopperMinecart || target instanceof ChestBoat;
    }

    private void apply(Player viewer, Entity target, boolean visible, long delay, long now) {
        Pair pair = new Pair(viewer.getUniqueId(), target.getUniqueId());
        if (visible) {
            lastSeen.put(pair, now);
            if (!viewer.canSee(target)) {
                viewer.showEntity(plugin, target); // hebt nur unser eigenes Verstecken auf
            }
        } else if (viewer.canSee(target) && now - lastSeen.getOrDefault(pair, 0L) > delay) {
            viewer.hideEntity(plugin, target);
        }
    }

    private boolean canSee(Location eye, BoundingBox box) {
        World world = eye.getWorld();
        Sight.Wall wall = (x, y, z) -> world.isChunkLoaded(x >> 4, z >> 4)
                && world.getType(x, y, z).isOccluding();
        // Etwas größer als das Ziel, damit niemand erst spät hinter einer Ecke auftaucht
        double[] xs = {box.getCenterX(), box.getMinX() - 0.5, box.getMaxX() + 0.5};
        double[] ys = {box.getMaxY() - 0.1, box.getCenterY(), box.getMinY() + 0.1, box.getMaxY() + 0.4};
        double[] zs = {box.getCenterZ(), box.getMinZ() - 0.5, box.getMaxZ() + 0.5};
        for (double y : ys) {
            for (double x : xs) {
                for (double z : zs) {
                    if (Sight.clear(eye.getX(), eye.getY(), eye.getZ(), x, y, z, wall)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public void showAll() {
        active = false;
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            for (Player target : Bukkit.getOnlinePlayers()) {
                if (!viewer.canSee(target)) {
                    viewer.showEntity(plugin, target);
                }
            }
            for (Entity target : viewer.getWorld().getEntities()) {
                if (target.isVisibleByDefault() && !viewer.canSee(target)) {
                    viewer.showEntity(plugin, target);
                }
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID gone = event.getPlayer().getUniqueId();
        lastSeen.keySet().removeIf(pair -> pair.viewer().equals(gone) || pair.target().equals(gone));
    }
}
