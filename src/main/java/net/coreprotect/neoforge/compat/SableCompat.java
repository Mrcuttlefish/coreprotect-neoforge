package net.coreprotect.neoforge.compat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.joml.Quaterniond;
import org.joml.Vector3d;

import dev.ryanhcode.sable.api.SubLevelAssemblyHelper;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelObserver;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.plot.LevelPlot;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import net.coreprotect.neoforge.db.Db;
import net.coreprotect.neoforge.track.Automation;
import net.coreprotect.neoforge.track.Loc;
import net.coreprotect.neoforge.track.Moves;
import net.coreprotect.neoforge.track.Tracker;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;

/**
 * Sable physics ships, which Create Aeronautics is built on. A ship's blocks sit in a hidden plot far out in the same dimension
 * and are only drawn where the ship flies, so raw coordinates would mean nothing to anyone.
 */
public final class SableCompat {

    private static final Map<UUID, Pose3d> LAST_POSE = new HashMap<>();
    private static final Set<SubLevelContainer> OBSERVED = Collections.newSetFromMap(new IdentityHashMap<>());

    private SableCompat() {
    }

    public static void reset() {
        LAST_POSE.clear();
        OBSERVED.clear();
    }

    public static void tick(MinecraftServer server) {
        for (ServerLevel level : server.getAllLevels()) {
            SubLevelContainer c = SubLevelContainer.getContainer(level);
            if (c != null && OBSERVED.add(c)) {
                c.addObserver(new SubLevelObserver() {
                    @Override
                    public void onSubLevelRemoved(SubLevel ship, SubLevelRemovalReason reason) {
                        if (reason == SubLevelRemovalReason.REMOVED && Tracker.active() && Db.INSTANCE.isRunning()) {
                            removed(ship);
                        }
                    }
                });
            }
        }
    }

    private static String world(SubLevel ship) {
        return "ship:" + ship.getUniqueId() + "@" + ship.getLevel().dimension().location();
    }

    private static BlockPos origin(SubLevel ship) {
        ChunkPos min = ship.getPlot().getChunkMin();
        return new BlockPos(min.getMinBlockX(), 0, min.getMinBlockZ());
    }

    private static SubLevel at(ServerLevel level, BlockPos pos) {
        SubLevelContainer c = SubLevelContainer.getContainer(level);
        if (c == null || !c.inBounds(pos)) {
            return null;
        }
        LevelPlot plot = c.getPlot(new ChunkPos(pos));
        return plot == null ? null : plot.getSubLevel();
    }

    private static UUID id(String world) {
        return UUID.fromString(world.substring(5, world.indexOf('@')));
    }

    private static SubLevel find(ServerLevel level, String world) {
        SubLevelContainer c = level == null ? null : SubLevelContainer.getContainer(level);
        SubLevel s = c == null ? null : c.getSubLevel(id(world));
        return s == null || s.isRemoved() ? null : s;
    }

    /** @return the position relative to its ship, or null when it is not on one */
    public static Loc locate(ServerLevel level, BlockPos pos) {
        SubLevel ship = at(level, pos);
        if (ship == null) {
            return null;
        }
        BlockPos p = pos.subtract(origin(ship));
        return new Loc(world(ship), p.getX(), p.getY(), p.getZ());
    }

    /** @return the position in the ship's plot, or null when the ship is not loaded */
    public static BlockPos resolve(ServerLevel level, Loc loc) {
        SubLevel ship = find(level, loc.world());
        return ship == null ? null : loc.pos().offset(origin(ship));
    }

    /** Makes sure the plot has room for a block here. */
    public static void prepare(ServerLevel level, BlockPos pos) {
        SubLevel ship = at(level, pos);
        if (ship != null) {
            LevelPlot plot = ship.getPlot();
            ChunkPos chunk = new ChunkPos(pos);
            if (plot.getChunk(plot.toLocal(chunk)) == null) {
                plot.newEmptyChunk(chunk);
            }
            plot.expandIfNecessary(pos);
        }
    }

    /** @return where a plot position appears in the world right now */
    public static Vec3 visible(ServerLevel level, Vec3 pos) {
        SubLevel ship = at(level, BlockPos.containing(pos));
        return ship == null ? pos : ship.logicalPose().transformPosition(pos);
    }

    public static String name(ServerLevel level, String world) {
        SubLevel ship = find(level, world);
        String name = ship == null ? null : ship.getName();
        if (name == null) {
            Moves.Gone g = Moves.gone(world);
            name = g == null ? null : g.name();
        }
        return name == null || name.isEmpty() ? id(world).toString().substring(0, 8) : name;
    }

    /** @return the world name of the ship at a plot position, or whose bounds contain a visible position */
    public static String shipAt(ServerLevel level, BlockPos looked, Vec3 standing) {
        SubLevel ship = looked == null ? null : at(level, looked);
        SubLevelContainer c = SubLevelContainer.getContainer(level);
        if (ship == null && c != null) {
            double best = Double.MAX_VALUE;
            for (SubLevel s : c.getAllSubLevels()) {
                BoundingBox3dc b = s.boundingBox();
                double volume = (b.maxX() - b.minX()) * (b.maxY() - b.minY()) * (b.maxZ() - b.minZ());
                if (b.toMojang().inflate(1.5).contains(standing) && volume < best) {
                    best = volume;
                    ship = s;
                }
            }
        }
        return ship == null ? null : world(ship);
    }

    // --- history ---

