package net.coreprotect.neoforge.command;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import net.coreprotect.command.parser.TimeParser;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.neoforge.Perms;
import net.coreprotect.neoforge.Settings;
import net.coreprotect.neoforge.compat.Mods;
import net.coreprotect.neoforge.compat.SableCompat;
import net.coreprotect.neoforge.db.Db;
import net.coreprotect.neoforge.db.Table;
import net.coreprotect.neoforge.track.Loc;
import net.coreprotect.neoforge.track.Moves;
import net.coreprotect.neoforge.track.Moves.Area;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** The parameters of a lookup, rollback, restore or purge, and the SQL conditions they stand for. All values are numbers by the time they reach SQL. */
public final class Query {

    /** Something the user typed wrong; the message is shown as is. */
    public static final class Problem extends Exception {
        private static final long serialVersionUID = 1L;

        Problem(String message) {
            super(message, null, false, false);
        }
    }

    public enum Use {
        LOOKUP(Selector.FIRST), ROLLBACK(Selector.SECOND), RESTORE(Selector.THIRD);

        final String selector;

        Use(String selector) {
            this.selector = selector;
        }
    }

    public final Map<Table, Set<Integer>> kinds = new EnumMap<>(Table.class);
    public final Set<String> flags = new HashSet<>();
    public boolean inventory;
    public String users = "";
    public String time = "";
    public String place = "";
    /** The ship meant by r:#ship. */
    public String ship;
    long from;
    long to = Integer.MAX_VALUE;
    boolean timed;
    boolean userGiven;
    List<Area> areas; // null: everywhere
    private Set<Integer> userIds;
    private Set<Integer> sourceIds;
    private final Set<Integer> notUsers = new HashSet<>();
    private final Set<Integer> notSources = new HashSet<>();
    private final List<Predicate<String>> include = new ArrayList<>();
    private final List<Predicate<String>> exclude = new ArrayList<>();

    private Query() {
    }

    /** Everything at one block, including where that block was before its ship took off. */
    public static Query at(ServerLevel level, List<BlockPos> positions, Map<Table, Set<Integer>> kinds) {
        Query q = new Query();
        q.kinds.putAll(kinds);
        List<Area> areas = new ArrayList<>();
        for (BlockPos pos : positions) {
            Loc loc = Loc.of(level, pos);
            areas.add(new Area(Db.INSTANCE.worlds.id(loc.world()), new BoundingBox(loc.pos()), Long.MAX_VALUE));
        }
        q.areas = Moves.withHistory(areas);
        return q;
    }

