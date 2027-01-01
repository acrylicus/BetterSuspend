# BetterSuspend

[English](./README.md) · [繁體中文 (台灣)](./README.zh-TW.md)

讓 AYN Thor 在闔上螢幕時真正進入深度休眠（Deep Doze），同時不殺掉背景暫停中的遊戲。

![休眠期間每小時耗電實測](docs/battery.png)

## 安裝方式

1. 從 [Release 頁面](https://github.com/acrylicus/BetterSuspend/releases/latest) 下載 APK 安裝，或加入 Obtainium 追蹤更新。
2. 開啟後勾選**我已瞭解並同意自行承擔使用風險**，再選擇**套用建議設定**（或依需求自行調整）。
3. 將遊戲留在背景並闔上螢幕即可。

無需額外 Root：直接透過 AYN Thor 內建的 root 服務（即系統設定 → 進階 → 以 Root 執行腳本）運作；若開啟了 **Force SELinux** 會阻擋該服務，請先關閉。也支援透過 [Shizuku](https://github.com/RikkaApps/Shizuku) 授權運作（應用程式內 **設定 → Root 權限**）。

解除安裝前請先在應用程式內關閉總開關，系統設定就會完全恢復為原廠預設。

## 主要功能

- **深度休眠與遊戲保護**：闔蓋幾秒後進入深度 Doze，並阻擋會殺掉暫停遊戲的高通背景重編譯與系統定時補跑喚醒；同時自動將自身加入 AYN 遊戲助手白名單。
- **休眠期間節電**：可選在休眠時關閉 Wi-Fi（含無線偵錯）、藍牙、定位與背景掃描、開啟省電模式、暫緩 Google Play 服務，喚醒時僅針對修改過的項目自動還原。
- **闔蓋與底座模式**：闔蓋誤觸按鍵喚醒時立即回睡；連接外接螢幕時視為底座模式，並支援闔蓋時自動暫停充電分離讓電池正常充電。
- **應用程式控制**：可指定休眠時維持執行或自動關閉的任意應用程式（絕不關閉遊戲），並支援 Syncthing-Fork、BasicSync、RAOfflineProxy、Tailscale、RootlessJamesDSP、Key Mapper 暫停與同步排程。
- **統計與時間軸**：記錄 1 天至 3 個月的休眠與亮屏耗電分布，以及喚醒摘要通知與防呆安全保護（無法休眠警告與低電量自動關機）。

## 從原始碼建置

需要 JDK 17 與 Android SDK（platform 34），執行 `./gradlew assembleRelease`。

MIT 授權條款。
