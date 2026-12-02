# Antigravity 実行指示書：Create : Bullet Train — Phase 1（6 両 EMU 化・連続カント描画・振り子台車）

**対象プロジェクト:** `Create : Bullet Train`（Mod ID: `bullet_train`）  
**基準仕様:** 設計仕様書 v1.2（§4.1〜§4.3, §4.5, §5.2 Phase 1 スコープ）  
**前提完了状態:** Phase 0A（34 ラン PASS）および Phase 0B（39 ラン PASS、`0a1c95f`）完了済み  
**実行方針（2 段階分離検証）:** 多両化・カント・振り子を同時に混ぜて原因切り分けが困難になるのを防ぐため、Phase 1 を **Stage 1A（直線 6 両 EMU・2 基パンタ＋高圧母線・チャンク最適化・電力スケーリング）** と **Stage 1B（分岐・連続カント描画＆レンチ GUI・振り子式台車・車体断面収容性）** の 2 段階に分離して実装・検証する。

---

## 0. 厳守事項・スコープ境界（STOP 条件）

### スコープ外（Phase 1 では実装しない）
*   SU 駆動トレインコンピュータの本番制御ロジック、デジタル ATC / ATO、地上子（Phase 2）
*   空力キャッシュ・トンネル緩衝工、実車 CEE 協調回生ブレーキ（過電圧フェード含む）（Phase 2）
*   VVVF 多層サウンド再生本体（Phase 2。ただし Phase 1 の `SyncCarriageVisualPayload` に将来の音響連携用フィールド拡張余地を持たせておく）
*   架線ストリンガー・架線延線車（Phase 3）
*   Sable 剛体への物理ロール適用（初版は描画ロール限定。物理ロールは Phase 2 以降で個別評価）

### 絶対禁止事項
*   走行中の `Level#setBlock` / `BlockState` 書き換え（カント角・振り子角・パンタ状態・母線遮断状態はすべて BlockEntity / SavedData＋`SyncCarriageVisualPayload`＋Flywheel Visual で表現）
*   メインスレッドでの CEE ソルバー完了待ち（`Future#get()` 等のブロッキング待機）
*   `LevelTickEvent.Post` 内での Sable 剛体への直接力・速度書き込み
*   未確認の Loconautics / Create / Flywheel 内部 API の推測実装（必ず Step 0 で `libs/` JAR を `javap` 等で実地調査すること）
*   Phase 0A / 0B の安全停止・非同期非ブロッキング契約の劣化

### 停止・エスカレーション条件
*   Loconautics の複数両編成（連結カプラー・編成内車両順序・全車輪剛体取得）または Flywheel Visual / `AbstractSimiScreen` の安全な統合経路が JAR 調査で特定できない場合
*   6 両編成化時に Loconautics / Sable 側の連結破綻・クラッシュ・Watchdog 警告が再現する場合

---

## 1. Phase 0B 独立レビューからの持ち越し 4 条件（Phase 1 必須要件）

1. **複数パンタ＋高圧母線の 2 段階 BBM シーケンス確定:**
   *   6 両 EMU に 2 基のパンタグラフ（例：2 号車・5 号車）と高圧母線カプラーを搭載し、エアセクション（2 ブロック幅等）を前後パンタが時間差で通過しても異フィーダー橋絡を 0 件にすること。
   *   `HvBusCoupler` は高圧電力遮断（`breakerClosed`）と制御通信導通を独立管理し、異フィーダー跨ぎ検知時は「編成内高圧母線の連絡遮断器を開放して前後ユニット単位で独立 BBM」または「導通母線グループ単位での 2 段階 `SWITCHING_BREAK`」により橋絡を構造的にゼロとする。
2. **ロードチャンク数（Phase 0B 単行で最大 `3,095 / 4,096`）の多両化前見直し:**
   *   6 両編成化で車体占有長が伸びても上限 `4,096` へ容易に突き当たらないよう、`SplineChunkPreloader` の Tier 1（編成全体占有）および Tier 2（前方先読み）のチケット半径・帯幅・重複排除を見直し、`baseline_loaded_chunks` / `hsr_added_chunks` / `tier1_effective_chunks` / `tier2_effective_chunks` の削減効果を定量検証する。
