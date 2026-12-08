package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.ext.list.withParentNamed
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 13 (owner 2026-12-07), 12-S1 (design part 2, 1-4): only MainActivity, behind its stop screen, opens a store.
 * Every other Activity of the app is checked on the syntax tree, not a list of three file names, so a new entry
 * Activity is checked too.
 */
class EntryActivitiesArchitectureTest {
    private val main = Konsist.scopeFromProduction(moduleName = "app-android")
    private val stores = listOf("compatibilityStore", "AndroidCompatibilityStore", "CompatibilityStore", "CompatDatabases.acquire", "StoreFactory")

    @Test fun everyActivityButMainNeverOpensAStore() {
        val activities = main.classes().withParentNamed("Activity", "ComponentActivity", "FragmentActivity", "AppCompatActivity")
        val names = activities.map { it.name }.toSet()
        val today = setOf("MainActivity", "ExternalIntentActivity", "SavedHtmlViewerActivity", "AimogeAuthCallbackActivity")
        assertTrue("the scope finds the app's activities: $names", names.containsAll(today))
        activities.filter { it.name != "MainActivity" }.forEach { activity ->
            val text = activity.containingFile.text
            stores.forEach { store -> assertFalse("${activity.name} must not touch $store", text.contains(store)) }
        }
    }
}
