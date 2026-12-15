# Antigravity 実行指示書：Create : Bullet Train — Phase 3 Stage 3A（動力アーキテクチャ分離・M/T 編成・非電化共存・M 車限定 VVVF 音響）

**対象プロジェクト:** `Create : Bullet Train`（Mod ID: `bullet_train`）  
**基準仕様:** 設計仕様書 v1.2 ＋ Phase 2 検証サマリー §6 承認済みアーキテクチャ提案  
**前提完了状態:** Phase 0A / 0B / Phase 1（1A・1B） / Phase 2（2A・2B、`verify_phase2.py --stage all` PASS・12 本耐久完走）  
**Stage 3A の目的:**  
① **`bullet_train:traction_motor`（主電動機）** と **`bullet_train:pantograph`（集電パンタグラフ）** を導入し、高圧母線（`HvBusCoupler`）経由の自動論理配電による **M 車（電動車）／T 車（付随車）** 編成システムを確立する。  
② 編成内の主電動機有無により **「電化・主電動機モード」** と **「非電化・外部動力モード（Create: Diesel Generators 等のエンジン動力＋振り子台車による高速化）」** を自動判別・完全共存させる。  
③ VVVF インバータ音・ギア音を **M 車（`traction_motor` 搭載車）の 3D 空間座標からのみ発音** する仕様へアップグレードし、T 車・非電化車両からは走行風・トンネル轟音のみを鳴らす。

---

## 0. 厳守事項・スコープ境界（STOP 条件）

### スコープ外（Stage 3A では実装しない）
*   架線ストリンガー・架線延線車（Stage 3B）
*   データパック外部公開の最終整備・Sable 物理ロール評価（Stage 3C）
*   サバイバル向けクラフトレシピ・Ponder チュートリアル一式（Stage 3D）

### 絶対禁止事項（不変ガードレール）
*   走行中の `Level#setBlock` / `BlockState` 書き換え（0 件維持）
*   `LevelTickEvent.Post` 内での Sable 剛体への直接力・速度書き込み（0 件維持）
*   メインスレッドでの CEE ソルバー完了待ち（`Future#get()` 等、0 件維持）
*   サーバー側 Mixin の追加（既存クライアント専用 `ClientSubLevelVisualRollMixin` 1 点のみ維持）
*   制御優先順位 **`[1] サーバー側エンジン保護 ＞ [2] デジタル ATC ＞ [3] ATO / 手動`** および非常制動 `b_min = 6.0 b/s²` の劣化
*   車内・車間への実 CEE 電線引き回し要求（Loconautics の 1 両 = 1 `ServerSubLevel` 構造および `3×3` 車体断面の収容性を壊すため禁止。配電は高圧母線による自動論理接続とする）

### 停止・エスカレーション条件
*   非電化・外部動力モードで `HIGH` バイパスを解除した際、Loconautics の標準動力（`SableTrainDriver` / `ConsistFollow`）と本 Mod のサーバー側保護制動・振り子制御が競合し、安全停止（`tip_s <= permit_end_s`）が成立しない場合
*   既存の Phase 2 回帰（6 両 EMU での ATC/ATO・2 段階 BBM・3 段協調回生）に劣化が生じた場合

---

## 1. Stage 3A 確定設計仕様

### 1.1 追加・整理するブロック
1. **`bullet_train:traction_motor`（主電動機ブロック・新規）**
   *   `1×1×1` フルキューブ（床下または機器室配置、`3×3`・`5×5` 両断面収容可）。
   *   `SubLevelBlocks#findAll` により各車両の搭載数 `motorCount`（および各モーターのローカル座標重心 `motorLocalPos`）を編成トポロジ変化時にキャッシュ取得（走行中の全ブロック再走査禁止）。
   *   **MT 比スケーリング:** 編成内（または導通ユニット内）の稼働モーター数に応じて最大力行出力・最大回生出力をスケーリングする（例：1 モーターあたりの定格出力を `config/bullet_train-phase3.toml` で設定可能とし、6 両 EMU で 4M2T〜6M 構成が既存 `max_traction_power_w = 1.10 MW` 基準と自然に整合するよう調整）。
