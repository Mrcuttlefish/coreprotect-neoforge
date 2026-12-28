package net.coreprotect.neoforge.gui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.coreprotect.language.Phrase;
import net.coreprotect.neoforge.CoreProtectNeo;
import net.coreprotect.neoforge.Perms;
import net.coreprotect.neoforge.Settings;
import net.coreprotect.neoforge.command.CoCommand;
import net.coreprotect.neoforge.command.GuiSource;
import net.coreprotect.neoforge.command.Inspector;
import net.coreprotect.neoforge.command.Lookup;
import net.coreprotect.neoforge.command.Query;
import net.coreprotect.neoforge.compat.Mods;
import net.coreprotect.neoforge.compat.SableCompat;
import net.coreprotect.neoforge.db.Db;
import net.coreprotect.neoforge.db.Table;
import net.coreprotect.neoforge.track.Loc;
import net.coreprotect.neoforge.track.Tracker;
import net.coreprotect.protocol.Packets;
import net.coreprotect.protocol.Packets.Entry;
import net.coreprotect.protocol.Packets.Kind;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Answers the optional client GUI. Requests go through the same parser, limits and permission checks as the /co command, here on the
 * server and every time: what the client believes it may do is never trusted. Server thread only.
 */
public final class Gui {

    private static final Set<String> COMMANDS = Set.of("rb", "rs", "undo", "apply", "cancel", "tp");
    /** Requests a player may send in a burst; one is given back every {@link #REFILL} ticks. */
    private static final int BURST = 20;
    private static final int REFILL = 5;

    private static final class Session {
        int tokens = BURST;
        int refilled;
        boolean searching;
        CustomPacketPayload next; // the newest search made while another was still running
    }

    private static final Map<UUID, Session> SESSIONS = new HashMap<>();

    private Gui() {
    }

    public static void reset() {
        SESSIONS.clear();
    }

    public static void handle(ServerPlayer player, CustomPacketPayload packet) {
        Session s = SESSIONS.computeIfAbsent(player.getUUID(), k -> new Session());
        int now = player.server.getTickCount();
        int back = (now - s.refilled) / REFILL;
        if (back > 0 || now < s.refilled) {
            s.tokens = Math.min(BURST, s.tokens + Math.max(0, back));
            s.refilled = now;
        }
        if (s.tokens <= 0) {
            return;
        }
        s.tokens--;
        switch (packet) {
            case Packets.Hello h -> send(player, new Packets.Access(Perms.all(player), Settings.MAX_RADIUS.get(), Mods.SABLE, Db.INSTANCE.isRunning()));
            case Packets.Search q -> search(player, s, q);
            case Packets.Inspect i -> search(player, s, i);
            case Packets.Act a -> act(player, a.command());
            default -> {
            }
        }
    }

    private static void send(ServerPlayer player, CustomPacketPayload packet) {
        if (!player.hasDisconnected() && player.connection.hasChannel(packet.type())) {
            PacketDistributor.sendToPlayer(player, packet);
        }
    }

    // --- looking ---

    private static void fail(ServerPlayer player, int request, String error) {
        send(player, new Packets.Results(request, error, "", 0, 1, Tracker.now(), List.of()));
    }

    /** @return the node this request needs */
    private static String node(CustomPacketPayload packet) {
        return packet instanceof Packets.Inspect ? "inspect" : "lookup";
    }

