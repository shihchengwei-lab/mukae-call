# 驗證紀錄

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

## 交接文件修訂 2（2026-11-13）

本次僅更新 README、Codex 接手、階段計畫，新增 ARCHITECTURE_NEXT.md。

- 新增後續通話控制、音訊、模型、任務授權、結果及可選行事曆的邊界。
- 明列 WebRTC、codec、模型、電話角色與金鑰方案仍為待評估選項；未新增這些功能的程式。
- 25 項 Java 核心斷言及 6 項 Python 測試重跑通過；dry-run 不執行 adb。
- 原始碼、操作腳本、測試、執行檔及上游參考共 13 個檔案 SHA-256 與前版完全一致。
- 沒有重新編譯或更動 DEX；前版編譯紀錄仍適用。未連接手機、未做真機測試。
- 獨立文件審查確認狀態與候選標示一致；另補上語音本身可能分享資料或作出承諾，不能只靠工具授權攔截。

## Windows 接手（2026-11-13）

- 解壓前已核對交接包 23 個檔案的 SHA-256。Windows 以現有 Java 17.0.2 重建 DEX，25 項 Java 核心斷言、6 項 Python 測試通過。診斷命令僅預覽，未執行 ADB 或連接手機。下一步是安裝 ADB 並由使用者授權 USB 診斷。
