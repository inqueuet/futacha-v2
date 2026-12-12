package quality

import java.io.File
import java.nio.file.Files
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Phase 14 11-B4: the checks that moved from the root build script into typed tasks still pass on the repository's
 * inventories and still fail on deliberately broken input.
 */
class QualityTasksTest {
    private val repository = File(requireNotNull(System.getProperty("futacha.repositoryRoot")) {
        "futacha.repositoryRoot is set by build-logic/convention/build.gradle.kts"
    })

    private val inventories = listOf(
        "feature-contracts.tsv", "behavior-contracts.tsv", "closed-issue-contracts.tsv", "closed-issue-assertions.tsv",
        "reference-component-audit.tsv", "reference-menu-audit.tsv", "reference-manifest-audit.tsv",
        "reference-theme-audit.tsv", "reference-layout-audit.tsv", "reference-resource-audit.tsv",
        "release-device-matrix.tsv",
    )

    /** A copy of the repository's quality inventories; the evidence they name is read from the repository itself. */
    private fun copyOfRepository(): File {
        val copy = Files.createTempDirectory("quality-tasks").toFile()
        inventories.forEach { name ->
            repository.resolve("quality/$name").copyTo(copy.resolve("quality/$name"))
        }
        return copy
    }

    private fun validateTask(root: File): ValidateQualityContractsTask {
        val project = ProjectBuilder.builder().withProjectDir(root).build()
        return project.tasks.register("validate", ValidateQualityContractsTask::class.java) {
            val quality = project.layout.projectDirectory.dir("quality")
            featureContractsFile.set(quality.file("feature-contracts.tsv"))
            behaviorContractsFile.set(quality.file("behavior-contracts.tsv"))
            closedIssueContractsFile.set(quality.file("closed-issue-contracts.tsv"))
            closedIssueAssertionsFile.set(quality.file("closed-issue-assertions.tsv"))
            referenceComponentAuditFile.set(quality.file("reference-component-audit.tsv"))
            referenceMenuAuditFile.set(quality.file("reference-menu-audit.tsv"))
            referenceManifestAuditFile.set(quality.file("reference-manifest-audit.tsv"))
            referenceThemeAuditFile.set(quality.file("reference-theme-audit.tsv"))
            referenceLayoutAuditFile.set(quality.file("reference-layout-audit.tsv"))
            referenceResourceAuditFile.set(quality.file("reference-resource-audit.tsv"))
            releaseDeviceMatrixFile.set(quality.file("release-device-matrix.tsv"))
            deviceRunbookFile.set(project.layout.projectDirectory.file("docs/device-regression-runbook.md"))
            repositoryRootDirectory.set(repository)
        }.get()
    }

    private fun assertFailsWith(expected: String, block: () -> Unit) {
        try {
            block()
            fail("expected a failure mentioning \"$expected\"")
        } catch (error: Exception) {
            if (error is AssertionError) throw error
            val message = generateSequence(error as Throwable) { it.cause }.mapNotNull { it.message }.joinToString(" | ")
            assertTrue("\"$expected\" not in: $message", expected in message)
        }
    }

