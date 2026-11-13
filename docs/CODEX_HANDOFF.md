# Codex 接手：核心雙向已驗證，待補完整 G3（交接修訂 3）

## 使用者目標與限制

使用者用 Google Pixel 10 Pro，希望自己 SIM 門號撥出的原生電話能由 AI 代為對話。起始案例是日本旅館接送，但架構要能換任務與模型，不鎖定 Gemini、GPT 或其他供應商。使用者不希望把兩台裝置當成日常使用方案，也不想先租常駐主機。既有 Twilio 電話專案由另一個 Codex 接手，**本包是獨立的手機音訊可行性探針，不覆蓋或修改既有專案**。

2026-11-13 已由使用者授權 USB 診斷及同意的受控通話。Pixel 10 Pro 實測 Android 17／SDK 37，安全更新 2026-10-05。電信網路類型未知。G1 通過；G2 下行對照及 G3 上行／雙向核心測試通過，測後正常對話。尚未完成靜音互動、執行中掛斷停止、資源與硬逾時驗收。

最新交接狀態：使用者暫停通話測試，已授權並完成不需通話的離線停止／清理測試及結果工具。先讀 `docs/OFFLINE_TESTING.md` 與 `docs/DEVICE_RESULTS.local.md`。恢復測試後依 `docs/PLAN.md` 補齊 G3，之後進入最小 Shizuku App；目前不操作手機、不實作 App 或接模型。

## 本輪程式修正與收尾

- 原本 shell context 的 attribution 為 uid 2000／package android，AudioRecord 建立失敗。改從 shell LoadedApk 建立獨立 Context 後，真機為 uid 2000／com.android.shell，音訊重測成功；未改 UID、權限、framework 欄位或手機設定。
- `--repeat-tone` 僅供 inject/duplex，需 7–10 秒：三次一秒提示音，中間各一秒靜音。預設仍為單次一秒；使用者只確認有聽到，未精確確認次數。
- 最新離線檢查數量與結果以 VALIDATION.md 為準。AudioResources 是單次 session，失敗結果不被重複 close 洗掉；watchdog 終止不依賴日誌。主機執行與輸出完成分開；schema 2 JSON 只存證據，摘要由 report_model.py 統一推導。離線結果不算 Android 實測。原始碼、操作腳本、測試、dist 與本次實機紀錄一併版本化；提交及遠端同步狀態以 Git 為準。
- 音訊物件已改成 builder 建立後，由 owner 先接管再驗證初始狀態；初始 getState 拋錯也走 session 統一清理，已補離線回歸。此變更尚未手機驗證。
- 上輪使用者在探針結束後掛斷；remove --execute 退出碼 0，補測重新連線時讀回 PROBE_ABSENT。新版已重新推送供本輪補測，之後須再次清理。USB 偵錯設定未更改。這不等於「執行中掛斷停止」通過。
- 當前本機 DEX 以 dist/SHA256SUMS 為準，結構修正版尚未推送手機。手機仍留上一個診斷版 c0a20ea4447f3e4e42012d3e7752d9af424c22bb49cfb1b8445ec3b6d85ca726；該版無通話 G1 及未靜音基準程序通過，但基準聽感未回報便暫停。本機靜音對照尚未執行。重建 ZIP 時雜湊可能改變，核對當次產物。

## 開始前

1. 先檢查本資料夾的 README、NOTICE、Java 原始碼和 dist/SHA256SUMS。
2. 本次 USB 診斷及受控通話授權已取得，不重複詢問相同授權；重新連線時核對裝置與狀態。再次撥電話前仍協調雙方準備及測試內容；若需更改其他安全設定，另行確認。
3. 需要 Java 17+、Python 3.10+，以及官方 Android platform-tools 的 adb。安裝缺少的工具前遵循當前授權要求。本包不會自動安裝工具。
4. 不下載／執行上游未審核 APK。不以 root／隱藏 API 豁免設定來繞過拒絕。
5. 初次測試不要打旅館、陌生商家或緊急電話；只用另一端明確同意的受控電話。說明會使用短測試音與記憶體內音量測量，不保存通話錄音。

## 先重建及檢查

```powershell
python tools/build.py
python -m unittest discover -s tests -v
```

生成的是可由 Android app_process 載入的 DEX JAR，不能雙擊，也不是可安裝 APK。

## G1：已授權 USB 連線後，僅診斷

先以 `adb devices -l` 看實際 serial。不要把下列 EXAMPLE123 原樣使用。腳本刻意要求指定 serial，不自動選第一支手機。

```powershell
python tools/device_probe.py diagnose --serial EXAMPLE123
# 上面只預覽；核對使用者授權和目標後才執行下面這行。
python tools/device_probe.py diagnose --serial EXAMPLE123 --execute
```

它會把 JAR 放到 `/data/local/tmp/pixel-call-probe.jar`，以 shell UID 2000 執行，不改 appops／角色／系統設定。

預期資訊：Android SDK/release、shell attribution 是否一致、三項音訊權限、音訊模式、isPstnCallAudioInterceptable 結果、兩個音訊 helper 是否存在。當前裝置已有通過紀錄；下列為重測操作，不代表尚未執行。

