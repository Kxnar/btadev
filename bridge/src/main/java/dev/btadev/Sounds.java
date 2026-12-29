package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.sound.*;
import net.minecraft.core.sound.SoundCategory;

/** Game-thread observations. A request can reach the subtitle tracker without reaching a speaker. */
public final class Sounds {
    private Sounds() {}

    private record Source(JsonObject detail, float[] pos, double range) {}

    private static final Map<String, Source> sources = new LinkedHashMap<>();
    private static String session;

    // SoundEntry.Type.EVENT recursively invokes the engine with another random selection.
    // Keep the original ID and subtitle, but describe the file the engine actually selected.
    private static int depth;
    private static String channel;
    private static Source attempt;
    private static SoundEntry selection;
    private static boolean started;

    private static boolean observing() {
        return Bridge.ACTIVE && onGameThread() && loaded();
    }

    private static void checkSession() {
        String current = Bridge.EVENTS.session();
        if (!current.equals(session)) {
            session = current;
            sources.clear();
        }
    }

    private static String id(SoundEvent event) {
        String namespace = event.parentRepo.namespace;
        return "minecraft".equals(namespace) ? event.getEventID() : namespace + ":" + event.getEventID();
    }

    public static void missing(SoundRepository repository, String id) {
        if (!observing()) return;
        String problem = repository.getSoundEvent(id) == null
                ? "no sounds.json has an entry for it"
                : "none of the files in its sounds.json entry exist";
        if (attempt != null) attempt.detail.addProperty("problem", problem);
        else Bridge.EVENTS.add("sound", "client", tick, json("id", id, "problem", problem));
    }

    public static void begin(
            SoundEntry file, SoundCategory category, float volume, float pitch, String source,
            float[] pos, boolean muted, boolean music) {
        if (!observing()) return;
        if (depth++ == 0) {
            attempt = null;
            channel = source;
            started = false;
        }
        if (file == null || file.parent == null) return;
        JsonObject detail;
        if (attempt == null) {
            SoundEvent event = file.parent;
            detail = json("id", id(event), "category", category.toString(), "source", source);
            if (event.hasSubtitle()) detail.addProperty("subtitle", event.getSubtitleTranslated());
            int choices = event.getEntryBag().getEntriesWithWeights().size();
            if (choices > 1) detail.addProperty("choices", choices);
            if (pos != null) detail.add("pos", GSON.toJsonTree(pos));
        } else {
            detail = attempt.detail;
        }
        selection = file;
        double range = file.attenuationDistance * (music ? 1 : Math.max(1, volume));
        attempt = new Source(detail, pos, range);
        if (file.type == SoundEntry.Type.FILE) detail.addProperty("file", file.name);
        detail.addProperty("volume", round(volume * file.volume));
        detail.addProperty("pitch", round(pitch * file.pitch));

        // BTA scales GUI playback by 1/4. Streaming records use only the master slider.
        float gain = music && pos != null ? GameSettings.MASTER_VOLUME.value : SoundCategoryHelper.getEffectiveVolume(category);
        float effective = music ? volume : Math.min(1, volume) * (pos == null ? 0.25f : 1);
        effective *= gain * file.volume;
        detail.addProperty("effective_volume", round(effective));
        distance(detail, attempt);
        if (muted) detail.addProperty("problem", "the sound engine is muted");
        else if (effective <= 0) detail.addProperty("problem", gain <= 0 ? "master or category volume is 0" : "its volume is 0");
    }

    private static void distance(JsonObject detail, Source sound) {
        if (sound.pos == null || mc.activeCamera == null) return;
        float[] p = sound.pos;
        double distance = Math.sqrt(mc.activeCamera.distanceToSqr(p[0], p[1], p[2]));
        detail.addProperty("distance", round(distance));
        detail.addProperty("range", round(sound.range));
        if (distance >= sound.range)
            detail.addProperty("problem", "too far away, it carries " + round(sound.range) + " blocks");
    }

    public static void started() {
        if (observing() && depth > 0) started = true;
    }

    public static void finish() {
        if (!observing() || depth == 0 || --depth != 0 || attempt == null) return;
        checkSession();
        JsonObject detail = attempt.detail;
        if (started) {
            // BTA reuses sound_0..255. Bound custom mod channel names too.
            sources.remove(channel);
            sources.put(channel, attempt);
            if (sources.size() > 1024) sources.remove(sources.keySet().iterator().next());
        } else if (!detail.has("problem")) {
            boolean missing = selection.type == SoundEntry.Type.FILE && selection.getURL() == null;
            detail.addProperty("problem", missing ? "the selected sound file does not exist"
                    : "sound engine did not start playback");
        }
        Bridge.EVENTS.add("sound", "client", tick, detail);
        attempt = null;
        selection = null;
    }

    static JsonElement state(Args a) {
        a.only("id", "limit", "after");
        String id = a.string("id", null);
        JsonObject out = Bridge.EVENTS.sounds(id, a.string("after", null), a.integer("limit", 1, 1000, 20));
        out.add("recent", out.get("events"));
        out.addProperty("tick", tick);
        checkSession();
        playing(out, id);
        JsonArray subtitles = new JsonArray();
        mc.subtitleTracker.entryMap.forEach((event, entry) -> {
            if (id == null || id.equals(id(event)))
                subtitles.add(json("id", id(event), "subtitle", event.getSubtitleTranslated(),
                        "pos", new double[] {entry.sourceX, entry.sourceY, entry.sourceZ}));
        });
        out.add("subtitles", subtitles);
        return out;
    }

    private static void playing(JsonObject out, String id) {
        // Paulscode lives in the runtime-only beta jar. Ask the mixer, never infer
        // playback from the age of an event (especially while ticks are frozen).
        try {
            Object mixer = SoundEngine.class.getMethod("getSoundSystem").invoke(null);
            if (mixer == null) {
                out.addProperty("playing_unknown", "the game found no sound device to play on");
                return;
            }
            var playing = mixer.getClass().getMethod("playing", String.class);
            var volume = mixer.getClass().getMethod("getVolume", String.class);
            JsonArray active = new JsonArray();
            for (var entry : sources.entrySet()) {
                Source sound = entry.getValue();
                if (id != null && !id.equals(sound.detail.get("id").getAsString())) continue;
                if (!(boolean) playing.invoke(mixer, entry.getKey())) continue;
                JsonObject detail = sound.detail.deepCopy();
                detail.remove("problem");
                distance(detail, sound);
                float gain = (float) volume.invoke(mixer, entry.getKey());
                detail.addProperty("effective_volume", round(gain));
                if (gain <= 0) detail.addProperty("problem", "its volume is 0");
                active.add(detail);
            }
            out.add("playing", active);
        } catch (ReflectiveOperationException e) {
            out.addProperty("playing_unknown", "could not query sound system: " + e);
        }
    }
}
