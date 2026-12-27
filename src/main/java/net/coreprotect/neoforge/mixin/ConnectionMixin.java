package net.coreprotect.neoforge.mixin;

import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.coreprotect.neoforge.track.Tracker;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerPlayerConnection;

/** Notes whose packet the network thread is handling, so the work it queues for the main thread can be traced back to that player. */
@Mixin(Connection.class)
public abstract class ConnectionMixin {

    @WrapMethod(method = "genericsFtw")
    private static void coreprotect$packet(Packet<?> packet, PacketListener listener, Operation<Void> original) {
        if (!(listener instanceof ServerPlayerConnection player)) {
            original.call(packet, listener);
            return;
        }
        Tracker.PACKET.set(new Tracker.PacketContext(player.getPlayer(), packet));
        try {
            original.call(packet, listener);
        }
        finally {
            Tracker.PACKET.remove();
        }
    }
}
