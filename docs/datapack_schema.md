# Create : Bullet Train — 外部データパック・リソースパック公開仕様

- **対象 Mod:** `bullet_train` (Minecraft 1.21.1 / NeoForge 21.1+)
- **仕様バージョン:** Phase 3 Stage 3C（安定公開仕様 v1.0）
- **対象パック種別:**
  1. **データパック（サーバー権威・自動同期）:** 車両性能プロファイル `rolling_stock_profiles`
  2. **リソースパック（クライアント側・OpenAL 保護付き）:** VVVF インバータ音響プロファイル `vvvf_profiles`

---

## 1. ディレクトリ構成と `pack.mcmeta`

### 1.1 データパック（`world/datapacks/<pack_name>/`）

```text
<pack_name>/
├── pack.mcmeta
└── data/
    └── <namespace>/
        └── bullet_train/
            └── rolling_stock_profiles/
                └── <profile_id>.json
```

- **Minecraft 1.21.1 `pack.mcmeta` 例（データパック）:**
```json
{
  "pack": {
    "pack_format": 48,
    "description": "Custom Rolling Stock Profiles for Create: Bullet Train"
  }
}
```

### 1.2 リソースパック（`resourcepacks/<pack_name>/`）

```text
<pack_name>/
├── pack.mcmeta
└── assets/
    └── <namespace>/
        ├── vvvf_profiles/
        │   └── <profile_id>.json
        ├── sounds.json              (任意: カスタム音源を追加する場合)
        └── sounds/                  (任意: カスタム .ogg を追加する場合)
            └── ...
```

- **Minecraft 1.21.1 `pack.mcmeta` 例（リソースパック）:**
```json
{
  "pack": {
    "pack_format": 34,
    "description": "Custom VVVF Audio Profiles for Create: Bullet Train"
  }
}
```

---

## 2. 車両性能プロファイル（`rolling_stock_profiles`）

### 2.1 内蔵デフォルトプロファイル（常時利用可能）

本 Mod には以下の 3 種類の内蔵プロファイルが同梱されています。編成に明示割り当てがない場合、物理的な動力モード（`ELECTRIFIED_EMU` / `NON_ELECTRIFIED`）および装着台車ティアから自動解決されます。

| プロファイル ID | 用途 | 既定モーター出力 | 既定上限速度 | 既定最大傾斜 | 既定 VVVF |
| :--- | :--- | :---: | :---: | :---: | :--- |
| `bullet_train:hsr_emu_default` | 新幹線・高速 EMU（標準） | `275 kW` / 最大 `1,100 kW` | `80.0 b/s` | `0.0°` | `bullet_train:vvvf_sic_hsr` |
| `bullet_train:tilting_emu_express` | 振り子式特急 EMU | `240 kW` / 最大 `960 kW` | `56.0 b/s` | `6.0°` | `bullet_train:vvvf_gto_tilting` |
| `bullet_train:tilting_dmu_express` | 非電化・外部動力振り子特急（DMU 等） | `0 W`（外部動力） | `56.0 b/s` | `6.0°` | `bullet_train:vvvf_gto_tilting`（M車なしのため非発音） |

### 2.2 JSON スキーマと安全クランプ範囲

全数値フィールドは読み込み時に有限数（`Double.isFinite`）検証を行ったうえで以下の安全範囲へクランプされます。範囲外・型不正・`NaN`／`Infinity` はクラッシュせず `WARN` 1 行を出力して安全クランプ値またはデフォルト値へフォールバックします。

#### トップレベル

| フィールド | 型 | 既定値 | 説明 |
| :--- | :--- | :--- | :--- |
| `display_name` | `string` | プロファイル ID | 表示名（最大 96 文字） |
| `propulsion` | `object` | 内蔵既定 | 推進・回生・運用速度上限パラメータ |
| `bogie` | `object` | 内蔵既定 | 振り子台車・蛇行動パラメータ |
| `aerodynamics` | `object` | 内蔵既定 | Davis 空力抵抗係数パラメータ |
| `audio` | `object` | 内蔵既定 | 既定 VVVF 音響プロファイル連携 |

#### `propulsion` セクション

| フィールド | 型 | 既定値（HSR） | 許容クランプ範囲 | 単位・説明 |
| :--- | :--- | :---: | :---: | :--- |
| `motor_rated_power_w` | `number` | `275000` | `[10000, 2000000]` | M 車 `traction_motor` 1 基あたりの定格出力 [W] |
| `motor_rated_regen_power_w` | `number` | `220000` | `[0, 2000000]` | M 車 1 基あたりの定格回生出力 [W] |
| `max_consist_traction_power_w` | `number` | `1100000` | `[50000, 10000000]` | 編成全体の総出力上限 [W]（CEE 変電所・銅架線電流制限に従属） |
| `operational_max_speed_bps` | `number` | `80.0` | `[5.0, 90.0]` | 運用最高速度 [b/s]（物理ハード上限 `90.0 b/s` を超過不可） |

#### `bogie` セクション

