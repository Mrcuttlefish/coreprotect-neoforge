package net.coreprotect.neoforge.command;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.neoforge.CoreProtectNeo;
import net.coreprotect.neoforge.Perms;
import net.coreprotect.neoforge.Settings;
import net.coreprotect.neoforge.compat.CuriosCompat;
import net.coreprotect.neoforge.compat.Mods;
import net.coreprotect.neoforge.compat.SableCompat;
import net.coreprotect.neoforge.compat.SophisticatedCompat;
import net.coreprotect.neoforge.db.Db;
import net.coreprotect.neoforge.db.Table;
import net.coreprotect.neoforge.track.Automation;
import net.coreprotect.neoforge.track.Items;
import net.coreprotect.neoforge.track.Loc;
import net.coreprotect.neoforge.track.Moves;
import net.coreprotect.neoforge.track.States;
import net.coreprotect.neoforge.track.Tracker;
import net.coreprotect.protocol.Packets.Message;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.wrapper.InvWrapper;

/**
 * A running rollback or restore. Rows are read on the database thread, then applied on the server thread a few milliseconds per
 * tick. Each block's events are replayed in order, so a chest that was robbed, broken and replaced comes back as it was.
 */
public final class Rollback {

    private static Rollback current;
    private static final Map<String, Rollback> LAST = new HashMap<>();
    private static final Map<UUID, Preview> PREVIEWS = new HashMap<>();

    private record Preview(Query query, boolean restore, List<Site> sites) {
    }

    private record Event(Table table, long id, int user, int world, int x, int y, int z, int type, int data, int amount, int slot, int action, byte[] meta, String text) {
        CompoundTag tag() {
            return Db.decompress(meta);
        }
    }

    /** All events at one block, in the order they are applied. */
    private static final class Site {
        String world;
        BlockPos pos;
        Rotation rotation = Rotation.NONE;
        final List<Event> events = new ArrayList<>();
        int next;
        int waitUntil;
        boolean checked;
        // The block this site will have; written only when something needs it to be there.
        BlockState state;
        CompoundTag nbt;
        final List<Event> pending = new ArrayList<>();
    }

    private final CommandSourceStack source;
    private final Query query;
    private final boolean restore;
    private final boolean preview;
    private final boolean force;
    private final long started = System.currentTimeMillis();
    private final Map<Table, List<Long>> applied = new EnumMap<>(Table.class);
    private final Map<Table, List<Long>> only;

    private Deque<Event> unsorted;
    private final Map<Loc, Site> sites = new LinkedHashMap<>();
    private Deque<Site> work;
    private final Deque<Site> waiting = new ArrayDeque<>();
    private final List<Event> entities = new ArrayList<>();
    private final List<Site> changedSites = new ArrayList<>();
    private Deque<Site> neighbours;
    private final Map<String, String> revived = new HashMap<>();
    private int ticks;
    private int blocks;
    private int items;
    private int entityCount;
    private int changedSince;
    private int shipMissing;
    private int itemsMissing;
    private int unknown;
    private int failed;
    private int automated;

    private Rollback(CommandSourceStack source, Query query, boolean restore, boolean preview, Map<Table, List<Long>> only) {
        this.source = source;
        this.query = query;
        this.restore = restore;
        this.preview = preview;
        this.only = only;
        this.force = query.flags.contains("#force");
    }

    // --- entry points ---

    static void start(CommandSourceStack source, Query query, boolean restore) {
        boolean preview = query.flags.contains("#preview");
        if (preview && !(source.getEntity() instanceof ServerPlayer)) {
            Text.send(source, Phrase.PREVIEW_IN_GAME);
            return;
        }
        if (preview && query.inventory) {
            Text.send(source, Phrase.PREVIEW_TRANSACTION, Selector.SECOND);
            return;
        }
        begin(new Rollback(source, query, restore, preview, null));
    }

