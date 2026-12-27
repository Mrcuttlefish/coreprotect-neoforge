package net.coreprotect.neoforge.db;

import net.coreprotect.neoforge.Settings;

/** The log tables. Row ids come from one counter shared by all tables, so they give a total order of events. */
public enum Table {
    BLOCK("type INT", "data INT", "meta BLOB", "action INT", "rolled_back INT", "source INT"),
    CONTAINER("type INT", "slot INT", "amount INT", "meta BLOB", "action INT", "rolled_back INT", "source INT", "target TEXT"),
    ITEM("type INT", "slot INT", "amount INT", "meta BLOB", "action INT", "rolled_back INT", "source INT"),
    ENTITY("type INT", "uuid TEXT", "meta BLOB", "action INT", "rolled_back INT", "source INT"),
    CHAT("message TEXT"),
    COMMAND("message TEXT"),
    SIGN("message TEXT"),
    SESSION("action INT"),
    /** Blocks moved together by Sable: a ship assembled, split off or put back. */
    MOVE("to_wid INT", "bx INT", "by_ INT", "bz INT", "rot INT", "x1 INT", "y1 INT", "z1 INT", "x2 INT", "y2 INT", "z2 INT", "meta BLOB"),
    /** Last known pose of ships that no longer exist. */
    SHIP("px DOUBLE", "py DOUBLE", "pz DOUBLE", "qx DOUBLE", "qy DOUBLE", "qz DOUBLE", "qw DOUBLE", "rx DOUBLE", "ry DOUBLE", "rz DOUBLE", "name TEXT"),
    USER("id INT", "name TEXT", "uuid TEXT"),
    WORLD("id INT", "name TEXT"),
    MATERIAL("id INT", "name TEXT"),
    ENTITY_TYPE("id INT", "name TEXT"),
    BLOCKDATA("id INT", "name TEXT");

    /** Column names, in insert order. */
    public final String[] columns;
    final String[] definitions;
    public final boolean event;

    Table(String... extra) {
        event = switch (name()) {
            case "USER", "WORLD", "MATERIAL", "ENTITY_TYPE", "BLOCKDATA" -> false;
            default -> true;
        };
        String[] base = event ? new String[] { "rowid BIGINT", "time INT", "user_id INT", "wid INT", "x INT", "y INT", "z INT" } : new String[0];
        definitions = new String[base.length + extra.length];
        System.arraycopy(base, 0, definitions, 0, base.length);
        System.arraycopy(extra, 0, definitions, base.length, extra.length);
        columns = new String[definitions.length];
        for (int i = 0; i < columns.length; i++) {
            columns[i] = definitions[i].substring(0, definitions[i].indexOf(' '));
        }
    }

    public String table() {
        return Settings.TABLE_PREFIX.get().replaceAll("[^A-Za-z0-9_]", "") + name().toLowerCase(java.util.Locale.ROOT);
    }
}
