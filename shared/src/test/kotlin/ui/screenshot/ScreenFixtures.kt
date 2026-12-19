package com.valoser.futacha.shared.ui.screenshot

import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import coil3.asImage
import com.github.takahirom.roborazzi.captureRoboImage
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository

/**
 * Phase 14 stage 1 (design 3-1): the fixed data every whole-screen picture is drawn with. Made-up text only (no real
 * thread's words or pictures, so the baselines may go into the public source), no thumbnails (nothing is fetched),
 * fixed times written as text (no clock is read).
 */
internal object ScreenFixtures {
    val board = BoardSummary("may", "二次元裏", "", "https://may.2chan.net/b/", "")
    val secondBoard = BoardSummary("img", "二次元裏 img", "", "https://img.2chan.net/b/", "")

    val catalog: List<CatalogItem> = listOf(
        Triple("4100", "見本のスレその一 今日の天気の話", 42),
        Triple("4200", "見本のスレその二 好きな食べ物", 19),
        Triple("4300", "見本のスレその三 画像の無いスレ", 7),
        Triple("4400", "見本のスレその四 長い題名がどこで折り返されるかを見るための少し長めの文", 120),
        Triple("4500", "見本のスレその五", 0),
        Triple("4600", "見本のスレその六 返信の多いスレ", 999),
    ).map { (id, title, replies) ->
        CatalogItem(id, "https://may.2chan.net/b/res/$id.htm", title, null, null, replyCount = replies)
    }

    /** The catalog with a made-up picture per thread (see [imageLoader]); only the picture tests use it. */
    val catalogWithImages: List<CatalogItem> = catalog.map {
        it.copy(thumbnailUrl = "https://may.2chan.net/b/cat/${it.id}s.jpg", fullImageUrl = "https://may.2chan.net/b/src/${it.id}.jpg",
            thumbnailWidth = 100, thumbnailHeight = 100)
    }

    fun thread(threadId: String = "4100", images: Boolean = false): ThreadPage {
        val base = threadId.toLong() * 100
        val lines = listOf(
            "見本のスレその一 今日の天気の話<br>朝から雨が降っています",
            "&gt;朝から雨が降っています<br>こちらは晴れ",
            "傘を忘れた",
            "見本の返信です。少し長めの文を入れて、行がどこで折り返されるかを確かめます。二行目、三行目と続きます。",
            "&gt;&gt;${base + 1}<br>引用の見本",
            "最後の返信",
        )
        return ThreadPage(
            threadId = threadId, boardTitle = null, expiresAtLabel = "12:34頃消えます", deletedNotice = null,
            posts = lines.mapIndexed { index, html ->
                Post(
                    id = "${base + index}", order = index, author = "としあき", subject = if (index == 0) "無念" else null,
                    timestamp = "26/12/09(水)12:${(index * 3).toString().padStart(2, '0')}:00", messageHtml = html,
                    imageUrl = if (images && index % 2 == 0) "https://may.2chan.net/b/src/${base + index}.jpg" else null,
                    thumbnailUrl = if (images && index % 2 == 0) "https://may.2chan.net/b/thumb/${base + index}s.jpg" else null
                )
            }
        )
    }

    /** Answers the catalog and the thread from the data above; anything else is the fixture repository's answer. */
    val repository: BoardRepository = repository(images = false)

    /** The same, with pictures on the catalog and on every other post. */
    val repositoryWithImages: BoardRepository = repository(images = true)

