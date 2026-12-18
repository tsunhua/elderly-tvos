# 極簡電視（Android TV 獨立版）

專為 **創維酷開 P31** 及各類 Android TV 打造的純淨無廣告電視桌面 APK，不需要外接迷你主機：

- **掃碼即用手機遙控（免裝手機 App）**：電視主頁顯示局域網 QR Code，手機同 Wi-Fi 掃碼即可當遙控器（方向鍵、音量、靜音、切台、快進快退、搜尋）。
- **自定義直播源（IPTV）**：內建 Media3 ExoPlayer 硬解播放，支援從手機網頁新增多個遠端 M3U / TXT 訂閱連結，或直接貼上自定義頻道列表（`頻道名,網址` 或 `#EXTM3U`），也支援手機點選頻道直接讓電視換台。
- **自定義哔哩哔哩（B站）與個人收藏影片**：
  - 內建免登入 B 站瀏覽與原生 ExoPlayer 播放。
  - 可在手機網頁自由新增／刪除電視上的 B 站分類與關鍵字（例如新增「粵劇」「相聲」「廣場舞」）。
  - 可直接貼上 B 站影片連結、`b23.tv` 短鏈、`BV號` 或任意 `.mp4` / `.m3u8` 直鏈，**立即推送電視播放**或**加入「我的收藏」**。
  - 也可直接在手機搜尋 B 站影片，點一下推送到電視播放。

---

## 一、安裝到創維酷開電視 P31

### 1. 開啟電視 ADB（沒有遙控器用 USB 鍵鼠操作）
1. 插上 **USB 鍵盤 + 滑鼠** 到電視背後 USB 孔，讓電視連上跟電腦同一個 Wi-Fi，並在「網路設定」記下電視 IP（例如 `192.168.1.50`）。
2. 進電視「設定」→「系統資訊 / 本機資訊」。
3. 用鍵盤方向鍵依序慢按：**`上、上、下、下、左、右、左、右`** 進入工廠模式。
4. 在「通用設定 / 高級設定」裡開啟 **ADB 開關（ADBD Enable）**（若需密碼常見為 `123456` 或 `0000`）。
5. 退出後**將電視拔插頭斷電重開一次**。

### 2. 透過 ADB 安裝 APK
```bash
# 連上電視
adb connect <電視IP>:5555

# 安裝 APK（電視若跳授權框，勾選一律允許並確定）
adb install -r android-tv/app/build/outputs/apk/debug/app-debug.apk
```

### 3. 設為預設開機桌面 & 凍結酷開廣告（選用）
先在電視上打開「極簡電視」確認能正常操作後，再凍結酷開廣告或原桌面：
```bash
# 查看酷開預裝包名
adb shell pm list packages | grep -E "tianci|coocaa|skyworth"

# 凍結廣告組件（安全，隨時可 enable 恢復）
adb shell pm disable-user --user 0 <廣告包名>

# 若想開機直接進極簡電視，可凍結原酷開桌面（務必確認已裝好本 App）
adb shell pm disable-user --user 0 <原桌面包名>

# 如需復原任一套件：
adb shell pm enable <包名>
```

---

## 二、自行編譯

```bash
cd android-tv
./gradlew assembleDebug   # 或使用系統 gradle assembleDebug
```
編譯完成的 APK 位於 `android-tv/app/build/outputs/apk/debug/app-debug.apk`。
