# MyPhoneLink

MyPhoneLink links Windows 11 PCs and Android 11 or later phones on the same local Wi-Fi network. Windows Setup installs MyPhoneLink for the current user and adds it to the Start menu. The desktop app displays its interface in an embedded WebView2 window. The Android app runs from a signed APK.

## Install and pair

1. Close any earlier MyPhoneLink window and run `MyPhoneLink-Windows-Setup.exe`. Setup selects x64 or Arm64 for your PC and installs Microsoft Edge WebView2 Runtime if needed. Open **MyPhoneLink** from the Start menu. If Windows Firewall prompts you, allow it on your private network.
2. Install the matching `MyPhoneLink-Android.apk` on the phone. Update both devices to use the new Windows controls. Android may request permission for the app you use to open the APK, such as Files.
3. In Windows MyPhoneLink, choose **Add device**, then choose the PC's Wi-Fi address if the list contains more than one. In Android MyPhoneLink, tap **Link a PC** to open the built-in scanner. Allow camera access when prompted and scan the QR code from inside MyPhoneLink. **Paste pairing code** is also available.
4. Keep MyPhoneLink open on both devices for transfers. Pair each phone and PC combination you want to use. Use the Windows device selector to choose a phone. On Android, the linked PC list shows active connections and has controls for pausing or forgetting them.

The pairing code expires after five minutes and can link one phone. Pair again if a PC's local Wi-Fi address changes. MyPhoneLink uses private IPv4 addresses and TCP port 47821. The two devices must be able to reach each other on the network. If linking times out, choose your Wi-Fi adapter’s address in **Add device** and check the Windows Firewall permission on private networks.

## Use MyPhoneLink

| Windows view | What you can do |
| --- | --- |
| Files | Open **Phone storage** to browse shared folders, download files, rename files, or delete files. On Android, enable **Shared storage access** once under **Files & folders**. Android system and private app areas are protected. You can also drop files on Windows and choose a granted destination folder, or use **Shared files** to download documents shared through Android’s picker. |
| Gallery | Choose Photos, Videos, or Photos and videos, with filters for JPG and indexed RAW photos. Items are grouped by year and month from newest to oldest. Select any number of items across pages to save to Windows Pictures or delete from the phone. For gallery deletion, enable **Shared storage access** or choose **Allow a phone folder** on Android and select **Internal shared storage → Pictures** or another media folder. Shared app media such as WhatsApp downloads is supported when it is locally indexed on the phone. |
| Apps | Export user-installed launcher apps as APKs or MyPhoneLink APKS archives, or send a package to Android for installation. Use **Allow app installs** on Android and complete each install prompt there. Exports contain app packages only. Split packages are exported for the source phone’s configuration and may be incompatible with a different phone. |
| Messages | Read SMS, send a new SMS by typing a phone number or choosing a saved contact, or reply to a message from Windows. Grant SMS access on Android and select a default SIM for SMS. |
| Calls | Read incoming, outgoing, and missed calls after granting call history access. Use **Call** to place a call on the phone. |
| Contacts | View each Android contact as a single entry with its phone numbers, email addresses, addresses, and other details. Edit writable fields, add phone numbers, email addresses or addresses, or choose **Call** or **SMS** beside a number. Grant Contacts access on Android. |

Android saves incoming photos and videos to **DCIM** by default and other files to **Download**. Windows uses the account's configured **Pictures** folder for photos and videos and **Downloads** for other files, including app exports. MyPhoneLink adds a numeric suffix when a Windows filename is already taken. Each file can be up to 32 GiB.

Gallery and file deletions, file renames, and contact edits are confirmed in the Windows app. Android’s permission grants are requested separately from those actions.

Reading or sending SMS and reading call history use restricted Android permissions. Availability depends on how the APK was installed and on phone policy. If the phone refuses a permission, the affected operation reports that access is unavailable. Carrier SMS is supported. The app does not access RCS conversations, MMS attachments, or messages from other apps.

MyPhoneLink authenticates the PC using the certificate fingerprint embedded in its pairing code. After pairing, each phone receives a separate access token. File contents, SMS, contacts and call history travel directly over the local network. The connection stays inside your devices and uses TLS. Keep the pairing code private and link PCs you trust. Android folder and file grants can be revoked under **Manage shared files and folders**.

## Windows signing

Windows Setup and the app executable carry a SHA-256 Authenticode signature from **MyPhoneLink Desktop Test**, a self-signed test publisher. Windows does not trust this publisher automatically. The accompanying `MyPhoneLink-Windows-Test-Publisher.cer` is the public certificate used to verify the Setup file and the app executable. On a test PC, follow your organization's certificate policy for trusting test publishers. Production distribution requires rebuilding with your trusted code-signing certificate or a Windows signing service.

The Android APK keeps its existing package ID and signing key so it can update an earlier Relay Phone Link installation. New builds must use the existing signing key to install as an update.

## Build from source

- Windows Setup can be built on Linux with Go 1.24 or later, OpenSSL 3.5 or later for a test certificate, `osslsigncode`, and NSIS 3.11 or later with an amd64 Unicode target. Download the official [Microsoft Evergreen WebView2 Runtime Bootstrapper](https://go.microsoft.com/fwlink/p/?LinkId=2124703), set `WEBVIEW2_SETUP` to its path, and run `scripts/build-windows.sh` to build and sign both app architectures and the combined Setup file. Pass a single architecture to build its app executable in `build/windows`. For publisher signing, set `RELAY_WINDOWS_CERT` and `RELAY_WINDOWS_KEY`, and optionally `RELAY_WINDOWS_TIMESTAMP_URL`. For a managed signing service, sign the generated unsigned executables with that service.
- Android build on Linux needs JDK 17 or later, Android SDK Platform 35, Android Build Tools 35.0.0, `zip`, `unzip`, OpenSSL, and the ZXing core 3.5.3 JAR. Set `ANDROID_HOME` and `ZXING_JAR`, then run `scripts/build-android.sh`. Set `RELAY_ANDROID_KEYSTORE`, `RELAY_ANDROID_KEY_ALIAS`, and `RELAY_ANDROID_KEY_PASS` to use an existing signing key. The password parameter takes an apksigner password source such as `env:ANDROID_SIGN_PASSWORD`.
- Run `go test -race ./pc` for the desktop protocol tests. On Linux you can run `go run ./pc -no-browser` to test the desktop UI at the printed loopback address.

Test signing creates keys in the ignored `.keys` directory. Keep these signing keys private and preserve the Android key for future builds you want to install as updates. Signed outputs are written to `dist`.
