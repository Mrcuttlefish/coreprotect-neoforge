package net.coreprotect.neoforge.track;

/**
 * Who is behind a change.
 *
 * @param user   player name, or a "#source" pseudo-user when no player is known
 * @param uuid   the player's id, null for pseudo-users
 * @param source what did it on the player's behalf (a machine, TNT, a contraption), null when done by hand
 * @param kind   where the change came from
 */
public record Cause(String user, String uuid, String source, Kind kind) {

    public enum Kind {
        PLAYER, COMMAND, ENTITY, MACHINE, TICK, FLUID, UNKNOWN
    }

    /** @return whether a real player is behind this, directly or through something they own */
    public boolean owned() {
        return uuid != null;
    }

    static String pseudo(String id) {
        return "#" + (id.startsWith("minecraft:") ? id.substring(10) : id);
    }
}
