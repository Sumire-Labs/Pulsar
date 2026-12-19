/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.light.nativeprobe;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import net.minecraft.launchwrapper.IClassTransformer;

/**
 * Structural fixture only, not an OptiFine implementation. G5 removes the
 * vanilla renderQuadsSmooth descriptor in favour of a RenderEnv overload.
 * Rename the vanilla method and its callers to reproduce the missing target
 * without shipping OptiFine classes or changing the fixture's rendering logic.
 */
public final class OptifineRendererShape implements IClassTransformer {

    public byte[] transform(String name, String transformedName, byte[] bytes) {
        if (bytes == null || !transformedName.equals("net.minecraft.client.renderer.BlockModelRenderer"))
            return bytes;
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (var method : node.methods) {
            if (method.name.equals("renderQuadsSmooth"))
                method.name = "fixture$renderQuadsSmooth";
            // ASM 5, which Forge ships, has no Iterable instruction list.
            for (var instruction : method.instructions.toArray()) {
                if (instruction instanceof MethodInsnNode call && call.owner.equals(node.name)
                    && call.name.equals("renderQuadsSmooth"))
                    call.name = "fixture$renderQuadsSmooth";
            }
        }
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

}
