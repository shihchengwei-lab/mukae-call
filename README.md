# Pixel 原生電話音訊探針 0.1（交接文件修訂 3）

這個探針用來驗證 Pixel 10 Pro 的原生電話音訊。2026-11-13 已在 Android 17／SDK 37 的受控通話中，以 USB ADB shell 完成下行擷取、上行提示音注入與雙向同時運作；測後可正常對話。僅代表本次裝置與路由，完整 G3 驗收尚未完成。

目的：在 Pixel 10 Pro 上，先證明「本人 SIM 原生電話的雙向音訊」能接到自己的程式。成功後才接可替換的語音模型，不鎖定供應商。日常成品仍以一支手機為目標；開發時用 USB 不代表成品永久需要電腦。

## 已完成與尚未完成

- 已實作：ADB shell 身分診斷、短時下行 PCM 音量測量、短時上行測試音注入、雙向同時開啟、掛斷偵測、清理、硬逾時。
- 已產出：`dist/pixel-call-probe.jar`（Android DEX，不是 APK）、可重建原始碼、Windows/Linux/macOS 共用 Python 操作腳本。
- 已通過：Java 編譯、D8 轉譯與離線檢查（最新數量見 [VALIDATION.md](docs/VALIDATION.md)）；先前版本的 G1 診斷及 G2/G3 核心受控通話測試。最新離線結構修正版尚未推送手機重測。
- 待補測：本機靜音是否抑制注入、探針執行中遠端掛斷、重複執行資源清理、硬逾時／中斷；電信網路類型與其他路由尚未確認。
- 尚未做：Shizuku APK、日文語音、AI 模型連線、任務授權 UI、旅行漫遊驗證。

## 目前停在哪裡

**目前停在核心音訊驗證完成、完整 G3 驗收待補齊。** 下一步先補測停止與清理，再做最小 Shizuku App 音訊橋；具體順序與驗收見 `docs/PLAN.md`，實測證據見 `docs/DEVICE_RESULTS.local.md`。
本次已由使用者授權 USB 診斷及受控通話。重連時仍核對裝置與授權狀態；不要自動開啟無線偵錯、root、改 appops、授予新權限、修改電話 App 角色或下載第三方 APK。

先閱讀 `docs/CODEX_HANDOFF.md`。那份文件包含實際命令與驗收條件，再讀 `docs/ARCHITECTURE_NEXT.md` 的後續架構與驗收。

本輪已修正 shell 音訊 Context 的 attribution，新增明確選用的三次提示音並重建執行檔。WebRTC、codec、電話控制角色、模型和行事曆整合仍未定案。

## 為什麼先做命令列探針

Shizuku 的候選方案靠 shell 身分呼叫受限制音訊接口。先由 ADB shell 測同一層，能把「接口能不能用」和「Shizuku 啟動／APK UI」分開。

這個探針不會：撥號、讀聯絡人／簡訊、錄音存檔、上傳音訊、接模型、修改音量／麥克風靜音、繞過權限拒絕。診斷只讀取 Android 版本、權限、音訊模式和接口狀態。通話測試需明確加上 `--consenting-test-call`。

`capture` 在記憶體中讀取對方 PCM，只輸出累積位元組與峰值；`inject` 預設送出一秒、低振幅 440 Hz 測試音；`duplex` 同時測兩者。可明確選用下述三次提示音。測試最長十秒；注入模式至少三秒，保留播放排空時間，並檢查播放計數。接口缺失、權限拒絕、attribution 不符或非通話模式時停止，不嘗試其他權限或舊式路徑。

**有音量、有位元組或程式沒有報錯，都不代表成功。必須由受控電話另一端實際驗證聲音來源和去向。**

## 離線建置與測試

需要 Python 3.10+、Java 17+。第一次建置會從 Maven Central／Google Maven 下載固定版本編譯器，校驗 SHA-256；不下載／安裝 Android SDK，也不碰手機。第一次之後可離線重建。

```sh
python tools/build.py
python -m unittest discover -s tests -v
python tools/device_probe.py diagnose --serial EXAMPLE123
```

最後一行是 dry-run，只印命令，不執行 adb。只有附上 `--execute` 才真的接觸指定手機。

暫停通話期間已完成停止／清理的離線測試與 JSON 結果工具，操作與限制見 [OFFLINE_TESTING.md](docs/OFFLINE_TESTING.md)。恢復裝置測試後，每輪自動保存白名單報告，並檢查該次探針程序；聽感仍須人工確認。

## 重複提示音

`inject`／`duplex` 可明確加上 `--repeat-tone --seconds 8`：播放三次一秒低振幅提示音，中間各隔一秒靜音，測試自動停止。此選項要求 7–10 秒；不加選項仍只播放一次。仍須受控通話同意旗標與遠端聽感驗收。

```sh
python tools/device_probe.py inject --serial EXAMPLE123 --seconds 8 --repeat-tone --consenting-test-call --execute
```

## 後續架構

補齊 G3 驗收後，按最小需要拆開電話控制、音訊橋、格式/緩衝管線、可替換模型、任務授權與結果。行事曆是獨立的可選整合，不是電話任務完成的前提。

後續文件特別說明：WebRTC 只是候選、G.711 不保證直通、AudioTrack 打斷時先 pause 再 flush 並丟棄舊資料、電話控制角色與音訊權限分離、DTMF／掛斷、保護 API 金鑰。這些是後續實作要求，尚未加入目前探針。

詳見 `docs/ARCHITECTURE_NEXT.md` 與 `docs/PLAN.md`。第一階段失敗時先記錄具體原因，不立即 root 或修改既有 Twilio 專案。

## 授權與來源

本專案新增程式採 **GPL-2.0-only**，DEX JAR 的對應原始碼與建置腳本隨庫提供。`reference/` 內三份 Kotlin 參考檔保留上游的 **GPL-2.0-or-later 與 Apache-2.0 連結例外**，未編入 JAR。作者、來源版本及授權說明見 [NOTICE](NOTICE) 和 [GPL 全文](LICENSE)。
