package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ui.recomposition.RecompositionRecorder
import kotlin.test.Test
import kotlin.test.assertEquals

/** The merge of `record-max` (outside the recorded steps' package, so the everyday unit run takes it). */
class RecompositionRecordMergeTest {
    private val recorded = "== boards total=10\n4 a\n6 b\n== catalog total=30\n30 c\n== thread total=5\n5 d\n"

    @Test fun eachStepKeepsTheHigherOfTheRecordAndTheRun() {
        val run = "== boards total=12\n12 a\n== catalog total=20\n20 c\n== thread total=5\n4 d\n1 e\n"
        assertEquals(
            "== boards total=12\n12 a\n== catalog total=30\n30 c\n== thread total=5\n4 d\n1 e\n",
            RecompositionRecorder.higherSteps(recorded, run)
        )
    }

    @Test fun theStepsAreTheRunsOwn() {
        // A step the run no longer takes is not kept from the record; the check then says the steps changed.
        val run = "== boards total=1\n1 a\n== scroll total=2\n2 s\n"
        assertEquals("== boards total=10\n4 a\n6 b\n== scroll total=2\n2 s\n", RecompositionRecorder.higherSteps(recorded, run))
    }
}
