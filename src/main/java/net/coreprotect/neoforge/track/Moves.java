package net.coreprotect.neoforge.track;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.coreprotect.neoforge.db.Db;
import net.coreprotect.neoforge.db.Row;
import net.coreprotect.neoforge.db.Table;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Groups of blocks that moved together: a ship assembled out of the world, split in two, or landed again. Older history is
 * followed through these, so a wall broken before take-off can still be rolled back on the flying ship. Server thread only.
 */
public final class Moves {

    private static final int MAX_AREAS = 200;

    /** A searched volume. A null box means everywhere in that world; only rows before {@code before} count. */
    public record Area(int world, BoundingBox box, long before) {
    }

    /** Where a logged position is now, and how much its blocks have been turned since. */
    public record Now(Loc loc, Rotation rotation) {
    }

    /** Last known pose of a ship that is gone: position, orientation, and rotation point relative to the ship's origin. */
    public record Gone(int time, String name, double[] pose) {
    }

    private static final class Move {
        long id;
        int time;
        int from;
        int to;
        BlockPos a;
        BlockPos b;
        Rotation rotation;
        BoundingBox box;
        BitSet blocks; // null: every block of that world moved

        BlockPos apply(BlockPos p) {
            return p.subtract(a).rotate(rotation).offset(b);
        }

        BlockPos undo(BlockPos p) {
            Rotation back = switch (rotation) {
                case CLOCKWISE_90 -> Rotation.COUNTERCLOCKWISE_90;
                case COUNTERCLOCKWISE_90 -> Rotation.CLOCKWISE_90;
                default -> rotation;
            };
            return p.subtract(b).rotate(back).offset(a);
        }

        boolean moved(BlockPos p) {
            return blocks == null || (box.isInside(p) && blocks.get(index(box, p)));
        }

