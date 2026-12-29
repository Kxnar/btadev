package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import net.minecraft.client.gui.Screen;
import net.minecraft.client.gui.chat.ScreenChat;
import net.minecraft.client.gui.container.ScreenContainerAbstract;
import net.minecraft.client.option.enums.DescriptionPromptEnum;
import net.minecraft.core.lang.I18n;
import net.minecraft.core.player.inventory.slot.Slot;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

final class Screens {
    private static long revision;
    private static Screen previous;
    private static JsonObject previousTree;
    private static int mx, my;

    static String name() {
        return mc.currentScreen == null ? "none" : mc.currentScreen.getClass().getSimpleName();
    }

    static JsonObject describe() {
        var s = mc.currentScreen;
        if (s == null) return json("class", "none");
        var result = json("class", s.getClass().getName(), "title", name());
        if (s instanceof ScreenContainerAbstract gui && !gui.inventorySlots.slots.isEmpty()) {
            var container = gui.inventorySlots.slots.get(0).getContainer();
            String key = container.getNameTranslationKey();
            if (key != null) result.addProperty("title", I18n.getInstance().translateKey(key));
            String type = gui.inventorySlots.getClass().getName();
            result.addProperty("menu_class", type);
            if (s instanceof net.minecraft.client.gui.container.ScreenContainer
                    && container.getContainerSize() % 9 == 0)
                type = "minecraft:generic_9x" + container.getContainerSize() / 9;
            result.addProperty("type", type);
        }
        return result;
    }

    static boolean matches(String wanted) {
        if (wanted.equals(name())) return true;
        var screen = describe();
        for (var field : screen.entrySet()) if (wanted.equals(field.getValue().getAsString())) return true;
        if (screen.has("type") && screen.get("type").getAsString().equals("minecraft:" + wanted)) return true;
        return wanted.equals("container") && mc.currentScreen instanceof ScreenContainerAbstract;
    }

    private static String section(Slot slot) {
        if (slot.getContainer() != mc.thePlayer.inventory) return "container";
        for (int i = 0; i < 36; i++) if (slot.isAt(mc.thePlayer.inventory, i)) return i < 9 ? "hotbar" : "inventory";
        return "equipment";
    }

    static JsonObject tree() {
        Screen s = mc.currentScreen;
        var out =
                json("screen", describe(), "screen_name", name(), "class", s == null ? null : s.getClass().getName(),
                        "width", mc.resolution.getScaledWidthScreenCoords(),
                        "height", mc.resolution.getScaledHeightScreenCoords(), "gui_scale", mc.resolution.getScale());
        var widgets = new JsonArray();
        var slots = new JsonArray();
        if (s != null) {
            out.addProperty("width", s.width);
            out.addProperty("height", s.height);
            out.addProperty("paused", s.isPauseScreen());
            out.addProperty("pauses_game", s.isPauseScreen());
            for (var b : s.buttons)
                if (b.visible)
                    widgets.add(json("id", b.id, "label", b.displayString, "class", b.getClass().getSimpleName(),
                            "text", b.displayString, "active", b.enabled,
                            "bounds", new int[] {b.xPosition, b.yPosition, b.width, b.height}));
            if (s instanceof ScreenChat chat) out.addProperty("text", chat.getText());
            if (s instanceof ScreenContainerAbstract gui) {
                int left = (s.width - gui.xSize) / 2, top = (s.height - gui.ySize) / 2;
                for (Slot slot : gui.inventorySlots.slots)
                    slots.add(json("id", slots.size(), "section", section(slot), "active", !slot.isLocked(),
                            "item", Reads.item(slot.getItemStack()),
                            "bounds", new int[] {left + slot.x, top + slot.y, 16, 16}));
                out.add("carried", Reads.item(mc.thePlayer.inventory.getHeldItemStack()));
            }
        }
        out.add("widgets", widgets);
        out.add("slots", slots);
        Parts.add(out, s);
        if (previous != s || !out.equals(previousTree)) {
            previous = s;
            previousTree = out.deepCopy();
            revision++;
        }
        if (s != null) out.add("pointer", GSON.toJsonTree(new int[] {mx, my}));
        if (s instanceof ScreenContainerAbstract gui) {
            Slot hovered = gui.getSlotAtPosition(mx, my);
            out.add("hovered_slot", hovered == null ? JsonNull.INSTANCE : new JsonPrimitive(hovered.index));
        }
        out.addProperty("revision", revision);
        return out;
    }

    static void verify(Args a) {
        long expected = a.revision();
        if (a.element("revision").getAsDouble() != expected) throw Failure.badRequest("revision must be a whole number");
        if (expected != tree().get("revision").getAsLong())
            throw new Failure("stale_screen", "the screen changed. Read tree again");
    }

    static Slot slot(Args a) {
        verify(a);
        if (!(mc.currentScreen instanceof ScreenContainerAbstract gui)) throw Failure.badRequest("no open container");
        return gui.inventorySlots.slots.get(a.integer("slot", 0, gui.inventorySlots.slots.size() - 1));
    }