    static void undo(CommandSourceStack source) {
        Rollback last = LAST.get(source.getTextName());
        if (last == null) {
            Text.send(source, Phrase.NO_ROLLBACK, Selector.SECOND);
            return;
        }
        if (!allowed(source, last.restore)) {
            return;
        }
        begin(new Rollback(source, last.query, !last.restore, false, last.applied));
    }

    static void apply(CommandSourceStack source) {
        Preview p = source.getEntity() == null ? null : PREVIEWS.remove(source.getEntity().getUUID());
        if (p == null) {
            Text.send(source, Phrase.NO_ROLLBACK, Selector.FIRST);
            return;
        }
        if (!allowed(source, p.restore)) {
            cancel(source, p);
            return;
        }
        begin(new Rollback(source, p.query, p.restore, false, null));
    }

    static void cancel(CommandSourceStack source) {
        Preview p = source.getEntity() == null ? null : PREVIEWS.remove(source.getEntity().getUUID());
        if (p == null) {
            Text.send(source, Phrase.NO_ROLLBACK, Selector.FIRST);
            return;
        }
        cancel(source, p);
        Text.send(source, Phrase.PREVIEW_CANCELLED);
        Text.state(source, Message.State.STOPPED);
    }

    /** Whoever lost a permission since must not finish with it. */
    private static boolean allowed(CommandSourceStack source, boolean restore) {
        if (Perms.has(source, restore ? "restore" : "rollback")) {
            return true;
        }
        Text.send(source, Phrase.NO_PERMISSION);
        Text.state(source, Message.State.STOPPED);
        return false;
    }

