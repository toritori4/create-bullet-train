# Antigravity 実行指示書：Create : Bullet Train — Phase 0B（集電・非同期回路統合実証）

**対象プロジェクト:** `Create : Bullet Train`（Mod ID: `bullet_train`）  
**基準仕様:** 設計仕様書 v1.2（§3.2 / §4.1 / §5.2 Phase 0B スコープ）  
**前提完了状態:** Phase 0A 全 5 シナリオ・34 ラン PASS 済み（`b865fe1`）  
**実行目的:** Phase 0A と同一の直線・事前生成済み Dedicated Server 試験線へ **Create: Electro Energetics（CEE 1.1.4）** を統合し、①Step 1.5 観測直後無効化・非同期 4A/4B 分離・`circuitGeneration`・TTL による安全な単行集電、②給電区分（2 フィーダー）での Break-Before-Make・橋絡ゼロ、③既製変圧器による持続負荷・加速ピーク・試験用逆送源の回生受入実測を実証する。

---

## 0. 厳守事項・スコープ境界（STOP 条件）

### スコープ外（Phase 0B では実装しない）
*   2 両以上の編成連結、高圧母線カプラーの実車連結運用（Phase 1）
*   連続カント描画、Flywheel Visual、レンチ GUI、振り子台車（Phase 1）
*   SU 駆動トレインコンピュータ、デジタル ATC / ATO、地上子、空力キャッシュ、実車協調回生ブレーキ（Phase 2）
*   架線ストリンガー・延線車（Phase 3）

### 絶対禁止事項
*   **メインスレッドでの CEE ソルバー完了待ち（ブロッキング待機・`Future#get`・ロック奪取による待機）**
*   走行中の `Level#setBlock` / `BlockState` 書き換え（Sable 2.0 / Rapier3D 再入デッドロック要因）
*   `LevelTickEvent.Post` 内での Sable 剛体への直接力・速度書き込み
*   未確認の CEE 内部クラス・メソッド名を推測してコードを書くこと（必ず `libs/` 内 JAR を `javap` 等で確認してから実装する）
*   Phase 0A の停止保護契約（`0A-T1`〜`0A-T5`）を劣化させる変更

### 停止・エスカレーション条件（即座に作業を止め報告すること）
*   `libs/` に `create-electro-energetics`（1.1.4 / MC 1.21.1 NeoForge）JAR が存在しない場合
*   CEE 1.1.4 内部に、メインスレッドをブロックせず仮想ノード／仮想抵抗を追加・更新・削除できる安全な経路が特定できない場合
*   CEE 投入後の Dedicated Server 起動時に依存 Mod 起因のクラッシュ・ハングが再現する場合

---

## 1. Phase 0A からの申し送り反映事項（Phase 0B 必須継承）

1. **`GhostWheelBodies` 慣性結合の維持:** CEE 由来の駆動力積および制動力積も、車体 `ServerSubLevel` と `GhostWheelBodies.wheelBodiesOf(subLevelId)` の全車輪剛体へ同一の `dv_world` で同時適用すること。
2. **Sable 普遍抵抗（`0.09 * v`）の明示計上:** 75.0 b/s 巡航時は `0.09 * 75 ≈ 6.75 b/s²` のベースライン減衰が常時作用する。Phase 0B のベンチマークでは、この抗力を打ち消して 75.0 b/s を維持できる推力・電力スケールを実測・記録すること（`bearingAxleMaxSpeed = 100.0`、`substepsPerTick = 2`・上限 80.0 b/s を維持）。
3. **`permitFrozen` 停止直前の微惰行解消:** `ProtectionEnvelopeController` において `permitFrozen` 中は `brakingLatched` を維持し、停止直前（`v ≈ 0.055 b/s`）の一時惰行を解消すること（変更後に Phase 0A 回帰テストで悪化がないことを確認）。

---

## 2. Step 0：CEE 1.1.4 ロックと内部 API 実地調査（実装前ゲート）

実装コードを書く前に以下を実施し、調査結果を `docs/phase0b_probe_report.md` に記録して一度停止・報告すること。

1. **依存ロック更新（`deps-lock.json` / `build.gradle`）:**
   *   `libs/` 内の CEE 1.1.4 JAR（および同梱 Jar-in-Jar があればすべて）のバージョン・SHA-256 を `deps-lock.json` へ追記し、`build.gradle` へピン留めして `./gradlew build`（JDK 21 指定）が通ることを確認する。
