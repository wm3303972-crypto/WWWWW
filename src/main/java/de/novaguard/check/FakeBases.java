package de.novaguard.check;

import de.novaguard.BaseLayout;
import de.novaguard.NovaGuard;
import de.novaguard.PlayerData;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.math.Position;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Falsche Basen tief im Gestein. Es gibt sie nur auf dem Bildschirm des Spielers, und ohne
 * Freecam, ESP oder X-Ray kann man sie nicht sehen. Kommt man nah heran, verschwinden sie.
 */
public final class FakeBases implements Listener, Runnable {

    private static final class Base {
        UUID world;
        int x;
        int y;
        int z;
        int width;
        int height;
        int depth;
        final Map<Position, BlockData> blocks = new LinkedHashMap<>();
        final Deque<Vector> trail = new ArrayDeque<>();
        long created;
        long lastMined;
        double startDistance;
        int mined;
    }

    private final NovaGuard plugin;
    private final Map<UUID, List<Base>> bases = new HashMap<>();
    private final Map<UUID, Long> lastSpawn = new HashMap<>();
    private int runs;

    public FakeBases(NovaGuard plugin) {
        this.plugin = plugin;
    }

    /** Läuft alle 5 Ticks. */
    @Override
    public void run() {
        var config = plugin.getConfig();
        if (!config.getBoolean("fake-bases.enabled", true)) {
            removeAll();
            return;
        }
        boolean refresh = ++runs % 20 == 0; // alle 5 Sekunden
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            List<Base> list = bases.computeIfAbsent(player.getUniqueId(), id -> new ArrayList<>());
            for (Base base : new ArrayList<>(list)) {
                update(player, list, base, refresh, now);
            }

            long interval = config.getLong("fake-bases.spawn-interval-seconds", 30) * 1000;
            boolean survival = player.getGameMode() == GameMode.SURVIVAL
                    || player.getGameMode() == GameMode.ADVENTURE;
            if (survival && !plugin.isBypassing(player)
                    && list.size() < config.getInt("fake-bases.per-player", 2)
                    && now - lastSpawn.getOrDefault(player.getUniqueId(), 0L) >= interval) {
                lastSpawn.put(player.getUniqueId(), now);
                spawn(player);
            }
        }
    }

    private void update(Player player, List<Base> list, Base base, boolean refresh, long now) {
        if (!player.getWorld().getUID().equals(base.world)) {
            list.remove(base); // der Client hat die alte Welt schon verworfen
            return;
        }
        var config = plugin.getConfig();
        double distance = distance(player.getEyeLocation(), base);
        if (distance <= config.getDouble("fake-bases.vanish-distance", 6)) {
            restore(player, base);
            list.remove(base);
            judge(player, base, now);
            return;
        }
        long lifetime = config.getLong("fake-bases.lifetime-minutes", 10) * 60_000;
        boolean tooFar = distance > config.getDouble("fake-bases.max-distance", 56) + 64;
        if (tooFar || now - base.created > lifetime || (refresh && !stillBuried(player.getWorld(), base))) {
            restore(player, base);
            list.remove(base);
        } else if (refresh) {
            player.sendMultiBlockChange(base.blocks);
        }
    }

    /**
     * Baut eine neue Fake-Base für den Spieler.
     *
     * @return die Mitte der Base oder null, wenn gerade kein passender Platz da ist
     */
    public Location spawn(Player player) {
        World world = player.getWorld();
        boolean nether = world.getEnvironment() == World.Environment.NETHER;
        if (world.getEnvironment() == World.Environment.THE_END
                || (nether && !plugin.getConfig().getBoolean("fake-bases.nether", true))) {
            return null;
        }
        double min = plugin.getConfig().getDouble("fake-bases.min-distance", 28);
        double max = Math.max(min + 1, plugin.getConfig().getDouble("fake-bases.max-distance", 56));
        ThreadLocalRandom random = ThreadLocalRandom.current();
        Location from = player.getLocation();
        List<Base> list = bases.computeIfAbsent(player.getUniqueId(), id -> new ArrayList<>());

        for (int attempt = 0; attempt < 16; attempt++) {
            // Nicht in Blickrichtung, damit niemand beim Geradeaus-Graben zufällig hineinläuft
            double yaw = Math.toRadians(from.getYaw() + random.nextInt(60, 301));
            double reach = random.nextDouble(min, max);
            int lowest = nether ? 8 : world.getMinHeight() + 6;
            int highest = nether ? 100 : 40;
            int wanted = !nether && from.getBlockY() > 50
                    ? random.nextInt(-40, 31)
                    : from.getBlockY() + random.nextInt(-12, 9);

            BaseLayout.Plan plan = BaseLayout.plan(random.nextInt(BaseLayout.variants()), random.nextInt(4), nether);
            Base base = new Base();
            base.world = world.getUID();
            base.width = plan.width();
            base.height = plan.height();
            base.depth = plan.depth();
            base.x = (int) Math.floor(from.getX() - Math.sin(yaw) * reach) - base.width / 2;
            base.z = (int) Math.floor(from.getZ() + Math.cos(yaw) * reach) - base.depth / 2;
            base.y = Math.max(lowest, Math.min(highest, wanted));

            if (overlaps(list, base) || !sentTo(player, base) || !stillBuried(world, base)) {
                continue;
            }
            for (BaseLayout.Cell cell : plan.cells()) {
                base.blocks.put(Position.block(base.x + cell.x(), base.y + cell.y(), base.z + cell.z()),
                        Bukkit.createBlockData("minecraft:" + cell.block()));
            }
            base.created = System.currentTimeMillis();
            base.startDistance = distance(player.getEyeLocation(), base);
            list.add(base);
            player.sendMultiBlockChange(base.blocks);
            return new Location(world, base.x + base.width / 2.0, base.y + 1, base.z + base.depth / 2.0);
        }
        return null;
    }

    private static boolean overlaps(List<Base> list, Base base) {
        for (Base other : list) {
            if (Math.abs(other.x - base.x) < 14 && Math.abs(other.z - base.z) < 14
                    && Math.abs(other.y - base.y) < 8) {
                return true;
            }
        }
        return false;
    }

    private static boolean sentTo(Player player, Base base) {
        for (int x = (base.x - 1) >> 4; x <= (base.x + base.width) >> 4; x++) {
            for (int z = (base.z - 1) >> 4; z <= (base.z + base.depth) >> 4; z++) {
                if (!player.getWorld().isChunkLoaded(x, z) || !player.isChunkSent(Chunk.getChunkKey(x, z))) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Rundherum nur massives Naturgestein, und innen keine wertvollen Erze. */
    private static boolean stillBuried(World world, Base base) {
        for (int x = base.x - 1; x <= base.x + base.width; x++) {
            for (int z = base.z - 1; z <= base.z + base.depth; z++) {
                if (!world.isChunkLoaded(x >> 4, z >> 4)) {
                    return false;
                }
                for (int y = base.y - 1; y <= base.y + base.height; y++) {
                    Material type = world.getType(x, y, z);
                    boolean inside = x >= base.x && x < base.x + base.width && z >= base.z
                            && z < base.z + base.depth && y >= base.y && y < base.y + base.height;
                    // Beim Verschwinden wird der echte Block geschickt: das darf keine Erze verraten
                    if (!natural(type) || (inside && valuable(type))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean valuable(Material type) {
        return Tag.DIAMOND_ORES.isTagged(type) || Tag.EMERALD_ORES.isTagged(type)
                || Tag.GOLD_ORES.isTagged(type) || type == Material.ANCIENT_DEBRIS;
    }

    private static boolean natural(Material type) {
        return Tag.BASE_STONE_OVERWORLD.isTagged(type) || Tag.BASE_STONE_NETHER.isTagged(type)
                || Tag.DIRT.isTagged(type) || valuable(type)
                || Tag.COAL_ORES.isTagged(type) || Tag.IRON_ORES.isTagged(type)
                || Tag.COPPER_ORES.isTagged(type) || Tag.REDSTONE_ORES.isTagged(type)
                || Tag.LAPIS_ORES.isTagged(type) || type == Material.GRAVEL || type == Material.SANDSTONE
                || type == Material.CALCITE || type == Material.SOUL_SAND || type == Material.SOUL_SOIL
                || type == Material.NETHER_QUARTZ_ORE || type == Material.MAGMA_BLOCK;
    }

    private static double distance(Location eye, Base base) {
        double x = Math.max(0, Math.max(base.x - eye.getX(), eye.getX() - (base.x + base.width)));
        double y = Math.max(0, Math.max(base.y - eye.getY(), eye.getY() - (base.y + base.height)));
        double z = Math.max(0, Math.max(base.z - eye.getZ(), eye.getZ() - (base.z + base.depth)));
        return Math.sqrt(x * x + y * y + z * z);
    }

    private static void restore(Player player, Base base) {
        World world = player.getWorld();
        Map<Position, BlockData> real = new LinkedHashMap<>();
        for (Position position : base.blocks.keySet()) {
            if (world.isChunkLoaded(position.blockX() >> 4, position.blockZ() >> 4)) {
                real.put(position, world.getBlockData(position.blockX(), position.blockY(), position.blockZ()));
            }
        }
        player.sendMultiBlockChange(real);
    }

    /** Hat sich der Spieler gezielt dorthin gegraben? */
    private void judge(Player player, Base base, long now) {
        if (!plugin.isEnabled("fakebase") || plugin.isBypassing(player)
                || base.mined < 10 || now - base.lastMined > 30_000 || base.trail.size() < 2) {
            return;
        }
        Vector first = base.trail.peekFirst();
        Vector direction = base.trail.peekLast().clone().subtract(first);
        double[] min = {base.x - 1.5, base.y - 1.5, base.z - 1.5};
        double[] max = {base.x + base.width + 1.5, base.y + base.height + 1.5, base.z + base.depth + 1.5};
        if (direction.length() < 3 || !BaseLayout.rayHitsBox(first.getX(), first.getY(), first.getZ(),
                direction.getX(), direction.getY(), direction.getZ(), min, max)) {
            return;
        }
        PlayerData data = plugin.data(player);
        int hits = ++data.fakeBaseHits;
        data.lastAlert.remove("fakebase");
        plugin.alerts().flag(player, "fakebase", hits + ". Mal"
                + (hits == 1 ? " (kann noch Zufall sein)" : " - SEHR verdächtig")
                + ", aus " + Math.round(base.startDistance) + " Blöcken Entfernung");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        List<Base> list = bases.get(event.getPlayer().getUniqueId());
        Block block = event.getBlock();
        if (list == null || !natural(block.getType())) {
            return;
        }
        for (Base base : list) {
            if (block.getWorld().getUID().equals(base.world)) {
                base.mined++;
                base.lastMined = System.currentTimeMillis();
                base.trail.addLast(new Vector(block.getX() + 0.5, block.getY() + 0.5, block.getZ() + 0.5));
                if (base.trail.size() > 16) {
                    base.trail.removeFirst();
                }
            }
        }
    }

    /** Ein neu geschickter Chunk überschreibt die Fake-Blöcke, also noch einmal senden. */
    @EventHandler
    public void onChunk(PlayerChunkLoadEvent event) {
        List<Base> list = bases.get(event.getPlayer().getUniqueId());
        if (list == null) {
            return;
        }
        Chunk chunk = event.getChunk();
        for (Base base : list) {
            if (chunk.getWorld().getUID().equals(base.world)
                    && chunk.getX() >= base.x >> 4 && chunk.getX() <= (base.x + base.width) >> 4
                    && chunk.getZ() >= base.z >> 4 && chunk.getZ() <= (base.z + base.depth) >> 4) {
                event.getPlayer().sendMultiBlockChange(base.blocks);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        bases.remove(event.getPlayer().getUniqueId());
        lastSpawn.remove(event.getPlayer().getUniqueId());
    }

    public void removeAll() {
        bases.forEach((id, list) -> {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                list.stream().filter(base -> player.getWorld().getUID().equals(base.world))
                        .forEach(base -> restore(player, base));
            }
        });
        bases.clear();
    }
}