    private static void cancel(CommandSourceStack source, Preview p) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        for (Site s : p.sites) {
            ServerLevel level = Loc.level(source.getServer(), s.world);
            BlockPos pos = level == null ? null : position(level, s.world, s.pos);
            if (pos != null && level == player.serverLevel()) {
                player.connection.send(new ClientboundBlockUpdatePacket(pos, level.getBlockState(pos)));
            }
        }
    }

    public static void reset() {
        current = null;
        LAST.clear();
        PREVIEWS.clear();
    }

    public static boolean running() {
        return current != null;
    }

    private static void begin(Rollback r) {
        if (current != null) {
            Text.state(r.source, Message.State.STOPPED);
            Text.send(r.source, Phrase.ROLLBACK_IN_PROGRESS);
            return;
        }
        if (r.query.inventory && r.only == null) {
            r.query.flags.add("#inventory");
        }
        Automation.flushAll();
        current = r;
        String kind = r.preview ? Selector.THIRD : r.restore ? Selector.SECOND : Selector.FIRST;
        Text.send(r.source, Phrase.ROLLBACK_STARTED, r.query.users.isEmpty() ? "#global" : r.query.users, kind);
        MinecraftServer server = r.source.getServer();
        Db.INSTANCE.submit(r::fetch).whenComplete((events, error) -> server.execute(() -> {
            if (current != r) {
                return;
            }
            if (error != null) {
                CoreProtectNeo.LOG.error("Rollback failed", error);
                Text.state(r.source, Message.State.STOPPED);
                Text.send(r.source, Phrase.ROLLBACK_FAILED, r.restore ? "Restore" : "Rollback", String.valueOf(error.getMessage()));
                current = null;
                return;
            }
            r.unsorted = new ArrayDeque<>(events);
        }));
    }

    // --- reading ---

    private List<Event> fetch(Connection c) throws SQLException {
        List<Event> out = new ArrayList<>();
        int bit = query.inventory ? 2 : 1;
        int limit = Settings.MAX_ROWS.get();
        for (Table t : query.kinds.keySet()) {
            String columns = switch (t) {
                case BLOCK -> "type, data, 0, 0, action, meta, NULL";
                case CONTAINER -> "type, 0, amount, slot, action, meta, target";
                case ITEM -> "type, 0, amount, slot, action, meta, NULL";
                case ENTITY -> "type, 0, 0, 0, action, meta, uuid";
                default -> null;
            };
            if (columns == null) {
                continue;
            }
            String select = "SELECT rowid, user_id, wid, x, y, z, " + columns + " FROM " + t.table() + " WHERE ";
            if (only == null) {
                read(c, t, select + query.where(t) + " AND (rolled_back & " + bit + ") " + (restore ? "<> 0" : "= 0") + " ORDER BY rowid " + (restore ? "ASC" : "DESC") + " LIMIT " + (limit + 1), out);
            }
            else {
                List<Long> ids = only.getOrDefault(t, List.of());
                for (int i = 0; i < ids.size(); i += 500) {
                    read(c, t, select + "rowid IN (" + ids.subList(i, Math.min(ids.size(), i + 500)).stream().map(String::valueOf).collect(Collectors.joining(",")) + ")", out);
                }
            }
            if (out.size() > limit) {
                throw new SQLException("More than " + limit + " changes match. Narrow the time or radius, or raise max-rollback-rows.");
            }
        }
        Set<Integer> containers = query.kinds.get(Table.CONTAINER);
        if (only == null && !query.inventory && containers != null && !containers.contains(2)) {
            query.kinds.put(Table.CONTAINER, Set.of(2, 3));
            try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT COUNT(*) FROM " + Table.CONTAINER.table() + " WHERE " + query.where(Table.CONTAINER) + " AND (rolled_back & 1) " + (restore ? "<> 0" : "= 0"))) {
                automated = r.next() ? r.getInt(1) : 0;
            }
            finally {
                query.kinds.put(Table.CONTAINER, containers);
            }
        }
        Comparator<Event> order = Comparator.comparingLong(Event::id);
        out.sort(restore ? order : order.reversed());
        return out;
    }

    private static void read(Connection c, Table t, String sql, List<Event> out) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) {
            while (r.next()) {
                out.add(new Event(t, r.getLong(1), r.getInt(2), r.getInt(3), r.getInt(4), r.getInt(5), r.getInt(6), r.getInt(7), r.getInt(8), r.getInt(9), r.getInt(10), r.getInt(11), r.getBytes(12), r.getString(13)));
            }
        }
    }

    // --- applying ---

    public static void tick(MinecraftServer server) {
        Rollback r = current;
        if (r == null || r.unsorted == null) {
            return;
        }
        r.ticks++;
        Tracker.push(Tracker.SUPPRESS);
        try {
            r.step(server, System.nanoTime() + Settings.TICK_BUDGET.get() * 1_000_000L);
        }
        catch (RuntimeException e) {
            CoreProtectNeo.LOG.error("Rollback stopped", e);
            Text.state(r.source, Message.State.CHANGED);
            Text.send(r.source, Phrase.ROLLBACK_FAILED, r.restore ? "Restore" : "Rollback", String.valueOf(e));
            r.saveMarkers();
            current = null;
        }
        finally {
            Tracker.pop();
        }
    }

    private void step(MinecraftServer server, long deadline) {
        while (!unsorted.isEmpty()) {
            sort(server, unsorted.poll());
            if (System.nanoTime() > deadline) {
                return;
            }
        }
        if (work == null) {
            List<Site> order = new ArrayList<>(sites.values());
            order.sort(Comparator.comparing((Site s) -> s.world).thenComparingInt(s -> s.pos.getX() >> 4).thenComparingInt(s -> s.pos.getZ() >> 4).thenComparingInt(s -> s.pos.getY()));
            work = new ArrayDeque<>(order);
        }
        if (preview) {
            showPreview(server);
            return;
        }
        String ship = null;
        while (!work.isEmpty()) {
            Site s = work.peek();
            // A half-restored ship would be split into loose pieces by the physics engine, so each ship is done within one tick.
            if (System.nanoTime() > deadline && !s.world.equals(ship)) {
                return;
            }
            ship = Loc.isShip(s.world) ? s.world : null;
            work.poll();
            advance(server, s);
        }
        for (int n = waiting.size(); n > 0; n--) {
            Site s = waiting.poll();
            if (s.waitUntil > ticks || System.nanoTime() > deadline) {
                waiting.add(s);
            }
            else {
                advance(server, s);
            }
        }
        if (!waiting.isEmpty()) {
            return;
        }
        if (neighbours == null) {
            neighbours = new ArrayDeque<>(changedSites);
        }
        while (!neighbours.isEmpty()) {
            Site s = neighbours.poll();
            ServerLevel level = Loc.level(server, s.world);
            BlockPos pos = level == null ? null : position(level, renamed(s.world), s.pos);
            if (pos != null) {
                try {
                    BlockState state = level.getBlockState(pos);
                    state.updateNeighbourShapes(level, pos, Block.UPDATE_ALL);
                    level.blockUpdated(pos, state.getBlock());
                    if (state.hasAnalogOutputSignal()) {
                        level.updateNeighbourForOutputSignal(pos, state.getBlock());
                    }
                }
                catch (RuntimeException e) {
                    CoreProtectNeo.warnOnce("updating blocks next to a rolled back block", e);
                }
            }
            if (System.nanoTime() > deadline) {
                return;
            }
        }
        for (Event e : entities) {
            try {
                entity(server, e);
            }
            catch (RuntimeException ex) {
                failed++;
                CoreProtectNeo.warnOnce("rolling back an entity", ex);
            }
        }
        finish();
    }

    private void sort(MinecraftServer server, Event e) {
        if (query.inventory) {
            inventory(server, e);
            return;
        }
        if (e.table == Table.ENTITY) {
            entities.add(e);
            return;
        }
        if (e.text != null) {
            carried(server, e);
            return;
        }
        Moves.Now now = Moves.follow(new Loc(Db.INSTANCE.worlds.name(e.world), e.x, e.y, e.z), e.id);
        Site s = sites.computeIfAbsent(now.loc(), k -> new Site());
        s.world = now.loc().world();
        s.pos = now.loc().pos();
        s.rotation = now.rotation();
        s.events.add(e);
    }

    private String renamed(String world) {
        return revived.getOrDefault(world, world);
    }

    private static BlockPos position(ServerLevel level, String world, BlockPos pos) {
        if (!Loc.isShip(world)) {
            return pos;
        }
        return Mods.SABLE ? SableCompat.resolve(level, new Loc(world, pos.getX(), pos.getY(), pos.getZ())) : null;
    }

    private void advance(MinecraftServer server, Site s) {
        try {
            replay(server, s);
        }
        catch (RuntimeException e) {
            failed++;
            CoreProtectNeo.warnOnce("rolling back " + s.world + " " + s.pos.toShortString(), e);
        }
    }

    private void replay(MinecraftServer server, Site s) {
        ServerLevel level = Loc.level(server, s.world);
        if (level == null) {
            unknown += s.events.size();
            return;
        }
        BlockPos pos = position(level, renamed(s.world), s.pos);
        if (pos == null && !revivable(level, s)) {
            shipMissing += s.events.size();
            return;
        }
        if (!s.checked) {
            s.checked = true;
            BlockState now = pos == null ? Blocks.AIR.defaultBlockState() : level.getBlockState(pos);
            if (!force && !expected(now, s)) {
                changedSince += s.events.size();
                return;
            }
        }
        while (s.next < s.events.size()) {
            Event e = s.events.get(s.next);
            if (e.table == Table.CONTAINER) {
                if (s.state != null) {
                    boolean entity = s.state.hasBlockEntity();
                    write(level, s);
                    if (entity) {
                        s.waitUntil = ticks + 3; // some block entities only open their inventory after their first tick
                        waiting.add(s);
                        return;
                    }
                }
                pos = position(level, renamed(s.world), s.pos);
                container(level, pos, e);
                s.next++;
                continue;
            }
            CompoundTag meta = e.tag();
            boolean before = !restore; // rollback wants the state before the event, restore the one after
            switch (e.action) {
                case 0 -> set(s, before ? e.data : -1, before ? meta : null);
                case 1 -> set(s, before ? -1 : e.data, before ? null : meta);
                case 6 -> {
                    if (meta != null) {
                        BlockState state = before ? States.read(meta.getString("state")) : States.read(Db.INSTANCE.blockData.name(e.data));
                        String key = before ? "old" : "new";
                        s.state = state == null ? null : state.rotate(s.rotation);
                        s.nbt = meta.contains(key) ? meta.getCompound(key) : null;
                    }
                }
                default -> {
                }
            }
            if (s.state == null) {
                unknown++;
            }
            else {
                s.pending.add(e);
            }
            s.next++;
        }
        if (s.state != null) {
            write(level, s);
        }
    }

    private void set(Site s, int data, CompoundTag nbt) {
        BlockState state = data < 0 ? Blocks.AIR.defaultBlockState() : States.read(Db.INSTANCE.blockData.name(data));
        s.state = state == null ? null : state.rotate(s.rotation);
        s.nbt = nbt;
    }

    private boolean revivable(ServerLevel level, Site s) {
        return Mods.SABLE && Moves.gone(s.world) != null && s.events.stream().anyMatch(e -> e.table == Table.BLOCK && (e.action == 0) != restore);
    }

    /** The world must still look the way the first applied event left it. Otherwise someone has built here since, and their work stays. */
    private boolean expected(BlockState now, Site s) {
        for (Event e : s.events) {
            if (e.table != Table.BLOCK) {
                return true; // containers are checked by whether they have an inventory
            }
            boolean blockThere = e.action == 6 || (e.action == 1) != restore;
            if (blockThere) {
                BlockState logged = States.read(Db.INSTANCE.blockData.name(e.data));
                return logged != null && (now.getBlock() == logged.getBlock() || (now.isAir() && logged.getBlock() instanceof LiquidBlock));
            }
            return now.isAir() || now.canBeReplaced() || s.events.stream().anyMatch(o -> o.table == Table.BLOCK && o.id != e.id && States.read(Db.INSTANCE.blockData.name(o.data)) instanceof BlockState b && b.getBlock() == now.getBlock());
        }
        return true;
    }

    private void write(ServerLevel level, Site s) {
        BlockState state = s.state;
        CompoundTag nbt = s.nbt;
        s.state = null;
        s.nbt = null;
        String world = renamed(s.world);
        BlockPos pos = position(level, world, s.pos);
        if (pos == null) {
            if (state.isAir()) {
                s.pending.clear();
                return;
            }
            String created = SableCompat.revive(level, s.world);
            if (created == null) {
                shipMissing += s.pending.size();
                s.pending.clear();
                return;
            }
            revived.put(s.world, created);
            pos = position(level, created, s.pos);
        }
        if (Mods.SABLE && Loc.isShip(s.world)) {
            SableCompat.prepare(level, pos);
        }
        level.getChunk(pos);
        if (level.getBlockEntity(pos) != null) {
            level.removeBlockEntity(pos); // so that nothing spills out
        }
        level.setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);
        if (nbt != null && level.getBlockEntity(pos) == null && state.hasBlockEntity()) {
            // Only the data differed, and the block entity was removed above.
            BlockEntity created = ((net.minecraft.world.level.block.EntityBlock) state.getBlock()).newBlockEntity(pos, state);
            if (created != null) {
                level.setBlockEntity(created);
            }
        }
        BlockEntity be = nbt == null ? null : level.getBlockEntity(pos);
        if (be != null) {
            CompoundTag tag = Mods.BACKPACKS ? SophisticatedCompat.beforeRestore(level, nbt) : nbt.copy();
            tag.putInt("x", pos.getX());
            tag.putInt("y", pos.getY());
            tag.putInt("z", pos.getZ());
            if (tag.contains("LastKnownPos")) {
                // Create's vaults and tanks: forget the old structure and let the blocks find each other again.
                tag.put("LastKnownPos", NbtUtils.writeBlockPos(BlockPos.ZERO.below(Integer.MAX_VALUE - 1)));
                tag.remove("Controller");
            }
            be.loadWithComponents(tag, level.registryAccess());
            be.setChanged();
            level.sendBlockUpdated(pos, state, state, Block.UPDATE_CLIENTS);
        }
        blocks++;
        changedSites.add(s);
        s.pending.forEach(this::done);
        s.pending.clear();
    }

    private void container(ServerLevel level, BlockPos pos, Event e) {
        IItemHandler handler = pos == null ? null : Items.of(level, pos);
        if (handler == null) {
            changedSince++;
            return;
        }
        transfer(level, handler, e, ((e.action & 1) == 0) != restore);
        BlockEntity be = level.getBlockEntity(pos);
        if (be != null) {
            be.setChanged();
        }
    }

    private ItemStack item(ServerLevel level, Event e) {
        CompoundTag t = e.tag();
        return t == null ? ItemStack.EMPTY : ItemStack.parseOptional(level.registryAccess(), t);
    }

    private void transfer(ServerLevel level, IItemHandler handler, Event e, boolean insert) {
        ItemStack stack = item(level, e);
        if (stack.isEmpty()) {
            unknown++;
            return;
        }
        int left = insert ? Items.insert(handler, stack, e.amount, e.slot) : Items.extract(handler, stack, e.amount);
        items += e.amount - left;
        itemsMissing += left;
        done(e);
    }

    /** Containers that are not blocks: chest boats, contraptions, backpacks on someone's back. */
    private void carried(MinecraftServer server, Event e) {
        UUID id = UUID.fromString(e.text.substring(e.text.indexOf(':') + 1));
        IItemHandler handler = null;
        if (e.text.startsWith("backpack:")) {
            handler = Mods.BACKPACKS ? SophisticatedCompat.byId(server.getPlayerList().getPlayers(), id) : null;
        }
        else {
            for (ServerLevel l : server.getAllLevels()) {
                Entity found = l.getEntity(id);
                handler = found == null ? handler : Items.of(found);
            }
        }
        if (handler == null) {
            unknown++;
        }
        else if (!preview) {
            transfer(server.overworld(), handler, e, ((e.action & 1) == 0) != restore);
        }
    }

    /** a:inventory works on the player's own items instead of the container's. */
    private void inventory(MinecraftServer server, Event e) {
        String uuid = Db.INSTANCE.userUuid(e.user);
        ServerPlayer player = uuid == null ? null : server.getPlayerList().getPlayer(UUID.fromString(uuid));
        ItemStack stack = player == null ? ItemStack.EMPTY : item(player.serverLevel(), e);
        if (stack.isEmpty()) {
            unknown++;
            return;
        }
        boolean gained = e.table == Table.CONTAINER ? e.action == 0 : e.action == 1;
        int left = e.amount;
        if (gained != restore) {
            List<IItemHandler> places = new ArrayList<>();
            places.add(new InvWrapper(player.getInventory()));
            IItemHandler curios = Mods.CURIOS ? CuriosCompat.inventory(player) : null;
            if (curios != null) {
                places.add(curios);
            }
            places.add(new InvWrapper(player.getEnderChestInventory()));
            for (IItemHandler h : places) {
                left = Items.extract(h, stack, left);
            }
            for (IItemHandler h : places) {
                left = Items.extractChanged(h, stack, left);
            }
        }
        else {
            while (left > 0) {
                int n = Math.min(left, stack.getMaxStackSize());
                ItemStack give = stack.copyWithCount(n);
                if (!player.getInventory().add(give) && !give.isEmpty()) {
                    player.drop(give, false);
                }
                left -= n;
            }
        }
        items += e.amount - left;
        itemsMissing += left;
        done(e);
    }

    private void entity(MinecraftServer server, Event e) {
        Moves.Now now = Moves.follow(new Loc(Db.INSTANCE.worlds.name(e.world), e.x, e.y, e.z), e.id);
        ServerLevel level = Loc.level(server, now.loc().world());
        BlockPos pos = level == null ? null : position(level, renamed(now.loc().world()), now.loc().pos());
        if (pos == null) {
            shipMissing++;
            return;
        }
        level.getChunk(pos);
        Entity there = level.getEntity(UUID.fromString(e.text));
        CompoundTag meta = e.tag();
        if (e.action == 5) {
            if (there == null || meta == null) {
                changedSince++;
                return;
            }
            there.load(meta.getCompound(restore ? "new" : "old"));
            entityCount++;
            done(e);
            return;
        }
        boolean create = (e.action == 3) != restore;
        if (!create) {
            if (there == null) {
                changedSince++;
                return;
            }
            there.discard();
        }
        else {
            if (there != null || meta == null) {
                changedSince++;
                return;
            }
            for (String gone : new String[] { "Health", "DeathTime", "HurtTime", "HurtByTimestamp", "Fire", "Motion", "FallDistance" }) {
                meta.remove(gone);
            }
            if (now.loc().onShip() || Loc.isShip(Db.INSTANCE.worlds.name(e.world))) {
                ListTag old = meta.getList("Pos", Tag.TAG_DOUBLE);
                ListTag moved = new ListTag();
                int[] base = { pos.getX(), pos.getY(), pos.getZ() };
                for (int i = 0; i < 3; i++) {
                    moved.add(DoubleTag.valueOf(base[i] + old.getDouble(i) - Math.floor(old.getDouble(i))));
                }
                meta.put("Pos", moved);
                if (meta.contains("TileX")) {
                    meta.putInt("TileX", pos.getX());
                    meta.putInt("TileY", pos.getY());
                    meta.putInt("TileZ", pos.getZ());
                }
            }
            Entity made = EntityType.loadEntityRecursive(meta, level, x -> x);
            if (made == null || !level.tryAddFreshEntityWithPassengers(made)) {
                unknown++;
                return;
            }
        }
        entityCount++;
        done(e);
    }

    private void done(Event e) {
        applied.computeIfAbsent(e.table, t -> new ArrayList<>()).add(e.id);
    }

    // --- finishing ---

    private void showPreview(MinecraftServer server) {
        ServerPlayer player = (ServerPlayer) source.getEntity();
        List<Site> shown = new ArrayList<>();
        for (Site s : work) {
            ServerLevel level = Loc.level(server, s.world);
            BlockPos pos = level == null ? null : position(level, s.world, s.pos);
            if (pos == null || level != player.serverLevel()) {
                continue;
            }
            if (!force && !expected(level.getBlockState(pos), s)) {
                changedSince += s.events.size();
                continue;
            }
            for (Event e : s.events) {
                if (e.table == Table.BLOCK) {
                    if (e.action == 6) {
                        CompoundTag m = e.tag();
                        s.state = restore || m == null ? States.read(Db.INSTANCE.blockData.name(e.data)) : States.read(m.getString("state"));
                    }
                    else {
                        set(s, (e.action == 0) != restore ? e.data : -1, null);
                    }
                }
            }
            if (s.state != null) {
                player.connection.send(new ClientboundBlockUpdatePacket(pos, s.state));
                shown.add(s);
                blocks++;
            }
        }
        PREVIEWS.put(player.getUUID(), new Preview(query, restore, shown));
        query.flags.remove("#preview");
        current = null;
        report();
        Text.state(source, Message.State.PREVIEW);
        if (!(source.source instanceof GuiSource)) { // the GUI has buttons for it
            Text.send(source, "Only you can see this. Use /co apply to do it, or /co cancel.");
        }
    }

    private void saveMarkers() {
        int bit = query.inventory ? 2 : 1;
        Map<Table, List<Long>> ids = new EnumMap<>(applied);
        Db.INSTANCE.submit(c -> {
            c.setAutoCommit(false);
            try (Statement s = c.createStatement()) {
                for (Map.Entry<Table, List<Long>> e : ids.entrySet()) {
                    for (int i = 0; i < e.getValue().size(); i += 500) {
                        String in = e.getValue().subList(i, Math.min(e.getValue().size(), i + 500)).stream().map(String::valueOf).collect(Collectors.joining(","));
                        s.executeUpdate("UPDATE " + e.getKey().table() + " SET rolled_back = " + (restore ? "rolled_back - " + bit : "rolled_back + " + bit) + " WHERE rowid IN (" + in + ") AND (rolled_back & " + bit + ") " + (restore ? "<> 0" : "= 0"));
                    }
                }
                c.commit();
            }
            finally {
                c.setAutoCommit(true);
            }
            return null;
        }).whenComplete((ok, error) -> {
            if (error != null) {
                CoreProtectNeo.LOG.error("The world was changed, but the log could not be marked as rolled back", error);
            }
        });
    }

    private void finish() {
        saveMarkers();
        LAST.put(source.getTextName(), this);
        current = null;
        unsorted = null;
        sites.clear();
        report();
        Text.state(source, Message.State.CHANGED);
    }

    private void report() {
        String kind = preview ? Selector.THIRD : restore ? Selector.SECOND : Selector.FIRST;
        Text.header(source, "CoreProtect");
        Text.send(source, Phrase.ROLLBACK_COMPLETED, query.users.isEmpty() ? "#global" : query.users, kind);
        if (!query.time.isEmpty()) {
            Text.send(source, Phrase.ROLLBACK_TIME, query.time);
        }
        if (!query.place.isEmpty()) {
            Text.send(source, Phrase.ROLLBACK_SELECTION, query.place);
        }
        List<String> parts = new ArrayList<>();
        parts.add(Phrase.build(Phrase.AMOUNT_BLOCK, String.valueOf(blocks), blocks == 1 ? Selector.FIRST : Selector.SECOND));
        if (items > 0) {
            parts.add(Phrase.build(Phrase.AMOUNT_ITEM, String.valueOf(items), items == 1 ? Selector.FIRST : Selector.SECOND));
        }
        if (entityCount > 0) {
            parts.add(Phrase.build(Phrase.AMOUNT_ENTITY, String.valueOf(entityCount), entityCount == 1 ? Selector.FIRST : Selector.SECOND));
        }
        Text.send(source, Phrase.ROLLBACK_MODIFIED, String.join(", ", parts), preview ? Selector.SECOND : Selector.FIRST);
        if (changedSince > 0) {
            Text.send(source, changedSince + " changes left alone: something else is there now. Add #force to overwrite.");
        }
        if (shipMissing > 0) {
            Text.send(source, shipMissing + " changes are on ships that are not loaded. Go near them and run this again.");
        }
        if (itemsMissing > 0) {
            Text.send(source, itemsMissing + " items could not be moved (container full, or already gone).");
        }
        if (unknown > 0) {
            Text.send(source, unknown + " changes could not be applied (owner offline, or the block, item or world no longer exists).");
        }
        if (automated > 0) {
            Text.send(source, automated + " item moves by machines were left alone. Use a:automation to reverse those.");
        }
        if (failed > 0) {
            Text.send(source, failed + " places failed with an error; see the server log.");
        }
        if (!preview) {
            String seconds = String.valueOf(Math.max(1, (System.currentTimeMillis() - started) / 1000));
            Text.send(source, Phrase.ROLLBACK_LENGTH, seconds, seconds.equals("1") ? Selector.FIRST : Selector.SECOND);
        }
    }
}