2. **CEE 1.1.4 内部構造の実地調査（`docs/phase0b_probe_report.md`）:**
   *   `javap` 等で CEE JAR を直接解析し、以下の 6 点を**完全修飾クラス名・メソッドシグネチャ・スレッドモデル付き**で記録すること。
     1. **回路網の保持と別スレッド実行構造:** `InfrastructureSavedData`（または相当クラス）のシミュレーションループ、スレッド間同期方式、1 ゲーム tick あたりのソルバー実行回数と結果公開タイミング。
     2. **仮想ノード／仮想エッジ（接地・パンタ接触・試験用逆送源）の注入経路:** 実ブロックを書き換えずに仮想抵抗接続・電圧源／電流源を追加・更新・削除できる API または安全なフック。
     3. **トポロジ変更 vs 抵抗値連続更新のコスト差:** 接続先ノードの切替と、同一エッジの抵抗値書き換えで、CEE 内部の回路グラフ再構築（行列再編成）がどう異なるか。
     4. **Break-Before-Make の実証可否:** CEE 側で「旧接続削除がソルバーへ反映済みであることの確認」または「旧削除＋新追加を中間状態なしで適用する一括更新」が可能か（不可能な場合は仕様 v1.2 に従い「切替中無給電」を確定方針とする）。
     5. **架線（Catenary）データの空間索引構造:** ワールド座標・`SectionPos` から架線スパン（両端座標・属する給電ネットワーク／フィーダー識別子・電圧）を取得する方法（CEE Issue #278 のセクション探索欠落を回避する全 `SectionPos` 列挙の実装経路）。
     6. **既製機器の定格パラメータ:** CEE 1.1.4 の `Alternator`、`Transformer`、`ElectricMotor`、`Catenary` 電線の抵抗・許容電圧・容量上限のコード上定義値。

---

## 3. Step 1：Phase 0B 最小実装仕様

### 3.1 `CeeCircuitBridge`（`bridge/cee/CeeCircuitBridge.java` + 実装）
*   **厳格な 1 tick 実行順（仕様書 v1.2 §3.2 準拠）:**
    *   **Step 1（観測）:** `TrainPhysicsBridge` から車体位置・速度・在線状態（`isRailed`）を取得。
    *   **Step 1.5（接点・給電区分変更判定＆旧解即時無効化）:** パンタグラフの現在位置・3D 線分スイープ候補・給電区分（フィーダー ID）・在線状態の変化を**この時点で判定**。離線・フィーダー切替・接点喪失があった場合、即座に `circuitGeneration` をインクリメントし、旧世代の確定解を無効化する（離線 tick に旧解で駆動する 1 tick 残留を根絶）。
    *   **Step 2（停止保護エンベロープ）:** Phase 0A の `SplineChunkPreloader` / `ProtectionEnvelopeController` をそのまま実行（保護 ＞ 電力駆動の優先順位を厳守）。
    *   **Step 3（Phase 4A：確定済み解のノンブロッキング照合）:** CEE ソルバーが既に確定させたスナップショットのみを**待機なし**で読み取る。以下いずれかに該当する場合は無効扱いとし、駆動力 = `0`・回生 = `0`・保証制動フォールバックとする：
        *   結果未着
        *   `result.circuitGeneration != currentCircuitGeneration`
        *   `currentTick - result.solvedTick > maxResultAgeTicks`（TTL 超過）
    *   **Step 4（`PhysicsCommand` 生成）:** 有効な車端電圧・電流から駆動推力を算出し、保護エンベロープ上限でクランプした `PhysicsCommand` を発行。
    *   **Step 5（Phase 4B：CEE 非同期変更要求投入）:** トポロジ変更（接続先切替・切断）と抵抗値連続更新を別経路で非同期キューへ投入。