| フィールド | 型 | 既定値（HSR / 振り子） | 許容クランプ範囲 | 単位・説明 |
| :--- | :--- | :---: | :---: | :--- |
| `comfort_tilt_factor` | `number` | `0.0` / `0.70` | `[0.0, 0.90]` | 快適横加速度補償係数（振り子台車装着時のみ適用） |
| `derail_tilt_factor` | `number` | `0.0` / `0.35` | `[0.0, 0.60]` | 曲線脱線余裕補償係数（振り子台車装着時のみ適用） |
| `max_tilt_deg` | `number` | `0.0` / `6.0` | `[0.0, 10.0]` | 最大車体傾斜角 [deg] |
| `hunting_threshold_bps` | `number` | `85.0` / `56.0` | `[20.0, 90.0]` | 蛇行動上限速度 [b/s] |

#### `aerodynamics` セクション

| フィールド | 型 | 既定値 | 許容クランプ範囲 | 単位・説明 |
| :--- | :--- | :---: | :---: | :--- |
| `davis_a` | `number` | `0.02` | `[0.0, 1.0]` | Davis 式定数項 $A$ [b/s²] |
| `davis_b` | `number` | `0.002` | `[0.0, 0.05]` | Davis 式速度比例項 $B$ [1/s] |
| `c_aero_multiplier` | `number` | `1.0` | `[0.25, 4.0]` | 編成形状キャッシュ $C_{\text{aero}}$ への乗数（`/reload` 時のみ 1 回再計算、走行中再計算 0 回） |

#### `audio` セクション

| フィールド | 型 | 既定値 | 説明 |
| :--- | :--- | :--- | :--- |
| `default_vvvf_profile` | `string` | `"bullet_train:vvvf_sic_hsr"` | 編成の M 車が既定で使用する VVVF プロファイル ID（未存在時は `bullet_train:vvvf_sic_hsr` へ安全フォールバック） |

### 2.3 変更不可のサーバー安全不変量（イミュータブル）

以下の安全保証値はデータパックからは**一切変更できません**。JSON 内に同名のキー（`b_min`, `overvoltage_cutoff_v`, `control_priority`, `max_physics_speed_bps` 等）が含まれていた場合は無視され、`WARN` ログを記録します。

- **保証減速度下限:** `b_min = 6.0 b/s²`
- **CEE 過電圧遮断上限:** `20,000 V`
- **制御優先順位:** `[1] サーバー側エンジン保護 ＞ [2] デジタル ATC ＞ [3] ATO / 手動`
- **物理速度ハード上限:** `90.0 b/s`
- **非電化車両（`traction_motor == 0`）の CEE バイパス:** データパック設定にかかわらず常に 0 W / 0 仮想ノード

### 2.4 サンプルデータパック JSON

`data/custom_pack/bullet_train/rolling_stock_profiles/shinkansen_n700s.json`:

```json
{
  "display_name": "N700S Supreme Custom",
  "propulsion": {
    "motor_rated_power_w": 320000.0,
    "motor_rated_regen_power_w": 260000.0,
    "max_consist_traction_power_w": 1280000.0,
    "operational_max_speed_bps": 80.0
  },
  "bogie": {
    "comfort_tilt_factor": 0.0,
    "derail_tilt_factor": 0.0,
    "max_tilt_deg": 0.0,
    "hunting_threshold_bps": 88.0
  },
  "aerodynamics": {
    "davis_a": 0.018,
    "davis_b": 0.0018,
    "c_aero_multiplier": 0.85
  },
  "audio": {
    "default_vvvf_profile": "custom_pack:vvvf_custom_igbt"
  }
}
```

### 2.5 `/reload` 動的反映と編成への割り当て

1. ワールドへデータパックを配置後、ゲーム内または RCON から `/reload` を実行します。
2. サーバーは `RollingStockProfileManager` を更新し、`reloadGeneration` をインクリメントして接続中クライアントへ `SyncRollingStockProfilesPayload` を自動同期します。
3. 走行中の編成でも `AerodynamicsModel` の $C_{\text{aero}}$ キャッシュは `(profileId, reloadGeneration)` 変化時に 1 回だけ安全に再計算され（走行中の通常ティック再計算は `0` 回）、出力・上限速度・傾斜パラメータが即時反映されます。
4. 任意の編成へプロファイルを割り当てるコマンド（走行中も `BlockState` 非変更で安全に適用可能、車載 `TrainComputerBlockEntity` の NBT へ永続化）：
   - `/btdebug phase3c list_profiles` — ロード済みプロファイル一覧表示
   - `/btdebug phase3c set_profile custom_pack:shinkansen_n700s` — 対象編成へプロファイル割当
   - `/btdebug phase3c clear_profile` — 自動解決へ戻す

---

## 3. VVVF 音響プロファイル（`vvvf_profiles`）

### 3.1 内蔵プロファイルと名前空間ルール

- 内蔵プロファイル:
  - `bullet_train:vvvf_sic_hsr`（短縮名 `vvvf_sic_hsr` 互換）
  - `bullet_train:vvvf_gto_tilting`（短縮名 `vvvf_gto_tilting` 互換）