    public static void recordMove(ServerLevel level, SubLevelAssemblyHelper.AssemblyTransform transform, List<BlockPos> blocks) {
        if (!Tracker.active() || !Db.INSTANCE.isRunning() || blocks.isEmpty()) {
            return;
        }
        Automation.flushAll();
        BlockPos first = blocks.get(0);
        BlockPos landed = transform.apply(first);
        Loc from = Loc.of(level, first);
        Loc to = Loc.of(transform.getLevel(), landed);
        BlockPos shift = from.pos().subtract(first);
        List<BlockPos> local = new ArrayList<>(blocks.size());
        for (BlockPos p : blocks) {
            local.add(p.offset(shift));
        }
        Moves.record(Tracker.user(Tracker.cause()), from.world(), to.world(), from.pos(), to.pos(), transform.getRotation(), local);
    }

    /** Called before a block on a ship changes, so there is a sound pose to go back to if this change turns out to destroy it. */
    public static void rememberPose(ServerLevel level, BlockPos pos) {
        SubLevel ship = at(level, pos);
        if (ship != null && finite(ship.logicalPose())) {
            LAST_POSE.put(ship.getUniqueId(), new Pose3d(ship.logicalPose()));
        }
    }

    private static boolean finite(Pose3dc p) {
        return p.position().isFinite() && p.orientation().isFinite() && p.rotationPoint().isFinite();
    }

    private static void removed(SubLevel ship) {
        Pose3d pose = LAST_POSE.remove(ship.getUniqueId());
        if (pose == null) {
            if (!finite(ship.logicalPose())) {
                return;
            }
            pose = new Pose3d(ship.logicalPose());
        }
        BlockPos o = origin(ship);
        Vector3d p = pose.position();
        Quaterniond q = pose.orientation();
        Vector3d r = pose.rotationPoint();
        Moves.shipGone(world(ship), ship.getName(), new double[] { p.x, p.y, p.z, q.x, q.y, q.z, q.w, r.x - o.getX(), r.y, r.z - o.getZ() });
    }

    private static Pose3d pose(double[] p, BlockPos origin) {
        return new Pose3d(new Vector3d(p[0], p[1], p[2]), new Quaterniond(p[3], p[4], p[5], p[6]), new Vector3d(p[7] + origin.getX(), p[8], p[9] + origin.getZ()), new Vector3d(1, 1, 1));
    }

    /**
     * Recreates a destroyed ship, empty, where it last was. The caller must put a block on it in the same tick or Sable removes it again.
     *
     * @return the new ship's world name, or null when the old ship's pose is unknown
     */
    public static String revive(ServerLevel level, String world) {
        Moves.Gone gone = Moves.gone(world);
        ServerSubLevelContainer c = SubLevelContainer.getContainer(level);
        if (gone == null || c == null) {
            return null;
        }
        SubLevel ship = c.allocateNewSubLevel(pose(gone.pose(), BlockPos.ZERO));
        BlockPos o = origin(ship);
        ship.logicalPose().rotationPoint().set(gone.pose()[7] + o.getX(), gone.pose()[8], gone.pose()[9] + o.getZ());
        ship.updateLastPose();
        ship.setName(gone.name());
        ship.getPlot().newEmptyChunk(ship.getPlot().getCenterChunk());
        String created = world(ship);
        Moves.record(Tracker.user(Tracker.cause()), world, created, BlockPos.ZERO, BlockPos.ZERO, Rotation.NONE, null);
        return created;
    }

    /** @return the part of every ship, present or destroyed, that lies within the box */
    public static List<Moves.Area> shipsNear(ServerLevel level, BoundingBox box) {
        List<Moves.Area> out = new ArrayList<>();
        SubLevelContainer c = SubLevelContainer.getContainer(level);
        if (c == null) {
            return out;
        }
        for (SubLevel s : c.getAllSubLevels()) {
            Integer wid = Db.INSTANCE.worlds.find(world(s));
            BoundingBox3dc b = s.boundingBox();
            // Broken edges lie outside the current bounds, hence the margin.
            if (wid != null && finite(s.logicalPose()) && b.toMojang().inflate(16).intersects(box.minX(), box.minY(), box.minZ(), box.maxX() + 1, box.maxY() + 1, box.maxZ() + 1)) {
                out.add(new Moves.Area(wid, local(s.logicalPose(), origin(s), box), Long.MAX_VALUE));
            }
        }
        String suffix = "@" + level.dimension().location();
        for (Map.Entry<Integer, Moves.Gone> e : Moves.gone().entrySet()) {
            double[] p = e.getValue().pose();
            if (Db.INSTANCE.worlds.name(e.getKey()).endsWith(suffix) && Math.abs(p[0] - box.getCenter().getX()) < 256 + box.getXSpan() && Math.abs(p[2] - box.getCenter().getZ()) < 256 + box.getZSpan()) {
                out.add(new Moves.Area(e.getKey(), local(pose(p, BlockPos.ZERO), BlockPos.ZERO, box), Long.MAX_VALUE));
            }
        }
        return out;
    }

    private static BoundingBox local(Pose3dc pose, BlockPos origin, BoundingBox box) {
        double[] min = { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE };
        double[] max = { -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
        for (int i = 0; i < 8; i++) {
            Vector3d v = pose.transformPositionInverse(new Vector3d((i & 1) == 0 ? box.minX() : box.maxX() + 1, (i & 2) == 0 ? box.minY() : box.maxY() + 1, (i & 4) == 0 ? box.minZ() : box.maxZ() + 1));
            double[] a = { v.x - origin.getX(), v.y, v.z - origin.getZ() };
            for (int k = 0; k < 3; k++) {
                min[k] = Math.min(min[k], a[k]);
                max[k] = Math.max(max[k], a[k]);
            }
        }
        return new BoundingBox((int) Math.floor(min[0]), (int) Math.floor(min[1]), (int) Math.floor(min[2]), (int) Math.ceil(max[0]), (int) Math.ceil(max[1]), (int) Math.ceil(max[2]));
    }
}
