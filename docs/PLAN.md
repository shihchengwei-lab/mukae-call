# 分階段計畫（交接修訂 2）

**先真機雙向驗證，其他技術選擇先列候選，不提前定案。**

| 階段 | 交付與通過條件 | 目前狀態 |
|---|---|---|
| G0 離線準備 | 原始碼、可執行 DEX、核心測試、接手文件 | 完成；不代表實機相容 |
| G1 Pixel 診斷 | shell 權限、原生電話路由能力、反射接口 | 等 USB/使用者授權 |
| G2/G3 受控通話 | 遠端聲音擷取、注入測試音、人聲恢復 | 未執行 |
| G4 單機外殼 | 驗證 Shizuku UserService 與 App 音訊橋；分開驗證電話控制角色 | 尚未開始 |
| G5 可替換模型 | 格式/緩衝管線、模型 adapter、傳輸比較、打斷與人工接手 | 尚未開始 |
| G6 任務與控制 | 程式端授權、DTMF/掛斷、結果；行事曆為獨立可選整合 | 尚未開始 |
| G7 出行驗收 | 日本號碼、資料/漫遊、VoLTE、斷線、長等待、金鑰與個資檢查 | 尚未開始 |

## 設計方向

後續完整規格見 ARCHITECTURE_NEXT.md。本包不實作那些功能，也不把候選寫成既定方案。

- CallControl 與 CallAudioBridge 分開：撥號／DTMF／掛斷不是音訊注入。
- AudioPipeline 管理格式轉換、重取樣、有界緩衝及播放時鐘；不保證 G.711 直通。
- ModelSessionAdapter 可替換供應商；WebRTC、WebSocket 等按具體接口評估。
- TaskPolicy/SessionCoordinator 負責任務授權與人工接手，不能只靠 prompt。
- ResultStore 與 OptionalIntegrations 分開；行事曆失敗不代表電話預約失敗。
- 金鑰不放 APK/ZIP；token 簽發的主機需求及成本未定，不能擅自部署。

## 決策門檻

若 G1 拒絕，先對照 Pixel 實際 OS/安全修補版本；不自動 root 或修改權限。
若 G2/G3 假成功（有位元組但遠端沒聲音），先檢查 attribution、AudioPolicy、routing，不能靠更多 prompt 解決。
若需改系統，交回成本及清除資料風險讓使用者決定；保留既有 Twilio 專案。

不用先做完整插件平台、漂亮 UI、SIP 伺服器或租主機。關鍵路徑仍是手機音訊接入是否真正成立。
