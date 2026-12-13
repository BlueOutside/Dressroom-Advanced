# Localization (Crowdin)

Contribute translations through the [Dressroom Advanced Crowdin project](https://crowdin.com/project/dressroom). Translators can work there without configuring GitHub or building the module. Read the contributor guidelines below before translating.

Dressroom Advanced uses standard Android string resources compiled with `aapt2` and loaded across hooked host processes (`com.samsung.android.app.dressroom`, `com.android.systemui`, `com.samsung.android.app.aodservice`, and `com.samsung.android.app.clockpack`) through [`ModuleStrings.java`](../app/src/main/java/dev/denver/dressroomadvanced/ModuleStrings.java).

## Source and translation files

- **Source strings (English):** [`app/src/main/res/values/strings.xml`](../app/src/main/res/values/strings.xml)
- **Crowdin config:** [`crowdin.yml`](../crowdin.yml)
- **Translated overlays:** `app/src/main/res/values-<android_code>/strings.xml` (managed by Crowdin PRs)

## Runtime language and layout

The editor's **Advanced -> More -> App language** page offers **System default**, English,
and only languages with actual string resources packaged in that APK. Android persists the choice
as the module's per-app language, including when it is changed from Android Settings. It applies
to module activities and module strings in Samsung's editor and lockscreen. Samsung's own controls
keep their existing language. Reopen Advanced after changing the module language.

Both `build-local.ps1` and Gradle generate `xml/module_locales.xml` from the checked-in
`values-*/strings.xml` overlays using `scripts/check-translations.py --write-locale-config`.
Crowdin exports become available automatically on the next build. Empty files and non-locale
qualifiers such as `values-night` do not add picker entries. Legacy Android codes (`iw`, `in`, `ji`)
are advertised using their modern BCP 47 equivalents. Region and script qualifiers are retained.
Do not add language names or English copies merely to populate the picker.

The repository includes Spanish, French, Brazilian Portuguese and Simplified Chinese overlays.
Partial overlays are supported: Android falls back to the English source for missing keys.
No Crowdin credentials or downloads are needed at runtime.

`ModuleStrings` creates a module configuration context without changing shared host resources.
Its cache includes the full host configuration (locale list, RTL, font scale, density and night mode),
with the selected module locale layered on top. Formatted strings and plurals use that resolved locale.
Host processes read the module preference asynchronously and cache it in memory. An observer handles
language-picker changes, and a 30-second background refresh catches Android Settings changes. Until the first
read completes, a cold host follows its native locale; the editor warms the cache when its activity opens.
Preference or provider failures keep the last known choice and preserve native-locale fallback.

Studio preference rows, chips, tabs and bottom actions wrap and grow for translated text and larger
system fonts. Test new translations at increased font scale and in narrow/folded layouts. Also check
an RTL language: navigation, reading order, switches and trailing summaries should follow layout direction.

## Maintainer setup (GitHub Integration)

These are integration settings for maintainers; contributors should use the existing project linked above.

1. Use **English** as the project's source language.
2. In your Crowdin project, open **Integrations** -> **GitHub** -> **Set Up Integration**.
3. Select **Source and translation files mode**.
4. Choose the repository `BlueOutside/Dressroom-Advanced`, select the `dev` branch, and keep the configuration file path as `crowdin.yml`.
5. Keep the default service branch (`l10n_dev`) so Crowdin opens pull requests against `dev` automatically as translations are added or approved. (`crowdin.yml` sets `append_commit_message: false` so GitHub Actions validates every Crowdin PR instead of skipping CI.)
6. In Crowdin **Settings -> Export**, enable **Skip untranslated strings** and disable **Skip untranslated files**. This exports available translations without copying untranslated English strings. **Skip untranslated files** excludes an entire file until it is 100% translated, even when **Skip untranslated strings** is enabled, so it prevents partial language overlays from reaching GitHub.
7. Choose your target languages in Crowdin **Settings -> Languages** (do not add English as a target language since `values/strings.xml` is already the English default). `crowdin.yml` maps single-region languages to clean Android folders (`values-fr`, `values-de`, `values-es`, `values-nb`, `values-sr`, etc.) while keeping regional variants like `values-pt-rBR`, `values-pt-rPT`, `values-zh-rCN`, and `values-zh-rTW`.

## Guidelines for contributors and translators

- Always keep positional placeholders intact (`%1$s`, `%2$d`, etc.). You may reorder them to fit natural grammar in your language.
- Escape apostrophes as `\'` (Crowdin handles Android XML escaping automatically on export).
- Do not translate OpenType axis tags (`HEGT`, `HGHT`), literal telemetry template tokens (`{bat}`, `{temp}`, `{ram}`), or brand names like **Dressroom Advanced**, **Now Bar**, **One UI**, and **LSPosed**.
- Keep pill badges and compact tab labels short so they fit cleanly in Samsung's lockscreen editor and Now Bar pills.

## Validation

Every pull request (including Crowdin `l10n_dev` PRs) runs:

```powershell
python scripts/check-translations.py --self-test
python scripts/check-translations.py
```

This checks XML validity, Android apostrophe/quote escaping, duplicate resource keys, placeholder parity between English and every locale overlay, and Java/Manifest `R.string.*` / `R.plurals.*` references before `aapt2` builds the APK.

For a release, verify System default and explicit English independently; then import a real Crowdin
overlay and check that its native language name appears. Verify missing keys still use English,
reopen App language to check persistence, and reopen Advanced in Dressroom to check the same choice there.
Changing font scale, density or night mode must rebuild the module resource configuration as well.
