package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Updated assets override the mod's packaged bytes until the next launch. */
public final class Assets {
    private static final Map<String, Path> sources = new HashMap<>();
    private static final Map<String, Long> timestamps = new HashMap<>();
    private static volatile Map<String, byte[]> overrides = Map.of();

    static void init() throws IOException {
        for (String pair : Files.readAllLines(Bridge.runDirectory().resolve("resources"))) {
            Path root = Path.of(pair.split("\\t")[0]);
            try (var paths = Files.walk(root)) {
                for (var path : paths.filter(Files::isRegularFile).toList()) {
                    String rel = root.relativize(path).toString().replace('\\', '/');
                    if (!rel.startsWith("assets/") && !rel.startsWith("data/")) continue;
                    sources.put(rel, path);
                    timestamps.put(rel, Files.getLastModifiedTime(path).toMillis());
                }
            }
        }
    }

    public static InputStream lookup(String path) {
        byte[] data = overrides.get(path.replaceFirst("^/", ""));
        return data == null ? null : new ByteArrayInputStream(data);
    }

    private static String path(String kind, String id) {
        if (!id.matches("[a-zA-Z0-9_.-]+:[a-zA-Z0-9_./-]+") || id.contains(".."))
            throw Failure.badRequest("invalid resource ID");
        return kind + "/" + id.replace(':', '/');
    }

    static JsonObject resource(String id) {
        String name = path("assets", id);
        try (var stream = mc.texturePackList.getResourceAsStream("/" + name)) {
            if (stream == null) throw new Failure("not_found", id);
            return json("id", id, "bytes", stream.readAllBytes().length, "override", overrides.containsKey(name));
        } catch (IOException e) {
            throw new Failure("read_failed", e.toString());
        }
    }

    static JsonObject reload(Call call, String kind) throws IOException {
        var args = call.args;
        Set<String> updates = new LinkedHashSet<>();
        if (args.has("pack")) throw new Failure("restart_required", "BTA packs must be reselected in game");
        if (args.has("id")) updates.add(path(kind, args.string("id")));
        else if (args.has("ids"))
            for (var id : args.element("ids").getAsJsonArray()) updates.add(path(kind, id.getAsString()));
        else
            for (var entry : sources.entrySet())
                if (entry.getKey().startsWith(kind + "/")
                        && (!Files.exists(entry.getValue())
                                || timestamps.get(entry.getKey())
                                        != Files.getLastModifiedTime(entry.getValue())
                                                .toMillis())) updates.add(entry.getKey());
        if (updates.isEmpty()) return json("reloaded", List.of());
        if (kind.equals("data") || Boolean.getBoolean("btadev.release"))
            throw new Failure("restart_required", "rebuild and restart to update packaged data and recipes");
        var next = new HashMap<>(overrides);
        var times = new HashMap<String, Long>();
        for (String name : updates) {
            Path file = sources.get(name);
            if (file == null || !Files.isRegularFile(file))
                throw new Failure("restart_required", "new or deleted asset: " + name);
            times.put(name, Files.getLastModifiedTime(file).toMillis());
            next.put(name, Files.readAllBytes(file));
        }
        return THREAD.run(call, () -> {
            var previous = overrides;
            overrides = Map.copyOf(next);
            try {
                mc.texturePackList.refresh();
                mc.renderGlobal.allChanged();
            } catch (RuntimeException e) {
                overrides = previous;
                throw new Failure("reload_failed", e.toString());
            }
            timestamps.putAll(times);
            return json("reloaded", updates);
        });
    }
}
