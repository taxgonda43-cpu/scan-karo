# Hisaab Karo

Mobile billing app (Vyapar jaisa): sale GST invoice + PDF, purchase bill photo scan (on-device OCR),
party ledger (Registered / QRMP / Unregistered / Aadhaar), payments, GSTR-1 & GSTR-3B reports,
Firebase cloud sync.

- `web/` – app ka code (HTML/JS). `cd web && npm install && ./build.sh` se `app/src/main/assets/www` banta hai.
- `app/` – Android shell (WebView + ML Kit document scanner + text recognition).
- Har push par GitHub Actions APK banata hai → Releases me `HisaabKaro.apk`.
