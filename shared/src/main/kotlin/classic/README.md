# classic

元のアプリに合わせた 3 モード（としあき(仮)・ふたばー風・ふたったー風）が分け合う、保存の型と画面を持たない処理。板・タブ・履歴・NG・監視・下書き・設定のバックアップの型（`ClassicTab`・`ClassicBoard` など）。保存の中身の JSON の項目の名前は変えない（`quality/identifiers/fields.txt` が守る）。

- 読み始め：ClassicModels.kt（型）、ClassicStore.kt（保存の窓口）
- 使っているパッケージ：site、model、util、text、parser、mode、repo、network/aimoge、repo/aimoge、media、network/url、state/shareddata

全体の地図は `docs/architecture.md`、コメントの短い番号は `docs/comment-ids.md`。
