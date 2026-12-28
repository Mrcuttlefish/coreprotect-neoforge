package net.coreprotect.client;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import net.coreprotect.protocol.Packets;
import net.coreprotect.protocol.Packets.Entry;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;

/** Search fields at the top, results in the middle, things to do with them at the bottom. */
final class LogScreen extends Screen {

    private static final int GAP = 4;

    private Rows list;
    private Button search;
    private Button previous;
    private Button next;
    private Button show;
    private Button teleport;
    private Button onlyUser;
    private Button onlyType;
    private Button preview;
    private Button rollback;
    private Button restore;
    private Button undo;
    private Button apply;
    private Button cancel;
    private int listTop;
    private int listBottom;
    private List<Entry> listed;

    LogScreen() {
        super(CoreProtectClient.text("title"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void added() {
        Session.send(new Packets.Hello());
    }

    void rebuild() {
        rebuildWidgets();
    }

    private static Component t(String key, Object... args) {
        return CoreProtectClient.text(key, args);
    }

    private boolean usable() {
        return Session.supported() && Session.access != null && Session.access.ready() && (Session.may("lookup") || Session.may("inspect"));
    }

    private Component unusable() {
        return !Session.supported() ? t("unsupported") : Session.access == null ? t("connecting") : !Session.access.ready() ? t("not_ready") : t("no_permission");
    }

    @Override
    protected void init() {
        list = null;
        listed = null;
        if (!usable()) {
            addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose()).bounds(width / 2 - 50, height / 2 + 24, 100, 20).build());
            return;
        }
        int w = Math.min(width - 2 * GAP, 560);
        int left = (width - w) / 2;
        int y = GAP;
        if (Session.may("lookup")) {
            // Fields share the width 5:3:3:5 next to the search button.
            int unit = (w - 50 - 4 * GAP) / 16;
            int x = left;
            x = field(x, y, unit * 5, "user", Session.user, v -> Session.user = v);
            x = field(x, y, unit * 3, "time", Session.time, v -> Session.time = v);
            x = field(x, y, unit * 3, "radius", Session.radius, v -> Session.radius = v);
            x = field(x, y, left + w - 50 - GAP - x, "type", Session.type, v -> Session.type = v);
            search = addRenderableWidget(Button.builder(t("search"), b -> search()).bounds(left + w - 50, y + 10, 50, 18).build());
            y += 32;
            x = left;
            for (Filter f : Filter.values()) {
                if (!f.allowed()) {
                    continue;
                }
                int fw = font.width(f.label()) + 8;
                if (x + fw > left + w) {
                    x = left;
                    y += 15;
                }
                addRenderableWidget(new Chip(x, y, fw, f));
                x += fw + 2;
            }
            y += 17;
        }
        listTop = y + 12;
        listBottom = height - 2 * 22 - 24;
        list = addRenderableWidget(new Rows(minecraft, w, listBottom - listTop, listTop, left));

        int by = height - 44;
        int half = (w - 3 * GAP) / 4;
        show = button(left, by, half, "show", b -> {
            if (Highlights.active()) {
                Highlights.clear();
                refresh();
            }
            else {
                Session.showInWorld();
                onClose();
            }
        });
        teleport = button(left + half + GAP, by, half, "teleport", b -> {
            Entry e = selected();
            if (e != null) {
                Session.act("tp " + e.world() + " " + e.pos().getX() + " " + e.pos().getY() + " " + e.pos().getZ());
                onClose();
            }
        });
        onlyUser = button(left + 2 * (half + GAP), by, half, "only_user", b -> {
            Session.user = selected().user();
            again();
        });
        onlyType = button(left + 3 * (half + GAP), by, half, "only_type", b -> {
            Session.type = selected().type();
            again();
        });
        by += 22;
        preview = button(left, by, half, "preview", b -> run("rb", " #preview"));
        rollback = button(left + half + GAP, by, half, "rollback", b -> confirm("rb"));
        restore = button(left + 2 * (half + GAP), by, half, "restore", b -> confirm("rs"));
        undo = button(left + 3 * (half + GAP), by, half, "undo", b -> ask(t("undo.title"), t("undo.text"), "undo"));
        apply = button(left, by, 2 * half + GAP, "apply", b -> act("apply"));
        cancel = button(left + 2 * (half + GAP), by, 2 * half + GAP, "cancel", b -> act("cancel"));

        previous = addRenderableWidget(Button.builder(Component.literal("<"), b -> Session.turn(Session.page - 1)).bounds(left + w - 34, listTop - 13, 16, 12).build());
        next = addRenderableWidget(Button.builder(Component.literal(">"), b -> Session.turn(Session.page + 1)).bounds(left + w - 16, listTop - 13, 16, 12).build());
        refresh();
    }

    private int field(int x, int y, int w, String key, String value, Consumer<String> set) {
        EditBox box = new EditBox(font, x, y + 10, w, 18, t("field." + key));
        box.setMaxLength(100);
        box.setValue(value);
        box.setHint(t("field." + key + ".hint").copy().withStyle(ChatFormatting.DARK_GRAY));
        box.setTooltip(Tooltip.create(t("field." + key + ".tip")));
        box.setResponder(set);
        addRenderableWidget(box);
        addRenderableOnly((g, mx, my, p) -> g.drawString(font, t("field." + key), x + 1, y, 0xAAAAAA));
        return x + w + GAP;
    }

    private Button button(int x, int y, int w, String key, Button.OnPress press) {
        return addRenderableWidget(Button.builder(t("button." + key), press).bounds(x, y, w, 20).build());
    }

    private Entry selected() {
        Row r = list == null ? null : list.getSelected();
        return r == null ? null : r.entry;
    }

    private void search() {
        Session.search();
        refresh();
    }

    /** After one of the "only this" buttons: the fields changed, so show them and search. */
    private void again() {
        Session.search();
        rebuildWidgets();
    }

    private void act(String command) {
        Session.act(command);
        refresh();
    }

    private void run(String command, String extra) {
        act(command + " " + Session.query + extra);
    }

    private void confirm(String command) {
        MutableComponent text = t(command + ".text", Component.literal(String.format("%,d", Session.total))).copy();
        text.append("\n\n").append(Component.literal("/co " + command + " " + Session.query).withStyle(ChatFormatting.GRAY));
        ask(t(command + ".title"), text, command + " " + Session.query);
    }

    private void ask(Component title, Component text, String command) {
        Minecraft mc = minecraft;
        mc.setScreen(new ConfirmScreen(yes -> {
            if (yes) {
                Session.act(command);
            }
            mc.setScreen(this);
        }, title, text) {
            @Override
            public boolean isPauseScreen() {
                return false;
            }
        });
    }

    /** Brings the list and the buttons in line with {@link Session}. */
    void refresh() {
        if (list == null) {
            return;
        }
        if (listed != Session.rows) {
            listed = Session.rows;
            list.fill(listed);
        }
        boolean lookup = Session.may("lookup");
        long pages = pages();
        previous.visible = next.visible = pages > 1;
        previous.active = !Session.loading && Session.page > 1;
        next.active = !Session.loading && Session.page < pages;
        Entry e = selected();
        show.setMessage(t(Highlights.active() ? "button.hide" : "button.show"));
        enable(show, Highlights.active() || (!Session.rows.isEmpty() && !Session.loading), "show");
        teleport.visible = Session.may("teleport");
        enable(teleport, e != null, "select");
        onlyUser.visible = onlyType.visible = lookup;
        enable(onlyUser, e != null, "select");
        enable(onlyType, e != null && !e.type().isEmpty(), "select");

        String problem = Session.busy ? "rollback.busy" : Session.rollbackProblem();
        boolean canRollback = lookup && Session.may("rollback");
        boolean canRestore = lookup && Session.may("restore");
        preview.visible = rollback.visible = canRollback && !Session.previewing;
        restore.visible = canRestore && !Session.previewing;
        undo.visible = (Session.may("rollback") || Session.may("restore")) && !Session.previewing;
        apply.visible = cancel.visible = Session.previewing;
        enable(preview, problem == null, problem);
        enable(rollback, problem == null, problem);
        enable(restore, problem == null, problem);
        enable(undo, !Session.busy, "rollback.busy");
        apply.active = cancel.active = !Session.busy;
    }

    private static void enable(Button b, boolean on, String why) {
        b.active = on;
        b.setTooltip(on || why == null ? null : Tooltip.create(t("why." + why)));
    }

    private static long pages() {
        return Math.max(1, (Session.total + Session.PAGE - 1) / Session.PAGE);
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if ((key == 257 || key == 335) && getFocused() instanceof EditBox && search != null) { // Enter
            search();
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        super.render(g, mouseX, mouseY, partial);
        if (list == null) {
            int y = height / 2 - 10;
            for (FormattedCharSequence line : font.split(unusable(), Math.min(width - 20, 300))) {
                g.drawCenteredString(font, line, width / 2, y, 0xFFFFFF);
                y += 10;
            }
            return;
        }
        int left = list.getX();
        g.drawString(font, status(), left + 1, listTop - 11, Session.error.isEmpty() ? 0xFFFFFF : 0xFF7777);
        if (!Session.loading && Session.rows.isEmpty()) {
            Component middle = !Session.error.isEmpty() ? Component.empty() : Session.searched ? t("nothing") : t(Session.may("lookup") ? "start" : "start_inspect", CoreProtectClient.INSPECT.getTranslatedKeyMessage());
            int y = (listTop + listBottom) / 2 - 8;
            for (FormattedCharSequence line : font.split(middle, list.getWidth() - 20)) {
                g.drawCenteredString(font, line, width / 2, y, 0xAAAAAA);
                y += 10;
            }
        }
        String said = Session.busy && Session.messages.isEmpty() ? t("working").getString() : Session.messages.stream().filter(m -> !m.isBlank()).skip(Math.max(0, Session.messages.stream().filter(m -> !m.isBlank()).count() - 3)).collect(Collectors.joining("  "));
        int y = listBottom + 2;
        List<FormattedCharSequence> lines = font.split(Component.literal(said), list.getWidth());
        for (FormattedCharSequence line : lines.subList(Math.max(0, lines.size() - 2), lines.size())) {
            g.drawString(font, line, left + 1, y, 0xDDDDDD);
            y += 10;
        }
        Row hovered = list.hovered(mouseX, mouseY);
        if (hovered != null) {
            List<FormattedCharSequence> tip = new ArrayList<>();
            Describe.details(hovered.entry, Session.now).forEach(c -> tip.addAll(font.split(c, Math.min(260, width - 30))));
            g.renderTooltip(font, tip, mouseX, mouseY);
        }
    }

    private Component status() {
        if (!Session.error.isEmpty()) {
            return Component.literal(Session.error);
        }
        if (Session.loading) {
            return t("searching");
        }
        if (!Session.searched) {
            return title;
        }
        MutableComponent s = Session.inspected != null ? t("status.inspect", Session.total).copy() : t("status.found", String.format("%,d", Session.total)).copy();
        return pages() > 1 ? s.append(t("status.page", Session.page, pages())) : s;
    }

    /** A small on/off button for one kind of event. */
    private final class Chip extends net.minecraft.client.gui.components.AbstractButton {
        private final Filter filter;

        Chip(int x, int y, int w, Filter filter) {
            super(x, y, w, 13, filter.label());
            this.filter = filter;
            setTooltip(Tooltip.create(filter.tooltip()));
        }

        @Override
        public void onPress() {
            if (!Session.filters.remove(filter)) {
                Session.filters.add(filter);
            }
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partial) {
            boolean on = Session.filters.contains(filter);
            g.fill(getX(), getY(), getX() + width, getY() + height, on ? 0xFF2E6F9E : 0xA0202020);
            g.renderOutline(getX(), getY(), width, height, isHoveredOrFocused() ? 0xFFFFFFFF : on ? 0xFF7FC4F5 : 0xFF606060);
            g.drawCenteredString(font, getMessage(), getX() + width / 2, getY() + 3, on ? 0xFFFFFF : 0xBBBBBB);
        }

        @Override
        protected void updateWidgetNarration(net.minecraft.client.gui.narration.NarrationElementOutput out) {
            defaultButtonNarrationText(out);
            out.add(net.minecraft.client.gui.narration.NarratedElementType.HINT, t(Session.filters.contains(filter) ? "chip.on" : "chip.off"));
        }
    }

    private final class Rows extends ObjectSelectionList<Row> {

        Rows(Minecraft mc, int w, int h, int y, int x) {
            super(mc, w, h, y, 22);
            setX(x);
        }

        void fill(List<Packets.Entry> entries) {
            clearEntries();
            for (Packets.Entry e : entries) {
                addEntry(new Row(e));
            }
            setSelected(null);
            setScrollAmount(0);
        }

        Row hovered(int mx, int my) {
            return isMouseOver(mx, my) && mx < getScrollbarPosition() ? getEntryAtPosition(mx, my) : null;
        }

        @Override
        public int getRowWidth() {
            return width - 10;
        }

        @Override
        public int getRowLeft() {
            return getX() + 2;
        }

        @Override
        protected int getScrollbarPosition() {
            return getX() + width - 6;
        }

        @Override
        public void setSelected(Row row) {
            super.setSelected(row);
            if (list == this) {
                LogScreen.this.refresh();
            }
        }
    }

    private final class Row extends ObjectSelectionList.Entry<Row> {
        private final Packets.Entry entry;
        private final net.minecraft.world.item.ItemStack icon;
        private final Component sentence;
        private final Component below;

        Row(Packets.Entry entry) {
            this.entry = entry;
            this.icon = Describe.icon(entry);
            this.sentence = Describe.sentence(entry);
            this.below = Describe.ago(entry, Session.now).copy().append("  ·  ").append(Describe.place(entry));
        }

        @Override
        public Component getNarration() {
            return sentence.copy().append(", ").append(below);
        }

        @Override
        public void render(GuiGraphics g, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partial) {
            g.fill(left, top, left + 2, top + height, 0xFF000000 | Describe.color(entry));
            g.renderFakeItem(icon, left + 5, top + 1);
            line(g, sentence, left + 26, top, width - 30, 0xFFFFFF);
            line(g, below, left + 26, top + 10, width - 30, 0x999999);
        }

        private void line(GuiGraphics g, Component c, int x, int y, int max, int color) {
            if (font.width(c) <= max) {
                g.drawString(font, c, x, y, color);
                return;
            }
            FormattedCharSequence cut = net.minecraft.locale.Language.getInstance().getVisualOrder(net.minecraft.network.chat.FormattedText.composite(font.substrByWidth(c, max - 6), Component.literal("…")));
            g.drawString(font, cut, x, y, color);
        }
    }
}
