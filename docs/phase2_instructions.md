# Antigravity 実行指示書：Create : Bullet Train — Phase 2（ATC/ATO・協調回生・空力・VVVF 音響・3 編成性能ゲート）

**対象プロジェクト:** `Create : Bullet Train`（Mod ID: `bullet_train`）  
**基準仕様:** 設計仕様書 v1.2（§3.3, §4.3〜§4.5, §4.7 VVVF 音響追記, §5.2 Phase 2〜3 スコープ）  
**前提完了状態:** Phase 0A（34 ラン PASS）・Phase 0B（39 ラン PASS）・Phase 1 Stage 1A/1B（44 ラン PASS、`docs/phase1_clearance_report.md` 完了）  
**実行方針（2 段階分離検証）:** Phase 2 を **Stage 2A（保安・運転自動化コア：`TrainComputer`・非常制動ラッチ・デジタル ATC/ATO・地上子・`80 b/s` 対応）** と **Stage 2B（エネルギー・環境・演出・耐久：3 段協調ブレーキ＆実車 CEE 回生・空力＆トンネル緩衝工・VVVF 4 層音響・1/3 編成連続耐久＆性能ゲート）** に分離して実装・検証する。

---

## 0. 厳守事項・スコープ境界（STOP 条件）

### スコープ外（Phase 2 では実装しない）
*   架線ストリンガー（手持ち自動展開ツール）・架線延線車（Phase 3）
*   データパックの完全公開整備・Sable 物理ロール検証（Phase 3）

### 絶対禁止事項
*   走行中の `Level#setBlock` / `BlockState` 書き換え（ATC 計器・地上子状態・VVVF 音響・ブレーキ過熱・トンネル演出はすべて BlockEntity / 内部状態＋`SyncCarriageVisualPayload`＋Flywheel / クライアント音響で表現）
*   メインスレッドでの CEE ソルバー完了待ち（`Future#get()` 等のブロッキング待機）
*   `LevelTickEvent.Post` 内での Sable 剛体への直接力・速度書き込み
*   サーバー側 Mixin の追加（Phase 1 で承認済みのクライアント専用 `ClientSubLevel#renderPose(float)` 1 点 Mixin 以外は公開 API のみで実装し、`logicalPose()` や水平物理集電座標へ一切干渉しない）
*   制御優先順位 **`[1] サーバー側エンジン保護 ＞ [2] デジタル ATC ＞ [3] ATO / 手動`** の逆転（ATO や回生制御が停止保護・曲線制限・分岐制限を上書きすることは絶対禁止）
*   未確認の Create / Loconautics / CEE / NeoForge 内部 API の推測実装（必ず Step 0 で実 JAR を `javap` 調査すること）

### 停止・エスカレーション条件
*   `sub_level_substeps_per_tick = 3` 移行時に Sable / Loconautics 側で連結破綻・異常減衰・クラッシュが発生した場合
*   未生成チャンク連続走行時にチャンク生成デッドロック・Watchdog 警告・境界超過が発生し、パラメータ調整のみで解決できない場合
*   3 編成同時き電時に CEE ソルバー負荷や変電所容量の制約が設計上限を超過する場合

---

## 1. Phase 1 レビューからの持ち越し 4 条件（Phase 2 必須要件）

1. **複数編成（3 編成）同時き電と変電所容量の事前数値設計:**
   *   Phase 1 (`1A-T4`) で 6 両 EMU 1 編成の加速ピークは `1,135.17 kW` であり、既製油浸変圧器 1 基（放熱限界 `1,230 kW`）の熱余裕は `+94.83 kW` のみ。
   *   3 編成同時運行に向けて、①独立き電区間への分割（1 変電所あたり最大 1 編成同時力行）または変電所並列構成、②実車 CEE 協調回生による他編成融通と `wire_voltage_v` 過電圧フェード（`18,000 V` 超で連続絞り込み、`19,500 V` で完全カット＋下位ブレーキ即時引継ぎ）、③必要に応じた専用き電変電所／回生吸収ブロックの要否を Step 0 で確定する。
2. **`3×3` / `5×5` デュアル電源対応の `TrainComputer`:**
   *   `docs/phase1_clearance_report.md` の結論に基づき、`TrainComputer` は全 6 面シャフト入力対応とし、停電バックアップは **系統 A（`5×5` 向け：同一回転網上の `create:flywheel` 検知）** と **系統 B（`3×3` 向け：隣接 `1×1×1` の `bullet_train:compact_ups` または CEE 蓄電池）** のデュアル対応とする。
3. **検証スクリプト（`verify_phase2.py`）の厳格化:**
   *   全シナリオで `consist_cars >= 6`、無人ランの必須本数、未生成チャンク条件、および `latest.log` 異常 0 件をスクリプト側で強制検証すること。
