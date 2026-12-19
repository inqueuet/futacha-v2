# web

アプリの WebView を作る所。アプリのロックの間は、どの WebView のページも止める（`FutachaWebViews`）。WebView はここでしか
作らない（`AndroidApiPlacesArchitectureTest`）。WebView と Cookie をやりとりする所は `ui/web`。
- 使っているパッケージ：util

全体の地図は `docs/architecture.md`、コメントの短い番号は `docs/comment-ids.md`。