2. **`bullet_train:pantograph`（屋根上パンタグラフブロック・既存 `bogey_pantograph` との整理）**
   *   Step 0 で既存 `BogeyPantographBlock` の実装を確認し、屋根上集電ブロックとして `bullet_train:pantograph` を新設するか既存ブロックと役割統合するかを確定する（いずれの場合も **水平物理集電座標の維持** と **描画逆ロール補償** を継承）。
   *   パンタグラフ搭載車両のみが `SweepPantographSensor` による架線スパン探索・CEE 集電接点を持つ（Phase 1〜2 の設定文字列 `pantograph_car_numbers = "2,5"` によるハードコード依存から脱却し、実ブロック配置から自動検出する。ただし既存テスト互換用にデバッグ仮想フラグは残してよい）。

### 1.2 高圧母線による自動論理接続ルール
*   **単行電化車両:** 同一 `ServerSubLevel` 内に `pantograph >= 1` かつ `traction_motor >= 1` が存在すれば自動論理接続で CEE 集電・駆動する。
*   **複数両 EMU 編成:** `HvBusCoupler`（高圧母線・連絡遮断器）で電気的に導通しているユニット内に `pantograph >= 1` があれば、その導通ユニット内の全 M 車（`traction_motor >= 1`）へ自動配電する。
*   **連絡遮断器開放時（2 段階 BBM 等）:** 開放中の各ユニットは自ユニット内のパンタグラフとモーターのみで独立稼働する（パンタを持たない孤立ユニット内の M 車は無給電＝力行 0・回生 0 となる）。
*   **電化車両・パンタなし状態:** 編成内に `traction_motor >= 1` だが導通ユニットに `pantograph == 0` の場合、電化モードかつ無給電状態（力行 0・回生 0、保護制動・空気ブレーキは有効）として扱う。

### 1.3 電化／非電化の自動モード分岐（`PropulsionMode`）
編成内の `traction_motor` 総数に応じて、毎 tick（トポロジ変化時更新）で以下を自動判定する。

| モード | 判定条件 | 力行・Loconautics `HIGH` バイパス | CEE 集電・回生 | 振り子台車・カント・保護・空力 |
|---|---|---|---|---|
| **非電化・外部動力モード**<br>(`NON_ELECTRIFIED`) | 編成内 `totalTractionMotors == 0` | **通常走行中は `HIGH` バイパスを行わない。** Create / Create: Diesel Generators 等の外部エンジン動力をそのまま活かして走行する。<br>**※ ただし保護制動・非常制動・速度上限超過（曲線/分岐/蛇行動/ATC）による制動介入が必要な tick のみ、安全側へオーバーライドして制動・駆動遮断を適用する。** | **完全 OFF**（CEE 仮想ノード生成・架線スイープ・回生逆送を行わない） | **フル稼働**（振り子台車 `no_wheel_lift`・曲線限界緩和・`56 b/s` 蛇行動制限・連続カント描画・サーバー側停止保護・空力抵抗・ATC 監視） |
| **電化・主電動機モード**<br>(`ELECTRIFIED_EMU`) | 編成内 `totalTractionMotors >= 1` | **従来どおり `HIGH` バイパス＋`LOW` で全車体＋全 `GhostWheelBodies` へ同期 `dv_world` を適用。** 出力は通電ユニット内の稼働モーター数（MT 比）に比例。 | **フル稼働**（搭載パンタによる 3D スイープ集電・2 段階 BBM・3 段協調回生＆過電圧フェード） | **フル稼働**（高速台車＋スラブ軌道・連続カント・ATC/ATO・空力・全保護） |

