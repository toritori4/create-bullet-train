# Antigravity 実行指示書：Create : Bullet Train — Phase 3 Stage 3D-1（3D モデル＆テクスチャ刷新）

**対象プロジェクト:** `Create : Bullet Train`（Mod ID: `bullet_train`）  
**前提完了状態:** Phase 3 Stage 3C（全 7 ゲート PASS、`6f44e7f`）  
**Stage 3D-1 の目的:**  
レシピ・Ponder チュートリアル制作（Stage 3D-2）に先立ち、台車 3 種を除く全 9 ブロック／アイテムの 3D モデルおよび 16×16 テクスチャを **Create / CEE 調和テイスト（真鍮・工業用鉄・アンデサイト合金・銅・コンクリート）** へ一新し、クライアント実機スクリーンショットによる目視レビューを完了する。

---

## 0. スコープ境界・不変ガードレール

### 刷新対象（全 9 種）
1. `bullet_train:pantograph`（屋根上シングルアームパンタグラフ）
2. `bullet_train:bogey_pantograph`（台車直結シングルアームパンタグラフ）
3. `bullet_train:high_speed_track`（高速スラブ軌道）
4. `bullet_train:traction_motor`（主電動機）
5. `bullet_train:train_computer`（列車保安コンピュータ）
6. `bullet_train:compact_ups`（小型 UPS）
7. `bullet_train:transponder`（地上子）
8. `bullet_train:regen_absorber`（回生吸収装置）
9. `bullet_train:catenary_stringer`（架線ストリンガー：3D 手持ちアイテムモデル）

### スコープ外（今回は触らない）
*   **台車 3 種（`high_speed_bogey`, `passive_tilting_bogey`, `active_tilting_bogey`）：** 現状維持（刷新対象外）。
*   サバイバルクラフトレシピ・ルートテーブル・Ponder シーン（Stage 3D-2 で実施）。

### 絶対禁止事項
*   物理挙動・CEE 集電座標・`TrainConsistSnapshot` 検知ロジック・サーバー側コードの変更（見た目アセットおよびクライアント描画整合のみ変更可。展示配置用の軽量デバッグコマンド追加のみ許可）。
*   サーバー側 Mixin の追加（既存クライアント専用 `ClientSubLevelVisualRollMixin` 1 点のみ維持）。
*   Minecraft JSON モデルの回転制約違反（回転角度は必ず `{-45, -22.5, 0, 22.5, 45}`、1 要素 1 軸のみ、`from/to` は `[-16, 32]` 範囲内を厳守。ログに `Unable to resolve texture` / `Missing model` 警告 0 件）。
*   Blockbench で後からユーザーが個別に差し替えやすい構造を壊すこと（1 ブロック 1 JSON モデル＋分かりやすいパーツ名 `"name"`・16×16 UV マッピングを維持）。

---

## 1. デザインガイドライン（Create / CEE 調和パレット）

*   **共通カラーパレット:**
    *   フレーム／筐体：Create 工業用鉄（`#3A3E44`〜`#565C66`）、アンデサイト合金（`#7A807E`〜`#9AA09D`）
    *   アクセント／計器枠／機構：Create 真鍮（`#C99D44`〜`#E8C66B`）、銅（`#B86B43`〜`#D98A5C`）
    *   碍子／スラブコンクリート：セラミック白〜明灰（`#C8CDD0`〜`#E4E7E8`）、高圧碍子茶（`#6B3A2A`）
    *   安全・状態アクセント：安全黄（`#E2B93B`）、計器発光（緑 `#49D17D`／シアン `#48C9E8`／警告赤 `#E05252`）
