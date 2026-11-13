# 驗證紀錄

## 當前狀態：交接修訂 3（2026-11-13）

- Windows／Java 21 已重建；35 項 Java 核心檢查、105 項 Java 離線生命週期檢查及 34 項 Python 測試通過。本文件為最新檢查數量的權威紀錄。
- Pixel 10 Pro／Android 17／SDK 37／安全更新 2026-10-05，完成授權 USB 實機測試。
- 修正音訊 Context attribution（uid 2000／android → uid 2000／com.android.shell），AudioRecord 由建立失敗變為可讀取。
- 下行來源對照、上行提示音、雙向同時與測後正常對話，在本次受控路由通過。遠端聽感與本機無提示音由使用者確認。
- 新增明確的三次提示音選項，該次實測 SHA-256 為 731ac328519927473f7c26edaa0bf0efe42e11958612ec1f191b3d1990e7abbf。開始補測後推送診斷版 c0a20ea4447f3e4e42012d3e7752d9af424c22bb49cfb1b8445ec3b6d85ca726，其 G1 與未靜音基準程序完成，聽感尚未回報便暫停。當前本機版尚未推送，以 dist/SHA256SUMS 為產物雜湊權威來源。
- 靜音互動、執行中掛斷停止、資源累積、故障逾時、其他路由與 Shizuku APK 未完成驗收。電信網路類型未確認。
- 上輪 remove --execute 退出碼 0；補測重連讀回 PROBE_ABSENT，已確認清理。之後已推送新版供補測，本輪結束須再移除。
- 完整證據見 [DEVICE_RESULTS.local.md](DEVICE_RESULTS.local.md)，下一步見 [PLAN.md](PLAN.md)。

## 暫停期間的離線工作（2026-11-13）

使用者暫停通話測試後，授權進行不需手機的停止／清理測試、結果工具及結構性修正。未執行 ADB 或操作手機。當前本機結構修正版已重建，尚未 Android 重測。

- 共用清理流程：錯誤／取消／只建立單端時仍釋放；清理失敗不再以成功退出掩蓋，保留原始工作錯誤。
- 以假的音訊物件測試五輪重複與實際執行緒中斷；獨立 JVM 的卡住清理由同一 watchdog halt(3) 結束。這不代表手機資源或 Binder 故障已驗證。
- JSON 結果工具以白名單儲存數值／狀態，不保存 serial、PID 或任意錯誤文字；程序檢查僅限定該輪 PID，不殺手機程序。dry-run 不使用 ADB、不寫報告；摘要工具完全離線。
- Python 的裝置操作均使用 mock；另用本機 Python helper 實測輸出擷取及主機逾時。人工聽感保持未確認，未自動產生路由成功。
- 四項審查問題的回歸：清理失敗後重複 close 維持失敗且拒絕重開；獨立 JVM 在 stdout 阻塞或 release 卡住時仍 halt(3)；慢 reader 回傳不可變的截斷快照與非零退出；矛盾終止事件／無證據成功標記不能通過摘要。
- schema 2 僅存執行與事件證據，report_model.py 為報告／摘要判讀唯一來源。完整音訊證據的 mock 執行會產生報告，再透過真正的離線摘要 CLI 驗證；矛盾事件則回傳非零退出，remove 需 absent 讀回才算完成。
- arc9 指出的可選所有權改善已實作：Main 的 builder 只建立物件，由 AudioResources.adoptRecord／adoptTrack 先登記所有權再讀初始狀態。移除建立方法中分散的驗證／釋放，例外統一經 session 清理。新增下行／上行查詢拋錯、未初始化與雙向第二端失敗的回歸案例，確認原始錯誤保留、兩端各釋放一次。這是離線驗證，未推送手機。
- 詳見 [OFFLINE_TESTING.md](OFFLINE_TESTING.md)。完整 G3 仍待恢復受控通話後驗收。

以下為歷史紀錄，其「未連手機」「尚未驗證」與舊測試數只描述當時狀態。

## 初版 Linux 離線驗證（歷史）

2026-11-13，在 Linux 雲端環境執行；沒有 Android 手機、模擬器或 adb 裝置連線。

- ECJ 3.40.0／Java 21：三個 Java 原始檔編譯成功（Java 8 bytecode）。
- D8 8.8.34：min-api 31 DEX 轉譯成功，產生 dist/pixel-call-probe.jar。
- Java core：25 項斷言通過，包含參數拒絕、同意旗標、時限、測試音振幅與 PCM 峰值。
- Python unittest：6 項通過，包含裝置 serial 驗證、同意旗標、注入排空時間、指令範圍與清理路徑。
- 主機 dry-run：只列印計畫，不呼叫 adb。
- 獨立程式檢查：修正注入 1 秒模式可能截斷聲音的問題（現在至少 3 秒，另查播放排空）；修正重建時舊 DEX／testclasses 殘留問題。修正後全部重跑通過。
- 檢查 Android 16 QPR2 AOSP 原始碼：反射所需 builder 方法簽名存在；不等於 Pixel 原廠版本實測成功。

**尚未驗證**：Android framework 真正執行、app_process attribution、權限、音訊路由、遠端聽感、掛斷恢復、Shizuku APK、電信商／漫遊／日本使用。這些必須由後續 USB 實機階段完成。

本包不提供保證，也沒有宣稱「雙向電話已可用」。

## 交接文件修訂 2（歷史，2026-11-13）

本次僅更新 README、Codex 接手、階段計畫，新增 ARCHITECTURE_NEXT.md。

- 新增後續通話控制、音訊、模型、任務授權、結果及可選行事曆的邊界。
- 明列 WebRTC、codec、模型、電話角色與金鑰方案仍為待評估選項；未新增這些功能的程式。
- 25 項 Java 核心斷言及 6 項 Python 測試重跑通過；dry-run 不執行 adb。
- 原始碼、操作腳本、測試、執行檔及上游參考共 13 個檔案 SHA-256 與前版完全一致。
- 沒有重新編譯或更動 DEX；前版編譯紀錄仍適用。未連接手機、未做真機測試。
- 獨立文件審查確認狀態與候選標示一致；另補上語音本身可能分享資料或作出承諾，不能只靠工具授權攔截。

## 首次 Windows 接手（歷史，2026-11-13）

- 解壓前已核對交接包 23 個檔案的 SHA-256。Windows 以現有 Java 17.0.2 重建 DEX，25 項 Java 核心斷言、6 項 Python 測試通過。診斷命令僅預覽，未執行 ADB 或連接手機。下一步是安裝 ADB 並由使用者授權 USB 診斷。
