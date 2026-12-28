package net.coreprotect.itest;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import io.netty.channel.embedded.EmbeddedChannel;
import net.coreprotect.neoforge.Perms;
import net.coreprotect.neoforge.db.Db;
import net.coreprotect.protocol.Packets;
import net.coreprotect.protocol.Packets.Entry;
import net.coreprotect.protocol.Packets.Kind;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.handler.IPermissionHandler;
import net.neoforged.neoforge.server.permission.nodes.PermissionDynamicContext;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;

/** Sends the packets of the client GUI by hand, the way a modified client could, and checks that permissions hold. */
final class GuiTests {

    /** Answers like a permissions mod in which exactly these nodes were granted or denied to one player. */
    private static final class Handler implements IPermissionHandler {
        final IPermissionHandler base;
        final UUID player;
        final Set<String> granted = new HashSet<>();
        final Set<String> denied = new HashSet<>();

        Handler(IPermissionHandler base, UUID player) {
            this.base = base;
            this.player = player;
        }

        @SuppressWarnings("unchecked")
        private <T> T of(UUID id, PermissionNode<T> node, java.util.function.Supplier<T> other) {
            if (id.equals(player)) {
                String n = node.getNodeName().replaceFirst("coreprotect\\.", "");
                if (denied.contains(n)) {
                    return (T) Boolean.FALSE;
                }
                if (granted.contains(n)) {
                    return (T) Boolean.TRUE;
                }
            }
            return other.get();
        }

        @Override
        public ResourceLocation getIdentifier() {
            return ResourceLocation.fromNamespaceAndPath("coreprotect_itest", "handler");
        }

        @Override
        public Set<PermissionNode<?>> getRegisteredNodes() {
            return base.getRegisteredNodes();
        }

        @Override
        public <T> T getPermission(ServerPlayer p, PermissionNode<T> node, PermissionDynamicContext<?>... context) {
            return of(p.getUUID(), node, () -> base.getPermission(p, node, context));
        }

        @Override
        public <T> T getOfflinePermission(UUID id, PermissionNode<T> node, PermissionDynamicContext<?>... context) {
            return of(id, node, () -> base.getOfflinePermission(id, node, context));
        }
    }

    private final Harness h;
    private final ServerPlayer griefer;
    private final ServerPlayer staff;
    private final EmbeddedChannel channel;
    private Handler perms;
    private int request;

    GuiTests(Harness h, ServerPlayer griefer, ServerPlayer staff) throws ReflectiveOperationException {
        this.h = h;
        this.griefer = griefer;
        this.staff = staff;
        Field f = Connection.class.getDeclaredField("channel");
        f.setAccessible(true);
        channel = (EmbeddedChannel) f.get(staff.connection.getConnection());
    }

    private void grant(String... nodes) {
        h.run(() -> {
            perms.granted.clear();
            perms.denied.clear();
            perms.granted.addAll(List.of(nodes));
        });
    }

    /** Everything the server sent back since the last call. */
    private List<CustomPacketPayload> received() {
        return h.main(() -> {
            channel.runPendingTasks();
            List<CustomPacketPayload> out = new ArrayList<>();
            for (Object o; (o = channel.readOutbound()) != null;) {
                if (o instanceof ClientboundCustomPayloadPacket p && p.payload().type().id().getNamespace().equals("coreprotect")) {
                    out.add(p.payload());
                }
            }
            return out;
        });
    }

    private List<CustomPacketPayload> send(CustomPacketPayload p) {
        h.ticks(6); // stay within the request limit
        received();
        h.packet(staff, new ServerboundCustomPayloadPacket(p));
        h.ticks(3);
        h.db("SELECT 1");
        h.ticks(3);
        return received();
    }

    private Packets.Results search(String query) {
        int id = ++request;
        return results(send(new Packets.Search(id, query, 1, 100)), id);
    }

