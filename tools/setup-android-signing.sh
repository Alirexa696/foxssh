#!/usr/bin/env bash
# یک‌بار اجرا کنید: کلید امضای ثابت برای APK می‌سازد و در GitHub Secrets ثبت می‌کند.
# بعد از این، همهٔ APKهای ساخته‌شده با یک امضا هستند و آپدیت داخل برنامه بدون حذف نصب می‌شود.
#
# پیش‌نیاز: keytool (همراه JDK) و اختیاری gh (GitHub CLI، با `gh auth login`).
# استفاده:  ./tools/setup-android-signing.sh [owner/repo]
set -euo pipefail

REPO="${1:-Alirexa696/foxssh}"
KS="${KS:-$HOME/foxssh-release.jks}"
ALIAS="foxssh"

command -v keytool >/dev/null || { echo "keytool پیدا نشد؛ JDK نصب کنید (sudo apt install default-jdk-headless)"; exit 1; }

if [ -f "$KS" ]; then
  echo "کلید از قبل هست: $KS (همان استفاده می‌شود؛ رمز را از فایل ${KS%.jks}.pass می‌خوانیم)"
  PASS="$(cat "${KS%.jks}.pass")"
else
  PASS="$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 20)"
  keytool -genkeypair -v -keystore "$KS" -alias "$ALIAS" -keyalg RSA -keysize 4096 -validity 36500 \
    -storepass "$PASS" -keypass "$PASS" -dname "CN=Fox VPN, O=Fox VPN, C=IR" >/dev/null
  printf '%s' "$PASS" > "${KS%.jks}.pass"
  chmod 600 "$KS" "${KS%.jks}.pass"
  echo "کلید ساخته شد: $KS"
fi

B64="$(base64 -w0 "$KS")"

if command -v gh >/dev/null && gh auth status >/dev/null 2>&1; then
  printf '%s' "$B64"   | gh secret set KEYSTORE_BASE64   --repo "$REPO"
  printf '%s' "$PASS"  | gh secret set KEYSTORE_PASSWORD --repo "$REPO"
  printf '%s' "$ALIAS" | gh secret set KEY_ALIAS         --repo "$REPO"
  printf '%s' "$PASS"  | gh secret set KEY_PASSWORD      --repo "$REPO"
  echo "✓ چهار Secret در $REPO ثبت شد."
else
  echo
  echo "gh نصب/لاگین نیست. این چهار Secret را دستی بسازید:"
  echo "GitHub → Settings → Secrets and variables → Actions → New repository secret"
  echo
  echo "KEY_ALIAS        = $ALIAS"
  echo "KEYSTORE_PASSWORD= $PASS"
  echo "KEY_PASSWORD     = $PASS"
  echo "KEYSTORE_BASE64  = (محتوای فایل زیر)"
  echo "  $KS.b64.txt"
  printf '%s' "$B64" > "$KS.b64.txt"
fi

echo
echo "مهم: از $KS و ${KS%.jks}.pass یک نسخهٔ پشتیبان جای امن نگه دارید و در گیت commit نکنید."
echo "اگر این کلید گم شود، کاربران باید یک‌بار برنامه را حذف و دوباره نصب کنند."