- 權限 denied、接口 absent、反射錯誤、attribution 錯誤：保留錯誤並停止，不嘗試授權繞路。
- `interceptable=true`：只證明平台宣告能力，並非真正通話成功。
- `ClassNotFoundException`／`NoSuchMethodException`：對照該手機版本的 AOSP。不能僅因 JAR 建置成功就稱相容。

## G2：受控電話下行

使用者手動撥打已同意測試的另一端。接通後執行：

```powershell
python tools/device_probe.py capture --serial EXAMPLE123 --seconds 5 --consenting-test-call --execute
```

分開重跑兩組：
- 遠端說固定測試字，手機端保持安靜。
- 遠端安靜（可由遠端自行靜音），手機端說固定測試字。

比較數據，排除只是錄到本機麥克風。數字不等於完整聲音品質驗證；本階段不保存音檔，也不把捕獲內容播回電話。如需更進一步聽取 PCM 的實作，必須另說明資料去向與測試授權，不能偷偷開錄音。

## G3：受控電話上行和雙向

告知遠端即將聽到約一秒低振幅提示音。保持本機手機安靜，確認聲音不是本機喇叭經空氣再次收進麥克風。

```powershell
python tools/device_probe.py inject --serial EXAMPLE123 --seconds 5 --consenting-test-call --execute
python tools/device_probe.py duplex --serial EXAMPLE123 --seconds 5 --consenting-test-call --execute
# 需要較容易辨認的提示音時，明確選用三次播放：
python tools/device_probe.py duplex --serial EXAMPLE123 --seconds 8 --repeat-tone --consenting-test-call --execute
```

只在遠端確認聽到、且路由排除喇叭漏音後，記為「注入通過」。峰值正常或 inject_bytes=16000 只代表寫入完成，不能取代遠端驗收。

手動測試以下項目，逐項記錄，不要一筆勾全部：
- 兩種模式單獨成功、同時成功。
- 手機電話 UI 的人工靜音是否也抑制注入（本程式本身不改靜音）。
- 測試期間遠端掛斷，程式在音訊模式變更後停止。
- 結束／錯誤後普通人聲、聽筒與掛斷仍正常。
- 重複執行不累積音訊物件。
- 插拔耳機、切換藍牙、Wi-Fi Calling 等不在第一輪成功範圍，另測。

Ctrl+C 可終止 host；裝置端硬逾時仍獨立生效（最長約 22 秒，包括初始化與清理）。若裝置端 Binder 呼叫卡住，watchdog 會結束**自己的探針程序**，不會殺電話 App。之後仍要人工確認正常通話恢復。

## 清理

確認測試程序已結束後：

```powershell
python tools/device_probe.py remove --serial EXAMPLE123 --execute
```

只刪除本包推送的 JAR。主機會先印 PLAN，再執行；是否有 --execute 與退出碼必須一起核對。若需嚴格確認清理，另以指定裝置讀回該路徑是否不存在，不把 PLAN 字樣當成刪除證據。使用者可在手機設定撤銷該電腦 USB 偵錯授權／關閉偵錯；腳本不修改這些安全設定。

## G4 以後：本包未實作，不能宣稱已完成

目前只完成 G1–G3 核心音訊；補齊 PLAN.md 中的 G3 停止／清理驗收後，才實作手機內 App。Shizuku 的程序啟動和 attribution 不完全等同 app_process，需在 APK 中再驗證一次。

依 `docs/ARCHITECTURE_NEXT.md` 實作最小可插拔架構：

- 電話控制、音訊權限分開驗證，不以預設電話角色推論可讀取通話音訊。
- WebRTC 僅列為傳輸候選；先確認自訂音訊輸入/輸出是否可用。G.711 不保證端到端直通，按實際 PCM 與模型格式轉換。
- 打斷時取消舊回覆、清掉上游緩衝，AudioTrack **先 pause 再 flush**，丟棄舊 generation 晚到音訊，防止舊語音復播。
- DTMF 與真實掛斷獨立於語音播放，失敗時回報並保留系統電話 UI 人工控制。
- 模型 adapter 可替換，任務與程式端授權檢查不綁特定供應商。
- 結果紀錄與行事曆動作分離；後者需適用授權、防重複與獨立重試。
- 不把長效 API key 放 APK、原始碼或交付包；短效 token／自帶金鑰的儲存與成本方案先評估，不擅自新增常駐主機。

接模型前確認音訊傳送對象與資料授權。測日文、打斷和人工接手，再測行動數據／VoLTE／Wi-Fi Calling／日本漫遊；不要由 Wi-Fi 下成功推論旅途中成功。上述項目都是後續待實作與待驗證，不是探針已具備的功能。

## 請回報

使用 docs/DEVICE_RESULTS.template.md。不要回傳 SIM/IMEI、電話號碼、完整 dumpsys、通訊錄或原始錄音。回報實際 Android 版本、接口和權限結果、每個路由的客觀結果、出錯訊息及下一個最小修正。
