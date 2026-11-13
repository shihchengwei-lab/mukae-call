# Pixel Call Probe 實機驗證

日期：2026-11-13。以下是本次測試的最終狀態；歷史失敗不代表當前仍失敗。

## 目前結論

Pixel 10 Pro／Android 17 的 USB ADB shell 受控通話中，下行擷取、上行提示音注入、雙向同時運作及測後正常對話已通過。完整 G3 停止與清理驗收仍待補測；不能推論 Shizuku APK、AI、其他網路或配件路由可用。

| 項目 | 結果 | 證據與限制 |
|---|---|---|
| shell 身分與音訊權限 | 通過 | uid 2000，attribution com.android.shell；RECORD_AUDIO、CAPTURE_AUDIO_OUTPUT、CALL_AUDIO_INTERCEPTION granted |
| 平台接口 | 通過 | interceptable true，下行／上行 helper present |
| 下行來源對照 | 通過（本次條件） | 遠端說話峰值 20001；遠端靜音且本機說話峰值 10；使用者確認本機有說話 |
| 上行與本機漏音排除 | 通過（本次條件） | 使用者回報對方聽到、本機沒有播放提示音 |
| 雙向同時運作 | 通過（本次條件） | 使用者確認遠端有說話、聽到提示音、本機無提示音 |
| 測後正常人聲 | 通過 | 使用者確認雙方可正常對話 |
| 本機電話 UI 靜音互動 | 未測 | 尚未確認是否也抑制注入 |
| 執行中遠端掛斷停止 | 未測 | 本次均為探針完成後手動掛斷 |
| 重複執行無資源累積 | 未完整驗證 | 已有多次成功，但未量測是否累積 |
| 硬逾時／主機中斷 | 未做實機故障驗證 | 正常完成不代表故障路徑通過 |
| 耳機／藍牙／其他電信路由 | 未測 | 本次電信路由類型未確認 |
| 上輪手機 JAR 清理 | 通過 | remove --execute 退出碼 0；下一輪重新連線讀回 PROBE_ABSENT |

## 環境與版本

- 手機：Pixel 10 Pro；Android 17／SDK 37；安全更新 2026-10-05。
- 主機：Windows、Java 21、Python 3.14；既有官方 platform-tools ADB 37.0.0。
- 使用者已確認 USB 偵錯／電腦授權及對方同意的受控通話。
- 使用者手動撥號、靜音及掛斷；未修改 appops、角色、音量、手機麥克風設定或其他安全設定。
- 全部音訊測試僅在記憶體內量測；未保存錄音、上傳或連模型。
- 電信路由：未確認，不能假定 VoLTE 或 Wi-Fi Calling。

| 版本 | SHA-256 | 用途 |
|---|---|---|
| 初次本機重建 | 56cecf4c21e1d9af3e45a958298fe8385ffd81178157fe1d21663f118ce7ce41 | 初次 G1 與失敗 capture |
| attribution 修正 | 0ca0387b1bd53df65f6421a86ae1691cc008e9ede2385da842d1ef4b8284195c | G2 對照與單次 inject |
| 加入三次提示音 | 731ac328519927473f7c26edaa0bf0efe42e11958612ec1f191b3d1990e7abbf | 重複 inject、duplex |
| 停止／釋放診斷；仍留手機 | c0a20ea4447f3e4e42012d3e7752d9af424c22bb49cfb1b8445ec3b6d85ca726 | G1 及未靜音基準程序完成；基準聽感未確認，對照尚未執行 |
| 離線生命週期重構（前版） | 1315893d3f24cfb75607194e5876832d9910f2136e93ceb42f925932dcdf02a1 | 離線檢查通過；未推送手機 |
| 結構修正版（目前本機） | 見 dist/SHA256SUMS | 四項狀態機問題已加回歸測試；尚未推送／Android 重測 |

重建 ZIP 時時間戳可能導致 SHA-256 改變；執行前以當次 dist/SHA256SUMS 核對，不將重建後雜湊改變當成原始碼必然不同。

## G1 與首次失敗的定位

初次 G1：uid 2000，Android 17／SDK 37，CALL_AUDIO_INTERCEPTION granted，audio_mode 0，interceptable true，兩個 helper present。

首次受控通話 capture：audio_mode 2，建立 AudioRecord 時回報 UnsupportedOperationException: Cannot create AudioRecord，退出碼 1。未到 test_started，未開始讀 PCM。使用者確認仍可正常通話，之後手動掛斷。

限定音訊標籤的 logcat 沒有返回錯誤。新增唯讀診斷後發現 attribution 為 uid 2000／package android，與 shell 不一致；三項相關權限均已授予。

修正：由 shell context 的 LoadedApk 經 ContextImpl.createAppContext 建立獨立音訊 Context，避免繼承 system context 的 operation package。未改 framework 欄位、UID、權限或系統設定。真機重驗為 uid 2000／com.android.shell；音訊模式下身分不符即停止。修正後 AudioRecord 建立與讀取成功，支持 attribution 是此次故障的重要因素；未取得 native 錯誤碼，不宣稱排除所有其他原因。

