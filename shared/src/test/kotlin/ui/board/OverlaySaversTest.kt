package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.ui.board.boards.BoardManagementOverlayState
import com.valoser.futacha.shared.ui.board.catalog.CatalogOverlayState
import kotlin.test.Test
import kotlin.test.assertEquals

/** Every dialog of the catalog and the board list, open when the process ended, is open again; each flag on its own. */
class OverlaySaversTest {
    private val scope = SaverScope { true }

    private fun <T> back(saver: Saver<T, Any>, value: T): T? = with(saver) { scope.save(value) }?.let(saver::restore)

    /** One value per Boolean of [type]'s constructor, with that one set; a flag added later is tried by itself. */
    private inline fun <reified T : Any> oneFlagEach(): Map<String, T> {
        val constructor = T::class.java.declaredConstructors.filter { made -> made.parameterTypes.none { it.name.endsWith("DefaultConstructorMarker") } }
            .maxBy { it.parameterCount }
        val fields = T::class.java.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        assertEquals(constructor.parameterCount, fields.size)
        return fields.indices.filter { fields[it].type == Boolean::class.javaPrimitiveType }.associate { at ->
            val arguments = Array<Any?>(fields.size) { index -> if (fields[index].type == Boolean::class.javaPrimitiveType) index == at else null }
            fields[at].name to constructor.newInstance(*arguments) as T
        }
    }

    @Test fun theCatalogsDialogsComeBack() {
        val each = oneFlagEach<CatalogOverlayState>()
        assertEquals(12, each.size)
        each.forEach { (name, open) ->
            // The results are read again: their sheet comes back as the question.
            val expected = if (name == "isPastSearchSheetVisible") CatalogOverlayState(showPastThreadSearchDialog = true) else open
            assertEquals(expected, back(CatalogOverlayState.Saver, open), name)
        }
        assertEquals(CatalogOverlayState(), back(CatalogOverlayState.Saver, CatalogOverlayState()))
    }

    @Test fun theBoardListsDialogsComeBackButNoDeletionAsksByItself() {
        oneFlagEach<BoardManagementOverlayState>().forEach { (name, open) -> assertEquals(open, back(BoardManagementOverlayState.Saver, open), name) }
        val asking = BoardManagementOverlayState(boardToDelete = BoardSummary("b", "b", "", "https://may.2chan.net/b/", ""))
        assertEquals(BoardManagementOverlayState(), back(BoardManagementOverlayState.Saver, asking))
    }
}
