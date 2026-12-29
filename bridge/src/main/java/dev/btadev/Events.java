package dev.btadev;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Recent short-lived changes. Each kind has its own ring, so a burst of block changes cannot push out a screen.
 * Kinds with a namespace, such as example:machine_finished, are those a mod reports itself.
 */
public final class Events {
    public static final List<String> KINDS = List.of(
            "screen",
            "block",
            "pickup",
            "damage",
            "death",
            "chat",
            "sound",
            "block_break",
            "crafted",
            "projectile_hit",
            "game_event");
    /** These can happen many times a tick, so they are only recorded when asked for. */
    public static final List<String> OPTIONAL = List.of("game_event", "projectile_hit");

    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    static boolean validId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    private static final int PER_KIND = 256;
    /** Of mods' own events: how many kinds there can be, and how much of each is kept. */
    private static final int MOD_KINDS = 64, MOD_KIND_SIZE = 1 << 16;

    private record Event(long seq, int size, JsonObject json) {}

    private static final class Ring {
        final ArrayDeque<Event> events = new ArrayDeque<>();
        long lastDropped;
        int size;

        void drop() {
            Event oldest = this.events.removeFirst();
            this.lastDropped = oldest.seq;
            this.size -= oldest.size;
        }
    }

    private final Map<String, Ring> rings = new LinkedHashMap<>();
    private String session = newSession();
    private long seq;
    private int modKinds;
    private volatile Set<String> recording = Set.of();

    private static String newSession() {
        return HexFormat.of().toHexDigits(ThreadLocalRandom.current().nextInt());
    }

    /** Starts a new world session. Cursors from the previous one stop being valid, and nothing optional is recorded. */
    public synchronized void reset() {
        this.rings.clear();
        this.modKinds = 0;
        this.recording = Set.of();
        this.seq = 0;
        this.session = newSession();
    }

    public synchronized String session() {
        return this.session;
    }

    /** Whether an optional kind was asked for. Cheap enough to ask at every one of them. */
    public boolean records(String kind) {
        return this.recording.contains(kind);
    }

    /** Replaces the optional kinds to record. What was recorded so far stays. */
    public synchronized JsonObject record(Collection<String> kinds) {
        for (String kind : kinds) {
            if (OPTIONAL.contains(kind)) continue;
            throw Failure.badRequest(
                    (KINDS.contains(kind) ? kind + " is always recorded" : "unknown event type " + kind) + ", expected "
                            + String.join(", ", OPTIONAL));
        }
        this.recording = Set.copyOf(kinds);
        JsonObject out = new JsonObject();
        out.add("recording", this.recording());
        out.addProperty("cursor", this.cursor());
        return out;
    }

    public JsonArray recording() {
        JsonArray out = new JsonArray();
        for (String kind : OPTIONAL) if (this.records(kind)) out.add(kind);
        return out;
    }

    public void add(String kind, String side, long tick, JsonObject detail) {
        this.add(kind, side, tick, detail, 0);
    }

    /** A mod's own event of about this many characters. False if there are too many kinds already. */
    synchronized boolean addFromMod(String kind, String side, long tick, JsonObject detail, int size) {
        if (!this.rings.containsKey(kind)) {
            if (this.modKinds == MOD_KINDS) return false;
            this.modKinds++;
        }
        this.add(kind, side, tick, detail, size);
        return true;
    }

    private synchronized void add(String kind, String side, long tick, JsonObject detail, int size) {
        Ring ring = this.rings.computeIfAbsent(kind, k -> new Ring());
        JsonObject json = new JsonObject();
        json.addProperty("seq", ++this.seq);
        json.addProperty("type", kind);
        json.addProperty("side", side);
        json.addProperty("tick", tick);
        detail.entrySet().forEach(entry -> json.add(entry.getKey(), entry.getValue()));
        ring.events.addLast(new Event(this.seq, size, json));
        ring.size += size;
        while (ring.events.size() > PER_KIND || ring.size > MOD_KIND_SIZE) ring.drop();
    }

    public synchronized String cursor() {
        return this.session + ":" + this.seq;
    }

    private long after(String cursor) {
        int colon = cursor.indexOf(':');
        try {
            if (colon < 0) throw new NumberFormatException();
            long after = Long.parseLong(cursor.substring(colon + 1));
            if (after < 0) throw new NumberFormatException();
            if (!cursor.substring(0, colon).equals(this.session) || after > this.seq) {
                JsonObject detail = new JsonObject();
                detail.addProperty("cursor", this.cursor());
                throw new Failure("stale_cursor", "this cursor belongs to an earlier world session", detail);
            }
            return after;
        } catch (NumberFormatException e) {
            throw Failure.badRequest("malformed event cursor");
        }
    }

    /**
     * Matching events after the cursor, oldest first. With no cursor, the most recent ones. Any means all but
     * sounds, of which there are too many. An ID means a mod's own events and Minecraft's game events of that name.
     */
    public synchronized JsonObject read(String kind, String cursor, int limit) {
        JsonObject result = this.read(kind, event -> true, cursor, limit);
        JsonArray selected = recording();
        if (!selected.isEmpty()) result.add("recording", selected);
        return result;
    }

    /** Sounds with this ID, or all if it is null. */
    public JsonObject sounds(String id, String cursor, int limit) {
        return this.read(
                "sound", sound -> id == null || id.equals(sound.get("id").getAsString()), cursor, limit);
    }

    private synchronized JsonObject read(String kind, Predicate<JsonObject> wanted, String cursor, int limit) {
        // Older btadev clients can request several kinds in one read.
        Set<String> kinds = Set.copyOf(List.of(kind.split(",", -1)));
        boolean named = false;
        for (String one : kinds) {
            if (validId(one)) named = true;
            else if (!one.equals("any") && !KINDS.contains(one))
                throw Failure.badRequest(
                        "unknown event type " + one + ", expected any, a namespaced ID, " + String.join(", ", KINDS));
        }
        boolean includeNamed = named;
        long after = cursor == null ? 0 : this.after(cursor);
        List<Event> found = new ArrayList<>();
        JsonArray dropped = new JsonArray();
        this.rings.forEach((name, ring) -> {
            boolean all = kinds.contains(name) || (kinds.contains("any") && !name.equals("sound"));
            if (!all && !(includeNamed && name.equals("game_event"))) return;
            if (ring.lastDropped > after) dropped.add(name);
            for (Event event : ring.events) {
                if (event.seq <= after || !wanted.test(event.json)) continue;
                if (all || kinds.contains(event.json.get("event").getAsString())) found.add(event);
            }
        });
        found.sort(Comparator.comparingLong(Event::seq));
        boolean more = found.size() > limit;
        // Following a cursor must not skip anything, so continue from the oldest. A plain read wants
        // the latest.
        List<Event> page = !more
                ? found
                : cursor == null ? found.subList(found.size() - limit, found.size()) : found.subList(0, limit);
        JsonArray events = new JsonArray();
        for (Event event : page) events.add(event.json);
        JsonObject out = new JsonObject();
        out.add("events", events);
        out.addProperty(
                "cursor", cursor != null && more ? this.session + ":" + page.get(page.size() - 1).seq : this.cursor());
        if (more) out.addProperty("more", true);
        if (!dropped.isEmpty()) out.add("dropped", dropped);
        return out;
    }
}
