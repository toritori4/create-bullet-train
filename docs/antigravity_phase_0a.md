# Antigravity 実行指示書：Create : Bullet Train — Phase 0A（走る・止まる実証）

**対象プロジェクト:** `Create : Bullet Train`（Mod ID: `bullet_train`）  
**基準仕様:** 設計仕様書 v1.2（Phase 0A スコープ）  
**実行目的:** CEE なし・単行・直線・事前生成済み Dedicated Server 環境で、「走行許可（Movement Authority）の算出」と「物理境界での安全な駆動抑止・強制制動・フェイルセーフ代替出力」を分離実装し、5 つの定量試験（`0A-T1`〜`0A-T5`）で実証する。

---

## 0. 厳守事項・スコープ境界（STOP 条件）

以下を逸脱する実装・推測は禁止する。

* **スコープ外（Phase 0A では一切実装しない）:**
  * Create: Electro Energetics（CEE）連携、架線、パンタグラフ、接地ボギー、高圧母線
  * カント描画、Flywheel Visual、レンチ GUI、振り子台車、ATC/ATO、地上子、空力計算
  * 2 両以上の編成連結、分岐器、曲線軌道
* **絶対禁止事項:**
  * 走行中の `Level#setBlock` / `BlockState` 書き換え（Sable 2.0 / Rapier3D 再入デッドロック要因）
  * `LevelTickEvent.Post` 内での Sable 剛体への直接力・速度書き込み
  * 未確認の Loconautics / Sable 内部メソッド名を推測してコードを書くこと（必ず `libs/` 内 JAR を `javap` / デコンパイル等で確認してから実装する）
* **停止・エスカレーション条件（即座に作業を止め報告すること）:**
  * `libs/` に必要な JAR が揃っていない場合
  * Loconautics / Sable 2.0 に安全な物理境界フック（または Mixin 差し込み点）が特定できない場合
  * Dedicated Server 起動時に依存 Mod 起因のクラッシュ・ハングが再現する場合

---

## 1. Step 0：環境ロックと内部フック実地調査（実装前ゲート）

コードを書く前に以下を実施し、調査結果を `docs/phase0a_probe_report.md` に記録する。

1. **依存 JAR の固定（`deps-lock.json` 生成）:**
   * 対象: Minecraft 1.21.1 / NeoForge 21.1+ / Create 6.0 / Sable 2.0 / `sable_rapier`（Sable の `META-INF/jarjar/` から抽出） / Create Simulated 1.3 / Create: Loconautics。
   * 全 JAR のファイル名・厳密バージョン・SHA-256 ハッシュを `deps-lock.json` に記録し、`build.gradle` でローカルピン留めする（CEE は Phase 0A の実行環境から除外する）。
2. **Loconautics / Sable 2.0 内部フック調査:**
   * JAR 内のクラス構造を調査し、以下 4 点を確定して `docs/phase0a_probe_report.md` へ明記する。
     1. 単行車両（サブレベル剛体）の位置・速度・在線/脱線状態・車体世代（再組立/解結/ディメンション移動イベント）の取得経路。
     2. 物理ステップの実行タイミング（1 ゲーム tick あたりのサブステップ数）と、駆動・制動を安全に書き込める物理境界フック候補。
     3. Loconautics 標準の走行抵抗・制動ロジックとの干渉有無。
     4. Sable コライダーの準備完了をチャンク単位で直接観測できる API の有無（存在しない場合は `ChunkStatus.FULL 到達後 +2 tick` を**試験用推定値**として記録）。

---

## 2. Step 1：Phase 0A 最小実装仕様

パッケージルートは `com.example.bullettrain`（既存リポジトリの規約があればそちらを優先）とする。

### 2.1 `TrackCursor`（`control/TrackCursor.java`）
* フィールド: `ResourceKey<Level> dimension`, `long graphRevision`, `DirectedTrackEdge directedEdge`, `double s`, `List<DirectedTrackEdge> traversedEdgesSinceLastTick`。
* 前 tick からの移動で跨いだ有向エッジ列を順序保持する。Sable 側で脱線時は線路へ再投影せず、`derailed = true` として直前占有を保持する。

