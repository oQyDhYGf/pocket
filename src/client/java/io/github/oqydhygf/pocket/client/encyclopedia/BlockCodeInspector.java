package io.github.oqydhygf.pocket.client.encyclopedia;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** A bounded analysis of effective handlers and application helper calls; never executes them. */
public final class BlockCodeInspector {
    public record Handlers(
            String neighbor, String shape, boolean changesMovement, boolean readable) {}

    private enum Effect {
        NONE,
        MOVEMENT,
        UNKNOWN
    }

    private record Call(String owner, String name, String descriptor, int opcode) {}

    private static final int MAX_VISITED_METHODS = 128;
    private static final Set<String> MOVEMENT_METHODS =
            Set.of(
                    "setDeltaMovement",
                    "makeStuckInBlock",
                    "push",
                    "setSpeed",
                    "onAboveBubbleColumn",
                    "onInsideBubbleColumn");
    private final Map<Class<?>, Handlers> cache = new HashMap<>();
    private final Map<Class<?>, Map<String, List<Call>>> classCalls = new HashMap<>();

    public Handlers inspect(Class<?> type) {
        return cache.computeIfAbsent(type, this::read);
    }

    private Handlers read(Class<?> type) {
        String neighbor, shape;
        try {
            neighbor = handlerOwner(type, "neighborChanged");
            shape = handlerOwner(type, "updateShape");
        } catch (RuntimeException | LinkageError failure) {
            // Listing a modded class's methods fails when one names a class that is not
            // installed, such as one from another mod it only works with.
            return new Handlers("", "", false, false);
        }
        Effect effect = Effect.NONE;
        Set<Call> visited = new HashSet<>();
        try {
            for (Class<?> base : List.of(BlockBehaviour.class, Block.class)) {
                for (Method method : base.getDeclaredMethods()) {
                    if (!Set.of("entityInside", "stepOn").contains(method.getName())
                            || method.isSynthetic()) continue;
                    Method effective =
                            effectiveMethod(
                                    type, method.getName(), Type.getMethodDescriptor(method));
                    if (effective == null) continue;
                    Effect next =
                            changesMovement(
                                    new Call(
                                            internalName(effective.getDeclaringClass()),
                                            effective.getName(),
                                            Type.getMethodDescriptor(effective),
                                            Opcodes.INVOKESPECIAL),
                                    type,
                                    visited);
                    if (next == Effect.MOVEMENT) return new Handlers(neighbor, shape, true, true);
                    if (next == Effect.UNKNOWN) effect = Effect.UNKNOWN;
                }
            }
            return new Handlers(neighbor, shape, false, effect != Effect.UNKNOWN);
        } catch (IOException | RuntimeException | LinkageError failure) {
            return new Handlers(neighbor, shape, false, false);
        }
    }

    private static String handlerOwner(Class<?> type, String name) {
        for (Method root : BlockBehaviour.class.getDeclaredMethods()) {
            if (!root.getName().equals(name) || root.isSynthetic()) continue;
            Method effective = effectiveMethod(type, name, Type.getMethodDescriptor(root));
            if (effective != null && effective.getDeclaringClass() != BlockBehaviour.class) {
                return effective.getDeclaringClass().getSimpleName() + "." + name;
            }
        }
        return "";
    }

