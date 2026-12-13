# Phase 2 Stage 2A 検証サマリー（保安・運転自動化コア）

- **判定:** **PASS**（`python scripts/verify_phase2.py --stage 2a --server-log run/logs/latest.log` → **exit code `0`**）
- **検証環境:** MC `1.21.1` / NeoForge `21.1.268` / Java `21` / Create `6.0.10` / Sable `2.0.6`（`sable_rapier` `2.0.6`, **`sub_level_substeps_per_tick = 3`**, `dt = 0.01667 s`） / Create Simulated `1.3.3` / Create: Loconautics `0.1.4BETA` / CEE `1.21.1-1.1.4`
- **実測対象編成:**
  - 主試験編成 `b7001844`: **6 両連結 EMU**（`len = 56.4 b`, `mass = 236.3`、車載実ブロック `bullet_train:train_computer` @ `256 RPM` ＋隣接 `bullet_train:compact_ups` `10.0 s` バックアップ、2 基パンタ＋高圧母線・実 CEE 架線給電）
  - 先行閉塞試験用編成 `2c4d3ec5`: **1 両編成**（`TrainComputer` 非搭載・手動モード、`[1]` サーバー側エンジン保護常時有効確認、`x ≈ 2347` 停車）
- **総取得ログ量:** **34 CSV ファイル / 合計 19,372 行**（`run/logs/bullet_train/phase2a/`、全 57 カラム完全一致）
- **サーバー側 Mixin:** 追加 **0**（既存クライアント専用 1 点 Mixin のみ）／走行中 `BlockState` 書換 **0**／CEE メインスレッドブロック待機 **0**

---

## 1. 全ゲート定量結果（`verify_phase2.py --stage 2a`）

| ゲート ID | シナリオ・試行数 | 判定 | 実測値・根拠 |
|---|---|---|---|
| **2A-T1**<br>ATO 駅停止精度 | 初速 `80.0 b/s` 6 両 EMU → 実 `create:track_station` へ ATO 自動停止（**連続 10 回・全 10 回無人 `players=0`**） | **PASS** | `peak = 79.91 b/s`（全 10 回）、停止位置誤差 **`-0.0774 〜 -0.0784 b`**（**最大 `0.0784 b ≤ 0.20 b`**・平均 `0.0778 b`・10 回ばらつき `1.0 mm`）、オーバーラン **0 件**、保護制動誤介入 **0 件** |
| **2A-T2**<br>SU / 通信断・非常制動ラッチ | ①実 10.0 秒 `compact_ups` 枯渇を含む SU 喪失（3 回）<br>②走行中 15-tick 瞬間 RPM 復帰（3 回）<br>③制御通信断（3 回） | **PASS** | ①`peak = 79.94 b/s`、UPS `10.0 s → 0.0 s` 枯渇即 `SU_LOSS` ラッチ（ブレーキ単体 `≥ 6.00 b/s²`・実効減速度最大 `13.07 b/s²`）→完全停止→正規リセット解除（3/3）<br>②`peak = 78.08〜79.04 b/s`、移動中の 15-tick 瞬間復帰に対し **`39` ticks ラッチ保持・誤解除 0%** →完全停止（3/3）<br>③`peak = 78.08〜78.33 b/s`、即 `COMM_LOSS` ラッチ→完全停止→正規リセット解除（3/3） |
| **2A-T3**<br>デジタル ATC 追従・地上子 | ①ATO 停車/通過切替 Redstone 連動（3 回）<br>②デッドセクション予告（3 回）<br>③TSR `40.0 b/s` 地上子（3 回）<br>④先行列車 `2c4d3ec5` 閉塞手前停止（3 回） | **PASS** | 全 12 回で地上子取りこぼし **0 件**：<br>①`79.91〜79.94 b/s` 通過・Redstone ON (`15`) → `ato_pass_mode=true (pass_station)`（2 回）、Redstone OFF (`0`) → `ato_pass_mode=false`（1 回）<br>②`79.76 b/s` 通過・`27` ticks/回の予告期間中 **`applied_traction = 0.0000`** 厳守（3/3）<br>③ATC 前方探索で事前減速後 `x=2150` TSR 通過・有効区間最大速度 **`35.00 b/s ≤ 40.0 b/s`**（超過 0 件、3/3）<br>④先行編成手前 **`minLeadDist = 19.98〜19.99 b`**（設計マージン `20.0 b`）で完全停止 `0.000 b/s`（3/3） |
| **2A-REG**<br>`substeps=3` 保護回帰 | `sub_level_substeps_per_tick = 3`・初速 `80.0 b/s` で許可延伸停止（**3 回・全 3 回無人 `players=0`**） | **PASS** | `peak = 79.84〜79.88 b/s`、全 34 CSV / 19,372 行で **`substep_count=3, substeps_applied=3, duplicate_substep_count=0`**（100% 厳密一致）、停止余裕 `minMargin = 138.90〜138.93 b`、許可超過 **0 件**、停止後 6 両 Tier 1 維持 **100%** |
| **SERVER-LOG** | Dedicated Server `run/logs/latest.log` 異常検知 | **PASS** | Watchdog / 例外 / クラッシュ / Rapier 異常 / 異フィーダー橋絡 **0 件** |

