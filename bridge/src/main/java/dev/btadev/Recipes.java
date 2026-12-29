package dev.btadev;

import static net.minecraft.core.data.registry.Registries.RECIPES;

import com.google.gson.*;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.core.WeightedRandomBag;
import net.minecraft.core.WeightedRandomLootObject;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.data.registry.recipe.*;
import net.minecraft.core.data.registry.recipe.adapter.*;
import net.minecraft.core.data.registry.recipe.entry.*;
import net.minecraft.core.item.ItemStack;

/** Game-thread only. Each source file owns zero or more BTA recipe keys. */
final class Recipes {
    private static final Type LOOT = new TypeToken<WeightedRandomBag<WeightedRandomLootObject>>() {}.getType();
    private static final Gson JSON = new GsonBuilder()
            .registerTypeAdapter(ItemStack.class, new ItemStackJsonAdapter())
            .registerTypeAdapter(RecipeSymbol.class, new RecipeSymbolJsonAdapter())
            .registerTypeAdapter(LOOT, new WeightedRandomBagJsonAdapter())
            .registerTypeAdapter(WeightedRandomLootObject.class, new WeightedRandomLootObjectJsonAdapter())
            .create();

    private record OverrideEntry(String file, RecipeEntryBase<?, ?, ?> original) {}
    private static final Map<String, OverrideEntry> active = new HashMap<>();

    static boolean supports(String path) {
        return path.matches("data/[^/]+/recipes?/.+\\.json");
    }

    static JsonElement read(String id) {
        RecipeEntryBase<?, ?, ?> recipe;
        try {
            recipe = RECIPES.getRecipeFromKey(id).recipe;
        } catch (RuntimeException bad) {
            throw new Failure("unknown_recipe", id);
        }
        var out = World.json("id", id, "type", recipe.getClass().getSimpleName(),
                "recipe_type", typeName(recipe));
        out.add("input", describe(recipe.getInput()));
        out.add("output", describe(recipe.getOutput()));
        if (recipe instanceof RecipeEntryCraftingShaped shaped) {
            out.addProperty("width", shaped.recipeWidth);
            out.addProperty("height", shaped.recipeHeight);
            out.addProperty("mirror", shaped.allowMirrored);
            out.addProperty("consumeContainers", shaped.consumeContainerItem);
        }
        return out;
    }

    private static String typeName(RecipeEntryBase<?, ?, ?> recipe) {
        for (var type : Registries.RECIPE_TYPES)
            if (type.equals(recipe.getClass())) return Registries.RECIPE_TYPES.getKey(type);
        return null;
    }

    private static JsonElement describe(Object value) {
        if (value == null) return JsonNull.INSTANCE;
        if (value instanceof ItemStack stack) return Reads.item(stack);
        if (value instanceof WeightedRandomBag<?>) return JSON.toJsonTree(value, LOOT);
        if (value instanceof RecipeSymbol symbol) {
            var out = JSON.toJsonTree(symbol).getAsJsonObject();
            if (symbol.getStack() == null && symbol.getItemGroup() == null)
                out.add("choices", describe(symbol.resolve()));
            return out;
        }
        if (value instanceof Object[] array) return describe(Arrays.asList(array));
        if (value instanceof Iterable<?> list) {
            var out = new JsonArray();
            for (var part : list) out.add(describe(part));
            return out;
        }
        if (value instanceof Number || value instanceof String || value instanceof Boolean)
            return JSON.toJsonTree(value);
        return World.json("type", value.getClass().getName());
    }

    static void reload(Map<String, byte[]> updates) {
        var next = new HashMap<>(active);
        var changes = new LinkedHashMap<String, RecipeEntryBase<?, ?, ?>>();
        active.forEach((id, override) -> {
            if (updates.containsKey(override.file)) {
                changes.put(id, override.original);
                next.remove(id);
            }
        });
        // Decode the whole batch before touching any registry, including moves between files.
        updates.forEach((file, bytes) -> {
            if (!supports(file)) throw new Failure("restart_required", "unsupported BTA data resource: " + file);
            if (bytes == null) return;
            try {
                var document = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
                Iterable<JsonElement> entries = document.isJsonArray() ? document.getAsJsonArray() : List.of(document);
                for (var entry : entries) {
                    var object = entry.getAsJsonObject();
                    String id = object.get("name").getAsString();
                    if (!id.matches("[\\w.-]+:[\\w.-]+/[\\w.-]+"))
                        throw new IllegalArgumentException("expected namespace:group/name, got " + id);
                    if (next.containsKey(id)) throw new IllegalArgumentException("duplicate recipe " + id);
                    var original = active.containsKey(id) ? active.get(id).original : current(id);
                    changes.put(id, decode(id, object));
                    next.put(id, new OverrideEntry(file, original));
                }
            } catch (RuntimeException | ReflectiveOperationException e) {
                throw new Failure("invalid_resource", file + ": " + e);
            }
        });

        var before = new LinkedHashMap<String, RecipeEntryBase<?, ?, ?>>();
        try {
            changes.forEach((id, recipe) -> {
                before.put(id, current(id));
                replace(id, recipe);
            });
        } catch (RuntimeException e) {
            before.forEach(Recipes::replace);
            throw new Failure("reload_failed", e.toString());
        } finally {
            RECIPES.invalidateCaches();
        }
        active.clear();
        active.putAll(next);
    }

