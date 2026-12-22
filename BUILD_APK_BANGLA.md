# JAIDI GALLERY v1.0 — GitHub থেকে APK বানানোর সহজ নিয়ম

এই প্রোজেক্টটি সম্পূর্ণ ক্লিন এবং রেডি-টু-বিল্ড Android Studio / Gradle প্রোজেক্ট (`com.jaidigallery.app`, v1.0)।

## ধাপ ১: GitHub-এ আপলোড
1. এই ZIP ফাইলটির ভেতরের সব ফাইল সরাসরি আপনার GitHub repository-এর root-এ আপলোড করুন (বা AI Studio-এর **GitHub** বাটনে ক্লিক করে সরাসরি push করুন)।
2. নিশ্চিত করুন `.github/workflows/build-apk.yml` এবং `settings.gradle` repo-তে আছে।

## ধাপ ২: GitHub Actions থেকে APK ডাউনলোড
1. আপনার GitHub repository-এর **Actions** ট্যাবে যান।
2. **Build JAIDI GALLERY APK** রানটি শেষ হওয়া পর্যন্ত অপেক্ষা করুন (প্রায় ২–৪ মিনিট)।
3. সবুজ টিক (✅) এলে রানটিতে ক্লিক করুন।
4. নিচে **Artifacts** সেকশনে **`JAIDI-GALLERY-v1.0-debug-apk`** ডাউনলোড করুন।
5. ডাউনলোড করা ZIP খুললেই আপনার মোবাইলে ইনস্টল করার জন্য `app-debug.apk` পেয়ে যাবেন।

## ক্রেডিট
Developed and Designed by Abu Talha Jaidi
Contact: abutalhajaidi@gmail.com
