package net.coreprotect.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Lengths are limited while reading, so a hostile client cannot make the server allocate much. */
public final class Packets {

    public static final int MAX_QUERY = 512;
    public static final int MAX_ROWS = 1000;

    private Packets() {
    }

    /** The GUI was opened: what may I do here? */
    public record Hello() implements CustomPacketPayload {
        public static final Type<Hello> TYPE = Protocol.type("hello");
        static final StreamCodec<RegistryFriendlyByteBuf, Hello> CODEC = StreamCodec.unit(new Hello());

        @Override
        public Type<Hello> type() {
            return TYPE;
        }
    }

    /**
     * The answer to {@link Hello}. Only tells the GUI which buttons to show; the server checks again on every request.
     *
     * @param nodes      permissions held, without the "coreprotect." prefix
     * @param ships      whether r:#ship works here
     * @param ready      whether the log database is running
     */
    public record Access(Set<String> nodes, int maxRadius, boolean ships, boolean ready) implements CustomPacketPayload {
        public static final Type<Access> TYPE = Protocol.type("access");
        static final StreamCodec<RegistryFriendlyByteBuf, Access> CODEC = StreamCodec.of((b, p) -> {
            b.writeCollection(p.nodes, FriendlyByteBuf::writeUtf);
            b.writeVarInt(p.maxRadius);
            b.writeBoolean(p.ships);
            b.writeBoolean(p.ready);
        }, b -> new Access(new TreeSet<>(b.readList(FriendlyByteBuf::readUtf)), b.readVarInt(), b.readBoolean(), b.readBoolean()));

        @Override
        public Type<Access> type() {
            return TYPE;
        }
    }

    /** A lookup, with the same parameters as /co lookup. */
    public record Search(int request, String query, int page, int size) implements CustomPacketPayload {
        public static final Type<Search> TYPE = Protocol.type("search");
        static final StreamCodec<RegistryFriendlyByteBuf, Search> CODEC = StreamCodec.of((b, p) -> {
            b.writeVarInt(p.request);
            b.writeUtf(p.query, MAX_QUERY);
            b.writeVarInt(p.page);
            b.writeVarInt(p.size);
        }, b -> new Search(b.readVarInt(), b.readUtf(MAX_QUERY), b.readVarInt(), b.readVarInt()));

        @Override
        public Type<Search> type() {
            return TYPE;
        }
    }

    /** The history of one block, like clicking it with /co inspect. */
    public record Inspect(int request, BlockPos pos, int page, int size) implements CustomPacketPayload {
        public static final Type<Inspect> TYPE = Protocol.type("inspect");
        static final StreamCodec<RegistryFriendlyByteBuf, Inspect> CODEC = StreamCodec.of((b, p) -> {
            b.writeVarInt(p.request);
            b.writeBlockPos(p.pos);
            b.writeVarInt(p.page);
            b.writeVarInt(p.size);
        }, b -> new Inspect(b.readVarInt(), b.readBlockPos(), b.readVarInt(), b.readVarInt()));

        @Override
        public Type<Inspect> type() {
            return TYPE;
        }
    }

    /** One of rb, rs, undo, apply, cancel and tp, with the parameters of the /co command of that name. */
    public record Act(String command) implements CustomPacketPayload {
        public static final Type<Act> TYPE = Protocol.type("act");
        static final StreamCodec<RegistryFriendlyByteBuf, Act> CODEC = StreamCodec.of((b, p) -> b.writeUtf(p.command, MAX_QUERY), b -> new Act(b.readUtf(MAX_QUERY)));

        @Override
        public Type<Act> type() {
            return TYPE;
        }
    }

    /** What kind of event a row is. */
    public enum Kind {
        BLOCK, CONTAINER, ITEM, ENTITY, CHAT, COMMAND, SIGN, SESSION
    }

