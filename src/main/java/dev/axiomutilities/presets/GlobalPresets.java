package dev.axiomutilities.presets;

import com.moulberry.axiom.custom_blocks.CustomBlockState;
import com.moulberry.axiom.custom_blocks.ServerCustomBlocks;
import com.moulberry.axiom.editor.EditorUI;
import com.moulberry.axiom.editor.EditorWindowType;
import com.moulberry.axiom.editor.palette.ActiveBlockHistory;
import com.moulberry.axiom.editor.windows.global_mask.ToolMaskWindow;
import com.moulberry.axiom.mask.MaskManager;
import com.moulberry.axiom.tools.Tool;
import com.moulberry.axiom.tools.ToolManager;
import dev.axiomutilities.NbtCompat;
import dev.axiomutilities.PlacementOptions;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/**
 * Global presets: a snapshot of a tool's settings, its placement options, the tool mask and the active block,
 * stored one file per preset in config/axiom-utilities/presets.
 */
public final class GlobalPresets {
    public static final Path DIR = dev.axiomutilities.AxiomUtilities.CONFIG_DIR.resolve("presets");
    private static final Path VIEW_FILE = DIR.resolve(".view");

    private static List<Preset> presets = null;

    private GlobalPresets() {
    }

    /** Which parts of a preset to save or apply. */
    public record Parts(boolean tool, boolean placement, boolean mask, boolean block) {
        public boolean any() {
            return this.tool || this.placement || this.mask || this.block;
        }
    }

    /** One saved preset. {@code data} holds only the parts that were ticked when it was saved. */
    public static final class Preset {
        private final String name;
        private final Path path;
        private final CompoundTag data;
        private CustomBlockState iconBlock;
        private boolean iconResolved;

        Preset(String name, Path path, CompoundTag data) {
            this.name = name;
            this.path = path;
            this.data = data;
        }

        public String name() {
            return this.name;
        }

        public Path path() {
            return this.path;
        }

        public CompoundTag data() {
            return this.data;
        }

        public boolean hasTool() {
            return this.data.contains("Tool");
        }

        public boolean hasPlacement() {
            return this.data.contains("Placement") || NbtCompat.compoundOrEmpty(this.data, "Tool").contains("Addon");
        }

        public boolean hasMask() {
            return this.data.contains("Mask");
        }

        public boolean hasBlock() {
            return this.data.contains("ActiveBlock");
        }

        public String toolName() {
            if (this.hasTool()) {
                return NbtCompat.stringOr(NbtCompat.compoundOrEmpty(this.data, "Tool"), "Name", "?");
            }
            return NbtCompat.stringOr(NbtCompat.compoundOrEmpty(this.data, "Placement"), "Name", "?");
        }

        /** The tool this preset belongs to (from the brush or placement part), or null. */
        public Tool tool() {
            CompoundTag tag = this.hasTool()
                ? NbtCompat.compoundOrEmpty(this.data, "Tool")
                : NbtCompat.compoundOrEmpty(this.data, "Placement");
            return findTool(NbtCompat.stringOr(tag, "Id", ""), NbtCompat.stringOr(tag, "Class", ""),
                NbtCompat.stringOr(tag, "Name", ""));
        }

        /** Block shown on the preset's tile: first block of the brush, otherwise the saved active block. */
        public CustomBlockState iconBlock() {
            if (!this.iconResolved) {
                this.iconResolved = true;
                String block = findFirstBlock(
                    NbtCompat.compoundOrEmpty(NbtCompat.compoundOrEmpty(this.data, "Tool"), "Settings"));
                if (block == null) {
                    block = NbtCompat.stringOr(this.data, "ActiveBlock", null);
                }
                if (block != null) {
                    try {
                        this.iconBlock = ServerCustomBlocks.deserialize(block);
                    } catch (Exception ignored) {
                        this.iconBlock = null;
                    }
                }
            }
            return this.iconBlock;
        }