        /** Holes in a wall are not among the moved blocks, but they belong with the blocks around them. */
        boolean beside(BlockPos p) {
            if (!box.inflatedBy(1).isInside(p)) {
                return false;
            }
            for (Direction d : Direction.values()) {
                if (moved(p.relative(d)) || moved(p.relative(d, 2))) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final Map<Integer, List<Move>> FROM = new HashMap<>();
    private static final Map<Integer, List<Move>> TO = new HashMap<>();
    private static final Map<Integer, Gone> GONE = new HashMap<>();

    private Moves() {
    }

    private static int index(BoundingBox box, BlockPos p) {
        return ((p.getY() - box.minY()) * box.getZSpan() + (p.getZ() - box.minZ())) * box.getXSpan() + (p.getX() - box.minX());
    }

    private static void add(Move m) {
        FROM.computeIfAbsent(m.from, k -> new ArrayList<>()).add(m);
        TO.computeIfAbsent(m.to, k -> new ArrayList<>()).add(m);
    }

    /** Runs while the server starts, before anything is logged. */
    public static void load(Connection c) throws SQLException {
        FROM.clear();
        TO.clear();
        GONE.clear();
        try (Statement s = c.createStatement()) {
            try (ResultSet r = s.executeQuery("SELECT rowid, time, wid, x, y, z, to_wid, bx, by_, bz, rot, x1, y1, z1, x2, y2, z2, meta FROM " + Table.MOVE.table() + " ORDER BY rowid")) {
                while (r.next()) {
                    Move m = new Move();
                    m.id = r.getLong(1);
                    m.time = r.getInt(2);
                    m.from = r.getInt(3);
                    m.a = new BlockPos(r.getInt(4), r.getInt(5), r.getInt(6));
                    m.to = r.getInt(7);
                    m.b = new BlockPos(r.getInt(8), r.getInt(9), r.getInt(10));
                    m.rotation = Rotation.values()[r.getInt(11)];
                    m.box = new BoundingBox(r.getInt(12), r.getInt(13), r.getInt(14), r.getInt(15), r.getInt(16), r.getInt(17));
                    CompoundTag t = Db.decompress(r.getBytes(18));
                    m.blocks = t == null ? null : BitSet.valueOf(t.getLongArray("b"));
                    add(m);
                }
            }
            try (ResultSet r = s.executeQuery("SELECT wid, time, name, px, py, pz, qx, qy, qz, qw, rx, ry, rz FROM " + Table.SHIP.table())) {
                while (r.next()) {
                    double[] pose = new double[10];
                    for (int i = 0; i < 10; i++) {
                        pose[i] = r.getDouble(4 + i);
                    }
                    GONE.put(r.getInt(1), new Gone(r.getInt(2), r.getString(3), pose));
                }
            }
        }
    }

    /** @param blocks the moved positions, relative to {@code from}'s world; null when the whole world moved */
    public static void record(int user, String from, String to, BlockPos a, BlockPos b, Rotation rotation, List<BlockPos> blocks) {
        Move m = new Move();
        m.id = Db.INSTANCE.nextRowId();
        m.time = Tracker.now();
        m.from = Db.INSTANCE.worlds.id(from);
        m.to = Db.INSTANCE.worlds.id(to);
        m.a = a;
        m.b = b;
        m.rotation = rotation;
        CompoundTag tag = null;
        if (blocks == null) {
            m.box = new BoundingBox(a);
        }
        else {
            m.box = BoundingBox.encapsulatingPositions(blocks).orElseThrow();
            m.blocks = new BitSet();
            for (BlockPos p : blocks) {
                m.blocks.set(index(m.box, p));
            }
            tag = new CompoundTag();
            tag.putLongArray("b", m.blocks.toLongArray());
        }
        add(m);
        Db.INSTANCE.queue(new Row(Table.MOVE, m.id, m.time, user, m.from, a.getX(), a.getY(), a.getZ(), m.to, b.getX(), b.getY(), b.getZ(), rotation.ordinal(),
                m.box.minX(), m.box.minY(), m.box.minZ(), m.box.maxX(), m.box.maxY(), m.box.maxZ(), tag));
    }

    public static void shipGone(String world, String name, double[] p) {
        int wid = Db.INSTANCE.worlds.id(world);
        Gone g = new Gone(Tracker.now(), name, p);
        GONE.put(wid, g);
        Db.INSTANCE.queue(new Row(Table.SHIP, Db.INSTANCE.nextRowId(), g.time, 0, wid, 0, 0, 0, p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], name));
    }

    public static Map<Integer, Gone> gone() {
        return GONE;
    }

    public static Gone gone(String world) {
        Integer wid = Db.INSTANCE.worlds.find(world);
        return wid == null ? null : GONE.get(wid);
    }

    /** Follows a position logged as row {@code id} to where its block is today. */
    public static Now follow(Loc loc, long id) {
        String world = loc.world();
        BlockPos pos = loc.pos();
        Rotation rotation = Rotation.NONE;
        for (int hops = 0; hops < 10_000; hops++) {
            Integer wid = Db.INSTANCE.worlds.find(world);
            List<Move> moves = wid == null ? null : FROM.get(wid);
            Move next = null;
            if (moves != null) {
                Gone gone = GONE.get(wid);
                for (int i = 0; i < moves.size() && next == null; i++) {
                    Move m = moves.get(i);
                    if (m.id <= id) {
                        continue;
                    }
                    // A ship that vanished as its blocks landed moved as a whole, holes included.
                    boolean whole = gone != null && i == moves.size() - 1 && Math.abs(gone.time - m.time) <= 5;
                    if (m.moved(pos) || whole || (!Loc.isShip(world) && m.beside(pos))) {
                        next = m;
                    }
                }
            }
            if (next == null) {
                break;
            }
            pos = next.apply(pos);
            rotation = rotation.getRotated(next.rotation);
            world = Db.INSTANCE.worlds.name(next.to);
            id = next.id;
        }
        return new Now(new Loc(world, pos.getX(), pos.getY(), pos.getZ()), rotation);
    }

    /** Adds the places these areas' blocks came from. */
    public static List<Area> withHistory(List<Area> areas) {
        List<Area> out = new ArrayList<>(areas);
        Deque<Area> todo = new ArrayDeque<>(areas);
        while (!todo.isEmpty() && out.size() < MAX_AREAS) {
            Area area = todo.poll();
            List<Move> moves = TO.get(area.world);
            for (int i = moves == null ? -1 : moves.size() - 1; i >= 0 && out.size() < MAX_AREAS; i--) {
                Move m = moves.get(i);
                if (m.id >= area.before || !Loc.isShip(Db.INSTANCE.worlds.name(m.from)) && !Loc.isShip(Db.INSTANCE.worlds.name(m.to))) {
                    continue;
                }
                BoundingBox source = m.blocks == null ? null : m.box.inflatedBy(1);
                if (area.box != null) {
                    BoundingBox back = BoundingBox.fromCorners(m.undo(new BlockPos(area.box.minX(), area.box.minY(), area.box.minZ())), m.undo(new BlockPos(area.box.maxX(), area.box.maxY(), area.box.maxZ())));
                    if (source != null && !source.intersects(back)) {
                        continue;
                    }
                    source = source == null ? back : new BoundingBox(Math.max(source.minX(), back.minX()), Math.max(source.minY(), back.minY()), Math.max(source.minZ(), back.minZ()),
                            Math.min(source.maxX(), back.maxX()), Math.min(source.maxY(), back.maxY()), Math.min(source.maxZ(), back.maxZ()));
                }
                Area origin = new Area(m.from, source, m.id);
                out.add(origin);
                todo.add(origin);
            }
        }
        return out;
    }
}