    private static RecipeEntryBase<?, ?, ?> current(String id) {
        return RECIPES.getGroupFromKey(id).getItem(RECIPES.deconstructKey(id)[2]);
    }

    private static void replace(String id, RecipeEntryBase<?, ?, ?> recipe) {
        if (current(id) != null) RECIPES.getGroupFromKey(id).unregister(RECIPES.deconstructKey(id)[2]);
        if (recipe != null) RECIPES.addCustomRecipe(id, recipe);
    }

    private static RecipeEntryBase<?, ?, ?> decode(String id, JsonObject object) throws ReflectiveOperationException {
        String name = object.get("type").getAsString();
        var type = Registries.RECIPE_TYPES.getItem(name);
        if (type == null || !(type.getDeclaredConstructor().newInstance() instanceof HasJsonAdapter entry))
            throw new IllegalArgumentException("unknown or non-JSON recipe type " + name);
        RecipeGroup<?> group = RECIPES.getGroupFromKey(id);
        if ((group == RECIPES.WORKBENCH && !RecipeEntryCrafting.class.isAssignableFrom(type))
                || (group == RECIPES.FURNACE && !RecipeEntryFurnace.class.isAssignableFrom(type))
                || (group == RECIPES.BLAST_FURNACE && !RecipeEntryBlastFurnace.class.isAssignableFrom(type))
                || (group == RECIPES.TROMMEL && !RecipeEntryTrommel.class.isAssignableFrom(type)))
            throw new IllegalArgumentException(name + " does not belong in " + id);
        if (type.equals(RecipeEntryCraftingShaped.class)) validatePattern(object);
        var gson = JSON.newBuilder().registerTypeAdapter(type, entry.getAdapter()).create();
        var recipe = gson.fromJson(object, type);
        validateIngredients(recipe.getInput());
        if (recipe.getOutput() instanceof ItemStack stack && (stack.stackSize <= 0 || stack.getItem() == null))
            throw new IllegalArgumentException("invalid result in " + id);
        if (recipe instanceof RecipeEntryCraftingShaped shaped
                && (shaped.recipeWidth > 3 || shaped.recipeHeight > 3
                        || Arrays.stream(shaped.getInput()).allMatch(Objects::isNull)))
            throw new IllegalArgumentException("invalid crafting pattern in " + id);
        if (recipe instanceof RecipeEntryCraftingShapeless shapeless
                && (shapeless.getInput().isEmpty() || shapeless.getInput().size() > 9))
            throw new IllegalArgumentException("invalid ingredient count in " + id);
        return recipe;
    }

    private static void validateIngredients(Object input) {
        if (input instanceof RecipeSymbol symbol) {
            if (symbol.getAmount() <= 0 || (symbol.getStack() == null && symbol.getItemGroup() == null))
                throw new IllegalArgumentException("invalid ingredient");
            if (symbol.getItemGroup() != null && Registries.ITEM_GROUPS.getItem(symbol.getItemGroup()) == null)
                throw new IllegalArgumentException("unknown item group " + symbol.getItemGroup());
        } else if (input instanceof Object[] slots) {
            for (Object slot : slots) validateIngredients(slot);
        } else if (input instanceof Iterable<?> slots) {
            for (Object slot : slots) validateIngredients(slot);
        }
    }

    // The native parser treats undefined symbols as air, silently changing what can be crafted.
    private static void validatePattern(JsonObject object) {
        var symbols = new HashSet<String>();
        for (var ingredient : object.getAsJsonArray("symbols")) {
            String key = ingredient.getAsJsonObject().get("symbol").getAsString();
            if (key.length() != 1 || key.equals(" ") || !symbols.add(key))
                throw new IllegalArgumentException("invalid or repeated symbol " + key);
        }
        var rows = object.getAsJsonArray("pattern");
        if (rows.isEmpty() || rows.size() > 3) throw new IllegalArgumentException("invalid pattern height");
        int width = rows.get(0).getAsString().length();
        for (var row : rows) {
            String line = row.getAsString();
            if (width < 1 || width > 3 || line.length() != width)
                throw new IllegalArgumentException("invalid pattern width");
            for (int i = 0; i < width; i++)
                if (line.charAt(i) != ' ' && !symbols.contains(line.substring(i, i + 1)))
                    throw new IllegalArgumentException("undefined symbol " + line.charAt(i));
        }
    }
}
