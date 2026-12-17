### ☁️ v3.9.0 新增「Google Calendar 官方雲端 API 直連（OAuth 2.0）」0.5 秒極速同步引擎

- ⚡ **徹底繞過 Android 背景排程與 15% 省電模式延遲**
  - 新增 `GoogleCloudCalendarManager`（Google Calendar REST API v3 直連引擎）：連結 Google 帳號後，所有在 App 內**新增、編輯、刪除、長按拖曳改時間、重複行程單筆例外與提醒**，皆直接透過 HTTPS 寫入 Google 雲端伺服器（約 0.4～0.8 秒完成），跟 Notion 一樣即時，網頁版與其他裝置立刻可見。
- 🔄 **雙向增量拉取 ＆ 零重複防呆對帳（`CALLER_IS_SYNCADAPTER`）**
  - 直連寫入成功後立即以 SyncAdapter 身分對帳本機 `_SYNC_ID` 並清除 `DIRTY = 0`，避免系統背景同步重複上傳；無網路或未連結的帳號則自動無縫退回原本的系統加急同步通道，離線編輯不掉資料。
  - 回到 App 前景或點擊 `↻` 立即同步時，自動透過 `updatedMin` 增量拉取雲端最新變更。
- 🔐 **支援兩種 OAuth 2.0 授權模式（含 App 內一鍵複製 SHA-1 教學）**
  - **模式 1（推薦）**：透過 Google Play 服務原生一鍵授權（免貼 Client ID，只需在自己的 Google Cloud 免費專案登記一次套件名稱與 SHA-1）。
  - **模式 2（免 SHA-1 備援）**：支援貼上 Google Cloud「電腦版應用程式 (Desktop app)」OAuth JSON／Client ID，透過本機 `127.0.0.1` PKCE 瀏覽器授權自動換取與續期 `refresh_token`。

[build:30]
