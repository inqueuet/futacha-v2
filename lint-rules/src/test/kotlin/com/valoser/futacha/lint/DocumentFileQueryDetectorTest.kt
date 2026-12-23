package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class DocumentFileQueryDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = DocumentFileQueryDetector()
    override fun getIssues(): List<Issue> = listOf(DocumentFileQueryDetector.ISSUE)

    private val documentFile: TestFile = java(
        """
        package androidx.documentfile.provider;
        import android.net.Uri;
        public abstract class DocumentFile {
            public abstract Uri getUri();
            public abstract String getName();
            public abstract String getType();
            public abstract boolean isDirectory();
            public abstract boolean isFile();
            public abstract boolean isVirtual();
            public abstract long length();
            public abstract long lastModified();
            public abstract boolean canRead();
            public abstract boolean canWrite();
            public abstract boolean exists();
            public abstract boolean delete();
            public abstract boolean renameTo(String displayName);
            public abstract DocumentFile createFile(String mimeType, String displayName);
            public abstract DocumentFile[] listFiles();
            public DocumentFile findFile(String displayName) { return null; }
        }
        """,
    ).indented()

    private val uri: TestFile = java(
        """
        package android.net;
        public abstract class Uri {}
        """,
    ).indented()

    /** The code as it was: every question the file system asked of a chosen folder. */
    fun testEveryQuestionIsFound() {
        lint().allowMissingSdk().files(
            documentFile, uri,
            kotlin(
                """
                package app
                import androidx.documentfile.provider.DocumentFile
                fun look(parent: DocumentFile, base: DocumentFile): List<Any?> {
                    val child = parent.findFile("x") ?: return emptyList()
                    val flags = listOf(child.exists(), child.isDirectory, base.canWrite(), child.canRead(), child.isVirtual)
                    val kinds = parent.listFiles().count { it.isFile }
                    return flags + listOf(child.name, child.type, child.length(), child.lastModified(), kinds)
                }
                """,
            ).indented(),
        ).run().expectErrorCount(12)
    }

    fun testTheJavaFormIsFoundToo() {
        lint().allowMissingSdk().files(
            documentFile, uri,
            java(
                """
                package app;
                import androidx.documentfile.provider.DocumentFile;
                class Look {
                    boolean there(DocumentFile file) { return file.exists() && file.getName() != null; }
                }
                """,
            ).indented(),
        ).run().expectErrorCount(2)
    }

    /** What changes a document (and says so by its answer) and what names it are not questions. */
    fun testActionsAndTheAddressAreAllowed() {
        lint().allowMissingSdk().files(
            documentFile, uri,
            kotlin(
                """
                package app
                import androidx.documentfile.provider.DocumentFile
                class Other { val name = "n"; fun exists() = true }
                fun change(parent: DocumentFile, other: Other): Boolean {
                    val made = parent.createFile("text/plain", "x") ?: return false
                    val uri = made.uri
                    return made.renameTo("y") && made.delete() && uri != null && other.exists() && other.name.isNotEmpty()
                }
                """,
            ).indented(),
        ).run().expectClean()
    }
}