- 外部リソースパックでは必ず自身の名前空間（例: `assets/custom_pack/vvvf_profiles/vvvf_custom_igbt.json` → `custom_pack:vvvf_custom_igbt`）を使用してください。
- **M 車限定発音ルール:** どの VVVF プロファイルを割り当てても、VVVF インバータ 3 層・ギア 2 層・ブロワー 1 層は **`bullet_train:traction_motor` を搭載した M 車のみ** でインスタンス化されます。T 車および非電化車両（`NON_ELECTRIFIED`）は走行風・トンネル轟音のみ再生します。

### 3.2 JSON スキーマと OpenAL 安全クランプ範囲

OpenAL 実装のピッチ許容域を超過しないよう、すべてのピッチ係数は `[0.55, 1.95]` へ事前クランプされます。未登録の `SoundEvent` が指定された場合はクラッシュせず内蔵デフォルト音源へフォールバックします。

| フィールド | 型 | 既定値 | 許容クランプ範囲 | 説明 |
| :--- | :--- | :---: | :---: | :--- |
| `id` | `string` | ファイル ID | 最大 64 文字 | 正規 ID（`<namespace>:<path>` 推奨） |
| `display_name` | `string` | ID と同じ | 最大 96 文字 | 表示名 |
| `async_max_speed_bps` | `number` | `14.0` | `[4.0, 35.0]` | 非同期モード上限速度 [b/s] |
| `sync_max_speed_bps` | `number` | `34.0` | `[12.0, 65.0]` | 同期モード上限速度 [b/s]（自動的に `>= async_max_speed_bps + 4.0` へ補正） |
| `async_base_pitch` | `number` | `1.00` | `[0.55, 1.95]` | 非同期モード基準ピッチ |
| `async_slope` | `number` | `0.030` | `[0.0, 0.25]` | 非同期モード速度勾配 |
| `stepped_scale` | `boolean` | `false` | `true` / `false` | GTO 風の階段状変調音程（ドレミファインバータ等）を有効化 |
| `sync_base_pitch` | `number` | `0.70` | `[0.55, 1.95]` | 同期モード基準ピッチ |
| `sync_slope` | `number` | `0.035` | `[0.0, 0.25]` | 同期モード速度勾配 |
| `one_pulse_base_pitch` | `number` | `0.62` | `[0.55, 1.95]` | 1 パルスモード基準ピッチ |
| `one_pulse_slope` | `number` | `0.016` | `[0.0, 0.10]` | 1 パルスモード速度勾配 |
| `inverter_gain` | `number` | `0.75` | `[0.1, 1.5]` | インバータ音量ゲイン |
| `gear_gain` | `number` | `0.65` | `[0.1, 1.5]` | 駆動ギア音量ゲイン |
| `aero_threshold_bps` | `number` | `55.0` | `[20.0, 90.0]` | 高速走行風レイヤー立ち上がり速度 [b/s] |
| `async_sound` | `string`（任意） | 内蔵 | 登録済み `SoundEvent` ID | 非同期モード用カスタム音源（未登録時は内蔵へフォールバック） |
| `sync_sound` | `string`（任意） | 内蔵 | 登録済み `SoundEvent` ID | 同期モード用カスタム音源 |
| `one_pulse_sound` | `string`（任意） | 内蔵 | 登録済み `SoundEvent` ID | 1 パルスモード用カスタム音源 |

### 3.3 サンプル VVVF リソースパック JSON

`assets/custom_pack/vvvf_profiles/vvvf_custom_igbt.json`:

```json
{
  "id": "custom_pack:vvvf_custom_igbt",
  "display_name": "Custom External IGBT 2-Level VVVF",
  "async_max_speed_bps": 16.0,
  "sync_max_speed_bps": 36.0,
  "async_base_pitch": 0.92,
  "async_slope": 0.032,
  "stepped_scale": false,
  "sync_base_pitch": 0.74,
  "sync_slope": 0.036,
  "one_pulse_base_pitch": 0.65,
  "one_pulse_slope": 0.014,
  "inverter_gain": 0.82,
  "gear_gain": 0.68,
  "aero_threshold_bps": 52.0
}
```

---

## 4. 不正 JSON・バージョン不整合時のフェイルセーフ動作

- **JSON 構文エラー・空ファイル・ルート非オブジェクト:**
  当該ファイルのみ 1 行の `WARN` ログを出力してスキップします（スタックトレース付きの `ERROR` やクラッシュを発生させません）。他の正常なプロファイルおよび内蔵デフォルト 3 種はそのまま有効に保たれます。
- **範囲外数値・`NaN` / `Infinity`・型不一致:**
  `Double.isFinite` / `Float.isFinite` チェックにより非有限値を弾き、安全なクランプ値またはデフォルト値へ補正したうえで 1 行の `WARN` ログを出力します。
- **未定義プロファイル参照:**
  編成または `rolling_stock_profile` が存在しないプロファイル ID を参照した場合、自動的に内蔵フォールバック（`bullet_train:hsr_emu_default` / `bullet_train:vvvf_sic_hsr`）へ切り替わります。
