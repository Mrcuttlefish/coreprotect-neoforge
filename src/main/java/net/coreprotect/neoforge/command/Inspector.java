package net.coreprotect.neoforge.command;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.neoforge.Perms;
import net.coreprotect.neoforge.db.Table;
import net.coreprotect.neoforge.track.Items;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;

/** /co inspect: click things to see their history. Left-click for the block, right-click for its contents and use, or for the space next to it. */
public final class Inspector {

    private static final int LINES = 7;
    private static final Set<UUID> ACTIVE = new HashSet<>();

    private Inspector() {
    }

    public static void register(IEventBus bus) {
        bus.addListener(EventPriority.HIGHEST, Inspector::left);
        bus.addListener(EventPriority.HIGHEST, Inspector::right);
        bus.addListener(EventPriority.HIGHEST, Inspector::breaking);
    }

    static boolean toggle(ServerPlayer player) {
        if (ACTIVE.remove(player.getUUID())) {
            return false;
        }
        ACTIVE.add(player.getUUID());
        return true;
    }

    public static void reset() {
        ACTIVE.clear();
    }

    private static boolean inspecting(net.minecraft.world.entity.player.Player p) {
        if (!(p instanceof ServerPlayer player) || p instanceof FakePlayer || !ACTIVE.contains(p.getUUID())) {
            return false;
        }
        if (!Perms.has(player, "inspect")) {
            ACTIVE.remove(p.getUUID()); // it was taken away while inspecting
            Text.send(player.createCommandSourceStack(), Phrase.INSPECTOR_TOGGLED, Selector.SECOND);
            return false;
        }
        return true;
    }

    private static void breaking(BlockEvent.BreakEvent event) {
        if (inspecting(event.getPlayer())) {
            event.setCanceled(true);
        }
    }

    private static void left(PlayerInteractEvent.LeftClickBlock event) {
        if (!inspecting(event.getEntity())) {
            return;
        }
        event.setCanceled(true);
        if (event.getAction() == PlayerInteractEvent.LeftClickBlock.Action.START) {
            blocks((ServerPlayer) event.getEntity(), event.getPos());
        }
    }

    private static void right(PlayerInteractEvent.RightClickBlock event) {
        if (!inspecting(event.getEntity())) {
            return;
        }
        event.setUseBlock(TriState.FALSE);
        event.setUseItem(TriState.FALSE);
        event.setCanceled(true);
        if (event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        ServerPlayer player = (ServerPlayer) event.getEntity();
        ServerLevel level = player.serverLevel();
        BlockPos pos = event.getPos();
        BlockState state = level.getBlockState(pos);
        if (level.getBlockEntity(pos) != null || state.getProperties().stream().anyMatch(p -> p.getName().equals("open") || p.getName().equals("powered"))) {
            boolean storage = Items.of(level, pos) != null;
            Query automation = Query.at(level, halves(pos, state), Map.of(Table.CONTAINER, Set.of(2, 3)));
            boolean machines = storage && player.isShiftKeyDown();
            Lookup.show(player.createCommandSourceStack(), machines ? automation : Query.at(level, halves(pos, state), Map.of(Table.CONTAINER, Set.of(0, 1), Table.BLOCK, Set.of(2, 6, 7, 8))),
                    Phrase.build(storage ? Phrase.CONTAINER_HEADER : Phrase.INTERACTIONS_HEADER), 1, LINES, Component.literal(Phrase.build(Phrase.NO_DATA_LOCATION, storage ? Selector.SECOND : Selector.THIRD)));
            if (storage && !machines) {
                Lookup.hintAutomation(player.createCommandSourceStack(), automation);
            }
        }
        else {
            blocks(player, pos.relative(event.getFace()));
        }
        player.inventoryMenu.sendAllDataToRemote();
    }

    public static List<BlockPos> halves(BlockPos pos, BlockState state) {
        if (state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            return List.of(pos, pos.relative(ChestBlock.getConnectedDirection(state)));
        }
        return List.of(pos);
    }

    private static void blocks(ServerPlayer player, BlockPos pos) {
        Lookup.show(player.createCommandSourceStack(), Query.at(player.serverLevel(), List.of(pos), Map.of(Table.BLOCK, Set.of(0, 1, 6), Table.ENTITY, Set.of(3, 4, 5))), "CoreProtect", 1, LINES,
                Component.literal(Phrase.build(Phrase.NO_DATA_LOCATION, Selector.FIRST)));
    }
}