    private fun File.editLines(name: String, change: (MutableList<String>) -> Unit) {
        val file = resolve("quality/$name")
        val lines = file.readLines().toMutableList()
        change(lines)
        file.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    @Test fun theRepositoryInventoriesPass() {
        validateTask(copyOfRepository()).validate()
    }

    @Test fun aRowWithAMissingColumnFails() {
        val root = copyOfRepository()
        root.editLines("feature-contracts.tsv") { it[1] = it[1].substringBeforeLast('\t') }
        assertFailsWith("expected 6 tab-separated columns") { validateTask(root).validate() }
    }

    @Test fun aDuplicateFeatureIdFails() {
        val root = copyOfRepository()
        root.editLines("feature-contracts.tsv") { it.add(it[1]) }
        assertFailsWith("Duplicate feature contract id") { validateTask(root).validate() }
    }

    @Test fun missingEvidenceFails() {
        val root = copyOfRepository()
        root.editLines("feature-contracts.tsv") { lines ->
            val columns = lines[1].split('\t').toMutableList()
            columns[5] = "shared/src/test/kotlin/NoSuchTest.kt"
            lines[1] = columns.joinToString("\t")
        }
        assertFailsWith("references missing evidence") { validateTask(root).validate() }
    }

    @Test fun aReleaseMatrixRowWithoutTheR8BuildFails() {
        val root = copyOfRepository()
        root.editLines("release-device-matrix.tsv") { lines ->
            val index = lines.indexOfFirst { "\tANDROID\t" in it }
            lines[index] = lines[index].replace(",R8_RELEASE", "").replace("R8_RELEASE,", "")
        }
        assertFailsWith("must open the R8-minified release build") { validateTask(root).validate() }
    }

    private fun readinessTask(root: File, evidence: String?): VerifyReleaseReadinessTask {
        val project = ProjectBuilder.builder().withProjectDir(root).build()
        return project.tasks.register("readiness", VerifyReleaseReadinessTask::class.java) {
            matrixFile.set(project.layout.projectDirectory.file("quality/release-device-matrix.tsv"))
            if (evidence != null) releaseEvidenceFile.set(evidence)
            repositoryRootDirectory.set(project.layout.projectDirectory)
        }.get()
    }

    @Test fun releaseReadinessWithoutEvidenceFails() {
        assertFailsWith("Missing -PreleaseEvidenceFile") { readinessTask(copyOfRepository(), null).verify() }
    }

    @Test fun releaseReadinessWithAWrongHeaderFails() {
        val root = copyOfRepository()
        root.resolve("results.tsv").writeText("id\tsha\tresult\tevidence\n")
        assertFailsWith("Release evidence header must be") { readinessTask(root, "results.tsv").verify() }
    }

    @Test fun releaseReadinessFailsWhenGitFails() {
        // Every matrix id PASSes, but the folder is not a git repository: git status exits non-zero, and that must
        // fail the check instead of reading as a clean worktree (K-6).
        val root = copyOfRepository()
        val ids = root.resolve("quality/release-device-matrix.tsv").readLines().drop(1).filter { it.isNotBlank() }
            .map { it.substringBefore('\t') }
        root.resolve("results.tsv").writeText(
            (listOf("matrix_id\tbuild_sha\tresult\tevidence") +
                ids.map { "$it\t${"0".repeat(40)}\tPASS\thttps://example.invalid/$it" }).joinToString("\n")
        )
        assertFailsWith("git status --porcelain failed") { readinessTask(root, "results.tsv").verify() }
    }

    // Phase 14 11-B5: the licence notices check, on a small made-up build.
    private fun noticesTask(table: String, artifacts: String): Pair<VerifyLicenseNoticesTask, File> {
        val root = Files.createTempDirectory("license-notices").toFile()
        root.resolve("license-notices.tsv").writeText(table)
        root.resolve("notices.kt").writeText("Coil 3\nOkHttp / Okio\nApache License 2.0 の全文\n")
        root.resolve("artifacts.json").writeText(artifacts)
        val project = ProjectBuilder.builder().withProjectDir(root).build()
        val task = project.tasks.register("notices", VerifyLicenseNoticesTask::class.java) {
            artifactReports.from(root.resolve("artifacts.json"))
            noticeTable.set(root.resolve("license-notices.tsv"))
            noticesSource.set(root.resolve("notices.kt"))
            report.set(root.resolve("report.txt"))
        }.get()
        return task to root
    }

    private val table = "pattern\tnotice\tnamed\nio.coil-kt.coil3:*\tCoil 3\tyes\n" +
        "com.squareup.okhttp3:*\tOkHttp / Okio\tyes\norg.jetbrains:annotations\tApache License 2.0 の全文\tno\n"

    private fun artifacts(vararg coordinates: String) = coordinates.joinToString(",", "[", "]") {
        val (group, artifact) = it.split(':')
        """{"groupId":"$group","artifactId":"$artifact","version":"1.0","spdxLicenses":[]}"""
    }

    @Test fun everyPackagedLibraryWithANoticePasses() {
        val (task, root) = noticesTask(table, artifacts("io.coil-kt.coil3:coil", "com.squareup.okhttp3:okhttp", "org.jetbrains:annotations"))
        task.verify()
        assertTrue(root.resolve("report.txt").readText().contains("org.jetbrains:annotations"))
    }

    @Test fun aPackagedLibraryWithoutANoticeFails() {
        val (task, _) = noticesTask(
            table,
            artifacts("io.coil-kt.coil3:coil", "com.squareup.okhttp3:okhttp", "org.jetbrains:annotations", "com.example:forgotten")
        )
        assertFailsWith("com.example:forgotten is packaged but no row") { task.verify() }
    }

    @Test fun aRowThatCoversNothingFails() {
        val (task, _) = noticesTask(table, artifacts("io.coil-kt.coil3:coil", "org.jetbrains:annotations"))
        assertFailsWith("com.squareup.okhttp3:* matches no packaged library") { task.verify() }
    }

    @Test fun aNoticeTextThatIsGoneFails() {
        val (task, _) = noticesTask(
            table + "com.example:*\tGone Library\tyes\n",
            artifacts("io.coil-kt.coil3:coil", "com.squareup.okhttp3:okhttp", "org.jetbrains:annotations", "com.example:lib")
        )
        assertFailsWith("the notices do not contain \"Gone Library\"") { task.verify() }
    }

    @Test fun theRepositoryNoticeTableNamesOnlyTextsTheNoticesContain() {
        val notices = repository.resolve("shared/src/main/kotlin/ui/toshiaki/ToshiakiReferenceInfoData.kt").readText()
        repository.resolve("quality/license-notices.tsv").readLines().drop(1)
            .filter { it.isNotBlank() && !it.startsWith("# ") }
            .forEach { assertTrue(it, it.split('\t')[1] in notices) }
    }
}
