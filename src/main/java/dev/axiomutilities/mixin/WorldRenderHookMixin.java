package dev.axiomutilities.mixin;

import com.moulberry.axiom.hooks.WorldRenderHook;
import com.moulberry.axiom.render.AxiomWorldRenderContext;
import com.moulberry.axiom.tools.Tool;
import dev.axiomutilities.Eyedropper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Outlines the block under the cursor while the pipette is active, and suppresses the preview of
 * the active tool for the duration of picking: {@code WorldRenderHook.renderHook} invokes
 * {@code ToolManager.getCurrentTool().render(rc)}, which draws the tool's own cursor outline (or
 * preview) around the very block the pipette is about to pick - on top of that our TAIL injection
 * adds the pipette outline, producing a double outline. While picking, clicks never reach the
 * tool anyway ({@code UserAction} is intercepted), so suppressing the tool preview is purely
 * visual and leaves the pipette outline as the single, authoritative overlay.
 */
@Mixin(value = WorldRenderHook.class, remap = false)
public abstract class WorldRenderHookMixin {
    @Inject(method = "renderHook", at = @At("TAIL"), remap = false)
    private static void axiomutilities$pipetteOutline(AxiomWorldRenderContext rc, CallbackInfo ci) {
        Eyedropper.render(rc);
    }

    @Redirect(
        method = "renderHook",
        at = @At(
            value = "INVOKE",
            target = "Lcom/moulberry/axiom/tools/Tool;render(Lcom/moulberry/axiom/render/AxiomWorldRenderContext;)V",
            remap = false
        ),
        remap = false
    )
    private static void axiomutilities$suppressToolPreviewWhilePicking(Tool tool, AxiomWorldRenderContext rc) {
        if (!Eyedropper.isActive()) {
            tool.render(rc);
        }
    }
}