3. **実車規模電力への `mechanical_power_scale` キャリブレーション:**
   *   Phase 0B の単行（`mass = 22.2`、`scale = 1.0` でピーク `21.37 kW`）から脱却し、6 両 EMU として妥当な消費電力（例：12 kV 帯で巡航数百 kW〜加速 1 MW 級）へ `mechanical_power_scale` をキャリブレーションしたうえで、車端電圧降下・銅架線連続熱破断限界（`199.8 A`）・油浸変圧器放熱容量（`1.23 MW`）との整合を再実測する。
4. **連続カント（描画ロール限定）と水平物理集電座標の整合ルール明文化:**
   *   初版では Sable 剛体の物理姿勢と線分スイープ集電判定を「水平な台車基準座標」に統一する。車体のカント・振り子ロールは描画側のみとし、台車直結パンタグラフは描画上も水平・中心を維持することで、極端なカント角での視覚ズレと物理判定の矛盾を防ぐ。

---

## 2. Step 0：Phase 1 内部 API 実地調査（実装前ゲート）

コードを書く前に以下を `libs/` 内 JAR から `javap` 等で直接調査し、`docs/phase1_probe_report.md` へ完全修飾クラス名・メソッドシグネチャ付きで記録して一度停止・報告すること。

1. **Loconautics 複数両編成構造:**
   *   6 両連結時の編成識別子・車両リスト順序（先頭車〜最後尾車）・連結カプラー（`Coupler` 相当）の取得・解結イベント（`SPLIT` / `MERGED`）の正確な挙動。
   *   複数両編成における全車両の `ServerSubLevel`・`RigidBodyHandle`・`GhostWheelBodies` の列挙と、全車両への同期的な `dv_world` 適用経路。
2. **Create 曲線・分岐 `TrackGraph` 構造:**
   *   `BezierConnection`（曲線半径 $R$・弧長・接線ベクトル）および分岐器（3 本以上合流ノード・開通方向）の取得 API。
   *   `TrackBlock` / `TrackBlockEntity` の拡張（`HighSpeedTrackBlock`）と、`IWrenchable` によるレンチ右クリック処理（Shift+レンチ撤去との共存）。
3. **Flywheel Visual（Create 6.0 / Flywheel 1.0）＆ `AbstractSimiScreen`:**
   *   Loconautics 車体サブレベルまたはボギー・軌道ブロックに対するクライアント描画ロールの適用ポイント（BlockState 非変更で傾斜描画する安全経路）。
   *   `AbstractSimiScreen`（Create / Ponder）を用いた `CantConfigScreen` と、クライアント側仮プレビュー描画の実装経路。

---

## 3. Stage 1A：直線 6 両 EMU・高圧母線・チャンク最適化・電力再計測

### 3.1 Stage 1A 実装仕様
1. **6 両 EMU 編成管理＆編成全体 Tier 1:**
   *   `TrainConsistSnapshot`（編成内全車両の `subLevelId`、順序、先頭 `tip_s`、最後尾 `tail_s`、総質量）を毎 tick 収集。
   *   `SplineChunkPreloader` の Tier 1 を「先頭車〜最後尾車の全車体・台車・連結部が占有するチャンク＋前後安全余裕」へ拡張しつつ、Tier 1 / Tier 2 のチケット半径・帯幅を最適化（Sticky Permit・停止後 Tier 1 保持は厳守）。
2. **高圧母線カプラー（`HvBusCoupler`）＆ 2 基パンタ BBM:**
   *   隣接車両間を仮想抵抗（`0.02 Ω`）で論理結線し、高圧電力遮断（`breakerClosed`）と制御通信導通（`controlLinkActive`）を独立状態として管理。
   *   編成内 2 基パンタ（例：2 号車・5 号車）の導通母線グループ全体で `feeder_id` 集合を検査。前後パンタが異なるフィーダーへ跨ぐことを検知した場合、連絡遮断器を開放（ユニット独立 BBM）または母線グループ単位で 2 段階 `SWITCHING_BREAK` を実行し、異フィーダー橋絡を 0 件に抑え込む。