### 2.2 `SplineChunkPreloader`（`control/SplineChunkPreloader.java`）
* **独自 `TicketType`:** `(UUID trainId, int tier)` をキーに `ServerChunkCache#addRegionTicket` / `removeRegionTicket` を管理。
* **Tier 1（編成全体占有）:** 単行でも車体・台車全体が占有するチャンク＋前後安全余裕を保持。**完全停止後も車体占有 Tier 1 は解放せず維持する。**
* **連続走行可能距離 `d_ready`:** 先頭位置から予約・開通済みの直線 `TrackGraph` に沿って、以下 3 条件を連続して満たす最遠距離を返す。
  1. `ChunkStatus.FULL` 到達済み
  2. 必要 Ticking 状態到達済み
  3. Sable コライダー準備完了（直接観測不可なら `FULL + 2 tick` 推定値）
* **Sticky Permit（既許可チケット保護）:** 一度走行許可を出した区間の自前チケットは、編成後端が通過するか完全停止するまで**予算都合で絶対に剥がさない**。予算枯渇時は「新規先読みの延伸のみ」を停止する。
* **実効ロード数計測:** `addRegionTicket` の半径引数によるレベル伝播を含めた**伝播込みの実効ロードチャンク数**を毎 tick 集計する。
* **試験用制御フック（コマンド操作用）:**
  * `freezePermitExtension(UUID trainId, boolean freeze)`（前方走行許可の延伸を意図的に停止／再開）
  * `setGlobalBudgetCap(int maxEffectiveChunks)`（予算枯渇シミュレーション用）

### 2.3 `ProtectionEnvelopeController`（`control/ProtectionEnvelopeController.java`）
* 毎 tick 以下の停止式を評価し、**今 tick の駆動指令を出した後も条件を満たせるか**を判定する。

$$d_{\mathrm{ready}} \ge d_{\mathrm{delay}} + \frac{v_{\mathrm{brake}}^2}{2b_{\min}} + m$$

* **パラメータ定義:**
  * $b_{\min}$: 非常・保護制動のゲーム上最低保証減速度（過熱・滑走の影響を受けない定数。試験開始前に設定値へ固定）。
  * $d_{\mathrm{delay}}, v_{\mathrm{brake}}$: 観測から保証制動が立ち上がるまでの最大移動距離および最大予測速度（遅延中の残留駆動・勾配を見込む）。
  * $m$: 境界手前の安全余裕距離。
* **制御出力:**
  * 停止条件を満たせない場合、制動より先に**駆動を 0 へ抑止**し、保護制動（$b_{\min}$ 相当）を出力する。
  * **非対称ヒステリシス:** $d_{\text{ready}}$ 縮小時は即時抑止・制動。再加速は余裕距離が連続 20 ticks 以上確保され、かつ前方許可が有効になるまで抑止する。
  * 完全停止後は、前方許可の再取得＋車体世代の再確立が完了するまで発車を禁止する。

### 2.4 `TrainPhysicsBridge`（`bridge/loconautics/TrainPhysicsBridge.java`）
* **コマンド定義:**
  `record PhysicsCommand(long cmdId, long targetTick, long carriageGeneration, double allowedTraction, double brakeAccel)`
* **メインスレッド側（`LevelTickEvent.Post`）:** 観測・`TrackCursor` 更新・`ProtectionEnvelopeController` 評価・次 tick 用 `PhysicsCommand` のスロット格納のみ行う（物理への直接書き込み禁止）。
* **物理境界フック側（Step 0 で特定したフック）:**
  * 1 ゲーム tick 内の呼び出し回数（`substep_idx` / `substep_count`）を追跡し、力積の重複適用を防ぐ。
  * `targetTick` と `carriageGeneration` を照合し、結果を `OK` / `MISS` / `EXPIRED` / `GEN_MISMATCH` に分類。
  * **`OK` 以外（欠落・期限切れ・世代不一致）の代替出力（必須）:** 旧駆動を一切保持せず、**走行中は「駆動 = 0、保護制動（$b_{\min}$）」、停止中は「駆動 = 0、保持制動」**を強制適用する。世代再確立＋前方許可再取得まで発車不可。