4. **性能ゲート上限の事前固定と `+2 tick` 再校正:**
   *   Stage 2B の耐久試験着手前に、`config/bullet_train-phase2-perf-budget.json` へ **基準環境（本 Mod なし）との差分 MSPT（平均・p95・p99）、実効ロードチャンク数、CEE 結果遅延 tick、新規生成同時処理数、ハング 0 件（観測時間明記）** の数値上限を事前固定する。未生成チャンク走行で `collider_ready_delay_ticks = 2` を必ず再校正すること。

---

## 2. Step 0：Phase 2 内部 API 実地調査（実装前ゲート）

コードを書く前に `libs/` 内 JAR を `javap` 等で直接解析し、`docs/phase2_probe_report.md` に完全修飾クラス名・メソッドシグネチャ付きで記録して一度停止・報告すること。

1. **Create 回転力・地上子・駅停止位置 API（Stage 2A 必須）:**
   *   `KineticBlockEntity`（必要 SU・最低 RPM 監視・同一 `KineticNetwork` 内の `FlywheelBlockEntity` 存在検知経路）およびサブレベル（Loconautics 車内）上での Create 回転網の動作仕様。
   *   `TrackTargetingBehaviour`（Create 標準の線路紐付け式ブロック実装パターン、保存・同期・ターゲット `BezierTrackPointLocation` 取得）。
   *   Create `StationBlockEntity`（駅停止位置・方向・プラットフォーム参照）の取得経路（ATO 停止目標座標の決定方法）。
2. **`sub_level_substeps_per_tick = 3` 移行時の物理影響確認（Stage 2A 必須）:**
   *   Phase 0A/1 の `substepsPerTick = 2` は Loconautics `MAX_SUBSTEP_SLIDE = 2.0` 上限がちょうど `80.0 b/s` であり、ATO 停止精度ゲート（初速 `80.0 b/s`）に対して余裕がない。
   *   `substepsPerTick = 3`（`dt = 0.05 / 3 ≈ 0.01667 s`、上限 `120.0 b/s`）設定時の `ForgeSablePrePhysicsTickEvent`・`DEFAULT_UNIVERSAL_DRAG`・`TrainPhysicsBridge` サブステップ計数への影響を確認する。
3. **CEE 並列変電所・回生吸収・クライアント音響 API（Stage 2B 必須）:**
   *   CEE 1.1.4 における複数 `TransformerCoreDevice` 並列接続時の負荷分担・安定性、および `GeneratingDevice` の `Math.abs(I*V)` 仕様を踏まえた回生吸収の実現方法（専用き電変電所／回生吸収ブロックの要否判定）。
   *   NeoForge 1.21.1 `AbstractTickableSoundInstance` / `SoundManager` によるクライアント多層ループ音声のピッチ・音量動的制御と、`ClientSubLevel` 座標追従方法。

---

## 3. Stage 2A：保安・運転自動化コア（`TrainComputer`・非常制動ラッチ・ATC/ATO・地上子）

### 3.1 Stage 2A 実装仕様
1. **SU 駆動 `TrainComputer` ＆ `1×1×1` 小型 UPS（`compact_ups`）:**
   *   3 軸要件：①最低 RPM（ATC: `>= 32 RPM`、ATO＋制御振り子: `>= 128 RPM`）、②必要 SU 余力、③停電バックアップ持続時間（`create:flywheel` または隣接 `compact_ups` / CEE 蓄電池で 8〜15 秒維持）。
   *   全 6 面シャフト入力対応（`3×3` 直列 `[ElectricMotor]─[Shaft]─[TrainComputer]` 収容可能）。
   *   **サーバー側非常制動ラッチ（仕様書 §3.3）:** 走行中に `TrainComputer` の SU 喪失（バックアップ枯渇含む）または制御通信断を検知した場合、サーバー側保護が **非常制動（$b_{\min}$ 以上）をラッチ**。RPM が一瞬戻っただけでは解除せず、「完全停止」または「規定時間（例：40 ticks）の安定復帰＋運転士リセット操作」でのみ解除。
   *   **非搭載・手動モード:** `TrainComputer` 未搭載編成でもサーバー側エンジン保護（Movement Authority・駆動抑止・強制制動）は常時有効。
2. **線路紐付け式 地上子（`TransponderBlock` / `TransponderBlockEntity`）:**
   *   Create `TrackTargetingBehaviour` を流用し、アイテムで線路を右クリックしてバインド後、線路脇へ設置。
   *   `TrackCursor#traversedEdgesSinceLastTick` 上の区間通過判定により高速通過時（80 b/s = 4 b/tick）でも取りこぼし 0 件。
   *   4 モード実装（Redstone 信号強度連動可）：
     1. **TSR（一時速度制限）**
     2. **デッドセクション予告**（事前ノッチオフ・遮断予告）
     3. **ATO 停車／通過切替**
     4. **勾配警戒**
