package com.valoser.futacha.instrumentation;

import com.android.build.api.instrumentation.AsmClassVisitorFactory;
import com.android.build.api.instrumentation.ClassContext;
import com.android.build.api.instrumentation.ClassData;
import com.android.build.api.instrumentation.InstrumentationParameters;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Compose's own fix of 1.14.0-alpha01 (change I173fe, b/569219194), put into the stable runtime 1.13.1.
 *
 * GapComposer.updateNodeCountOverrides carries a changed number of children up to the group that holds them. A node is
 * one child of its parent however many it holds, but 1.13.1 told the parent's table of positions first and only then
 * stopped at the node. With a part before it that was replaced in the same pass, everything after the node was then
 * moved or removed at a wrong place: a NullPointerException in LayoutNode.onChildRemoved (a picture page reused by the
 * viewer's pager), or a wrong child removed. Any screen of that shape can meet it, on an ordinary redraw too.
 *
 * The one line added stops at the node before the table is told. Remove this with its plugin once the stable runtime has
 * the fix: the build then fails here and says so. ComposeNodeCountTest in :shared tries the shapes.
 */
public abstract class ComposeNodeCountFixFactory
        implements AsmClassVisitorFactory<InstrumentationParameters.None> {
    private static final String TARGET = "androidx.compose.runtime.GapComposer";
    private static final String COMPOSER = "androidx/compose/runtime/GapComposer";
    private static final String READER = "androidx/compose/runtime/composer/gapbuffer/SlotReader";
    /** The runtime whose bytecode the added line was written for: its local 5 is the group being told. */
    public static final String VERIFIED_RUNTIME_ANDROID_VERSION = "1.13.1";
    private static final int CURRENT_GROUP = 5;

    /** A renamed class is never visited, so the count below cannot see it: the version is checked as well. */
    public static void requireVerifiedRuntime(String strictVersion) {
        if (!VERIFIED_RUNTIME_ANDROID_VERSION.equals(strictVersion)) {
            throw new IllegalStateException("The Compose node count fix was written for runtime "
                    + VERIFIED_RUNTIME_ANDROID_VERSION + " but composeRuntimeGuard is strictly '" + strictVersion
                    + "'. From 1.14.0 the runtime has the fix itself: remove the plugin. Otherwise verify the method again.");
        }
    }

    @Override public boolean isInstrumentable(ClassData data) {
        return TARGET.equals(data.getClassName());
    }

    @Override public ClassVisitor createClassVisitor(ClassContext context, ClassVisitor next) {
        return new ClassVisitor(Opcodes.ASM9, next) {
            private int added;

            @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                    String signature, String[] exceptions) {
                MethodVisitor downstream = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (!name.equals("updateNodeCountOverrides") || !descriptor.equals("(II)V")) return downstream;
                return new MethodVisitor(Opcodes.ASM9, downstream) {
                    private int lastLoaded = -1;
                    private int beforeLast = -1;
                    private boolean tableTold;

                    @Override public void visitVarInsn(int opcode, int variable) {
                        if (opcode == Opcodes.ILOAD) { beforeLast = lastLoaded; lastLoaded = variable; }
                        super.visitVarInsn(opcode, variable);
                    }

                    @Override public void visitMethodInsn(int opcode, String owner, String method,
                            String desc, boolean isInterface) {
                        if (owner.equals("androidx/compose/runtime/GapPending") && method.equals("updateNodeCount")) {
                            tableTold = true;
                        }
                        // Already asked before the table is told: the runtime has the fix.
                        if (!tableTold && owner.equals(READER) && method.equals("isNode")) {
                            throw new IllegalStateException("The Compose runtime has the node count fix itself: "
                                    + "remove futacha.compose.node.count.fix.");
                        }
                        super.visitMethodInsn(opcode, owner, method, desc, isInterface);
                        if (owner.equals(COMPOSER) && method.equals("updateNodeCount") && desc.equals("(II)V")
                                && beforeLast == CURRENT_GROUP && !tableTold) {
                            added++;
                            // if (current >= 0 && reader.isNode(current)) return
                            Label goOn = new Label();
                            super.visitVarInsn(Opcodes.ILOAD, CURRENT_GROUP);
                            super.visitJumpInsn(Opcodes.IFLT, goOn);
                            super.visitVarInsn(Opcodes.ALOAD, 0);
                            super.visitFieldInsn(Opcodes.GETFIELD, COMPOSER, "reader", "L" + READER + ";");
                            super.visitVarInsn(Opcodes.ILOAD, CURRENT_GROUP);
                            super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, READER, "isNode", "(I)Z", false);
                            super.visitJumpInsn(Opcodes.IFEQ, goOn);
                            super.visitInsn(Opcodes.RETURN);
                            super.visitLabel(goOn);
                        }
                    }
                };
            }

            @Override public void visitEnd() {
                if (added != 1) {
                    throw new IllegalStateException("The Compose node count fix expected one place in " + TARGET
                            + ", found " + added + ". Review the Compose runtime dependency.");
                }
                super.visitEnd();
            }
        };
    }
}