### 1.4 M 車限定 3D VVVF 音響（クライアント完結・サーバー負荷ゼロ）
*   `SyncCarriageVisualPayload` を拡張し、各車両の **`boolean hasTractionMotor`**（および必要ならモーター位置オフセット `motorLocalOffset`・ユニット通電状態 `unitEnergized`）を同期する。
*   `ClientVvvfSoundManager` の発音ルール：
    *   **インバータ磁励音（非同期／同期／1 パルス）・主電動機ギア音（2 帯域）:** `hasTractionMotor == true` の車両（M 車）のみ発音。音源の 3D 座標は `ClientSubLevel#renderPose()` に `motorLocalOffset` を変換した位置へ追従させる。T 車（`hasTractionMotor == false`）および非電化車両ではこれら 5 層の SoundInstance を生成・再生しない（音量常時 `0.0`）。
    *   **床下ブロワー音:** `hasTractionMotor == true` かつ `unitEnergized == true` の車両で発音。
    *   **走行風・トンネル轟音レイヤー:** 速度・`in_tunnel` に応じて全車両（M 車・T 車・非電化車両）で発音する。

---

## 2. Step 0：最小実地調査（実装前ゲート）

実装前に以下を既存コードおよび `libs/` JAR で確認し、`docs/phase3a_probe_report.md` へ記録して一度停止・報告すること。

1. **既存パンタグラフ実装と高圧母線構造の確認:**
   *   現行 `BogeyPantographBlock` / `BogeyPantographVisual` / `NeoForgeCeeCircuitBridge` におけるパンタグラフ位置解決と `pantograph_car_numbers` 参照箇所を洗い出し、`bullet_train:pantograph` 実ブロック自動検出への移行経路を整理する。
2. **非電化・外部動力モードでの安全オーバーライド境界の確認:**
   *   `TrainPhysicsBridge` で `NON_ELECTRIFIED` 編成の通常走行中に `HIGH` バイパスを外した際、Loconautics（`SableTrainDriver` / `ConsistPower` / `ConsistFollow`）が外部動力（Create エンジン等）で正常に加速でき、かつ **曲線上限・蛇行動上限（`56 b/s`）・許可境界（`permit_end_s`）・ATC 閉塞へ達した瞬間だけ** 本 Mod が安全に駆動遮断＋保証制動（`b_min = 6.0`）を掛けられる介入条件を確認する。
3. **Phase 2 `three_consist_pregen` p99 確認方針:**
   *   コミット `6578d5a`（`FeederTopologyIndex` 200 tick 化）適用後の現行コードで 3 編成 `pregen` の p99 が改善されているかを Stage 3A 回帰で軽量確認（60 秒程度）する手順を確認する。

---

## 3. Step 1：Stage 3A 実装＆自動検証スクリプト（`scripts/verify_phase3a.py`）

*   **新規/変更コンポーネント:**
    *   `rollingstock/TractionMotorBlock.java`（および必要なら BlockEntity / BlockItem / 日英 lang / blockstate・model JSON）
    *   `rollingstock/PantographBlock.java`（または既存 `BogeyPantographBlock` の屋根上集電統合＋`bullet_train:pantograph` 登録）
    *   `config/Phase3Config.java`（`config/bullet_train-phase3.toml`：モーター単基定格出力・MT 比上限・非電化保護介入閾値等）
    *   `control/TrainConsistSnapshot.java`（各車の `motorCount`, `pantographCount`, `motorLocalOffset`, `propulsionMode` をトポロジ変化時にキャッシュ）
    *   `bridge/cee/NeoForgeCeeCircuitBridge.java`（実ブロック配置に基づくパンタ・M 車自動論理接続、`NON_ELECTRIFIED` 時の CEE 完全スキップ）
    *   `bridge/loconautics/TrainPhysicsBridge.java` / `Phase0aOrchestrator.java`（`NON_ELECTRIFIED` 時の外部動力維持＋安全介入時のみオーバーライド）
    *   `network/SyncCarriageVisualPayload.java` / `client/sound/ClientVvvfSoundManager.java`（M 車限定 3D 音響＋T 車/非電化車の走行風のみ再生）
    *   `debug/Phase3aCommands.java` / `debug/Phase3aTelemetryLogger.java`（CSV 出力 `run/logs/bullet_train/phase3a/<test_id>_run<N>.csv`）
