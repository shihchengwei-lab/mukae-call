# Mukae v0.1｜日本旅館接送助手

訂房信上寫著「抵達站牌後，請來電通知」。你拖著行李到了，卻不知道怎麼用日文說明自己是哪位住客，也怕聽錯旅館要你在哪裡等。

在 Pixel 上選好旅館，按 **「我已到站」**。Mukae 會用日文替你聯絡櫃檯，再用繁體中文告訴你：旅館是否答應來接、在哪裡等，以及接下來要做什麼。

![Mukae 的 M 字暖簾與旅館接駁車](app/src/main/res/drawable-nodpi/mukae_noren.jpg)

**v0.1 可在手機上體驗完整的模擬接送。** 一鍵實撥仍待 Pixel SIM 整通驗收，日本漫遊也尚未驗證。這會影響你能否在旅行當天依賴它。[目前驗證範圍](docs/VALIDATION.md)

## 從出發前到等車

1. **出發前存好住宿。** 在「設定 → 新增行程」填旅館名稱、電話，以及旅館指定站牌的日文原名。再填訂房姓名、編號，選好人數和行李件數。沒帶行李就選 0 件。每間住宿可以分開儲存。
2. **到了指定站牌再聯絡。** 在首頁選這次的旅館，按「我已到站」。實撥時，旅館先聽到 AI 代談告知；櫃檯按 1 同意後，Mukae 會報出你的訂房資料、人數、行李和站牌，請旅館派車。
3. **看這次的中文回報。** Mukae 會用日文覆誦旅館的安排，請櫃檯按 2 確認。如果櫃檯改口，會依更正後的內容重新核對。回報顯示在首頁，之後也能從設定裡的「這筆行程的通話紀錄」找回。

## 我該等車了嗎？

以內建的 Hotel Mt. Fuji 行程為例，假設旅館答應來接，但沒有說要等多久，模擬回報會這樣寫：

> 最後確認安排：旅館已答應接送，未告知等候時間。<br>
> 集合地點：富士山山中湖（ホテルマウント富士入口）<br>
> 旅客下一步：請在富士山山中湖（ホテルマウント富士入口）等候接送車。

如果回報顯示 **「待確認」**，就還不能當作車已經出發。舉例來說，櫃檯請本人來電，或在確認前掛斷，Mukae 會附上可複製的日文，方便你自行聯絡或請現場人員協助。若畫面提醒查看電話，先確認原通話是否已掛斷。

## 在 Pixel 上開始使用

首次開啟預設為 **模擬模式**。用假訂房資料新增行程，按「我已到站（模擬）」即可體驗，不需要 API 金鑰，也不會打給旅館。

實撥使用手機自己的 SIM。你需要可撥打旅館電話的門號、行動網路或 Wi-Fi，以及有額度的 OpenAI API 金鑰。先在 Pixel 啟動 Shizuku，讓 Mukae 能接入通話音訊，再到「設定 → 進階設定」填金鑰、關閉模擬模式，依「設定 SIM 撥號」引導設定預設電話 App 和權限。

住宿和通話回報存在手機內。旅館端的通話音訊在對方按 1 同意後才送往 OpenAI；實撥會使用電信通話與 API 額度。Mukae 會記住撥號模式，金鑰只留在記憶體，重開後若需補填，首頁會提示。

<details>
<summary>從原始碼安裝與開發</summary>

使用 Java 17、Gradle 8.14.4 和 Android SDK 36，在專案根目錄執行 `gradle :app:assembleDebug`。將產生的 `app/build/outputs/apk/debug/app-debug.apk` 安裝到 Pixel。相依套件下載完成後，可加 `--offline` 離線建置。

本機測試使用 Python 3.10 以上版本，指令為 `python -B -m unittest discover -s tests -v`。開發用 USB 音訊探針的操作與實機紀錄另見文件。[離線測試](docs/OFFLINE_TESTING.md) · [探針操作手冊](docs/CODEX_HANDOFF.md) · [實機音訊紀錄](docs/DEVICE_RESULTS.local.md)

</details>

## 授權

Mukae 的原創程式採 **GPL-2.0-only**。App 使用的 Shizuku API／Provider、Java-WebSocket 和 SLF4J API 採 MIT 授權。`reference/` 內的三份 Kotlin 參考檔保留上游的 GPL-2.0-or-later 與 Apache-2.0 連結例外，僅供研究。完整條款與來源見 [LICENSE](LICENSE)、[NOTICE](NOTICE) 及[第三方授權聲明](app/src/main/assets/licenses/)。
