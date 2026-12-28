package net.coreprotect.client;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import net.coreprotect.protocol.Packets;
import net.coreprotect.protocol.Packets.Entry;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * What the GUI knows about the current server. Nothing here grants anything: permissions are only used to hide what would be refused,
 * and everything is dropped on leaving the server or losing the permission it was fetched with.
 */
final class Session {

    static final int PAGE = 100;

    /** null until the server has answered */
    static Packets.Access access;

    // What is typed in the search fields
    static String user = "";
    static String time = "1d";
    static String radius = "20";
    static String type = "";
    static final Set<Filter> filters = new LinkedHashSet<>();

    // What is on screen
    static List<Entry> rows = List.of();
    static long total;
    static int page = 1;
    static int now;
    static String error = "";
    /** The query behind the rows, as the server understood it; rollbacks use this and not the fields. */
    static String query = "";
    /** The dimension the player was in when searching; r:20 means something else elsewhere. */
    static String searchedFrom = "";
    /** The block whose history is shown, or null for a search. */
    static BlockPos inspected;
    static boolean loading;
    static boolean searched;

    static boolean previewing;
    static boolean busy;
    static final List<String> messages = new ArrayList<>();

    private static int request;
    private static int shown;
    private static int highlight;

    private Session() {
    }

    static void reset() {
        access = null;
        clear();
        inspected = null;
        previewing = false;
        busy = false;
        messages.clear();
    }

    private static void clear() {
        rows = List.of();
        total = 0;
        page = 1;
        error = "";
        query = "";
        loading = false;
        searched = false;
        shown = highlight = -1;
        Highlights.clear();
    }

    /** @return whether the server runs a CoreProtect that can talk to this GUI */
    static boolean supported() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.hasChannel(Packets.Hello.TYPE);
    }

    static boolean may(String node) {
        return access != null && access.nodes().contains(node);
    }

    static boolean send(CustomPacketPayload packet) {
        if (!supported()) {
            return false;
        }
        PacketDistributor.sendToServer(packet);
        return true;
    }

    // --- asking ---

    static String typed() {
        StringBuilder s = new StringBuilder();
        add(s, "u:", user);
        add(s, "t:", time);
        add(s, "r:", radius);
        add(s, "i:", type);
        add(s, "a:", Filter.actions(filters));
        return s.toString();
    }

    private static void add(StringBuilder s, String key, String value) {
        String v = value.trim().replaceAll("\\s*,\\s*", ",").replaceAll("\\s+", "");
        if (!v.isEmpty()) {
            s.append(s.isEmpty() ? "" : " ").append(key).append(v);
        }
    }

    static void search() {
        inspected = null;
        messages.clear();
        Highlights.clear();
        load(typed(), 1);
    }

    static void inspect(BlockPos pos) {
        inspected = pos.immutable();
        messages.clear();
        Highlights.clear();
        load("", 1);
    }

    static void turn(int to) {
        load(query, to);
    }

    /** Fetches the same thing again. */
    static void refresh() {
        if (searched) {
            load(query, page);
            if (Highlights.active()) {
                showInWorld();
            }
        }
    }

    private static void load(String q, int to) {
        shown = ++request;
        loading = true;
        searched = true;
        error = "";
        if (to == 1) {
            rows = List.of();
            total = 0;
        }
        page = to;
        query = q;
        send(inspected != null ? new Packets.Inspect(shown, inspected, to, PAGE) : new Packets.Search(shown, q, to, PAGE));
    }

    static void showInWorld() {
        highlight = ++request;
        send(inspected != null ? new Packets.Inspect(highlight, inspected, 1, Packets.MAX_ROWS) : new Packets.Search(highlight, query, 1, Packets.MAX_ROWS));
    }

    static void act(String command) {
        messages.clear();
        busy = !command.startsWith("tp");
        send(new Packets.Act(command));
    }

    /** @return why these results cannot be rolled back as they are, as a translation key, or null */
    static String rollbackProblem() {
        Minecraft mc = Minecraft.getInstance();
        if (inspected != null || !searched || rows.isEmpty()) {
            return "rollback.search";
        }
        if (!query.contains("t:") || !query.contains("r:")) {
            return "rollback.limits"; // without r: a lookup covers everything but a rollback only the surroundings
        }
        if (mc.level == null || !mc.level.dimension().location().toString().equals(searchedFrom)) {
            return "rollback.dimension";
        }
        return null;
    }

    // --- answers ---

    static void receive(CustomPacketPayload packet) {
        Minecraft mc = Minecraft.getInstance();
        LogScreen screen = mc.screen instanceof LogScreen s ? s : null;
        switch (packet) {
            case Packets.Access a -> {
                Set<String> before = access == null ? new TreeSet<>() : access.nodes();
                boolean changed = access == null || !before.equals(a.nodes()) || access.ready() != a.ready();
                boolean lost = before.stream().anyMatch(n -> (n.startsWith("lookup") || n.equals("inspect")) && !a.nodes().contains(n));
                access = a;
                filters.removeIf(f -> !f.allowed());
                if (lost) {
                    clear();
                }
                if (changed && screen != null) {
                    screen.rebuild();
                }
            }
            case Packets.Results r when r.request() == highlight -> {
                if (r.error().isEmpty()) {
                    Highlights.set(r.rows(), r.total());
                }
                else {
                    Highlights.clear();
                    error = r.error();
                }
            }
            case Packets.Results r when r.request() == shown -> {
                loading = false;
                error = r.error();
                rows = r.rows();
                total = r.total();
                now = r.now();
                page = r.page();
                if (r.error().isEmpty()) {
                    query = r.pinned();
                    searchedFrom = mc.level == null ? "" : mc.level.dimension().location().toString();
                }
                else {
                    send(new Packets.Hello()); // perhaps a permission changed
                }
            }
            case Packets.Message m -> message(mc, screen, m);
            default -> {
            }
        }
        if (mc.screen instanceof LogScreen s) {
            s.refresh();
        }
    }

    private static void message(Minecraft mc, LogScreen screen, Packets.Message m) {
        switch (m.state()) {
            case LINE -> {
                messages.add(m.text());
                if (screen == null && mc.player != null) {
                    mc.player.displayClientMessage(net.minecraft.network.chat.Component.literal(m.text()), false);
                }
            }
            case PREVIEW -> {
                previewing = true;
                busy = false;
                if (screen != null) {
                    mc.setScreen(null); // the preview is in the world
                }
                if (mc.player != null) {
                    mc.player.displayClientMessage(CoreProtectClient.text("preview.showing", CoreProtectClient.OPEN.getTranslatedKeyMessage()), false);
                }
            }
            case CHANGED -> {
                previewing = false;
                busy = false;
                refresh();
            }
            case STOPPED -> {
                previewing = false;
                busy = false;
            }
        }
    }
}
