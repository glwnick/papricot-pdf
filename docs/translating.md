# Translating Papricot

The app is in English today.
Its screens are laid out for every language, right-to-left ones included, and all its texts are in resource files, so a translation needs no code.

## Where the texts are

Each module has its own `src/main/res/values/strings.xml`: `app`, `core/ui`, and `home`, `organize`, `settings`, `sign`, `tools` and `viewer` under `feature`.
A translation is the same file in a folder named after the language, next to `values`: `values-ro` for Romanian, `values-pt-rBR` for Brazilian Portuguese.

A language is added whole.
The build fails on a text that is missing in one language, as a screen half in English helps nobody.

Store texts are separate, in [STORE.md](STORE.md).

## How to write

- Say it as plainly as the English does: short sentences, no jargon, and the reader is addressed directly.
  [design.md](design.md) has the rules for writing.
- Keep what is in a placeholder, such as `%1$s` or `%1$d`; the order may change, the number in it may not.
- `<plurals>` need every form your language has (`one`, `few`, `many`, `other`); Android's lint says which are missing.
- "…" at the end of a menu entry means that a question follows; keep it.
- Names of things in PDF are those people know from other readers in your language: annotation, form field, digital signature.
- Papricot PDF is a name and stays as it is.
- Never write that something is safer or more private than the English says.

## Trying it

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell cmd locale set-app-locales eu.gn33.papricot --locales ro
```

The last line, for Android 13 and later, shows the app in one language without changing the device's.
Look at every screen with the largest text size too, where long words show first.

Before a pull request, run `./gradlew lintDebug detekt`, and tell us in it whether a native speaker read the texts.