    private static void search(ServerPlayer player, Session session, CustomPacketPayload packet) {
        int request = packet instanceof Packets.Search q ? q.request() : ((Packets.Inspect) packet).request();
        int page = packet instanceof Packets.Search q ? q.page() : ((Packets.Inspect) packet).page();
        int size = packet instanceof Packets.Search q ? q.size() : ((Packets.Inspect) packet).size();
        if (!Perms.has(player, node(packet))) {
            fail(player, request, Phrase.build(Phrase.NO_PERMISSION));
            return;
        }
        if (!Db.INSTANCE.isRunning()) {
            fail(player, request, Phrase.build(Phrase.CORE_NOT_READY));
            return;
        }
        if (session.searching) {
            session.next = packet; // one lookup at a time per player
            return;
        }
        int from = Math.max(1, Math.min(page, 1_000_000));
        int rows = Math.max(1, Math.min(size, Packets.MAX_ROWS));
        Query query;
        String pinned = "";
        try {
            if (packet instanceof Packets.Inspect i) {
                ServerLevel level = player.serverLevel();
                // Inspecting means clicking a block, so it has to be one the player could click.
                if (!level.isLoaded(i.pos()) || !player.canInteractWithBlock(i.pos(), 16)) {
                    fail(player, request, "That block is too far away to inspect.");
                    return;
                }
                query = Query.at(level, Inspector.halves(i.pos(), level.getBlockState(i.pos())), Map.of(Table.BLOCK, Set.of(0, 1, 2, 6, 7, 8), Table.CONTAINER, Set.of(0, 1, 2, 3), Table.ENTITY, Set.of(3, 4, 5)));
            }
            else {
                pinned = ((Packets.Search) packet).query().trim();
                query = Query.parse(player.createCommandSourceStack(), ("lookup " + pinned).trim().split("\\s+"), Query.Use.LOOKUP);
                if (query.ship != null) {
                    pinned = pinned.replaceAll("(?i)(^|\\s)r:#ship(?=\\s|$)", "$1r:#ship=" + query.ship);
                }
                else if (pinned.matches("(?i)(.*\\s)?r:[0-9].*") && !pinned.matches("(?i)(.*\\s)?c:.*")) {
                    // A rollback of these results must cover the same place, wherever the player has walked by then.
                    BlockPos at = player.blockPosition();
                    pinned += " c:" + at.getX() + "," + at.getY() + "," + at.getZ();
                }
            }
        }
        catch (Query.Problem e) {
            fail(player, request, e.getMessage());
            return;
        }
        String asked = pinned;
        session.searching = true;
        MinecraftServer server = player.server;
        Lookup.run(query, from, rows).whenComplete((found, error) -> server.execute(() -> {
            session.searching = false;
            if (player.hasDisconnected()) {
                return;
            }
            if (error != null) {
                CoreProtectNeo.LOG.error("Lookup failed", error);
                fail(player, request, Phrase.build(Phrase.LOOKUP_FAILED, String.valueOf(error.getMessage())));
            }
            else if (!Perms.has(player, node(packet))) {
                fail(player, request, Phrase.build(Phrase.NO_PERMISSION)); // taken away while the database was busy
            }
            else {
                List<Entry> out = new ArrayList<>(found.rows().size());
                Map<Integer, String> ships = new HashMap<>();
                for (Lookup.Result r : found.rows()) {
                    out.add(entry(server, r, ships));
                }
                send(player, new Packets.Results(request, "", asked, found.total(), from, Tracker.now(), out));
            }
            CustomPacketPayload next = session.next;
            session.next = null;
            if (next != null) {
                search(player, session, next);
            }
        }));
    }

    private static Entry entry(MinecraftServer server, Lookup.Result r, Map<Integer, String> ships) {
        Db db = Db.INSTANCE;
        String world = db.worlds.name(r.world());
        BlockPos pos = new BlockPos(r.x(), r.y(), r.z());
        BlockPos real = pos;
        String ship = "";
        if (Loc.isShip(world)) {
            ServerLevel level = Loc.level(server, world);
            real = Mods.SABLE && level != null ? SableCompat.resolve(level, new Loc(world, r.x(), r.y(), r.z())) : null;
            ship = ships.computeIfAbsent(r.world(), w -> Mods.SABLE && level != null ? SableCompat.name(level, world) : "?");
        }
        Kind kind = Kind.valueOf(r.table().name());
        boolean typed = kind.ordinal() <= Kind.ENTITY.ordinal();
        String type = !typed ? "" : kind == Kind.ENTITY ? db.entities.name(r.type()) : db.materials.name(r.type());
        boolean contraption = kind == Kind.BLOCK && r.action() >= 7;
        String detail = kind == Kind.BLOCK && !contraption ? db.blockData.name(r.data()) : r.message() == null ? "" : r.message();
        if (detail.length() > 512) {
            detail = detail.substring(0, 511) + "…";
        }
        return new Entry(r.id(), r.time(), db.userName(r.user()), r.source() == null ? "" : db.materials.name(r.source()), kind, r.action(), type, contraption ? r.data() : r.amount(), detail, r.rolledBack() != 0, r.world(), pos,
                Loc.dimension(world), real, ship);
    }

    // --- acting ---

    private static void act(ServerPlayer player, String command) {
        String line = command.trim();
        String name = line.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (!COMMANDS.contains(name)) {
            return; // nothing the GUI ever sends
        }
        // Leave the same trace as the command typed in chat would.
        if (Settings.COMMANDS.get()) {
            Tracker.textRow(Table.COMMAND, player, player.blockPosition(), "/co " + line);
        }
        CoreProtectNeo.LOG.info("{} issued server command: /co {} (GUI)", player.getGameProfile().getName(), line);
        CommandSourceStack source = player.createCommandSourceStack().withSource(new GuiSource(player));
        if (CoCommand.run(source, line) == 0) {
            send(player, new Packets.Message(Packets.Message.State.STOPPED, ""));
        }
    }
}
