# 不需通話的測試與結果工具

本輪在使用者暫停通話測試期間完成；沒有執行 ADB、推送新版或操作手機。以下離線結果不能將 G3 未測項目改為實機通過。

## 已驗證的離線行為

執行：

```powershell
python tools/build.py
python -m unittest discover -s tests -v
```

最新檢查數量與結果統一記於 [VALIDATION.md](VALIDATION.md)。

- 正式探針使用 AudioResources.run 管理工作與清理；離線以假的音訊物件執行同一段管理程式。正常結束、模擬讀寫錯誤、取消、通話結束及只建立第一個物件時失敗，都會走釋放。
- AudioRecord stop → release；AudioTrack pause → flush → stop → release。某一步失敗仍繼續嘗試 release 及另一端；release 失敗或無法確認 state=0 會回報清理未確認，不再以成功退出掩蓋。
- 音訊 builder 返回後，正式路徑透過 adoptRecord／adoptTrack 先登記所有權，再驗證 getState。初始查詢拋例外、物件未初始化或第二端驗證失敗，都由同一 session 釋放已取得的物件；不在 builder 另做一套清理。
- 真正中斷工作執行緒，以及五個獨立 session 連續開始／結束，均確認假物件只釋放一次。owner 現在是單次使用，不能關閉後重新啟用。
- 獨立 JVM 分別模擬 release 永久卡住與 stdout 永久阻塞，正式 DeadlineWatchdog.forProcess 在縮短的測試期限直接 Runtime.halt(3)；父測試確認子程序退出碼 3。硬終止之前不呼叫日誌或清理。正式手機期限仍是 seconds+12 秒，未新增手機故障入口。
- Python 模擬主機失敗、timeout、Ctrl+C、裝置離線／PID 不可讀、移除後讀回與部分事件；另啟動本機 Python 子程序驗證輸出擷取與逾時終止。

限制：這些檢查證明控制／清理程式在模擬條件下的行為，未驗證真實 AudioRecord／AudioTrack、Binder、驅動或手機資源累積；讀寫錯誤是工作層注入的例外，不是實際音訊讀寫。Android 實測保持待完成。

## 明確狀態與四項回歸

| 邊界 | 狀態及責任 |
|---|---|
| AudioResources | OPEN → RUNNING → CLOSING → CLOSED／FAILED；OPEN 也可直接關閉。終止結果固定，重複 close 不重試釋放；失敗 session 不再接收物件。RecordHandle／TrackHandle 型別區分角色，拒絕 null 與同一 handle 雙重註冊。下一輪必須新建 owner。 |
| DeadlineWatchdog | ACTIVE 只能以原子操作轉到 COMPLETED 或 EXPIRED；先成立的一方決定終止結果。正常完成直到最後事件寫完才解除期限；正式逾時路徑直接 halt，不依賴 stdout。可注入 callback 的建構子限制在套件內供測試。 |
| 主機執行 | CommandResult 是不可變快照；程序退出原因與輸出 COMPLETE／TRUNCATED／FAILED 分開。輸出 reader 超時便凍結截斷結果，晚到資料只能被丟棄，不能回寫報告或執行顯示 callback。 |
| 報告判讀 | schema 2 只存原始執行證據與白名單事件；report_model.derive_report 驗證事件順序及終止唯一性，統一推導完成、清理與摘要。缺少證據不算通過，矛盾證據標為 invalid。 |

回歸測試包含：release 失敗後第二次 close 仍失敗；stdout 阻塞時 watchdog 仍能結束程序；reader 尚未 EOF 時回傳截斷且快照不再改變；成功與失敗終止事件同時出現時不會被 any(success) 誤判。

Android 反射保留在 Main 的 handle adapter，生命週期核心只操作明確介面。沒有引入共用的通用狀態機框架。

## 下一次恢復裝置測試時的報告

device_probe.py 未加 --execute 仍只預覽，不使用 ADB、不寫報告。加上 --execute 且通過前置檢查後，每次執行自動寫入 .local-state/results/run-<unique>.json；該目錄已被 Git 忽略。可用 --report 指定新檔案，已有檔案不會被覆蓋。

以下只有使用者恢復測試、手機與對方準備好時才執行：

```powershell
python tools/device_probe.py inject --serial EXAMPLE123 --seconds 8 --repeat-tone --consenting-test-call --execute --report .local-state/results/unmuted-01.json
```

報告記錄：產物 SHA-256、模式與時限、主機退出／中斷原因、數值指標、清理操作／釋放狀態及程序觀測。僅使用白名單欄位；不寫 serial、PID、任意錯誤訊息、原始 log、電話號碼、音訊或逐字稿。主機前置檢查失敗、報告路徑不可寫時不開始推送；終端仍可能顯示操作命令與診斷訊息，不應把完整終端輸出當作可分享報告。

- 主機中斷／逾時僅結束本次本機 adb client；不殺手機其他程序。保留已收到的事件，裝置 watchdog 獨立作用。
- 以該次 probe_pid 讀取單一 /proc/<pid>/cmdline，核對 dev.pixelprobe.Main；只記 ended／running／unknown。PID 不可讀或裝置離線就是 unknown，不自動當成已結束；這是檢查當下的快照，不會等待到 watchdog 期限，也不追殺程序。
- remove 執行後自動讀回固定 JAR 路徑，只記 absent／present／unknown。刪除命令退出碼與讀回結果分開保留。
- schema 2 的檔案沒有 mechanical_run_completed、cleanup 或 audio_route_verdict 快取欄位；摘要由唯一的事件判讀函式產生，避免與證據不同步。human_verification 是獨立人工事實，預設 null。
- 摘要 cleanup=confirmed 需事件順序有效，本輪要求的資源都已執行完整清理順序、有 release 成功及 state=0 證據；stop／pause 等錯誤仍留在事件中，不能只看此欄推論完整恢復。
- 摘要 mechanical_run_completed 需主機退出與輸出完整、唯一且有效的成功終止、必要音訊／清理證據；程序快照 running 會阻止完成。音訊完整寫入目標由正式探針驗證，摘要只依觀測到的 PCM16 寫入數推導播放排空條件，不另複製提示音長度設定。remove 另需 absent 讀回。
- audio_route_verdict 仍固定 not_assessed；即使機械流程通過，也須使用者回報聽感並寫入實機紀錄。
- 報告先保存，才將不可變輸出顯示在終端；不再透過背景 reader 即時顯示，避免顯示端阻塞輸出收集。正常測試的診斷文字會在該命令結束後顯示。
- 主機逾時為退出碼 124、中斷為 130；命令退出 0 但輸出截斷／失敗時為 125。命令退出 0 但事件無效或 remove 未確認 absent 時，工具仍回傳非零，不能只靠 adb 退出碼當成整輪成功。

## 離線整理既有報告

```powershell
python tools/summarize_results.py .local-state/results/unmuted-01.json .local-state/results/muted-01.json
```

此工具只讀指定 JSON，完全不呼叫 ADB。輸出每輪數值、清理、程序狀態及「偵測到通話模式遺失至 probe_finished」的單調時鐘差；這不是遠端真正按下掛斷至停止的完整延遲。

模擬報告使用 source=offline_simulation，裝置執行報告使用 source=device_execution；摘要保留來源，不自動產生路由通過結論。不重播、不自動重試電話或音訊測試。

相容性：舊 schema 1 報告含有可與證據矛盾的快取結果，新摘要明確拒讀，不默默沿用。舊檔保留供人工查閱；不自動重跑電話來產生新報告。對 schema 2，額外塞入成功／清理快取欄位也會被拒絕。
