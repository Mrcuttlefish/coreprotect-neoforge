package net.coreprotect.itest;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

import com.mojang.authlib.GameProfile;

import io.netty.channel.embedded.EmbeddedChannel;
import net.coreprotect.neoforge.command.Rollback;
import net.coreprotect.neoforge.db.Db;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.RunningOnDifferentThreadException;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Runs on its own thread and talks to the server the way the network thread does, so the whole path from packet to log row is exercised. */
abstract class Harness extends Thread {

    final MinecraftServer server;
    ServerLevel level;
    int passed;
    int failed;

    Harness(MinecraftServer server) {
        super("itest");
        this.server = server;
    }

    <T> T main(Callable<T> c) {
        if (server.isSameThread()) {
            try {
                return c.call();
            }
            catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
        return server.submit(() -> {
            try {
                return c.call();
            }
            catch (Exception e) {
                throw new RuntimeException(e);
            }
        }).join();
    }

    void run(Runnable r) {
        main(() -> {
            r.run();
            return null;
        });
    }

    void ticks(int n) {
        int until = server.getTickCount() + n;
        while (server.getTickCount() < until) {
            sleep(20);
        }
    }

    static void sleep(int ms) {
        try {
            Thread.sleep(ms);
        }
        catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    ServerPlayer join(String name) {
        ServerPlayer p = main(() -> {
            CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.nameUUIDFromBytes(name.getBytes()), name), false);
            ServerPlayer player = new ServerPlayer(server, level, cookie.gameProfile(), cookie.clientInformation());
            Connection c = new Connection(PacketFlow.SERVERBOUND);
            new EmbeddedChannel(c);
            NetworkRegistry.configureMockConnection(c);
            server.getPlayerList().placeNewPlayer(c, player, cookie);
            player.setGameMode(GameType.CREATIVE);
            server.getPlayerList().op(player.getGameProfile());
            return player;
        });
        return p;
    }

    void packet(ServerPlayer p, Packet<?> packet) {
        try {
            Field f = ServerGamePacketListenerImpl.class.getDeclaredField("awaitingPositionFromClient");
            f.setAccessible(true);
            f.set(p.connection, null);
            Method m = Connection.class.getDeclaredMethod("genericsFtw", Packet.class, PacketListener.class);
            m.setAccessible(true);
            m.invoke(null, packet, p.connection);
        }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (!(e.getCause() instanceof RunningOnDifferentThreadException)) {
                throw new RuntimeException(e.getCause());
            }
        }
        catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
        if (fast) {
            run(() -> {
            });
        }
        else {
            ticks(1);
        }
    }

    boolean fast;

    void stand(ServerPlayer p, BlockPos pos) {
        run(() -> p.teleportTo(level, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0, 0));
        ticks(1);
    }

    static ItemStack stack(String id, int n) {
        return new ItemStack(BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(id)).orElseThrow(() -> new IllegalArgumentException(id)), n);
    }

    static Block block(String id) {
        return BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse(id)).orElseThrow(() -> new IllegalArgumentException(id));
    }

    void hold(ServerPlayer p, ItemStack s) {
        run(() -> p.setItemInHand(InteractionHand.MAIN_HAND, s));
    }

    /** Right-clicks a face of a block. */
    void use(ServerPlayer p, BlockPos pos, Direction face) {
        packet(p, new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(pos).relative(face, 0.5), face, pos, false), 0));
    }

    void place(ServerPlayer p, String item, BlockPos at) {
        hold(p, stack(item, 1));
        run(() -> p.setShiftKeyDown(true)); // so that a chest below is not opened instead
        use(p, at.below(), Direction.UP);
        run(() -> p.setShiftKeyDown(false));
    }

    void breakBlock(ServerPlayer p, BlockPos pos) {
        packet(p, new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, Direction.UP, 0));
    }

    void shiftClick(ServerPlayer p, int slot) {
        packet(p, new ServerboundContainerClickPacket(p.containerMenu.containerId, p.containerMenu.getStateId(), slot, 0, ClickType.QUICK_MOVE, ItemStack.EMPTY, new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>()));
    }

    void command(ServerPlayer p, String c) {
        run(() -> server.getCommands().performPrefixedCommand(p.createCommandSourceStack(), c));
        for (int i = 0; i < 400 && (i < 3 || main(Rollback::running)); i++) {
            ticks(1);
        }
        db("SELECT 1");
    }

    /** One number from the log. "{block}" stands for the real table name. */
    long db(String sql) {
        String q = sql.replaceAll("\\{(\\w+)}", "cpneo_$1");
        try {
            return Db.INSTANCE.submit(c -> {
                try (Statement s = c.createStatement(); ResultSet r = s.executeQuery(q)) {
                    return r.next() ? r.getLong(1) : -1;
                }
            }).get(30, TimeUnit.SECONDS);
        }
        catch (Exception e) {
            throw new RuntimeException(q, e);
        }
    }

    long rows(String table, String user, String type, int action) {
        ticks(1);
        String names = table.equals("entity") ? "entity_type" : "material";
        return db("SELECT COUNT(*) FROM {" + table + "} t JOIN {user} u ON u.id=t.user_id JOIN {" + names + "} m ON m.id=t.type WHERE u.name='" + user + "' AND m.name='" + type + "' AND action=" + action);
    }

    void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("[ITEST] pass  " + what);
        }
        else {
            failed++;
            System.out.println("[ITEST] FAIL  " + what);
        }
    }

    void scenario(String name, ThrowingRunnable r) {
        String only = System.getenv("ITEST_ONLY");
        if (only != null && !name.contains(only)) {
            return;
        }
        System.out.println("[ITEST] ---- " + name);
        try {
            r.run();
        }
        catch (Throwable t) {
            failed++;
            System.out.println("[ITEST] FAIL  " + name + " threw " + t);
            t.printStackTrace(System.out);
        }
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }

}
