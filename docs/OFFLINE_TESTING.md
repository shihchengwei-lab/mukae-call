# 手機 App 離線驗證

在專案根目錄執行 `python -B -m unittest discover -s tests -v`。需要 Python 3.10 以上、JDK 17、Android SDK 36，以及 Gradle 快取中的 org.json、Java-WebSocket 1.6.0 和 SLF4J API 2.0.13。org.json 是電腦執行 Java 測試時使用的套件，本次使用 20251224。請檢查結尾是否有跳過的測試。

測試使用合成音訊、假通話與本機 Java 程式，涵蓋收音、播放、逾時釋放、接送問答、SIM 交接和回報保存。若有本機的原始 PCM 重播資料，可用 `PIXEL_REPLY_PCM_FIXTURES` 指向內含 `yes.pcm` 和 `tail.pcm` 的目錄，重播日文「はい」及延遲更正。未設定時，這組選用案例會略過。

以固定亂數重播 512 組通話事件順序，並測樓層、航廈、時刻與等候時間的完整及截斷引文。

執行 `gradle --offline :app:assembleDebug :app:assembleDebugAndroidTest` 可建置手機 APK 與裝置驗收 APK。Pixel 實際通話的驗證範圍見[驗證紀錄](VALIDATION.md)。
