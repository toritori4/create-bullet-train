# 統合仕様書・実行指示書：Create : Bullet Train — Stage 3D-2 前 最終ブラッシュアップ ＆ 不具合修正

**対象プロジェクト:** `Create : Bullet Train`（Mod ID: `bullet_train`）  
**位置づけ:** Phase 3 Stage 3D-1 完了後・Stage 3D-2（レシピ／Ponder／最終リリースゲート）着手前の車体レイアウト刷新・操作性向上・操縦バグ修正  
**対象項目（5 点）:**
1. モーターの台車直接隣接必須化 ＆ M 台車の色変更（Loconautics 方式）
2. 台車直結パンタグラフ（`bogey_pantograph`）の屋根上自由配置 ＆ 車両内モーター自動検知
3. 座席一人称カメラ傾斜の既定無効化
4. Loconautics `AnalogController` で `S` キーを押すと減速せず加速するバグの調査・修正
5. 架線敷設ツールでの架線高さ設定機能

---

## 0. 不変ガードレール（厳守事項）
* **サーバー側／クライアント側ともに Mixin 追加ゼロ**（既存クライアント専用 `ClientSubLevelVisualRollMixin` 1 点のみ維持）。
* **走行中の `Level#setBlock` / `BlockState` 書き換えゼロ**（状態同期は NBT・既存ペイロード・クライアント描画側で完結させること）。
* `LevelTickEvent.Post` 内での Sable 剛体への直接力・速度書き込みゼロ。
* メインスレッドでの CEE ソルバー完了待ちゼロ。
* 既存ワールド・既存 NBT の後方互換維持（欠損フィールドは安全な既定値へフォールバックすること）。

---

## 1. モーターの台車直接隣接必須化 ＆ M 台車の色変更（Loconautics 方式）

### 1.1 隣接検知ルール
* `bullet_train:traction_motor`（主電動機）は、M 車の台車（`high_speed_bogey` / `passive_tilting_bogey` / `active_tilting_bogey`、および対応する Create 台車）に**直接隣接**して設置された場合のみ動力として有効化するよう `TrainConsistSnapshot` 等の編成スキャン条件を変更する。
* 隣接の定義（面隣接・軸方向・距離）は、Loconautics 0.1.4BETA のトランスミッション（`Bearing Axle`）の隣接台車検知仕様と整合させること。

### 1.2 M 台車の視覚変化 ＆ ゴーグル表示
* Loconautics の `Bearing Axle` が隣接台車の見た目・色を変化させている描画方式を `javap` で確認し、本 Mod の台車（`BulletTrainBogeyVisual` / `BulletTrainBogeyRenderer`）でも **隣接する `traction_motor` を検知した台車の色（またはアクセントカラー／テクスチャ）を自動的に変更** し、プレイヤーが M 台車（動力台車）であることを一目で判別できるようにする。
* 走行中に `BlockState` を書き換えずに視覚変化を反映させること（停車・建築時の隣接判定、またはクライアント側での隣接キャッシュ／描画切替）。
* ゴーグル表示にも、モーター隣接による M 台車状態（例：`Motorized (M-Bogey)` / 非隣接時は `Trailer (T-Bogey)` 等）を明示する。

---

## 2. 台車直結パンタグラフ（`bogey_pantograph`）の屋根上自由配置 ＆ 車両内モーター自動検知

### 2.1 配置制約の撤廃と車両内自動リンク
* 現実の車両と同様にパンタグラフを屋根上へ格好良く設置できるよう、`bogey_pantograph` を台車やモーターの真上に直接積まなくても機能するよう配置・検知制約を刷新する。
* 同一車両（`SubLevel`）内の屋根上など任意の位置に設置された `bogey_pantograph` が、**同一車両内の有効な `traction_motor`（および台車）を自動検知して電気を供給**し、高圧母線経由の編成全体への電力供給とも従来どおり連携させる。
* 同一車両に振り子台車が搭載されている場合、屋根上の任意位置に置いた `bogey_pantograph` でも **逆ロール水平維持** および **架線高さ自動追従（2 リンク解析 IK）** が屋根上座標基準で正しく機能すること。

---

## 3. 座席一人称カメラ傾斜の既定無効化

* `BulletTrainClientConfig` の `enable_seated_camera_roll` の既定値を **`false`** に変更する（`bullet_train-client.toml` のデフォルト動作を水平固定にする）。
* `SeatedCameraRollHandler` は削除せず、`enable_seated_camera_roll == false` 時に Sable 2.0.6 標準の座席カメラ傾斜を確実に水平（`0°`）へ相殺する状態を既定動作として維持すること。

