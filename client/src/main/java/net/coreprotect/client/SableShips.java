package net.coreprotect.client;

import org.joml.Quaterniond;

import dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.plot.LevelPlot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

/** A Create Aeronautics ship's blocks sit in a hidden plot; this finds where they are seen. */
final class SableShips {

    private SableShips() {
    }

    static Highlights.Placed place(ClientLevel level, BlockPos pos, float partial) {
        ClientSubLevelContainer c = SubLevelContainer.getContainer(level);
        LevelPlot plot = c == null || !c.inBounds(pos) ? null : c.getPlot(new ChunkPos(pos));
        if (plot != null && plot.getSubLevel() instanceof ClientSubLevel ship) {
            Pose3dc pose = ship.renderPose(partial);
            return new Highlights.Placed(pose.transformPosition(Vec3.atLowerCornerOf(pos)), new Quaterniond(pose.orientation()));
        }
        return Highlights.Placed.still(pos);
    }
}