3. **実車規模電力スケーリング:**
   *   `config/bullet_train-phase1.toml` に `mechanical_power_scale`・ユニットあたり出力上限・母線保護閾値を定義し、6 両編成での加速・75 b/s 巡航を純 CEE 電力で駆動する（初回は `75.0 b/s`・`2 substeps`・`+2 tick` を維持）。
4. **試験コマンド＆CSV テレメトリ:**
   *   `/btdebug phase1a ...`（`start`/`stop`/`set_breaker <open|close>`/`bench_load`/`status` 等）と `run/logs/bullet_train/phase1a/<test_id>_run<N>.csv` を実装。

### 3.2 Stage 1A Dedicated Server 実機検証ゲート（直線試験線・6 両 EMU）
| テスト ID | シナリオ | 合格基準（PASS 条件） |
|---|---|---|
| **1A-T1**<br>6 両・2 基パンタ 2 フィーダー通過 | 直線 2 フィーダー境界（`x=1503\|1505`）を 6 両 EMU（2 基パンタ＋高圧母線）で正逆計 **10 回** 通過（前後パンタ異フィーダー同時跨ぎ含む） | ①異フィーダー橋絡 **10 回中 0 件**、②旧世代解・TTL 超過採用 **0 件**、③メインスレッド待機超過 **0 件** |
| **1A-T2**<br>高圧遮断と制御通信の独立性 | 75 b/s 巡航中に高圧母線遮断（`set_breaker open`）または離線を発生させた状態で、直後に許可延伸停止を実行（**3 回**） | 高圧電力が 0 になっても制御通信・保護制動・非常制動が失われず、`tip_s <= permit_end_s` で安全停止 |
| **1A-T3**<br>6 両編成チャンク最適化 | 6 両 EMU で 75 b/s 走行＋停止を **3 回** 実施し、チャンク内訳を集計 | Phase 0B 単行時（最大 `3,095`）と比較した 6 両編成時の `effective_loaded_chunks`・`tier1`・`tier2` の推移を記録し、予算上限 `4,096` 内かつ Sticky Permit 剥離 **0 件** |
| **1A-T4**<br>6 両 EMU 電力スケーリング実測 | キャリブレーション済み `mechanical_power_scale` で 6 両 EMU の 0→75 b/s 加速ピーク・75 b/s 巡航を計測（**3 回**） | 加速ピーク電力・巡航電力・最小車端電圧・最大架線電流（`< 199.8 A`）・変電所放熱余裕を定量記録し、既製変圧器での運用上限を確定 |
| **1A-REG**<br>6 両 EMU 停止保護回帰 | CEE 稼働・6 両 EMU 状態で `0A-T2` 相当の許可延伸停止を **3 回**（うち無人 1 回） | 全回 `tip_s <= permit_end_s`、許可前発車 **0 件**、停止後 6 両全車体占有 Tier 1 維持 100% |

---

## 4. Stage 1B：分岐・連続カント描画・レンチ GUI・振り子台車

Stage 1A の全ゲートが PASS してから着手する。

### 4.1 Stage 1B 実装仕様
1. **高速専用スラブ軌道＆連続カントデータ（`track/`）:**
   *   `HighSpeedTrackBlock`（Create 標準線路を拡張、帰線抵抗 `0.05 Ω` 区分対応）。
   *   `HighSpeedTrackSavedData` にエッジ単位で `startCantRad` / `midCantRad` / `endCantRad` / 緩和区間長 $L_t$ を保存。
   *   境界連続ルール：同方向カント曲線接続時は $\theta_{\text{boundary}} = \frac{\theta_{\text{mid}}(E) + \theta_{\text{mid}}(E_{\text{adj}})}{2}$、直線・終端・S 字・分岐器（3 本以上合流）接続時は $\theta_{\text{boundary}} = 0$。敷設・撤去・変更時は両端ノードから 1 ホップ先の隣接エッジのみ再計算しクライアントへ同期。
   *   `CantMath`: 緩和区間長 $L_t$ に基づく滑らかなロール角補間 $\theta(s)$ と、**ロール変化率制限** $v \cdot |d\theta/ds| \le \dot{\theta}_{\max}$ による通過上限速度算出。分岐器はゼロカントかつ分岐制限速度を強制。
