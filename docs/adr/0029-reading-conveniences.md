# ADR 0029: Reading conveniences

Status: accepted, 2026-12-08 (Phase 1 item 23).

## Context

Phase 1 item 23 asks for three conveniences while reading: the volume keys turn pages (a setting), the screen stays on (a setting), and the screen's orientation can be locked.
All three act on the activity or its window, not on the document, and must end as soon as the reader leaves the document.
Android sends key events to the window that has focus, and the volume keys go to the system's volume when no app uses them.
From Android 16 (API 36), large screens (smallest width 600 dp or more) ignore the orientation an app asks for.

## Decision

### Settings

- **Three fields in the settings** (`settings.proto`): `volume_keys_turn_pages`, `keep_screen_on` and `orientation_lock`, all off by default, as zero values are (ADR 0012).
  `ReadingOptions` in `:core:settings` holds them, with `ReadingOptionsStore` as the viewer's way to read and keep them, as `ReadingColorsStore` is for reading modes (ADR 0025).
  A change is a function of the options kept, applied inside the store's own update, so switches turned one after the other all stay on even when the first is not saved yet.
  An orientation lock written by a newer version that this one does not know reads as no lock.
- **`ReadingOptionsViewModel`** belongs to the activity, like the viewer's other view models, and starts reading the settings when the activity is created, so the options apply from the first frame of a document.
- **One sheet, "Reading options…"**, in the viewer's menu after "Reading mode…", with a switch for each option.
  The lock's switch locks the orientation the reader sees at that moment, and says which ("Stays in portrait while reading"); turning the device over (180 degrees) locks the reverse orientation, so the screen does not turn upside down.
  The lock's switch is missing where Android would ignore it: large screens from Android 16, and a window that shares the screen (split screen, a freeform window), whose shape is not how the device is held.
  A lock kept from elsewhere (a foldable locked while folded, then opened) still shows there, so it can be turned off, and says it holds only "where Android allows it".

### While a document is shown

- **`WhileReading`**, composed with the document's canvas, applies the options and takes them back when it leaves composition: closing the document, an error screen, or leaving the viewer.
- **Volume keys**: `MainActivity.onKeyDown` and `onKeyUp` offer `VolumeKeys` the keys nothing on screen used, before the window changes the volume with them.
  Nothing in the viewer uses the volume keys, so they turn pages whatever has focus (the canvas, a bar's button, the search field).
  `dispatchKeyEvent`, which would see every key first, is restricted to AndroidX itself in `ComponentActivity`, and lint rejects overriding it.
  Dialogs, sheets and menus are windows of their own, so there the keys change the volume, as the reader expects while a sheet covers the page.
  Volume down goes forward and volume up back, a screen at a time as Page Down and Page Up do (ADR 0014), and hides the bars like any reading gesture; holding a key repeats.
  Both the key down and the key up are used, so the system shows no volume panel and keeps the volume.
- **Screen on**: `View.keepScreenOn` on the viewer's view, the window flag Android removes by itself when the view leaves the screen; no wake lock and no permission.
- **Orientation lock**: `Activity.requestedOrientation`, set back to unspecified when the document leaves, except during a configuration change, where the new activity sets it again.
  `MainActivity` handles no configuration changes itself, so a document opened with a lock the device is not in turns the screen once and opens again where it was.

## Consequences

- The volume keys work in the viewer only, and only while the reader wants them to; elsewhere in the app and on top of the viewer they change the volume.
- A reader who locks the orientation and then opens the app turned the other way sees the screen turn back once the document shows.
- On large screens from Android 16 and in split screen the orientation cannot be locked; the system's own rotation lock still can.

## Tests

- JVM: `SettingsRepositoryTest` (the options are stored apart from the other settings, an unknown lock reads as none), `ReadingOptionsViewModelTest` (defaults, choosing, a failing store), `ScreenOrientationTest` (which lock for each orientation and rotation, where locking is possible).
- Device, `:feature:viewer`: `ReadingOptionsTest` chooses each option in the sheet and checks it takes at once (the window kept on, the orientation asked for), sends volume keys as the activity does (pages turn only with the option on, other keys are left alone, nothing once the viewer is gone), and checks the screen is let go when the document leaves.
- Device, `:app`: `ReadingOptionsEndToEndTest` presses the device's volume keys (through the instrumentation, as the buttons do) on a document opened from another app, and checks that pages turn and no volume changes, and that the real activity keeps the screen on while a document is shown and lets it go back on the start screen.

## Alternatives considered

- **`onKeyDown` on the canvas or a key handler in Compose**: only the focused view gets keys, so the volume keys would stop turning pages whenever a bar's button or the search field has focus.
- **A wake lock**: needs a permission and survives the screen; the window flag does exactly what is wanted.
- **A rotation lock button in the bar**, as some readers have: the system already has one in its quick settings; a setting that locks the orientation of reading only is what the system lacks, and it keeps the bar small.
- **Locking to a fixed portrait or landscape chosen from a list**: the reader would have to know which is which; locking what they see is one switch.
