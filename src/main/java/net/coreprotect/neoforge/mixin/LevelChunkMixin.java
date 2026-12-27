package net.coreprotect.neoforge.mixin;

import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.coreprotect.neoforge.track.Tracker;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

/** Every block change in a loaded world ends up here, whichever mod makes it. */
@Mixin(value = LevelChunk.class, priority = 500)
public abstract class LevelChunkMixin {

    @WrapMethod(method = "setBlockState")
    private BlockState coreprotect$log(BlockPos pos, BlockState state, boolean moving, Operation<BlockState> original) {
        LevelChunk self = (LevelChunk) (Object) this;
        Tracker.BlockChange change = Tracker.beforeBlock(self, pos, state);
        BlockState result = original.call(pos, state, moving);
        if (change != null && result != null) {
            Tracker.afterBlock(change);
        }
        return result;
    }

    @WrapMethod(method = "postProcessGeneration")
    private void coreprotect$generation(Operation<Void> original) {
        Tracker.push(Tracker.SUPPRESS);
        try {
            original.call();
        }
        finally {
            Tracker.pop();
        }
    }
}
