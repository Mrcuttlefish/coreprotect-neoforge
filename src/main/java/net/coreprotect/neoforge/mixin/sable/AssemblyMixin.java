package net.coreprotect.neoforge.mixin.sable;

import java.util.ArrayList;
import java.util.List;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import dev.ryanhcode.sable.api.SubLevelAssemblyHelper;
import net.coreprotect.neoforge.compat.SableCompat;
import net.coreprotect.neoforge.track.Tracker;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/** Ships being assembled, split or put back into the world: the blocks are the same blocks, so their history moves with them. */
@Mixin(value = SubLevelAssemblyHelper.class, remap = false)
public abstract class AssemblyMixin {

    @WrapMethod(method = "moveBlocks")
    private static void coreprotect$move(ServerLevel level, SubLevelAssemblyHelper.AssemblyTransform transform, Iterable<BlockPos> blocks, Operation<Void> original) {
        List<BlockPos> list = new ArrayList<>();
        blocks.forEach(p -> list.add(p.immutable()));
        SableCompat.recordMove(level, transform, list);
        Tracker.push(Tracker.SUPPRESS);
        try {
            original.call(level, transform, blocks);
        }
        finally {
            Tracker.pop();
        }
    }
}