    private static Packets.Results results(List<CustomPacketPayload> got, int id) {
        return got.stream().filter(p -> p instanceof Packets.Results r && r.request() == id).map(Packets.Results.class::cast).findFirst().orElse(null);
    }

    private static boolean refused(Packets.Results r) {
        return r != null && !r.error().isEmpty() && r.rows().isEmpty() && r.total() == 0;
    }

    private static boolean found(Packets.Results r, Kind kind) {
        return r != null && r.error().isEmpty() && r.rows().stream().anyMatch(e -> e.kind() == kind);
    }

    private Set<String> nodes() {
        return send(new Packets.Hello()).stream().filter(p -> p instanceof Packets.Access).map(p -> ((Packets.Access) p).nodes()).findFirst().orElse(null);
    }

    private boolean broken(BlockPos p) {
        return h.main(() -> h.level.getBlockState(p).isAir());
    }

    private void act(String command) {
        send(new Packets.Act(command));
        for (int i = 0; i < 200 && h.main(net.coreprotect.neoforge.command.Rollback::running); i++) {
            h.ticks(1);
        }
    }

    void run(BlockPos at) throws Exception {
        Field active = PermissionAPI.class.getDeclaredField("activeHandler");
        active.setAccessible(true);
        IPermissionHandler before = (IPermissionHandler) active.get(null);
        perms = new Handler(before, staff.getUUID());
        try {
            h.run(() -> {
                try {
                    active.set(null, perms);
                }
                catch (IllegalAccessException e) {
                    throw new RuntimeException(e);
                }
            });
            checks(at);
        }
        finally {
            h.run(() -> {
                try {
                    active.set(null, before);
                }
                catch (IllegalAccessException e) {
                    throw new RuntimeException(e);
                }
                h.server.getPlayerList().op(staff.getGameProfile());
            });
        }
    }

