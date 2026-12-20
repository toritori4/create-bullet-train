# 実行指示書：Create : Bullet Train — Phase 3 Stage 3D-2（サバイバル統合・Ponder・最終リリースゲート）

**対象プロジェクト:** `Create : Bullet Train`（Mod ID: `bullet_train`）  
**対象環境:** Minecraft 1.21.1 / NeoForge 21.1.x / JDK 21 / Create 6.0.10 / Sable 2.0.6 / Loconautics 0.1.4BETA / CEE 1.1.4  
**ゴール:** サバイバルモードでの完全なプレイアビリティ（レシピ・ルートテーブル・採掘タグ・Ponder・Shift ツールチップ・日英ローカライズ）を整備し、Phase 3 の最終リリースゲートを通過させる。

---

## 0. 不変ガードレール（厳守事項）
* **サーバー側／クライアント側ともに Mixin 追加ゼロ**（既存クライアント専用 `ClientSubLevelVisualRollMixin` 1 点のみ維持）。
* **走行中の `Level#setBlock` / `BlockState` 書き換えゼロ**。
* `LevelTickEvent.Post` 内での Sable 剛体への直接力・速度書き込みゼロ。
* メインスレッドでの CEE ソルバー完了待ちゼロ。
* 既存ワールド・既存 NBT の後方互換維持。
* **外部 Mod（CEE / Loconautics）アイテムをレシピ素材に使う場合は、実際の登録 ID を JAR から実測確認するか、NeoForge タグ（`#c:ingots/brass`, `#c:plates/copper` 等）で安全に解決すること**（存在しない ID によるレシピロードエラー厳禁）。

---

## 1. サバイバルレシピ・ルートテーブル・ブロックタグ整備

### 1.1 クラフトレシピ（Create 進行度準拠）
`ModBlocks` / `ModItems` に登録されている全サバイバル向けブロック・アイテム（デバッグ専用品を除く）にレシピを実装する。コスト帯の基準は以下の通り：

* **量産インフラ帯（序〜中盤・大量生産向け）：**
  * 高速スラブ軌道（`high_speed_track`）：Create 標準軌道＋コンクリート／滑らかな石／鉄系素材から **シーケンス組み立て（または作業台）でまとまった個数（例：16〜32 個）** を量産可能にする。
  * 高圧母線・補助配線系ブロック（存在する場合）：銅板・鉄インゴット等で手軽に追加可能にする。
* **基本車両・電化帯（中盤：真鍮・銅・鉄道ケーシング）：**
  * 高速台車（`high_speed_bogey`）：鉄道ケーシング＋頑丈なシート／鉄板等。
  * 自然振り子台車（`passive_tilting_bogey`）：高速台車（または鉄道ケーシング）＋メカニカルベアリング／シャフト／真鍮系素材。
  * 主電動機（`traction_motor`）：真鍮ケーシング＋銅コイル（または銅ブロック／銅板）＋シャフト＋鉄。
  * 通常パンタグラフ（`pantograph`）：銅・鉄格子・真鍮シート・碍子相当素材。
  * 架線敷設ツール（`catenary_stringer`）：真鍮・銅・鉄インゴット・棒（またはレンチ系）。
* **高度制御帯（中〜終盤：精密機構・電子管）：**
  * 制御付き振り子台車（`active_tilting_bogey`）：自然振り子台車＋精密機構＋電子管。
  * 台車直結パンタグラフ（`bogey_pantograph`）：パンタグラフ＋精密機構＋シャフト＋真鍮。
  * 列車制御コンピュータ（`train_computer`）：真鍮ケーシング＋精密機構＋電子管＋レッドストーン／ディスプレイ系。
  * ATC 地上子（`atc_transponder`）：鉄道ケーシング（または真鍮）＋電子管＋レッドストーン。

### 1.2 ルートテーブル ＆ 採掘タグ
* 設置可能な全ブロックに正しいルートテーブル（シルクタッチ不要のセルフドロップ等、Create 標準準拠）を設定する。
* `minecraft:mineable/pickaxe`（および必要に応じて `create:wrench_pickup`）タグへ全ブロックを漏れなく登録し、Create レンチ回収およびツルハシ回収が正常動作することを確認する。

---

## 2. Ponder チュートリアル（Create 6.0 / Ponder API）

Create 6.0 の Ponder 機構（`PonderPlugin` / `PonderSceneRegistrationHelper`）を JAR から実測確認したうえで、プレイヤーが Mod の核心仕様を視覚的に理解できる **4 シーン** を実装する（NBT ストラクチャ `.nbt` を用いた軽量・確実な構成）。

