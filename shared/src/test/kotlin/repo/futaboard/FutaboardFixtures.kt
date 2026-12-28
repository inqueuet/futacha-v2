package com.valoser.futacha.shared.repo.futaboard

import com.valoser.futacha.shared.network.HttpBoardApi
import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.http.FutabaHopInterceptor
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.RecordingWebViewCookies

internal const val FUTABOARD_MAY = "https://board.futakuro.com/may/"
internal const val FUTABOARD_IMG = "https://board.futakuro.com/img/"

/** Answers in the shape of the site's own (read on 2026-12-27), cut to a few rows with made-up words. */
internal object FutaboardAnswers {
    val catalog = """{"old":1,"dispname":1,"dispsod":1,"die":"","dielong":"","nowtime":1789400000,"maxres":"","res":{
        "300":{"now":"","name":"","email":"","sub":"無念","com":"<br>一つ目の&amp;スレ<br>二行目","ext":"","w":43,"h":50,"tim":"1789355084000","fsize":0,"id":"","rsc":971,"src":"","thumb":"http://board.futakuro.com/may/cat/17893550841173037s.jpg","srcw":860,"srch":1000},
        "500":{"now":"","name":"","email":"","sub":"題だけ","com":"","ext":"","w":0,"h":0,"tim":"1789399000000","fsize":0,"id":"","rsc":40,"src":"","thumb":""},
        "400":{"now":"","name":"","email":"","sub":"無念","com":"よその画像","ext":"","w":43,"h":50,"tim":"1789360000000","fsize":0,"id":"","rsc":"5","src":"","thumb":"http://evil.example/may/cat/1s.jpg"}
    },"sd":{}}"""
    val thread = """{"old":0,"dispname":1,"dispsod":1,"die":"20日02:43","dielong":"Sat, 19 Aug 2028 17:43:00 GMT","nowtime":1798383527,"maxres":"","res":{
        "11435":{"now":"26/07/04(土)11:55:24 ID:4CRKoi/2","name":"としあき","email":"id表示","sub":"無念","com":"避難所<br>本文","ext":".png","w":1295,"h":970,"tim":"1783133724000","fsize":9530,"del":"","host":"","id":"4CRKoi/2","rsc":1,"src":"http://board.futakuro.com/may/src/178.png","thumb":"http://board.futakuro.com/may/thumb/178s.jpg"},
        "11436":{"now":"26/07/04(土)11:55:46","name":"","email":"","sub":"","com":"<span class=s3>&gt;本文</span><br>そうだね","ext":"","w":0,"h":0,"tim":"1783133746000","fsize":0,"id":"","rsc":2,"src":"","thumb":""},
        "11440":{"now":"26/07/04(土)11:56:46","name":"","email":"","sub":"","com":"<font color=\"#ff0000\">スレッドを立てた人によって削除されました</font><br>消えた","ext":"","w":0,"h":0,"tim":"1783133746000","fsize":0,"id":"","rsc":4,"src":"","thumb":""}
    },"sd":{"11435":2}}"""
    const val GONE = """{"old":0,"res":{},"sd":{},"error":"Thread DAT not found."}"""
    const val CHECK_WANTED = "<html><head><title>x</title></head><body><div id=errorMessage>認証してください (captcha-error)<br><a href=\"/captcha_gate.php\">認証</a></div></body></html>"
    const val REFUSED = "<html><body><div id=errorMessage>連続投稿はもうしばらく時間を置いてからお願い致します</div></body></html>"
    const val TAKEN = "<html><head><meta http-equiv=\"refresh\" content=\"1;URL=/may/res/700.htm\"></head><body>送信しました</body></html>"
}

/** ふたボード's repository over the app's own Futaba stack, with a server that answers in the process. */
internal class FutaboardUnderTest(
    webViewHeader: String? = null, answer: suspend FakeHttpScope.(FakeRequest) -> FakeResponse
) : AutoCloseable {
    val storage = PersistentCookieStorage(InMemoryFileSystem())
    val webView = RecordingWebViewCookies(header = webViewHeader)
    val fake = FakeHttp(okHttp = { addInterceptor(FutabaHopInterceptor(storage, retryDelayMillis = { 1L }, userAgent = { "WebView's own" })) }, handler = answer)
    val repository = FutaboardRepository(HttpBoardApi(fake.http), CookieRepository(storage, webView)) { 1_789_400_000_000 }
    override fun close() = fake.close()
}
