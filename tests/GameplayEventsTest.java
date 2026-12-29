package dev.btadev;

import com.google.gson.JsonObject;
import java.util.List;

/**
 * Standalone ring tests. Compile with javac -proc:none -cp "$BTA_JAR:dist/btadev-bridge.jar"
 * -d "$OUT" tests/GameplayEventsTest.java, then run java -ea -cp "$OUT:$BTA_JAR:dist/btadev-bridge.jar"
 * dev.btadev.GameplayEventsTest.
 */
public final class GameplayEventsTest {
    private static void fails(String code, Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected " + code);
        } catch (Failure failure) {
            assert code.equals(failure.code) : failure.code;
        }
    }

    public static void main(String[] args) {
        Events events = new Events();
        assert events.recording().isEmpty();
        String start = events.record(List.of("game_event")).get("cursor").getAsString();
        fails("bad_request", () -> events.record(List.of("projectile_hit", "crafted")));
        assert events.records("game_event") && !events.records("projectile_hit");
        fails("bad_request", () -> events.read("mod:bad id", null, 10));

        var effect = new JsonObject();
        effect.addProperty("event", "minecraft:block_destroy");
        events.add("game_event", "client", 1, effect);
        events.add("game_event", "client", 2, newEffect("bta:block_event/12"));
        events.add("block_break", "client", 2, new JsonObject());
        events.addFromMod("minecraft:block_destroy", "other", 3, new JsonObject(), 70);
        events.add("sound", "client", 3, new JsonObject());
        var page = events.read("minecraft:block_destroy", start, 1);
        assert page.get("more").getAsBoolean();
        assert page.getAsJsonArray("recording").size() == 1;
        var next = events.read("minecraft:block_destroy", page.get("cursor").getAsString(), 1);
        assert !next.has("more");
        assert next.getAsJsonArray("events")
                .get(0)
                .getAsJsonObject()
                .get("side")
                .getAsString()
                .equals("other");
        events.record(List.of());
        assert events.read("any", null, 10).getAsJsonArray("events").size() == 4;
        assert events.read("minecraft:block_destroy,block_break", null, 10)
                        .getAsJsonArray("events")
                        .size()
                == 3;
        assert events.read("game_event,bta:block_event/12", null, 10)
                        .getAsJsonArray("events")
                        .size()
                == 2;

        for (int i = 0; i < 17; i++) assert events.addFromMod("mod:test", "client", i, new JsonObject(), 4096);
        var bounded = events.read("mod:test", start, 100);
        assert bounded.getAsJsonArray("events").size() == 16;
        assert bounded.getAsJsonArray("dropped").get(0).getAsString().equals("mod:test");
        for (int i = 0; i < 62; i++) assert events.addFromMod("mod:k" + i, "client", 1, new JsonObject(), 80);
        assert !events.addFromMod("mod:overflow", "client", 1, new JsonObject(), 80);
        events.record(Events.OPTIONAL);
        events.reset();
        assert events.recording().isEmpty();
        assert events.addFromMod("mod:overflow", "client", 1, new JsonObject(), 80);
        fails("stale_cursor", () -> events.read("any", start, 10));
    }

    private static JsonObject newEffect(String event) {
        var effect = new JsonObject();
        effect.addProperty("event", event);
        return effect;
    }
}
