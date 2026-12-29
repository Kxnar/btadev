package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import net.minecraft.client.gui.Screen;
import net.minecraft.client.gui.chat.ScreenChat;
import net.minecraft.client.gui.container.ScreenContainerAbstract;
import net.minecraft.core.player.inventory.slot.Slot;
import org.lwjgl.input.Mouse;

final class Screens {
    private static long revision;
    private static Screen previous;
    private static JsonObject previousTree;
    private static int mx, my;

    static String name() {
        return mc.currentScreen == null ? "none" : mc.currentScreen.getClass().getSimpleName();
    }

    static JsonObject tree() {
        Screen s = mc.currentScreen;
        var out =
                json("screen", name(), "class", s == null ? null : s.getClass().getName());
        var widgets = new JsonArray();
        var slots = new JsonArray();
        if (s != null) {
            out.addProperty("width", s.width);
            out.addProperty("height", s.height);
            out.addProperty("paused", s.isPauseScreen());
            for (var b : s.buttons)
                if (b.visible)
                    widgets.add(json("id", b.id, "text", b.displayString, "active", b.enabled, "bounds", new int[] {
                        b.xPosition, b.yPosition, b.width, b.height
                    }));
            if (s instanceof ScreenChat chat) out.addProperty("text", chat.getText());
            if (s instanceof ScreenContainerAbstract gui) {
                int left = (s.width - gui.xSize) / 2, top = (s.height - gui.ySize) / 2;
                for (Slot slot : gui.inventorySlots.slots)
                    slots.add(json("id", slots.size(), "item", Reads.item(slot.getItemStack()), "bounds", new int[] {
                        left + slot.x, top + slot.y, 16, 16
                    }));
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
        out.addProperty("revision", revision);
        return out;
    }

    static void verify(Args a) {
        if (a.revision() != tree().get("revision").getAsLong())
            throw new Failure("stale_screen", "the screen changed. Read tree again");
    }

    static Slot slot(Args a) {
        verify(a);
        if (!(mc.currentScreen instanceof ScreenContainerAbstract gui)) throw Failure.badRequest("no open container");
        return gui.inventorySlots.slots.get(a.integer("slot", 0, gui.inventorySlots.slots.size() - 1));
    }

    static JsonObject tooltip() {
        if (mc.currentScreen instanceof ScreenContainerAbstract gui) {
            var slot = gui.getSlotAtPosition(mx, my);
            if (slot != null && slot.hasItem())
                return json("text", slot.getItemStack().getDisplayName(), "item", Reads.item(slot.getItemStack()));
        }
        return json("text", "");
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
                throw new Failure("inactive", "disabled button");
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
        if (mx < 0 || my < 0 || mx >= s.width || my >= s.height) throw Failure.badRequest("outside screen bounds");
        Mouse.setCursorPosition(
                mx * mc.gameWindow.getWidthPixels() / s.width,
                (s.height - 1 - my) * mc.gameWindow.getHeightPixels() / s.height);
    }

    static void act(Args a, String action) {
        var s = mc.currentScreen;
        if (s == null) throw new Failure("no_screen", "open a screen first");
        if (!action.equals("type") || a.has("revision")) verify(a);
        if (action.equals("type")) {
            String text = a.string("text");
            if (s instanceof ScreenChat chat) chat.setText((a.flag("replace", false) ? "" : chat.getText()) + text);
            else {
                if (a.flag("replace", false)) for (int i = 0; i < 256; i++) s.keyPressed('\0', 14, mx, my);
                for (char ch : text.toCharArray()) s.keyPressed(ch, 0, mx, my);
            }
            return;
        }
        int button = switch (a.string("button", "left")) {
            case "left" -> 0;
            case "right" -> 1;
            case "middle" -> 2;
            default -> throw Failure.badRequest("invalid button");
        };
        var dest = action.equals("drag") ? point(a, true) : null;
        if (!action.equals("scroll") || a.has("slot") || a.has("widget") || a.has("xy") || a.has("part"))
            hover(s, point(a, false));
        if (action.equals("hover")) return;
        if (action.equals("scroll")) {
            Actions.scroll(a.number("amount", -100, 100));
            return;
        }
        for (int n = 0; n < (a.flag("double", false) ? 2 : 1) && s == mc.currentScreen; n++) {
            s.mouseClicked(mx, my, button);
            if (s != mc.currentScreen) break;
            if (dest != null) hover(s, dest);
            s.mouseReleased(mx, my, button);
        }
    }
}
