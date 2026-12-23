package com.valoser.futacha.lint

import com.android.tools.lint.client.api.IssueRegistry
import com.android.tools.lint.client.api.Vendor
import com.android.tools.lint.detector.api.CURRENT_API
import com.android.tools.lint.detector.api.Issue

/** The project's own Lint checks. Each one has a rule in CLAUDE.md (docs/claude-md-rule-checks.md says which). */
class FutachaIssueRegistry : IssueRegistry() {
    override val issues: List<Issue> = listOf(
        OpenedValueOfAWaitDetector.ISSUE,
        UnboundedSavedStateDetector.ISSUE,
        UncheckedPreferencesCommitDetector.ISSUE,
        UncheckedPreferencesCommitDetector.OUTSIDE_ITS_PART,
        CuttableSavedTextDetector.ISSUE,
        RawTextCutDetector.ISSUE,
        DroppedOutcomeOfARequestDetector.ISSUE,
        FailureReadOnlyOnSuccessDetector.ISSUE,
        CutFieldEditDetector.ISSUE,
        DocumentFileQueryDetector.ISSUE,
        ScreenLoopWhileStoppedDetector.ISSUE,
        StaleCaptureInEffectDetector.ISSUE,
        FreshValueFromRememberDetector.ISSUE,
        OffMainOnlyCallDetector.ISSUE,
        UnguardedCleanupDetector.ISSUE,
        WorkOutlivingTheScreenDetector.ISSUE,
        SuspendInRunCatchingDetector.ISSUE,
        CollectWhileStoppedDetector.ISSUE,
    )
    override val api: Int = CURRENT_API
    override val minApi: Int = 14
    override val vendor: Vendor = Vendor(vendorName = "futacha", identifier = "futacha-lint-rules")
}
