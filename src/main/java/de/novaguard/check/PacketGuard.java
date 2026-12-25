package de.novaguard.check;

import de.novaguard.NovaGuard;
import de.novaguard.PacketStats;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.util.ReferenceCountUtil;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Liest mit, welche Pakete ein Client schickt, und meldet auffällige. */
public final class PacketGuard implements Listener {

    private static final String HANDLER = "novaguard_packets";

    /** Kopie der Config, weil die Pakete nicht im Haupt-Thread ankommen. */
    private record Settings(boolean bad, boolean dropBad, boolean spam, int limit, int seconds, int dropAbove) {
    }

    private final class Listening extends ChannelDuplexHandler {
        private final Player player;
        private final PacketStats stats = new PacketStats();
        private volatile boolean bypass;
        private long lastBadReport;

        private Listening(Player player) {
            this.player = player;
            this.bypass = plugin.isBypassing(player);
        }

        @Override
        public void channelRead(ChannelHandlerContext context, Object message) throws Exception {
            boolean drop = false;
            try {
                drop = !bypass && inspect(this, message);
            } catch (Exception exception) {
                warnOnce("Paket konnte nicht geprüft werden: " + exception);
            }
            if (drop) {
                ReferenceCountUtil.release(message);
                return;
            }
            super.channelRead(context, message);
        }
    }

    private final NovaGuard plugin;
    private final Map<UUID, Listening> handlers = new HashMap<>();
    private volatile Settings settings;
    private volatile boolean warned;

    public PacketGuard(NovaGuard plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        var config = plugin.getConfig();
        settings = new Settings(
                plugin.isEnabled("badpackets"),
                config.getBoolean("checks.badpackets.cancel", true),
                plugin.isEnabled("packetspam"),
                config.getInt("checks.packetspam.max-per-second", 400),
                Math.max(1, config.getInt("checks.packetspam.seconds", 3)),
                config.getInt("checks.packetspam.drop-above", 2000));
    }

    public void start() {
        Bukkit.getOnlinePlayers().forEach(this::inject);
        // Rechte können sich ändern (LuckPerms), deshalb regelmäßig nachsehen
        Bukkit.getScheduler().runTaskTimer(plugin,
                () -> handlers.values().forEach(h -> h.bypass = plugin.isBypassing(h.player)), 100L, 100L);
    }

    public void stop() {
        Bukkit.getOnlinePlayers().forEach(this::remove);
    }

    /** @return null, wenn der Spieler nicht mitgelesen wird */
    public String describe(Player player) {
        Listening handler = handlers.get(player.getUniqueId());
        if (handler == null) {
            return null;
        }
        return handler.stats.lastRate() + " Pakete/s: " + handler.stats.top(6);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        inject(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        remove(event.getPlayer());
    }

    /** Läuft im Netzwerk-Thread. @return true, wenn das Paket verworfen werden soll */
    private boolean inspect(Listening handler, Object packet) throws ReflectiveOperationException {
        Settings current = settings;
        Class<?> type = packet.getClass();
        Class<?> outer = type.getEnclosingClass() == null ? type : type.getEnclosingClass();
        String name = outer.getSimpleName().replace("Serverbound", "").replace("Packet", "");

        boolean drop = false;
        if (current.spam()) {
            if (handler.stats.add(name, System.currentTimeMillis(), current.limit(), current.seconds())) {
                report(handler.player, "packetspam",
                        handler.stats.lastRate() + " Pakete/s, vor allem " + handler.stats.top(3));
            }
            // Extremer Spam (Crash-Versuch) wird verworfen
            drop = current.dropAbove() > 0 && handler.stats.current() > current.dropAbove()
                    && !name.equals("KeepAlive");
        }

        if (current.bad()) {
            String problem = problem(name, packet);
            if (problem != null) {
                long now = System.currentTimeMillis();
                if (now - handler.lastBadReport > 1000) {
                    handler.lastBadReport = now;
                    report(handler.player, "badpackets", problem);
                }
                drop |= current.dropBad();
            }
        }
        return drop;
    }

    /** Werte, die ein normaler Client nie schickt. */
    private static String problem(String name, Object packet) throws ReflectiveOperationException {
        if (name.equals("MovePlayer")) {
            if ((boolean) read(packet, "hasRot")) {
                float yaw = (float) read(packet, "yRot");
                float pitch = (float) read(packet, "xRot");
                if (!Float.isFinite(yaw) || !Float.isFinite(pitch) || Math.abs(pitch) > 90.01f) {
                    return "unmöglicher Blickwinkel (Pitch " + pitch + ")";
                }
            }
            if ((boolean) read(packet, "hasPos")) {
                for (String axis : new String[]{"x", "y", "z"}) {
                    double value = (double) read(packet, axis);
                    if (!Double.isFinite(value) || Math.abs(value) > 3.2e7) {
                        return "unmögliche Position (" + axis + " = " + value + ")";
                    }
                }
            }
        } else if (name.equals("SetCarriedItem")) {
            int slot = (int) packet.getClass().getMethod("getSlot").invoke(packet);
            if (slot < 0 || slot > 8) {
                return "ungültiger Hotbar-Platz " + slot;
            }
        }
        return null;
    }

    private void report(Player player, String check, String detail) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && !plugin.isBypassing(player)) {
                plugin.alerts().flag(player, check, detail);
            }
        });
    }

    private void inject(Player player) {
        try {
            Channel channel = channel(player);
            Listening handler = new Listening(player);
            handlers.put(player.getUniqueId(), handler);
            channel.eventLoop().execute(() -> {
                if (channel.pipeline().get(HANDLER) != null) {
                    channel.pipeline().remove(HANDLER);
                }
                if (channel.pipeline().get("packet_handler") != null) {
                    channel.pipeline().addBefore("packet_handler", HANDLER, handler);
                }
            });
        } catch (ReflectiveOperationException exception) {
            warnOnce("Paket-Prüfung geht auf dieser Server-Version nicht: " + exception);
        }
    }

    private void remove(Player player) {
        if (handlers.remove(player.getUniqueId()) == null) {
            return;
        }
        try {
            Channel channel = channel(player);
            channel.eventLoop().execute(() -> {
                if (channel.pipeline().get(HANDLER) != null) {
                    channel.pipeline().remove(HANDLER);
                }
            });
        } catch (ReflectiveOperationException exception) {
            warnOnce("Paket-Prüfung konnte nicht entfernt werden: " + exception);
        }
    }

    /** CraftPlayer -> ServerPlayer -> Verbindung -> Netty-Kanal (Paper-interne Namen). */
    private static Channel channel(Player player) throws ReflectiveOperationException {
        Object handle = player.getClass().getMethod("getHandle").invoke(player);
        Object listener = handle.getClass().getField("connection").get(handle);
        Object connection = listener.getClass().getField("connection").get(listener);
        return (Channel) connection.getClass().getField("channel").get(connection);
    }

    private static Object read(Object target, String name) throws ReflectiveOperationException {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                // in der Oberklasse weitersuchen
            }
        }
        throw new NoSuchFieldException(name);
    }

    private void warnOnce(String text) {
        if (!warned) {
            warned = true;
            plugin.getLogger().warning(text);
        }
    }
}
