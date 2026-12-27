package net.coreprotect.neoforge.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.coreprotect.neoforge.track.Automation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.BlockCapability;
import net.neoforged.neoforge.capabilities.Capabilities;

/** Any machine that moves items has to ask for the other block's inventory here first. */
@Mixin(value = BlockCapability.class, remap = false)
public abstract class BlockCapabilityMixin {

    @Inject(method = "getCapability", at = @At("HEAD"))
    private void coreprotect$queried(Level level, BlockPos pos, BlockState state, BlockEntity entity, Object context, CallbackInfoReturnable<Object> info) {
        if ((Object) this == Capabilities.ItemHandler.BLOCK && level instanceof ServerLevel server) {
            Automation.queried(server, pos, entity);
        }
    }
}
