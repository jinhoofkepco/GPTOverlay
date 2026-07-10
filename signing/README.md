# Debug signing key

`gptoverlay-debug.keystore` is intentionally shared so debug APKs built on
different development machines keep the same Android application signature.
This allows an APK built elsewhere to update the installed debug app without
clearing app data, including the ChatGPT WebView cookie store.

- Alias: `androiddebugkey`
- Store password: `android`
- Key password: `android`
- Certificate SHA-256: `D5:11:ED:CA:8B:CC:95:5E:68:7D:F7:5A:51:E4:C7:41:F7:63:6A:61:22:38:E5:08:D2:09:B0:FC:1F:16:29:83`

This key is public and insecure by design. Never use it to sign a release or
an APK that contains production credentials. Do not replace or regenerate it;
doing so would break update compatibility with existing debug installations.