*   **自動検証スクリプト:** `scripts/verify_phase3a.py`（`--self-test` 内蔵）を作成し、下記全ゲート＋`latest.log` 異常 0 件を機械判定する。

---

## 4. Step 2：Dedicated Server 検証ゲート（`3A-T1`〜`3A-T4`, `3A-REG`）

| テスト ID | シナリオ | 合格基準（PASS 条件） |
|---|---|---|
| **3A-T1**<br>M/T 編成・高圧母線自動配電 | 6 両 EMU に **2 基パンタ（2・5 号車）＋ 4 基 `traction_motor`（4M2T）** を実配置し、2 フィーダー境界通過（**3 回**）および 2M4T 構成との加速力・電力比較（**3 回**）を実施 | ①実ブロック自動検出により車内電線なしで全 M 車へ配電・加速、②2 フィーダー通過で異フィーダー橋絡 **0 件**、③4M2T ＞ 2M4T の明確な出力・加速差、④連絡遮断器開放＋片側パンタ離線時に該当ユニットの M 車のみ無給電化 |
| **3A-T2**<br>非電化外部動力＋振り子台車共存 | `traction_motor = 0`・`pantograph = 0` の非電化車両（Create / Loconautics 標準動力＋**振り子台車**）で急曲線コースおよび直線コースを走行（各 **3 回**） | ①`propulsion_mode == NON_ELECTRIFIED`・CEE 集電電力 **`0.0 W`**・CEE 仮想ノード **0 個**、②外部動力（`HIGH` 非バイパス）で自力加速し、振り子台車の曲線限界緩和（通常台車比向上）が正常稼働、③`56 b/s` 超の蛇行動制限および許可延伸停止時に安全オーバーライド制動が発動し `tip_s <= permit_end_s` を厳守 |
| **3A-T3**<br>M 車限定 3D VVVF 音響検証 | 4M2T 電化編成（M 車・T 車混在）および非電化編成で力行・惰行・回生・離線・トンネル進入のサイクルを計測 | ①電化 M 車：力行/回生でインバータ・ギア音が発音し離線/惰行で `0.0`、②電化 T 車：インバータ・ギア音 **常時 `0.0`**（走行風/トンネル音のみ発音）、③非電化車両：インバータ・ギア・ブロワー音 **常時 `0.0`**（走行風/トンネル音のみ発音）、④サーバー負荷増 **`0.000 ms`** |
| **3A-T4**<br>電化・パンタなしフェイルセーフ | `traction_motor >= 1` かつ `pantograph == 0` の編成で力行指令および停止保護を検証（**3 回**） | ①`propulsion_mode == ELECTRIFIED_EMU` かつ無給電扱い（力行 **`0.0`**・回生 **`0.0`**）、②保護制動・非常制動は正常動作 |
| **3A-REG**<br>Phase 2 回帰＆3 編成 `pregen` p99 確認 | 実 `traction_motor`＋実 `pantograph` 搭載の 6 両 EMU で ①ATO 駅停止（**3 回**・無人含む）②3 編成 `pregen` 60 秒サンプリング（`6578d5a` 適用後の p99 確認） | ①ATO 停止誤差 **`<= ±0.20 b`**・`substeps = 3/3/0`・停止後 Tier 1 **100%**、②3 編成 `pregen` の MSPT（平均・p95・p99）を記録しハング・例外 **0 件** |

---

## 5. 成果物と完了報告フォーマット
1. `docs/phase3a_probe_report.md`
2. Stage 3A 実装コード一式（論理単位コミット）
3. `scripts/verify_phase3a.py`（`--self-test` PASS）および生 CSV ログ（`run/logs/bullet_train/phase3a/`）
4. `docs/phase3a_verification_summary.md`（全ゲート定量結果・3 編成 `pregen` p99 確認結果・Stage 3B 申し送り事項）