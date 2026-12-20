/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.sumirelabs.pulsar.rgb.RgbDrawContext;
import com.sumirelabs.pulsar.rgb.RgbDynamicVertices;
import com.sumirelabs.pulsar.rgb.RgbVertexTint;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.tileentity.TileEntity;

@Mixin(TileEntityRendererDispatcher.class)
public abstract class MixinRgbTileRenderer {

    @Shadow(remap = false) private Tessellator batchBuffer;
    @Shadow(remap = false) private boolean drawingBatch;
    @org.spongepowered.asm.mixin.Unique
    private static int pulsar$enter(TileEntity tile, int destroy, boolean batch, boolean field) {
        if ((!RgbDrawContext.state().worldPass() && destroy < 0) || tile.getWorld() != Minecraft.getMinecraft().world)
            return 0;
        var pos = tile.getPos();
        if (batch)
            return RgbDrawContext.enterVertices(tile, pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5);
        // The dispatcher hands the renderer the tile position minus the static camera origin, in this modelview.
        if (field)
            return RgbDrawContext.enterBlock(tile, pos.getX(), pos.getY(), pos.getZ(),
                pos.getX() - TileEntityRendererDispatcher.staticPlayerX,
                pos.getY() - TileEntityRendererDispatcher.staticPlayerY,
                pos.getZ() - TileEntityRendererDispatcher.staticPlayerZ);
        return RgbDrawContext.enter(tile, pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5);
    }
    @WrapMethod(method = "render(Lnet/minecraft/tileentity/TileEntity;FI)V")
    private void pulsar$tileBatch(TileEntity tile, float partial, int destroy, Operation<Void> original) {
        boolean batch = drawingBatch && tile.hasFastRenderer();
        BufferBuilder buffer = batch ? batchBuffer.getBuffer() : null;
        int start = batch ? buffer.getVertexCount() : 0;
        long generation = batch ? ((RgbDynamicVertices) buffer).pulsar$rgbGeneration() : 0;
        var dispatcher = (TileEntityRendererDispatcher) (Object) this;
        // Only tiles the dispatcher goes on to draw pay for the corner samples of a tint field. Global
        // renderers reach far outside their block, where a plane fitted to the block would extrapolate.
        boolean field = !batch && tile.getDistanceSq(dispatcher.entityX, dispatcher.entityY,
            dispatcher.entityZ) < tile.getMaxRenderDistanceSquared();
        if (field) {
            TileEntitySpecialRenderer<TileEntity> renderer = dispatcher.getRenderer(tile);
            field = renderer != null && !renderer.isGlobalRenderer(tile);
        }
        int token = pulsar$enter(tile, destroy, batch, field);
        try {
            original.call(tile, partial, destroy);
            if (batch)
                RgbVertexTint.apply(buffer, start, generation, RgbDrawContext.state());
        } finally {
            RgbDrawContext.close(token);
        }
    }
    @WrapMethod(method = "render(Lnet/minecraft/tileentity/TileEntity;DDDFIF)V")
    private void pulsar$tileDraw(TileEntity tile, double x, double y, double z, float partial, int destroy, float alpha,
        Operation<Void> original) {
        int token = pulsar$enter(tile, destroy, false, false);
        try {
            original.call(tile, x, y, z, partial, destroy, alpha);
        } finally {
            RgbDrawContext.close(token);
        }
    }

}