        public String describe() {
            StringBuilder parts = new StringBuilder();
            if (this.hasTool()) {
                parts.append(this.toolName());
            }
            if (this.hasPlacement()) {
                parts.append(parts.isEmpty() ? "" : " + ").append("placement");
            }
            if (this.hasMask()) {
                parts.append(parts.isEmpty() ? "" : " + ").append("mask");
            }
            if (this.hasBlock()) {
                parts.append(parts.isEmpty() ? "" : " + ").append("block");
            }
            return parts.toString();
        }
    }

    // ---------------------------------------------------------------- list / delete

    public static List<Preset> list() {
        dev.axiomutilities.AxiomUtilities.migrateOldConfig();
        if (presets == null) {
            reload();
        }
        return presets;
    }

    public static void reload() {
        List<Preset> result = new ArrayList<>();
        if (Files.isDirectory(DIR)) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(DIR, "*.nbt")) {
                for (Path file : stream) {
                    try {
                        // 1.20.5+ reads from a Path with an explicit NbtAccounter; 1.20.1 only has the File overload.
                        CompoundTag tag;
                        //? if >=1.20.5 {
                        tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
                        //?} else {
                        /*tag = NbtIo.readCompressed(file.toFile());
                         *///?}
                        String name = NbtCompat.stringOr(tag, "Name", "");
                        if (!name.isEmpty()) {
                            result.add(new Preset(name, file, tag));
                        }
                    } catch (Exception e) {
                        log("Failed to read preset " + file + ": " + e);
                    }
                }
            } catch (Exception e) {
                log("Failed to list presets: " + e);
            }
        }
        result.sort(Comparator.comparing(Preset::name, String.CASE_INSENSITIVE_ORDER));
        presets = result;
    }

    public static Preset find(String name) {
        if (name == null) {
            return null;
        }
        for (Preset preset : list()) {
            if (preset.name().equalsIgnoreCase(name.trim())) {
                return preset;
            }
        }
        return null;
    }

    public static void delete(Preset preset) {
        try {
            Files.deleteIfExists(preset.path());
        } catch (Exception e) {
            log("Failed to delete preset " + preset.path() + ": " + e);
        }
        reload();
    }

    // ---------------------------------------------------------------- save

    /** Saves (or overwrites a preset with the same name). Returns an error message, or null on success. */
    public static String save(String rawName, Tool tool, Parts parts) {
        String name = rawName.trim();
        if (name.isEmpty()) {
            return "Enter a name";
        }
        if (!parts.any()) {
            return "Tick at least one thing to save";
        }

        CompoundTag root = new CompoundTag();
        root.putString("Name", name);

        if (parts.tool() && tool != null) {
            CompoundTag toolTag = toolIdentity(tool);
            CompoundTag settings = new CompoundTag();
            tool.writeSettings(settings);
            toolTag.put("Settings", settings);
            root.put("Tool", toolTag);
        }

        if (parts.placement() && tool != null) {
            CompoundTag placement = toolIdentity(tool);
            PlacementOptions.writeAddonSettings(tool, placement);
            root.put("Placement", placement);
        }

        if (parts.mask()) {
            CompoundTag maskTag = new CompoundTag();
            CompoundTag visual = new CompoundTag();
            ToolMaskWindow.writeSettings(visual);
            maskTag.put("Visual", visual);
            CompoundTag script = new CompoundTag();
            ToolMaskWindow.writeSettingsScript(script);
            maskTag.put("Script", script);
            maskTag.putBoolean("UseScript", MaskManager.useLuaScript);
            maskTag.putInt("Mode", MaskManager.mode[0]);
            maskTag.putBoolean("WindowOpen", EditorWindowType.TOOL_MASKS.isOpen());
            root.put("Mask", maskTag);
        }

        if (parts.block()) {
            try {
                CustomBlockState active = activeBlockHistory().getActive();
                if (active != null) {
                    root.putString("ActiveBlock", ServerCustomBlocks.serialize(active));
                }
            } catch (Exception e) {
                log("Failed to read active block: " + e);
            }
        }

        Preset existing = find(name);
        Path path = existing != null ? existing.path() : DIR.resolve(fileNameFor(name));
        try {
            Files.createDirectories(DIR);
            // 1.20.5+ writes to a Path; 1.20.1 only has the File overload.
            //? if >=1.20.5 {
            NbtIo.writeCompressed(root, path);
            //?} else {
            /*NbtIo.writeCompressed(root, path.toFile());
             *///?}
        } catch (Exception e) {
            log("Failed to save preset: " + e);
            return "Failed to save: " + e.getMessage();
        }
        reload();
        return null;
    }

    private static CompoundTag toolIdentity(Tool tool) {
        CompoundTag tag = new CompoundTag();
        // Custom tools from third-party addons may return a null keybindId (or name):
        // CompoundTag.putString would throw an NPE, so a null Id is simply not written and
        // findTool falls back to Class/Name matching instead.
        String id = tool.keybindId();
        if (id != null) {
            tag.putString("Id", id);
        }
        tag.putString("Class", tool.getClass().getName());
        String name = tool.name();
        tag.putString("Name", name != null ? name : "?");
        return tag;
    }

    // ---------------------------------------------------------------- apply

    /** Applies the ticked parts of a preset. Returns a warning message or null. */
    public static String apply(Preset preset, Parts parts) {
        CompoundTag data = preset.data();
        StringBuilder warnings = new StringBuilder();

        if (parts.tool() && preset.hasTool()) {
            CompoundTag toolTag = NbtCompat.compoundOrEmpty(data, "Tool");
            Tool tool = findTool(NbtCompat.stringOr(toolTag, "Id", ""), NbtCompat.stringOr(toolTag, "Class", ""),
                NbtCompat.stringOr(toolTag, "Name", ""));
            if (tool == null) {
                warnings.append("Tool '").append(NbtCompat.stringOr(toolTag, "Name", "?")).append("' not found. ");
            } else {
                ToolManager.setTool(tool.getClass());
                tool.reset();
                tool.loadSettings(NbtCompat.compoundOrEmpty(toolTag, "Settings").copy());
            }
        }

        if (parts.placement() && preset.hasPlacement()) {
            // 1.2.0 stored placement inside the tool part as "Addon"
            CompoundTag placement = data.contains("Placement")
                ? NbtCompat.compoundOrEmpty(data, "Placement")
                : NbtCompat.compoundOrEmpty(NbtCompat.compoundOrEmpty(data, "Tool"), "Addon");
            CompoundTag identity = data.contains("Placement") ? placement : NbtCompat.compoundOrEmpty(data, "Tool");
            Tool tool = findTool(NbtCompat.stringOr(identity, "Id", ""), NbtCompat.stringOr(identity, "Class", ""),
                NbtCompat.stringOr(identity, "Name", ""));
            if (tool != null) {
                PlacementOptions.loadAddonSettings(tool, placement);
            }
        }

        if (parts.mask() && preset.hasMask()) {
            CompoundTag maskTag = NbtCompat.compoundOrEmpty(data, "Mask");
            boolean useScript = NbtCompat.booleanOr(maskTag, "UseScript", false);
            ToolMaskWindow.loadSettings(NbtCompat.compoundOrEmpty(maskTag, "Visual"));
            ToolMaskWindow.loadSettingsScript(NbtCompat.compoundOrEmpty(maskTag, "Script"));
            MaskManager.useLuaScript = useScript;
            MaskManager.mode[0] = NbtCompat.intOr(maskTag, "Mode", 0);
            // The mask window decides between "Mask" and "Scripting" by its selected tab; switch it.
            setMaskTab(useScript ? 2 : 1);
            if (NbtCompat.booleanOr(maskTag, "WindowOpen", true)) {
                EditorWindowType.TOOL_MASKS.setOpen(true);
            }
        }

        if (parts.block() && preset.hasBlock()) {
            try {
                CustomBlockState state = ServerCustomBlocks.deserialize(NbtCompat.stringOr(data, "ActiveBlock", ""));
                if (state == null) {
                    warnings.append("Block '").append(NbtCompat.stringOr(data, "ActiveBlock", "")).append("' not found. ");
                } else {
                    activeBlockHistory().setActive(state);
                }
            } catch (Exception e) {
                warnings.append("Couldn't set the active block. ");
                log("Failed to set active block: " + e);
            }
        }

        return warnings.isEmpty() ? null : warnings.toString().trim();
    }

    // ---------------------------------------------------------------- view mode

    public static boolean loadGridView() {
        try {
            return Files.isRegularFile(VIEW_FILE) && Files.readString(VIEW_FILE, StandardCharsets.UTF_8).trim().equals("grid");
        } catch (Exception e) {
            return false;
        }
    }

    public static void saveGridView(boolean grid) {
        try {
            Files.createDirectories(DIR);
            Files.writeString(VIEW_FILE, grid ? "grid" : "list", StandardCharsets.UTF_8);
        } catch (Exception e) {
            log("Failed to save view mode: " + e);
        }
    }

    // ---------------------------------------------------------------- helpers

    static Tool findTool(String id, String className) {
        return findTool(id, className, null);
    }

    /**
     * Finds a tool by Class, then by Id, then by Name. Empty or missing identifiers are ignored
     * (custom addon tools can have a {@code null} {@code keybindId()}, which is saved as an absent
     * {@code Id} tag), and every comparison is null-safe on the tool's side, so a misbehaving
     * third-party tool can never crash preset loading with an NPE.
     */
    static Tool findTool(String id, String className, String name) {
        if (className != null && !className.isEmpty()) {
            for (Tool tool : ToolManager.getTools()) {
                if (className.equals(tool.getClass().getName())) {
                    return tool;
                }
            }
        }
        if (id != null && !id.isEmpty()) {
            for (Tool tool : ToolManager.getTools()) {
                if (id.equals(tool.keybindId())) {
                    return tool;
                }
            }
        }
        if (name != null && !name.isEmpty()) {
            for (Tool tool : ToolManager.getTools()) {
                String toolName = tool.name();
                if (toolName != null && toolName.equals(name)) {
                    return tool;
                }
            }
        }
        return null;
    }

    /** Depth-first search for the first string tag called "Block" (how Axiom tools store their block lists). */
    private static String findFirstBlock(Tag tag) {
        if (tag instanceof CompoundTag compound) {
            //? if >=1.21.5 {
            if (compound.get("Block") instanceof StringTag stringTag && !stringTag.value().isEmpty()) {
                return stringTag.value();
            }
            for (String key : compound.keySet()) {
            //?} else {
            /*if (compound.get("Block") instanceof StringTag stringTag && !stringTag.getAsString().isEmpty()) {
                return stringTag.getAsString();
            }
            for (String key : compound.getAllKeys()) {
             *///?}
                String found = findFirstBlock(compound.get(key));
                if (found != null) {
                    return found;
                }
            }
        } else if (tag instanceof ListTag list) {
            for (int i = 0; i < list.size(); i++) {
                String found = findFirstBlock(list.get(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static Field activeBlockHistoryField;
    private static Field switchMaskTabField;

    private static ActiveBlockHistory activeBlockHistory() throws ReflectiveOperationException {
        if (activeBlockHistoryField == null) {
            activeBlockHistoryField = EditorUI.class.getDeclaredField("activeBlockHistory");
            activeBlockHistoryField.setAccessible(true);
        }
        return (ActiveBlockHistory) activeBlockHistoryField.get(null);
    }

    private static void setMaskTab(int tab) {
        try {
            if (switchMaskTabField == null) {
                switchMaskTabField = ToolMaskWindow.class.getDeclaredField("switchMaskTab");
                switchMaskTabField.setAccessible(true);
            }
            switchMaskTabField.setInt(null, tab);
        } catch (Exception e) {
            log("Failed to switch mask tab: " + e);
        }
    }

    private static String fileNameFor(String name) {
        String base = name.replaceAll("[^\\p{L}\\p{N} _.-]", "_").trim();
        if (base.isEmpty() || base.startsWith(".")) {
            base = "preset";
        }
        if (base.length() > 48) {
            base = base.substring(0, 48);
        }
        String candidate = base + ".nbt";
        int i = 2;
        while (Files.exists(DIR.resolve(candidate))) {
            candidate = base + " (" + i++ + ").nbt";
        }
        return candidate;
    }

    private static void log(String message) {
        dev.axiomutilities.AxiomUtilities.LOG.warn(message);
    }
}
