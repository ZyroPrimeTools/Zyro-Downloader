# Zyro Downloader 1.4.1

- Redesigned only the home link/download panel: compact premium input row, clear action, prominent Download CTA and a concise background-download hint. Existing Zyro visual identity and surrounding layout are preserved.
- Added Background performance settings with a Continue in background toggle and an Android system hand-off to request Unrestricted battery usage (user approval is required by Android).
- Kept background downloads enabled by default; leaving/minimizing the app does not pause active downloads unless the user disables the setting.
- Added a preflight free-storage check when the platform exposes an estimated format size; no arbitrary 100 GB file-size cap is imposed.
- Updated storage reporting to use the volume where platform temporary downloads are staged.
