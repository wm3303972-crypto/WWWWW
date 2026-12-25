package de.novaguard.check;

import de.novaguard.NovaGuard;
import de.novaguard.Sight;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import io.papermc.paper.math.Position;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Gegen Storage-ESP: Kisten, Öfen, Shulker usw. ohne Sichtkontakt sehen für den Client wie Stein aus. */
public final class ContainerHider implements Listener, Runnable {

    private static final class Container {
        boolean hidden;
        long lastSeen;
    }

    private static final class View {
        UUID world;
        final Map<Long, Map<Position, Container>> chunks = new HashMap<>();
    }

    private final NovaGuard plugin;
    private final Map<UUID, View> views = new HashMap<>();
    private int ticks;

    public ContainerHider(NovaGuard plugin) {
        this.plugin = plugin;
    }

    /** Beim Start: die schon geschickten Chunks erfassen (z.B. nach /reload). */
    public void start() {
        if (enabled()) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.getSentChunks().forEach(chunk -> track(player, chunk));
            }
        }
    }

    private boolean enabled() {
        return plugin.getConfig().getBoolean("anti-esp.enabled", true)
                && plugin.getConfig().getBoolean("anti-esp.hide-containers", true);
    }

    private boolean seesAll(Player player) {
        return !enabled() || plugin.isBypassing(player) || player.getGameMode() == GameMode.SPECTATOR
                || player.getGameMode() == GameMode.CREATIVE;
    }

    private static boolean isContainer(Material type) {
        return type.name().endsWith("CHEST") || Tag.SHULKER_BOXES.isTagged(type)
                || type == Material.BARREL || type == Material.FURNACE || type == Material.BLAST_FURNACE
                || type == Material.SMOKER || type == Material.HOPPER || type == Material.DISPENSER
                || type == Material.DROPPER || type == Material.BREWING_STAND || type == Material.SPAWNER;
    }

    private View view(Player player) {
        View view = views.computeIfAbsent(player.getUniqueId(), id -> new View());
        UUID world = player.getWorld().getUID();
        if (!world.equals(view.world)) {
            view.chunks.clear();
            view.world = world;
        }
        return view;
    }

    private void track(Player player, Chunk chunk) {
        if (!chunk.getWorld().equals(player.getWorld())) {
            return;
        }
        Map<Position, Container> containers = new HashMap<>();
        for (BlockState state : chunk.getTileEntities(block -> isContainer(block.getType()), false)) {
            containers.put(Position.block(state.getX(), state.getY(), state.getZ()), new Container());
        }
        View view = view(player);
        long key = Chunk.getChunkKey(chunk.getX(), chunk.getZ());
        if (containers.isEmpty()) {
            view.chunks.remove(key);
            return;
        }
        view.chunks.put(key, containers);
        if (seesAll(player)) {
            return;
        }
        // Erst verstecken, was weit weg ist; der nächste Durchlauf zeigt, was sichtbar ist
        double near = near();
        Location eye = player.getEyeLocation();
        Map<Position, BlockData> changes = new LinkedHashMap<>();
        containers.forEach((position, container) -> {
            if (distance(eye, position) > near) {
                container.hidden = true;
                changes.put(position, fake(player.getWorld(), position));
            }
        });
        send(player, changes);
    }

    @EventHandler
    public void onChunkLoad(PlayerChunkLoadEvent event) {
        if (enabled()) {
            track(event.getPlayer(), event.getChunk());
        }
    }

    @EventHandler
    public void onChunkUnload(PlayerChunkUnloadEvent event) {
        View view = views.get(event.getPlayer().getUniqueId());
        if (view != null && event.getChunk().getWorld().getUID().equals(view.world)) {
            view.chunks.remove(Chunk.getChunkKey(event.getChunk().getX(), event.getChunk().getZ()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        if (!enabled() || !isContainer(block.getType())) {
            return;
        }
        long key = Chunk.getChunkKey(block.getX() >> 4, block.getZ() >> 4);
        for (Player player : block.getWorld().getPlayers()) {
            if (player.isChunkSent(key)) {
                view(player).chunks.computeIfAbsent(key, k -> new HashMap<>())
                        .put(Position.block(block.getX(), block.getY(), block.getZ()), new Container());
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        views.remove(event.getPlayer().getUniqueId());
    }

    /** Läuft jeden Tick; jeder Spieler ist alle 10 Ticks dran. */
    @Override
    public void run() {
        ticks++;
        int index = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if ((ticks + index++) % 10 == 0 && views.containsKey(player.getUniqueId())) {
                // Alle 5 Sekunden neu senden, falls ein Server-Update den echten Block gezeigt hat
                update(player, (ticks + index - 1) % 100 == 0);
            }
        }
    }

    private void update(Player player, boolean resend) {
        View view = view(player);
        World world = player.getWorld();
        boolean all = seesAll(player);
        double near = near();
        double range = plugin.getConfig().getDouble("anti-esp.container-distance", 48);
        Location eye = player.getEyeLocation();
        long now = System.currentTimeMillis();
        Map<Position, BlockData> changes = new LinkedHashMap<>();

        for (Map<Position, Container> chunk : view.chunks.values()) {
            for (Iterator<Map.Entry<Position, Container>> it = chunk.entrySet().iterator(); it.hasNext(); ) {
                var entry = it.next();
                Position position = entry.getKey();
                Container container = entry.getValue();
                int x = position.blockX();
                int y = position.blockY();
                int z = position.blockZ();
                if (!world.isChunkLoaded(x >> 4, z >> 4)) {
                    continue;
                }
                if (!isContainer(world.getType(x, y, z))) {
                    if (container.hidden) {
                        changes.put(position, world.getBlockData(x, y, z));
                    }
                    it.remove();
                    continue;
                }
                double distance = distance(eye, position);
                boolean visible = all || distance <= near
                        || (distance <= range && canSee(eye, x, y, z));
                if (visible) {
                    container.lastSeen = now;
                    if (container.hidden) {
                        container.hidden = false;
                        changes.put(position, world.getBlockData(x, y, z));
                    }
                } else if ((!container.hidden && now - container.lastSeen > 1000) || (container.hidden && resend)) {
                    container.hidden = true;
                    changes.put(position, fake(world, position));
                }
            }
        }
        send(player, changes);
    }

    private static boolean canSee(Location eye, int x, int y, int z) {
        World world = eye.getWorld();
        Sight.Wall wall = (bx, by, bz) -> (bx != x || by != y || bz != z)
                && world.isChunkLoaded(bx >> 4, bz >> 4) && world.getType(bx, by, bz).isOccluding();
        // Mitte jeder Seite und die vier oberen Ecken, jeweils knapp außerhalb des Blocks
        double[][] points = {
                {-0.02, 0.5, 0.5}, {1.02, 0.5, 0.5}, {0.5, 1.02, 0.5}, {0.5, -0.02, 0.5},
                {0.5, 0.5, -0.02}, {0.5, 0.5, 1.02},
                {0.1, 1.02, 0.1}, {0.9, 1.02, 0.1}, {0.1, 1.02, 0.9}, {0.9, 1.02, 0.9}};
        for (double[] point : points) {
            if (Sight.clear(eye.getX(), eye.getY(), eye.getZ(), x + point[0], y + point[1], z + point[2], wall)) {
                return true;
            }
        }
        return false;
    }

    private double near() {
        // Nie unter Griffweite, sonst klickt man auf einen Fake-Block
        return Math.max(6, plugin.getConfig().getDouble("anti-esp.always-visible-distance", 4));
    }

    private static double distance(Location eye, Position position) {
        double x = eye.getX() - position.blockX() - 0.5;
        double y = eye.getY() - position.blockY() - 0.5;
        double z = eye.getZ() - position.blockZ() - 0.5;
        return Math.sqrt(x * x + y * y + z * z);
    }

    private static BlockData fake(World world, Position position) {
        Material material = switch (world.getEnvironment()) {
            case NETHER -> Material.NETHERRACK;
            case THE_END -> Material.END_STONE;
            default -> position.blockY() < 0 ? Material.DEEPSLATE : Material.STONE;
        };
        return material.createBlockData();
    }

    private static void send(Player player, Map<Position, BlockData> changes) {
        if (!changes.isEmpty()) {
            player.sendMultiBlockChange(changes);
        }
    }

    public void showAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            View view = views.get(player.getUniqueId());
            if (view == null || !player.getWorld().getUID().equals(view.world)) {
                continue;
            }
            Map<Position, BlockData> changes = new LinkedHashMap<>();
            view.chunks.values().forEach(chunk -> chunk.forEach((position, container) -> {
                if (container.hidden) {
                    container.hidden = false;
                    changes.put(position, player.getWorld()
                            .getBlockData(position.blockX(), position.blockY(), position.blockZ()));
                }
            }));
            send(player, changes);
        }
    }
}
