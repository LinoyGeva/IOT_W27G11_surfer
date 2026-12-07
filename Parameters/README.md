# Parameter catalog

Implemented session UI configuration is passed as Gradle project properties to
`raspberry_pi_hub/gradlew` (for example `-PspeedUnit=knots`). Changes require rebuild
and reinstall. No user-facing settings screen is implemented. `HudAppearanceConfig`
also accepts color and brightness together for the future settings UI.

| Parameter | Default | Accepted values / behavior | Source |
| --- | --- | --- | --- |
| `simulatorEnabled` | `true` | `true`, `false`; synthetic metrics on both displays. The PU **Mock data** switch can override it in memory. Off means no mock ticks and unavailable values. No simulation banner is rendered. | `raspberry_pi_hub/build.gradle.kts` → `BuildConfig.SIMULATOR_ENABLED` |
| `speedUnit` | `km/h` | `km/h` or `knots`, displayed as `km/h` or `kts`. One internal speed in m/s; multiply by 3.6 or 3600/1852 for display. | `raspberry_pi_hub/build.gradle.kts` → `BuildConfig.SPEED_UNIT`; `main/SessionController.kt` |
| `hudColor` | `#FFBF00` (amber) | Opaque `#RRGGBB` color for metric numbers, labels and icons on both displays. Session and battery status retain their own colors. | `raspberry_pi_hub/build.gradle.kts` → `BuildConfig.HUD_COLOR`; `maverick/HudAppearanceConfig.kt` |
| `hudBrightness` | `200` | Integer 1–255, applied through the glasses SDK when ready, including reconnects. PU preview reflects color; brightness must be judged on the glasses. | `raspberry_pi_hub/build.gradle.kts` → `BuildConfig.HUD_BRIGHTNESS`; `maverick/MaverickDisplay.kt` |

For example, `-PhudColor='#FFBF00' -PhudBrightness=200` selects the default appearance.

The simulator emits a UI sample every 1,000 ms while an active session is foregrounded.
The flag controls synthetic input and never disables the physical
glasses connection or HUD rendering. Mock values are displayed on glasses and PU together.
Sailing heel and trim oscillate across zero over a 12-second period; their
amplitudes are 17 and 5.5 degrees. Synthetic provenance remains explicit in source
code, accessibility descriptions, mock controls and test evidence, without a HUD banner.
End confirmation expires after 8,000 ms. These constants live in
`main/SessionActivity.kt` and `SessionController.END_CONFIRMATION_MILLIS` and require
a rebuild to change. See the [hub guide](../raspberry_pi_hub/README.md) for controls
and verification.

Other configuration remains pending:

| Area | Parameters to document |
| --- | --- |
| Devices | Rider/device assignment, connection timeout and reconnect policy |
| Telemetry | Expected intervals, stale thresholds and display units |
| HUD | Update rate |
| Storage and sync | Queue capacity, retention, upload interval and public endpoint |
| Motion | Calibration, sampling rate and analysis window |

For each parameter, record its name, purpose, value/default, units, source location and whether a change requires restart or rebuild. Secrets are documented separately through the component templates.