    private static Method effectiveMethod(Class<?> type, String name, String descriptor) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.getName().equals(name)
                        && Type.getMethodDescriptor(method).equals(descriptor)) return method;
            }
        }
        return null;
    }

    private static String internalName(Class<?> type) {
        return type.getName().replace('.', '/');
    }

    private Map<String, List<Call>> readCalls(Class<?> type) throws IOException {
        Map<String, List<Call>> cached = classCalls.get(type);
        if (cached != null) return cached;
        Map<String, List<Call>> methods = new HashMap<>();
        try (InputStream stream = type.getResourceAsStream("/" + internalName(type) + ".class")) {
            if (stream == null) throw new IOException("Missing class bytes: " + type.getName());
            new ClassReader(stream)
                    .accept(
                            new ClassVisitor(Opcodes.ASM9) {
                                @Override
                                public MethodVisitor visitMethod(
                                        int access,
                                        String name,
                                        String descriptor,
                                        String signature,
                                        String[] exceptions) {
                                    List<Call> calls = new ArrayList<>();
                                    methods.put(name + descriptor, calls);
                                    return new MethodVisitor(Opcodes.ASM9) {
                                        @Override
                                        public void visitMethodInsn(
                                                int opcode,
                                                String owner,
                                                String called,
                                                String desc,
                                                boolean isInterface) {
                                            calls.add(new Call(owner, called, desc, opcode));
                                        }

                                        @Override
                                        public void visitInvokeDynamicInsn(
                                                String name,
                                                String descriptor,
                                                Handle bootstrap,
                                                Object... arguments) {
                                            for (Object argument : arguments) {
                                                if (argument instanceof Handle handle) {
                                                    int opcode =
                                                            handle.getTag()
                                                                            == Opcodes
                                                                                    .H_INVOKESTATIC
                                                                    ? Opcodes.INVOKESTATIC
                                                                    : handle.getTag()
                                                                                    == Opcodes
                                                                                            .H_INVOKESPECIAL
                                                                            ? Opcodes.INVOKESPECIAL
                                                                            : Opcodes.INVOKEVIRTUAL;
                                                    calls.add(
                                                            new Call(
                                                                    handle.getOwner(),
                                                                    handle.getName(),
                                                                    handle.getDesc(),
                                                                    opcode));
                                                }
                                            }
                                        }
                                    };
                                }
                            },
                            ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        classCalls.put(type, methods);
        return methods;
    }

    private Effect changesMovement(Call call, Class<?> blockType, Set<Call> visited)
            throws IOException {
        if (!visited.add(call)) return Effect.NONE;
        if (visited.size() > MAX_VISITED_METHODS) return Effect.UNKNOWN;
        if (call.owner().startsWith("net/minecraft/world/entity/")
                && MOVEMENT_METHODS.contains(call.name())) {
            return Effect.MOVEMENT;
        }
        Class<?> owner;
        try {
            owner =
                    Class.forName(
                            call.owner().replace('/', '.'), false, blockType.getClassLoader());
        } catch (ClassNotFoundException | LinkageError failure) {
            return Effect.UNKNOWN;
        }
        // Vanilla/platform library calls are outside this analysis. Application helpers are
        // followed.
        if (!BlockBehaviour.class.isAssignableFrom(owner)
                && (call.owner().startsWith("java/")
                        || call.owner().startsWith("javax/")
                        || call.owner().startsWith("net/minecraft/")
                        || call.owner().startsWith("com/mojang/")
                        || call.owner().startsWith("it/unimi/dsi/fastutil/")
                        || call.owner().startsWith("com/google/common/")
                        || call.owner().startsWith("org/apache/commons/"))) return Effect.NONE;
        Class<?> receiver =
                call.opcode() != Opcodes.INVOKESPECIAL
                                && call.opcode() != Opcodes.INVOKESTATIC
                                && owner.isAssignableFrom(blockType)
                        ? blockType
                        : owner;
        if (call.name().equals("<init>")) {
            List<Call> constructor = readCalls(owner).get("<init>" + call.descriptor());
            return constructor == null ? Effect.UNKNOWN : effects(constructor, blockType, visited);
        }
        Method method = effectiveMethod(receiver, call.name(), call.descriptor());
        if (method == null
                || Modifier.isAbstract(method.getModifiers())
                || Modifier.isNative(method.getModifiers())) return Effect.UNKNOWN;
        // An application interface or overridable helper has no statically known receiver.
        if (call.opcode() != Opcodes.INVOKESTATIC
                && call.opcode() != Opcodes.INVOKESPECIAL
                && !owner.isAssignableFrom(blockType)
                && !Modifier.isFinal(owner.getModifiers())
                && !Modifier.isFinal(method.getModifiers())) return Effect.UNKNOWN;
        List<Call> calls =
                readCalls(method.getDeclaringClass()).get(method.getName() + call.descriptor());
        if (calls == null)
            return Effect.UNKNOWN; // A transformed method absent from resource bytes.
        return effects(calls, blockType, visited);
    }

    private Effect effects(List<Call> calls, Class<?> blockType, Set<Call> visited)
            throws IOException {
        Effect result = Effect.NONE;
        for (Call next : calls) {
            Effect effect = changesMovement(next, blockType, visited);
            if (effect == Effect.MOVEMENT) return effect;
            if (effect == Effect.UNKNOWN) result = effect;
        }
        return result;
    }
}
