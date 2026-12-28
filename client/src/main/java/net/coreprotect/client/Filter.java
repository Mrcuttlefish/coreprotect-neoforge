package net.coreprotect.client;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import net.minecraft.network.chat.Component;

/** The buttons that pick kinds of events, each with the permissions it takes. */
enum Filter {
    BLOCKS("block", "block"), STORAGE("container", "container"), MACHINES("automation", "container"), USED("click", "click"), ENTITIES("entity", "kill", "spawn"),
    ITEMS("item,curio", "item"), INVENTORY("inventory", "inventory", "container", "item"), LOGINS("session", "session"), CHAT("chat", "chat"), COMMANDS("command", "command"), SIGNS("sign", "sign");

    private final String action;
    private final List<String> nodes;

    Filter(String action, String... nodes) {
        this.action = action;
        this.nodes = Arrays.stream(nodes).map(n -> "lookup." + n).toList();
    }

    boolean allowed() {
        return Session.may("lookup") && (this == ENTITIES ? nodes.stream().anyMatch(Session::may) : nodes.stream().allMatch(Session::may));
    }

    Component label() {
        return CoreProtectClient.text("filter." + name().toLowerCase(Locale.ROOT));
    }

    Component tooltip() {
        return CoreProtectClient.text("filter." + name().toLowerCase(Locale.ROOT) + ".tip");
    }

    private String action() {
        if (this != ENTITIES || nodes.stream().allMatch(Session::may)) {
            return action;
        }
        return Session.may("lookup.kill") ? "kill" : "spawn";
    }

    /** @return the value for a:, empty for the server's default */
    static String actions(Collection<Filter> chosen) {
        return chosen.stream().sorted().map(Filter::action).collect(Collectors.joining(","));
    }
}
