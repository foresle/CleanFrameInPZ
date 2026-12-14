package com.phoresl.cleanframe;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;

/**
 * The Java agent that the game is launched with. As the game loads a hooked class, it inserts a
 * call to {@link FrameCapture} at the start of each hooked method.
 */
public final class Agent implements ClassFileTransformer {
    /** A game method without arguments and the {@link FrameCapture} method it calls first. */
    private record Hook(
            String className, String methodName, String handlerName, String failureConsequence) {
        private static final MethodTypeDesc METHOD_TYPE = MethodTypeDesc.of(ConstantDescs.CD_void);

        boolean matches(MethodModel method) {
            return method.methodName().equalsString(methodName)
                    && method.methodTypeSymbol().equals(METHOD_TYPE);
        }

        String fullName() {
            return className.replace('/', '.') + "." + methodName;
        }
    }

    private static final List<Hook> HOOKS =
            List.of(
                    // The world is already drawn at this point and the UI is not.
                    new Hook(
                            "zombie/gameStates/IngameState",
                            "renderFrameUI",
                            "onRenderFrameUI",
                            "nothing is recorded"),
                    new Hook(
                            "zombie/gameStates/IngameState",
                            "exit",
                            "onIngameStateExit",
                            "videos are not finished when quitting to the main menu"),
                    // Quitting straight to the desktop skips IngameState.exit.
                    new Hook(
                            "zombie/GameWindow",
                            "exit",
                            "onGameExit",
                            "videos are not finished when quitting to the desktop"));

    private static final ClassDesc FRAME_CAPTURE = ClassDesc.of(FrameCapture.class.getName());

    private Agent() {}

    public static void premain(String arguments, Instrumentation instrumentation) {
        instrumentation.addTransformer(new Agent());
    }

    /**
     * Returns the class with the calls inserted, or {@code null} to keep it unchanged.
     *
     * <p>The JVM calls this for every class it loads, so the check for an unhooked class uses no
     * lambda: linking one loads more classes and runs this method again before the first call ends.
     */
    @Override
    public byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classFileBuffer) {
        List<Hook> classHooks = new ArrayList<>();
        for (Hook hook : HOOKS) {
            if (hook.className().equals(className)) {
                classHooks.add(hook);
            }
        }
        if (classHooks.isEmpty()) {
            return null;
        }
        // The JVM drops an exception thrown here without a trace and loads the class unchanged.
        try {
            byte[] transformedClass = insertCalls(loader, classFileBuffer, classHooks);
            for (Hook hook : classHooks) {
                FrameCapture.log("Hooked " + hook.fullName() + ".");
            }
            return transformedClass;
        } catch (RuntimeException exception) {
            for (Hook hook : classHooks) {
                FrameCapture.log(
                        "Can't hook "
                                + hook.fullName()
                                + ", "
                                + hook.failureConsequence()
                                + ": "
                                + exception
                                + ".");
            }
            return null;
        }
    }

    private static byte[] insertCalls(
            ClassLoader loader, byte[] classFileBuffer, List<Hook> classHooks) {
        // Shifted bytecode needs new stack maps, and these need the game's class hierarchy. It is
        // read from the class files, because loading a game class here could load the class that
        // is being changed.
        ClassFile classFile =
                ClassFile.of(
                        ClassFile.ClassHierarchyResolverOption.of(
                                ClassHierarchyResolver.ofResourceParsing(loader)));
        ClassModel classModel = classFile.parse(classFileBuffer);
        ClassTransform transform = ClassTransform.ACCEPT_ALL;
        for (Hook hook : classHooks) {
            if (classModel.methods().stream().noneMatch(hook::matches)) {
                throw new IllegalStateException("The method is missing or takes arguments");
            }
            transform =
                    transform.andThen(
                            ClassTransform.transformingMethodBodies(
                                    hook::matches, callAtStart(hook.handlerName())));
        }
        return classFile.transformClass(classModel, transform);
    }

    private static CodeTransform callAtStart(String handlerName) {
        return new CodeTransform() {
            @Override
            public void atStart(CodeBuilder codeBuilder) {
                codeBuilder.invokestatic(FRAME_CAPTURE, handlerName, Hook.METHOD_TYPE);
            }

            @Override
            public void accept(CodeBuilder codeBuilder, CodeElement element) {
                codeBuilder.with(element);
            }
        };
    }
}
