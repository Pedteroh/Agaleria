<div align="center">

<img src="logo.svg" width="120" alt="Agaleria logo">

# Agaleria

**A photo and video gallery for Android — 100% offline and tracker-free.**

![License GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue)
![Android](https://img.shields.io/badge/Android-8.0%2B-green)
![No internet](https://img.shields.io/badge/no%20internet-offline-orange)
![No tracking](https://img.shields.io/badge/no%20tracking-privacy-brightgreen)

</div>

---

**Agaleria** is a photo and video gallery for Android that works **without internet**: the app has no network permission, no account, no ads and no tracking. It asks for access **only to your photos and videos**, never to all your files. Your photos stay on your phone, and only on your phone.

## ✨ Features

- 🖼️ Photo and video grid, with pinch to change thumbnail size
- 👆 Fullscreen browsing by swiping between photos, with pinch zoom and double-tap zoom
- 📚 Albums and collections — collections organize only inside the app, without touching your phone's folders
- ⭐ Recents and Favorites always at hand
- 🔐 Private album to hide photos from the main gallery
- 🗑️ Trash bin, to recover what was deleted by accident
- 🔎 Search by file name
- ℹ️ Photo info, with name and date editing
- ✏️ Basic photo editor: crop, draw and rotate
- 🎬 Studio for editing videos

## 🔒 Privacy

- **No INTERNET permission** in the manifest: Android itself blocks the app from accessing the network.
- No account, no ads, no tracking, no data collection.
- Photo and video permission only: Agaleria cannot see the rest of your files.

## 📲 How to install

For now, installation is via APK, outside the app stores:

1. Download the latest APK from the **Releases** tab of this repository (current version: **v1.3**).
2. Allow installing apps from unknown sources if Android asks.
3. Install it and grant access to your photos and videos when the app asks.

> Publishing on F-Droid is planned. Once it's there, installs and updates will come from F-Droid.

**SHA-256 of the v1.3 APK:** `214ab3aa2f045ff314b296c0444177f6a7a91e812022adda8e52b7b0fabeafcc`

## 🛠️ How to build

Requires **JDK 17** and the **Android SDK** (platform 34). With Gradle:

```bash
gradle assembleRelease
```

The release APK comes out unsigned; sign it with your own key to distribute it.

## 📄 License

This project is free software under the [GPL-3.0](LICENSE) license. You may use, study, modify and share it, keeping the same license.
