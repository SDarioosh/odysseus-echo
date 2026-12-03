# Odysseus look

The app looks like the rest of Odysseus: the web app's colours (dark and light theme, following
the `dark_mode` setting), the Fira Code font and small corners. The Odysseus sailboat is the
launcher icon, the splash, the notification icon and the connection-screen logo. The app's name is
"Odysseus Echo", and it is what the app's own text says: the notification and its channel, the
welcome dialog, the update dialogs and the UUID warning.

The names Home Assistant sees stay upstream's on purpose: the Wyoming satellite and its info
(`VACA <uuid>`), the Bluetooth proxy (`VACA <uuid> BT Proxy`) and the camera's RTSP realm. Changing
them would rename the devices in Home Assistant or make it add them again, so that is the
owner's call.

## Files

- `odysseus/OdysseusTheme.kt`: colours, type and shapes; used by `AppTheme`.
- `res/values/odysseus_colors.xml`; `res/drawable/odysseus_*.xml` (logo, launcher layers,
  notification; the `odysseus_mdi_*` weather icons belong to the clock, [home-screen.md](home-screen.md));
  `res/font/fira_code_*.ttf` (Fira Code 6.2, OFL-1.1, licence in `assets/licenses/FiraCode-OFL.txt`).
- Hooks: `ui/theme/Theme.kt`, `ui/layouts/ConnectLayout.kt` (the logo), `SettingsLayout.kt`,
  `ConfigurationLayout.kt` (section colours), `CustomFilesLayout.kt`, `ui/components/SettingsTiles.kt`,
  `service/ForegroundService.kt` (notification icon and title), `VACAApplication.kt` (notification
  channel name), `MainActivity.kt` (welcome dialog), `ui/VAViewModel.kt` (update dialogs),
  `ui/components/UUIDEditDialog.kt` (UUID warning), `res/values/themes.xml`,
  `res/values-v29/themes.xml`, `res/values/strings.xml` (the name, notification strings), `res/mipmap-*`.
- Removed: upstream's `main_logo.png`, `splash_image.png` and launcher layers.
