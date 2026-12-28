package net.coreprotect.neoforge.command;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.neoforge.CoreProtectNeo;
import net.coreprotect.neoforge.compat.Mods;
import net.coreprotect.neoforge.compat.SableCompat;
import net.coreprotect.neoforge.db.Db;
import net.coreprotect.neoforge.db.Table;
import net.coreprotect.neoforge.track.Automation;
import net.coreprotect.neoforge.track.Loc;
import net.coreprotect.utility.Color;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/** Runs lookups off the server thread and prints the results. */
public final class Lookup {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z").withZone(ZoneId.systemDefault());

    public record Result(Table table, long id, int time, int user, int world, int x, int y, int z, int type, int data, int amount, int action, int rolledBack, Integer source, String message) {
    }

    public record Page(List<Result> rows, long total) {
    }

    private record Last(Query query, String title, int lines) {
    }

    private static final Map<String, Last> LAST = new HashMap<>();

    private Lookup() {
    }

    /** Tells {@code to} when machines moved items here too. */
    static void hintAutomation(CommandSourceStack to, Query automation) {
        MinecraftServer server = to.getServer();
        Db.INSTANCE.submit(c -> count(c, automation)).thenAccept(n -> server.execute(() -> {
            if (n > 0) {
                Text.line(to, Component.literal(Color.GREY + Color.ITALIC + "Machines also moved items here. Sneak and right-click to see."));
            }
        }));
    }

    static void show(CommandSourceStack to, Query query, String title, int page, int lines, Component none) {
        Automation.flushAll();
        LAST.put(to.getTextName(), new Last(query, title, lines));
        MinecraftServer server = to.getServer();
        Db.INSTANCE.submit(c -> fetch(c, query, (long) (page - 1) * lines, lines)).whenComplete((result, error) -> server.execute(() -> {
            if (error != null) {
                CoreProtectNeo.LOG.error("Lookup failed", error);
                Text.send(to, Phrase.LOOKUP_FAILED, String.valueOf(error.getMessage()));
                return;
            }
            print(to, server, title, page, lines, result, none);
        }));
    }

    /** For the GUI: the same lookup, without printing it. */
    public static CompletableFuture<Page> run(Query query, int page, int lines) {
        Automation.flushAll();
        return Db.INSTANCE.submit(c -> fetch(c, query, (long) (page - 1) * lines, lines));
    }

    static void page(CommandSourceStack to, String spec) {
        Last last = LAST.get(to.getTextName());
        if (last == null) {
            Text.send(to, Phrase.LOOKUP_PREVIOUS_MISSING);
            return;
        }
        String[] parts = spec.split(":");
        int page = Math.max(1, Integer.parseInt(parts[0]));
        int lines = parts.length > 1 ? Math.min(200, Math.max(1, Integer.parseInt(parts[1]))) : last.lines;
        show(to, last.query, last.title, page, lines, Component.literal(Phrase.build(Phrase.NO_RESULTS_PAGE, Selector.FIRST)));
    }

    static void count(CommandSourceStack to, Query query) {
        MinecraftServer server = to.getServer();
        Db.INSTANCE.submit(c -> count(c, query)).whenComplete((n, error) -> server.execute(() -> {
            if (error != null) {
                Text.send(to, Phrase.LOOKUP_FAILED, String.valueOf(error.getMessage()));
            }
            else {
                Text.send(to, Phrase.LOOKUP_ROWS_FOUND, String.format("%,d", n), n == 1 ? Selector.FIRST : Selector.SECOND);
            }
        }));
    }

    private static long count(Connection c, Query q) throws SQLException {
        long total = 0;
        try (Statement s = c.createStatement()) {
            for (Table t : q.kinds.keySet()) {
                try (ResultSet r = s.executeQuery("SELECT COUNT(*) FROM " + t.table() + " WHERE " + q.where(t))) {
                    if (r.next()) {
                        total += r.getLong(1);
                    }
                }
            }
        }
        return total;
    }