    private void checks(BlockPos at) {
        h.place(griefer, "minecraft:chest", at);
        h.run(() -> ((net.minecraft.world.Container) h.level.getBlockEntity(at)).setItem(0, h.stack("minecraft:diamond", 5)));
        BlockPos wall = at.offset(2, 0, 0);
        h.run(() -> h.level.setBlockAndUpdate(wall, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState())); // not the griefer's own, or a rollback would remove it again
        h.use(griefer, at, net.minecraft.core.Direction.UP);
        h.shiftClick(griefer, 0);
        h.run(griefer::closeContainer);
        h.breakBlock(griefer, wall);
        h.ticks(5);
        String near = "u:" + griefer.getGameProfile().getName() + " t:1h r:8";
        String all = near + " a:block,container";

        h.check("an operator holds every node", nodes().containsAll(Set.of("inspect", "lookup", "lookup.chat", "rollback", "restore", "teleport")));
        Packets.Results op = search(near);
        h.check("an operator's search finds blocks and items", found(op, Kind.BLOCK) && found(op, Kind.CONTAINER));
        h.check("the place of a search is fixed for a later rollback", op != null && op.pinned().contains(" c:"));

        h.run(() -> h.server.getPlayerList().deop(staff.getGameProfile()));
        grant();
        h.check("a normal player holds nothing", nodes().isEmpty());
        h.check("... and cannot search", refused(search(near)));
        h.check("... or look at one block", refused(results(send(new Packets.Inspect(++request, at, 1, 100)), request)));
        act("rb " + near);
        act("rs " + near);
        act("undo");
        act("apply");
        h.check("... or roll back", broken(wall));
        double x = h.main(staff::getX);
        act("tp " + h.main(() -> Db.INSTANCE.worlds.id("minecraft:overworld")) + " " + (at.getX() + 30) + " 100 0");
        h.check("... or teleport", h.main(staff::getX) == x);

        grant("inspect");
        h.check("inspect alone shows a block", found(results(send(new Packets.Inspect(++request, wall, 1, 100)), request), Kind.BLOCK));
        h.check("... but not one out of reach", refused(results(send(new Packets.Inspect(++request, at.offset(40, 0, 0), 1, 100)), request)));
        h.check("... and does not allow searching", refused(search(near)));

        grant("lookup");
        h.check("lookup alone allows searching", found(search(all), Kind.CONTAINER));
        h.check("... and chat, unless denied", search("t:1h a:chat").error().isEmpty());
        act("rb " + near);
        h.check("... but not rolling back", broken(wall));
        h.run(() -> perms.denied.addAll(Set.of("lookup.chat", "lookup.container", "lookup.command")));
        h.check("denied kinds are missing from the list", !nodes().contains("lookup.chat") && nodes().contains("lookup.block"));
        h.check("denied kinds are refused by name", refused(search("t:1h a:chat")) && refused(search("t:1h a:command")) && refused(search(all)) && refused(search(near + " a:automation")) && refused(search(near + " a:inventory")));
        Packets.Results rest = search(near);
        h.check("... and left out otherwise", found(rest, Kind.BLOCK) && !found(rest, Kind.CONTAINER));

        grant("lookup");
        int id = ++request;
        h.ticks(6);
        received();
        h.run(() -> {
            net.coreprotect.neoforge.gui.Gui.handle(staff, new Packets.Search(id, near, 1, 100));
            perms.granted.clear(); // while the database is still looking
        });
        h.ticks(2);
        h.db("SELECT 1");
        h.ticks(3);
        h.check("results are withheld if the permission goes during the search", refused(results(received(), id)));

        grant("lookup", "rollback");
        act("rb " + near + " #preview");
        h.check("a preview changes nothing", broken(wall));
        grant("lookup");
        act("apply");
        h.check("a preview cannot be applied after losing the permission", broken(wall));
        grant("lookup", "rollback");
        act("apply");
        h.check("... and is gone afterwards", broken(wall));
        act("rs " + near);
        h.check("rollback does not include restore", broken(wall));
        act("rb " + near);
        h.check("rollback works with the permission", !broken(wall));
        h.check("... and is logged as a command", h.db("SELECT COUNT(*) FROM {command} WHERE message LIKE '/co rb %'") > 0);
        grant("lookup");
        act("undo");
        h.check("undo needs the permission too", !broken(wall));

        grant("lookup", "purge", "reload", "status");
        long before = h.db("SELECT COUNT(*) FROM {block}");
        act("purge t:30d");
        act("op " + staff.getGameProfile().getName());
        h.check("the GUI cannot run other commands", send(new Packets.Act("status")).isEmpty() && !h.main(() -> h.server.getPlayerList().isOp(staff.getGameProfile())) && h.db("SELECT COUNT(*) FROM {block}") >= before);
        h.check("nonsense is answered, not crashed on", refused(search("u:nobody_at_all")) && refused(search("r:abc")) && refused(search("r:#ship=ship:x@y")) && refused(search("r:#ship=minecraft:overworld")) && refused(search("' OR 1=1 --")));
        h.check("a page far beyond the end is empty", results(send(new Packets.Search(++request, near, Integer.MAX_VALUE, Integer.MAX_VALUE)), request).rows().isEmpty());

        h.ticks(120);
        received();
        h.run(() -> {
            for (int i = 0; i < 500; i++) {
                net.coreprotect.neoforge.gui.Gui.handle(staff, new Packets.Hello());
            }
        });
        h.check("a flood of requests is cut off", received().size() <= 20);

        h.ticks(120);
        h.run(() -> h.server.getPlayerList().op(staff.getGameProfile()));
        grant();
        h.command(staff, "co i");
        h.run(() -> h.server.getPlayerList().deop(staff.getGameProfile()));
        BlockPos own = at.offset(-2, 0, 0);
        h.place(staff, "minecraft:dirt", own);
        h.breakBlock(staff, own);
        h.check("the inspector stops when the permission is taken away", broken(own));
        h.check("Perms agrees", h.main(() -> Perms.all(staff)).isEmpty());
    }
}