### 3.2 接地ボギー＆3D 線分スイープパンタグラフ（Phase 0B 最小モデル）
*   **物理座標モデル（§4.3 統一仕様）:** 水平な台車基準座標からパンタグラフ先端ワールド座標 $P_t$ を算出する。
*   **接地ブラシ（単行 1 両）:** `isRailed == true` の間のみ CEE の 0 V 接地ノードへ仮想抵抗接続（デフォルト設定値 `config/bullet_train-phase0b.toml` にて管理）。
*   **3D 線分スイープ候補抽出:** 前 tick 先端 $P_{t-1}$〜現 tick 先端 $P_t$ の線分＋集電舟マージンから AABB を生成し、交差する**全 `SectionPos`（斜め・角含む）**の架線スパンを列挙する。
*   **現在位置通電ルール:** 線分スイープは候補抽出のみに使用し、現 tick の通電可否は「現 tick 座標 $P_t$ が集電舟許容範囲内にあるか」で判定する（tick 途中で横切っただけの架線から次 tick まで誤通電させない）。
*   **給電区分（フィーダー）＆ Break-Before-Make:**
    *   同一フィーダー内の連続スパン遷移のみ Make-Before-Break を許可。
    *   別フィーダー間またはデッドセクション遷移時は **Break-Before-Make** を強制。Step 0 で CEE 側の削除反映確認／一括更新が実証できなかった場合は、**切替中を無給電（`ENERGIZED = false`）**として処理し、異フィーダー橋絡を原理的にゼロにする。
    *   将来の 2 基パンタ＋高圧母線拡張を見据え、橋絡検査は「導通中の母線グループに属する全接点のフィーダー ID 集合」を検査する構造にしておく。

### 3.3 試験用逆送源（Phase 0B 回生ベンチマーク専用）
*   実車の協調回生ブレーキ（Phase 2）とは明確に分離し、`/btdebug phase0b regen_inject <watts>` で単行パンタグラフ接点から CEE 回路へ一定電力を逆送する試験用ソースを実装する。受入可否・車端電圧上昇・応答遅延 tick を計測可能にする。

### 3.4 設定・テレメトリ・試験コマンド
*   **設定ファイル:** `config/bullet_train-phase0b.toml`（`maxResultAgeTicks`、接地抵抗、パンタ接触抵抗、集電舟半幅、縦リーチ、モーター効率／出力スケール等）。
*   **CSV ログ:** `run/logs/bullet_train/phase0b/<test_id>_run<N>.csv`
    ```csv
    obs_tick,cmd_gen,circuit_gen,result_gen,result_age_ticks,result_valid,feeder_id,panto_connected,bridging_detected,main_thread_wait_ns,solver_latency_ticks,wire_voltage_v,drawn_current_a,regen_injected_w,regen_accepted_w,speed_bps,tip_s,permit_end_s,applied_traction,applied_brake
    ```
*   **コマンド（`/btdebug phase0b ...`）:**
    *   `start <test_id> <run_no>` / `stop`
    *   `delay_solver <ticks>`（意図的な CEE ソルバー遅延・TTL 超過注入）
    *   `force_disconnect <ticks>`（意図的な離線注入）
    *   `regen_inject <watts>`（試験用逆送源 ON/OFF）
    *   `bench_load <target_bps>`（既製変圧器での加速ピーク・巡航負荷ベンチマーク実行）
    *   `status`（現在 `circuit_gen`, `feeder_id`, `wire_voltage_v`, `solver_latency_ticks`, `bridging_detected` 表示）

---

## 4. Step 2：Dedicated Server 試験シナリオ（`0B-T1`〜`0B-T5` ＋ 0A 回帰）

**試験環境:** Phase 0A と同一の直線・事前生成済み Dedicated Server（`bearingAxleMaxSpeed = 100.0`）に、CEE 1.1.4 既製機器（発電機・変圧器・架線支持具・架線）を敷設。斜めセクション境界テスト用に、チャンクセクション境界（X/Y/Z の 16 の倍数、特に Y 境界または斜め架線スパン）を跨ぐ区間を含めること。

