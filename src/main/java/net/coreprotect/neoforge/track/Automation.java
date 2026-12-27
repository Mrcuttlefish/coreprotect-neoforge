package net.coreprotect.neoforge.track;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.coreprotect.neoforge.CoreProtectNeo;
import net.coreprotect.neoforge.Settings;
import net.coreprotect.neoforge.db.Db;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.Hopper;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.wrapper.InvWrapper;

/**
 * Items moved by hoppers, funnels, chutes, pipes and any other machine.
 * <p>
 * Logging every single move would cost far more than the move itself, so this works on the storage instead. A storage block is
 * watched from the moment a machine first asks for its inventory. When it reports a change, its slots are compared with a
 * remembered copy and the difference is added to a running total for the machine at work. Totals are written every few minutes,
 * so a farm running all day costs a handful of rows, and an item that only passes through costs none.
 * Large storage is compared at intervals instead of on every change, within a fixed time budget per tick.
 * <p>
 * Server thread only.
 */
public final class Automation {

    /** Up to this many slots, a comparison is cheap enough to do on every change. */
    private static final int SMALL = 128;
    /** Blocks smaller than this that change their own contents are machines at work, not storage. */
    private static final int STORAGE = 27;
    private static final int LARGE_INTERVAL = 100;

    private static final class Total {
        Cause cause;
        final Map<Items.Key, long[]> items = new LinkedHashMap<>();
    }

    private static final class Watch {
        ServerLevel level;
        BlockPos pos;
        final List<BlockPos> keys = new ArrayList<>(2);
        final List<BlockState> states = new ArrayList<>(2);
        BlockEntity entity;
        IItemHandler handler;
        ItemStack[] last; // null while the loot inside has not been rolled
        boolean ignored;
        boolean removed;
        boolean touched;
        boolean dirty;
        int checked;
        int since = -1;
        final Set<Object> users = new LinkedHashSet<>();
        final Map<Object, Total> totals = new IdentityHashMap<>(4);
    }

    private static final Map<ServerLevel, Long2ObjectOpenHashMap<Watch>> WATCHED = new IdentityHashMap<>();
    /** Multi-block storage hands out one shared handler for all its blocks. */
    private static final Map<IItemHandler, Watch> SHARED = new IdentityHashMap<>();
    private static final ArrayDeque<Watch> QUEUE = new ArrayDeque<>();
    private static final List<Watch> TOUCHED = new ArrayList<>();
    private static final Object UNKNOWN = new Object();
    private static boolean busy;
    private static int now;

    private Automation() {
    }

    private static Watch find(ServerLevel level, BlockPos pos) {
        Long2ObjectOpenHashMap<Watch> map = WATCHED.get(level);
        return map == null ? null : map.get(pos.asLong());
    }

    /** @return whether the work going on is a machine's (or an unknown mod's), as opposed to a player's or ours */
    private static boolean automated(Object top) {
        return top == null || top instanceof BlockEntity || top instanceof Tracker.Tick || top instanceof Entity e && !(e instanceof net.minecraft.world.entity.player.Player);
    }

    /** Something lasting to add up totals under: droppers work in scheduled ticks, which are new objects every time. */
    private static Object machine(Object top) {
        if (top instanceof Tracker.Tick t) {
            top = t.level().getBlockEntity(t.pos());
        }
        return top == null ? UNKNOWN : top;
    }

    // --- hooks ---

    /** A machine asked for the inventory at this position. */
    public static void queried(ServerLevel level, BlockPos pos, BlockEntity entity) {
        if (busy || !Tracker.active() || !Db.INSTANCE.isRunning() || !Settings.AUTOMATION.get()) {
            return;
        }
        Object top = Tracker.top();
        if (!automated(top) || top == entity) {
            return;
        }
        if (entity == null) {
            entity = level.getBlockEntity(pos);
        }
        if (entity == null || entity instanceof Hopper || top == entity) {
            return;
        }
        busy = true;
        try {
            Watch w = find(level, pos);
            if (w != null) {
                int i = w.keys.indexOf(pos);
                if (w.states.get(i) == entity.getBlockState() && !w.entity.isRemoved()) {
                    if (w.users.size() < 16) {
                        w.users.add(machine(top));
                    }
                    return;
                }
                drop(w); // it became half of a double chest, or is another block now
            }
            w = watch(level, pos.immutable(), entity);
            if (w != null) {
                w.users.add(machine(top));
            }
        }
        catch (RuntimeException e) {
            CoreProtectNeo.warnOnce("starting to watch " + entity.getType(), e);
        }
        finally {
            busy = false;
        }
    }

