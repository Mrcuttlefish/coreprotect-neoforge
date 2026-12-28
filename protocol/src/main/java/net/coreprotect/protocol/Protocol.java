package net.coreprotect.protocol;

import java.util.function.BiConsumer;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * The packets between the server mod and the optional client GUI. All of them are optional: either side may lack them, and players
 * can join regardless. Both mods carry this library; in single player only one copy is loaded and the packets are registered once.
 */
public final class Protocol {

    public static final String VERSION = "1";

    /** Set by the server mod. Everything arriving here is unverified input from a client. */
    public static volatile BiConsumer<ServerPlayer, CustomPacketPayload> server = (player, packet) -> {
    };
    /** Set by the client mod. */
    public static volatile java.util.function.Consumer<CustomPacketPayload> client = packet -> {
    };

    private static boolean registered;

    private Protocol() {
    }

    static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> type(String name) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("coreprotect", name));
    }

    public static synchronized void register(RegisterPayloadHandlersEvent event) {
        if (registered) {
            return;
        }
        registered = true;
        PayloadRegistrar r = event.registrar(VERSION).optional();
        toServer(r, Packets.Hello.TYPE, Packets.Hello.CODEC);
        toServer(r, Packets.Search.TYPE, Packets.Search.CODEC);
        toServer(r, Packets.Inspect.TYPE, Packets.Inspect.CODEC);
        toServer(r, Packets.Act.TYPE, Packets.Act.CODEC);
        toClient(r, Packets.Access.TYPE, Packets.Access.CODEC);
        toClient(r, Packets.Results.TYPE, Packets.Results.CODEC);
        toClient(r, Packets.Message.TYPE, Packets.Message.CODEC);
    }

    private static <T extends CustomPacketPayload> void toServer(PayloadRegistrar r, CustomPacketPayload.Type<T> type, StreamCodec<RegistryFriendlyByteBuf, T> codec) {
        r.playToServer(type, codec, (packet, context) -> {
            if (context.player() instanceof ServerPlayer p) {
                server.accept(p, packet);
            }
        });
    }

    private static <T extends CustomPacketPayload> void toClient(PayloadRegistrar r, CustomPacketPayload.Type<T> type, StreamCodec<RegistryFriendlyByteBuf, T> codec) {
        r.playToClient(type, codec, (packet, context) -> client.accept(packet));
    }
}