    static JsonObject tooltip() {
        var out = json("revision", tree().get("revision"), "frame", frames, "tooltip", null, "text", "");
        if (mc.currentScreen instanceof ScreenContainerAbstract gui && mc.thePlayer.inventory.getHeldItemStack() == null) {
            var slot = gui.getSlotAtPosition(mx, my);
            if (slot != null && slot.hasItem()) {
                var stack = slot.getItemStack();
                String text = gui.tooltipElement.getTooltipText(stack, DescriptionPromptEnum.showDescription(), slot);
                if (text != null && !text.isEmpty()) {
                    out.addProperty("text", text);
                    out.add("tooltip", GSON.toJsonTree(text.replaceAll("§.", "").lines().toList()));
                    out.add("item", Reads.item(stack));
                }
            }
        }
        return out;
    }

    private static double[] point(Args a, boolean end) {
        String prefix = end ? "to_" : "";
        if (a.has(prefix + "xy")) return a.numbers(prefix + "xy", 2, 0, 65535);
        if (!end && a.has("part")) return Parts.centre(mc.currentScreen, a.string("part"));
        boolean slot = a.has(prefix + "slot");
        int id = a.integer(slot ? prefix + "slot" : "widget", Integer.MIN_VALUE, Integer.MAX_VALUE);
        for (var value : tree().getAsJsonArray(slot ? "slots" : "widgets")) {
            var element = value.getAsJsonObject();
            if (id != element.get("id").getAsInt()) continue;
            if (element.has("active") && !element.get("active").getAsBoolean())
                throw new Failure("inactive", "disabled button or locked slot");
            var b = element.getAsJsonArray("bounds");
            return new double[] {
                b.get(0).getAsInt() + b.get(2).getAsInt() / 2.,
                b.get(1).getAsInt() + b.get(3).getAsInt() / 2.
            };
        }
        throw new Failure("not_found", "no such slot or widget");
    }

    private static void hover(Screen s, double[] xy) {
        mx = (int) xy[0];
        my = (int) xy[1];
        Mouse.setCursorPosition(
                mx * mc.gameWindow.getWidthPixels() / s.width,
                (s.height - 1 - my) * mc.gameWindow.getHeightPixels() / s.height);
    }

    private static double[] checked(Screen s, Args a, boolean end) {
        double[] xy = point(a, end);
        if (xy[0] < 0 || xy[1] < 0 || xy[0] >= s.width || xy[1] >= s.height)
            throw Failure.badRequest("outside screen bounds");
        return xy;
    }

    static void act(Args a, String action, Runnable modifiers, JsonObject out) {
        var s = mc.currentScreen;
        if (action.equals("close")) {
            if (s != null) mc.thePlayer.closeScreen();
            return;
        }
        boolean aimed = a.has("slot") || a.has("widget") || a.has("xy") || a.has("part");
        boolean scroll = action.equals("scroll");
        double amount = scroll ? a.number("amount", -100, 100) : 0;
        if (scroll && s == null && !aimed && !a.has("revision")) {
            modifiers.run();
            Actions.scroll(amount);
            return;
        }
        if (s == null) throw new Failure("no_screen", "open a screen first");
        if (action.equals("type")) {
            String text = a.string("text");
            if (s instanceof ScreenChat chat) chat.setText((a.flag("replace", false) ? "" : chat.getText()) + text);
            else {
                if (a.flag("replace", false)) for (int i = 0; i < 256; i++) s.keyPressed('\0', Keyboard.KEY_BACK, mx, my);
                for (char ch : text.toCharArray()) s.keyPressed(ch, 0, mx, my);
            }
            return;
        }
        verify(a);
        int button = switch (a.string("button", "left")) {
            case "left" -> 0;
            case "right" -> 1;
            case "middle" -> 2;
            default -> throw Failure.badRequest("invalid button");
        };
        boolean twice = a.flag("double", false);
        var dest = action.equals("drag") ? checked(s, a, true) : null;
        var from = !scroll || aimed ? checked(s, a, false) : null;
        boolean pickup = dest != null && s instanceof ScreenContainerAbstract gui
                && mc.thePlayer.inventory.getHeldItemStack() == null
                && gui.getSlotAtPosition((int) from[0], (int) from[1]) != null
                && gui.getSlotAtPosition((int) dest[0], (int) dest[1]) != null;
        modifiers.run();
        if (from != null) {
            hover(s, from);
            out.add("at", GSON.toJsonTree(dest == null ? from : dest));
        }
        if (action.equals("hover")) return;
        if (scroll) {
            Actions.scroll(amount);
            return;
        }
        for (int n = 0; n < (twice ? 2 : 1) && s == mc.currentScreen; n++) {
            s.mouseClicked(mx, my, button);
            if (s != mc.currentScreen) break;
            // BTA consumes the pickup release. A separate left click deposits the picked-up stack.
            if (pickup) {
                s.mouseReleased(mx, my, button);
                if (s != mc.currentScreen || mc.thePlayer.inventory.getHeldItemStack() == null) break;
                hover(s, dest);
                s.mouseClicked(mx, my, 0);
                if (s == mc.currentScreen) s.mouseReleased(mx, my, 0);
            } else {
                if (dest != null) hover(s, dest);
                s.mouseReleased(mx, my, button);
            }
        }
    }
}
