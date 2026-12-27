package net.coreprotect.neoforge.track;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import net.coreprotect.neoforge.CoreProtectNeo;
import net.coreprotect.neoforge.Settings;
import net.coreprotect.neoforge.compat.Mods;
import net.coreprotect.neoforge.compat.SophisticatedCompat;
import net.coreprotect.neoforge.db.Db;
import net.coreprotect.neoforge.db.Table;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundContainerButtonClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundPlaceRecipePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundSignUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.SlotItemHandler;
import net.neoforged.neoforge.items.wrapper.InvWrapper;
import net.neoforged.neoforge.items.wrapper.PlayerArmorInvWrapper;
import net.neoforged.neoforge.items.wrapper.PlayerInvWrapper;
import net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper;
import net.neoforged.neoforge.items.wrapper.PlayerOffhandInvWrapper;

/** One packet from one player. Compares the clicked block, entity and open container before and after, whatever mod handles them. */
public final class PlayerFrame {

    /** What an open menu belongs to. */
    private record Source(ServerLevel level, BlockPos pos, Entity entity, String target) {
    }

    private static final Source NONE = new Source(null, null, null, null);
    private static final Map<AbstractContainerMenu, Source> MENUS = new WeakHashMap<>();
    /** Changes of only these are use, not editing: opening a door, flipping a lever. */
    private static final Set<String> USE = Set.of("open", "powered", "triggered", "occupied", "in_wall", "power", "lit", "enabled");

    final ServerPlayer player;
    final List<Tracker.Pending> rows = new ArrayList<>();
    BlockPos target;
    CompoundTag nbt;

    private final Packet<?> packet;
    private ServerLevel level;
    private BlockState state;
    private Items.Snapshot items;
    private Entity entity;
    private CompoundTag entityNbt;
    private AbstractContainerMenu menu;
    private Source menuSource;
    private Items.Snapshot menuItems;

    PlayerFrame(ServerPlayer player, Packet<?> packet) {
        this.player = player;
        this.packet = packet;
    }

    void begin() {
        if (!Db.INSTANCE.isRunning()) {
            return;
        }
        try {
            level = player.serverLevel();
            menu = player.containerMenu;
            if (packet instanceof ServerboundUseItemOnPacket p) {
                target(p.getHitResult().getBlockPos());
            }
            else if (packet instanceof ServerboundPlayerActionPacket p && p.getAction().ordinal() <= ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK.ordinal()) {
                target(p.getPos());
            }
            else if (packet instanceof ServerboundSignUpdatePacket p) {
                target(p.getPos());
            }
            else if (packet instanceof ServerboundInteractPacket p) {
                entity = p.getTarget(level);
                if (entity != null && watched(entity)) {
                    entityNbt = Tracker.save(entity);
                }
            }
            if (menu != player.inventoryMenu && (packet instanceof ServerboundContainerClickPacket || packet instanceof ServerboundCustomPayloadPacket || packet instanceof ServerboundPlaceRecipePacket || packet instanceof ServerboundContainerButtonClickPacket || packet instanceof ServerboundPlayerActionPacket)) {
                menuSource = MENUS.getOrDefault(menu, NONE);
                if (menuSource != NONE) {
                    if (menuSource.pos != null) {
                        Automation.settle(menuSource.level, menuSource.pos);
                    }
                    menuItems = read(menu, menuSource);
                }
            }
        }
        catch (RuntimeException e) {
            CoreProtectNeo.warnOnce("reading the state before an action", e);
        }
    }

    private static boolean watched(Entity e) {
        return !(e instanceof LivingEntity) || e instanceof ArmorStand;
    }

    private void target(BlockPos pos) {
        // Never load chunks for a packet, and ignore positions no honest client would send. Ships are checked by their own distance.
        if (!level.isLoaded(pos)) {
            return;
        }
        target = pos.immutable();
        state = level.getBlockState(target);
        BlockEntity be = state.hasBlockEntity() ? level.getBlockEntity(target) : null;
        if (be != null) {
            nbt = Tracker.save(be, level);
            Automation.settle(level, target);
            items = Items.snapshot(Items.of(level, target));
        }
    }

    void end() {
        if (level == null) {
            return;
        }
        try {
            Cause cause = Tracker.playerCause(player, Cause.Kind.PLAYER);
            AbstractContainerMenu now = player.containerMenu;
            boolean opened = now != menu && now != player.inventoryMenu;
            if (opened && !MENUS.containsKey(now)) {
                MENUS.put(now, sourceOf(now));
            }
            compareBlock(cause, opened);
            compareEntity(cause);
            if (menuItems != null) {
                Items.Snapshot after = read(menu, menuSource);
                List<Items.Change> changes = after == null ? List.of() : menuItems.changesTo(after);
                if (!changes.isEmpty()) {
                    if (menuSource.pos != null) {
                        Automation.flush(menuSource.level, menuSource.pos);
                    }
                    Tracker.containerRows(cause, menuSource.level, menuSource.pos != null ? menuSource.pos : menuSource.entity.blockPosition(), changes, menuSource.target);
                }
            }
        }
        catch (RuntimeException e) {
            CoreProtectNeo.warnOnce("comparing the state after an action", e);
        }
        finally {
            flush();
            Automation.resync();
        }
    }

    private void flush() {
        for (Tracker.Pending p : rows) {
            if (p.late() != null) {
                BlockEntity be = p.late().level().getBlockEntity(p.late().pos());
                if (be != null) {
                    Tracker.tagOwner(be, p.late().cause());
                    p.row().meta(9, Tracker.save(be, p.late().level()));
                }
            }
            Db.INSTANCE.queue(p.row());
        }
        rows.clear();
    }

