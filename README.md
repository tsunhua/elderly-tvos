# Elderly TVOS

一套專為**長輩、閱讀障礙者與家庭客廳**設計的輕量級 Linux（Debian + Openbox + Chromium + Python）電視系統介面，把閒置的舊電腦／迷你主機改造成零廣告、大字體、高對比、滑鼠與手機都能輕鬆操作的智慧電視。

## 主要功能

- **極簡高對比主頁（`launcher.html`）：** 12 小時制中文時鐘（上午／下午）、右上角即時 Wi‑Fi 狀態與防誤觸關機確認框，主頁只保留「電視直播、哔哩哔哩、電影、潮劇、更多」5 張大卡片，不常用的網頁平台收進「更多」（`more.html`）。
- **電視直播（`live.html` + `update_live.py`）：**
  - 內建 HLS 播放器與即時節目表（EPG），支援多組開源直播源自動測速與每日定時刷新。
  - 中文頻道優先排序、自動過濾購物台，播放 10 秒無操作自動進入滿屏。
- **自定義哔哩哔哩（`bili.html`）：** 免登入、零廣告、全家友善分類（戲曲、電影、電視劇、紀錄片、少兒動畫、美食、老歌、科普、養生）＋關鍵字安全過濾＋自動無限捲動載入＋內建大按鈕播放器。
- **本地電影與潮劇（`media.html`）：** 自動清理檔名後綴與編碼雜訊，支援海報封面展示；`.mp4` 直接網頁內建播放器秒播（支援 HTTP Range 拖曳），藍光 `.mkv`／多音軌字幕自動無縫交給 Kodi 直接播放。
- **右側常駐操作欄 & 手機遙控器（`bar.html` + `remote.html`）：**
  - 依目前畫面自動切換對應按鈕（看電視／看影片／主頁），支援即時狀態切換的靜音鍵（靜音／已靜音）。
  - 主頁顯示 QR Code，手機掃碼即用遙控器＋觸控板模式。
- **Wi‑Fi 管理（`wifi.html`）：** 查看目前連線與訊號強度、掃描附近熱點、已記住密碼的 Wi‑Fi 一鍵直連。
- **夜間護眼降噪（`night_care.py`）：** 每 30 分鐘檢查一次，21:00 起分階段自動降低螢幕亮度與音量上限，早上 07:00 自動恢復白天亮度（100%）與音量（70%）。
- **自動螢幕保護與休眠（`idle_guard.py` + `saver.html`）：** 閒置 5 分鐘進入戶外自然風景壁紙＋大字時鐘屏保；閒置 15 分鐘自動 DPMS 熄屏休眠，移動或點擊滑鼠立即喚醒（播放影片／直播期間不會誤觸）。

## 檔案結構

| 檔案 | 用途 |
| --- | --- |
| `remote.py` | 本機 Web 伺服器（`:8080`）：頁面路由、HLS 代理、本地串流、B 站 API、Wi‑Fi 控制與遠端指令 |
| `launcher.html` / `more.html` | 電視主頁與「更多」子頁 |
| `live.html` / `update_live.py` | 電視直播頁面與直播源／EPG 自動測速更新腳本 |
| `bili.html` | 全家友善版哔哩哔哩瀏覽與播放頁 |
| `media.html` / `play_kodi.sh` | 本地電影與潮劇海報牆＋內建播放器（不支援格式自動交給 Kodi 直播） |
| `bar.html` / `remote.html` | 電視右側操作欄與手機遙控／觸控板頁 |
| `wifi.html` | 網路狀態與 Wi‑Fi 連線設定頁 |
| `saver.html` / `idle_guard.py` | 5 分鐘自動屏保與 15 分鐘 DPMS 休眠守護程式 |
| `night_care.py` | 夜間自動降亮度／音量定時腳本（cron 每 30 分鐘執行） |
| `tvext/` | Chromium 擴充功能：自動關閉網頁彈窗與狀態同步 |
| `install-debian.sh` / `chroot-setup.sh` / `deploy-launcher.sh` | Debian 最小系統安裝與一鍵部署腳本 |

## 部署方式

1. 準備一台已安裝 Debian（含 Openbox、Chromium、xdotool、xprintidle、PulseAudio/PipeWire、NetworkManager）的主機，並設定好免密 SSH 登入。
2. 執行部署腳本：
   ```bash
   TV_HOST=tv@<你的電視IP> SSH_OPTS="-i /path/to/key" bash deploy-launcher.sh
   ```
3. （選用）在 `tvos/` 下放入解壓後的 [uBlock Origin Lite](https://github.com/uBlockOrigin/uBOL-home) 作為 `ubol/` 目錄以加強網頁去廣告；在電視 `/home/tv/wallpapers/` 放入風景圖片供屏保使用。
4. 在電視上加入定時任務（`crontab -e`）：
   ```cron
   0 4 * * * python3 /home/tv/update_live.py >/tmp/update_live.log 2>&1
   */30 * * * * python3 /home/tv/night_care.py >> /tmp/night_care.log 2>&1
   ```