---

## 4. Loconautics `AnalogController` での `S` キー加速バグの調査・修正

### 4.1 症状
* `bullet_train:traction_motor` を搭載した Sable サブレベル車両を Loconautics の `AnalogController` で操縦する際、周波数が正常に設定されているにもかかわらず **`S` キーを押すと減速せず加速してしまう**。

### 4.2 調査・修正要件
* Loconautics 0.1.4BETA の `AnalogController`（クライアント入力・サーバー受信・周波数リンク・`ConsistAccess` 等）を `javap` で解析し、`W` / `S` / `Space` キー入力時にどのフィールド（スロットル・目標速度・ブレーキ・進行方向・ギア等）がどのように変化するかを特定する。
* 本 Mod 側で `AnalogController` の指令を読み取って `traction_motor` の力行／制動へ変換している箇所の不具合（符号反転・絶対値化・進行方向基準ズレ・ブレーキ判定漏れ等）を修正する。
* 修正後、前進中に `S` キーを押すと適切に減速（または制動・逆転制御）され、意図しない加速が起きないことを実機確認する。

---

## 5. 架線敷設ツールでの架線高さ設定機能

### 5.1 機能要件
* 本 Mod の架線敷設ツール（アイテム）で架線を敷設する際、プレイヤーが **架線の敷設高さ** を任意に選択・設定できるようにする。
* 設定可能な高さ範囲は、パンタグラフの架線高さ自動追従と整合する軌道面基準帯（例：`+5.0 b 〜 +7.0 b`、または既存の `Style` プリセット＋細かな刻み幅 `0.25 b` / `0.5 b` 等。現行ツールの実装に合わせて最も使いやすい方式を Step 0 で提案すること）。
* 敷設された架線は設定された高さに厳密配置され、既存の `SweepPantographSensor` の空間検知およびパンタグラフの 2 リンク解析 IK 自動追従とシームレスに噛み合うこと。

### 5.2 操作 UI ＆ フィードバック
* ツール所持時の直感的な操作（例：スニーク＋マウスホイール、またはスニーク＋空中右クリック等、既存の他操作と競合しない入力）で高さを切り替えられるようにする。
* 高さ変更時にアクションバーへ現在設定高さ（例：`Catenary Height: +6.25 b (Standard)` 等）を表示し、アイテムのツールチップにも現在の設定高さを常時表示する（アイテムの DataComponent / NBT に保持）。
* 日英ローカライズ（`en_us.json` / `ja_jp.json`）もあわせて追加する。

---

## 6. 実行フローと検証ゲート

### Step 0：最小実地調査（実装前停止ゲート）
実装へ進む前に、以下 5 点を実コードおよび `libs/` 内 JAR から確認し、調査結果と実装方針を簡潔に報告して一度停止・承認を得ること：
1. Loconautics 0.1.4BETA の `Bearing Axle`（トランスミッション）が隣接台車を検知する条件（方向・距離）と、台車の色・見た目を変更している描画仕組み。
2. 現行の `TrainConsistSnapshot` / `BogeyPantographBlock` / `BogeyPantographVisual` における、モーター検知および `bogey_pantograph` の配置・検知制約の該当箇所。
3. 既存 6 両 EMU テスト編成（Dedicated Server）において、モーター隣接必須化へ変更した際に既存テストが破綻しないか（必要ならテスト編成の配置更新方針）。
4. Loconautics `AnalogController` の `W`/`S`/`Space` キー入力仕様と、本 Mod 側の推進・制動変換ロジックにおける `S` キー加速バグの根本原因。
5. 現行の架線敷設ツール・架線柱・架線生成ロジックにおける高さ決定箇所と、既存操作と競合しない高さ設定 UI 案（刻み幅・範囲・プリセット対応）。

### Step 1：実装・ビルド・検証・コミット
1. JDK 21 ビルド（`.\gradlew.bat build`）エラー `0` 件、`runClient` 起動ログの `Missing model` / `Unable to resolve texture` / 例外 `0` 件を確認。
2. Dedicated Server での実機検証：
   * モーター隣接台車のみ M 駆動として認識され、非隣接モーターが無効となること。
   * 屋根上配置の `bogey_pantograph` が同一車両内のモーターを検知して正常給電すること。
   * `AnalogController` 相当の `S` キー入力で減速（非加速）すること。
   * 架線敷設ツールの高さ設定が実敷設高さおよびパンタグラフの `wireWorldY` 検知へ反映されること。
3. 論理単位で git commit し、クライアント目視確認手順とあわせて報告すること。