    /**
     * One logged event.
     *
     * @param action  0 removed, 1 added, 2 and 3 the same by machines (for blocks: 2 used), 3 to 5 killed, spawned, edited (entities), 6 edited, 7 and 8 contraption
     * @param source  the machine or entity that did it for the user, or ""
     * @param type    id of the block, item or entity, or ""
     * @param detail  block state, or the message
     * @param world   the server's number for the place, for tp
     * @param real    where the block is now in {@code dimension}, a ship's plot included, or null when it has no place there at the moment
     * @param ship    name of the ship it is on, or ""
     */
    public record Entry(long id, int time, String user, String source, Kind kind, int action, String type, int amount, String detail, boolean undone, int world, BlockPos pos, String dimension, BlockPos real, String ship) {
        static void write(FriendlyByteBuf b, Entry e) {
            b.writeVarLong(e.id);
            b.writeInt(e.time);
            b.writeUtf(e.user);
            b.writeUtf(e.source);
            b.writeEnum(e.kind);
            b.writeVarInt(e.action);
            b.writeUtf(e.type);
            b.writeVarInt(e.amount);
            b.writeUtf(e.detail);
            b.writeBoolean(e.undone);
            b.writeVarInt(e.world);
            b.writeInt(e.pos.getX());
            b.writeInt(e.pos.getY());
            b.writeInt(e.pos.getZ());
            b.writeUtf(e.dimension);
            b.writeNullable(e.real, (o, p) -> {
                o.writeInt(p.getX());
                o.writeInt(p.getY());
                o.writeInt(p.getZ());
            });
            b.writeUtf(e.ship);
        }

        static Entry read(FriendlyByteBuf b) {
            return new Entry(b.readVarLong(), b.readInt(), b.readUtf(), b.readUtf(), b.readEnum(Kind.class), b.readVarInt(), b.readUtf(), b.readVarInt(), b.readUtf(), b.readBoolean(), b.readVarInt(),
                    new BlockPos(b.readInt(), b.readInt(), b.readInt()), b.readUtf(), b.readNullable(i -> new BlockPos(i.readInt(), i.readInt(), i.readInt())), b.readUtf());
        }
    }

    /**
     * @param error  why there are no rows, or ""
     * @param pinned the query as it was understood, with "the ship I look at" replaced by that ship
     * @param now    the server's clock in seconds
     */
    public record Results(int request, String error, String pinned, long total, int page, int now, List<Entry> rows) implements CustomPacketPayload {
        public static final Type<Results> TYPE = Protocol.type("results");
        static final StreamCodec<RegistryFriendlyByteBuf, Results> CODEC = StreamCodec.of((b, p) -> {
            b.writeVarInt(p.request);
            b.writeUtf(p.error);
            b.writeUtf(p.pinned);
            b.writeVarLong(p.total);
            b.writeVarInt(p.page);
            b.writeInt(p.now);
            b.writeCollection(p.rows, Entry::write);
        }, b -> new Results(b.readVarInt(), b.readUtf(), b.readUtf(), b.readVarLong(), b.readVarInt(), b.readInt(), b.readCollection(ArrayList::new, Entry::read)));

        @Override
        public Type<Results> type() {
            return TYPE;
        }
    }

    /** Output of an {@link Act}, line by line. */
    public record Message(State state, String text) implements CustomPacketPayload {
        public enum State {
            /** Just a line of text. */
            LINE,
            /** A preview is showing and waits for apply or cancel. */
            PREVIEW,
            /** The world changed; results on screen are out of date. */
            CHANGED,
            /** Over, without the world having changed. */
            STOPPED
        }

        public static final Type<Message> TYPE = Protocol.type("message");
        static final StreamCodec<RegistryFriendlyByteBuf, Message> CODEC = StreamCodec.of((b, p) -> {
            b.writeEnum(p.state);
            b.writeUtf(p.text);
        }, b -> new Message(b.readEnum(State.class), b.readUtf()));

        @Override
        public Type<Message> type() {
            return TYPE;
        }
    }
}
