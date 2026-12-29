package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Updated assets override the mod's packaged bytes until the next launch. */
public final class Assets {
    private static final List<Path> roots = new ArrayList<>();
    private static final Map<String, String> hashes = new HashMap<>();
    // An empty Optional masks the stale copy still in the development JAR.
    private static volatile Map<String, Optional<byte[]>> overrides = Map.of();

    static void init() throws IOException {
        for (String pair : Files.readAllLines(Bridge.runDirectory().resolve("resources")))
            roots.add(Path.of(pair.split("\t")[0]));
        for (var entry : scan().entrySet()) {
            // Project recipes are imported on the first data reload.
            if (!Recipes.supports(entry.getKey()) || Boolean.getBoolean("btadev.release"))
                hashes.put(entry.getKey(), hash(Files.readAllBytes(entry.getValue())));
        }
    }

    private static Map<String, Path> scan() throws IOException {
        var files = new TreeMap<String, Path>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) continue;
            try (var paths = Files.walk(root)) {
                for (var path : paths.filter(Files::isRegularFile).toList()) {
                    String rel = root.relativize(path).toString().replace('\\', '/');
                    if (rel.startsWith("assets/") || rel.startsWith("data/")) files.put(rel, path);
                }
            }
        }
        return files;
    }

    private static String hash(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public static boolean deleted(String path) {
        return Optional.empty().equals(overrides.get(path.startsWith("/") ? path.substring(1) : path));
    }

    public static InputStream lookup(String path) {
        var data = overrides.get(path.startsWith("/") ? path.substring(1) : path);
        return data == null ? null : data.map(ByteArrayInputStream::new).orElse(null);
    }

    private static String path(String kind, String id) {
        if (!id.matches("[a-zA-Z0-9_.-]+:[a-zA-Z0-9_./-]+") || id.contains(".."))
            throw Failure.badRequest("invalid resource ID");
        return kind + "/" + id.replace(':', '/');
    }

    static JsonObject resource(String id) {
        String name = path("assets", id);
        String key = "/" + name;
        var list = mc.texturePackList;
        try (var stream = list.getResourceAsStream(key)) {
            if (stream == null) throw new Failure("not_found", id);
            byte[] bytes = stream.readAllBytes();
            var packs = new ArrayList<String>();
            var base = list.getDefaultTexturePack();
            if (base.hasFile(key)) packs.add(Objects.toString(base.packId, "default"));
            for (var pack : list.selectedPacks)
                if (pack.hasFile(key)) packs.add(Objects.toString(pack.packId, pack.fileName));
            boolean active = overrides.containsKey(name);
            if (active) packs.add("btadev");
            if (packs.isEmpty()) packs.add("classpath");
            return json("id", id, "bytes", bytes.length, "sha256", hash(bytes), "side", "client",
                    "override", active, "reloaded", active, "pack", packs.get(packs.size() - 1), "packs", packs);
        } catch (IOException e) {
            throw new Failure("read_failed", e.toString());
        }
    }

    static JsonObject reload(Call call, String kind) throws IOException {
        var args = call.args;
        if (args.has("pack")) throw new Failure("restart_required", "BTA packs must be reselected in game");
        var files = scan();
        Set<String> names = new TreeSet<>();
        boolean explicit = args.has("id") || args.has("ids");
        if (args.has("id")) names.add(path(kind, args.string("id")));
        else if (args.has("ids"))
            for (var id : args.element("ids").getAsJsonArray()) names.add(path(kind, id.getAsString()));
        else {
            names.addAll(files.keySet());
            names.addAll(hashes.keySet());
            names.removeIf(name -> !name.startsWith(kind + "/"));
        }
        var updates = new LinkedHashMap<String, byte[]>();
        var nextHashes = new HashMap<>(hashes);
        for (String name : names) {
            Path file = files.get(name);
            if (file == null) {
                if (nextHashes.remove(name) == null) throw new Failure("not_found", name);
                updates.put(name, null);
            } else {
                byte[] bytes = Files.readAllBytes(file);
                String digest = hash(bytes);
                if (explicit || !digest.equals(hashes.get(name))) updates.put(name, bytes);
                nextHashes.put(name, digest);
            }
        }
        if (updates.isEmpty()) return json("reloaded", List.of());
        if (Boolean.getBoolean("btadev.release"))
            throw new Failure("restart_required", "rebuild and restart to update packaged resources");
        return THREAD.run(call, () -> {
            if (kind.equals("data")) Recipes.reload(updates);
            else refresh(updates);
            hashes.clear();
            hashes.putAll(nextHashes);
            return json("reloaded", updates.keySet());
        });
    }

    private static void refresh(Map<String, byte[]> updates) {
        var previous = overrides;
        var next = new HashMap<>(previous);
        updates.forEach((name, bytes) -> next.put(name, Optional.ofNullable(bytes)));
        overrides = Map.copyOf(next);
        try {
            mc.texturePackList.refresh();
            if (mc.renderGlobal != null) mc.renderGlobal.allChanged();
        } catch (RuntimeException e) {
            overrides = previous;
            throw new Failure("reload_failed", e.toString());
        }
    }
}
