# Pixel 原生電話音訊探針 0.1（交接文件修訂 3）

這個探針用來驗證 Pixel 10 Pro 的原生電話音訊。已在 Android 17／SDK 37 的受控通話中，以 USB ADB shell 實測雙向音訊、停止與清理，並確認手機端硬逾時強制終止探針後，同一通電話仍能正常對話。

目的：在 Pixel 10 Pro 上，先證明「本人 SIM 原生電話的雙向音訊」能接到自己的程式。成功後才接可替換的語音模型，不鎖定供應商。日常成品仍以一支手機為目標；開發時用 USB 不代表成品永久需要電腦。

## 已完成與尚未完成

- 已實作：ADB shell 身分診斷、短時下行 PCM 音量測量、短時上行測試音注入、雙向同時開啟、掛斷偵測、清理、硬逾時。
- 已產出：`dist/pixel-call-probe.jar`（Android DEX，不是 APK）、可重建原始碼、Windows/Linux/macOS 共用 Python 操作腳本。
- 已驗證：本機靜音後仍可送音、遠端掛斷後提前停止、五輪資源清理、主機中斷與手機端硬逾時後的人聲恢復。詳見 [實機紀錄](docs/DEVICE_RESULTS.local.md)。
- 待補測：電信網路類型與其他路由尚未確認。
- 手機端已接上 Shizuku、GPT-Live 1.1、一鍵接送與繁中回報。新版已在本機建置並以假通話、假模型驗證。原生 SIM 一鍵流程和旅行漫遊仍待實機驗收。

## 目前停在哪裡

**USB 探針及手機音訊橋的受控通話驗收已完成。** 現在待驗的是同一通 Pixel SIM 電話能否從一鍵撥號、對方按 1 一路走到正確回報。見 [階段計畫](docs/PLAN.md)。
本次已由使用者授權 USB 診斷及受控通話。重連時仍核對裝置與授權狀態；不要自動開啟無線偵錯、root、改 appops、授予新權限、修改電話 App 角色或下載第三方 APK。

先閱讀 `docs/CODEX_HANDOFF.md`。那份文件包含實際命令與驗收條件，再讀 `docs/ARCHITECTURE_NEXT.md` 的後續架構與驗收。

本輪已修正 shell 音訊 Context 的 attribution，新增明確選用的三次提示音並重建執行檔。WebRTC、codec、電話控制角色、模型和行事曆整合仍未定案。

## 為什麼先做命令列探針

Shizuku 的候選方案靠 shell 身分呼叫受限制音訊接口。先由 ADB shell 測同一層，能把「接口能不能用」和「Shizuku 啟動／APK UI」分開。

這個探針不會：撥號、讀聯絡人／簡訊、錄音存檔、上傳音訊、接模型、修改音量／麥克風靜音、繞過權限拒絕。診斷只讀取 Android 版本、權限、音訊模式和接口狀態。通話測試需明確加上 `--consenting-test-call`。

`capture` 在記憶體中讀取對方 PCM，只輸出累積位元組與峰值；`inject` 預設送出一秒、低振幅 440 Hz 測試音；`duplex` 同時測兩者。可明確選用下述三次提示音。測試最長十秒；注入模式至少三秒，保留播放排空時間，並檢查播放計數。接口缺失、權限拒絕、attribution 不符或非通話模式時停止，不嘗試其他權限或舊式路徑。

**有音量、有位元組或程式沒有報錯，都不代表成功。必須由受控電話另一端實際驗證聲音來源和去向。**

## Shizuku 手機測試 App

Windows 使用 Java 17、Gradle 8.14.4 與 Android SDK 36 建置。以 Gradle 執行 `gradle :app:assembleDebug`，測試 APK 位於 `app/build/outputs/apk/debug/app-debug.apk`。首次建置會取得 Android Gradle Plugin 與 Shizuku 函式庫。

在 Pixel 啟動官方 Shizuku 後，開啟 Pixel Call Probe、展開「音訊診斷」，選 **Connect to Shizuku** 並確認授權，再選 **Diagnose audio access**。實測時先手動接通雙方同意的電話，回到 App 勾選同意確認。**Stop audio test** 可提前停止送音和收音。結束測試後可用系統電話畫面繼續對話或掛斷。

