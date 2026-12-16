# Antigravity 実行指示書：Create : Bullet Train — Phase 3 Stage 3C（データパック／リソースパック外部公開仕様＆Sable 物理ロール小規模評価）

**対象プロジェクト:** `Create : Bullet Train`（Mod ID: `bullet_train`）  
**基準仕様:** 設計仕様書 v1.2 §5.2（Phase 3 スコープ）＋ Stage 3A/3B 検証サマリー申し送り  
**前提完了状態:** Phase 0A / 0B / Phase 1（1A・1B） / Phase 2（2A・2B） / Phase 3 Stage 3A（`1a20d56`）・Stage 3B（`b90847c`, 全 7 ゲート PASS）  
**Stage 3C の目的:**  
① 車種別パラメータ（`rolling_stock_profiles/*.json`）および VVVF 音響プロファイル（`vvvf_profiles/*.json`）の **データパック／リソースパック外部公開仕様** を整備し、`/reload`・外部パック差し替え・不正 JSON 時の安全なフォールバックを実機検証する。  
② 現行の「描画ロール限定（`ClientSubLevel#renderPose` 1 点 Mixin＋水平物理維持）」に対し、**Sable 剛体への物理ロール適用の安全性・安定性を小規模比較評価** し、定量根拠をもって正式仕様（描画ロール限定を確定するか、実験オプションとして残すか）を最終決定する。

---

## 0. 厳守事項・スコープ境界（STOP 条件）

### スコープ外（Stage 3C では実装しない）
*   架線延線車（凍結継続）
*   全ブロック／アイテムのサバイバルクラフトレシピ一式・Ponder チュートリアル・リリース最終点検（Stage 3D）

### 絶対禁止事項（不変ガードレール）
*   走行中の `Level#setBlock` / `BlockState` 書き換え（0 件維持）
*   `LevelTickEvent.Post` 内での Sable 剛体への直接力・速度・トルク書き込み（0 件維持）
*   メインスレッドでの CEE ソルバー完了待ち（`Future#get()` 等、0 件維持）
*   **サーバー側 Mixin の追加禁止:** 物理ロール評価を含め、サーバー側は公開 API のみで実装すること（既存クライアント専用 `ClientSubLevelVisualRollMixin` 1 点のみ維持）
*   制御優先順位 **`[1] サーバー側エンジン保護 ＞ [2] デジタル ATC ＞ [3] ATO / 手動`** および `b_min = 6.0 b/s²` の劣化
*   物理ロール実験機能のデフォルト有効化禁止（既定は必ず `experimental_physical_roll = false` の描画ロール限定とし、既存挙動を一切壊さないこと）

### 停止・エスカレーション条件
*   Sable 2.0.6 / Loconautics 0.1.4BETA の公開 API 調査（Step 0）の結果、サーバー側 Mixin なしでは `RailGlue` の水平拘束と競合せずに物理ロールを付与する手段自体が存在しない場合 → **物理ロール実装は無理に行わず、Step 0 時点で「描画ロール限定を正式仕様として確定」する技術根拠レポートを作成してデータパック整備へ集中する（正常な早期決着）**。

---

## 1. Stage 3C 確定設計仕様

### 1.1 データパック公開仕様：`rolling_stock_profiles`（サーバー側・`/reload` 対応）
*   **配置パス:** `data/<namespace>/bullet_train/rolling_stock_profiles/<id>.json`
*   **読み込み＆同期:** NeoForge `AddReloadListenerEvent`（`SimpleJsonResourceReloadListener`）で読み込み、`OnDatapackSyncEvent`（プレイヤーログイン時および `/reload` 実行時）に必要メタデータをクライアントへ同期する。
*   **内蔵デフォルトプロファイル（例 3 種以上）:**
    1. `bullet_train:hsr_emu_default`（新幹線・高速電車標準：高速台車・`motor_rated_power_w = 275 kW`・`vvvf_sic_hsr`）
    2. `bullet_train:tilting_emu_express`（在来線振り子特急電車：`active_tilting`・`vvvf_gto_tilting`）
    3. `bullet_train:tilting_dmu_express`（非電化振り子気動車：外部動力前提・空力/振り子係数定義）
*   **定義可能パラメータ（すべて安全クランプ付き・省略時は既定値へフォールバック）：**
    *   `propulsion`: `motor_rated_power_w`, `motor_rated_regen_power_w`, `max_consist_traction_power_w`, `operational_max_speed_bps`
    *   `bogie`: `comfort_tilt_factor`, `derail_tilt_factor`, `max_tilt_deg`, `hunting_threshold_bps`（※ サーバー側保護下限 `b_min` や過電圧上限 `20,000 V` 等の安全不変条件はデータパックから緩められない設計とする）
    *   `aerodynamics`: `davis_a`, `davis_b`, `c_aero_multiplier`
    *   `audio`: `default_vvvf_profile`（リソースパック側 `vvvf_profiles` の ID 参照）
*   **異常耐性（Fail-Safe バリデーション）：**
    *   構文エラー JSON・欠損フィールド・範囲外異常値（負の質量/出力、`NaN`、`Infinity`、上限超過）を含む外部データパックが投入されても、サーバーをクラッシュさせず警告ログ 1 行を出力して該当プロファイルをスキップ（または安全クランプ／既定プロファイルへフォールバック）すること。
*   **編成への適用＆動的反映:**
    *   編成単位でプロファイル ID を保持（コマンド `/btdebug phase3c set_profile <profile_id>` および `TrainComputer` 連携）し、`/reload` 実行時に走行中の編成でも次 tick から安全に新パラメータが反映され（`C_aero` キャッシュも `/reload` 世代変化時のみ 1 回再計算）、`BlockState` 書換えや物理スパイクを起こさないこと。
*   **公開スキーマ文書:** 外部パック制作者向けに `docs/datapack_schema.md`（JSON フィールド一覧・型・クランプ範囲・サンプルパック構成・`vvvf_profiles` 拡張手順）を作成する。

### 1.2 リソースパック公開仕様：`vvvf_profiles`（クライアント側・リロード検証）
*   既存の `assets/<namespace>/vvvf_profiles/*.json` 読み込み経路（`VvvfSoundProfile` / `ClientVvvfSoundManager`）を点検し、以下を保証する：
    *   他ネームスペース（例：`custom_pack:vvvf_custom_igbt`）からの追加および `bullet_train:*` の上書きがリソースリロード時に即時反映されること。
    *   不正なピッチ範囲（OpenAL `[0.5, 2.0]` 外）・欠損サウンド ID・破損 JSON に対してクラッシュせず安全クランプ／既定フォールバックすること。
    *   `rolling_stock_profiles` の `default_vvvf_profile` 変更が `SyncCarriageVisualPayload` 経由でクライアント音響へ正しく伝播すること。

### 1.3 Sable 物理ロールの小規模安全性評価（実験フラグ・定量比較）
*   **設定フラグ:** `config/bullet_train-phase3.toml` に `experimental_physical_roll = false`（既定 `false`）を追加。
*   **Step 0 の公開 API 調査に基づく分岐:**
    *   **経路 A（公開 API で物理ロール付与が可能な場合）:** `ForgeSablePrePhysicsTickEvent` の `LOW` 境界のみで実験的物理ロールを適用し（サーバー側 Mixin ゼロ）、`R ≈ 54–56 b・10°` 連続カント曲線および `R ≈ 32 b` 振り子急曲線にて **描画ロール限定（`false`）vs 物理ロール（`true`）** を同一編成で各 3 回比較計測する。
        *   **評価指標:** ①連結破綻・脱線・`MAX_COUPLING_STRESS = 1.5` 超過回数、②パンタグラフ集電瞬断・異フィーダー橋絡回数、③ロール角追従誤差・振動発散有無、④サーバー MSPT 差分。
        *   **採否基準:** 1 件でも脱線・連結破綻・集電瞬断・制御発振が発生した場合は **「描画ロール限定を正式仕様として確定」** し、結果を `docs/phase3c_physical_roll_eval.md` に記録する（`experimental_physical_roll` は既定 `false` のまま維持または撤去判断）。
    *   **経路 B（公開 API では `RailGlue` 競合なく付与できない場合）:** バイトコード根拠を `docs/phase3c_probe_report.md` および `docs/phase3c_physical_roll_eval.md` へ明記し、**「描画ロール限定を正式仕様として確定」** する。

---

## 2. Step 0：最小実地調査（実装前ゲート）

実装前に以下を既存コードおよび `libs/` JAR から確認し、`docs/phase3c_probe_report.md` へ完全修飾クラス名・メソッドシグネチャ付きで記録して一度停止・報告すること。

1. **Sable 2.0.6 / Loconautics 0.1.4BETA の物理ロール介入可否（最優先判定）:**
   *   `CarriageRoll`・`RailGlue`・`SableTrainDriver`・`RigidBodyHandle`（`ForceTotal#applyTorque` / `applyAngularImpulse` / `orientation` 拘束）を `javap -c` で確認し、**サーバー側 Mixin ゼロ** でカント／振り子ロールを剛体へ与えた場合に `RailGlue` の姿勢復元ばねや `loconautics:no_wheel_lift`・`SweepPantographSensor`・`KnuckleJoint` とどう相互作用するかを特定する（経路 A か経路 B かの判定案を提示）。
2. **NeoForge 1.21.1 データパック同期＆リソースリロード経路:**
   *   `AddReloadListenerEvent`・`OnDatapackSyncEvent`・`RegisterClientReloadListenersEvent` の正確な登録先（Mod Bus vs Game Bus）と、既存 `VvvfSoundProfile` ローダ・`AerodynamicsModel` キャッシュ・`TrainConsistSnapshot` のプロファイル反映フックを確認する。
3. **既存テストワールドの編成状態確認:**
   *   Stage 3B 完了時点のワールド状態（`z=-10` `b7001844`, `z=+10` `935e00c9`, `z=+120` `c3cfe1d4`, および `ba44513c` の残置状況）を踏まえ、Stage 3C の実機検証に最適な試験編成配置を整理する。

---

## 3. Step 1：Stage 3C 実装＆自動検証スクリプト（`scripts/verify_phase3c.py`）

*   **新規/変更コンポーネント:**
    *   `datapack/RollingStockProfile.java`, `datapack/RollingStockProfileManager.java`（バリデーション・安全クランプ・`/reload` 世代管理）
    *   `network/SyncRollingStockProfilesPayload.java`（ログイン＆`/reload` 時 S2C 同期）
    *   `data/bullet_train/bullet_train/rolling_stock_profiles/*.json`（内蔵デフォルトプロファイル 3 種以上）
    *   `client/sound/VvvfSoundProfile.java` / `ClientVvvfSoundManager.java`（外部リソースパック・不正 JSON フォールバック強化）
    *   （経路 A の場合のみ）`bridge/loconautics/ExperimentalPhysicalRollController.java`（既定 OFF）
    *   `docs/datapack_schema.md`（外部パック制作者向けスキーマ仕様書）
    *   `debug/Phase3cCommands.java` / `debug/Phase3cTelemetryLogger.java`（CSV 出力 `run/logs/bullet_train/phase3c/<test_id>_run<N>.csv`）
*   **自動検証スクリプト:** `scripts/verify_phase3c.py`（`--self-test` 内蔵）を作成し、下記全ゲート＋`latest.log` 異常 0 件を機械判定する。

---

## 4. Step 2：Dedicated Server 検証ゲート（`3C-T1`〜`3C-T4`, `3C-REG`）

| テスト ID | シナリオ | 合格基準（PASS 条件） |
|---|---|---|
| **3C-T1**<br>外部データパック差し替え＆`/reload` 動的反映 | テスト用外部データパック（カスタム `rolling_stock_profiles`）を `world/datapacks/` へ配置し、`/reload` 前後で 6 両 EMU の定格出力・最高速度・振り子係数・`C_aero` が動的変化することを計測（**3 回**） | ①`/reload` でサーバー再起動なしに新パラメータが即時反映、②`C_aero` 再計算は `/reload` 時のみ 1 回（走行中再計算 **0 回**）、③出力・速度変化が実車走行 CSV で定量確認できること |
| **3C-T2**<br>不正データパック／リソースパック耐性 | 破損 JSON・負の出力・`NaN`・安全上限超過を含む不正データパックおよび不正 VVVF プロファイルを投入してリロード検証（**3 回**） | ①クラッシュ・例外伝播 **0 件**、②不正値は拒否または安全クランプされ、サーバー側保護 `b_min = 6.0`・過電圧上限 `20,000 V` が不変維持されること、③有効な既定プロファイルで正常走行可能 |
| **3C-T3**<br>VVVF プロファイル連携＆外部上書き検証 | `rolling_stock_profiles` の `default_vvvf_profile` 変更＋外部カスタム VVVF プロファイル参照で、M 車／T 車／非電化車の音響遷移を計測 | ①`default_vvvf_profile` 切替が M 車音響へ正しく反映、②T 車・非電化車のモーター系 6 層は引き続き `instantiated=false`・音量 `0.0`、③サーバー負荷増 **`0.000 ms`** |
| **3C-T4**<br>Sable 物理ロール小規模評価（経路 A / B） | **経路 A:** カント曲線＆急曲線で描画ロール限定 vs 実験的物理ロールを比較走行（各 **3 回**）。<br>**経路 B:** 公開 API 制約の定量・バイトコード検証を完了し、描画ロール限定での曲線 3 回回帰を確認。 | 比較データまたは技術根拠レポート（`docs/phase3c_physical_roll_eval.md`）を確定し、正式アーキテクチャ決定と既定値 `experimental_physical_roll = false` の安全性を実証 |
| **3C-REG**<br>Stage 3A/3B 回帰確認 | 6 両 4M2T EMU（無人 ATO 停止精度 `<= 0.20 b`・`substeps=3/3/0`・橋絡 0）、非電化振り子（CEE `0.0 W`）、ストリンガー施工＆Undo（残骸 `0/0`）の無劣化確認 | 全項目 PASS、`latest.log` 異常 **0 件** |

---

## 5. 成果物と完了報告フォーマット
1. `docs/phase3c_probe_report.md`
2. `docs/datapack_schema.md`
3. `docs/phase3c_physical_roll_eval.md`（物理ロール評価結論レポート）
4. Stage 3C 実装コード一式（論理単位コミット）
5. `scripts/verify_phase3c.py`（`--self-test` PASS）および生 CSV ログ（`run/logs/bullet_train/phase3c/`）
6. `docs/phase3c_verification_summary.md`（全ゲート定量結果・Stage 3D 申し送り事項）