    /** A block entity reported that its contents may have changed. */
    public static void changed(ServerLevel level, BlockPos pos) {
        if (busy || WATCHED.isEmpty() || !Tracker.active()) {
            return;
        }
        Watch w = find(level, pos);
        if (w == null || w.ignored) {
            return;
        }
        Object top = Tracker.top();
        if (!automated(top) || !Settings.AUTOMATION.get()) {
            touch(w);
            return;
        }
        if (w.last == null || w.last.length > SMALL) {
            w.dirty = true;
            return;
        }
        compare(w, machine(top));
    }

    /** Called for every block change, before it happens. Contents that spill, move or merge with the block are not automation. */
    static void beforeBlock(ServerLevel level, LevelChunk chunk, BlockPos pos, BlockState after) {
        if (busy || WATCHED.isEmpty()) {
            return;
        }
        BlockState before = chunk.getBlockState(pos);
        if (!before.hasBlockEntity() || before.getBlock() == after.getBlock()) {
            return;
        }
        Watch w = find(level, pos);
        if (w == null && !SHARED.isEmpty()) {
            busy = true;
            try {
                w = SHARED.get(Items.of(level, pos));
            }
            finally {
                busy = false;
            }
        }
        if (w != null) {
            settle(w);
            drop(w);
        }
    }

    // --- watching ---

    private static Watch watch(ServerLevel level, BlockPos pos, BlockEntity entity) {
        Long2ObjectOpenHashMap<Watch> map = WATCHED.computeIfAbsent(level, l -> new Long2ObjectOpenHashMap<>());
        boolean unopened = Items.unopened(entity);
        IItemHandler handler = Items.of(level, pos);
        if (handler == null && !unopened) {
            return null;
        }
        BlockState state = entity.getBlockState();
        Watch w = handler == null || handler instanceof InvWrapper ? null : SHARED.get(handler);
        if (w == null) {
            w = new Watch();
            w.level = level;
            w.pos = pos;
            w.entity = entity;
            w.handler = handler;
            w.last = handler == null ? null : copy(handler);
            w.checked = now;
            QUEUE.add(w);
            if (handler != null && !(handler instanceof InvWrapper)) {
                SHARED.put(handler, w);
            }
        }
        key(map, w, pos, state);
        if (state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            BlockPos other = pos.relative(ChestBlock.getConnectedDirection(state));
            Watch half = map.get(other.asLong());
            if (half != null && half != w) {
                settle(half);
                drop(half);
            }
            key(map, w, other, level.getBlockState(other));
        }
        return w;
    }

    private static void key(Long2ObjectOpenHashMap<Watch> map, Watch w, BlockPos pos, BlockState state) {
        map.put(pos.asLong(), w);
        w.keys.add(pos);
        w.states.add(state);
    }

    private static void drop(Watch w) {
        write(w);
        w.removed = true;
        Long2ObjectOpenHashMap<Watch> map = WATCHED.get(w.level);
        for (BlockPos p : w.keys) {
            if (map != null) {
                map.remove(p.asLong(), w);
            }
        }
        if (w.handler != null) {
            SHARED.remove(w.handler, w);
        }
    }

    private static ItemStack[] copy(IItemHandler handler) {
        ItemStack[] out = new ItemStack[handler.getSlots()];
        for (int i = 0; i < out.length; i++) {
            ItemStack s = handler.getStackInSlot(i);
            out[i] = s.isEmpty() ? ItemStack.EMPTY : s.copy();
        }
        return out;
    }