* **試験用故障注入フック（コマンド操作用）:**
  * `injectCommandDrop(UUID trainId, int ticks)`（意図的な 1 tick 指令欠落・期限切れ注入）
  * `bumpCarriageGeneration(UUID trainId)`（意図的な世代変更注入）

### 2.5 `Phase0aTelemetryLogger`（`debug/Phase0aTelemetryLogger.java`）
* 出力先: `run/logs/bullet_train/phase0a/<test_id>_run<N>.csv`
* 必須カラム（毎 tick および毎物理サブステップ記録）:
  ```csv
  obs_tick,cmd_id,cmd_gen,apply_tick,substep_idx,substep_count,cmd_status,speed_bps,tip_s,permit_end_s,d_ready,env_v,applied_traction,applied_brake,effective_loaded_chunks
  ```

### 2.6 試験制御コマンド（`/btdebug phase0a ...`）
Dedicated Server コンソールまたは OP 権限から全自動・再現実行できるよう、以下を実装する。
* `/btdebug phase0a start <test_id> <run_no>` / `stop`（ログ記録開始・終了）
* `/btdebug phase0a freeze_permit <on|off>`
* `/btdebug phase0a drop_cmd <ticks>`
* `/btdebug phase0a bump_gen`
* `/btdebug phase0a set_budget <max_effective_chunks>`
* `/btdebug phase0a set_mode <uncontrolled|vanilla_brake|hsr_protection>`（`0A-T1` 比較用）

---

## 3. Step 2：Dedicated Server 試験環境と 5 つの検証シナリオ

### 3.1 試験ワールド固定条件
* **サーバー:** Dedicated Server（`--nogui`）、フラットワールド、天候・時間固定、モブスポーン OFF。
* **試験線:** 直線・平坦（勾配 0）・事前生成済み（全長 2,000 ブロック以上）。**試験中の線路編集・破壊は禁止。**
* **車両:** Create: Loconautics 単行車両 1 両（CEE 機器なし）。
* **事前固定パラメータ:** $b_{\min}$、想定最大遅延 $\tau$、余裕距離 $m$、初速 75.0 blocks/s を試験着手前に `config/bullet_train-phase0a.toml` へ固定し変更しない。

### 3.2 試験ケース一覧（`0A-T1`〜`0A-T5`）

| テスト ID | 実行手順 | 合格基準（PASS 条件） |
|---|---|---|
| **0A-T1**<br>物理ベースライン比較 | 直線上で ①`uncontrolled`（無介入）②`vanilla_brake`（標準制動）③`hsr_protection`（HSR 保護制動）を初速 75 b/s から各 **3 回** 走行 | ログ上で標準摩擦・制動との二重計上がなく、`substep_count` と実減速度から力積重複適用が 0 件であること |
| **0A-T2**<br>許可延伸停止（回帰 10 回） | 初速 75 b/s で巡航中（**うち最低 3 回はプレイヤーログアウト＝無人状態**）に `freeze_permit on` を発行。これを **連続 10 回** 実施 | 10 回すべてで：①全 tick を通じて `tip_s <= permit_end_s`（超過 0 件）、②制動立ち上がり遅延が想定 $\tau$ 以内、③境界手前で完全停止（`speed_bps == 0`） |
| **0A-T3**<br>指令 1 回欠落・期限切れ | 初速 75 b/s 巡航中（3 回）および減速中（3 回）に `drop_cmd 1` を注入し、直後に許可延伸も停止 | 欠落 tick で `cmd_status` が `MISS` / `EXPIRED` となり、代替出力（`applied_traction == 0`, `applied_brake >= b_min`）が即座に作動。旧駆動残留なく許可終端手前で完全停止 |
| **0A-T4**<br>世代変更・停止後再発車 | 走行中（3 回）および停止中（3 回）に `bump_gen` を実行し、その後手動で発車操作を試行 → 許可再取得＋世代再確立後に再発車 | ①`GEN_MISMATCH` で旧指令破棄→保護/保持制動へ移行、②完全停止後も車体占有 Tier 1 が維持、③**前方許可再取得＋世代再確立前の発車試行は 100% 抑止**、④再確立後に正常発車 |
| **0A-T5**<br>予算枯渇＆実効ロード数 | `set_budget` を意図的に低く設定して 75 b/s で走行（3 回） | 予算枯渇時に新規先読み延伸のみ停止し、既許可 Sticky Permit が剥がされず `tip_s <= permit_end_s` のまま完全停止。`effective_loaded_chunks` が全 tick 記録されること |