| テスト ID | 試験シナリオ | 合格基準（PASS 条件） |
|---|---|---|
| **0B-T1**<br>単一区間・境界・正逆走 | 給電区間 1 つ（斜めセクション境界含む）を正走 5 回・逆走 5 回（計 **10 回**、初速〜75 b/s） | ①誤通電（横切り後の次 tick 残留通電）**0 件**、②セクション境界での不当瞬断 **0 件**、③メインスレッド待機（`main_thread_wait_ns` 閾値超過／ブロッキング）**0 件** |
| **0B-T2**<br>遅延・TTL・離線（Step 1.5） | 走行中に `delay_solver`（TTL 超過）を 5 回、`force_disconnect`（離線）を 5 回注入（計 **10 回**） | ①離線 tick および TTL 超過 tick での旧世代解採用 **0 件**、②無効化時の `applied_traction > 0` 残留 **0 件**、③保証制動へ安全フォールバック |
| **0B-T3**<br>2 フィーダー境界・橋絡ゼロ | 給電区間を 2 つ（独立した変電所・フィーダー ID）に分離し、境界を正逆計 **10 回** 通過 | ①異フィーダー橋絡（`bridging_detected == true`）**10 回中 0 件**、②切替中の安全無給電（または実証済み Break-Before-Make）が全回成立 |
| **0B-T4**<br>更新コスト比較計測 | 同一スパン内の抵抗連続更新（1,000 ticks） vs スパン切替（トポロジ変更）連発（1,000 ticks）を比較計測 | 両者の `solver_latency_ticks`（平均・p95・最大）および基準 MSPT 差分を定量記録し、スパイクやデッドロックが **0 件** |
| **0B-T5**<br>既製変圧器＆回生受入実測 | CEE 1.1.4 既製変圧器構成で、単行の 0→75 b/s 加速ピーク・75 b/s 巡航持続負荷（`0.09*v` 抗力克服）・車端電圧を測定。さらに `regen_inject` で回生受入可否・電圧上昇・応答遅延を計測 | 実測レポートを取得し、**「既製変圧器で十分か／専用き電変圧器ブロックを追加すべきか」の判断根拠を数値で提示**できること |
| **0B-REG**<br>Phase 0A 回帰試験 | CEE 稼働状態で `0A-T2`（許可延伸停止）を **3 回** 実施（無人 1 回含む） | 全回 `tip_s <= permit_end_s`、許可前発車 0 件、`permitFrozen` 直前の微惰行解消を確認 |

---

## 5. 自動検証スクリプトと完了報告フォーマット

*   `scripts/verify_phase0b.py` を作成し、`0B-T1`〜`0B-T5`・`0B-REG` および `latest.log`（例外・デッドロック・Watchdog 警告 0 件）を機械判定する（ダミー CSV での単体テスト必須）。
*   最終成果物:
    1. 更新済み `deps-lock.json`
    2. `docs/phase0b_probe_report.md`
    3. Phase 0B 実装コード一式
    4. `scripts/verify_phase0b.py` および生 CSV ログ（`run/logs/bullet_train/phase0b/`）
    5. `docs/phase0b_verification_summary.md`（以下フォーマット）

```markdown
## Phase 0B 検証サマリー
- 判定: PASS / FAIL / INCONCLUSIVE
- 検証環境: MC 1.21.1 / NeoForge X.X.X / Create X.X.X / Sable X.X.X / Loconautics / CEE 1.1.4 (SHA-256)
- CEE 実測特性: ソルバー遅延 (平均/p95/最大) = X/Y/Z tick / Break-Before-Make 方式 = <確認済み削除反映 or 切替中無給電>
- 0B-T1 (単一区間・斜め境界・正逆 10回): PASS/FAIL（誤通電: 0件、メインスレッド待機: 0件）
- 0B-T2 (遅延・TTL・離線 10回): PASS/FAIL（旧世代/TTL超過採用: 0件、旧駆動残留: 0件）
- 0B-T3 (2フィーダー境界 10回): PASS/FAIL（異フィーダー橋絡: 0件）
- 0B-T4 (更新コスト比較): トポロジ変更差分MSPT = X ms / 抵抗連続更新差分MSPT = Y ms
- 0B-T5 (既製変圧器＆回生実測):
  - 加速ピーク電力 / 車端電圧: X W / Y V
  - 75 b/s 巡航持続電力（0.09*v 抗力克服）/ 車端電圧: X W / Y V
  - 試験用逆送源 回生受入率 / 応答遅延: X % / Y tick
  - 専用き電変圧器ブロックの要否判定: 不要 / 必要（理由）
- 0B-REG (Phase 0A 回帰 3回): PASS/FAIL
- 次フェーズ（Phase 1: 編成化・連続カント・振り子）への申し送り事項: