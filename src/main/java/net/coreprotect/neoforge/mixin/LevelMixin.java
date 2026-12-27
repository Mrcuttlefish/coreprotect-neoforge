package net.coreprotect.neoforge.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.coreprotect.neoforge.track.Automation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

@Mixin(Level.class)
public abstract class LevelMixin {

    @Inject(method = "blockEntityChanged", at = @At("HEAD"))
    private void coreprotect$changed(BlockPos pos, CallbackInfo info) {
        if ((Object) this instanceof ServerLevel server) {
            Automation.changed(server, pos);
        }
    }
}
