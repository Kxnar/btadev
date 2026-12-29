package dev.btadev;

import static dev.btadev.Reads.*;
import static dev.btadev.World.json;

import com.google.gson.JsonObject;
import java.util.*;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.tag.BlockTags;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.data.tag.ITaggable;
import net.minecraft.core.data.tag.Tag;
import net.minecraft.core.entity.EntityDispatcher;
import net.minecraft.core.item.Item;
import net.minecraft.core.item.tag.ItemTags;
import net.minecraft.core.world.biome.BiomeTags;
import net.minecraft.core.world.type.tag.WorldTypeTags;

/** Live BTA registries, including the three tables stored outside Registries. */
final class RegistryReads {
    private record Entry(String key, int rawId, Object value) {}

    private static List<Entry> entries(String registry) {
        var entries = new ArrayList<Entry>();
        switch (registry) {
            case "minecraft:block" -> {
                for (var b : Blocks.blocksList) if (b != null) entries.add(new Entry(id(b), b.id(), b));
            }
            case "minecraft:item" -> {
                for (var i : Item.itemsList)
                    if (i != null) entries.add(new Entry(i.namespaceID.toString(), i.id, i));
            }
            case "minecraft:entity_type" -> {
                for (var e : EntityDispatcher.getInstance().entries)
                    entries.add(new Entry(e.namespaceID.toString(), e.numericID, e));
            }
            default -> {
                var table = Registries.getInstance().getItem(registry);
                if (table == null) throw new Failure("not_found", "no registry " + registry);
                for (var key : table.keySet())
                    entries.add(new Entry(key, table.getNumericIdOfKey(key), table.getItem(key)));
            }
        }
        return entries;
    }

    // BTA exposes named tags as static fields, without a global tag registry.
    private static Map<String, Tag<?>> tags(String registry) {
        Class<?> source = switch (registry) {
            case "minecraft:block" -> BlockTags.class;
            case "minecraft:item" -> ItemTags.class;
            case "minecraft:biomes" -> BiomeTags.class;
            case "minecraft:world_types" -> WorldTypeTags.class;
            default -> null;
        };
        var tags = new TreeMap<String, Tag<?>>();
        if (source != null) {
            for (var field : source.getFields()) {
                if (!Tag.class.isAssignableFrom(field.getType())) continue;
                try {
                    if (field.get(null) instanceof Tag<?> tag) tags.put(field.getName(), tag);
                } catch (IllegalAccessException error) {
                    throw new Failure("read_failed", error.toString());
                }
            }
        }
        return tags;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static boolean hasTag(Entry entry, Tag tag) {
        return entry.value() instanceof ITaggable value && value.isIn(tag);
    }

    static JsonObject read(Args a, int limit) {
        String registry = switch (canonical(a.string("registry"))) {
            case "minecraft:biome", "minecraft:worldgen/biome" -> "minecraft:biomes";
            case "minecraft:world_type" -> "minecraft:world_types";
            case "minecraft:game_rule" -> "minecraft:gamerules";
            case "minecraft:gamemode" -> "minecraft:gamemodes";
            case "minecraft:recipe_type" -> "minecraft:recipe_types";
            case "minecraft:item_group" -> "minecraft:item_groups";
            case "minecraft:entity" -> "minecraft:entity_type";
            default -> canonical(a.string("registry"));
        };
        var entries = entries(registry);
        var out = json("side", World.side(), "registry", canonical(a.string("registry")));
        String namespace = a.string("namespace", null);
        if (a.string("target").equals("tag")) {
            String name = a.string("id");
            var tag = tags(registry).entrySet().stream()
                    .filter(t -> canonical(t.getValue().getName()).equals(canonical(name))
                            || t.getKey().equalsIgnoreCase(name))
                    .map(Map.Entry::getValue).findFirst()
                    .orElseThrow(() -> new Failure("not_found", "no tag " + name + " in " + registry));
            out.addProperty("tag", canonical(tag.getName()));
            entries.removeIf(e -> !hasTag(e, tag));
        } else if (a.has("id")) {
            String name = a.string("id");
            var entry = entries.stream()
                    .filter(e -> e.key().equals(name) || matches(e.key(), name)
                            || matches(e.key().replace(":entity/", ":"), name))
                    .findFirst()
                    .orElseThrow(() -> new Failure("not_found", name + " is not in " + registry));
            out.addProperty("id", entry.key());
            out.addProperty("raw_id", entry.rawId());
            out.add("tags", World.GSON.toJsonTree(tags(registry).values().stream()
                    .filter(tag -> hasTag(entry, tag)).map(tag -> canonical(tag.getName())).distinct().sorted().toList()));
            entries = List.of(entry);
        }
        var ids = entries.stream().map(Entry::key)
                .filter(key -> namespace == null || key.startsWith(namespace + ":")).sorted().toList();
        var listed = World.GSON.toJsonTree(ids.subList(0, Math.min(limit, ids.size())));
        out.add("ids", listed);
        out.add("entries", listed);
        out.addProperty("total", ids.size());
        out.addProperty("count", ids.size());
        if (ids.size() > limit) out.addProperty("truncated", true);
        return out;
    }
}