*   **個別モデル設計要件（全 9 種）:**
    1. **`pantograph` / `bogey_pantograph`（シングルアーム型）:**
       *   台座フレーム（工業用鉄＋4 基の段付き高圧碍子）→ 下枠アーム（`22.5°` 傾斜・真鍮ジョイント）→ 関節ヒンジ → 上枠アーム（逆向き `22.5°` 傾斜）→ 銅＋黒鉛すり板付き集電舟＆両端ホーン。
       *   既存の `BogeyPantographVisual`（Flywheel 逆ロール水平維持）および `FACING` 回転と 100% 整合させること。
    2. **`high_speed_track`（高速スラブ軌道）:**
       *   Create 軌道モデル構造（直線・斜め・曲線タイ／スラブ構造）を Step 0 で確認し、バラストを廃したコンクリートスラブ路盤＋工業用鉄レール締結装置＋アンデサイト縁石風の締まった質感へ刷新（曲線描画やカント表示を壊さないこと）。
    3. **`traction_motor`（主電動機）:**
       *   円筒／八角基調の工業用鉄ハウジング＋側面放熱フィン＋銅巻線覗きスリット＋真鍮製高圧端子箱＋駆動軸フランジ。床下・機器室どちらに置いても映える多面造形。
    4. **`train_computer`（列車保安コンピュータ）:**
       *   Create 真鍮ケーシング基調の筐体＋前面に ATC/ATO ステータス表示パネル＆インジケータランプ＋回転軸（128 RPM）接続面へ Create シャフトと馴染むアンデサイト／真鍮フランジ。
    5. **`compact_ups`（小型 UPS）:**
       *   工業用鉄ラック筐体＋真鍮コーナー補強＋前面にバッテリーモジュール段・銅ブスバー・充電レベル LED バー。
    6. **`transponder`（地上子）:**
       *   軌道間（枕木・スラブ上）に収まる薄型低背筐体（高さ `4〜5 px` 程度）。工業用鉄ベース＋安全黄＆真鍮の保護カバー＋中央の銅誘導コイル蓋。
    7. **`regen_absorber`（回生吸収装置）:**
       *   CEE 変電所・コンクリート柱と並ぶ前提の大型抵抗器バンク。工業用鉄フレーム＋多段放熱ルーバー（内部に銅／ニクロム抵抗グリッド）＋天面の高圧段付き碍子＆HV/GND 端子ポスト。
    8. **`catenary_stringer`（架線ストリンガー）:**
       *   手持ち 3D アイテムモデル（`display` 設定：`firstperson_righthand`, `thirdperson_righthand`, `gui`, `ground` 調整済み）。真鍮グリップ＋銅線スプール機構＋先端ガイドローラーの Create 工具デザイン。

---

## 2. 実行フロー（Step 0 → Step 1 → 目視レビュー停止）

### Step 0：既存アセット＆描画フック調査（軽量・実装前確認）
*   現行 `src/main/resources/assets/bullet_train/`（`blockstates/`, `models/`, `textures/`）および `BogeyPantographVisual`・`HighSpeedTrackBlock`・`TrainComputerBlock` 等の `FACING` / `PartialModel` / `VoxelShape` 参照を一覧確認する。
*   調査結果に設計上の破壊リスクがなければ、そのまま Step 1 へ進んでよい（`HighSpeedTrackBlock` の曲線モデル等で Create 側の特殊要件が見つかった場合のみ設計メモを残す）。

### Step 1：全 9 種モデル＆テクスチャ刷新・ビルド・展示コマンド整備
*   全 9 種の `blockstates` / `models/block` / `models/item` / `textures`（16×16 PNG、必要なら 32×32 は避け Create 標準の 16×16 ピクセル密度に統一）を制作・差し替えする。
*   **展示エリア配置コマンドの追加:** `/btdebug showcase models <x> <y> <z>`（または現在地前方）で全 9 種を昼間・見やすい間隔で一列展示（`high_speed_track` 上の `transponder`、屋根高さの `pantograph`、単体展示の機器類、額縁入りの `catenary_stringer` 等）する軽量ヘルパを追加する。
*   **検証:**
    1. `$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'; .\gradlew.bat build` がエラー 0 件で成功すること。
    2. 全 JSON の構文検証・テクスチャ参照実在チェック・回転角制約チェック・`runClient` 起動ログでの `Missing model` / `Unable to resolve texture` 0 件を確認すること。
*   **スクリーンショット目視確認（最重要ゲート）：**
    *   可能であれば `runClient` で展示エリアの昼間スクリーンショット（全体＋パンタグラフ／主要機器のアップ）を取得して報告に添付する。
    *   環境制約で自動スクショ取得が難しい場合は、`runClient` 起動と `/btdebug showcase models` の手順を案内し、**ユーザーによる目視レビュー待ちで停止**する（ここで Stage 3D-2 には進まないこと）。