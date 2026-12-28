package net.coreprotect.itest;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import net.coreprotect.neoforge.track.Items;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.items.IItemHandler;

class Scenarios extends Harness {

    private ServerPlayer owner;
    private ServerPlayer thief;
    private int plot;

    Scenarios(MinecraftServer server) {
        super(server);
    }

    /** A fresh area, far enough from the others that a radius only ever covers one. */
    private BlockPos area() {
        BlockPos at = new BlockPos(plot++ * 64, level.getMinBuildHeight() + 4, 0);
        run(() -> {
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    level.setChunkForced((at.getX() >> 4) + x, z, true);
                }
            }
        });
        stand(owner, at.offset(0, 0, -2));
        stand(thief, at.offset(1, 0, -2));
        return at;
    }

    private BlockState state(BlockPos p) {
        return main(() -> level.getBlockState(p));
    }

    private int count(BlockPos p, String item) {
        return main(() -> {
            IItemHandler h = Items.of(level, p);
            int n = 0;
            for (int i = 0; h != null && i < h.getSlots(); i++) {
                n += h.getStackInSlot(i).is(stack(item, 1).getItem()) ? h.getStackInSlot(i).getCount() : 0;
            }
            return n;
        });
    }

    private int carried(ServerPlayer p, String item) {
        return main(() -> p.getInventory().countItem(stack(item, 1).getItem()));
    }

    private void clear(ServerPlayer p) {
        run(() -> p.getInventory().clearContent());
    }

    private void close(ServerPlayer p) {
        run(p::closeContainer);
    }

    private static boolean mod(String id) {
        return ModList.get().isLoaded(id);
    }

    @Override
    public void run() {
        try {
            level = server.overworld();
            run(() -> {
                server.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
                level.setDayTime(6000);
            });
            ticks(20);
            owner = join("Owner");
            thief = join("Thief");
            ticks(5);
            if (System.getenv("ITEST_COUNT") != null) {
                System.out.println("[ITEST] info  after the crash: " + db("SELECT COUNT(*) FROM {block}"));
                throw new InterruptedException("done");
            }
            if (System.getenv("ITEST_PHASE") != null) {
                scenario("after a restart", this::afterRestart);
                throw new InterruptedException("done");
            }
            scenario("chest: stolen from, broken, rolled back", this::chest);
            scenario("inventory rollback takes stolen items back", this::inventoryRollback);
            scenario("undo and restore", this::undo);
            scenario("later work is not overwritten", this::laterWork);
            scenario("TNT is traced to whoever lit it", this::tnt);
            scenario("creeper", this::creeper);
            scenario("water and torches", this::water);
            scenario("sign edits and item frames", this::sign);
            scenario("animals", this::animals);
            scenario("protection mod cancels a placement", this::cancelled);
            scenario("loot chests are not opened early", this::lootChest);
            scenario("automation: hopper theft", this::hopperTheft);
            scenario("automation: players and machines on one double chest", this::mixed);
            scenario("automation: furnaces are not storage", this::furnace);
            if (mod("create")) {
                scenario("automation: Create chute, funnel and vault", this::createAutomation);
                scenario("Create: machines, depot, copycat, vault", this::create);
                scenario("Create: contraption", this::contraption);
            }
            if (mod("sophisticatedbackpacks")) {
                scenario("Sophisticated Backpacks", this::backpack);
            }
            if (mod("curios") && mod("sophisticatedbackpacks")) {
                scenario("Curios", this::curios);
            }
            if (mod("sable")) {
                scenario("ship: griefed and rolled back", () -> new Ships(this).griefed(area()));
                scenario("ship: destroyed and brought back", () -> new Ships(this).destroyed(area()));
                scenario("ship: damage before take-off and after landing", () -> new Ships(this).landed(area()));
            }
            scenario("every storage block of every installed mod", this::sweep);
            if (System.getenv("ITEST_BENCH") != null) {
                scenario("benchmark", this::benchmark);
            }
            if (System.getenv("ITEST_STORAGE") != null) {
                scenario("database size and speed", this::storage);
            }
            scenario("speed", this::speed);
            if (System.getenv("ITEST_OUTAGE") != null) {
                scenario("database outage", this::outage);
            }
            scenario("switching databases", this::migrate);
            if (System.getenv("ITEST_CRASH") != null) {
                scenario("crash", this::crash);
            }
            scenario("gui: permissions", () -> new GuiTests(this, owner, thief).run(area()));
            scenario("lookup and other commands run", this::commands);
            scenario("damage left for after the restart", this::beforeRestart);
        }
        catch (InterruptedException done) {
            // phase two ends here
        }
        catch (Throwable t) {
            failed++;
            t.printStackTrace(System.out);
        }
        System.out.println("[ITEST] DONE passed=" + passed + " failed=" + failed);
        server.halt(false);
    }

    ServerPlayer owner() {
        return owner;
    }

    ServerPlayer thief() {
        return thief;
    }

    private void chest() {
        BlockPos at = area();
        place(owner, "minecraft:chest", at);
        clear(owner);
        run(() -> owner.getInventory().setItem(9, stack("minecraft:diamond", 40)));
        use(owner, at, Direction.UP);
        shiftClick(owner, 27);
        close(owner);
        check("deposit logged", rows("container", "Owner", "minecraft:diamond", 1) == 1 && count(at, "minecraft:diamond") == 40);

        clear(thief);
        use(thief, at, Direction.UP);
        shiftClick(thief, 0);
        close(thief);
        check("theft logged", rows("container", "Thief", "minecraft:diamond", 0) == 1 && count(at, "minecraft:diamond") == 0);
        breakBlock(thief, at);
        check("break logged", state(at).isAir() && rows("block", "Thief", "minecraft:chest", 0) == 1);

        command(thief, "co rb u:Thief t:1h r:10");
        check("chest is back with its contents", state(at).is(Blocks.CHEST) && count(at, "minecraft:diamond") == 40);
        check("rows marked as rolled back", db("SELECT COUNT(*) FROM {container} t JOIN {user} u ON u.id=t.user_id WHERE u.name='Thief' AND rolled_back=1") == 1);
    }

    private void inventoryRollback() {
        check("thief still has the loot", carried(thief, "minecraft:diamond") == 40);
        command(owner, "co rb u:Thief t:1h a:inventory");
        check("loot removed from the thief", carried(thief, "minecraft:diamond") == 0);
    }

    private void undo() {
        BlockPos at = area();
        run(() -> level.setBlockAndUpdate(at, Blocks.OAK_STAIRS.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.WEST)));
        breakBlock(thief, at);
        command(owner, "co rb u:Thief t:1h r:10");
        check("exact state restored", state(at).is(Blocks.OAK_STAIRS) && state(at).getValue(BlockStateProperties.HORIZONTAL_FACING) == Direction.WEST);
        command(owner, "co undo");
        check("undo reverts the rollback", state(at).isAir());
        command(owner, "co rb u:Thief t:1h r:10");
        command(owner, "co rs u:Thief t:1h r:10");
        check("restore repeats the change", state(at).isAir());
    }

    private void laterWork() {
        BlockPos at = area();
        run(() -> level.setBlockAndUpdate(at, Blocks.GOLD_BLOCK.defaultBlockState()));
        breakBlock(thief, at);
        place(owner, "minecraft:bookshelf", at);
        command(owner, "co rb u:Thief t:1h r:10");
        check("owner's new block kept", state(at).is(Blocks.BOOKSHELF));
        command(owner, "co rb u:Thief t:1h r:10 #force");
        check("#force overwrites", state(at).is(Blocks.GOLD_BLOCK));
    }

    private void tnt() {
        BlockPos at = area();
        run(() -> {
            for (BlockPos p : BlockPos.betweenClosed(at.offset(2, 0, 2), at.offset(4, 2, 4))) {
                level.setBlockAndUpdate(p, Blocks.OAK_PLANKS.defaultBlockState());
            }
        });
        place(thief, "minecraft:tnt", at.offset(1, 0, 3));
        hold(thief, stack("minecraft:flint_and_steel", 1));
        use(thief, at.offset(1, 0, 3), Direction.UP);
        stand(thief, at.offset(0, 0, -14));
        stand(owner, at.offset(0, 0, -15));
        ticks(90);
        long n = rows("block", "Thief", "minecraft:oak_planks", 0);
        check("explosion logged to the player (" + n + " planks)", n > 3);
        command(owner, "co rb u:Thief t:1h r:30");
        boolean all = main(() -> BlockPos.betweenClosedStream(at.offset(2, 0, 2), at.offset(4, 2, 4)).allMatch(p -> level.getBlockState(p).is(Blocks.OAK_PLANKS)));
        check("house whole again", all);
        check("TNT itself is gone", state(at.offset(1, 0, 3)).isAir());
    }

    private void creeper() {
        BlockPos at = area();
        run(() -> {
            for (BlockPos p : BlockPos.betweenClosed(at.offset(1, 0, 1), at.offset(3, 1, 3))) {
                level.setBlockAndUpdate(p, Blocks.DIRT.defaultBlockState());
            }
            Creeper c = EntityType.CREEPER.create(level);
            c.setPos(at.getX() + 0.5, at.getY(), at.getZ() + 2.5);
            c.ignite();
            level.addFreshEntity(c);
        });
        ticks(50);
        check("logged as #creeper", rows("block", "#creeper", "minecraft:dirt", 0) > 0);
        command(owner, "co rb u:#creeper t:1h r:20");
        check("hole filled", main(() -> BlockPos.betweenClosedStream(at.offset(1, 0, 1), at.offset(3, 1, 3)).allMatch(p -> level.getBlockState(p).is(Blocks.DIRT))));
    }

    private void water() {
        BlockPos at = area();
        run(() -> {
            level.setBlockAndUpdate(at.offset(2, 0, 0), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(at.offset(2, 0, 1), Blocks.WALL_TORCH.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH));
            level.setBlockAndUpdate(at.offset(0, 0, 3), Blocks.TORCH.defaultBlockState());
        });
        breakBlock(thief, at.offset(2, 0, 0));
        check("torch that lost its wall logged", rows("block", "Thief", "minecraft:wall_torch", 0) == 1);
        run(() -> level.setBlockAndUpdate(at.offset(0, -1, 2), Blocks.STONE.defaultBlockState()));
        hold(thief, stack("minecraft:water_bucket", 1));
        packet(thief, new net.minecraft.network.protocol.game.ServerboundMovePlayerPacket.Rot(0, 60, true));
        run(() -> {
            thief.setXRot(50);
            thief.setYRot(0);
        });
        packet(thief, new net.minecraft.network.protocol.game.ServerboundUseItemPacket(net.minecraft.world.InteractionHand.MAIN_HAND, 0, 0, 50));
        ticks(60);
        check("water placed by player logged", rows("block", "Thief", "minecraft:water", 1) > 0);
        check("torch washed away logged to the player", rows("block", "Thief", "minecraft:torch", 0) == 1);
        command(owner, "co rb u:Thief t:1h r:20");
        ticks(40);
        check("wall, both torches back, water gone", state(at.offset(2, 0, 0)).is(Blocks.STONE) && state(at.offset(2, 0, 1)).is(Blocks.WALL_TORCH) && state(at.offset(0, 0, 3)).is(Blocks.TORCH)
                && main(() -> BlockPos.betweenClosedStream(at.offset(-6, 0, -6), at.offset(6, 0, 6)).allMatch(p -> level.getFluidState(p).isEmpty())));
    }

    private void sign() {
        BlockPos at = area();
        place(owner, "minecraft:oak_sign", at);
        packet(owner, new net.minecraft.network.protocol.game.ServerboundSignUpdatePacket(at, true, "hello", "world", "", ""));
        check("sign text logged", db("SELECT COUNT(*) FROM {sign} WHERE message LIKE 'hello | world%'") == 1);
        net.minecraft.world.entity.decoration.ItemFrame frame = main(() -> {
            level.setBlockAndUpdate(at.offset(3, 0, 1), Blocks.STONE.defaultBlockState());
            net.minecraft.world.entity.decoration.ItemFrame f = new net.minecraft.world.entity.decoration.ItemFrame(level, at.offset(3, 0, 0), Direction.NORTH);
            f.setItem(stack("minecraft:emerald", 1), false);
            level.addFreshEntity(f);
            return f;
        });
        UUID id = frame.getUUID();
        run(() -> thief.setGameMode(GameType.SURVIVAL));
        packet(thief, net.minecraft.network.protocol.game.ServerboundInteractPacket.createAttackPacket(frame, false));
        check("item knocked out of the frame logged", main(() -> frame.getItem().isEmpty()) && rows("entity", "Thief", "minecraft:item_frame", 5) == 1);
        ticks(12);
        packet(thief, net.minecraft.network.protocol.game.ServerboundInteractPacket.createAttackPacket(frame, false));
        check("frame broken logged", rows("entity", "Thief", "minecraft:item_frame", 3) == 1);
        run(() -> thief.setGameMode(GameType.CREATIVE));
        command(owner, "co rb u:Thief t:1h r:20");
        check("frame back with its item", main(() -> level.getEntity(id) instanceof net.minecraft.world.entity.decoration.ItemFrame f && f.getItem().is(net.minecraft.world.item.Items.EMERALD)));
    }

    private void animals() {
        BlockPos at = area();
        Cow cow = main(() -> {
            Cow c = EntityType.COW.create(level);
            c.setPos(at.getX() + 2.5, at.getY(), at.getZ() + 0.5);
            c.setCustomName(net.minecraft.network.chat.Component.literal("Bessie"));
            level.addFreshEntity(c);
            return c;
        });
        run(() -> cow.hurt(level.damageSources().playerAttack(thief), 1000));
        ticks(25);
        check("kill logged", rows("entity", "Thief", "minecraft:cow", 3) == 1);
        command(owner, "co rb u:Thief t:1h r:20");
        check("cow is back, alive, with its name", main(() -> level.getEntity(cow.getUUID()) instanceof Cow c && c.isAlive() && c.getHealth() > 0 && c.getName().getString().equals("Bessie")));
    }

    private void cancelled() {
        BlockPos at = area();
        java.util.function.Consumer<net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent> deny = e -> {
            if (e.getPos().equals(at)) {
                e.setCanceled(true);
            }
        };
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent.class, deny);
        place(thief, "minecraft:emerald_block", at);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.unregister(deny);
        check("refused placement leaves no trace", state(at).isAir() && rows("block", "Thief", "minecraft:emerald_block", 1) == 0 && rows("block", "Thief", "minecraft:emerald_block", 0) == 0);
    }

    private long moved(BlockPos p, String user, String source, String item, int action) {
        return db("SELECT COALESCE(SUM(amount),0) FROM {container} t JOIN {user} u ON u.id=t.user_id JOIN {material} m ON m.id=t.type LEFT JOIN {material} s ON s.id=t.source WHERE t.x=" + p.getX() + " AND t.y=" + p.getY() + " AND t.z=" + p.getZ()
                + " AND u.name='" + user + "' AND m.name='" + item + "' AND action=" + action + (source == null ? " AND source IS NULL" : " AND s.name='" + source + "'"));
    }

    private void flush() {
        run(net.coreprotect.neoforge.track.Automation::flushAll);
        ticks(1);
    }

    private void fill(BlockPos p, String item, int n) {
        run(() -> net.neoforged.neoforge.items.ItemHandlerHelper.insertItem(Items.of(level, p), stack(item, n), false));
    }

    private void lootChest() {
        BlockPos at = area();
        run(() -> {
            level.setBlockAndUpdate(at, Blocks.CHEST.defaultBlockState());
            ((ChestBlockEntity) level.getBlockEntity(at)).setLootTable(net.minecraft.world.level.storage.loot.BuiltInLootTables.SIMPLE_DUNGEON, 42);
        });
        packet(thief, new net.minecraft.network.protocol.game.ServerboundPlayerActionPacket(net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, at, Direction.UP, 0));
        check("hitting it does not roll the loot", main(() -> ((ChestBlockEntity) level.getBlockEntity(at)).getLootTable() != null));
        clear(thief);
        use(thief, at, Direction.UP);
        close(thief);
        check("opening it does, and nobody is blamed", (mod("lootr") || main(() -> ((ChestBlockEntity) level.getBlockEntity(at)).getLootTable() == null)) // Lootr swaps in its own chest
                && db("SELECT COUNT(*) FROM {container} WHERE x=" + at.getX() + " AND z=" + at.getZ()) == 0);
    }

    private void hopperTheft() {
        BlockPos top = area().above(2);
        run(() -> level.setBlockAndUpdate(top, Blocks.CHEST.defaultBlockState()));
        fill(top, "minecraft:diamond", 40);
        place(thief, "minecraft:barrel", top.below(2));
        place(thief, "minecraft:hopper", top.below());
        for (int i = 0; i < 40 && count(top.below(2), "minecraft:diamond") < 40; i++) {
            ticks(20);
        }
        flush();
        long out = moved(top, "Thief", "minecraft:hopper", "minecraft:diamond", 2);
        long in = moved(top.below(2), "Thief", "minecraft:hopper", "minecraft:diamond", 3);
        check("every item logged to whoever placed the hopper (" + out + " out, " + in + " in)", out == 40 && in == 40);
        check("in a few rows, not one per item", db("SELECT COUNT(*) FROM {container} WHERE x=" + top.getX() + " AND action IN (2,3)") <= 4);
        command(owner, "co rb u:Thief t:1h r:10 a:container");
        check("not rolled back unless asked", count(top, "minecraft:diamond") == 0);
        run(() -> level.setBlockAndUpdate(top.below(), Blocks.AIR.defaultBlockState()));
        command(owner, "co rb u:Thief t:1h r:10 a:automation");
        check("a:automation puts everything back", count(top, "minecraft:diamond") == 40 && count(top.below(2), "minecraft:diamond") == 0);
        flush();
        check("the rollback itself is not logged as automation", moved(top, "Thief", "minecraft:hopper", "minecraft:diamond", 3) == 0);
    }

    private void mixed() {
        BlockPos at = area().above(2);
        run(() -> {
            level.setBlockAndUpdate(at, Blocks.CHEST.defaultBlockState().setValue(BlockStateProperties.CHEST_TYPE, net.minecraft.world.level.block.state.properties.ChestType.LEFT));
            level.setBlockAndUpdate(at.offset(1, 0, 0), Blocks.CHEST.defaultBlockState().setValue(BlockStateProperties.CHEST_TYPE, net.minecraft.world.level.block.state.properties.ChestType.RIGHT));
            // The chest pair faces north, so LEFT connects clockwise, to the east.
        });
        run(() -> {
            level.setBlockAndUpdate(at.below(2), Blocks.BARREL.defaultBlockState());
            level.setBlockAndUpdate(at.offset(1, -2, 0), Blocks.BARREL.defaultBlockState());
        });
        fill(at, "minecraft:emerald", 64);
        fill(at, "minecraft:gold_ingot", 32);
        place(owner, "minecraft:hopper", at.below());
        place(owner, "minecraft:hopper", at.offset(1, -1, 0));
        ticks(40);
        clear(thief);
        use(thief, at, Direction.UP);
        shiftClick(thief, main(() -> {
            for (int i = 0; i < 54; i++) {
                if (thief.containerMenu.getSlot(i).getItem().is(net.minecraft.world.item.Items.GOLD_INGOT)) {
                    return i;
                }
            }
            return 0;
        }));
        ticks(40);
        close(thief);
        int left = count(at, "minecraft:emerald");
        int gold = count(at, "minecraft:gold_ingot");
        flush();
        long emeralds = db("SELECT COALESCE(SUM(amount),0) FROM {container} t JOIN {material} m ON m.id=t.type WHERE m.name='minecraft:emerald' AND action=2 AND z=" + at.getZ() + " AND x BETWEEN " + at.getX() + " AND " + (at.getX() + 1) + " AND y=" + at.getY());
        check("two hoppers on a double chest, counted once (" + emeralds + " of " + (64 - left) + ")", emeralds == 64 - left && left < 60);
        long byThief = db("SELECT COALESCE(SUM(amount),0) FROM {container} t JOIN {user} u ON u.id=t.user_id JOIN {material} m ON m.id=t.type WHERE u.name='Thief' AND m.name='minecraft:gold_ingot' AND action=0 AND t.x BETWEEN " + at.getX() + " AND " + (at.getX() + 1));
        long byHopper = db("SELECT COALESCE(SUM(amount),0) FROM {container} t JOIN {material} m ON m.id=t.type WHERE m.name='minecraft:gold_ingot' AND action=2 AND y=" + at.getY() + " AND x BETWEEN " + at.getX() + " AND " + (at.getX() + 1));
        check("the thief's share is his alone (" + byThief + " + " + byHopper + " + " + gold + " left)", byThief == carried(thief, "minecraft:gold_ingot") && byThief > 0 && byThief + byHopper + gold == 32);
    }

    private void console(String c) {
        run(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), c));
        ticks(5);
        db("SELECT 1");
        ticks(5);
    }

    private void migrate() {
        String from = net.coreprotect.neoforge.db.Db.INSTANCE.label();
        String to = from.equals("SQLite") ? "duckdb" : "sqlite";
        BlockPos at = area();
        place(thief, "minecraft:barrel", at);
        fill(at, "minecraft:beacon", 3);
        breakBlock(thief, at);
        check("set up", rows("block", "Thief", "minecraft:barrel", 0) > 0 && state(at).isAir());
        long rows = db("SELECT COUNT(*) FROM {block}");
        run(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "co migrate-db " + to));
        place(owner, "minecraft:lodestone", at.offset(2, 0, 0)); // logged while the copy runs
        ticks(5);
        long after = db("SELECT COUNT(*) FROM {block}");
        ticks(5);
        check("switched from " + from + " to " + net.coreprotect.neoforge.db.Db.INSTANCE.label() + " with " + rows + " rows, none lost", net.coreprotect.neoforge.db.Db.INSTANCE.label().equalsIgnoreCase(to) && after == rows + 1);
        command(owner, "co rb u:Thief t:1h r:10 a:block");
        check("old history can be rolled back from the new database (" + state(at) + ", " + count(at, "minecraft:beacon") + ")", state(at).isAir() || count(at, "minecraft:beacon") == 3);
        long marked = db("SELECT COUNT(*) FROM {block} WHERE rolled_back=1 AND x=" + at.getX() + " AND z=" + at.getZ());
        check("and is marked there", marked == 2);
        console("co migrate-db " + from.toLowerCase(java.util.Locale.ROOT));
        check("a database that already has history is refused", net.coreprotect.neoforge.db.Db.INSTANCE.label().equalsIgnoreCase(to));
    }

    private void crash() {
        BlockPos at = area();
        for (int i = 0; i < 20; i++) {
            place(owner, "minecraft:lapis_block", at.offset(i % 5 - 2, 0, i / 5));
        }
        System.out.println("[ITEST] info  before the crash: " + db("SELECT COUNT(*) FROM {block}"));
        System.out.flush();
        sleep(1000);
        Runtime.getRuntime().halt(9);
    }

    private void furnace() {
        BlockPos at = area().above(2);
        run(() -> {
            level.setBlockAndUpdate(at.below(2), Blocks.BARREL.defaultBlockState());
            level.setBlockAndUpdate(at, Blocks.FURNACE.defaultBlockState());
            net.minecraft.world.Container f = (net.minecraft.world.Container) level.getBlockEntity(at);
            f.setItem(0, stack("minecraft:raw_iron", 3));
            f.setItem(1, stack("minecraft:coal", 1));
            level.setBlockAndUpdate(at.below(), Blocks.HOPPER.defaultBlockState());
        });
        ticks(20 * 34);
        flush();
        check("ingots logged where they are stored, smelting not logged", moved(at.below(2), "#hopper", null, "minecraft:iron_ingot", 3) == 3
                && db("SELECT COUNT(*) FROM {container} WHERE x=" + at.getX() + " AND z=" + at.getZ() + " AND y=" + at.getY() + " AND action IN (2,3)") <= 1);
    }

    private void createAutomation() {
        BlockPos at = area().above(2);
        run(() -> {
            level.setBlockAndUpdate(at, Blocks.CHEST.defaultBlockState());
            level.setBlockAndUpdate(at.below(2), Blocks.BARREL.defaultBlockState());
        });
        fill(at, "minecraft:lapis_lazuli", 64);
        place(thief, "create:chute", at.below());
        ticks(200);
        flush();
        int arrived = count(at.below(2), "minecraft:lapis_lazuli");
        check("chute theft logged (" + arrived + " moved)", arrived > 0 && moved(at, "Thief", "create:chute", "minecraft:lapis_lazuli", 2) == 64 - count(at, "minecraft:lapis_lazuli")
                && moved(at.below(2), "Thief", "create:chute", "minecraft:lapis_lazuli", 3) == arrived);

        BlockPos chest = at.offset(4, 0, 0);
        run(() -> level.setBlockAndUpdate(chest, Blocks.CHEST.defaultBlockState()));
        fill(chest, "minecraft:quartz", 20);
        run(() -> level.setBlockAndUpdate(chest.below(), block("create:andesite_funnel").defaultBlockState().setValue(BlockStateProperties.FACING, Direction.DOWN).setValue((net.minecraft.world.level.block.state.properties.BooleanProperty) block("create:andesite_funnel").getStateDefinition().getProperty("extracting"), true)));
        ticks(200);
        flush();
        int gone = 20 - count(chest, "minecraft:quartz");
        check("funnel logged (" + gone + " moved)", gone > 0 && moved(chest, "#create:andesite_funnel", null, "minecraft:quartz", 2) == gone);

        BlockPos vault = at.offset(8, 0, 0);
        run(() -> {
            for (BlockPos p : BlockPos.betweenClosed(vault, vault.offset(2, 2, 4))) {
                level.setBlockAndUpdate(p, block("create:item_vault").defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_AXIS, Direction.Axis.Z));
            }
        });
        ticks(20);
        fill(vault, "minecraft:redstone", 64);
        fill(vault, "minecraft:redstone", 64);
        run(() -> level.setBlockAndUpdate(vault.below(2), Blocks.BARREL.defaultBlockState()));
        stand(thief, vault.offset(-2, -2, -2));
        place(thief, "create:chute", vault.below());
        ticks(340);
        int taken = 128 - count(vault, "minecraft:redstone");
        flush();
        long logged = db("SELECT COALESCE(SUM(amount),0) FROM {container} t JOIN {material} m ON m.id=t.type JOIN {user} u ON u.id=t.user_id WHERE u.name='Thief' AND m.name='minecraft:redstone' AND action=2 AND x BETWEEN " + vault.getX() + " AND " + (vault.getX() + 2));
        check("chute under a vault of " + main(() -> Items.of(level, vault).getSlots()) + " slots logged (" + logged + " of " + taken + ")", taken > 0 && logged == taken);
        long before = db("SELECT COUNT(*) FROM {container}");
        breakBlock(thief, vault.offset(2, 2, 4));
        ticks(10);
        flush();
        check("breaking part of the vault is not taken for automation", db("SELECT COUNT(*) FROM {container}") - before <= 2);
    }

    /** Average milliseconds per tick over the last 100, leaving out the four worst: a garbage collection or a save should not decide the result. */
    private double mspt() {
        long[] t = server.getTickTimesNanos().clone();
        java.util.Arrays.sort(t);
        long sum = 0;
        for (int i = 0; i < t.length - 4; i++) {
            sum += t[i];
        }
        return sum / 1e6 / (t.length - 4);
    }

    private void compareModes(String what) {
        double[] total = new double[3];
        int[] watching = { 0 };
        int rounds = 8;
        for (int r = 0; r < rounds; r++) {
            for (int m = 0; m < 3; m++) {
                int mode = (m + r) % 3;
                run(() -> {
                    net.coreprotect.neoforge.Settings.AUTOMATION.set(mode == 2);
                    if (mode == 0) {
                        net.coreprotect.neoforge.track.Tracker.stop();
                    }
                    else {
                        net.coreprotect.neoforge.track.Tracker.start(server);
                    }
                });
                ticks(120); // 20 to settle, 100 to measure
                total[mode] += mspt();
                watching[0] = Math.max(watching[0], main(net.coreprotect.neoforge.track.Automation::size));
            }
        }
        System.out.printf("[ITEST] info  %s: %.3f ms per tick without logging, %.3f with, %.3f with automation too (watching %d)%n", what, total[0] / rounds, total[1] / rounds, total[2] / rounds, watching[0]);
        run(() -> {
            net.coreprotect.neoforge.track.Tracker.start(server);
            net.coreprotect.neoforge.Settings.AUTOMATION.set(true);
        });
    }

    private void benchmark() {
        plot = 200;
        BlockPos at = area().above(2);
        run(() -> {
            for (int x = 0; x < 10; x++) {
                for (int z = 0; z < 10; z++) {
                    level.setChunkForced((at.getX() >> 4) + x, z, true);
                }
            }
        });
        ticks(100);
        compareModes("nothing going on");
        run(() -> {
            for (int i = 0; i < 1500; i++) {
                BlockPos p = at.offset(i % 50 * 2, 0, i / 50 * 2);
                level.setBlock(p, Blocks.BARREL.defaultBlockState(), 2);
                level.setBlock(p.below(2), Blocks.BARREL.defaultBlockState(), 2);
                net.minecraft.world.Container c = (net.minecraft.world.Container) level.getBlockEntity(p);
                for (int k = 0; k < 27; k++) {
                    c.setItem(k, stack(k % 2 == 0 ? "minecraft:iron_ingot" : "minecraft:cobblestone", 64));
                }
                level.setBlock(p.below(), Blocks.HOPPER.defaultBlockState(), 2);
            }
        });
        ticks(100);
        compareModes("1500 busy hoppers");
        if (mod("create")) {
            run(() -> {
                for (int i = 0; i < 1500; i++) {
                    level.setBlock(at.offset(i % 50 * 2, -1, i / 50 * 2), Blocks.AIR.defaultBlockState(), 2);
                }
                for (int i = 0; i < 500; i++) {
                    level.setBlock(at.offset(i % 50 * 2, -1, i / 50 * 2), block("create:chute").defaultBlockState(), 2);
                }
            });
            ticks(100);
            compareModes("500 busy Create chutes");
            run(() -> {
                for (int i = 0; i < 500; i++) {
                    level.setBlock(at.offset(i % 50 * 2, -1, i / 50 * 2), Blocks.AIR.defaultBlockState(), 2);
                }
            });
        }
        run(() -> {
            for (int i = 0; i < 400; i++) {
                Cow c = EntityType.COW.create(level);
                c.setPos(at.getX() + i % 40 * 2, at.getY() + 2, at.getZ() + 70 + i / 40 * 2);
                level.addFreshEntity(c);
            }
        });
        ticks(100);
        compareModes("400 cows");
        run(() -> level.getEntitiesOfClass(Cow.class, new AABB(at).inflate(200)).forEach(e -> e.discard()));
        // Explosions: the burstiest thing players do.
        BlockPos hill = at.offset(20, 0, 110);
        double[] worst = new double[2];
        for (int round = 0; round < 9; round++) {
            int m = round % 2;
            run(() -> {
                net.coreprotect.neoforge.track.Tracker.stop();
                for (BlockPos p : BlockPos.betweenClosed(hill, hill.offset(24, 12, 24))) {
                    level.setBlock(p, Blocks.DIRT.defaultBlockState(), 2 | 16);
                }
                level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(hill).inflate(60)).forEach(e -> e.discard());
                if (m == 1) {
                    net.coreprotect.neoforge.track.Tracker.start(server);
                }
            });
            ticks(20);
            run(() -> {
                for (int i = 0; i < 100; i++) {
                    net.minecraft.world.entity.item.PrimedTnt t = new net.minecraft.world.entity.item.PrimedTnt(level, hill.getX() + 2 + i % 10 * 2.2, hill.getY() + 13, hill.getZ() + 2 + i / 10 * 2.2, thief);
                    t.setFuse(20);
                    level.addFreshEntity(t);
                }
            });
            ticks(40);
            double max = 0;
            for (long l : server.getTickTimesNanos()) {
                max = Math.max(max, l / 1e6);
            }
            if (round > 0) { // the first one warms up
                worst[m] += max / 4;
            }
            ticks(110);
        }
        run(() -> net.coreprotect.neoforge.track.Tracker.start(server));
        System.out.printf("[ITEST] info  100 TNT at once: worst tick %.0f ms without logging, %.0f with%n", worst[0], worst[1]);
        check("benchmark finished", true);
    }

    private void storage() throws Exception {
        java.util.Random r = new java.util.Random(1);
        net.coreprotect.neoforge.db.Db db = net.coreprotect.neoforge.db.Db.INSTANCE;
        int n = Integer.getInteger("itest.rows", 3_000_000);
        int now = (int) (System.currentTimeMillis() / 1000) - 90 * 86400;
        int world = db.worlds.id("minecraft:overworld");
        int[] users = new int[60];
        for (int i = 0; i < users.length; i++) {
            users[i] = db.user("Player" + i, UUID.nameUUIDFromBytes(new byte[] { (byte) i }).toString());
        }
        net.minecraft.nbt.CompoundTag plain = new net.minecraft.nbt.CompoundTag();
        plain.putString("id", "minecraft:iron_ingot");
        plain.putInt("count", 1);
        long start = System.currentTimeMillis();
        int x = 0, y = 0, z = 0, user = 0;
        for (int i = 0; i < n; i++) {
            if (i % 40 == 0) { // a player works somewhere for a while
                user = users[(int) Math.min(59, Math.abs(r.nextGaussian() * 15))];
                x = (int) (r.nextGaussian() * 1500);
                z = (int) (r.nextGaussian() * 1500);
                y = 40 + r.nextInt(80);
                while (db.queued() > 100_000) {
                    sleep(5);
                }
            }
            int t = now + (int) (i * 90L * 86400 / n);
            if (i % 3 == 0) {
                db.queue(new net.coreprotect.neoforge.db.Row(net.coreprotect.neoforge.db.Table.CONTAINER, db.nextRowId(), t, user, world, x, y, z, 1 + r.nextInt(300), r.nextInt(27), 1 + r.nextInt(64), plain, r.nextInt(4), 0, r.nextBoolean() ? null : 5, null));
            }
            else {
                db.queue(new net.coreprotect.neoforge.db.Row(net.coreprotect.neoforge.db.Table.BLOCK, db.nextRowId(), t, user, world, x + r.nextInt(12), y + r.nextInt(6), z + r.nextInt(12), 1 + r.nextInt(500), 1 + r.nextInt(2000), null, r.nextInt(2), 0, null));
            }
        }
        db("SELECT 1");
        long wrote = System.currentTimeMillis() - start;
        db.submit(c -> {
            db.optimize(false);
            return null;
        }).get();
        long size = 0;
        try (var files = java.nio.file.Files.list(server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("coreprotect"))) {
            for (var f : files.toList()) {
                if (f.getFileName().toString().startsWith("database.")) {
                    size += java.nio.file.Files.size(f);
                }
            }
        }
        System.out.printf("[ITEST] info  %s: %,d rows, %.0f MB, %.0f bytes per row, %,d rows/s written%n", db.label(), n, size / 1048576.0, size / (double) n, n * 1000L / wrote);
        String[][] queries = { { "inspect one block", "SELECT COUNT(*) FROM {block} WHERE wid=" + world + " AND x=%d AND z=%d AND y=60" }, { "radius 10, one day", "SELECT COUNT(*) FROM {block} WHERE wid=" + world + " AND x BETWEEN %d-10 AND %d+10 AND z BETWEEN -10 AND 10 AND time>" + (now + 89 * 86400) },
                { "one player, a week", "SELECT COUNT(*) FROM {block} WHERE user_id=" + users[3] + " AND time>" + (now + 83 * 86400) + " AND x<>%d AND z<>%d" } };
        for (String[] q : queries) {
            long[] ms = new long[15];
            for (int i = 0; i < ms.length; i++) {
                int a = (int) (r.nextGaussian() * 1500), b = (int) (r.nextGaussian() * 1500);
                long t0 = System.nanoTime();
                db(String.format(q[1], a, b));
                ms[i] = System.nanoTime() - t0;
            }
            java.util.Arrays.sort(ms);
            System.out.printf("[ITEST] info    %s: %.1f ms typical, %.1f ms worst%n", q[0], ms[7] / 1e6, ms[14] / 1e6);
        }
        check("all rows there", db("SELECT (SELECT COUNT(*) FROM {block}) + (SELECT COUNT(*) FROM {container})") >= n);
    }

    private void create() {
        BlockPos at = area();
        // A creative motor driving a drill into a wall. The motor faces north in the drill's axis.
        run(() -> {
            level.setBlockAndUpdate(at.offset(0, 0, 4), Blocks.BRICKS.defaultBlockState());
        });
        place(thief, "create:mechanical_drill", at.offset(0, 0, 3));
        run(() -> {
            BlockEntity be = level.getBlockEntity(at.offset(0, 0, 3));
            BlockState s = block("create:mechanical_drill").defaultBlockState().setValue(BlockStateProperties.FACING, Direction.SOUTH);
            level.setBlockAndUpdate(at.offset(0, 0, 3), s);
            level.setBlockAndUpdate(at.offset(0, 0, 2), block("create:creative_motor").defaultBlockState().setValue(BlockStateProperties.FACING, Direction.SOUTH));
        });
        for (int i = 0; i < 30 && !state(at.offset(0, 0, 4)).isAir(); i++) {
            ticks(20);
        }
        long direct = rows("block", "Thief", "minecraft:bricks", 0);
        long source = db("SELECT COUNT(*) FROM {block} t JOIN {material} m ON m.id=t.source WHERE m.name='create:mechanical_drill'");
        check("drill's damage logged to the player who placed it (" + direct + ", via drill " + source + ")", direct == 1 && source == 1);
        run(() -> level.setBlockAndUpdate(at.offset(0, 0, 2), Blocks.AIR.defaultBlockState()));
        command(owner, "co rb u:#create:mechanical_drill t:1h r:20");
        check("rollback by machine name", state(at.offset(0, 0, 4)).is(Blocks.BRICKS));

        BlockPos depot = at.offset(2, 0, 0);
        place(owner, "create:depot", depot);
        hold(owner, stack("minecraft:netherite_ingot", 5));
        use(owner, depot, Direction.UP);
        check("item put on a depot logged", rows("container", "Owner", "minecraft:netherite_ingot", 1) == 1);
        clear(thief);
        use(thief, depot, Direction.UP);
        check("item taken from a depot logged", rows("container", "Thief", "minecraft:netherite_ingot", 0) == 1);
        command(owner, "co rb u:Thief t:1h r:20 a:container");
        check("depot item back", count(depot, "minecraft:netherite_ingot") == 5);

        BlockPos copycat = at.offset(-2, 0, 0);
        place(owner, "create:copycat_panel", copycat);
        hold(thief, stack("minecraft:diamond_block", 1));
        use(thief, copycat, Direction.UP);
        check("copycat material logged", rows("block", "Thief", "create:copycat_panel", 6) == 1);
        command(owner, "co rb u:Thief t:1h r:20 a:modify");
        check("copycat material undone", !main(() -> level.getBlockEntity(copycat).saveWithoutMetadata(level.registryAccess()).toString()).contains("diamond_block"));

        BlockPos vault = at.offset(4, 0, 0);
        run(() -> {
            for (BlockPos p : BlockPos.betweenClosed(vault, vault.offset(1, 1, 2))) {
                level.setBlockAndUpdate(p, block("create:item_vault").defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_AXIS, Direction.Axis.Z));
            }
        });
        ticks(20);
        run(() -> {
            IItemHandler h = Items.of(level, vault);
            for (int i = 0; i < h.getSlots(); i++) {
                h.insertItem(i, stack("minecraft:gold_ingot", 64), false);
            }
        });
        int full = count(vault, "minecraft:gold_ingot");
        run(() -> level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(vault).inflate(20)).forEach(e -> e.discard()));
        for (BlockPos p : BlockPos.betweenClosed(vault, vault.offset(1, 1, 2))) {
            breakBlock(thief, p.immutable());
        }
        check("vault gone", state(vault).isAir());
        command(owner, "co rb u:Thief t:1h r:20");
        ticks(20);
        int back = count(vault, "minecraft:gold_ingot");
        check("vault is one structure with all its contents (" + back + "/" + full + ")", full > 64 * 100 && back == full);
    }

    private void contraption() {
        BlockPos at = area();
        BlockPos bearing = at.offset(0, 1, 0);
        run(() -> level.setBlockAndUpdate(at.below(1), Blocks.STONE.defaultBlockState()));
        run(() -> level.setBlockAndUpdate(at, Blocks.STONE.defaultBlockState()));
        place(owner, "create:mechanical_bearing", bearing);
        run(() -> level.setBlockAndUpdate(bearing, block("create:mechanical_bearing").defaultBlockState().setValue(BlockStateProperties.FACING, Direction.UP)));
        place(owner, "minecraft:oak_planks", bearing.above());
        run(() -> level.setBlockAndUpdate(at, block("create:creative_motor").defaultBlockState().setValue(BlockStateProperties.FACING, Direction.UP)));
        ticks(20);
        check("contraption assembled", state(bearing.above()).isAir());
        check("its blocks are not logged as broken", rows("block", "Owner", "minecraft:oak_planks", 0) == 0);
        check("but the assembly is noted", rows("block", "Owner", "minecraft:oak_planks", 7) == 1);
        run(() -> level.setBlockAndUpdate(at, Blocks.STONE.defaultBlockState()));
        ticks(40);
        check("settled without being logged as placed twice", state(bearing.above()).is(Blocks.OAK_PLANKS) && rows("block", "Owner", "minecraft:oak_planks", 1) == 1);
    }

    private void backpack() {
        BlockPos at = area();
        run(() -> owner.setShiftKeyDown(true));
        place(owner, "sophisticatedbackpacks:diamond_backpack", at);
        run(() -> owner.setShiftKeyDown(false));
        check("backpack placed", state(at).is(block("sophisticatedbackpacks:diamond_backpack")));
        run(() -> {
            IItemHandler h = Items.of(level, at);
            h.insertItem(0, stack("minecraft:diamond", 64), false);
            h.insertItem(5, stack("minecraft:elytra", 1), false);
        });
        clear(thief);
        hold(thief, ItemStack.EMPTY);
        use(thief, at, Direction.UP);
        check("backpack opened", main(() -> thief.containerMenu != thief.inventoryMenu));
        int slot = main(() -> {
            for (int i = 0; i < 40; i++) {
                if (thief.containerMenu.getSlot(i).getItem().is(net.minecraft.world.item.Items.ELYTRA)) {
                    return i;
                }
            }
            return 0;
        });
        shiftClick(thief, slot);
        close(thief);
        check("item taken from the backpack logged", carried(thief, "minecraft:elytra") == 1 && rows("container", "Thief", "minecraft:elytra", 0) == 1);
        run(() -> thief.setShiftKeyDown(true));
        run(() -> {
            for (int i = 0; i < 9; i++) {
                if (thief.getInventory().getItem(i).isEmpty()) {
                    thief.getInventory().selected = i;
                }
            }
        });
        use(thief, at, Direction.UP);
        run(() -> thief.setShiftKeyDown(false));
        check("backpack carried off and logged", state(at).isAir() && carried(thief, "sophisticatedbackpacks:diamond_backpack") == 1 && rows("block", "Thief", "sophisticatedbackpacks:diamond_backpack", 0) == 1);
        command(owner, "co rb u:Thief t:1h r:20");
        ticks(5);
        check("backpack back with everything", count(at, "minecraft:diamond") == 64 && count(at, "minecraft:elytra") == 1);
        int left = main(() -> {
            for (int i = 0; i < 36; i++) {
                ItemStack s = thief.getInventory().getItem(i);
                if (s.is(stack("sophisticatedbackpacks:diamond_backpack", 1).getItem())) {
                    IItemHandler h = s.getCapability(net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.ITEM);
                    int n = 0;
                    for (int k = 0; h != null && k < h.getSlots(); k++) {
                        n += h.getStackInSlot(k).getCount();
                    }
                    return n;
                }
            }
            return -1;
        });
        check("the stolen backpack is empty now (" + left + ")", left == 0);
    }

    private void curios() {
        BlockPos at = area();
        clear(thief);
        place(owner, "minecraft:chest", at);
        run(() -> ((ChestBlockEntity) level.getBlockEntity(at)).setItem(0, stack("sophisticatedbackpacks:gold_backpack", 1)));
        use(thief, at, Direction.UP);
        shiftClick(thief, 0);
        close(thief);
        boolean worn = main(() -> {
            var inv = top.theillusivec4.curios.api.CuriosApi.getCuriosInventory(thief).orElseThrow();
            for (int i = 0; i < 36; i++) {
                ItemStack s = thief.getInventory().getItem(i);
                if (!s.isEmpty() && inv.getStacksHandler("back").isPresent()) {
                    inv.setEquippedCurio("back", 0, s.copy());
                    thief.getInventory().setItem(i, ItemStack.EMPTY);
                    return true;
                }
            }
            return false;
        });
        check("stolen backpack put on", worn);
        ticks(5);
        check("logged as put on", rows("item", "Thief", "sophisticatedbackpacks:gold_backpack", 4) == 1);
        command(owner, "co rb u:Thief t:1h a:inventory i:gold_backpack");
        check("inventory rollback finds it in the Curios slot", main(() -> top.theillusivec4.curios.api.CuriosApi.getCuriosInventory(thief).orElseThrow().getEquippedCurios().getStackInSlot(0).isEmpty()
                && top.theillusivec4.curios.api.CuriosApi.getCuriosInventory(thief).orElseThrow().findFirstCurio(stack("sophisticatedbackpacks:gold_backpack", 1).getItem()).isEmpty()));
    }

    private void speed() {
        BlockPos at = area();
        int n = 200_000;
        long[] ms = main(() -> {
            BlockState a = Blocks.STONE.defaultBlockState();
            BlockState b = Blocks.DIRT.defaultBlockState();
            long[] out = new long[2];
            for (int round = 0; round < 3; round++) {
                for (int mode = 0; mode < 2; mode++) {
                    Object frame = mode == 0 ? net.coreprotect.neoforge.track.Tracker.SUPPRESS : null;
                    if (frame != null) {
                        net.coreprotect.neoforge.track.Tracker.push(frame);
                    }
                    long t = System.nanoTime();
                    for (int i = 0; i < n / 4; i++) {
                        level.setBlock(at.offset(i & 7, 20, (i >> 3) & 7), ((i >> 6) & 1) == 0 ? a : b, 2 | 16);
                    }
                    out[mode] = System.nanoTime() - t;
                    if (frame != null) {
                        net.coreprotect.neoforge.track.Tracker.pop();
                    }
                }
            }
            return out;
        });
        double each = (ms[1] - ms[0]) / 1000.0 / (n / 4);
        System.out.printf("[ITEST] info  logging adds %.2f microseconds per changed block%n", each);
        long t = System.currentTimeMillis();
        long rows = db("SELECT COUNT(*) FROM {block}");
        System.out.println("[ITEST] info  queue written " + (System.currentTimeMillis() - t) + " ms later, rows=" + rows);
        check("no rows lost", rows > n / 4 * 3 && Db() == 0);
    }

    private static long Db() {
        return net.coreprotect.neoforge.db.Db.INSTANCE.droppedRows();
    }

    private void commands() {
        List<String> all = new ArrayList<>(List.of("co help", "co status", "co near", "co l u:Thief t:1h", "co l 2", "co l u:Thief a:block,container i:create:*", "co l r:20 t:1h e:stone #count", "co l u:#creeper", "co l a:session t:1d", "co l a:sign t:1d",
                "co l a:click t:1d", "co l u:nobody", "co l i:nonsense t:1h", "co l r:9999 u:Thief", "co rb u:Thief t:1h r:20 #preview", "co cancel", "co l r:#world_nether t:1h", "co l r:#ship", "co rb u:Thief", "co purge t:1h", "co reload", "co i", "co i", "co bogus", "co l t:banana"));
        for (String c : all) {
            command(owner, c);
        }
        for (String c : List.of("co status", "co l u:Thief t:1h a:block", "co l 3", "co l u:Thief t:1h a:container,item,entity", "co l i:create:* t:1h", "co l u:Thief t:1h r:#ship")) {
            run(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), c));
            ticks(5);
        }
        check("server still ticking", main(() -> server.isRunning()));
    }

    private static final BlockPos LEFT = new BlockPos(3000, -60, 0);

    /** The script running this stops the database on "outage begins" and starts it again a few seconds later. */
    private void outage() {
        BlockPos at = area();
        System.out.println("[ITEST] outage begins");
        sleep(4000);
        fast = true;
        int t = server.getTickCount();
        long start = System.currentTimeMillis();
        int placed = 0;
        for (int i = 0; i < 50; i++) {
            place(owner, "minecraft:lapis_block", at.offset(i % 5 - 2, 0, i / 5 - 2));
            placed += state(at.offset(i % 5 - 2, 0, i / 5 - 2)).is(Blocks.LAPIS_BLOCK) ? 1 : 0; // some spots are out of reach
            breakBlock(owner, at.offset(i % 5 - 2, 0, i / 5 - 2));
        }
        fast = false;
        ticks(100);
        double tps = (server.getTickCount() - t) * 1000.0 / (System.currentTimeMillis() - start);
        check(String.format("server keeps running without its database (%.1f TPS)", tps), tps > 19);
        for (int i = 0; i < 60 && (net.coreprotect.neoforge.db.Db.INSTANCE.queued() > 0); i++) {
            sleep(1000);
        }
        check("everything from the outage was saved (" + placed + " blocks)", rows("block", "Owner", "minecraft:lapis_block", 1) == placed && placed > 20 && rows("block", "Owner", "minecraft:lapis_block", 0) == placed);
    }

    private void beforeRestart() {
        plot = 3000 / 64;
        run(() -> level.setChunkForced(3000 >> 4, 0, true));
        stand(owner, LEFT.offset(0, 0, -2));
        stand(thief, LEFT.offset(1, 0, -2));
        place(owner, "minecraft:barrel", LEFT);
        run(() -> Items.of(level, LEFT).insertItem(3, stack("minecraft:beacon", 7), false));
        breakBlock(thief, LEFT);
        if (mod("create")) {
            place(thief, "create:mechanical_drill", LEFT.offset(0, 0, 3));
            run(() -> level.setBlockAndUpdate(LEFT.offset(0, 0, 3), block("create:mechanical_drill").defaultBlockState().setValue(BlockStateProperties.FACING, Direction.SOUTH)));
        }
        if (mod("sable")) {
            new Ships(this).leaveGriefed(LEFT.offset(6, 0, 0));
        }
    }

    private void afterRestart() {
        run(() -> level.setChunkForced(3000 >> 4, 0, true));
        stand(owner, LEFT.offset(0, 0, -2));
        ticks(60);
        if (mod("create")) {
            run(() -> {
                level.setBlockAndUpdate(LEFT.offset(0, 0, 4), Blocks.BRICKS.defaultBlockState());
                level.setBlockAndUpdate(LEFT.offset(0, 0, 2), block("create:creative_motor").defaultBlockState().setValue(BlockStateProperties.FACING, Direction.SOUTH));
            });
            long before = rows("block", "Thief", "minecraft:bricks", 0);
            for (int i = 0; i < 30 && !state(LEFT.offset(0, 0, 4)).isAir(); i++) {
                ticks(20);
            }
            check("machine still knows who placed it", rows("block", "Thief", "minecraft:bricks", 0) == before + 1);
            run(() -> level.setBlockAndUpdate(LEFT.offset(0, 0, 2), Blocks.AIR.defaultBlockState()));
        }
        command(owner, "co rb u:Thief t:1h r:20");
        ticks(5);
        check("barrel back with its contents", state(LEFT).is(Blocks.BARREL) && count(LEFT, "minecraft:beacon") == 7);
        if (mod("sable")) {
            new Ships(this).checkAfterRestart(LEFT.offset(6, 0, 0));
        }
    }

    private record Tested(String id, BlockPos pos, ItemStack item, int stored, net.minecraft.nbt.CompoundTag nbt, BlockState state) {
    }

    private net.minecraft.nbt.CompoundTag nbt(BlockPos p) {
        return main(() -> level.getBlockEntity(p) == null ? null : level.getBlockEntity(p).saveWithoutMetadata(level.registryAccess()).copy());
    }

    /** Fills, robs, breaks and rolls back every block in the game that can hold an item. */
    private void sweep() {
        plot = 100;
        BlockPos at = area();
        int width = 40;
        run(() -> {
            for (int x = -1; x <= width * 4 / 16 + 1; x++) {
                for (int z = -1; z <= width * 9 / 16 + 1; z++) {
                    level.setChunkForced((at.getX() >> 4) + x, z, true);
                }
            }
            thief.setGameMode(GameType.CREATIVE);
        });
        ticks(5);
        String[] samples = { "minecraft:diamond", "minecraft:coal", "minecraft:cobblestone", "minecraft:iron_ingot", "minecraft:book", "minecraft:wheat", "minecraft:glass_bottle", "minecraft:beef" };
        List<Tested> tested = new ArrayList<>();
        int[] jammed = { 0 }; // spots taken by a block that can neither work nor be removed
        java.util.Map<String, Integer> mods = new java.util.TreeMap<>();
        for (var entry : net.minecraft.core.registries.BuiltInRegistries.BLOCK.entrySet()) {
            String id = entry.getKey().location().toString();
            // Lootr keeps separate loot per player outside the block; the controller only exists between two crushing wheels; the last is AE2's debug tool.
            if (!entry.getValue().defaultBlockState().hasBlockEntity() || id.equals("minecraft:moving_piston") || id.startsWith("lootr:") || id.equals("create:crushing_wheel_controller") || id.equals("ae2:debug_item_gen")) {
                continue;
            }
            int n = tested.size() + jammed[0];
            BlockPos p = at.offset(n % width * 4, 0, n / width * 4);
            Tested t = main(() -> {
                try {
                    level.setBlock(p, entry.getValue().defaultBlockState(), 2 | 16);
                    IItemHandler h = Items.of(level, p);
                    if (h != null) {
                        for (String s : samples) {
                            ItemStack item = stack(s, 1);
                            for (int i = 0; i < Math.min(h.getSlots(), 200); i++) {
                                if (h.insertItem(i, item.copy(), false).isEmpty() && count(p, s) > 0) {
                                    return new Tested(id, p, item, count(p, s), null, null);
                                }
                            }
                        }
                    }
                }
                catch (Throwable x) {
                    System.out.println("[ITEST] info  " + id + " cannot be tested: " + x);
                }
                try {
                    level.removeBlockEntity(p);
                    level.setBlock(p, Blocks.AIR.defaultBlockState(), 2 | 16 | 32);
                }
                catch (RuntimeException x) {
                    jammed[0]++;
                }
                return null;
            });
            if (t != null) {
                tested.add(t);
            }
        }
        ticks(5);
        fast = true;
        int opened = 0;
        List<String> unlogged = new ArrayList<>();
        java.util.Map<BlockPos, Integer> expected = new java.util.HashMap<>();
        java.util.Map<BlockPos, net.minecraft.nbt.CompoundTag> data = new java.util.HashMap<>();
        java.util.Map<String, Integer> untouched = new java.util.TreeMap<>();
        for (Tested t : tested) {
            String name = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(t.item.getItem()).toString();
            clear(thief);
            run(() -> thief.teleportTo(level, t.pos.getX() + 0.5, t.pos.getY() + 1, t.pos.getZ() - 1.5, 0, 0));
            int before = count(t.pos, name); // fuel may have burned by now
            expected.put(t.pos, before);
            data.put(t.pos, nbt(t.pos));
            try {
                use(thief, t.pos, Direction.UP);
                int slot = main(() -> {
                    if (thief.containerMenu == thief.inventoryMenu) {
                        return -1;
                    }
                    for (int i = 0; i < Math.min(300, thief.containerMenu.slots.size() + 200); i++) {
                        try {
                            if (thief.containerMenu.getSlot(i).getItem().is(t.item.getItem())) {
                                return i;
                            }
                        }
                        catch (IndexOutOfBoundsException e) {
                            break;
                        }
                    }
                    return -1;
                });
                if (slot >= 0) {
                    shiftClick(thief, slot);
                }
                close(thief);
            }
            catch (RuntimeException e) {
                System.out.println("[ITEST] info  " + t.id + " menu threw " + e);
            }
            int got = carried(thief, name);
            if (got > 0) {
                opened++;
                net.coreprotect.neoforge.track.Loc l = new net.coreprotect.neoforge.track.Loc("", t.pos.getX(), t.pos.getY(), t.pos.getZ());
                if (count(t.pos, name) < before && db("SELECT COALESCE(SUM(amount),0) FROM {container} WHERE action=0 AND x=" + l.x() + " AND y=" + l.y() + " AND z=" + l.z()) != got) {
                    unlogged.add(t.id);
                }
            }
            else {
                untouched.merge(t.id.substring(0, t.id.indexOf(':')), 1, Integer::sum);
            }
            mods.merge(t.id.substring(0, t.id.indexOf(':')), 1, Integer::sum);
        }
        ticks(5);
        // Break them all, then one rollback for everything: thefts and breakage.
        List<String> unbroken = new ArrayList<>();
        for (Tested t : tested) {
            run(() -> thief.teleportTo(level, t.pos.getX() + 0.5, t.pos.getY() + 1, t.pos.getZ() - 1.5, 0, 0));
            breakBlock(thief, t.pos);
            if (!state(t.pos).isAir()) {
                unbroken.add(t.id);
                run(() -> {
                    net.coreprotect.neoforge.track.Tracker.push(thief);
                    level.destroyBlock(t.pos, false, thief);
                    net.coreprotect.neoforge.track.Tracker.pop();
                });
            }
        }
        fast = false;
        plot = 150; // past the grid
        stand(owner, at.offset(width * 2, 0, tested.size() / width * 2));
        run(() -> net.coreprotect.neoforge.Settings.MAX_RADIUS.set(0));
        command(owner, "co rb u:Thief t:1h r:400");
        ticks(10);
        List<String> lost = new ArrayList<>();
        for (Tested t : tested) {
            String name = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(t.item.getItem()).toString();
            int now = count(t.pos, name);
            if (now != expected.get(t.pos) || !net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state(t.pos).getBlock()).toString().equals(t.id)) {
                lost.add(t.id + " (" + now + "/" + expected.get(t.pos) + " " + name + ", block now " + state(t.pos) + ")");
            }
        }
        List<String> different = new ArrayList<>();
        for (Tested t : tested) {
            net.minecraft.nbt.CompoundTag a = data.get(t.pos);
            net.minecraft.nbt.CompoundTag b = nbt(t.pos);
            if (a != null && b != null && !a.equals(b)) {
                different.add(t.id + " " + a.getAllKeys().stream().filter(k -> !a.get(k).equals(b.get(k))).toList());
            }
        }
        System.out.println("[ITEST] info  other data that differs after the rollback: " + different);
        System.out.println("[ITEST] info  the click took nothing from: " + untouched);
        System.out.println("[ITEST] info  " + tested.size() + " storage blocks: " + mods);
        System.out.println("[ITEST] info  items taken through a menu or by hand from " + opened + ", needed another way to break: " + unbroken);
        check("every theft logged with the right amount " + unlogged, unlogged.isEmpty());
        lost.forEach(x -> System.out.println("[ITEST] info  not restored: " + x));
        check("every block back with its item (" + (tested.size() - lost.size()) + "/" + tested.size() + ")", lost.isEmpty());
    }
}