---

## 2. 運用負荷・キャリブレーション実測メモ

- **サーバー負荷（2 編成常駐・`substeps=3`・CEE 1.1.4 有効）:** `tick_ms` 平均 **`4.09 ms`**、p95 **`5.32 ms`**（一時スパイク最大 `98.17 ms`）、実効ロードチャンク最大 `3,691 / 4,096`。
- **`80.0 b/s` 出力キャリブレーション:** 車載機器追加後の 6 両編成総質量が `221.2 → 236.3` へ増加したため、Phase 1A 基準値 `mechanical_power_scale = 7.5` では 80.0 b/s 巡航に `1,134 kW > 1,100 kW`（単一油浸変圧器安全上限）を要し速度が `73.9 b/s` 付近で頭打ちとなることを確認。Stage 2A 実測ではランタイム調整 **`/btdebug phase1a set_power_scale 5.5`**（80.0 b/s 巡航約 `832 kW`）を適用して実 CEE 架線力行のみで `79.91〜79.94 b/s` を達成した。Stage 2B の 3 編成同時き電設計でもこの実測値を前提にき電容量・回生吸収閾値を整合させる。
- **実機プローブで発見・修正した不具合（本コミットに反映済み）:**
  1. `AtoController`: 目標手前 `0.06〜0.17 b` で完全停止（`v ≤ 0.05 b/s`）した際に `stopped_at_target` を即時ラッチするよう補正し、`-0.083 b` 付近での待機を解消。
  2. `Phase0aOrchestrator`: デッドセクション予告中は力行のみを遮断し、ATO 常用制動（安全側）は継続適用するよう調停条件を精緻化（`[1] 保護 > [2] ATC > [3] ATO` 厳守）。
  3. `TrainComputerBlockEntity` / `CompactUpsBlockEntity`: 状態・バックアップ残量変化時に BlockState 非変更の `sendData()` / `blockChanged()` でクライアント同期を送信し、ゴーグル表示の陳腐化を解消。

---

## 3. 次フェーズ（Stage 2B）への申し送り

Stage 2A の全ゲートが PASS したため、次は **Phase 2 Stage 2B**（3 段協調ブレーキ・実車 CEE 回生＆専用 `bullet_train:regen_absorber`・Davis 空力キャッシュ＆トンネル緩衝工・VVVF 4 層クライアント音響・`phase2-perf-budget.json` 事前固定・1 編成＆3 編成同時 10 分×3 回耐久＆未生成チャンク校正）へ進行可能。
