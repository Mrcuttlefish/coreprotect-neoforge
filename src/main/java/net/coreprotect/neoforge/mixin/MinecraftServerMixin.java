package net.coreprotect.neoforge.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import net.coreprotect.neoforge.track.Tracker;
import net.minecraft.server.MinecraftServer;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin {

    /** Covers vanilla packets and every mod's custom packets alike: all of them reach the main thread through this method. */
    @ModifyVariable(method = "wrapRunnable(Ljava/lang/Runnable;)Lnet/minecraft/server/TickTask;", at = @At("HEAD"), argsOnly = true)
    private Runnable coreprotect$attribute(Runnable task) {
        Tracker.PacketContext context = Tracker.PACKET.get();
        return context == null ? task : () -> Tracker.runPacket(context, task);
    }
}
