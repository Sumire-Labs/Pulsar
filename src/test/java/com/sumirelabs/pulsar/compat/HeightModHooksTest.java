/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.compat;

import java.lang.reflect.Modifier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodNode;

import com.sumirelabs.pulsar.util.WorldHeightContext;

import net.minecraft.world.World;

import static org.junit.jupiter.api.Assertions.*;

/** Height mods rewrite some of Pulsar's code. When it changes its shape, they leave the world dark outside 0..255. */
class HeightModHooksTest {

    @Test
    void cavesCliffsBackportFindsTwoReturns() throws Exception {
        int returns = 0;
        for (AbstractInsnNode node : code("util/WorldUtil", "getHeightContext"))
            if (node.getOpcode() == Opcodes.ARETURN)
                returns++;
        assertEquals(2, returns);
    }

    @ParameterizedTest
    @ValueSource(strings = {"getLightFor", "getLightSubtracted"})
    void cavesCliffsBackportFindsTheStorageRead(String method) throws Exception {
        int reads = 0;
        for (AbstractInsnNode node : code("mixin/MixinChunk", method)) {
            if (!(node instanceof FieldInsnNode field) || !field.name.equals("storageArrays"))
                continue;
            for (int opcode : new int[]{Opcodes.ILOAD, Opcodes.ICONST_4, Opcodes.ISHR, Opcodes.AALOAD})
                assertEquals(opcode, (node = node.getNext()).getOpcode());
            reads++;
        }
        assertEquals(1, reads);
    }

    @Test
    void farmersFutureDelightFindsTheMethodsItCalls() throws Exception {
        var others = DepthsUpdateBridge.class.getMethod("getHeightContext", World.class);
        var own = WorldHeightContext.class.getMethod("mapped", int.class, int.class, int[].class);
        assertTrue(Modifier.isStatic(others.getModifiers()) && Modifier.isStatic(own.getModifiers()));
        assertSame(WorldHeightContext.class, others.getReturnType());
        assertSame(WorldHeightContext.class, own.getReturnType());
    }

    private static AbstractInsnNode[] code(String type, String name) throws Exception {
        ClassNode node = new ClassNode();
        try (var bytes = HeightModHooksTest.class.getResourceAsStream("/com/sumirelabs/pulsar/" + type + ".class")) {
            new ClassReader(bytes.readAllBytes()).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        for (MethodNode method : node.methods)
            if (method.name.equals(name))
                return method.instructions.toArray();
        throw new AssertionError(type + " has no " + name);
    }

}
