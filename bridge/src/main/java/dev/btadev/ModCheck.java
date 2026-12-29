package dev.btadev;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModOrigin;

/** Fabric can discard a candidate or select a different copy of the same mod. */
final class ModCheck {
    static void verify() throws IOException {
        String id = System.getProperty("btadev.modId");
        String path = System.getProperty("btadev.modPath");
        if (id == null || path == null) throw new IOException("missing expected mod ID or path from dev.gradle");
        var mod = FabricLoader.getInstance().getModContainer(id)
                .orElseThrow(() -> new IOException("Fabric did not load " + id + " from " + path));
        var origin = mod.getOrigin();
        if (origin.getKind() == ModOrigin.Kind.PATH) {
            for (Path source : origin.getPaths()) {
                if (Files.isSameFile(source, Path.of(path))) return;
            }
        }
        throw new IOException("Fabric loaded " + id + " from " + origin + ", expected " + path);
    }
}
