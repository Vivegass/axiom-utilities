package dev.axiomutilities.mixin;

import com.moulberry.axiom.editor.ImGuiHelper;
import com.moulberry.axiom.editor.windows.ToolOptionsWindow;
import com.moulberry.axiom.i18n.AxiomI18n;
import com.moulberry.axiom.tools.Tool;
import com.moulberry.axiom.tools.ToolManager;
import dev.axiomutilities.BlockUpdateOptions;
import dev.axiomutilities.PlacementOptions;
import dev.axiomutilities.presets.GlobalPresetsUI;
import imgui.moulberry92.ImGui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Adds the "Utilities" section (Placement / Updates subgroups) below the options of the active tool. */
@Mixin(value = ToolOptionsWindow.class, remap = false)
public abstract class ToolOptionsWindowMixin {
    /** Runs every editor frame (even when the window is closed): pipette hint next to the cursor. */
    @Inject(method = "render", at = @At("HEAD"), remap = false)
    private static void axiomutilities$pipetteHint(CallbackInfo ci) {
        if (dev.axiomutilities.Eyedropper.isActive()) {
            ImGui.setTooltip("Pipette: click a block (Esc to cancel)");
        }
    }

    @Inject(
        method = "render",
        at = @At(
            value = "INVOKE",
            target = "Lcom/moulberry/axiom/tools/Tool;displayImguiOptions()V",
            ordinal = 0,
            shift = At.Shift.AFTER,
            remap = false
        ),
        remap = false
    )
    private static void axiomutilities$renderOption(CallbackInfo ci) {
        Tool tool = ToolManager.getCurrentTool();
        renderUtilities(tool);
        GlobalPresetsUI.render(tool);
    }

    private static void renderUtilities(Tool tool) {
        ImGuiHelper.separatorWithText("Utilities");

        renderPlacementSubgroup(tool);
        renderUpdatesSubgroup();
    }

    private static void renderPlacementSubgroup(Tool tool) {
        boolean offset = PlacementOptions.supportsOffset(tool);
        boolean airLayer = PlacementOptions.supportsAirLayer(tool);
        boolean targeting = PlacementOptions.supportsTargeting(tool);
        if (!offset && !airLayer && !targeting) {
            return;
        }

        ImGui.separatorText("Placement");

        if (offset) {
            boolean enabled = PlacementOptions.isOffsetEnabled(tool);
            if (ImGui.checkbox(AxiomI18n.get("axiom.tool.shape.offset_when_placing") + "##axiomutilities", enabled)) {
                PlacementOptions.setOffsetEnabled(tool, !enabled);
            }
            ImGui.setItemTooltip("Aim at the block next to the face you look at, instead of the block itself");
        }

        if (targeting) {
            boolean fluids = PlacementOptions.isHitFluidsEnabled(tool);
            if (ImGui.checkbox("Target fluids##axiomutilities_fluids", fluids)) {
                PlacementOptions.setHitFluidsEnabled(tool, !fluids);
            }
            ImGui.setItemTooltip("Aim at water and lava surfaces instead of passing through them");

            boolean nonSolid = PlacementOptions.isHitNonSolidEnabled(tool);
            if (ImGui.checkbox("Target non-solid blocks##axiomutilities_nonsolid", nonSolid)) {
                PlacementOptions.setHitNonSolidEnabled(tool, !nonSolid);
            }
            ImGui.setItemTooltip("Aim at grass, flowers and other blocks without collision");
        }

        if (airLayer) {
            boolean enabled = PlacementOptions.isAirLayerEnabled(tool);
            if (ImGui.checkbox("Paint in air next to blocks##axiomutilities_air", enabled)) {
                PlacementOptions.setAirLayerEnabled(tool, !enabled);
            }
            ImGui.setItemTooltip("Paint into the air layer that touches the surface instead of recolouring the surface blocks");

            if (PlacementOptions.isAirLayerEnabled(tool)) {
                int[] thickness = {PlacementOptions.getThickness(tool)};
                if (ImGui.sliderInt("Layer thickness##axiomutilities_thickness", thickness, 1, PlacementOptions.MAX_THICKNESS)) {
                    PlacementOptions.setThickness(tool, thickness[0]);
                }
            }
        }
    }

    private static void renderUpdatesSubgroup() {
        ImGui.separatorText("Updates");

        boolean trigger = BlockUpdateOptions.isTriggerUpdatesEnabled();
        if (ImGui.checkbox("Trigger block updates##axiomutilities_updates", trigger)) {
            BlockUpdateOptions.setTriggerUpdatesEnabled(!trigger);
        }
        ImGui.setItemTooltip(
            "Updates the shapes of neighbouring blocks after every change: removes hanging "
                + "grass, plants and ropes that lost their support and refreshes stairs, fences, "
                + "panes, two-block-tall plants, ... Fully undoable with Ctrl+Z.");

        if (!trigger) {
            return;
        }

        boolean canTick = BlockUpdateOptions.serverCanTickBlocks();
        ImGui.indent();
        boolean tick = BlockUpdateOptions.isTickBlocksEnabled();
        if (canTick) {
            if (ImGui.checkbox("Tick blocks (fluids/gravity)##axiomutilities_tick", tick)) {
                BlockUpdateOptions.setTickBlocksEnabled(!tick);
            }
            ImGui.setItemTooltip(
                "Also triggers fluid flow and falling blocks at the changed positions. "
                    + "Fluid spread and falling blocks are tracked while they happen and are "
                    + "reverted together with the change by Ctrl+Z.");
        } else {
            ImGui.beginDisabled(true);
            ImGui.checkbox("Tick blocks (fluids/gravity)##axiomutilities_tick", tick);
            ImGui.endDisabled();
            ImGui.setItemTooltip(
                "Also triggers fluid flow and falling blocks at the changed positions. "
                    + "Not available: the current server does not support Axiom block ticking.");
        }
        ImGui.unindent();
    }
}
