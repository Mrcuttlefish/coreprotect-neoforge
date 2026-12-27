package net.coreprotect.neoforge.compat;

import java.util.Optional;
import java.util.UUID;

import net.coreprotect.neoforge.track.Items;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;
import net.p3pp3rf1y.sophisticatedbackpacks.backpack.BackpackItem;
import net.p3pp3rf1y.sophisticatedbackpacks.backpack.BackpackStorage;
import net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.BackpackWrapper;
import net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.IBackpackWrapper;
import net.p3pp3rf1y.sophisticatedbackpacks.common.gui.BackpackContainer;
import net.p3pp3rf1y.sophisticatedbackpacks.common.gui.BackpackContext.ContextType;
import net.p3pp3rf1y.sophisticatedcore.common.gui.StorageContainerMenuBase;
import net.p3pp3rf1y.sophisticatedcore.init.ModCoreDataComponents;

/**
 * Sophisticated Backpacks keep their contents in a world-wide store and only an id on the item, so saving the block or item alone
 * would lose them. Sophisticated Storage shares the menu code.
 */
public final class SophisticatedCompat {

    private static final String CONTENTS = "coreprotect_backpack";
    private static final String UUID_KEY = "sophisticatedcore:storage_uuid";

    /** @param own the player's own carried backpack. @param id set when the contents belong to a carried or nested backpack */
    public record Storage(boolean own, BlockPos pos, Entity holder, UUID id) {
    }

    private SophisticatedCompat() {
    }

    public static Storage storage(AbstractContainerMenu menu, ServerPlayer player) {
        if (!(menu instanceof StorageContainerMenuBase<?> m)) {
            return null;
        }
        Optional<BlockPos> pos = m.getBlockPosition();
        if (!Mods.BACKPACKS || !(menu instanceof BackpackContainer b)) {
            return pos.map(p -> new Storage(false, p, null, null)).orElse(null);
        }
        ContextType type = b.getBackpackContext().getType();
        UUID id = b.getStorageWrapper().getContentsUuid().orElse(null);
        return switch (type) {
            case BLOCK_BACKPACK -> new Storage(false, pos.orElse(player.blockPosition()), null, null);
            case BLOCK_SUB_BACKPACK -> new Storage(false, pos.orElse(player.blockPosition()), null, id);
            case ANOTHER_PLAYER_BACKPACK, ANOTHER_PLAYER_SUB_BACKPACK -> new Storage(false, null, b.getEntity().orElse(player), id);
            default -> new Storage(true, null, null, id);
        };
    }

    public static IItemHandler contents(AbstractContainerMenu menu) {
        return menu instanceof StorageContainerMenuBase<?> m ? m.getStorageWrapper().getInventoryHandler() : null;
    }

    private static CompoundTag components(CompoundTag blockNbt) {
        CompoundTag data = blockNbt.getCompound("backpackData");
        return data.contains("components") ? data.getCompound("components") : null;
    }

    /** Adds a copy of the backpack's contents to the data saved for a broken backpack block. */
    public static void attachContents(ServerLevel level, CompoundTag blockNbt) {
        CompoundTag c = components(blockNbt);
        Tag id = c == null ? null : c.get(UUID_KEY);
        if (id != null) {
            BackpackStorage.get(level).getBackpackContents(NbtUtils.loadUUID(id)).ifPresent(t -> blockNbt.put(CONTENTS, t.copy()));
        }
    }

    /**
     * Prepares saved data for being put back. The restored block gets its own copy of the contents under a new id, and the same
     * items are taken out of the original backpack: whoever carried it off keeps neither the loot nor remote access to it.
     */
    public static CompoundTag beforeRestore(ServerLevel level, CompoundTag saved) {
        if (!saved.contains(CONTENTS)) {
            return saved;
        }
        CompoundTag nbt = saved.copy();
        CompoundTag contents = nbt.getCompound(CONTENTS);
        nbt.remove(CONTENTS);
        CompoundTag components = components(nbt);
        ItemStack original = ItemStack.parseOptional(level.registryAccess(), nbt.getCompound("backpackData"));
        UUID fresh = UUID.randomUUID();
        BackpackStorage.get(level).setBackpackContents(fresh, contents);
        BackpackStorage.get(level).setDirty();
        components.put(UUID_KEY, NbtUtils.createUUID(fresh));
        if (original.getItem() instanceof BackpackItem) {
            ItemStack restored = original.copy();
            restored.set(ModCoreDataComponents.STORAGE_UUID.get(), fresh);
            IItemHandler from = BackpackWrapper.fromStack(original).getInventoryHandler();
            IItemHandler in = BackpackWrapper.fromStack(restored).getInventoryHandler();
            for (int i = 0; i < in.getSlots(); i++) {
                ItemStack s = in.getStackInSlot(i);
                if (!s.isEmpty()) {
                    Items.extract(from, s, s.getCount());
                }
            }
        }
        return nbt;
    }

    /** @return the contents of a carried backpack, or null when it is not currently in use anywhere */
    public static IItemHandler byId(Iterable<ServerPlayer> online, UUID id) {
        for (ServerPlayer p : online) {
            IItemHandler found = search(p, id);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static IItemHandler search(Player player, UUID id) {
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            IItemHandler h = match(player.getInventory().getItem(i), id);
            if (h != null) {
                return h;
            }
        }
        if (Mods.CURIOS && player instanceof ServerPlayer sp) {
            IItemHandler curios = CuriosCompat.inventory(sp);
            for (int i = 0; curios != null && i < curios.getSlots(); i++) {
                IItemHandler h = match(curios.getStackInSlot(i), id);
                if (h != null) {
                    return h;
                }
            }
        }
        return null;
    }

    private static IItemHandler match(ItemStack stack, UUID id) {
        if (!(stack.getItem() instanceof BackpackItem)) {
            return null;
        }
        IBackpackWrapper w = BackpackWrapper.fromStack(stack);
        return id.equals(stack.get(ModCoreDataComponents.STORAGE_UUID.get())) ? w.getInventoryHandler() : null;
    }
}
