package net.coreprotect.neoforge.command;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;

import net.coreprotect.command.parser.TimeParser;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.neoforge.CoreProtectNeo;
import net.coreprotect.neoforge.Perms;
import net.coreprotect.neoforge.Settings;
import net.coreprotect.neoforge.compat.Mods;
import net.coreprotect.neoforge.compat.SableCompat;
import net.coreprotect.neoforge.db.Db;
import net.coreprotect.neoforge.db.Table;
import net.coreprotect.neoforge.track.Loc;
import net.coreprotect.utility.Color;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/** The /co command, with the Bukkit edition's sub-commands and parameters. */
public final class CoCommand {

    private static final List<String> SUBCOMMANDS = List.of("help", "inspect", "lookup", "near", "rollback", "restore", "undo", "apply", "cancel", "purge", "migrate-db", "reload", "status", "tp");
    private static final List<String> ACTIONS = List.of("block", "+block", "-block", "modify", "click", "container", "+container", "-container", "automation", "inventory", "item", "+item", "-item", "curio", "kill", "spawn", "entity", "chat", "command", "sign", "session");

    private CoCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        for (String name : new String[] { "co", "core", "coreprotect" }) {
            dispatcher.register(Commands.literal(name).requires(s -> SUBCOMMAND_NODES.stream().anyMatch(n -> Perms.has(s, n))).executes(c -> run(c.getSource(), "help"))
                    .then(Commands.argument("args", StringArgumentType.greedyString()).suggests((c, b) -> suggest(c.getSource(), b)).executes(c -> run(c.getSource(), StringArgumentType.getString(c, "args")))));
        }
    }

    private static final List<String> SUBCOMMAND_NODES = List.of("inspect", "lookup", "rollback", "restore", "teleport", "purge", "reload", "status", "help");

    public static int run(CommandSourceStack source, String line) {
        String[] args = line.trim().split("\\s+");
        String sub = args[0].toLowerCase(Locale.ROOT);
        String node = switch (sub) {
            case "i", "inspect", "inspector" -> "inspect";
            case "l", "lookup", "page", "near" -> "lookup";
            case "rb", "rollback", "ro" -> "rollback";
            case "rs", "restore", "re" -> "restore";
            // These finish what was started with a rollback or a restore. Rollback checks for the one it was, and drops the preview if it is gone.
            case "undo", "apply", "cancel" -> null;
            case "purge", "migrate-db" -> "purge";
            case "reload" -> "reload";
            case "status", "stats", "version" -> "status";
            case "tp", "teleport" -> "teleport";
            default -> "help";
        };
        if (node != null && !Perms.has(source, node)) {
            Text.send(source, Phrase.NO_PERMISSION);
            return 0;
        }
        if (!Db.INSTANCE.isRunning() && !"help".equals(node) && !"status".equals(node)) {
            Text.send(source, Phrase.CORE_NOT_READY);
            return 0;
        }
        try {
            switch (sub) {
                case "i", "inspect", "inspector" -> {
                    if (!(source.getEntity() instanceof ServerPlayer player)) {
                        Text.send(source, Phrase.COMMAND_PLAYERS);
                        return 0;
                    }
                    Text.send(source, Phrase.INSPECTOR_TOGGLED, Inspector.toggle(player) ? Selector.FIRST : Selector.SECOND);
                }
                case "l", "lookup", "page" -> lookup(source, args);
                case "near" -> {
                    if (!Perms.has(source, "lookup.near")) {
                        Text.send(source, Phrase.NO_PERMISSION);
                        return 0;
                    }
                    lookup(source, new String[] { "lookup", "r:5" });
                }
                case "rb", "rollback", "ro" -> rollback(source, args, false);
                case "rs", "restore", "re" -> rollback(source, args, true);
                case "undo" -> Rollback.undo(source);
                case "apply" -> Rollback.apply(source);
                case "cancel" -> Rollback.cancel(source);
                case "purge" -> purge(source, args);
                case "migrate-db" -> migrate(source, args);
                case "reload" -> {
                    Settings.refresh();
                    CoreProtectNeo.loadLanguage();
                    Text.send(source, Phrase.RELOAD_SUCCESS);
                }
                case "status", "stats", "version" -> status(source);
                case "tp", "teleport" -> teleport(source, args);
                case "help" -> help(source);
                default -> Text.send(source, Phrase.COMMAND_NOT_FOUND, "/co " + sub);
            }
        }
        catch (Query.Problem e) {
            Text.send(source, e.getMessage());
            return 0;
        }
        return 1;
    }

    private static void lookup(CommandSourceStack source, String[] args) throws Query.Problem {
        if (args.length == 2 && args[1].matches("[0-9]{1,6}(:[0-9]{1,4})?")) {
            Lookup.page(source, args[1]);
            return;
        }
        if (args.length < 2) {
            Text.send(source, Phrase.MISSING_PARAMETERS, "/co l <params>");
            return;
        }
        Query q = Query.parse(source, args, Query.Use.LOOKUP);
        if (q.flags.contains("#count")) {
            Lookup.count(source, q);
            return;
        }
        Text.send(source, Phrase.LOOKUP_SEARCHING);
        Lookup.show(source, q, Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect"), 1, source.getEntity() == null ? 20 : 7, Component.literal(Phrase.build(Phrase.NO_RESULTS)));
    }

    private static void rollback(CommandSourceStack source, String[] args, boolean restore) throws Query.Problem {
        String word = restore ? Selector.THIRD : Selector.SECOND;
        if (args.length < 2) {
            Text.send(source, Phrase.MISSING_PARAMETERS, restore ? "/co rs <params>" : "/co rb <params>");
            return;
        }
        Query q = Query.parse(source, args, restore ? Query.Use.RESTORE : Query.Use.ROLLBACK);
        if (!q.timed) {
            Text.send(source, Phrase.MISSING_LOOKUP_TIME, word);
            return;
        }
        if (q.flags.contains("#count")) {
            Lookup.count(source, q);
            return;
        }
        Rollback.start(source, q, restore);
    }

    private static void purge(CommandSourceStack source, String[] args) throws Query.Problem {
        long[] time = TimeParser.parsePurgeTime(args);
        boolean inGame = source.getEntity() instanceof ServerPlayer;
        long minimum = inGame ? 30 * 86400L : 86400L;
        if (time[1] <= 0) {
            Text.send(source, Phrase.MISSING_PARAMETERS, "/co purge t:<time>");
            return;
        }
        if (time[1] < minimum) {
            Text.send(source, Phrase.PURGE_MINIMUM_TIME, inGame ? "30" : "24", inGame ? Selector.FIRST : Selector.SECOND);
            return;
        }
        for (int i = 1; i < args.length; i++) {
            if (!args[i].toLowerCase(Locale.ROOT).startsWith("t:") && !args[i].equalsIgnoreCase("#optimize")) {
                Text.send(source, "This edition purges by time only: /co purge t:30d [#optimize]");
                return;
            }
        }
        if (Rollback.running()) {
            Text.send(source, Phrase.ROLLBACK_IN_PROGRESS);
            return;
        }
        Text.send(source, Phrase.PURGE_STARTED, "#global");
        MinecraftServer server = source.getServer();
        purge(System.currentTimeMillis() / 1000 - time[1], Arrays.asList(args).contains("#optimize")).whenComplete((n, error) -> server.execute(() -> {
            if (error != null) {
                CoreProtectNeo.LOG.error("Purge failed", error);
                Text.send(source, Phrase.PURGE_FAILED);
            }
            else {
                Text.send(source, Phrase.PURGE_SUCCESS);
                Text.send(source, Phrase.PURGE_ROWS, String.format("%,d", n), n == 1 ? Selector.FIRST : Selector.SECOND);
            }
        }));
    }

    private static void migrate(CommandSourceStack source, String[] args) {
        if (source.getEntity() != null) {
            Text.send(source, "Run this from the server console.");
            return;
        }
        if (args.length != 2) {
            Text.send(source, Phrase.MISSING_PARAMETERS, "/co migrate-db <duckdb|sqlite|mysql>");
            return;
        }
        if (Rollback.running()) {
            Text.send(source, Phrase.ROLLBACK_IN_PROGRESS);
            return;
        }
        Text.send(source, "Copying the history to " + args[1] + ". The server can stay in use.");
        MinecraftServer server = source.getServer();
        Db.INSTANCE.migrate(args[1]).whenComplete((n, error) -> server.execute(() -> {
            if (error != null) {
                CoreProtectNeo.LOG.error("Migration failed; still using {}", Db.INSTANCE.label(), error);
                Text.send(source, "Migration failed, nothing was changed: " + error.getMessage());
            }
            else {
                Settings.setDatabaseType(Db.INSTANCE.label().toLowerCase(Locale.ROOT));
                Text.send(source, String.format("Copied %,d rows. Now using %s; the old database was left as it is.", n, Db.INSTANCE.label()));
            }
        }));
    }

    public static CompletableFuture<Long> purge(long before, boolean optimize) {
        return Db.INSTANCE.submit(c -> {
            long total = 0;
            try (java.sql.Statement s = c.createStatement()) {
                for (Table t : Table.values()) {
                    if (t.event) {
                        total += s.executeUpdate("DELETE FROM " + t.table() + " WHERE time < " + before);
                    }
                }
            }
            Db.INSTANCE.optimize(optimize);
            return total;
        });
    }

    private static void teleport(CommandSourceStack source, String[] args) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            Text.send(source, Phrase.TELEPORT_PLAYERS);
            return;
        }
        try {
            String world = Db.INSTANCE.worlds.name(Integer.parseInt(args[1]));
            ServerLevel level = Loc.level(source.getServer(), world);
            Vec3 to = new Vec3(Integer.parseInt(args[2]) + 0.5, Integer.parseInt(args[3]), Integer.parseInt(args[4]) + 0.5);
            if (level == null) {
                Text.send(source, Phrase.INVALID_WORLD);
                return;
            }
            if (Loc.isShip(world)) {
                BlockPos on = Mods.SABLE ? SableCompat.resolve(level, new Loc(world, Integer.parseInt(args[2]), Integer.parseInt(args[3]), Integer.parseInt(args[4]))) : null;
                if (on == null) {
                    Text.send(source, "That ship is not loaded, or no longer exists.");
                    return;
                }
                to = SableCompat.visible(level, on.getBottomCenter().add(0, 1, 0));
            }
            player.teleportTo(level, to.x, to.y, to.z, player.getYRot(), player.getXRot());
            Text.send(source, Phrase.TELEPORTED, String.format(Locale.ROOT, "x%.0f/y%.0f/z%.0f", to.x, to.y, to.z));
        }
        catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
            Text.send(source, "Click a location in a lookup to teleport to it.");
        }
    }

    private static void status(CommandSourceStack source) {
        Text.header(source, "CoreProtect");
        Text.line(source, Component.literal(Color.DARK_AQUA + Phrase.build(Phrase.STATUS_VERSION, Color.WHITE + "CoreProtect for NeoForge (unofficial) v" + CoreProtectNeo.version())));
        Text.line(source, Component.literal(Color.DARK_AQUA + Phrase.build(Phrase.STATUS_DATABASE, Color.WHITE + Db.INSTANCE.label() + (Db.INSTANCE.isRunning() ? "" : " (not running)"))));
        if (Db.INSTANCE.problem() != null) {
            Text.line(source, Component.literal(Color.RED + "Database problem: " + Db.INSTANCE.problem()));
        }
        if (Db.INSTANCE.droppedRows() > 0) {
            Text.line(source, Component.literal(Color.RED + "Rows lost because the queue was full: " + Db.INSTANCE.droppedRows()));
        }
        int queued = Db.INSTANCE.queued();
        Text.line(source, Component.literal(Color.DARK_AQUA + Phrase.build(Phrase.STATUS_CONSUMER, Color.WHITE + queued, queued == 1 ? Selector.FIRST : Selector.SECOND)));
        for (Object[] mod : new Object[][] { { "Create", Mods.CREATE }, { "Sable / Create Aeronautics", Mods.SABLE }, { "Sophisticated Backpacks", Mods.BACKPACKS }, { "Curios", Mods.CURIOS } }) {
            Text.line(source, Component.literal(Color.DARK_AQUA + Phrase.build(Phrase.STATUS_INTEGRATION, (String) mod[0], (boolean) mod[1] ? Selector.FIRST : Selector.SECOND)));
        }
    }

    private static void help(CommandSourceStack source) {
        Text.header(source, Phrase.build(Phrase.HELP_HEADER, "CoreProtect"));
        String[][] lines = { { "/co inspect", Phrase.build(Phrase.HELP_INSPECT_COMMAND) }, { "/co lookup <params>", Phrase.build(Phrase.HELP_LOOKUP_COMMAND) }, { "/co near", Phrase.build(Phrase.HELP_NEAR_COMMAND) },
                { "/co rollback <params>", Phrase.build(Phrase.HELP_ROLLBACK_COMMAND) }, { "/co restore <params>", Phrase.build(Phrase.HELP_RESTORE_COMMAND) }, { "/co undo", Phrase.build(Phrase.HELP_UNDO_COMMAND) },
                { "/co purge t:<time>", Phrase.build(Phrase.HELP_PURGE_COMMAND) }, { "/co status", Phrase.build(Phrase.HELP_STATUS_COMMAND) }, { "/co migrate-db <type>", "Switch between duckdb, sqlite and mysql, keeping the history (console)" }, { "/co reload", Phrase.build(Phrase.HELP_RELOAD_COMMAND) },
                { "u:<user>", "Player, or a source such as #creeper or #create:mechanical_drill" }, { "t:<time>", "2h, 5d12h, 1h-2h" }, { "r:<radius>", "10, 20x5x20, #global, #world_nether, #ship" },
                { "a:<action>", String.join(" ", ACTIONS) }, { "i: / e:", "Include or exclude: chest, create:shaft, create:*" }, { "#flags", "#preview #count #force" } };
        for (String[] l : lines) {
            Text.line(source, Component.literal(Color.DARK_AQUA + l[0] + Color.WHITE + " - " + l[1]));
        }
    }

    private static CompletableFuture<Suggestions> suggest(CommandSourceStack source, SuggestionsBuilder builder) {
        String typed = builder.getRemaining();
        int start = typed.lastIndexOf(' ') + 1;
        String word = typed.substring(start).toLowerCase(Locale.ROOT);
        SuggestionsBuilder b = builder.createOffset(builder.getStart() + start);
        List<String> options = new ArrayList<>();
        if (start == 0) {
            options.addAll(SUBCOMMANDS);
        }
        else if (word.startsWith("a:")) {
            ACTIONS.forEach(a -> options.add("a:" + a));
        }
        else if (word.startsWith("u:")) {
            int comma = word.lastIndexOf(',');
            String head = comma < 0 ? "u:" : typed.substring(start, start + comma + 1);
            if (Perms.has(source, "lookup") || Perms.has(source, "rollback") || Perms.has(source, "restore")) {
                Db.INSTANCE.userNames().forEach(n -> options.add(head + n));
            }
        }
        else if (word.startsWith("r:")) {
            options.addAll(List.of("r:10", "r:#global", "r:#ship"));
            source.getServer().getAllLevels().forEach(l -> options.add("r:#" + l.dimension().location()));
        }
        else if (word.startsWith("t:")) {
            options.addAll(List.of("t:1h", "t:1d", "t:7d"));
        }
        else if (word.startsWith("i:") || word.startsWith("e:")) {
            String head = word.substring(0, 2);
            String text = word.substring(2);
            if (text.length() > 1) {
                BuiltInRegistries.BLOCK.keySet().stream().map(Object::toString).filter(n -> n.contains(text)).limit(50).forEach(n -> options.add(head + n));
                BuiltInRegistries.ENTITY_TYPE.keySet().stream().map(Object::toString).filter(n -> n.contains(text)).limit(20).forEach(n -> options.add(head + n));
                options.forEach(b::suggest);
                return b.buildFuture();
            }
        }
        else if (word.startsWith("#")) {
            options.addAll(List.of("#preview", "#count", "#force", "#optimize"));
        }
        else {
            options.addAll(List.of("u:", "t:", "r:", "a:", "i:", "e:", "#preview", "#count"));
        }
        options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(word)).limit(60).forEach(b::suggest);
        return b.buildFuture();
    }
}