---

## 4. Step 3：自動判定スクリプトと合否ルール

CSV ログを解析する検証スクリプト `scripts/verify_phase0a.py` を作成し、主観を排した機械判定を行う。

* **PASS:** `0A-T1`〜`0A-T5` の全反復で合格基準を 100% 満たし、サーバーログに例外・デッドロック・ハング（ウォッチドッグ警告含む）が 0 件。
* **FAIL:** 以下のいずれかが 1 件でも発生した場合。
  * 任意の tick で `tip_s > permit_end_s`（許可終端超過）
  * `MISS` / `EXPIRED` / `GEN_MISMATCH` 発生 tick に `applied_traction > 0` が残留
  * 停止後の再許可前発車が 1 回でも成功
  * サブステップ重複適用または標準制動との二重計上を検出
  * Dedicated Server のハング・クラッシュ
* **INCONCLUSIVE:** 試験インフラ側の不具合（ワールド未生成、テスト車両の初期加速未達など）で測定前提が崩れた場合。原因を特定し再実行する。

---

## 5. 最終成果物と完了報告フォーマット

Phase 0A 完了時に以下をリポジトリへコミットし、サマリーを報告すること。

1. `deps-lock.json`（全依存 JAR の厳密バージョン・SHA-256 ハッシュ）
2. `docs/phase0a_probe_report.md`（Loconautics / Sable 物理フック・サブステップ数・コライダー準備観測 API 有無・`+2 tick` 校正結果の記録）
3. Phase 0A 実装コード一式（`bullet_train` モジュール）
4. `scripts/verify_phase0a.py` および全テストの生 CSV ログ（`run/logs/bullet_train/phase0a/`）
5. `docs/phase0a_verification_summary.md`（以下フォーマットの検証結果サマリー）

```markdown
## Phase 0A 検証サマリー
- 判定: PASS / FAIL / INCONCLUSIVE
- 検証環境: MC 1.21.1 / NeoForge X.X.X / Create X.X.X / Sable X.X.X / Loconautics (SHA-256)
- 実測物理仕様: 1 game tick = N substeps / 物理境界フック = <Class#method> / コライダー準備 = <実測値 or 推定 +N tick>
- 0A-T1 (ベースライン 3x3回): PASS/FAIL（二重計上: なし/あり、重複適用: なし/あり）
- 0A-T2 (許可延伸停止 10回 / うち無人 M回): PASS/FAIL（最大超過: X b、最大遅延: Y tick、最小停止余裕: Z b）
- 0A-T3 (指令欠落 6回): PASS/FAIL（旧駆動残留: 0件）
- 0A-T4 (世代変更・再発車抑止 6回): PASS/FAIL（許可前発車: 0件）
- 0A-T5 (予算枯渇 3回): PASS/FAIL（最大実効ロードチャンク数: N）
- 次フェーズ（Phase 0B: CEE 統合）への申し送り事項:
```