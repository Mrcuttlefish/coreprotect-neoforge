package net.coreprotect.neoforge.track;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import net.neoforged.neoforge.items.wrapper.InvWrapper;

/** Reads and changes item storage of any kind: vanilla containers, NeoForge item handlers, and anything built on them. */
public final class Items {

    /** Above this many slots a storage is not compared on every click. */
    private static final int MAX_SLOTS = 8192;

    private Items() {
    }

    /** Item plus components, ignoring the count. */
    public record Key(ItemStack stack) {
        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && ItemStack.isSameItemSameComponents(stack, k.stack);
        }

        @Override
        public int hashCode() {
            return ItemStack.hashItemAndComponents(stack);
        }
    }

    public record Change(ItemStack item, int amount, int slot) {
    }

    public static final class Snapshot {
        private final Map<Key, long[]> counts = new LinkedHashMap<>();

        void add(ItemStack stack, int slot) {
            if (stack == null || stack.isEmpty()) {
                return;
            }
            long[] c = counts.get(new Key(stack));
            if (c == null) {
                counts.put(new Key(stack.copyWithCount(1)), c = new long[] { 0, slot });
            }
            c[0] += stack.getCount();
        }

        /** @return what has to be added to this snapshot to get {@code later}; removals are negative */
        public List<Change> changesTo(Snapshot later) {
            List<Change> out = new ArrayList<>();
            for (Map.Entry<Key, long[]> e : counts.entrySet()) {
                long[] now = later.counts.get(e.getKey());
                long diff = (now == null ? 0 : now[0]) - e.getValue()[0];
                if (diff != 0) {
                    out.add(new Change(e.getKey().stack, clamp(diff), (int) (diff > 0 ? now[1] : e.getValue()[1])));
                }
            }
            for (Map.Entry<Key, long[]> e : later.counts.entrySet()) {
                if (!counts.containsKey(e.getKey())) {
                    out.add(new Change(e.getKey().stack, clamp(e.getValue()[0]), (int) e.getValue()[1]));
                }
            }
            return out;
        }

        private static int clamp(long v) {
            return (int) Math.max(-Integer.MAX_VALUE, Math.min(Integer.MAX_VALUE, v));
        }
    }

    public static IItemHandler of(ServerLevel level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || unopened(be)) {
            return null;
        }
        try {
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null);
            if (handler != null && handler.getSlots() > 0) {
                return handler;
            }
        }
        catch (RuntimeException e) {
            // Some mods assume a side is always given. Fall through to the plain container.
        }
        return be instanceof Container c ? new InvWrapper(c) : null;
    }

    /** @return whether looking inside would roll the loot, which only the first player to open it should do */
    public static boolean unopened(BlockEntity be) {
        return be instanceof RandomizableContainer r && r.getLootTable() != null;
    }

    public static IItemHandler of(Entity entity) {
        if (entity instanceof Container c) {
            return new InvWrapper(c);
        }
        try {
            return entity.getCapability(Capabilities.ItemHandler.ENTITY, null);
        }
        catch (RuntimeException e) {
            return null;
        }
    }

    public static Snapshot snapshot(IItemHandler handler) {
        if (handler == null) {
            return null;
        }
        int slots = handler.getSlots();
        if (slots > MAX_SLOTS) {
            return null;
        }
        Snapshot s = new Snapshot();
        for (int i = 0; i < slots; i++) {
            s.add(handler.getStackInSlot(i), i);
        }
        return s;
    }

    /** @return how many could not be inserted */
    public static int insert(IItemHandler handler, ItemStack item, int amount, int slot) {
        // The original slot first: inputs, outputs and fuel only make sense where they were.
        if (slot >= 0 && slot < handler.getSlots() && handler instanceof IItemHandlerModifiable m) {
            ItemStack there = handler.getStackInSlot(slot);
            int limit = Math.max(1, Math.min(handler.getSlotLimit(slot), item.getMaxStackSize()));
            if (there.isEmpty()) {
                int put = Math.min(limit, amount);
                m.setStackInSlot(slot, item.copyWithCount(put));
                amount -= put;
            }
        }
        for (int i = 0; i < handler.getSlots() && amount > 0; i++) {
            while (amount > 0) {
                int offer = Math.min(amount, Math.max(1, item.getMaxStackSize()));
                int left = handler.insertItem(i, item.copyWithCount(offer), false).getCount();
                if (left >= offer) {
                    break;
                }
                amount -= offer - left;
            }
        }
        return amount;
    }

    /**
     * Takes one tool, backpack or other unstackable item whose data has changed since it was logged: it wore down, or was given an
     * id when first used.
     *
     * @return how many were not there to take
     */
    public static int extractChanged(IItemHandler handler, ItemStack item, int amount) {
        if (item.getMaxStackSize() > 1) {
            return amount;
        }
        for (int i = handler.getSlots() - 1; i >= 0 && amount > 0; i--) {
            ItemStack there = handler.getStackInSlot(i);
            if (ItemStack.isSameItem(there, item) && java.util.Objects.equals(there.get(DataComponents.CUSTOM_NAME), item.get(DataComponents.CUSTOM_NAME))) {
                amount = amount - 1 + extract(handler, there.copy(), 1);
            }
        }
        return amount;
    }

    /** @return how many were not there to take */
    public static int extract(IItemHandler handler, ItemStack item, int amount) {
        for (int i = handler.getSlots() - 1; i >= 0 && amount > 0; i--) {
            while (amount > 0 && ItemStack.isSameItemSameComponents(handler.getStackInSlot(i), item)) {
                int before = handler.getStackInSlot(i).getCount();
                int got = handler.extractItem(i, amount, false).getCount();
                if (got == 0 && handler instanceof IItemHandlerModifiable m) {
                    got = Math.min(before, amount);
                    m.setStackInSlot(i, got == before ? ItemStack.EMPTY : item.copyWithCount(before - got));
                }
                if (got == 0) {
                    break;
                }
                amount -= got;
            }
        }
        return amount;
    }
}