    private static Page fetch(Connection c, Query q, long offset, int limit) throws SQLException {
        List<Result> rows = new ArrayList<>();
        String sql = q.kinds.keySet().stream().map(t -> {
            String columns = switch (t) {
                case BLOCK -> "type, data, 0 AS amount, action, rolled_back, source, NULL AS message";
                case CONTAINER -> "type, slot AS data, amount, action, rolled_back, source, NULL AS message";
                case ITEM -> "type, 0 AS data, amount, action, rolled_back, source, NULL AS message";
                case ENTITY -> "type, 0 AS data, 0 AS amount, action, rolled_back, source, NULL AS message";
                case SESSION -> "0 AS type, 0 AS data, 0 AS amount, action, 0 AS rolled_back, NULL AS source, NULL AS message";
                default -> "0 AS type, 0 AS data, 0 AS amount, 0 AS action, 0 AS rolled_back, NULL AS source, message";
            };
            return "SELECT " + t.ordinal() + " AS kind, rowid, time, user_id, wid, x, y, z, " + columns + " FROM " + t.table() + " WHERE " + q.where(t);
        }).collect(Collectors.joining(" UNION ALL "));
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql + " ORDER BY rowid DESC LIMIT " + limit + " OFFSET " + offset)) {
            while (r.next()) {
                int source = r.getInt(14);
                rows.add(new Result(Table.values()[r.getInt(1)], r.getLong(2), r.getInt(3), r.getInt(4), r.getInt(5), r.getInt(6), r.getInt(7), r.getInt(8), r.getInt(9), r.getInt(10), r.getInt(11), r.getInt(12), r.getInt(13), source == 0 ? null : source, r.getString(15)));
            }
        }
        return new Page(rows, offset == 0 && rows.size() < limit ? rows.size() : count(c, q));
    }

    private static void print(CommandSourceStack to, MinecraftServer server, String title, int page, int lines, Page result, Component none) {
        if (result.rows.isEmpty()) {
            Text.send(to, none.getString());
            return;
        }
        Text.header(to, title);
        String lastPlace = null;
        for (Result r : result.rows) {
            Text.line(to, line(r));
            String place = r.world + "/" + r.x + "/" + r.y + "/" + r.z;
            if (!place.equals(lastPlace)) {
                Text.line(to, place(server, r));
                lastPlace = place;
            }
        }
        long pages = (result.total + lines - 1) / lines;
        if (pages > 1) {
            MutableComponent nav = Component.literal(Color.WHITE + "-----\n");
            if (page > 1) {
                nav.append(Component.literal(Color.GREY + "◀ ").withStyle(s -> s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/co l " + (page - 1)))));
            }
            nav.append(Component.literal(Color.DARK_AQUA + Phrase.build(Phrase.LOOKUP_PAGE, page + "/" + pages)));
            if (page < pages) {
                nav.append(Component.literal(Color.GREY + " ▶").withStyle(s -> s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/co l " + (page + 1)))));
            }
            Text.line(to, nav);
        }
    }

    static MutableComponent line(Result r) {
        boolean undone = (r.rolledBack & 1) != 0 || (r.rolledBack & 2) != 0;
        String strike = undone ? Color.STRIKETHROUGH : "";
        MutableComponent out = Component.literal(Color.GREY + Text.since(r.time)).withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(DATE.format(Instant.ofEpochSecond(r.time))))));
        String user = Color.DARK_AQUA + strike + Db.INSTANCE.userName(r.user) + (r.source == null ? "" : Color.GREY + strike + " (" + Text.shorten(Db.INSTANCE.materials.name(r.source)) + ")") + Color.WHITE + strike;
        String type = Color.DARK_AQUA + strike + Text.shorten(r.table == Table.ENTITY ? Db.INSTANCE.entities.name(r.type) : Db.INSTANCE.materials.name(r.type)) + Color.WHITE + strike;
        String amount = "x" + r.amount;
        String text = switch (r.table) {
            case BLOCK -> switch (r.action) {
                case 0 -> Phrase.build(Phrase.LOOKUP_BLOCK, user, type, Selector.SECOND);
                case 1 -> Phrase.build(Phrase.LOOKUP_BLOCK, user, type, Selector.FIRST);
                case 6 -> user + " modified " + type + ".";
                case 7 -> user + " set " + r.data + " blocks in motion as a contraption.";
                case 8 -> user + " settled a contraption of " + r.data + " blocks.";
                default -> Phrase.build(Phrase.LOOKUP_INTERACTION, user, type, Selector.FIRST);
            };
            case CONTAINER -> Phrase.build(Phrase.LOOKUP_CONTAINER, user, amount, type, (r.action & 1) == 1 ? Selector.FIRST : Selector.SECOND);
            case ITEM -> switch (r.action) {
                case 4 -> user + " put on " + type + ".";
                case 5 -> user + " took off " + type + ".";
                default -> Phrase.build(Phrase.LOOKUP_ITEM, user, amount, type, r.action == 1 ? Selector.FIRST : Selector.SECOND);
            };
            case ENTITY -> switch (r.action) {
                case 3 -> Phrase.build(Phrase.LOOKUP_INTERACTION, user, type, Selector.SECOND);
                case 4 -> Phrase.build(Phrase.LOOKUP_ENTITY_SPAWN, user, type);
                default -> user + " modified " + type + ".";
            };
            case SESSION -> Phrase.build(Phrase.LOOKUP_LOGIN, user, r.action == 1 ? Selector.FIRST : Selector.SECOND);
            default -> user + ": " + r.message;
        };
        String sign = switch (r.table) {
            case CONTAINER -> (r.action & 1) == 1 ? Color.GREEN + "+" : Color.RED + "-";
            case BLOCK -> r.action == 1 ? Color.GREEN + "+" : r.action == 0 ? Color.RED + "-" : Color.WHITE + "~";
            case ITEM -> r.action == 1 || r.action == 4 ? Color.GREEN + "+" : Color.RED + "-";
            default -> Color.WHITE + "-";
        };
        MutableComponent body = Component.literal(" " + sign + " " + Color.WHITE + strike + text);
        if (r.table == Table.BLOCK && r.action != 7 && r.action != 8) {
            String state = Db.INSTANCE.blockData.name(r.data);
            body.withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(state + (undone ? "\n" + Phrase.build(Phrase.LOOKUP_TOOLTIP_ROLLED_BACK) : "")))));
        }
        return out.append(body);
    }

    private static MutableComponent place(MinecraftServer server, Result r) {
        String world = Db.INSTANCE.worlds.name(r.world);
        Loc loc = new Loc(world, r.x, r.y, r.z);
        String where = r.x + "/" + r.y + "/" + r.z;
        String label = "/" + Text.shorten(Loc.dimension(world));
        if (loc.onShip()) {
            ServerLevel level = Loc.level(server, world);
            label = Mods.SABLE && level != null ? " on ship " + SableCompat.name(level, world) : " on a ship";
        }
        return Component.literal(Color.GREY + "      ^ " + Color.ITALIC + "(x" + where.replace("/", "/").replaceFirst("/", "/y").replaceFirst("/(?=[^/]*$)", "/z") + label + ")").withStyle(s -> s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/co tp " + r.world + " " + r.x + " " + r.y + " " + r.z)));
    }
}