    private fun repository(images: Boolean): BoardRepository = object : BoardRepository by FakeBoardRepository() {
        private val items get() = if (images) catalogWithImages else catalog
        override suspend fun getCatalogPageWithSettings(board: String, mode: CatalogMode, settings: CatalogFetchSettings) =
            CatalogPageContent(items)
        override suspend fun getCatalogPage(board: String, mode: CatalogMode) = CatalogPageContent(items)
        override suspend fun getCatalogWithSettings(board: String, mode: CatalogMode, settings: CatalogFetchSettings) = items
        override suspend fun getThreadContent(board: String, threadId: String) = ThreadPageContent(thread(threadId, images))
        override suspend fun getThreadContentByUrl(threadUrl: String) = ThreadPageContent(thread(idOf(threadUrl), images))
        override suspend fun getThreadByUrl(threadUrl: String) = thread(idOf(threadUrl), images)
        private fun idOf(url: String) = url.substringAfterLast('/').substringBefore('.')
    }

    /**
     * Nothing is fetched: every image address gets a made-up picture (coloured bands and a diagonal, the colours picked
     * from the address), so the same address always draws the same picture and no real image enters the baselines.
     */
    fun imageLoader() = coil3.ImageLoader.Builder(org.robolectric.RuntimeEnvironment.getApplication())
        .diskCache(null)
        .components { add(MadeUpPictures) }
        .build()

    private object MadeUpPictures : coil3.intercept.Interceptor {
        override suspend fun intercept(chain: coil3.intercept.Interceptor.Chain): coil3.request.ImageResult {
            val address = chain.request.data.toString()
            val big = "/src/" in address
            val size = if (big) 600 to 800 else 100 to 100
            return coil3.request.SuccessResult(
                image = picture(address, size.first, size.second).asImage(),
                request = chain.request,
                dataSource = coil3.decode.DataSource.MEMORY
            )
        }
    }

    private val palette = intArrayOf(0xFF2E7D32.toInt(), 0xFF1565C0.toInt(), 0xFFC62828.toInt(), 0xFFF9A825.toInt(),
        0xFF6A1B9A.toInt(), 0xFF00838F.toInt())

    private fun picture(address: String, width: Int, height: Int): android.graphics.Bitmap {
        val bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val seed = address.hashCode() and 0x7fffffff
        val paint = android.graphics.Paint()
        for (band in 0 until 4) {
            paint.color = palette[(seed + band) % palette.size]
            canvas.drawRect(0f, height * band / 4f, width.toFloat(), height * (band + 1) / 4f, paint)
        }
        paint.color = android.graphics.Color.WHITE
        paint.strokeWidth = width / 20f
        canvas.drawLine(0f, 0f, width.toFloat(), height.toFloat(), paint)
        return bitmap
    }
}

/**
 * For a screen in its own window (an AlertDialog): such a window never lets Compose go idle under Robolectric, so the
 * clock is stepped by hand (the clock must already be stopped: `mainClock.autoAdvance = false` before the window opens),
 * 60 frames with the main loop run between them, and the whole screen is pictured, windows included.
 */
internal fun ComposeContentTestRule.shootWindow(mode: String, name: String) {
    repeat(60) {
        mainClock.advanceTimeByFrame()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }
    com.github.takahirom.roborazzi.captureScreenRoboImage("src/test/screenshots/$mode/$name.png")
}

/** Where a mode's pictures go: shared/src/test/screenshots/<mode>/<name>.png. Written only with -Pfutacha.screenshots. */
internal fun ComposeContentTestRule.shoot(mode: String, name: String) {
    waitForIdle()
    onRoot().captureRoboImage("src/test/screenshots/$mode/$name.png")
    letGoOfTheKeyboard()
}

/**
 * After a picture, every window lets go of its focus and the keyboard, as leaving the screen does. A test that ended
 * with a text field focused left a dialog of the next test one pixel taller (state kept across tests in one JVM).
 */
internal fun ComposeContentTestRule.letGoOfTheKeyboard() {
    runOnUiThread {
        val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
        val field = global.javaClass.getDeclaredField("mViews").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val views = (field.get(global) as List<android.view.View>).toList()
        val keyboard = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        views.forEach { view ->
            view.findFocus()?.clearFocus()
            keyboard.hideSoftInputFromWindow(view.windowToken, 0)
        }
    }
    waitForIdle()
}
