package com.valoser.futacha.instrumentation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.android.build.api.instrumentation.ClassContext;
import com.android.build.api.instrumentation.ClassData;
import com.android.build.api.instrumentation.InstrumentationContext;
import com.android.build.api.instrumentation.InstrumentationParameters;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.gradle.api.provider.Property;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Puts the fix into the exact pinned Compose runtime. What it changes for a screen: ComposeNodeCountTest in :shared. */
public class ComposeNodeCountFixFactoryTest {
    private static final String TARGET = "androidx.compose.runtime.GapComposer";

    @Test public void theNodeIsAskedAboutBeforeTheTableIsTold() throws IOException {
        byte[] original = pinnedClass();
        assertEquals(List.of("updateNodeCount", "GapPending", "isNode"), order(original));
        assertEquals(List.of("updateNodeCount", "isNode", "GapPending", "isNode"), order(instrument(original)));
    }

    @Test public void aRuntimeThatHasTheFixFailsTheBuild() throws IOException {
        byte[] fixed = instrument(pinnedClass());
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> instrument(fixed));
        assertTrue(failure.getMessage(), failure.getMessage().contains("has the node count fix itself"));
    }

    @Test public void aRuntimeOfAnotherShapeFailsTheBuild() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, TARGET.replace('.', '/'), null, "java/lang/Object", null);
        writer.visitEnd();
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> instrument(writer.toByteArray()));
        assertTrue(failure.getMessage().contains("found 0"));
    }

    @Test public void registrationIsBoundToTheVerifiedPin() {
        ComposeNodeCountFixFactory.requireVerifiedRuntime(ComposeNodeCountFixFactory.VERIFIED_RUNTIME_ANDROID_VERSION);
        for (String other : List.of("1.14.0", "1.13.0", "")) {
            assertThrows(IllegalStateException.class, () -> ComposeNodeCountFixFactory.requireVerifiedRuntime(other));
        }
    }

    private static byte[] pinnedClass() throws IOException {
        String entry = TARGET.replace('.', '/') + ".class";
        try (ZipFile aar = new ZipFile(System.getProperty("futacha.guardedRuntimeAar"));
             ZipInputStream classes = new ZipInputStream(aar.getInputStream(aar.getEntry("classes.jar")))) {
            for (ZipEntry next; (next = classes.getNextEntry()) != null; ) {
                if (next.getName().equals(entry)) return classes.readAllBytes();
            }
        }
        throw new AssertionError(entry + " is missing from the pinned Compose runtime AAR");
    }

    private static byte[] instrument(byte[] original) {
        ComposeNodeCountFixFactory factory = new ComposeNodeCountFixFactory() {
            @Override public Property<InstrumentationParameters.None> getParameters() { return null; }
            @Override public InstrumentationContext getInstrumentationContext() { return null; }
        };
        ClassData data = (ClassData) Proxy.newProxyInstance(ClassData.class.getClassLoader(),
                new Class<?>[] {ClassData.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getClassName")) return TARGET;
                    throw new UnsupportedOperationException(method.getName());
                });
        ClassContext context = (ClassContext) Proxy.newProxyInstance(ClassContext.class.getClassLoader(),
                new Class<?>[] {ClassContext.class}, (proxy, method, args) -> data);
        assertTrue(factory.isInstrumentable(data));
        ClassWriter writer = new ClassWriter(0);
        new ClassReader(original).accept(factory.createClassVisitor(context, writer), 0);
        return writer.toByteArray();
    }

    /** The calls of the method that matter, in the order they stand. */
    private static List<String> order(byte[] classFile) {
        List<String> calls = new ArrayList<>();
        new ClassReader(classFile).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                    String signature, String[] exceptions) {
                if (!name.equals("updateNodeCountOverrides")) return null;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override public void visitMethodInsn(int opcode, String owner, String method,
                            String desc, boolean isInterface) {
                        if (owner.endsWith("/GapPending")) calls.add("GapPending");
                        else if (method.equals("updateNodeCount") || method.equals("isNode")) calls.add(method);
                    }
                };
            }
        }, 0);
        return calls;
    }
}
