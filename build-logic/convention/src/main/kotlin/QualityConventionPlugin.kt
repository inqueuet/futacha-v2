import org.gradle.api.Plugin
import org.gradle.api.Project
import quality.ValidateQualityContractsTask
import quality.VerifyLicenseNoticesTask
import quality.VerifyReleaseReadinessTask

/**
 * Phase 14 11-B4: the root project's inventory and release-readiness checks, as typed tasks (they were hand-written
 * doLast blocks in the root build script). Applied to the root project only.
 */
class QualityConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        val root = target.layout.projectDirectory
        val validate = target.tasks.register("validateQualityContracts", ValidateQualityContractsTask::class.java) {
            group = "verification"
            description = "Validates the user-visible feature and closed-issue regression inventories."
            val quality = root.dir("quality")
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
            // docs/device-regression-runbook.md is private (not in the public source); an input only when present.
            val deviceRunbook = root.file("docs/device-regression-runbook.md")
            deviceRunbookFile.set(deviceRunbook)
            if (deviceRunbook.asFile.isFile) optionalInputs.from(deviceRunbook)
            repositoryRootDirectory.set(root)
        }
        target.tasks.register("verifyReleaseReadiness", VerifyReleaseReadinessTask::class.java) {
            group = "verification"
            description = "Fails unless every required emulator, simulator, and physical-device cell passed for the current commit."
            dependsOn(validate)
            matrixFile.set(root.file("quality/release-device-matrix.tsv"))
            releaseEvidenceFile.set(target.providers.gradleProperty("releaseEvidenceFile"))
            repositoryRootDirectory.set(root)
        }
        // Phase 14 11-B5: every library the phone and watch release builds package has its in-app notice.
        target.tasks.register("verifyLicenseNotices", VerifyLicenseNoticesTask::class.java) {
            group = "verification"
            description = "Fails when a packaged library is not accounted for in the in-app licence notices."
            listOf("app-android", "app-wear").forEach { app ->
                dependsOn(":$app:licenseeAndroidRelease")
                artifactReports.from(root.file("$app/build/reports/licensee/androidRelease/artifacts.json"))
            }
            noticeTable.set(root.file("quality/license-notices.tsv"))
            noticesSource.set(root.file("shared/src/main/kotlin/ui/toshiaki/ToshiakiReferenceInfoData.kt"))
            report.set(target.layout.buildDirectory.file("reports/license-notices.txt"))
        }
    }
}
