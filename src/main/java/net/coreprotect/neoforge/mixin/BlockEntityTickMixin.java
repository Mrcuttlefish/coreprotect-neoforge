package net.coreprotect.neoforge.mixin;

import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.coreprotect.neoforge.track.Tracker;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import net.minecraft.world.level.block.entity.BlockEntity;

@Mixin(targets = "net.minecraft.world.level.chunk.LevelChunk$BoundTickingBlockEntity")
public abstract class BlockEntityTickMixin {

    @Shadow
    @Final
    private BlockEntity blockEntity;

    @WrapMethod(method = "tick")
    private void coreprotect$cause(Operation<Void> original) {
        if (!Tracker.active()) {
            original.call();
            return;
        }
        Tracker.push(blockEntity);
        try {
            original.call();
        }
        finally {
            Tracker.pop();
        }
    }
}
