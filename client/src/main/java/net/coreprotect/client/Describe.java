package net.coreprotect.client;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import net.coreprotect.protocol.Packets.Entry;
import net.coreprotect.protocol.Packets.Kind;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.ItemLike;

/** Turns log entries into words, icons and colours. */
final class Describe {

    static final int ADDED = 0x55FF55;
    static final int REMOVED = 0xFF5555;
    static final int CHANGED = 0xFFD155;
    static final int OTHER = 0x6FB7FF;

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private Describe() {
    }

    static int color(Entry e) {
        return switch (e.kind()) {
            case BLOCK -> e.action() == 0 ? REMOVED : e.action() == 1 ? ADDED : e.action() == 6 ? CHANGED : OTHER;
            case CONTAINER -> (e.action() & 1) == 0 ? REMOVED : ADDED;
            case ITEM -> e.action() == 1 || e.action() == 4 ? ADDED : REMOVED;
            case ENTITY -> e.action() == 3 ? REMOVED : e.action() == 4 ? ADDED : CHANGED;
            default -> OTHER;
        };
    }

    static ItemStack icon(Entry e) {
        ItemLike fallback = switch (e.kind()) {
            case CHAT -> Items.WRITABLE_BOOK;
            case COMMAND -> Items.COMMAND_BLOCK;
            case SIGN -> Items.OAK_SIGN;
            case SESSION -> Items.OAK_DOOR;
            case ENTITY -> Items.EGG;
            default -> Items.PAPER;
        };
        ResourceLocation id = ResourceLocation.tryParse(e.type());
        if (e.type().isEmpty() || id == null) {
            return new ItemStack(fallback);
        }
        if (e.kind() == Kind.ENTITY) {
            SpawnEggItem egg = BuiltInRegistries.ENTITY_TYPE.getOptional(id).map(SpawnEggItem::byId).orElse(null);
            return new ItemStack(egg == null ? fallback : egg);
        }
        ItemStack item = e.kind() == Kind.BLOCK ? BuiltInRegistries.BLOCK.getOptional(id).map(ItemStack::new).orElse(ItemStack.EMPTY) : BuiltInRegistries.ITEM.getOptional(id).map(ItemStack::new).orElse(ItemStack.EMPTY);
        return item.isEmpty() ? new ItemStack(fallback) : item;
    }

    static Component name(Entry e) {
        ResourceLocation id = ResourceLocation.tryParse(e.type());
        Component name = id == null ? null : switch (e.kind()) {
            case BLOCK -> BuiltInRegistries.BLOCK.getOptional(id).<Component>map(b -> b.getName()).orElse(null);
            case ENTITY -> BuiltInRegistries.ENTITY_TYPE.getOptional(id).map(t -> t.getDescription()).orElse(null);
            default -> BuiltInRegistries.ITEM.getOptional(id).map(i -> i.getDescription()).orElse(null);
        };
        return name == null ? Component.literal(e.type()) : name;
    }

    private static String verb(Entry e) {
        return switch (e.kind()) {
            case BLOCK -> switch (e.action()) {
                case 0 -> "broke";
                case 1 -> "placed";
                case 6 -> "edited";
                case 7 -> "assembled";
                case 8 -> "disassembled";
                default -> "used";
            };
            case CONTAINER -> (e.action() & 1) == 0 ? "took" : "stored";
            case ITEM -> switch (e.action()) {
                case 1 -> "picked_up";
                case 4 -> "put_on";
                case 5 -> "took_off";
                default -> "dropped";
            };
            case ENTITY -> e.action() == 3 ? "killed" : e.action() == 4 ? "spawned" : "edited";
            case SESSION -> e.action() == 1 ? "joined" : "left";
            case CHAT -> "said";
            case COMMAND -> "ran";
            case SIGN -> "wrote";
        };
    }

    static MutableComponent sentence(Entry e) {
        MutableComponent who = Component.literal(e.user());
        if (!e.source().isEmpty()) {
            who.append(Component.literal(" (" + shorten(e.source()) + ")").withStyle(ChatFormatting.GRAY));
        }
        Component what = switch (e.kind()) {
            case CHAT, COMMAND, SIGN -> Component.literal(e.detail());
            case BLOCK -> e.action() >= 7 ? Component.literal(String.valueOf(e.amount())) : name(e);
            case CONTAINER, ITEM -> Component.literal(e.amount() + "× ").append(name(e));
            default -> name(e);
        };
        return CoreProtectClient.text("did." + verb(e), who, what.copy().withStyle(s -> s.withColor(color(e)))).withStyle(e.undone() ? ChatFormatting.STRIKETHROUGH : ChatFormatting.RESET);
    }

    static Component ago(Entry e, int now) {
        long s = Math.max(0, now - e.time());
        return s < 60 ? CoreProtectClient.text("ago.s", s) : s < 3600 ? CoreProtectClient.text("ago.m", s / 60) : s < 86400 ? CoreProtectClient.text("ago.h", s / 3600, s % 3600 / 60) : CoreProtectClient.text("ago.d", s / 86400, s % 86400 / 3600);
    }

    static MutableComponent place(Entry e) {
        String at = e.pos().getX() + " " + e.pos().getY() + " " + e.pos().getZ();
        return e.ship().isEmpty() ? CoreProtectClient.text("at", at, shorten(e.dimension())) : CoreProtectClient.text("at_ship", at, e.ship());
    }

    static List<Component> details(Entry e, int now) {
        List<Component> out = new ArrayList<>();
        out.add(sentence(e));
        out.add(Component.literal(DATE.format(Instant.ofEpochSecond(e.time())) + "  ").append(ago(e, now)).withStyle(ChatFormatting.GRAY));
        out.add(place(e).withStyle(ChatFormatting.GRAY));
        if (e.kind() == Kind.BLOCK && !e.detail().isEmpty()) {
            out.add(Component.literal(e.detail()).withStyle(ChatFormatting.DARK_GRAY));
        }
        else if (!e.type().isEmpty()) {
            out.add(Component.literal(e.type()).withStyle(ChatFormatting.DARK_GRAY));
        }
        if (e.undone()) {
            out.add(CoreProtectClient.text("undone").withStyle(ChatFormatting.YELLOW));
        }
        return out;
    }

    static String shorten(String id) {
        return id.startsWith("minecraft:") ? id.substring(10) : id;
    }
}
