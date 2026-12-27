# Store listing

The text and the answers for Papricot's page on Google Play, the app's only channel (`PLAN.md` section 10).
Read them again before they go into the Play Console.
Rules: the title stays within 30 characters, the short description within 80 and the full description within 4,000 (Google Play's limits); no other product or brand is named, apart from Android itself; nothing is promised that the app does not do in the version uploaded.
`scripts/check-store-listing.py` (part of `scripts/check-all.sh`) checks the lengths, the brands and the pictures.
The pictures are in `store/`: `icon_512.png`, `feature_graphic.png` (drawn by `scripts/store-art.sh`), and the screenshots in `store/screenshots/phone/` and `store/screenshots/tablet/` (taken by `scripts/store-shots.sh`), in the order of the captions below.

The texts are those of 1.0: reading, annotating, forms and signing, organizing pages, and tools for whole documents.
Scanning, text recognition and the rest of `PLAN.md` section 15 are named only in the version that brings them: a store listing that promises what the app cannot do breaks Google Play's metadata policy.

## English

**Title:** Papricot PDF: Reader & Editor

**Short description:** Read, edit, sign, merge and redact PDFs privately. No ads, no internet access.

**Full description:**

Papricot is a PDF reader and editor that keeps your documents to yourself.
It has no permission to use the internet, so nothing you read or write can leave your device through it.
No ads, no account, no tracking, no payments and no limits: every feature is free for everyone.

It is built to be fast: documents open in a moment, pages stay sharp at any zoom, and a thousand pages scroll smoothly.

Reading
- Scroll continuously, turn single pages, or see two side by side, from right to left too.
- Double tap to zoom into a column or paragraph.
- Search, select and copy text, and jump by page previews, contents and links.
- Night mode that keeps photos in their true colors, sepia, and your own colors.
- Bookmarks, and every document reopens where you left it.
- Printing through your device's print services.

Annotating
- Draw with a pen or highlighter; a stylus follows your pressure and your palm is ignored.
- Highlight, underline or strike out text.
- Shapes, text boxes, notes with replies, and stamps.
- Move, resize, recolor and erase what you added, and undo every step.

Filling in and signing
- Fill in forms, with their own calculations and a check for missing fields.
- Draw, type or import your signature; saved ones are encrypted and can be locked with your fingerprint, face or screen lock.
- Sign digitally with a certificate, and check who signed a document and whether it was changed since.

Organizing pages
- Move, turn, duplicate, delete, insert and extract pages.
- Merge PDFs and pictures into one document, or split one into several.
- Turn pictures into a PDF, and pages into JPEG or PNG pictures.

Tools for whole documents
- Write text on a page, in fonts for many scripts or your own.
- Redact: text and pictures under a mark are taken out of the file, not just covered. Find words, email addresses, phone and card numbers to mark.
- Find and remove hidden data, such as the author, scripts, attached files and earlier versions.
- Set, change or remove a password, with AES-256 encryption.
- Compress a document, without any loss or as small as it gets.
- Edit its title, author and keywords, and flatten annotations and forms.

Your documents, your business
- Opens the files you pick, from your device, a memory card or a cloud storage app you use.
- Changes go into the file only when you save, once the new file is checked, or into a copy; other PDF apps show them.
- Changes not saved yet are kept if the app stops, and offered back the next time.
- Incognito mode remembers nothing about the files you open, and one tap deletes everything the app keeps.
- Nothing goes into cloud backups, and crash reports stay on your device unless you share one.
- Every document is read in an isolated part of the app that can reach nothing else, so a harmful file gets nowhere.

Built for everyone
- Screen readers read the pages, in the right order when the document is tagged.
- Works with a keyboard, with large text, and on phones, tablets and foldables.

Papricot is free and open source software under the GNU Affero General Public License, version 3 or later; its source code is linked from the About screen.
It needs Android 9 or newer.

**Screenshot captions:**

1. Your documents, on your device alone
2. Highlight, draw and add notes
3. Move, turn, merge and split pages
4. Fill in forms and sign them
5. Redact for good, not just cover up
6. Find any word in seconds
7. Night mode keeps photos true
8. Private by design, with incognito mode

## Play Console answers

What to enter in the Play Console, so the forms say what the app and its privacy policy say.
Check each against the console's own help when filling it in, as Google changes the forms often.

### Create app

- **App name:** the title above.
- **Default language:** English (United States).
- **App or game:** App.
- **Free or paid:** Free. A free app can never become paid; that matches the plan (`PLAN.md` section 12).
- **Package name:** `eu.gn33.papricot`, which the bundle carries.
- **Play App Signing:** on (the default and the only choice for new apps): Google keeps the app signing key, the publisher keeps the upload key (`docs/adr/0032-play-release.md`).

### Store settings

- **Category:** Productivity.
- **Tags:** "PDF reader", "PDF editor" and "Document viewer", or the nearest the console offers; none that suggests scanning or cloud storage until the app does it.
- **Email:** contact.gn33@gmail.com.
- **Website:** `https://gn33.eu/papricot/`.

### Main store listing

- **App icon:** `store/icon_512.png`.
- **Feature graphic:** `store/feature_graphic.png`.
- **Phone screenshots:** `store/screenshots/phone/`, in order.
- **7-inch and 10-inch tablet screenshots:** `store/screenshots/tablet/`, in order (the same pictures serve both).
- **Video:** none.

### Monetization

- **In-app products and subscriptions:** none; the app has no billing library and the Play Console's monetization setup stays empty.
- **Merchant account:** not needed.

### App content

- **Privacy policy:** `https://gn33.eu/papricot/privacy.html`.
- **Ads:** no, the app contains no ads.
- **App access:** all of it is available without special access; no login. Add the note: "No account or login. Open any PDF with the Open PDF button."
- **Content rating:** category "All other app types" (a document reader and editor); no violence, sexual content, language, controlled substances or gambling; users do not interact or exchange content with each other; no sharing of location; no purchases; no unrestricted internet access (the app has none).
  Expected result: Everyone / PEGI 3.
  It shows whatever documents the user opens, from their own storage, like a file manager; that is not user-generated content shared through the app.
- **Target audience:** 13 and over (all age groups from 13 up). Not under 13, which brings the Families policy and its extra requirements.
- **Data safety:**
  - Does the app collect or share any of the required user data types? **No.**
  - Data that never leaves the device is not collected (Google's definition), and the app cannot transmit anything: it has no internet permission, a gate of the build.
  - A crash report the user shares through Android's share sheet is sent by the user, to the app and person they choose; the app does not send it, and the developer receives it only if the user chooses to email it.
  - Android's device-to-device transfer of settings does not reach the developer or Google's cloud.
  - With "No", the console skips the questions about encryption in transit and deletion requests; the app has no account, so there is no account deletion to describe.
- **Advertising ID:** no, the app does not use it (it is not in the merged manifest: no `AD_ID` permission).
- **Government apps, financial features, health, news, COVID-19, children's apps:** no to each.
- **Sensitive permissions:** none to declare. The app asks for no runtime permission at all (`USE_BIOMETRIC`, for the optional lock of saved signatures, is granted by Android without asking and reaches no biometric data); it reaches files only through Android's file picker and the apps that send it a file.
- **Foreground services, exact alarms, accessibility services, VPN, all-files access, package visibility:** none used.

### Account and policy

- **Trader status (EU Digital Services Act):** non-trader, while the app is free, has no ads, earns nothing and is not part of a business. Donations or a business registration may change that; check the console's guidance then.
- **Export compliance:** the app uses only standard, published encryption (reading and writing encrypted PDFs, digital signatures, and Android's keystore for saved signatures and certificates); it is open source and publicly available, which usually qualifies for the publicly available exemption. Confirm for the publisher's country when the console asks.
- **Source code:** the app is AGPL; the repository must be public (or the source otherwise offered) by the time the first build reaches anyone outside the publisher's own testing, as the About screen links to it.
- **Trademark:** "PDF" is used descriptively only; a TMview search for "Papricot" (classes 9 and 42) is due before the listing goes public.
