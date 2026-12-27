package net.coreprotect.neoforge.compat;

import net.coreprotect.neoforge.Settings;
import net.coreprotect.neoforge.track.Cause;
import net.coreprotect.neoforge.track.Tracker;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.items.IItemHandler;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.event.CurioChangeEvent;

public final class CuriosCompat {

    private CuriosCompat() {
    }

    public static void register() {
        NeoForge.EVENT_BUS.addListener(CuriosCompat::changed);
    }

    /** @return the player's equipped curios, or null */
    public static IItemHandler inventory(ServerPlayer player) {
        return CuriosApi.getCuriosInventory(player).map(i -> (IItemHandler) i.getEquippedCurios()).orElse(null);
    }

    private static void changed(CurioChangeEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player instanceof FakePlayer || !Settings.CURIOS.get() || !Tracker.active() || player.tickCount < 20) {
            return; // the first ticks after joining report everything already worn
        }
        ItemStack from = event.getFrom();
        ItemStack to = event.getTo();
        if (ItemStack.isSameItem(from, to)) {
            return; // same item with other data, such as a backpack updating its own state
        }
        Cause cause = new Cause(player.getGameProfile().getName(), player.getStringUUID(), null, Cause.Kind.PLAYER);
        if (!from.isEmpty()) {
            Tracker.itemRow(cause, player.serverLevel(), player.blockPosition(), from, from.getCount(), 5);
        }
        if (!to.isEmpty()) {
            Tracker.itemRow(cause, player.serverLevel(), player.blockPosition(), to, to.getCount(), 4);
        }
    }
}