USB 探針與 Shizuku App 共用音訊測試流程。Shizuku 程序的身分、音訊權限與雙向音訊介面已通過無通話診斷。已在拔除 USB 的受控通話中實測收音、提示音送出與測後人聲。手動停止鍵也已在 USB 連線時通過驗證。

## Pixel 單機 GPT-Live 接送測試

出發前在手機開啟「設定」並按「新增行程」，填旅館名稱、日本電話、指定接送點的日文原文、訂房姓名和編號，選人數及行李件數，再按「儲存行程」。沒有行李選 0 件。Hotel Mt. Fuji 可作為填表範例；其他住宿直接輸入即可。已儲存的行程可切換與編輯。

抵達後在首頁選這趟住宿，按「我已到站」。首頁對話框顯示這次聯絡的進度，結束後顯示這次的中文回報。過往回報與時間在設定的「這筆行程的通話紀錄」查看。設定有自己的管理選單，可直接挑選要編輯或刪除的住宿。確認刪除會一併移除該行程的訂房資料與模擬、實撥回報。首次開啟預設為離線模擬。之後沿用你在進階設定選的撥號模式。選擇實撥且缺少金鑰時，首頁會提示補填。住宿資料及各次通話的回報存在手機 App 的私人空間，API 金鑰只在記憶體內使用。

SIM 模式首次使用需完成「設定 SIM 撥號」及 Shizuku 授權。按「我已到站」會先備妥日文開場再撥號。對方接聽並按 1 同意後，Agent 告知旅客已到指定站牌並請旅館來接。旅館答應後，Agent 覆誦安排並請對方按 2 確認。等候時間只記錄旅館提供的資訊。

撥號後，Android 的通話事件負責確認接通和掛斷。45 秒的期限只決定 Agent 等多久。逾時會回報「無法確認是否接通」，App 繼續追蹤原通話，取得控制後要求掛斷；若無法確認掛斷，首頁會提醒查看電話畫面。

SIM 自動接通事件、預設電話角色和對方按鍵在電信通話中的傳遞，尚待 Pixel 實機驗證。 旅館聽完覆誦並按 2 才確認安排；只有口頭答應或直接掛斷時，回報保留「待確認」。本機測試涵蓋旅館改口、舊字幕延遲、道謝失敗與掛斷後回報。見 [驗證紀錄](docs/VALIDATION.md)。

## 離線建置與測試

需要 Python 3.10+、Java 17+。第一次建置會從 Maven Central／Google Maven 下載固定版本編譯器，校驗 SHA-256；不下載／安裝 Android SDK，也不碰手機。第一次之後可離線重建。

```sh
python tools/build.py
python -B -m unittest discover -s tests -v
python tools/device_probe.py diagnose --serial EXAMPLE123
```

最後一行是 dry-run，只印命令，不執行 adb。只有附上 `--execute` 才真的接觸指定手機。

暫停通話期間已完成停止／清理的離線測試與 JSON 結果工具，操作與限制見 [OFFLINE_TESTING.md](docs/OFFLINE_TESTING.md)。恢復裝置測試後，每輪自動保存白名單報告，並檢查該次探針程序；聽感仍須人工確認。

日常驗證可依改動範圍執行：

| 範圍 | Windows 本機指令 |
| --- | --- |
| Pixel 接送 App | `python -B -m unittest discover -s tests -p "test_pickup_call_flow.py" -v` |
| USB 啟動與診斷報告 | `python -B -m unittest discover -s tests -p "test_launcher.py" -v` 及 `python -B -m unittest discover -s tests -p "test_results.py" -v` |

完整驗證執行全部 Python 測試，另用 `tools/build.py` 執行 Java 的 `CoreTest`、`LifecycleTest`。保持離線時先核對編譯器快取已備妥。手機 JVM 測試若因缺少 Java 17、Android SDK 36 或本機函式庫而顯示 skipped，該組仍待驗證。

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
