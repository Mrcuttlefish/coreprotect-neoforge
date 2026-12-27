package net.coreprotect.utility;

import java.util.Locale;

/** The one method the shared language code needs; the Bukkit edition's class also depends on Bukkit worlds. */
public final class StringUtils {

    private StringUtils() {
    }

    public static String capitalize(String string, boolean allWords) {
        if (string == null || string.isEmpty()) {
            return string;
        }
        StringBuilder out = new StringBuilder();
        for (String word : string.toLowerCase(Locale.ROOT).split(" ")) {
            boolean raise = out.length() == 0 || (allWords && word.length() >= 3 && !word.equals("and") && !word.equals("the"));
            out.append(out.length() == 0 ? "" : " ").append(raise && !word.isEmpty() ? word.substring(0, 1).toUpperCase(Locale.ROOT) + word.substring(1) : word);
        }
        return out.toString();
    }
}
