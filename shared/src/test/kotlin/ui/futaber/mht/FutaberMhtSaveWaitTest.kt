package com.valoser.futacha.shared.ui.futaber.mht
import com.valoser.futacha.shared.network.http.testing.*
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import kotlinx.coroutines.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test

class FutaberMhtSaveWaitTest {
    /** A picture slow to come for one thread never holds up a save of another thread. */
    @Test fun anotherThreadSavesWhileAPictureIsSlowToCome() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val fake = FakeHttp(HttpStack.OkHttp) {
            started.complete(Unit)
            check(release.await(10,TimeUnit.SECONDS))
            respond("",404)
        }
        val board = BoardSummary("may27","test","","https://may.2chan.net/27/","")
        val library = FutaberMhtLibrary(MhtTestFileSystem(),fake.http)
        suspend fun save(id:String,thumb:String?) {
            val ref=FutaberThreadRef("may27",id,"Thread $id","",1)
            val post=Post(id,0,null,null,"test",null,"hello",null,thumb)
            library.save(board,ref,ThreadPage(id,null,null,null,listOf(post)),false,100L).getOrThrow()
        }
        try {
            save("100",null)
            val first=async { save("101","https://may.2chan.net/27/thumb/101s.jpg") }
            withTimeout(5000) { started.await() }
            val second=async { save("102",null) }
            val finished=withTimeoutOrNull(1500) { second.await(); true } ?: false
            release.countDown()
            first.await()
            second.await()
            check(finished) { "local-only save still waiting after 1500ms; both completed after release" }
        } finally { release.countDown(); fake.close() }
    }
}
