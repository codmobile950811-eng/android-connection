# Cam4G

## 1. Firebase (free)
1. console.firebase.google.com → project එකක් හදන්න.
2. Build → Realtime Database → Create database (Singapore තෝරන්න).
3. Rules tab එකට `firebase-rules.json` එකේ තියෙන දේ paste කරලා Publish කරන්න.
4. Data tab එකේ උඩ තියෙන `https://...` URL එක copy කරගන්න.

## 2. APK build (GitHub)
1. GitHub එකේ අලුත් repository එකක් හදන්න.
2. zip එක extract කරලා `Cam4G` folder එක ඇතුළේ තියෙන දේවල් upload කරන්න.
3. `.github` folder එක upload වුණේ නැත්නම්: Add file → Create new file, නම `.github/workflows/build.yml`, අන්තර්ගතය paste කරන්න.
4. Actions tab → Build APK → ඉවර වුණාම `Cam4G-apk` download කරන්න.

## 3. පාවිච්චිය
1. Phone දෙකේම APK install කරලා, Firebase URL එක ගහන්න.
2. Camera phone: **Camera** ඔබන්න. අකුරු/ඉලක්කම් 8ක code එකක් පෙන්නයි.
3. Viewer phone: code එක ගහලා **Viewer** ඔබන්න.

Camera phone එකේ app එක open කරලා තියන්න ඕන. Connection එක කැඩුණොත් දෙකේම Stop ඔබලා ආයෙත් පටන් ගන්න.