2. **描画ロール限定（Flywheel Visual）＆集電座標整合:**
   *   線路側：内側レール支点持ち上げ（$\Delta y = \frac{G}{2}\sin|\theta|$）＋楔形基礎スカート＋繋ぎ目ブロックの傾斜描画。
   *   車体側：Sable 剛体および物理集電判定は水平維持のまま、クライアント側でカント角＋振り子角の描画ロールを適用（`SyncCarriageVisualPayload` による差分同期、BlockState 非変更）。台車直結パンタグラフは描画上も水平・中心を維持。
3. **レンチ設定 GUI（`client/gui/CantConfigScreen.java`）:**
   *   `IWrenchable` 経由のレンチ右クリック（Shift+レンチは撤去）で `AbstractSimiScreen` ベースの GUI を開き、カント角・緩和区間長・境界モード・連続カーブ一括適用・「Auto（均衡カント自動計算）」をクライアント側仮プレビュー付きで調整・サーバー同期できること。
4. **振り子式台車（`rollingstock/`）:**
   *   **自然振り子（Passive）** と **制御付き振り子（Active Lookahead：`TrackGraph` 先読み）** の 2 Tier を実装。
   *   乗り心地改善係数（`comfortTiltFactor`）と脱線限界緩和係数（`derailTiltFactor`）を別パラメータで分離。
   *   **蛇行動（ハンチング）上限:** 約 200 km/h（`56.0 b/s`）超で振動・脱線リスクが急増し、超高速域は高速台車＋カント軌道へ棲み分ける挙動を実装。

### 4.2 Stage 1B 検証ゲート（連続大カーブ＆分岐含む試験線・6 両 EMU）
| テスト ID | シナリオ | 合格基準（PASS 条件） |
|---|---|---|
| **1B-T1**<br>連続カント・分岐器整合 | 複数エッジ連結の大カーブ＋分岐器を含む試験線を 6 両 EMU で走行（**3 回**） | ①エッジ境界での 0 度戻り・角度段差 **0 件**（$\Delta\theta$ 連続性をログ検証）、②分岐器通過時のゼロカント・制限速度強制を確認、③1 ホップ再計算の正常動作 |
| **1B-T2**<br>ロール変化率制限 | 同一半径カーブで緩和区間長 $L_t$ を「長い／短い」2 条件に設定し通過上限速度を比較（各 **3 回**） | $L_t$ が短い条件で $v \cdot |d\theta/ds| \le \dot{\theta}_{\max}$ に従い許容速度が自動低下し、保護エンベロープがその上限を守ること |
| **1B-T3**<br>振り子台車＆蛇行動上限 | 在来標準線路（カントなし急カーブ）での通常台車 vs 自然振り子 vs 制御振り子の曲線通過上限を比較し、さらに直線で `56 b/s` 超の蛇行動挙動を検証（各 **3 回**） | ①`derailTiltFactor` による曲線通過上限の段階的向上、②制御振り子の先読み応答遅れ改善、③`56 b/s` 超での蛇行動警告・制限発動を確認 |
| **1B-T4**<br>車体断面収容性検証 | Create 一般車両の **3×3 および 5×5 車体断面** に、次フェーズ想定の車載機器（トレインコンピュータ＋補助モーター＋シャフト＋フライホイール）が収容可能か検証 | レイアウト図・ブロック配置検証結果を `docs/phase1_clearance_report.md` に記録 |

---

## 5. 自動検証スクリプトと完了報告フォーマット

*   `scripts/verify_phase1.py` を作成し、Stage 1A（`1A-T1`〜`1A-T4`, `1A-REG`）・Stage 1B（`1B-T1`〜`1B-T3`）および `latest.log`（例外・デッドロック・Watchdog 警告 0 件）を機械判定する（ダミー CSV 単体テスト必須）。
*   最終成果物：
    1. `docs/phase1_probe_report.md`
    2. Phase 1 実装コード一式（Stage 1A / 1B 論理単位コミット）
    3. `scripts/verify_phase1.py` および生 CSV ログ（`run/logs/bullet_train/phase1a/`, `phase1b/`）
    4. `docs/phase1_clearance_report.md`（3×3 / 5×5 車体断面収容性検証）
    5. `docs/phase1_verification_summary.md`（Stage 1A / 1B 全ゲートの定量サマリーと Phase 2 申し送り事項）