    private static boolean same(ItemStack a, ItemStack b) {
        return a.getItem() == b.getItem() && (a.isComponentsPatchEmpty() && b.isComponentsPatchEmpty() || ItemStack.isSameItemSameComponents(a, b));
    }

    // --- comparing ---

    private static void compare(Watch w, Object who) {
        busy = true;
        try {
            w.dirty = false;
            w.checked = now;
            IItemHandler handler = w.handler;
            if (w.last == null || handler.getSlots() != w.last.length) {
                w.handler = handler = Items.of(w.level, w.pos);
                w.last = handler == null ? null : copy(handler);
                return;
            }
            Total total = null;
            for (int i = 0; i < w.last.length; i++) {
                ItemStack is = handler.getStackInSlot(i);
                ItemStack was = w.last[i];
                if (is.getCount() == was.getCount() && (is.isEmpty() || same(is, was))) {
                    continue;
                }
                if (who == w.entity && w.last.length < STORAGE) {
                    w.ignored = true; // a furnace, basin or the like
                    w.totals.clear();
                    w.last = null;
                    return;
                }
                if (total == null) {
                    total = w.totals.get(who);
                    if (total == null) {
                        total = new Total();
                        total.cause = who == w ? sharedCause(w) : Tracker.causeOf(who == UNKNOWN ? null : who);
                        w.totals.put(who, total);
                    }
                    if (w.since < 0) {
                        w.since = now;
                    }
                }
                if (!was.isEmpty() && !is.isEmpty() && same(is, was)) {
                    add(total, was, is.getCount() - was.getCount(), i);
                    was.setCount(is.getCount());
                    continue;
                }
                if (!was.isEmpty()) {
                    add(total, was, -was.getCount(), i);
                }
                if (!is.isEmpty()) {
                    add(total, is, is.getCount(), i);
                }
                w.last[i] = is.isEmpty() ? ItemStack.EMPTY : is.copy();
            }
        }
        catch (RuntimeException e) {
            w.ignored = true;
            CoreProtectNeo.warnOnce("comparing " + w.entity.getType(), e);
        }
        finally {
            busy = false;
        }
    }

    private static void add(Total total, ItemStack stack, int amount, int slot) {
        long[] n = total.items.get(new Items.Key(stack));
        if (n == null) {
            total.items.put(new Items.Key(stack.copyWithCount(1)), n = new long[] { 0, slot });
        }
        n[0] += amount;
    }

    /** For changes noticed later: the machine if only one uses this storage, its owner if all belong to the same player. */
    private static Cause sharedCause(Watch w) {
        Cause first = null;
        for (Object user : w.users) {
            Cause c = Tracker.causeOf(user == UNKNOWN ? null : user);
            if (first == null || first.equals(c)) {
                first = c;
            }
            else if (first.owned() && first.user().equals(c.user())) {
                first = new Cause(first.user(), first.uuid(), "coreprotect:automation", Cause.Kind.MACHINE);
            }
            else {
                return new Cause("#automation", null, null, Cause.Kind.MACHINE);
            }
        }
        return first == null ? new Cause("#automation", null, null, Cause.Kind.MACHINE) : first;
    }

    private static void write(Watch w) {
        if (w.totals.isEmpty()) {
            return;
        }
        w.since = -1;
        Map<Cause, Total> merged = new LinkedHashMap<>();
        for (Total t : w.totals.values()) {
            Total into = merged.putIfAbsent(t.cause, t);
            if (into != null) {
                t.items.forEach((k, n) -> into.items.merge(k, n, (a, b) -> new long[] { a[0] + b[0], a[1] }));
            }
        }
        w.totals.clear();
        Loc loc = Loc.of(w.level, w.pos);
        for (Total t : merged.values()) {
            if (t.cause.source() != null && Settings.blacklisted("#" + t.cause.source())) {
                continue;
            }
            List<Items.Change> changes = new ArrayList<>();
            t.items.forEach((k, n) -> {
                if (n[0] != 0) {
                    changes.add(new Items.Change(k.stack(), (int) Math.max(-Integer.MAX_VALUE, Math.min(Integer.MAX_VALUE, n[0])), (int) n[1]));
                }
            });
            Tracker.containerRows(t.cause, w.level, loc, changes, null, 2);
        }
    }

