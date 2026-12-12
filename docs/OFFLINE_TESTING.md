# 手機 App 離線驗證

在專案根目錄執行 `python -B -m unittest discover -s tests -v`。需要 Python 3.10 以上、JDK 17、Kotlin 編譯器 2.3.21（`kotlinc` 在 PATH 上，或設定 `KOTLIN_HOME`）、Android SDK 36，以及 Gradle 快取中的 org.json、Java-WebSocket 1.6.0 和 SLF4J API 2.0.13。org.json 是電腦執行 Java 測試時使用的套件，本次使用 20251224。請檢查結尾是否有跳過的測試。

測試使用合成音訊、假通話與本機 Java 程式，涵蓋收音、播放、逾時釋放、接送問答、SIM 交接和回報保存。

通話狀態機 `PickupCallFlow.kt` 以 Kotlin 型別鎖住轉換。`test_illegal_transitions_do_not_compile` 先確認合法轉換能編譯，再逐行確認非法轉換被編譯器拒絕；`PickupCallTest` 逐格核對每個狀態收到每個事件後的下一個狀態與副作用。

通話嘗試（`AttemptState.kt`，供 `PickupCalls.kt` 使用）、GPT-Live 連線（`LiveSession.kt`，供 `LiveSocket.kt` 使用）和音訊服務工作執行緒（`ProbeWorker.kt`，供 `ProbeUserService.kt` 使用）也以 Kotlin 型別鎖住轉換。`test_attempt_socket_and_worker_states` 先編譯並執行合法路徑，核對每個狀態回報的標籤與進度碼，再逐行確認非法轉換被編譯器拒絕。`ProbeUserService.kt` 依賴 Shizuku 與 Android 系統服務，離線測試沿用替身，不編譯它本身。

執行 `gradle --offline :app:assembleDebug :app:assembleDebugAndroidTest` 可建置手機 APK 與裝置驗收 APK。Pixel 實際通話的驗證範圍見[驗證紀錄](VALIDATION.md)。

### 正式通話的插話重播

SIM 通話使用 `LiveDialogue`，共用傳輸在 `LiveSocket`。`LateCaptionTest` 重播道謝音訊後的更正，`CarrierHandoffTest` 核對音訊結束與電話斷線的先後。`FuzzRegressionTest` 保留模糊測試找到的問題。連線：超過 32 層巢狀的 JSON 訊息在解析前就被判為無效；`LiveSocket.run()` 包住整個讀取執行緒，不論迴圈正常返回或丟出任何東西（含 `StackOverflowError`、`OutOfMemoryError`），都經由 `LiveSession.Healthy.readEnded` 進入 `Failed` 或 `Closed`，這個函式的回傳型別裡沒有未結束的狀態；測試用本機回環伺服器讓讀取執行緒真的丟出錯誤，確認連線判為失敗、沒有東西逃出執行緒、兩條連線執行緒都結束。字幕：`WholeCharacters` 只存完整字元，跨兩段送來的表情符號會接回，落單的半個字換成 U+FFFD。它也以固定種子對 `LiveSocket.onMessage` 送 2000 組亂造訊息，確認例外不外洩、第一個失敗原因不被改寫。`CarrierHandoffTest` 的最後一段模擬音訊服務收到停止後一直不結束：`AgentState.Stopping` 必須帶 `StopDeadline` 才建得出來，而 `StopDeadline` 只能由 `arm` 先排好計時器再產生，期限 `STOP_LIMIT_MS`（10 秒）一到就結束這次通話。注意：手機上用的是 Android 內建的 org.json，離線測試用的是 org.json 20251224，兩者對格式錯誤的訊息處理不同（例如把數字當字串讀），所以 JSON 解析的行為仍要在實機上確認。

選用的 `DialogueTimingReplay` 使用先前保存的合成櫃檯 PCM、實際播放樣本與收包時間紀錄。在 PowerShell 將 `$env:MUKAE_INTERRUPT_REPLAY` 設為錄音檔共用路徑前綴（例如專案下的 `.local-state/native-turns/native-exact`），再執行上方離線測試。前綴後應有 `-in.pcm`、`-out.pcm` 和 `.txt`。測試逐框核對正式 WebSocket 送出佇列中的音訊，依原紀錄的有聲位置重建模型封包，無聲框補零，再以模擬播放端每 20 ms 消耗一框。

「少々お待ちください」這份錄音在虛擬時鐘的 3,480 ms 開始有聲並進入送出佇列，最後一包有聲模型音訊於 5,583 ms 注入，模擬播放於 5,700 ms 播完最後一個有聲框，有聲重疊 1,140 ms。這個切點可重現 App 的排隊行為；同一時格不表示手機傳輸耗時為零。Pixel 收音、網路與對端實際聽感須另行量測。
