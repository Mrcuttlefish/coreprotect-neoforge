package net.coreprotect.client;

import com.mojang.blaze3d.platform.InputConstants;

import net.coreprotect.protocol.Packets;
import net.coreprotect.protocol.Protocol;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyModifier;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = CoreProtectClient.ID, dist = Dist.CLIENT)
public final class CoreProtectClient {

    public static final String ID = "coreprotect_client";

    private static final String KEYS = "key.categories." + ID;
    static final KeyMapping OPEN = new KeyMapping("key." + ID + ".open", KeyConflictContext.IN_GAME, KeyModifier.ALT, InputConstants.Type.KEYSYM, InputConstants.KEY_L, KEYS);
    static final KeyMapping INSPECT = new KeyMapping("key." + ID + ".inspect", KeyConflictContext.IN_GAME, KeyModifier.ALT, InputConstants.Type.KEYSYM, InputConstants.KEY_I, KEYS);

    private static boolean openSoon;
    private static int ticks;

    public CoreProtectClient(IEventBus modBus) {
        modBus.addListener(Protocol::register);
        Protocol.client = Session::receive;
        modBus.addListener((RegisterKeyMappingsEvent e) -> {
            e.register(OPEN);
            e.register(INSPECT);
        });
        NeoForge.EVENT_BUS.addListener((RegisterClientCommandsEvent e) -> e.getDispatcher().register(Commands.literal("cogui").executes(c -> {
            openSoon = true; // the chat screen closes after this
            return 1;
        })));
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn e) -> Session.reset());
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> Session.reset());
        NeoForge.EVENT_BUS.addListener(CoreProtectClient::tick);
        Highlights.register(NeoForge.EVENT_BUS);
    }

    static net.minecraft.network.chat.MutableComponent text(String key, Object... args) {
        return Component.translatable(ID + "." + key, args);
    }

    private static void tick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        boolean open = openSoon;
        openSoon = false;
        while (OPEN.consumeClick()) {
            open = true;
        }
        boolean inspect = false;
        while (INSPECT.consumeClick()) {
            inspect = true;
        }
        if (inspect) {
            HitResult hit = mc.hitResult;
            if (hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK) {
                Session.inspect(block.getBlockPos());
                open = true;
            }
            else {
                mc.player.displayClientMessage(text("inspect.nothing"), true);
            }
        }
        if (open && mc.screen == null) {
            mc.setScreen(new LogScreen());
        }
        // Notice within seconds when a permission is taken away while its data is on screen.
        if (++ticks % 100 == 0 && (mc.screen instanceof LogScreen || Highlights.active())) {
            Session.send(new Packets.Hello());
        }
    }
}
