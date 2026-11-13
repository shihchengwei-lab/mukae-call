# Pixel Call Probe 實機驗證

日期：
手機型號：
Android release / SDK：
安全更新月份：
探針 SHA-256：
測試方式：USB ADB shell／後續 Shizuku（不要混稱）
電信網路：VoLTE / Wi-Fi Calling / 漫遊（只填類型，不填帳號資料）

| 檢查 | 結果（pass / fail / 未執行） | 證據與限制 |
|---|---|---|
| shell uid 2000 | | |
| 音訊 attribution uid／package 一致 | | |
| CALL_AUDIO_INTERCEPTION | | |
| interception API | | |
| 下行確實來自遠端 | | |
| 本機麥克風來源排除 | | |
| 遠端聽到注入音 | | |
| 本機喇叭漏音排除 | | |
| 雙向同時執行 | | |
| 靜音互動 | | |
| 掛斷停止 | | |
| 正常人聲恢復 | | |
| 重複執行 | | |
| 硬逾時/中斷 | | |
| 手機 JAR 移除與不存在讀回 | | |

錯誤（移除個資）：
下一個最小步驟：
