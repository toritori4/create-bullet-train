# 機能仕様書：Create : Bullet Train — 座席一人称カメラ傾斜 ＆ シングルアームパンタグラフ折りたたみ（Stage 3D-1 拡張）

**対象プロジェクト:** `Create : Bullet Train`（Mod ID: `bullet_train`）  
**前提完了状態:** Phase 3 Stage 3D-1（全 9 種 3D モデル刷新・`ModPartialModels` 4 分割完了）＋ ATC 地上子双方向対応  
**目的:**  
1. 座席搭乗プレイヤーの一人称カメラを車体の合計描画ロール角（カント＋振り子）へ自然に連動させ、乗車時の没入感を高める。  
2. シングルアームパンタグラフ（`pantograph` / `bogey_pantograph`）を 4 パーツ可動化し、架線高さ自動追従・一括／個別昇降・非電化区間自動降下＆電化区間自動復帰・CEE 集電連動を実現する。

---

## 0. 不変ガードレール（厳守事項）
*   **サーバー側 Mixin 追加ゼロ**（既存クライアント専用 `ClientSubLevelVisualRollMixin` 1 点のみ維持。カメラ傾斜も NeoForge 公開イベントのみで実装すること）。
*   **走行中の `Level#setBlock` / `BlockState` 書き換えゼロ**（パンタ状態は `PantographBlockEntity` の NBT および `SyncCarriageVisualPayload` で同期すること）。
*   `LevelTickEvent.Post` 内での Sable 剛体への直接力・速度書き込みゼロ。
*   メインスレッドでの CEE ソルバー完了待ちゼロ。
*   既存ワールド後方互換（旧 NBT にパンタ昇降フラグが存在しない場合は `manualRaised = true` として安全に読み込むこと）。

---

## 1. Feature A：座席プレイヤーの一人称カメラ傾斜（クライアント完結）

### 1.1 実装方式
*   **使用 API:** NeoForge クライアントイベント `ViewportEvent.ComputeCameraAngles`（Mixin 追加なし）。
*   **参照データ:** 既存 `SyncCarriageVisualPayload` → `ClientCarriageVisualCache` に同期済みの合計描画ロール角 $\theta$（カント角＋振り子角）。新規 S2C パケットは追加しない。
*   **搭乗判定:** プレイヤーが座席（Create `SeatEntity` または Loconautics 運転席）に搭乗しており、所属する `ClientSubLevel` に有効な描画ロールが存在する場合のみ適用。
*   **視線方向（Yaw）への投影:**
    *   車両進行方向とプレイヤー視線 Yaw の相対角を $\Delta\psi$ とし、前向きで $+\theta$、後ろ向きで $-\theta$、横向き（車窓）で弱めのピッチ補正へ自然に投影する：
        *   $\text{roll} \mathrel{+}= \theta \cdot \text{rollScale} \cdot \cos(\Delta\psi)$
        *   $\text{pitch} \mathrel{+}= \theta \cdot \text{rollScale} \cdot \text{pitchProjection} \cdot \sin(\Delta\psi)$（符号は車体傾斜と地平線の見え方に一致させること）
    *   降車時・停車時・視点切替（三人称等）時は短い補間（lerp）で滑らかに `0°` へ復帰させ、画面のカクつきを防止する。

### 1.2 クライアント設定（`config/bullet_train-client.toml`）
| キー | 既定値 | 許容範囲 | 説明 |
|---|---|---|---|
| `enable_seated_camera_roll` | `true` | `boolean` | 座席搭乗時の一人称カメラ傾斜 ON/OFF |
| `seated_camera_roll_scale` | `0.8` | `0.0 〜 1.0` | カメラ傾斜の強度倍率（3D 酔い対策） |
| `seated_camera_pitch_projection` | `0.25` | `0.0 〜 1.0` | 車窓（横向き）視線時のピッチ連動倍率 |

---

## 2. Feature B：シングルアームパンタグラフ折りたたみ ＆ 架線高さ自動追従

### 2.1 Flywheel 4 パーツ可動アニメーション（`BogeyPantographVisual`）
*   Stage 3D-1 で 4 分割した `ModPartialModels`（台座・下枠アーム・上枠アーム・集電舟）を、展開率 $r \in [0.0, 1.0]$ に応じて連続的にリンク動作させる（開閉所要時間：約 `1.2 秒` の滑らか補間）。
*   既存の **逆ロール水平維持** とそのまま合算し、展開中・昇降中・折りたたみ中すべてでパンタグラフが水平を保つこと。
*   **架線高さ自動追従:**
    *   展開中（実効上昇状態）は、接触している実架線の高さ（軌道面 `+5 〜 +7 b` 帯）に合わせてアーム角度と集電舟の到達高さを自動調整する。
    *   リンク幾何の物理限界（干渉・貫通しない範囲）へクランプし、架線未接触時（上昇待機中など）は標準展開高さへ落ち着かせる。

