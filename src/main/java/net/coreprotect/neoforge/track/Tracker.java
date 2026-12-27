package net.coreprotect.neoforge.track;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.coreprotect.neoforge.Settings;
import net.coreprotect.neoforge.compat.Mods;
import net.coreprotect.neoforge.compat.SableCompat;
import net.coreprotect.neoforge.compat.SophisticatedCompat;
import net.coreprotect.neoforge.db.Db;
import net.coreprotect.neoforge.db.Row;
import net.coreprotect.neoforge.db.Table;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TraceableEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BaseCommandBlock;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * Knows at any moment what the server thread is busy with (a player's packet, a machine, an entity, a fluid tick) and turns
 * changes made meanwhile into log rows. Used from the server thread only.
 */
public final class Tracker {

    /** Changes made under this are never logged: rollbacks, assembly, world generation. */
    public static final Object SUPPRESS = new Object();
    /** Random ticks and weather. */
    public static final Object NATURAL = new Object();

    private static final String OWNER = "coreprotect_owner";
    private static final String OWNER_ID = "coreprotect_owner_id";
    private static final long OWNER_MEMORY_MS = 10 * 60 * 1000L;
    private static final int OWNER_MEMORY_SIZE = 100_000;

    /** What the network thread is handling right now. */
    public record PacketContext(ServerPlayer player, Packet<?> packet) {
    }

    /** A scheduled block or fluid tick. */
    public record Tick(ServerLevel level, BlockPos pos, Object type) {
    }

    public static final class BlockChange {
        ServerLevel level;
        LevelChunk chunk;
        BlockPos pos;
        BlockState before;
        BlockState after;
        CompoundTag nbt;
        Cause cause;
        long breakId;
        long placeId;
    }

    private record Place(net.minecraft.resources.ResourceKey<Level> dimension, long pos) {
    }

    private record Owner(String name, String uuid, long time) {
    }

    public static final ThreadLocal<PacketContext> PACKET = new ThreadLocal<>();

    private static Object[] stack = new Object[64];
    private static int depth;
    private static volatile Thread thread;
    private static PlayerFrame playerFrame;
    private static final LinkedHashMap<Place, Owner> RECENT = new LinkedHashMap<>(1024, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Place, Owner> eldest) {
            return size() > OWNER_MEMORY_SIZE;
        }
    };
    private static final Map<Place, Long> ASSEMBLED = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Place, Long> eldest) {
            return size() > 4096;
        }
    };

    private Tracker() {
    }

    public static void start(MinecraftServer server) {
        depth = 0;
        playerFrame = null;
        RECENT.clear();
        ASSEMBLED.clear();
        thread = server.getRunningThread();
    }

    public static void stop() {
        thread = null;
    }

    /** @return whether logging is on and this is the server thread */
    public static boolean active() {
        return Thread.currentThread() == thread;
    }

    // --- what is going on ---

    public static void push(Object what) {
        if (!active()) {
            return;
        }
        if (depth == stack.length) {
            stack = java.util.Arrays.copyOf(stack, depth * 2);
        }
        stack[depth++] = what;
    }

    public static void pop() {
        if (active() && depth > 0) {
            stack[--depth] = null;
        }
    }

    static Object top() {
        return depth == 0 ? null : stack[depth - 1];
    }

    static boolean ignored() {
        Object top = top();
        return top == SUPPRESS || top == NATURAL;
    }

    /** Runs work that a player's packet queued for the server thread. */
    public static void runPacket(PacketContext context, Runnable task) {
        ServerPlayer player = context.player();
        if (!active() || player == null || player instanceof FakePlayer || playerFrame != null) {
            task.run();
            return;
        }
        PlayerFrame frame = new PlayerFrame(player, context.packet());
        playerFrame = frame;
        push(frame);
        try {
            frame.begin();
            task.run();
        }
        finally {
            try {
                frame.end();
            }
            finally {
                playerFrame = null;
                pop();
            }
        }
    }

    public static Cause cause() {
        return causeOf(top());
    }

    static Cause playerCause(ServerPlayer p, Cause.Kind kind) {
        return new Cause(p.getGameProfile().getName(), p.getStringUUID(), null, kind);
    }

    static Cause causeOf(Object what) {
        if (what instanceof PlayerFrame f) {
            return playerCause(f.player, Cause.Kind.PLAYER);
        }
        if (what instanceof Entity e) {
            return entityCause(e);
        }
        if (what instanceof BlockEntity be) {
            String id = BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()).toString();
            CompoundTag data = be.getPersistentData();
            if (data.contains(OWNER)) {
                return new Cause(data.getString(OWNER), data.getString(OWNER_ID), id, Cause.Kind.MACHINE);
            }
            return new Cause(Cause.pseudo(id), null, null, Cause.Kind.MACHINE);
        }
        if (what instanceof Tick t) {
            String id = t.type instanceof Fluid f ? BuiltInRegistries.FLUID.getKey(f).toString().replace(":flowing_", ":") : BuiltInRegistries.BLOCK.getKey((Block) t.type).toString();
            Cause.Kind kind = t.type instanceof Fluid ? Cause.Kind.FLUID : Cause.Kind.TICK;
            Owner o = recentOwner(t.level, t.pos);
            return o != null ? new Cause(o.name, o.uuid, id, kind) : new Cause(Cause.pseudo(id), null, null, kind);
        }
        if (what instanceof CommandSourceStack s) {
            if (s.getEntity() instanceof ServerPlayer p && !(p instanceof FakePlayer)) {
                return playerCause(p, Cause.Kind.COMMAND);
            }
            if (s.getEntity() != null) {
                return entityCause(s.getEntity());
            }
            return new Cause(s.source instanceof BaseCommandBlock ? "#command_block" : "#console", null, null, Cause.Kind.COMMAND);
        }
        return new Cause("#server", null, null, Cause.Kind.UNKNOWN);
    }

    private static Cause entityCause(Entity e) {
        if (e instanceof ServerPlayer p && !(p instanceof FakePlayer)) {
            return playerCause(p, Cause.Kind.PLAYER);
        }
        String id = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString();
        CompoundTag data = e.getPersistentData();
        if (data.contains(OWNER)) {
            return new Cause(data.getString(OWNER), data.getString(OWNER_ID), id, Cause.Kind.ENTITY);
        }
        if (e instanceof TraceableEntity t) {
            Entity owner = t.getOwner();
            if (owner instanceof ServerPlayer p && !(p instanceof FakePlayer)) {
                return new Cause(p.getGameProfile().getName(), p.getStringUUID(), id, Cause.Kind.ENTITY);
            }
            if (owner != null && owner != e) {
                id = BuiltInRegistries.ENTITY_TYPE.getKey(owner.getType()).toString();
            }
        }
        return new Cause(Cause.pseudo(id), null, null, Cause.Kind.ENTITY);
    }

    /** Remembers who is behind an entity such as lit TNT or a contraption, so what it does later is traced back to them. */
    static void tagOwner(Entity e, Cause cause) {
        if (cause.owned()) {
            e.getPersistentData().putString(OWNER, cause.user());
            e.getPersistentData().putString(OWNER_ID, cause.uuid());
        }
    }

    static void tagOwner(BlockEntity be, Cause cause) {
        if (cause.owned()) {
            be.getPersistentData().putString(OWNER, cause.user());
            be.getPersistentData().putString(OWNER_ID, cause.uuid());
        }
    }

    private static Owner recentOwner(ServerLevel level, BlockPos pos) {
        Owner o = RECENT.get(new Place(level.dimension(), pos.asLong()));
        return o != null && System.currentTimeMillis() - o.time < OWNER_MEMORY_MS ? o : null;
    }

    // --- blocks ---

    public static BlockChange beforeBlock(LevelChunk chunk, BlockPos pos, BlockState after) {
        if (!active() || !(chunk.getLevel() instanceof ServerLevel level)) {
            return null;
        }
        Automation.beforeBlock(level, chunk, pos, after);
        if (ignored() || !Db.INSTANCE.isRunning()) {
            return null;
        }
        if (top() instanceof PistonMovingBlockEntity) {
            return null; // moved, not placed
        }
        BlockState before = chunk.getBlockState(pos);
        if (before.getBlock() == after.getBlock()) {
            return null; // state changes a player makes on purpose are compared by PlayerFrame
        }
        BlockChange c = new BlockChange();
        c.level = level;
        c.chunk = chunk;
        c.pos = pos.immutable();
        c.before = before;
        c.after = after;
        c.cause = cause();
        if (!wanted(c)) {
            return null;
        }
        if (before.hasBlockEntity()) {
            BlockEntity be = chunk.getBlockEntity(c.pos);
            if (be != null) {
                c.nbt = save(be, level);
            }
            else if (playerFrame != null && c.pos.equals(playerFrame.target)) {
                c.nbt = playerFrame.nbt; // the mod removed the block entity first; use what was there when the player clicked
            }
        }
        c.breakId = Db.INSTANCE.nextRowId();
        c.placeId = Db.INSTANCE.nextRowId();
        if (Mods.SABLE) {
            SableCompat.rememberPose(level, c.pos);
        }
        return c;
    }

    private static boolean wanted(BlockChange c) {
        Cause cause = c.cause;
        boolean logged = switch (cause.kind()) {
            case PLAYER, COMMAND -> true;
            case ENTITY -> cause.owned() || Settings.ENTITY_CHANGE.get();
            case MACHINE -> cause.owned() || Settings.BLOCK_MACHINES.get();
            case TICK -> cause.owned() || (cause.user().endsWith("fire") ? Settings.FIRE.get() : Settings.SCHEDULED.get());
            // Natural flow is noise, but water washing something away is not.
            case FLUID -> cause.owned() || Settings.FLUID_FLOW.get() || !(c.before.isAir() || c.before.getBlock() instanceof LiquidBlock);
            case UNKNOWN -> Settings.UNKNOWN.get();
        };
        return logged && !Settings.blacklisted(cause.user()) && (cause.source() == null || !Settings.blacklisted("#" + cause.source()));
    }

    private static boolean worthLogging(BlockState s) {
        return !s.isAir() && !(s.getBlock() instanceof MovingPistonBlock) && !(s.getBlock() instanceof BubbleColumnBlock);
    }

    public static void afterBlock(BlockChange c) {
        BlockState now = c.chunk.getBlockState(c.pos);
        if (now == c.before) {
            return;
        }
        if (c.level.restoringBlockSnapshots && playerFrame != null) {
            // A protection mod refused the placement and the world is being put back: forget it ever happened.
            Loc loc = Loc.of(c.level, c.pos);
            int wid = Db.INSTANCE.worlds.id(loc.world());
            playerFrame.rows.removeIf(r -> r.row().table == Table.BLOCK && r.row().values[3].equals(wid) && r.row().values[4].equals(loc.x()) && r.row().values[5].equals(loc.y()) && r.row().values[6].equals(loc.z()));
            return;
        }
        if (c.cause.owned()) {
            RECENT.put(new Place(c.level.dimension(), c.pos.asLong()), new Owner(c.cause.user(), c.cause.uuid(), System.currentTimeMillis()));
        }
        boolean flowing = c.before.getBlock() instanceof LiquidBlock && !c.before.getFluidState().isSource();
        if (Settings.BLOCK_BREAK.get() && worthLogging(c.before) && !flowing && !(c.before.getBlock() instanceof BaseFireBlock) && !blacklisted(c.before)) {
            CompoundTag nbt = c.nbt;
            if (nbt != null && Mods.BACKPACKS) {
                SophisticatedCompat.attachContents(c.level, nbt);
            }
            emit(blockRow(c.breakId, c.cause, c.level, c.pos, c.before, nbt, 0), null);
        }
        if (now.getBlock() == c.after.getBlock() && Settings.BLOCK_PLACE.get() && worthLogging(now) && !blacklisted(now)) {
            BlockEntity be = now.hasBlockEntity() ? c.chunk.getBlockEntity(c.pos) : null;
            if (be != null) {
                tagOwner(be, c.cause);
            }
            emit(blockRow(c.placeId, c.cause, c.level, c.pos, now, null, 1), be == null ? null : new Late(c.level, c.pos, c.cause));
        }
    }

    private static boolean blacklisted(BlockState s) {
        return Settings.blacklisted(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString());
    }

    static CompoundTag save(BlockEntity be, ServerLevel level) {
        try {
            return be.saveWithFullMetadata(level.registryAccess()).copy();
        }
        catch (RuntimeException e) {
            return null; // a mod that cannot save this block now; the block itself is still logged
        }
    }

    /** A placed block whose data is only complete once the player's action has finished. */
    record Late(ServerLevel level, BlockPos pos, Cause cause) {
    }

    record Pending(Row row, Late late) {
    }

    /** Rows made during a player's action are held until it ends. */
    static void emit(Row row, Late late) {
        if (playerFrame != null) {
            playerFrame.rows.add(new Pending(row, late));
        }
        else {
            Db.INSTANCE.queue(row);
        }
    }

    // --- rows ---

    public static int now() {
        return (int) (System.currentTimeMillis() / 1000);
    }

    static Integer source(Cause c) {
        return c.source() == null ? null : Db.INSTANCE.materials.id(c.source());
    }

    public static int user(Cause c) {
        return Db.INSTANCE.user(c.user(), c.uuid());
    }

    /** @param action 0 broken, 1 placed, 2 used, 6 modified, 7 assembled into a contraption, 8 released from one */
    static Row blockRow(long id, Cause cause, ServerLevel level, BlockPos pos, BlockState state, CompoundTag meta, int action) {
        Loc loc = Loc.of(level, pos);
        return new Row(Table.BLOCK, id, now(), user(cause), Db.INSTANCE.worlds.id(loc.world()), loc.x(), loc.y(), loc.z(),
                Db.INSTANCE.materials.id(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString()), Db.INSTANCE.blockData.id(States.write(state)), meta, action, 0, source(cause));
    }

    /** @param target null for a block, otherwise "entity:id" or "backpack:id" */
    static void containerRows(Cause cause, ServerLevel level, BlockPos pos, List<Items.Change> changes, String target) {
        containerRows(cause, level, Loc.of(level, pos), changes, target, 0);
    }

    /** @param kind 0 for a player's own doing, 2 for automation; the action is this plus 0 for removed or 1 for added */
    static void containerRows(Cause cause, ServerLevel level, Loc loc, List<Items.Change> changes, String target, int kind) {
        if (!Settings.CONTAINERS.get() || Settings.blacklisted(cause.user())) {
            return;
        }
        for (Items.Change c : changes) {
            String id = BuiltInRegistries.ITEM.getKey(c.item().getItem()).toString();
            if (!Settings.blacklisted(id)) {
                emit(new Row(Table.CONTAINER, Db.INSTANCE.nextRowId(), now(), user(cause), Db.INSTANCE.worlds.id(loc.world()), loc.x(), loc.y(), loc.z(),
                        Db.INSTANCE.materials.id(id), c.slot(), Math.abs(c.amount()), item(level, c.item()), kind + (c.amount() > 0 ? 1 : 0), 0, source(cause), target), null);
            }
        }
    }

    static CompoundTag item(ServerLevel level, ItemStack stack) {
        try {
            CompoundTag t = (CompoundTag) stack.copyWithCount(1).save(level.registryAccess());
            return t;
        }
        catch (RuntimeException e) {
            CompoundTag t = new CompoundTag();
            t.putString("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            t.putInt("count", 1);
            return t;
        }
    }

    /** @param action 0 dropped, 1 picked up, 4 put on (Curios), 5 taken off (Curios) */
    public static void itemRow(Cause cause, ServerLevel level, BlockPos pos, ItemStack stack, int amount, int action) {
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        if (!Db.INSTANCE.isRunning() || amount <= 0 || Settings.blacklisted(cause.user()) || Settings.blacklisted(id)) {
            return;
        }
        Loc loc = Loc.of(level, pos);
        emit(new Row(Table.ITEM, Db.INSTANCE.nextRowId(), now(), user(cause), Db.INSTANCE.worlds.id(loc.world()), loc.x(), loc.y(), loc.z(),
                Db.INSTANCE.materials.id(id), -1, amount, item(level, stack), action, 0, source(cause)), null);
    }

    /** @param action 3 killed or removed, 4 spawned, 5 modified */
    static void entityRow(Cause cause, ServerLevel level, Entity e, CompoundTag meta, int action) {
        String id = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString();
        if (!Db.INSTANCE.isRunning() || Settings.blacklisted(cause.user()) || Settings.blacklisted(id) || (cause.source() != null && Settings.blacklisted("#" + cause.source()))) {
            return;
        }
        Loc loc = Loc.of(level, e.blockPosition());
        emit(new Row(Table.ENTITY, Db.INSTANCE.nextRowId(), now(), user(cause), Db.INSTANCE.worlds.id(loc.world()), loc.x(), loc.y(), loc.z(),
                Db.INSTANCE.entities.id(id), e.getStringUUID(), meta, action, 0, source(cause)), null);
    }

    static CompoundTag save(Entity e) {
        try {
            CompoundTag tag = e.saveWithoutId(new CompoundTag());
            tag.putString("id", BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString());
            return tag.copy();
        }
        catch (RuntimeException ex) {
            return null;
        }
    }

    /** Plain text events: chat, commands, signs. */
    public static void textRow(Table table, ServerPlayer player, BlockPos pos, String text) {
        if (!Db.INSTANCE.isRunning() || Settings.blacklisted(player.getGameProfile().getName())) {
            return;
        }
        Loc loc = Loc.of(player.serverLevel(), pos);
        Db.INSTANCE.queue(new Row(table, Db.INSTANCE.nextRowId(), now(), user(playerCause(player, Cause.Kind.PLAYER)), Db.INSTANCE.worlds.id(loc.world()), loc.x(), loc.y(), loc.z(), text));
    }

    /** @param action 1 in, 0 out */
    public static void sessionRow(ServerPlayer player, int action) {
        if (!Db.INSTANCE.isRunning()) {
            return;
        }
        int user = user(playerCause(player, Cause.Kind.PLAYER)); // also records a changed name
        Loc loc = Loc.of(player.serverLevel(), player.blockPosition());
        Db.INSTANCE.queue(new Row(Table.SESSION, Db.INSTANCE.nextRowId(), now(), user, Db.INSTANCE.worlds.id(loc.world()), loc.x(), loc.y(), loc.z(), action));
    }

    /** Notes a contraption taking blocks out of the world or putting them back. At most once per place every ten minutes: doors and lifts do this constantly. */
    public static void contraption(Level level, BlockPos pos, int blocks, boolean assembled) {
        if (!active() || !(level instanceof ServerLevel server) || !Db.INSTANCE.isRunning() || !Settings.INTERACTIONS.get()) {
            return;
        }
        Cause cause = cause();
        if (!cause.owned()) {
            return;
        }
        Place place = new Place(level.dimension(), assembled ? pos.asLong() : ~pos.asLong());
        Long last = ASSEMBLED.get(place);
        if (last != null && System.currentTimeMillis() - last < OWNER_MEMORY_MS) {
            return;
        }
        ASSEMBLED.put(place, System.currentTimeMillis());
        Row row = blockRow(Db.INSTANCE.nextRowId(), cause, server, pos, server.getBlockState(pos), null, assembled ? 7 : 8);
        row.values[8] = blocks;
        emit(row, null);
    }

    public static void tick() {
        // Entries are in insertion order, so the oldest come first.
        long limit = System.currentTimeMillis() - OWNER_MEMORY_MS;
        Iterator<Owner> it = RECENT.values().iterator();
        while (it.hasNext() && it.next().time < limit) {
            it.remove();
        }
    }
}