1. **高速スラブ軌道 ＆ カントカーブ**（紐づけ：`high_speed_track`）
   * 高速軌道の敷設と曲線カントによる高速通過の概要を紹介。
2. **M 台車（主電動機隣接）＆ 屋根上パンタグラフ集電**（紐づけ：`traction_motor`, `pantograph`, `bogey_pantograph`）
   * 台車の**前後軸方向 2 面への直接隣接**で M 台車化（見た目変化）すること、屋根上の任意位置に置いたパンタグラフが車両内モーターを自動検知して集電し、非電化区間では自動収納することを紹介。
3. **振り子台車（自然 vs 制御付き）＆ TrainComputer**（紐づけ：`passive_tilting_bogey`, `active_tilting_bogey`, `train_computer`）
   * 自然振り子（給電不要）と制御付き振り子（`TrainComputer` への 128 RPM 給電で前方先読み傾斜）の違い、および台車直結パンタグラフの水平維持を紹介。
4. **ATC 地上子（単線双方向）＆ 架線敷設ツール**（紐づけ：`atc_transponder`, `catenary_stringer`）
   * 1 枚の地上子で進行方向別に独立した制限速度・指示を設定できること、架線敷設ツールの始点／終点指定と **Shift＋マウスホイールによる 12 段階高さ調整（`+5.03 b 〜 +10.38 b`）** を紹介。

---

## 3. Shift ツールチップ・ゴーグル表示・日英ローカライズ総点検

* **Create 標準 Shift ツールチップ（`ItemDescription` / `TooltipModifier`）：**
  * 全主要ブロック・アイテムに「Shift 長押しで概要（Summary）・条件（Condition）・挙動（Behaviour）が表示される」Create 標準形式のツールチップを整備する。
  * 特に以下を明記すること：
    * `traction_motor`：台車の前後軸方向へ直接隣接で M 台車化。
    * `bogey_pantograph`：屋根上の任意位置へ設置可能、車両内モーター自動検知・逆ロール水平維持・架線自動追従。
    * `active_tilting_bogey` / `train_computer`：128 RPM 給電による前方先読み制御。
    * `catenary_stringer`：右クリック始点／終点、Shift＋ホイールで 12 段階高さ変更、Shift＋空中右クリックで設定画面、Shift＋左クリックで取消／Undo。
    * `atc_transponder`：単線双方向独立設定対応。
* **日英ローカライズ（`en_us.json` / `ja_jp.json`）総点検：**
  * 全ブロック・アイテム・クリエイティブタブ・ゴーグル表示・アクションバー・GUI・Ponder テキスト・ツールチップの翻訳キーを突合し、**未翻訳キー（生キー露出）およびプレースホルダ不一致を `0` 件** にする。

---

## 4. 進行手順と最終リリースゲート

### Step 0：最小実地調査（実装前停止ゲート）
実装へ進む前に以下 4 点を実コード・JAR から確認し、一覧と設計方針を報告して一度停止・承認を得ること：
1. `ModBlocks` / `ModItems` の全登録アイテム一覧と、それぞれに割り当てるレシピ案・ルートテーブル／タグの現状（欠損リスト）。
2. Create 6.0.10（Ponder 1.0.x）の `PonderPlugin` 登録 API および `.nbt` ストラクチャ配置規約。
3. 現行の `TooltipModifier` / `en_us.json` / `ja_jp.json` の網羅状況と不足キー一覧。
4. レシピで使用する Create / CEE アイテム ID の実測確認結果。

### Step 1：実装・ビルド・最終リリースゲート検証・コミット
1. **JDK 21 ビルド：** `.\gradlew.bat build` エラー `0` 件。
2. **`runClient` 起動・アセット・Ponder・レシピ検証：**
   * `Missing model` / `Unable to resolve texture` / レシピロードエラー / Ponder 登録エラー / `bullet_train` 例外すべて **`0` 件**。
3. **Dedicated Server 起動・レシピ・ルートテーブル・回帰検証：**
   * サーバー起動ログのレシピ／ルートテーブル／タグ読み込みエラー **`0` 件**。
   * 既存 6 両 EMU テスト編成（`b7001844`）での基本走行・CEE 通電・ATC 制御・不変ガードレール全項目にリグレッションがないこと。
4. 論理単位（レシピ＆ルートテーブル／Ponder／ツールチップ＆ローカライズ）で git commit し、最終レポートとクライアント目視確認手順を報告すること。