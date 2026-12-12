package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.*
import kotlin.test.*

class CompatMediaReturnStateTest {
    private val gallery = ClassicHost.Gallery("tab", index = 12, postNo = "13")
    private val viewer = ClassicHost.Viewer("tab", 2, ClassicViewerCaller.GALLERY, postNo = "3")

    @Test fun nestedSettingsHelpAndLicensesKeepTheOriginalGalleryVisit() {
        val route = ClassicHost.License(ClassicHost.Help(ClassicHost.Settings("viewer", gallery)))
        assertSame(gallery, toshiakiMediaReturnOrigin(route))
        assertSame(gallery, toshiakiMediaReturnOrigin(gallery))
    }
    @Test fun toolbarEditingAndHelpKeepTheOriginalViewerVisit() {
        assertSame(viewer, toshiakiMediaReturnOrigin(ClassicHost.ToolbarEditor(ClassicToolbarSurface.VIEWER, viewer)))
        assertSame(viewer, toshiakiMediaReturnOrigin(ClassicHost.Help(viewer)))
        assertSame(viewer, toshiakiMediaReturnOrigin(ClassicHost.Settings(origin = viewer)))
    }
    @Test fun leavingTheMediaVisitHasNoReusableReturnOrigin() {
        assertNull(toshiakiMediaReturnOrigin(ClassicHost.Main))
        assertNull(toshiakiMediaReturnOrigin(ClassicHost.ThreadWorkspace(ClassicThreadOrigin.CATALOG)))
        assertNull(toshiakiMediaReturnOrigin(ClassicHost.Settings(origin = ClassicHost.Main)))
        val fresh = viewer.copy(index = 9, postNo = "10")
        assertEquals(fresh, toshiakiMediaReturnOrigin(fresh))
        assertNotEquals(toshiakiMediaReturnOrigin(viewer), toshiakiMediaReturnOrigin(fresh))
    }
    @Test fun currentMediaIdentitySurvivesItsIndexMovingWhileSettingsAreOpen() {
        val position = ToshiakiViewerReturnPosition().apply { update(1, "b") }
        val posts = listOf("new", "a", "b").mapIndexed { index, id ->
            ClassicPostSnapshot(index, id, timestamp = "", messageHtml = "", imageUrl = "https://example.com/$id.jpg")
        }
        assertEquals(2, toshiakiViewerInitialPage(posts, position.mediaIdentity, position.index ?: 0))
        assertEquals(1, position.index)
    }
    @Test fun aFreshVisitHasNoCurrentPositionAndReturningToTheFirstPageIsRecorded() {
        val position = ToshiakiViewerReturnPosition()
        assertNull(position.index); assertNull(position.mediaIdentity)
        position.update(4, "five"); position.update(0, "one")
        assertEquals(0, position.index); assertEquals("one", position.mediaIdentity)
        assertNull(ToshiakiViewerReturnPosition().index)
    }

    @Test fun urlMediaIdentityDistinguishesSeveralImagesFromTheSamePostAfterAnInsertion() {
        val first = "https://example.com/first.jpg"
        val selected = "https://example.com/second.jpg?variant=original"
        val position = ToshiakiViewerReturnPosition().apply { update(1, selected) }
        val reordered = listOf("https://example.com/inserted.jpg", first, selected).mapIndexed { index, url ->
            ClassicPostSnapshot(index, "same-post", timestamp = "", messageHtml = "", imageUrl = url, mediaKey = url)
        }
        assertEquals(selected, toshiakiMediaIdentity(reordered[2]))
        assertEquals(2, toshiakiViewerInitialPage(reordered, position.mediaIdentity, position.index ?: 0))
    }

    // reference app 18-20: the thread toolbar opens the gallery near the post being read.
    @Test fun theThreadToolbarOpensTheGalleryAtTheFirstMediaOfTheReadPostOrALaterOne() {
        val posts = listOf("100", "105", "105", "120").mapIndexed { index, no ->
            ClassicPostSnapshot(index, no, timestamp = "", messageHtml = "", imageUrl = "https://example.com/$index.jpg",
                mediaKey = if (index == 2) "inline" else null)
        }
        assertEquals(0, toshiakiGalleryIndexAtOrAfterPost(posts, "90"))
        assertEquals(1, toshiakiGalleryIndexAtOrAfterPost(posts, "101"))
        assertEquals(1, toshiakiGalleryIndexAtOrAfterPost(posts, "105"))
        assertEquals(3, toshiakiGalleryIndexAtOrAfterPost(posts, "130"))
        assertNull(toshiakiGalleryIndexAtOrAfterPost(posts, null))
        assertNull(toshiakiGalleryIndexAtOrAfterPost(emptyList(), "100"))
    }

    // reference app 18-20: Back from the viewer returns to the image it last showed.
    @Test fun backFromAGalleryViewerReturnsAtTheLastShownImageCentredWhenItMoved() {
        val moved = toshiakiViewerGalleryReturn(viewer, currentIndex = 5, currentIdentity = "6")
        assertEquals(ClassicHost.Gallery("tab", index = 5, postNo = "6", centerOnOpen = true), moved)
        val same = toshiakiViewerGalleryReturn(viewer, currentIndex = 2, currentIdentity = "3")
        assertEquals(false, same?.centerOnOpen)
        assertNull(toshiakiViewerGalleryReturn(viewer.copy(caller = ClassicViewerCaller.THREAD), 5, "6"))
        assertNull(toshiakiViewerGalleryReturn(viewer.copy(directMediaUrl = "https://example.com/a.jpg"), 5, "6"))
        assertNull(toshiakiViewerGalleryReturn(viewer, null, null))
    }
}