機制來源（AOSP main，不等同手機廠商原始碼）：
- [ContextImpl：operation package 繼承與 createAppContext](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/app/ContextImpl.java)
- [AudioRecord：未初始化時的例外](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/AudioRecord.java)

## 修正後 G2／G3 實測

全部為 8kHz、mono、PCM16；audio_mode 2、attribution matches_shell true，程序均退出碼 0。

| 測試 | 秒數 | capture_bytes | peak | inject_bytes | playback_frames |
|---|---:|---:|---:|---:|---:|
| 遠端說數字、本機安靜 | 5 | 72560 | 20001 | 0 | 0 |
| 遠端靜音、本機說數字 | 5 | 72240 | 10 | 0 | 0 |
| 單次上行提示音 | 5 | 0 | 0 | 16000 | 8000 |
| 三次提示音含靜音間隔 | 8 | 0 | 0 | 80000 | 40000 |
| 雙向，遠端說數字且留意提示音 | 8 | 114480 | 23223 | 80000 | 40000 |

- 下行對照後使用者確認「剛才有說話」，對應遠端靜音、本機說話組。數據支持下行來源排除；並非完整音質或聽感驗收。
- 三次提示音後使用者回報「對方有聽到，我這邊沒有」。沒有逐一確認次數；單次注入組也未獨立取得聽感回覆。
- 雙向後使用者回報「有說話，有聽到，我這端沒有，可以正常對話」。這是雙向核心與測後人聲通過的直接回饋。
- --repeat-tone 明確選用時播放三次一秒低振幅提示音，中間各一秒數位靜音，要求 inject/duplex、7–10 秒及同意旗標。預設仍為一秒單次音，硬逾時保留。
- 最新本機檢查：35 項 Java 核心檢查、7 項 Python 測試、git diff --check 通過。

## 收尾與下一步

使用者在探針完成後手動掛斷。執行 remove --execute，退出碼 0，針對 /data/local/tmp/pixel-call-probe.jar。使用者開始第 1 階段補測並重新連線後，指定路徑讀回 PROBE_ABSENT，已確認上輪清理。USB 偵錯授權與設定未更動。

## 第 1 階段補測：已完成準備

目前狀態：使用者明確要求暫停測試，因不方便測試通話。最後一次 inject 已正常釋放並退出；不再執行裝置或通話測試，待使用者恢復。未靜音基準的遠端聽感尚未確認，本機靜音對照未執行。恢復時先確認裝置、通話與靜音狀態，不假設仍維持上次條件。新版 JAR 仍留手機，未在暫停後操作裝置清理。

暫停後另經使用者授權，已完成不需通話的離線工作與結構修正；新增每輪白名單 JSON／程序快照／離線摘要，最新數量以 [VALIDATION.md](VALIDATION.md) 為準。最新本機版未推送手機，不把這些結果記為 G3 實機通過。詳見 [OFFLINE_TESTING.md](OFFLINE_TESTING.md)。

### 靜音互動：未靜音基準

- 使用者確認再次接通且對方同意；電信網路類型回報未知。
- 安排本機未靜音、關閉擴音且安靜，執行 inject --seconds 8 --repeat-tone；遠端聽感待回報。
- capture_bytes 0、inject_bytes 80000、playback_frames 40000，退出碼 0。
- AudioTrack pause／flush／stop／release 均 ok，釋放後 state=0，probe_finished exit=0（elapsed_ms 8096）。本次只建立 AudioTrack，未建立 AudioRecord。
- 尚未執行本機靜音組，不判定靜音互動結果。

- 新版增加 elapsed_ms、call_mode_lost、逐項 audio_cleanup、audio_released_state 及 probe_finished 輸出；不改音訊路徑或手機設定。35 項 Java 核心檢查、7 項 Python 測試及 diff 格式檢查通過。
- 新版 G1：attribution matches_shell true，三項權限 granted，audio_mode 0，interceptable true，兩個 helper present，40ms 完成並 probe_finished exit=0。
- 新版 JAR 已重新推送手機供本輪使用，之後仍需移除。
- 後續清理判讀：兩個物件各自 release 成功且釋放後 getState 為 0、程序退出；任一失敗記為未通過／未確認，不以 finally 跑完代替。沒有開啟的物件不應要求釋放事件。
- 執行中掛斷需出現 call_mode_lost 並在正常時限之前停止；由 elapsed_ms 記錄釋放及退出時間。這些輸出尚未實際驗證，不提前勾選通過。

下一步依 [PLAN.md](PLAN.md) 補齊本機靜音互動、執行中遠端掛斷停止、重複執行資源清理、硬逾時／中斷，再實作最小 Shizuku App。未再次安排受控通話前，不將剩餘項目勾為通過。