3. **デジタル ATC / ATO コントローラ（`control/AtcController.java`, `control/AtoController.java`）:**
   *   **デジタル ATC:** `TrackGraph` 前方探索で得た「先行列車（閉塞占有）・分岐器・曲線（カント＆ロール変化率）・駅停止位置・地上子 TSR」から許容速度パターンを算出し、`min(エンジン保護上限, ATC 上限)` を最終速度上限とする。
   *   **ATO:** 快適減速カーブ（常用減速度、例：`2.5〜3.5 b/s²`）＋最終 20 ブロックの PID 位置制御により、駅停止目標位置に対し **±0.2 ブロック以内** で滑らかに停止させる。
4. **コマンド・CSV テレメトリ:**
   *   `/btdebug phase2a ...`（`start`/`stop`/`set_ato <on|off>`/`set_station_target`/`cut_su`/`cut_comm`/`reset_eb`/`place_transponder`/`status`）および `run/logs/bullet_train/phase2a/<test_id>_run<N>.csv`（全シナリオ `consist_cars >= 6` 記録）。

### 3.2 Stage 2A Dedicated Server 実機検証ゲート（6 両 EMU・`substepsPerTick = 3`・初速 `80.0 b/s`）
| テスト ID | シナリオ | 合格基準（PASS 条件） |
|---|---|---|
| **2A-T1**<br>ATO 駅停止精度（10 回） | 初速 **`80.0 b/s`** の 6 両 EMU から ATO 自動減速で駅停止目標へ停止（**連続 10 回**、うち無人 2 回以上） | **10 回中 10 回**で停止位置誤差 **`<= ±0.20 ブロック`**、オーバーラン・保護制動誤介入 0 件、`consist_cars >= 6` |
| **2A-T2**<br>SU / 通信断・非常制動ラッチ | 75〜80 b/s 走行中に ①SU 喪失（バックアップ枯渇含む、3 回）②瞬間 RPM 復帰（ラッチ維持確認、3 回）③制御通信断（3 回）を注入 | ①全回でサーバー側非常制動が即ラッチ・完全停止、②瞬間復帰のみでは解除されないこと（解除率 0%）、③規定安定復帰＋リセットまたは完全停止後にのみ解除・再発車可 |
| **2A-T3**<br>デジタル ATC 追従・地上子 | 先行列車占有閉塞・TSR 地上子・ATO 通過/停車切替地上子・デッドセクション予告地上子を 80 b/s で通過（各 **3 回**） | ①地上子取りこぼし **0 件**、②先行列車閉塞手前で安全停止（追突・許可超過 0 件）、③TSR 速度上限厳守、④Redstone 連動による停車/通過切替確認 |
| **2A-REG**<br>`substeps=3` 保護回帰 | `substepsPerTick = 3`・初速 `80.0 b/s` の 6 両 EMU で許可延伸停止（**3 回**、うち無人 1 回） | 全回 `tip_s <= permit_end_s`、サブステップ重複適用・二重計上 0 件、停止後 6 両 Tier 1 維持 100% |

---

## 4. Stage 2B：3 段協調ブレーキ・実車 CEE 回生・空力・VVVF 音響・3 編成耐久＆性能ゲート

Stage 2A 全ゲート PASS 後に着手する。

### 4.1 Stage 2B 実装仕様
1. **3 段協調ブレーキ＆実車 CEE 回生ブレーキ（`control/BlendedBrakeController.java`）:**
   *   **優先順位:** ①回生ブレーキ（主・中〜高速）→ ②渦電流ブレーキ（30 b/s 以上・連続使用で発熱／冷却待ち）→ ③常用空気摩擦ブレーキ（高速多用で過熱・滑走ペナルティ）→ ④非常・保護制動（$b_{\min}$ 不変保証層）。
   *   **実車 CEE 回生＋過電圧保護:** 減速電力を Norton 電流源で CEE 架線へ逆送。`wire_voltage_v` に応じた連続絞り込み（`18,000 V` 超で線形フェード、`19,500 V` で回生 0）を実装し、**回生絞り込み・離線・非同期結果未着・旧世代・TTL 超過時は即座に下位ブレーキ（渦電流／空気）へ自動引継ぎ**し、目標減速度を維持する。
   *   必要と判定された場合（Step 0 結論）は、専用き電変電所／回生吸収ブロックを追加。
2. **空力抵抗キャッシュ＆トンネル緩衝工（`control/AerodynamicsModel.java`）:**
   *   Davis 式 $F_{\text{resist}}(v) = m(A + Bv) + C_{\text{aero}}\rho_{\text{eff}}v^2$ を適用（$C_{\text{aero}}$ は編成組立・構成変更時に 1 度だけ算出してキャッシュ）。
   *   トンネル進入時の閉塞率による $\rho_{\text{eff}}$ 増加（空力抵抗増）と、坑口緩衝工（拡張断面／緩衝ブロック検知）による圧力波ピーク軽減を実装。
