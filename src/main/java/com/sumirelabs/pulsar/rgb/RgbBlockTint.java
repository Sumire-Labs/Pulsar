/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.rgb;

import java.nio.ByteOrder;
import java.util.function.BooleanSupplier;

import net.minecraft.client.renderer.BufferBuilder;

/** Tints the vertices one terrain block wrote, whichever dispatcher wrote them. */
public final class RgbBlockTint {

    private RgbBlockTint() {}

    public static boolean render(BufferBuilder buffer, BooleanSupplier draw) {
        if (RgbShaderRuntime.active() || !RgbClient.active() && !RgbClient.skyActive())
            return draw.getAsBoolean();
        int start = buffer.getVertexCount(), token = RgbDrawContext.suppressVertices();
        long generation = ((RgbDynamicVertices) buffer).pulsar$rgbGeneration();
        try {
            boolean result = draw.getAsBoolean();
            RgbClient.vanillaRendered = true;
            var format = buffer.getVertexFormat();
            if (!format.hasColor())
                return result;
            var bytes = buffer.getByteBuffer();
            RgbBuffer offsets = (RgbBuffer) buffer;
            int stride = format.getSize(), colorOffset = format.getColorOffset();
            if (generation != ((RgbDynamicVertices) buffer).pulsar$rgbGeneration())
                start = 0;
            for (int i = start; i < buffer.getVertexCount(); i++) {
                int at = i * stride, color = bytes.getInt(at + colorOffset);
                if (ByteOrder.nativeOrder() == ByteOrder.BIG_ENDIAN)
                    color = Integer.reverseBytes(color);
                int material = color;
                color = RgbClient.tintAbgr(color, bytes.getFloat(at) - offsets.pulsar$xOffset(),
                    bytes.getFloat(at + 4) - offsets.pulsar$yOffset(),
                    bytes.getFloat(at + 8) - offsets.pulsar$zOffset());
                if (format.hasUvOffset(1)) {
                    int uv = at + format.getUvOffsetById(1);
                    color = RgbAmbientFloor.preserve(material, color, Short.toUnsignedInt(bytes.getShort(uv)) / 16f,
                        Short.toUnsignedInt(bytes.getShort(uv + 2)) / 16f);
                }
                bytes.putInt(at + colorOffset,
                    ByteOrder.nativeOrder() == ByteOrder.BIG_ENDIAN ? Integer.reverseBytes(color) : color);
            }
            if (RgbDrawContext.state().active())
                RgbVertexTint.mark(buffer, start, generation);
            return result;
        } finally {
            RgbDrawContext.restoreVertices(token);
        }
    }

}
