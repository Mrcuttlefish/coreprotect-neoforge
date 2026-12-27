package net.coreprotect.neoforge;

/** Minimal stand-in for Bukkit's ChatColor, used by the classes shared with the Bukkit edition. */
public enum ChatColor {
    BLACK('0'), DARK_BLUE('1'), DARK_GREEN('2'), DARK_AQUA('3'), DARK_RED('4'), DARK_PURPLE('5'), GOLD('6'), GRAY('7'),
    DARK_GRAY('8'), BLUE('9'), GREEN('a'), AQUA('b'), RED('c'), LIGHT_PURPLE('d'), YELLOW('e'), WHITE('f'),
    MAGIC('k'), BOLD('l'), STRIKETHROUGH('m'), UNDERLINE('n'), ITALIC('o'), RESET('r');

    public static final char COLOR_CHAR = '\u00A7';
    private final String text;

    ChatColor(char code) {
        this.text = new String(new char[] { COLOR_CHAR, code });
    }

    @Override
    public String toString() {
        return text;
    }

    public static String stripColor(String input) {
        return input == null ? null : input.replaceAll("(?i)" + COLOR_CHAR + "[0-9A-FK-ORX]", "");
    }

    public static String translateAlternateColorCodes(char alt, String text) {
        char[] chars = text.toCharArray();
        for (int i = 0; i < chars.length - 1; i++) {
            if (chars[i] == alt && "0123456789AaBbCcDdEeFfKkLlMmNnOoRrXx".indexOf(chars[i + 1]) >= 0) {
                chars[i] = COLOR_CHAR;
                chars[i + 1] = Character.toLowerCase(chars[i + 1]);
            }
        }
        return new String(chars);
    }
}
