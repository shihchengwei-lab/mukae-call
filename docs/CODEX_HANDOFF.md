# Codex 接手：停在手機連線前（交接修訂 2）

## 使用者目標與限制

使用者用 Google Pixel 10 Pro，希望自己 SIM 門號撥出的原生電話能由 AI 代為對話。起始案例是日本旅館接送，但架構要能換任務與模型，不鎖定 Gemini、GPT 或其他供應商。使用者不希望把兩台裝置當成日常使用方案，也不想先租常駐主機。既有 Twilio 電話專案由另一個 Codex 接手，**本包是獨立的手機音訊可行性探針，不覆蓋或修改既有專案**。

使用者本次要求：先規劃並實作，做到需要 USB 手機及開發者模式時，再交給 Codex。這個包已停在該邊界。手機目前 Android 版本、電信商與設定未知。

最新交接要求：後續由 Codex 實作。本次僅更新文件，不連手機、不提前加入模型或修改探針。先讀 `docs/ARCHITECTURE_NEXT.md` 理解模組邊界與待驗證選項，實際執行順序仍從 G1–G3 開始。

## 開始前

1. 先檢查本資料夾的 README、NOTICE、Java 原始碼和 dist/SHA256SUMS。
2. 不要從本文推論使用者已同意開啟偵錯。請他連接 USB 並確認 USB 偵錯／電腦授權；若需更改其他安全設定，另行確認。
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

預期資訊：Android SDK/release、CALL_AUDIO_INTERCEPTION 是否 granted、音訊模式、isPstnCallAudioInterceptable 結果、兩個音訊 helper 是否存在。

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

只刪除本包推送的 JAR。使用者可在手機設定撤銷該電腦 USB 偵錯授權／關閉偵錯；腳本不修改這些安全設定。

## G4 以後：本包未實作，不能宣稱已完成

只有 G1–G3 的真實通話通過，才做手機內 App。Shizuku 的程序啟動和 attribution 不完全等同 app_process，需在 APK 中再驗證一次。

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
