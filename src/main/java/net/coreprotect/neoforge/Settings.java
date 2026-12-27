package net.coreprotect.neoforge;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.ModConfigSpec.BooleanValue;
import net.neoforged.neoforge.common.ModConfigSpec.ConfigValue;
import net.neoforged.neoforge.common.ModConfigSpec.IntValue;

/** Settings, stored in config/coreprotect_neoforge-common.toml. Names follow the Bukkit edition's config.yml where they overlap. */
public final class Settings {

    private static final ModConfigSpec.Builder B = new ModConfigSpec.Builder();

    static {
        B.push("database");
    }
    private static final ConfigValue<String> DATABASE_TYPE = B.comment("duckdb (default): one file, no setup, by far the smallest on disk.", "sqlite: one file, for machines DuckDB does not run on.", "mysql: a MySQL or MariaDB server.", "Changing this needs a restart and starts an empty history. Use /co migrate-db to switch and keep it.").define("database-type", "duckdb");
    private static final BooleanValue USE_MYSQL = B.comment("From version 1.0.0. If true, it overrides database-type.").define("use-mysql", false);
    public static final ConfigValue<String> DUCKDB_MEMORY = B.comment("Memory DuckDB may use for its cache, outside the Java heap.").define("duckdb-memory-limit", "512MB");
    public static final IntValue DUCKDB_THREADS = B.comment("Processor threads DuckDB may use for a lookup.").defineInRange("duckdb-threads", 2, 1, 64);
    public static final ConfigValue<String> TABLE_PREFIX = B.comment("Table prefix. This edition has its own table layout: never point it at the tables of a Bukkit/Paper CoreProtect.").define("table-prefix", "cpneo_");
    public static final ConfigValue<String> MYSQL_HOST = B.define("mysql-host", "127.0.0.1");
    public static final IntValue MYSQL_PORT = B.defineInRange("mysql-port", 3306, 1, 65535);
    public static final ConfigValue<String> MYSQL_DATABASE = B.define("mysql-database", "database");
    public static final ConfigValue<String> MYSQL_USERNAME = B.define("mysql-username", "root");
    public static final ConfigValue<String> MYSQL_PASSWORD = B.define("mysql-password", "");
    public static final BooleanValue MYSQL_SSL = B.define("mysql-ssl", false);
    public static final IntValue AUTO_PURGE = B.comment("Delete data older than this many days at startup. 0 keeps everything.").defineInRange("auto-purge-days", 0, 0, 36500);
    public static final IntValue MAX_QUEUE = B.comment("If the database is unreachable, keep at most this many queued rows in memory.").defineInRange("max-queue", 500_000, 1000, 10_000_000);
    static {
        B.pop().push("commands");
    }
    public static final ConfigValue<String> LANGUAGE = B.comment("Message language: de, en, es, fr, ja, ko, pl, ru, tr, tt, uk, vi, zh-cn, zh-tw").define("language", "en");
    public static final IntValue DEFAULT_RADIUS = B.comment("Radius used for an in-game rollback or restore when none is given. 0 disables the default.").defineInRange("default-radius", 10, 0, 10000);
    public static final IntValue MAX_RADIUS = B.comment("Largest radius allowed. 0 removes the limit.").defineInRange("max-radius", 100, 0, 1_000_000);
    public static final IntValue MAX_ROWS = B.comment("Largest number of log rows a single rollback or restore may load.").defineInRange("max-rollback-rows", 500_000, 100, 10_000_000);
    public static final IntValue TICK_BUDGET = B.comment("Milliseconds per tick a running rollback may use.").defineInRange("rollback-ms-per-tick", 20, 1, 200);
    static {
        B.pop().push("logging");
    }
    public static final BooleanValue BLOCK_PLACE = B.define("block-place", true);
    public static final BooleanValue BLOCK_BREAK = B.define("block-break", true);
    public static final BooleanValue BLOCK_MODIFY = B.comment("Edits a player makes to a block without replacing it: wrenching, copycat materials, filters, sign text and so on.").define("block-modify", true);
    public static final BooleanValue BLOCK_MACHINES = B.comment("Blocks changed by machines nobody placed since this mod was installed. Machines with a known owner are always logged.").define("unowned-machines", true);
    public static final BooleanValue ENTITY_CHANGE = B.comment("Blocks changed by entities such as creepers, endermen and contraptions.").define("entity-change", true);
    public static final BooleanValue FIRE = B.define("block-burn", true);
    public static final BooleanValue FLUID_FLOW = B.comment("Spread of water and lava nobody placed. Fluids traced to a player are always logged.").define("natural-fluid-flow", false);
    public static final BooleanValue SCHEDULED = B.comment("Block updates with no known cause, such as sand falling on its own.").define("natural-block-ticks", false);
    public static final BooleanValue UNKNOWN = B.comment("Changes made by mod code outside any traceable cause. Logged as #server.").define("unknown-source", true);
    public static final BooleanValue CONTAINERS = B.define("item-transactions", true);
    public static final BooleanValue AUTOMATION = B.comment("Items moved in and out of storage by hoppers, funnels, chutes, pipes and other machines, summed up per machine.").define("automation", true);
    public static final IntValue AUTOMATION_INTERVAL = B.comment("Seconds over which automated moves are added up before they are written. Longer means fewer rows.").defineInRange("automation-interval", 300, 10, 3600);
    public static final IntValue AUTOMATION_BUDGET = B.comment("Most microseconds per tick (of 50000) spent on background checks of large storage. Lower means such moves are noticed later, not lost.").defineInRange("automation-budget", 250, 10, 5000);
    public static final BooleanValue ITEM_DROPS = B.define("item-drops", true);
    public static final BooleanValue ITEM_PICKUPS = B.define("item-pickups", true);
    public static final BooleanValue CURIOS = B.comment("Items moved in and out of Curios slots.").define("curios", true);
    public static final BooleanValue INTERACTIONS = B.define("player-interactions", true);
    public static final BooleanValue KILLS = B.define("entity-kills", true);
    public static final BooleanValue SPAWNS = B.define("entity-spawns", true);
    public static final BooleanValue CHAT = B.define("player-messages", true);
    public static final BooleanValue COMMANDS = B.define("player-commands", true);
    public static final BooleanValue SESSIONS = B.define("player-sessions", true);
    public static final ConfigValue<List<? extends String>> BLACKLIST = B.comment("Never log these: a player name, a source such as \"#create:mechanical_harvester\", or a block or entity such as \"minecraft:snow\".", "A whole mod can be listed as \"modid:*\" or \"#modid:*\".").defineListAllowEmpty("blacklist", List.of(), () -> "", o -> o instanceof String);
    static {
        B.pop();
    }

    public static final ModConfigSpec SPEC = B.build();
    private static volatile Set<String> blacklist = Set.of();

    private Settings() {
    }

    public static String databaseType() {
        return USE_MYSQL.get() ? "mysql" : DATABASE_TYPE.get();
    }

    public static void setDatabaseType(String type) {
        USE_MYSQL.set(false);
        DATABASE_TYPE.set(type);
        SPEC.save();
    }

    public static void refresh() {
        Set<String> set = new HashSet<>();
        for (String s : BLACKLIST.get()) {
            set.add(s.toLowerCase(Locale.ROOT));
        }
        blacklist = set;
    }

    /** @param name a user, a "#source" or a namespaced id */
    public static boolean blacklisted(String name) {
        Set<String> set = blacklist;
        if (set.isEmpty() || name == null) {
            return false;
        }
        String n = name.toLowerCase(Locale.ROOT);
        int colon = n.indexOf(':');
        return set.contains(n) || (colon > 0 && set.contains(n.substring(0, colon) + ":*"));
    }
}
