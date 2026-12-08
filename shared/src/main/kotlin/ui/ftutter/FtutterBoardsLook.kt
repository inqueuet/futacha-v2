package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.ui.graphics.Color

/**
 * T-B10 M32：板一覧を原作（ItaList）に合わせる決まり。
 *
 * - お気に入りの星は黄色、行は高さ72で、板名は17・アドレスは14の灰色。
 * - 長押しは題も「閉じる」も無い2行（ブラウザで開く／削除）。
 * - 板の追加は下線の欄（×で消す）と「キャンセル／OK」。空なら閉じ、形式の誤りは閉じてトースト（M62）。
 * - 「URLから開く」で登録していない板は、その板を足して開く。ふたばでないURLは「URLが対応していない形式です」（M63）。
 */
/** 原作のお気に入りの星の黄色。 */
internal val FtutterStarYellow = Color(0xFFFFC107)