    public static Query parse(CommandSourceStack source, String[] args, Use use) throws Problem {
        Query q = new Query();
        String radius = null;
        BlockPos center = BlockPos.containing(source.getPosition());
        String[] actions = null;
        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            if (arg.startsWith("#")) {
                q.flags.add(arg.toLowerCase(Locale.ROOT));
                continue;
            }
            int colon = arg.indexOf(':');
            String key = colon < 0 ? "" : arg.substring(0, colon).toLowerCase(Locale.ROOT);
            String value = colon < 0 ? "" : arg.substring(colon + 1);
            if (value.isEmpty() && colon >= 0 && i + 1 < args.length) {
                value = args[++i]; // "u: Notch"
                args[i] = key + ":" + value;
                args[i - 1] = "";
            }
            switch (key) {
                case "u", "user", "users" -> q.parseUsers(value);
                case "t", "time" -> q.timed = true;
                case "r", "radius" -> radius = value.toLowerCase(Locale.ROOT);
                case "c", "coord", "coords" -> center = parseCoordinates(value, center);
                case "a", "action" -> actions = value.toLowerCase(Locale.ROOT).split(",");
                case "i", "include" -> q.parseTypes(value, q.include, false);
                case "e", "exclude" -> q.parseTypes(value, q.exclude, true);
                default -> throw new Problem(Phrase.build(Phrase.INVALID_PARAMETER, arg));
            }
        }
        if (q.timed) {
            TimeParser.ParsedTime parsed = TimeParser.parseDurationArguments(args);
            if (parsed.isInvalidTimeRange() || parsed.invalidArgument() != null) {
                throw new Problem(Phrase.build(Phrase.INVALID_PARAMETER, String.valueOf(parsed.invalidArgument())));
            }
            long[] span = parsed.sortedSeconds();
            long now = System.currentTimeMillis() / 1000;
            q.from = now - span[0];
            q.to = span[1] == 0 ? Integer.MAX_VALUE : now - span[1];
            q.time = parsed.description();
        }
        q.parseActions(actions, use);
        if (use == Use.LOOKUP) {
            q.restrict(source, actions != null);
        }
        q.parseRadius(source, radius, center, use);
        return q;
    }

    private static BlockPos parseCoordinates(String value, BlockPos base) throws Problem {
        String[] p = value.split(",");
        try {
            if (p.length == 2) {
                return new BlockPos(Integer.parseInt(p[0]), base.getY(), Integer.parseInt(p[1]));
            }
            return new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
        }
        catch (RuntimeException e) {
            throw new Problem(Phrase.build(Phrase.INVALID_PARAMETER, "c:" + value));
        }
    }

    private void parseUsers(String value) throws Problem {
        userGiven = true;
        users = value;
        userIds = new HashSet<>();
        sourceIds = new HashSet<>();
        for (String name : value.split(",")) {
            if (name.isEmpty()) {
                continue;
            }
            if (!addUser(name, userIds, sourceIds)) {
                throw new Problem(Phrase.build(Phrase.USER_NOT_FOUND, name));
            }
        }
    }

    /** "#create:deployer" also finds what a deployer did on a known player's behalf. */
    private static boolean addUser(String name, Set<Integer> ids, Set<Integer> sources) {
        Integer id = Db.INSTANCE.findUser(name);
        if (id != null) {
            ids.add(id);
        }
        Integer source = null;
        if (name.startsWith("#")) {
            String bare = name.substring(1).toLowerCase(Locale.ROOT);
            source = Db.INSTANCE.materials.find(bare.contains(":") ? bare : "minecraft:" + bare);
            if (source != null) {
                sources.add(source);
            }
        }
        return id != null || source != null;
    }

    private void parseTypes(String value, List<Predicate<String>> out, boolean usersToo) throws Problem {
        for (String raw : value.split(",")) {
            String name = raw.toLowerCase(Locale.ROOT);
            if (name.isEmpty()) {
                continue;
            }
            Predicate<String> match = matcher(name);
            boolean known = BuiltInRegistries.BLOCK.keySet().stream().map(ResourceLocation::toString).anyMatch(match) || BuiltInRegistries.ITEM.keySet().stream().map(ResourceLocation::toString).anyMatch(match)
                    || BuiltInRegistries.ENTITY_TYPE.keySet().stream().map(ResourceLocation::toString).anyMatch(match) || Db.INSTANCE.materials.all().keySet().stream().anyMatch(match);
            if (known) {
                out.add(match);
            }
            else if (!usersToo || !addUser(raw, notUsers, notSources)) {
                throw new Problem(Phrase.build(Phrase.INVALID_INCLUDE, raw));
            }
        }
    }

    /** "stone" matches any mod's stone, "create:shaft" exactly that, "create:*" the whole mod. */
    static Predicate<String> matcher(String name) {
        if (name.contains("*")) {
            String regex = Arrays.stream(name.split("\\*", -1)).map(Pattern::quote).collect(Collectors.joining(".*"));
            return Pattern.compile(name.contains(":") ? regex : "[^:]*:" + regex).asMatchPredicate();
        }
        return name.contains(":") ? name::equals : id -> id.endsWith(":" + name);
    }

    private void kind(Table t, Integer... actions) {
        kinds.computeIfAbsent(t, k -> new HashSet<>()).addAll(Arrays.asList(actions));
    }

    private void parseActions(String[] actions, Use use) throws Problem {
        if (actions == null) {
            kind(Table.BLOCK, 0, 1, 6);
            kind(Table.CONTAINER, 0, 1);
            kind(Table.ENTITY, 3, 4, 5);
            return;
        }
        for (String a : actions) {
            switch (a) {
                case "block", "blocks" -> kind(Table.BLOCK, 0, 1, 6);
                case "+block", "place" -> kind(Table.BLOCK, 1);
                case "-block", "break" -> kind(Table.BLOCK, 0);
                case "modify", "edit" -> kind(Table.BLOCK, 6);
                case "click", "interact", "interaction" -> kind(Table.BLOCK, 2, 7, 8);
                case "container", "chest" -> kind(Table.CONTAINER, 0, 1);
                case "+container" -> kind(Table.CONTAINER, 1);
                case "-container" -> kind(Table.CONTAINER, 0);
                case "automation", "hopper" -> kind(Table.CONTAINER, 2, 3);
                case "item", "items" -> kind(Table.ITEM, 0, 1);
                case "+item", "pickup" -> kind(Table.ITEM, 1);
                case "-item", "drop" -> kind(Table.ITEM, 0);
                case "curio", "curios" -> kind(Table.ITEM, 4, 5);
                case "inventory", "inv" -> {
                    inventory = true;
                    kind(Table.CONTAINER, 0, 1);
                    kind(Table.ITEM, 0, 1);
                }
                case "+inventory" -> {
                    inventory = true;
                    kind(Table.CONTAINER, 0);
                    kind(Table.ITEM, 1);
                }
                case "-inventory" -> {
                    inventory = true;
                    kind(Table.CONTAINER, 1);
                    kind(Table.ITEM, 0);
                }
                case "kill", "kills" -> kind(Table.ENTITY, 3);
                case "spawn" -> kind(Table.ENTITY, 4);
                case "entity" -> kind(Table.ENTITY, 3, 4, 5);
                case "chat" -> kind(Table.CHAT);
                case "command" -> kind(Table.COMMAND);
                case "sign" -> kind(Table.SIGN);
                case "session" -> kind(Table.SESSION, 0, 1);
                case "+session", "login" -> kind(Table.SESSION, 1);
                case "-session", "logout" -> kind(Table.SESSION, 0);
                default -> throw new Problem(Phrase.build(Phrase.INVALID_ACTION));
            }
        }
        if (use != Use.LOOKUP) {
            boolean text = kinds.keySet().stream().anyMatch(t -> t != Table.BLOCK && t != Table.CONTAINER && t != Table.ENTITY && t != Table.ITEM);
            if (text || kinds.getOrDefault(Table.BLOCK, Set.of()).contains(2) || (kinds.containsKey(Table.ITEM) && !inventory)) {
                throw new Problem(Phrase.build(Phrase.ACTION_NOT_SUPPORTED));
            }
            if (inventory && !userGiven) {
                throw new Problem(Phrase.build(Phrase.MISSING_ACTION_USER));
            }
        }
    }

    private static String node(Table t, int action) {
        return "lookup." + switch (t) {
            case BLOCK -> action == 2 || action >= 7 ? "click" : "block";
            case CONTAINER -> "container";
            case ITEM -> "item";
            case ENTITY -> action == 4 ? "spawn" : "kill";
            default -> t.name().toLowerCase(Locale.ROOT); // chat, command, sign, session
        };
    }

    /** Takes out what the player may not look up. Asking for it by name is refused; otherwise it is left out silently. */
    private void restrict(CommandSourceStack source, boolean byName) throws Problem {
        if (inventory && !Perms.has(source, "lookup.inventory")) {
            throw new Problem(Phrase.build(Phrase.NO_PERMISSION));
        }
        for (Table t : List.copyOf(kinds.keySet())) {
            Set<Integer> actions = kinds.get(t);
            boolean removed = actions.isEmpty() ? !Perms.has(source, node(t, 0)) : actions.removeIf(a -> !Perms.has(source, node(t, a)));
            if (removed && byName) {
                throw new Problem(Phrase.build(Phrase.NO_PERMISSION));
            }
            if (removed && actions.isEmpty()) {
                kinds.remove(t);
            }
        }
        if (kinds.isEmpty()) {
            throw new Problem(Phrase.build(Phrase.NO_PERMISSION));
        }
    }

    private void parseRadius(CommandSourceStack source, String radius, BlockPos center, Use use) throws Problem {
        ServerLevel level = source.getLevel();
        ServerPlayer player = source.getEntity() instanceof ServerPlayer p ? p : null;
        if (radius == null) {
            if (use == Use.LOOKUP) {
                if (!userGiven && !timed) {
                    throw new Problem(Phrase.build(Phrase.MISSING_LOOKUP_USER, Selector.SECOND));
                }
                return;
            }
            if (inventory) {
                return;
            }
            if (player == null || Settings.DEFAULT_RADIUS.get() == 0) {
                throw new Problem(Phrase.build(Phrase.MISSING_ROLLBACK_RADIUS, use == Use.ROLLBACK ? Selector.FIRST : Selector.SECOND) + " " + Phrase.build(Phrase.GLOBAL_ROLLBACK, "r:#global", use == Use.ROLLBACK ? Selector.FIRST : Selector.SECOND));
            }
            radius = String.valueOf(Settings.DEFAULT_RADIUS.get());
        }
        if (radius.equals("#global")) {
            place = "#global";
            return;
        }
        if (radius.startsWith("#ship=")) {
            // A ship fixed by an earlier search, so that looking elsewhere does not change what is meant.
            ship = radius.substring(6);
            Integer wid = Db.INSTANCE.worlds.find(ship);
            if (!Mods.SABLE || wid == null || !Loc.isShip(ship) || Loc.level(source.getServer(), ship) == null) {
                throw new Problem(Phrase.build(Phrase.WORLD_NOT_FOUND, ship));
            }
            place = "ship " + SableCompat.name(Loc.level(source.getServer(), ship), ship);
            areas = Moves.withHistory(List.of(new Area(wid, null, Long.MAX_VALUE)));
            return;
        }
        if (radius.equals("#ship")) {
            if (Mods.SABLE && player != null) {
                HitResult hit = player.pick(20, 1, false);
                ship = SableCompat.shipAt(level, hit.getType() == HitResult.Type.BLOCK ? ((BlockHitResult) hit).getBlockPos() : null, player.position());
            }
            if (ship == null) {
                throw new Problem("Look at or stand on a ship to use r:#ship.");
            }
            place = "ship " + SableCompat.name(level, ship);
            areas = Moves.withHistory(List.of(new Area(Db.INSTANCE.worlds.id(ship), null, Long.MAX_VALUE)));
            return;
        }
        if (radius.startsWith("#")) {
            String name = radius.substring(1);
            String dimension = switch (name) {
                case "world", "overworld" -> "minecraft:overworld";
                case "world_nether", "nether" -> "minecraft:the_nether";
                case "world_the_end", "end" -> "minecraft:the_end";
                default -> name.contains(":") ? name : "minecraft:" + name;
            };
            if (Loc.level(source.getServer(), dimension) == null) {
                throw new Problem(Phrase.build(Phrase.WORLD_NOT_FOUND, name));
            }
            place = "#" + dimension;
            areas = Db.INSTANCE.worlds.all().entrySet().stream().filter(e -> Loc.dimension(e.getKey()).equals(dimension)).map(e -> new Area(e.getValue(), null, Long.MAX_VALUE)).toList();
            return;
        }
        String[] parts = radius.split("x");
        int[] r = new int[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) {
                r[i] = (int) Double.parseDouble(parts[i]);
            }
        }
        catch (NumberFormatException e) {
            throw new Problem(Phrase.build(Phrase.INVALID_RADIUS));
        }
        if (r.length == 0 || r.length > 3 || Arrays.stream(r).anyMatch(v -> v < 0)) {
            throw new Problem(Phrase.build(Phrase.INVALID_RADIUS));
        }
        int max = Settings.MAX_RADIUS.get();
        if (max > 0 && Arrays.stream(r).anyMatch(v -> v > max)) {
            throw new Problem(Phrase.build(Phrase.MAXIMUM_RADIUS, String.valueOf(max), use.selector));
        }
        int rx = r[0];
        int rz = r.length == 3 ? r[2] : r[0];
        boolean tall = r.length == 1;
        int ry = tall ? 0 : r[1];
        BoundingBox box = new BoundingBox(center.getX() - rx, tall ? level.getMinBuildHeight() : center.getY() - ry, center.getZ() - rz, center.getX() + rx, tall ? level.getMaxBuildHeight() : center.getY() + ry, center.getZ() + rz);
        place = radius;
        List<Area> found = new ArrayList<>();
        found.add(new Area(Db.INSTANCE.worlds.id(level.dimension().location().toString()), box, Long.MAX_VALUE));
        if (Mods.SABLE) {
            // A plain radius covers the whole height for the ground, but not ships passing far overhead.
            found.addAll(SableCompat.shipsNear(level, tall ? new BoundingBox(box.minX(), center.getY() - rx, box.minZ(), box.maxX(), center.getY() + rx, box.maxZ()) : box));
        }
        areas = Moves.withHistory(found);
    }

    // --- SQL ---

    private static String in(Set<Integer> ids) {
        return ids.isEmpty() ? "(-1)" : ids.stream().map(String::valueOf).collect(Collectors.joining(",", "(", ")"));
    }

    private static Set<Integer> types(List<Predicate<String>> matchers, Db.Names names) {
        Set<Integer> out = new HashSet<>();
        names.all().forEach((name, id) -> {
            if (matchers.stream().anyMatch(m -> m.test(name))) {
                out.add(id);
            }
        });
        return out;
    }

    /** @return the WHERE condition for one table */
    String where(Table t) {
        List<String> all = new ArrayList<>();
        Set<Integer> actions = kinds.get(t);
        boolean typed = t == Table.BLOCK || t == Table.CONTAINER || t == Table.ITEM || t == Table.ENTITY;
        if (actions != null && !actions.isEmpty()) {
            all.add("action IN " + in(actions));
        }
        if (from > 0) {
            all.add("time >= " + from);
        }
        if (to < Integer.MAX_VALUE) {
            all.add("time <= " + to);
        }
        if (userIds != null) {
            all.add(typed && !sourceIds.isEmpty() ? "(user_id IN " + in(userIds) + " OR source IN " + in(sourceIds) + ")" : "user_id IN " + in(userIds));
        }
        if (!notUsers.isEmpty()) {
            all.add("user_id NOT IN " + in(notUsers));
        }
        if (typed && !notSources.isEmpty()) {
            all.add("(source IS NULL OR source NOT IN " + in(notSources) + ")");
        }
        if (typed && !include.isEmpty()) {
            all.add("type IN " + in(types(include, t == Table.ENTITY ? Db.INSTANCE.entities : Db.INSTANCE.materials)));
        }
        if (typed && !exclude.isEmpty()) {
            all.add("type NOT IN " + in(types(exclude, t == Table.ENTITY ? Db.INSTANCE.entities : Db.INSTANCE.materials)));
        }
        if (areas != null) {
            all.add(areas.isEmpty() ? "1=0" : areas.stream().map(Query::where).collect(Collectors.joining(" OR ", "(", ")")));
        }
        return all.isEmpty() ? "1=1" : String.join(" AND ", all);
    }

    private static String where(Area a) {
        StringBuilder s = new StringBuilder("(wid=").append(a.world());
        if (a.box() != null) {
            BoundingBox b = a.box();
            s.append(" AND x BETWEEN ").append(b.minX()).append(" AND ").append(b.maxX()).append(" AND z BETWEEN ").append(b.minZ()).append(" AND ").append(b.maxZ()).append(" AND y BETWEEN ").append(b.minY()).append(" AND ").append(b.maxY());
        }
        if (a.before() < Long.MAX_VALUE) {
            s.append(" AND rowid < ").append(a.before());
        }
        return s.append(")").toString();
    }
}
