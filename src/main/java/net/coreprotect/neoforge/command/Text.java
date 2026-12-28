package net.coreprotect.neoforge.command;

import java.util.Locale;

import net.coreprotect.language.Phrase;
import net.coreprotect.protocol.Packets.Message;
import net.coreprotect.utility.Color;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;

/** Chat output in the style of the Bukkit edition. */
final class Text {

    private Text() {
    }

    static void send(CommandSourceStack to, String message) {
        if (to.source instanceof GuiSource gui) {
            gui.line(message);
            return;
        }
        to.sendSystemMessage(Component.literal(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + message));
    }

    static void send(CommandSourceStack to, Phrase phrase, String... params) {
        send(to, Phrase.build(phrase, params));
    }

    static void line(CommandSourceStack to, Component line) {
        to.sendSystemMessage(line);
    }

    static void header(CommandSourceStack to, String title) {
        if (to.source instanceof GuiSource) {
            return;
        }
        to.sendSystemMessage(Component.literal(Color.WHITE + "----- " + Color.DARK_AQUA + title + Color.WHITE + " -----"));
    }

    /** Tells the GUI how a rollback or preview ended. Chat needs no such signal. */
    static void state(CommandSourceStack to, Message.State state) {
        if (to.source instanceof GuiSource gui) {
            gui.state(state);
        }
    }

    static String since(long time) {
        double seconds = Math.max(0, System.currentTimeMillis() / 1000.0 - time);
        String amount = seconds < 3600 ? String.format(Locale.ROOT, "%.2f/m", seconds / 60) : seconds < 86400 ? String.format(Locale.ROOT, "%.2f/h", seconds / 3600) : String.format(Locale.ROOT, "%.2f/d", seconds / 86400);
        return Phrase.build(Phrase.LOOKUP_TIME, amount);
    }

    static String shorten(String id) {
        return id.startsWith("minecraft:") ? id.substring(10) : id;
    }
}
