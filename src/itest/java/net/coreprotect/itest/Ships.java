package net.coreprotect.itest;

import java.util.ArrayList;
import java.util.List;

import dev.ryanhcode.sable.api.SubLevelAssemblyHelper;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3i;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.coreprotect.neoforge.track.Items;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/** Create Aeronautics flies its ships as Sable sub-levels; these build and move one directly. */
class Ships {

    private final Scenarios t;

    Ships(Scenarios t) {
        this.t = t;
    }

    /** A 5x1x5 deck with a chest on it, standing on the ground. */
    private List<BlockPos> build(BlockPos at) {
        List<BlockPos> blocks = new ArrayList<>();
        t.run(() -> {
            for (BlockPos p : BlockPos.betweenClosed(at.offset(0, 0, 0), at.offset(4, 0, 4))) {
                t.level.setBlockAndUpdate(p, Blocks.SPRUCE_PLANKS.defaultBlockState());
                blocks.add(p.immutable());
            }
            BlockPos chest = at.offset(2, 1, 2);
            t.level.setBlockAndUpdate(chest, Blocks.CHEST.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST));
            Items.of(t.level, chest).insertItem(0, Harness.stack("minecraft:diamond", 33), false);
            blocks.add(chest);
        });
        return blocks;
    }

    private ServerSubLevel launch(BlockPos at, List<BlockPos> blocks) {
        ServerSubLevel ship = t.main(() -> SubLevelAssemblyHelper.assembleBlocks(t.level, at, blocks, new BoundingBox3i(at.getX(), at.getY(), at.getZ(), at.getX() + 4, at.getY() + 1, at.getZ() + 4)));
        t.ticks(5);
        return ship;
    }

    private BlockState at(BlockPos p) {
        return t.main(() -> t.level.getBlockState(p));
    }

    private int diamonds(BlockPos p) {
        return t.main(() -> {
            var h = Items.of(t.level, p);
            return h == null ? -1 : h.getStackInSlot(0).getCount();
        });
    }

    /** Breaks through the game mode: a mock client has no ship to aim at. */
    private void grief(BlockPos p) {
        t.breakBlock(t.thief(), p);
        if (!at(p).isAir()) {
            t.run(() -> {
                net.coreprotect.neoforge.track.Tracker.push(t.thief());
                t.thief().gameMode.destroyBlock(p);
                net.coreprotect.neoforge.track.Tracker.pop();
            });
        }
    }

    void griefed(BlockPos at) {
        long broken = t.db("SELECT COUNT(*) FROM {block} WHERE action=0");
        ServerSubLevel ship = launch(at, build(at));
        BlockPos o = ship.getPlot().getCenterBlock();
        t.check("assembled, not logged as broken", at(at).isAir() && at(o.offset(2, 1, 2)).is(Blocks.CHEST) && t.db("SELECT COUNT(*) FROM {block} WHERE action=0") == broken);
        grief(o.offset(2, 1, 2));
        grief(o.offset(0, 0, 0));
        t.ticks(5);
        t.check("logged against the ship", at(o).isAir() && t.db("SELECT COUNT(*) FROM {block} b JOIN {world} w ON w.id=b.wid WHERE w.name LIKE 'ship:%' AND action=0") == 2);
        t.command(t.owner(), "co rb u:Thief t:1h r:15");
        t.ticks(3);
        t.check("rolled back on the ship", !ship.isRemoved() && at(o).is(Blocks.SPRUCE_PLANKS) && at(o.offset(2, 1, 2)).is(Blocks.CHEST) && diamonds(o.offset(2, 1, 2)) == 33);
        t.run(() -> SubLevelContainer.getContainer(t.level).removeSubLevel(ship, dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason.REMOVED));
    }

    void destroyed(BlockPos at) {
        List<BlockPos> blocks = build(at);
        ServerSubLevel ship = launch(at, blocks);
        BlockPos o = ship.getPlot().getCenterBlock();
        var before = t.main(() -> ship.logicalPose().transformPosition(net.minecraft.world.phys.Vec3.atCenterOf(o)));
        for (int i = blocks.size() - 1; i >= 0; i--) {
            grief(blocks.get(i).subtract(at).offset(o));
        }
        t.ticks(10);
        t.check("ship is gone", ship.isRemoved());
        int ships = t.main(() -> SubLevelContainer.getContainer(t.level).getAllSubLevels().size());
        t.command(t.owner(), "co rb u:Thief t:1h r:15");
        t.ticks(5);
        List<? extends SubLevel> now = t.main(() -> List.copyOf(SubLevelContainer.getContainer(t.level).getAllSubLevels()));
        t.check("one new ship (" + ships + " -> " + now.size() + ")", now.size() == ships + 1);
        if (now.size() > ships) {
            SubLevel back = now.get(now.size() - 1);
            var min = back.getPlot().getChunkMin();
            var oldMin = ship.getPlot().getChunkMin();
            BlockPos o2 = o.offset(min.getMinBlockX() - oldMin.getMinBlockX(), 0, min.getMinBlockZ() - oldMin.getMinBlockZ());
            boolean whole = t.main(() -> blocks.stream().allMatch(b -> !t.level.getBlockState(b.subtract(at).offset(o2)).isAir()));
            var after = t.main(() -> back.logicalPose().transformPosition(net.minecraft.world.phys.Vec3.atCenterOf(o2)));
            t.check("whole again with its chest full", whole && diamonds(o2.offset(2, 1, 2)) == 33);
            t.check(String.format("where it was (moved %.2f blocks)", after.distanceTo(before)), after.distanceTo(before) < 3);
            t.command(t.owner(), "co undo");
            t.command(t.owner(), "co rb u:Thief t:1h r:15");
            t.check("can be undone and repeated", true);
        }
    }

    void landed(BlockPos at) {
        List<BlockPos> blocks = build(at);
        // Damage while still parked as ordinary blocks...
        BlockPos hole = at.offset(3, 0, 1);
        t.breakBlock(t.thief(), hole);
        blocks.remove(hole);
        ServerSubLevel ship = launch(at, blocks);
        BlockPos o = ship.getPlot().getCenterBlock();
        // ...and in the air, then set down 10 blocks away, turned by 90 degrees.
        grief(o.offset(1, 0, 3));
        BlockPos goal = at.offset(-12, 0, 0);
        List<BlockPos> aboard = t.main(() -> {
            List<BlockPos> l = new ArrayList<>();
            for (BlockPos p : BlockPos.betweenClosed(o, o.offset(4, 1, 4))) {
                if (!t.level.getBlockState(p).isAir()) {
                    l.add(p.immutable());
                }
            }
            return l;
        });
        t.run(() -> SubLevelAssemblyHelper.moveBlocks(t.level, new SubLevelAssemblyHelper.AssemblyTransform(o, goal, 4 - Rotation.CLOCKWISE_90.ordinal(), Rotation.CLOCKWISE_90, t.level), aboard));
        t.ticks(10);
        BlockPos one = goal.offset(new BlockPos(3, 0, 1).rotate(Rotation.CLOCKWISE_90));
        BlockPos two = goal.offset(new BlockPos(1, 0, 3).rotate(Rotation.CLOCKWISE_90));
        BlockPos chest = goal.offset(new BlockPos(2, 1, 2).rotate(Rotation.CLOCKWISE_90));
        t.check("landed with both holes", at(chest).is(Blocks.CHEST) && at(one).isAir() && at(two).isAir());
        t.command(t.owner(), "co rb u:Thief t:1h r:20");
        t.check("both holes filled where the ship is now", at(one).is(Blocks.SPRUCE_PLANKS) && at(two).is(Blocks.SPRUCE_PLANKS));
        t.check("nothing put where it used to be", at(hole).isAir());
    }

    void leaveGriefed(BlockPos at) {
        ServerSubLevel ship = launch(at, build(at));
        BlockPos o = ship.getPlot().getCenterBlock();
        grief(o.offset(2, 1, 2));
        t.ticks(5);
    }

    void checkAfterRestart(BlockPos at) {
        boolean ok = t.main(() -> {
            for (SubLevel s : SubLevelContainer.getContainer(t.level).getAllSubLevels()) {
                BlockPos o = s.getPlot().getCenterBlock();
                var h = Items.of(t.level, o.offset(2, 1, 2));
                if (h != null && h.getStackInSlot(0).getCount() == 33) {
                    return true;
                }
            }
            return false;
        });
        t.check("ship reloaded from disk and rolled back (" + t.main(() -> SubLevelContainer.getContainer(t.level).getAllSubLevels().size()) + " ships)", ok);
    }
}