    private void compareBlock(Cause cause, boolean opened) {
        if (target == null || !level.isLoaded(target)) {
            return;
        }
        BlockState after = level.getBlockState(target);
        if (after.getBlock() != state.getBlock() || after.isAir()) {
            return; // replaced or removed, which is logged already
        }
        boolean used = opened;
        boolean edited = false;
        if (after != state) {
            for (Property<?> p : after.getProperties()) {
                if (!after.getValue(p).equals(state.getValue(p))) {
                    if (USE.contains(p.getName())) {
                        used = true;
                    }
                    else {
                        edited = true;
                    }
                }
            }
        }
        BlockEntity be = after.hasBlockEntity() ? level.getBlockEntity(target) : null;
        CompoundTag now = be == null ? null : Tracker.save(be, level);
        boolean moved = false;
        // A loot chest fills itself the first time it is opened. That is not the player putting items in.
        if (items != null && (nbt == null || !nbt.contains("LootTable"))) {
            Items.Snapshot after0 = Items.snapshot(Items.of(level, target));
            if (after0 != null) {
                List<Items.Change> changes = items.changesTo(after0);
                if (!changes.isEmpty()) {
                    moved = true;
                    Automation.flush(level, target);
                    Tracker.containerRows(cause, level, target, changes, null);
                }
            }
        }
        if (!edited && !opened && !moved && nbt != null && now != null && !nbt.equals(now)) {
            edited = true;
        }
        if (edited && Settings.BLOCK_MODIFY.get()) {
            CompoundTag meta = new CompoundTag();
            meta.putString("state", States.write(state));
            if (nbt != null) {
                meta.put("old", nbt);
            }
            if (now != null) {
                meta.put("new", now);
            }
            Tracker.emit(Tracker.blockRow(Db.INSTANCE.nextRowId(), cause, level, target, after, meta, 6), null);
            if (packet instanceof ServerboundSignUpdatePacket p && be instanceof SignBlockEntity) {
                Tracker.textRow(Table.SIGN, player, target, String.join(" | ", p.getLines()).strip());
            }
        }
        else if (used && Settings.INTERACTIONS.get()) {
            Tracker.emit(Tracker.blockRow(Db.INSTANCE.nextRowId(), cause, level, target, after, null, 2), null);
        }
    }

    private void compareEntity(Cause cause) {
        if (entityNbt == null || entity.isRemoved()) {
            return;
        }
        CompoundTag after = Tracker.save(entity);
        if (after == null) {
            return;
        }
        CompoundTag before = entityNbt.copy();
        CompoundTag stripped = after.copy();
        for (String moving : new String[] { "Pos", "Motion", "Rotation", "FallDistance", "Air", "Fire", "OnGround", "PortalCooldown" }) {
            before.remove(moving);
            stripped.remove(moving);
        }
        if (!before.equals(stripped)) {
            CompoundTag meta = new CompoundTag();
            meta.put("old", entityNbt);
            meta.put("new", after);
            Tracker.entityRow(cause, level, entity, meta, 5);
        }
    }

    private Source sourceOf(AbstractContainerMenu opened) {
        if (Mods.SOPHISTICATED) {
            SophisticatedCompat.Storage s = SophisticatedCompat.storage(opened, player);
            if (s != null) {
                if (s.own()) {
                    return NONE; // a player's own backpack is their inventory
                }
                return new Source(level, s.pos(), s.holder(), s.id() == null ? null : "backpack:" + s.id());
            }
        }
        if (target != null && packet instanceof ServerboundUseItemOnPacket) {
            return level.getBlockEntity(target) == null ? NONE : new Source(level, target, null, null);
        }
        if (entity != null && packet instanceof ServerboundInteractPacket) {
            return new Source(level, null, entity, "entity:" + entity.getStringUUID());
        }
        return NONE;
    }

    private Items.Snapshot read(AbstractContainerMenu menu, Source s) {
        if (Mods.SOPHISTICATED) {
            IItemHandler h = SophisticatedCompat.contents(menu);
            if (h != null) {
                return Items.snapshot(h);
            }
        }
        IItemHandler handler;
        if (s.pos != null) {
            if (!s.level.isLoaded(s.pos) || s.level.getBlockEntity(s.pos) == null) {
                return null;
            }
            handler = Items.of(s.level, s.pos);
        }
        else {
            if (s.entity.isRemoved()) {
                return null;
            }
            handler = Items.of(s.entity);
        }
        List<Slot> storage = new ArrayList<>();
        for (Slot slot : menu.slots) {
            if (!(slot.container instanceof Inventory || slot.container instanceof CraftingContainer || slot.container instanceof ResultContainer || slot.container instanceof PlayerEnderChestContainer) && !isPlayerSlot(slot)) {
                storage.add(slot);
            }
        }
        // Some machines expose only part of their slots to pipes; the menu then knows better.
        if (handler != null && handler.getSlots() >= storage.size()) {
            return Items.snapshot(handler);
        }
        Items.Snapshot out = new Items.Snapshot();
        for (Slot slot : storage) {
            out.add(slot.getItem(), slot.getContainerSlot());
        }
        return out;
    }

    private static boolean isPlayerSlot(Slot slot) {
        if (!(slot instanceof SlotItemHandler s)) {
            return false;
        }
        IItemHandler h = s.getItemHandler();
        return h instanceof PlayerMainInvWrapper || h instanceof PlayerInvWrapper || h instanceof PlayerArmorInvWrapper || h instanceof PlayerOffhandInvWrapper || (h instanceof InvWrapper w && w.getInv() instanceof Inventory);
    }
}
