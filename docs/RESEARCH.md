# 來源與證據界線（2026-11-13）

## 本次實機證據更新

Pixel 10 Pro／Android 17 已以 USB ADB shell 驗證核心雙向音訊，見 [DEVICE_RESULTS.local.md](DEVICE_RESULTS.local.md)。本文件以下的來源閱讀不能代替實機驗收；完整 G3、Shizuku APK 及其他路由仍待驗證。

本輪新增 AOSP ContextImpl 與 AudioRecord 對照：createPackageContext 承襲 operation package，已由真機 attribution 診斷確認原探針不一致；改用 shell LoadedApk 建立獨立 Context 後重測成功。來源與限制詳見實機紀錄。

## 已讀來源

- AOSP Android 16 QPR2 AudioManager / AudioRecord / AudioTrack：
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-qpr2-release/media/java/android/media/
  系統宣告 getCallDownlinkExtractionAudioRecord、getCallUplinkInjectionAudioTrack、isPstnCallAudioInterceptable，及 builder 的 setContext/setCallRedirectionMode。這是 API/原始碼證據，不是 Pixel 10 Pro 實機結果。
- Shell manifest：
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/master/packages/Shell/AndroidManifest.xml
  shell 宣告 CALL_AUDIO_INTERCEPTION；必須在實機再讀取授權，不推論所有 OS 版本相同。
- Shizuku：https://github.com/RikkaApps/Shizuku-API
  非 root 的 shell 路徑可行；重開後需重新啟動。
- 實作參考：https://github.com/sparkcyf/android-voice-sip-agent/tree/5105a1f447ffa25ba32d0620dbeef44bbc1705ce
  作者測試 Pixel 11 Pro／Android 17；尚無本包所需 Pixel 10 Pro 證據。技術文件列新 16kHz/Opus 部分未實測。本包不重用 SIP、不安裝上游 APK、不保證本包的新 Java shell 程式擁有完全等同其 UserService 的程序環境。
- Google Call for Me：https://support.google.com/gemini/answer/18336420?hl=en
  證明單機本人門號體驗，但目前服務範圍不能直接滿足日本旅館。
- Gemini Live API：https://aistudio.google.com/docs/live-api
  是後續模型接口候選，不是 Android 電話音訊權限來源。本包未連線任何模型。

## 程式刻意縮小的範圍

只有 8kHz PCM16、顯式 shell attribution、call redirection 一條路徑；不做 legacy fallback、mute workaround、權限提升或系統設定修改。這樣失敗原因更容易界定，也不會因自動換路徑而把本機麥克風誤判成遠端。

## 不可過度解讀

- ECJ/D8 成功只代表 Java 語法與 DEX 生成成功。
- 主機單元測試只涵蓋參數、音訊數值及命令規劃，不是 Android framework 測試。
- true capability、錄音峰值或成功 write 不等於真正的遠端路由。
- 免 root 不等於低權限：ADB/Shizuku shell 本身權限很大，只授權審閱過的工具。
- 本包未安全審核整個上游專案，不能當作對上游 APK 的安裝建議。
