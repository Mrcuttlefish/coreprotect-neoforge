package net.coreprotect.neoforge.mixin;

import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.coreprotect.neoforge.track.Tracker;
import net.minecraft.server.level.ServerPlayer;

@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {

    @WrapMethod(method = "doTick")
    private void coreprotect$tick(Operation<Void> original) {
        Tracker.push(this);
        try {
            original.call();
        }
        finally {
            Tracker.pop();
        }
    }
}