    // --- around players and rollbacks ---

    private static void touch(Watch w) {
        if (!w.touched) {
            w.touched = true;
            TOUCHED.add(w);
        }
    }

    private static void settle(Watch w) {
        if (w.dirty && !w.ignored && !w.entity.isRemoved()) {
            compare(w, w);
        }
    }

    /** Accounts for everything machines did here so far, so that what follows can be told apart from it. */
    static void settle(ServerLevel level, BlockPos pos) {
        Watch w = find(level, pos);
        if (w != null) {
            if (w.last != null && w.last.length > SMALL) {
                w.dirty = true;
            }
            settle(w);
            touch(w);
        }
    }

    /** Writes what machines did here before a player's own change is logged, to keep events in order. */
    static void flush(ServerLevel level, BlockPos pos) {
        Watch w = find(level, pos);
        if (w != null) {
            write(w);
        }
    }

    /** Takes the current contents as the new starting point wherever a player or a rollback changed something. */
    static void resync() {
        if (TOUCHED.isEmpty()) {
            return;
        }
        busy = true;
        try {
            for (Watch w : TOUCHED) {
                w.touched = false;
                if (!w.ignored && !w.removed && !w.entity.isRemoved()) {
                    w.handler = w.last == null ? Items.of(w.level, w.pos) : w.handler;
                    if (w.handler != null) {
                        refresh(w);
                    }
                }
            }
        }
        catch (RuntimeException e) {
            CoreProtectNeo.warnOnce("reading storage after an action", e);
        }
        finally {
            busy = false;
            TOUCHED.clear();
        }
    }

    private static void refresh(Watch w) {
        if (w.last == null || w.last.length != w.handler.getSlots()) {
            w.last = copy(w.handler);
            return;
        }
        for (int i = 0; i < w.last.length; i++) {
            ItemStack is = w.handler.getStackInSlot(i);
            if (is.getCount() != w.last[i].getCount() || !is.isEmpty() && !same(is, w.last[i])) {
                w.last[i] = is.isEmpty() ? ItemStack.EMPTY : is.copy();
            }
        }
    }

    /** Writes all totals, for lookups and rollbacks that must see everything up to now. */
    public static void flushAll() {
        if (!Tracker.active()) {
            return;
        }
        for (Watch w : QUEUE) {
            if (!w.removed) {
                settle(w);
                write(w);
            }
        }
    }

    public static void tick() {
        now++;
        resync();
        if (QUEUE.isEmpty()) {
            return;
        }
        int interval = Settings.AUTOMATION_INTERVAL.get() * 20;
        long deadline = System.nanoTime() + Settings.AUTOMATION_BUDGET.get() * 1000L;
        // Everyone gets a turn every five seconds or so, as long as the budget allows.
        for (int n = Math.min(QUEUE.size(), QUEUE.size() / LARGE_INTERVAL + 1); n > 0; n--) {
            Watch w = QUEUE.poll();
            if (w.removed) {
                continue;
            }
            if (w.entity.isRemoved()) {
                drop(w); // unloaded
                continue;
            }
            QUEUE.add(w);
            if (w.ignored) {
                continue;
            }
            // Storage that never reports its changes is still caught once per interval.
            if (w.dirty || w.last == null || now - w.checked > interval) {
                compare(w, w);
            }
            if (w.since >= 0 && now - w.since >= interval) {
                write(w);
            }
            if (System.nanoTime() > deadline) {
                break;
            }
        }
    }

    public static void stop() {
        flushAll();
        WATCHED.clear();
        SHARED.clear();
        QUEUE.clear();
        TOUCHED.clear();
    }

    /** @return how many storage blocks are being watched */
    public static int size() {
        return QUEUE.size();
    }
}