### 2.2 状態モデルと操作トリガー（案 1 確定仕様）
パンタグラフの実効展開状態は、以下の **2 階層（編成指令 × 個別状態）＋ 自動降下判定** で決定する：

1. **編成一括指令（搭乗中キーバインド）：**
   *   既定キー **`P`**（Minecraft キー設定で変更可、C2S パケット送信）。
   *   **「上昇（自動追従：`AUTO_RAISE`）」↔「強制降下（`FORCE_LOWER`）」** の 2 状態をトグルし、アクションバーへ状態を通知する。
2. **個別トグル（右クリック）：**
   *   パンタグラフブロック（`pantograph` / `bogey_pantograph`）を直接右クリックすると、その個体の `manualRaised`（NBT 保存、既定 `true`）をトグルする（予備パンタのみ下げておく運用に対応）。
3. **非電化区間での自動降下 ＆ 電化区間での自動復帰（既定 ON）：**
   *   `AUTO_RAISE` かつ `manualRaised == true` のとき：
       *   架線が検知されない状態が `auto_lower_no_wire_delay_ticks`（既定 `50 ticks` ≒ `2.5 秒`）連続した場合、**自動降下**する（エアセクションやデッドセクション通過時の誤降下を防ぐヒステリシス）。
       *   自動降下中に再び架線を検知したら、即座に**自動再上昇（自動復帰）**する。
   *   `FORCE_LOWER` または `manualRaised == false` のときは、電化区間へ戻っても自動上昇させない。
4. **検証用デバッグコマンド：**
   *   `/btdebug panto <raise|lower|toggle>`（対象編成の編成一括指令を切替）
   *   `/btdebug panto auto_lower <true|false>`（非電化自動降下の実行時オーバーライド／確認）

### 2.3 空間検知と CEE 電気接続の分離（最重要設計要件）
*   自動降下中でも「再び架線下へ入ったこと」を検知できるよう、`SweepPantographSensor` の処理を以下に分離する：
    1. **空間検知（常時実行・低コスト）：** 線路直上の架線存在有無および接触架線高さを取得（自動復帰判定と架線高さ追従に使用）。
    2. **CEE 電気接続（実効上昇中のみ）：** 実効展開中かつ展開完了状態（折りたたみ中・強制降下・自動降下・個別 OFF を除外）のパンタグラフのみを `NeoForgeCeeCircuitBridge` の集電対象として登録する。
*   全パンタが降下状態のときは、無給電（力行 `0 W`・回生 `0 W`・VVVF 出力カット・保護制動は有効）となること。

### 2.4 サーバー設定（`config/bullet_train-phase3.toml`）
| キー | 既定値 | 許容範囲 | 説明 |
|---|---|---|---|
| `auto_lower_pantograph_non_electrified` | `true` | `boolean` | 非電化区間での自動降下＆電化区間での自動復帰 ON/OFF |
| `auto_lower_no_wire_delay_ticks` | `50` | `10 〜 200` | 自動降下までの無架線継続時間（エアセクション誤作動防止） |

---

## 3. 実行フローと検証ゲート

### Step 0：最小実地調査（実装前停止ゲート）
実装前に以下 3 点をコード／JAR から確認し、簡潔な設計報告を行って一度停止・承認を得ること：
1. 座席搭乗プレイヤーがどの `ClientSubLevel` に乗っているかをクライアント側で特定する API（Sable / Loconautics / Create `SeatEntity`）。
2. Stage 3D-1 のパンタグラフ 4 パーツ（`ModPartialModels`）のピボット座標と、折りたたみ（`r=0`）〜架線高さ追従（`+5〜+7 b`）まで干渉・貫通しないリンク幾何計算式。
3. `SweepPantographSensor` における空間検知と CEE 電気接続の分離設計、および既存エアセクション 2 段階 BBM への無影響確認。

### Step 1：実装・ビルド・検証
1. JDK 21 ビルド（`.\gradlew.bat build`）エラー 0 件、`runClient` 起動ログでのモデル／テクスチャ警告・例外 0 件。
2. Dedicated Server での基本動作検証：
   *   `/btdebug panto lower` → 全パンタ降下で CEE 電力 `0 W`・VVVF カット・走行中 `BlockState` 書換 0 件を確認。
   *   `/btdebug panto raise` → 再上昇・再集電復帰を確認。
   *   無架線区間進入 → `50 ticks` 後に自動降下 → 電化区間復帰で自動再上昇（エアセクション通過時は誤降下 0 件）を確認。
3. クライアント目視確認手順（座席カメラ傾斜・パンタ開閉アニメ・架線高さ追従）を案内して報告すること。