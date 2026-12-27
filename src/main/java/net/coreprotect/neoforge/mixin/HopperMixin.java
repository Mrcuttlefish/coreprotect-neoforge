package net.coreprotect.neoforge.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.coreprotect.neoforge.track.Automation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Vanilla hoppers, and the mods that speed them up, can reach vanilla containers without asking for a capability. */
@Mixin(value = HopperBlockEntity.class, priority = 500)
public abstract class HopperMixin {

    @Unique
    private int coreprotect$countdown;

    @Inject(method = "pushItemsTick", at = @At("HEAD"))
    private static void coreprotect$watch(Level level, BlockPos pos, BlockState state, HopperBlockEntity hopper, CallbackInfo info) {
        HopperMixin self = (HopperMixin) (Object) hopper;
        // A hopper moves something every 8 ticks at most, so this notices a new neighbour in time.
        if (--self.coreprotect$countdown < 0 && level instanceof ServerLevel server) {
            self.coreprotect$countdown = 7;
            Automation.queried(server, pos.above(), null);
            Automation.queried(server, pos.relative(state.getValue(HopperBlock.FACING)), null);
        }
    }
}