3. **VVVF 4 層クライアント音響システム（仕様書 §4.7、`client/sound/`）:**
   *   `SyncCarriageVisualPayload` に `speed_bps`, `traction_ratio`, `regen_ratio`, `energized`, `in_tunnel`, `sound_profile` を相乗りさせ、サーバー負荷ゼロ・BlockState 非変更で制御。
   *   `AbstractTickableSoundInstance` で 4 層（①インバータ磁励音［力行・回生時のみ、非同期→同期→1 パルス］、②主電動機・ギア音［惰行含む速度比例］、③CEE 離線・デッドセクション・回生失効時の即時カット＆再立ち上げ、④床下ブロワー・200 km/h 超空力ノイズ・トンネル轟音）を合成再生。
   *   データパック／リソースパックで車種別プロファイル（例：`vvvf_gto_tilting`、`vvvf_sic_hsr`）切替可能とし、内蔵の軽量合成 OGG プレースホルダ音源を同梱して実機テスト可能にする。
4. **性能上限の事前固定と未生成チャンク校正:**
   *   耐久試験着手前に `config/bullet_train-phase2-perf-budget.json` へ基準環境との差分 MSPT（平均・p95・p99）、実効ロードチャンク数、CEE 結果遅延 tick、新規生成同時処理数、ハング 0 件の上限を明示コミットし、試験中の変更を禁止する。

### 4.2 Stage 2B Dedicated Server 実機検証ゲート
| テスト ID | シナリオ | 合格基準（PASS 条件） |
|---|---|---|
| **2B-T1**<br>3 段協調＆回生失効引継ぎ | 80 b/s からの減速中に ①正常回生＋過電圧フェード（高インピーダンス線路含む、3 回）②減速中の強制離線・TTL 超過による回生失効（3 回）③渦電流過熱（3 回）を検証 | ①`wire_voltage_v <= 20,000 V` 厳守（架線過電圧破壊 0 件）、②回生失効・過熱時に下位ブレーキへ 1 tick 以内で自動引継ぎされ目標減速・停止余裕を維持、③$b_{\min}$ 保証層が常に不変 |
| **2B-T2**<br>空力キャッシュ＆トンネル緩衝工 | 同一 6 両 EMU で ①平地 ②通常トンネル ③緩衝工付きトンネルを 75〜80 b/s で通過（各 **3 回**） | ①走行中の $C_{\text{aero}}$ 再計算回数 **0 回**（キャッシュ動作）、②通常トンネルでの $\rho_{\text{eff}}$ 増加・圧力波ピーク増大、③緩衝工ありでの圧力波ピーク低減を定量確認 |
| **2B-T3**<br>VVVF 音響状態遷移（クライアント） | 力行→惰行→回生→強制離線→再通電→トンネル進入の 1 サイクルでクライアント音響コントローラ状態を記録 | ①惰行中・離線中・回生失効中のインバータ音量 `0.0`、②ギア音の速度比例連続変化、③プロファイル切替正常動作、④サーバー負荷増ゼロ |
| **2B-T4**<br>1 編成・3 編成同時耐久＆性能ゲート | Dedicated Server 上で **事前生成済み** および **未生成チャンク進行** の両条件にて、①1 編成 ②**3 編成同時運行** を各 **10 分連続 × 3 回** 実施（ベースライン［本 Mod なし］も同条件計測） | ①**ハング・クラッシュ・デッドロック・Watchdog 警告 0 件**（全観測時間を明記）、②事前固定した `phase2-perf-budget.json` の全性能上限以内、③未生成チャンクでの `collider_ready_delay_ticks` 校正結果記録＆全編成 `tip_s <= permit_end_s`・異フィーダー橋絡 0 件 |

---

## 5. 自動検証スクリプトと完了報告フォーマット

*   `scripts/verify_phase2.py`（`--stage 2a|2b|all`、`--self-test` 内蔵）を作成し、`2A-T1`〜`2A-T3`, `2A-REG`, `2B-T1`〜`2B-T4`, `latest.log` および `phase2-perf-budget.json` 照合を機械判定する。
*   最終成果物：
    1. `docs/phase2_probe_report.md`
    2. `config/bullet_train-phase2-perf-budget.json`（耐久試験着手前にコミット固定）
    3. Phase 2 実装コード一式（Stage 2A / 2B 論理単位コミット）
    4. `scripts/verify_phase2.py` および生 CSV ログ（`run/logs/bullet_train/phase2a/`, `phase2b/`）
    5. `docs/phase2_verification_summary.md`（Stage 2A / 2B 全ゲートの定量サマリー、未生成チャンク校正結果、Phase 3 申し送り事項）
