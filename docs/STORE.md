# Store listing

The text and the answers for Papricot's page on Google Play, the app's only channel (`PLAN.md` section 10).
Read them again before they go into the Play Console.
Rules: the title stays within 30 characters, the short description within 80 and the full description within 4,000 (Google Play's limits); no other product or brand is named, apart from Android itself; nothing is promised that the app does not do in the version uploaded.
`scripts/check-store-listing.py` (part of `scripts/check-all.sh`) checks the lengths, the brands and the pictures.
The pictures are in `store/`: `icon_512.png`, `feature_graphic.png` (drawn by `scripts/store-art.sh`), and the screenshots in `store/screenshots/phone/` and `store/screenshots/tablet/` (taken by `scripts/store-shots.sh`), in the order of the captions below.

Papricot is a reader in its first versions; editing comes with Phase 2 and later (`PLAN.md` section 15).
Until then the title and texts say "reader" only: a store listing that promises editing the app cannot do breaks Google Play's metadata policy.
When annotations ship, the title can become "Papricot: PDF Reader & Editor" (29 characters).

## English

**Title:** Papricot: Private PDF Reader

**Short description:** A fast PDF reader that collects nothing. No ads, no account, no internet access.

**Full description:**

Papricot is a PDF reader that keeps your documents to yourself.
It has no permission to use the internet, so nothing you read can leave your device through it.
No ads, no account, no tracking, no payments and no limits: every feature is free for everyone.

It is built to be fast: documents open in a moment, pages stay sharp at any zoom, and scrolling through a thousand pages stays smooth.

Reading
- Scroll continuously, turn single pages, or see two pages side by side, with right-to-left page order for books that need it.
- Double tap to zoom into the column or paragraph under your finger.
- See the page you are on and how many there are beside the scroll bar, and jump to any page with its previews, or by page number and page label.
- Page thumbnails, the table of contents, and links that jump within the document, with a way back.
- Search the whole document as you type, with match case and whole words.
- Select text to copy it, share it, or look it up in a dictionary or translator app you have.
- Night mode that keeps photos in their true colors, sepia, and your own paper and ink colors.
- Bookmarks, and every document reopens where you left it.
- Document properties, and printing through your device's print services.
- Turn pages with the volume keys, keep the screen on, and lock the orientation while reading.

Your documents, your business
- Opens the files you pick, anywhere Android can reach them: your device, a memory card, or a cloud storage app you use.
- Opens password-protected PDFs; the password is never saved.
- Repairs damaged files where it can, and tells you when it did.
- Incognito mode remembers nothing about the files you open.
- Hide the app's content from screenshots and the recent apps screen.
- Nothing goes into cloud backups, crash reports stay on your device unless you share one, and one tap deletes everything the app keeps.
- Every document is read in an isolated part of the app that can reach nothing else, so a harmful file has nowhere to go.

Built for everyone
- Screen readers read the pages, in the right order when the document is tagged.
- Works with a keyboard, with large text, and on phones, tablets and foldables.
- A light and a dark theme, with colors from your wallpaper on Android 12 and newer.

Papricot is free and open source software under the GNU Affero General Public License, version 3 or later; its source code is linked from the About screen.
It needs Android 9 or newer.

**Screenshot captions:**

1. Your documents, on your device alone
2. Sharp pages, smooth scrolling
3. Find any word in seconds
4. Jump anywhere with the table of contents
5. Night mode keeps photos true
6. Private by design, with incognito mode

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
- **Tags:** "PDF reader" and "Document viewer", or the nearest the console offers; none that suggests editing, scanning or cloud storage until the app does it.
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
- **Content rating:** category "All other app types" (a document reader); no violence, sexual content, language, controlled substances or gambling; users do not interact or exchange content with each other; no sharing of location; no purchases; no unrestricted internet access (the app has none).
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
- **Sensitive permissions:** none to declare. The app asks for no runtime permission at all; it reaches files only through Android's file picker and the apps that send it a file.
- **Foreground services, exact alarms, accessibility services, VPN, all-files access, package visibility:** none used.

### Account and policy

- **Trader status (EU Digital Services Act):** non-trader, while the app is free, has no ads, earns nothing and is not part of a business. Donations or a business registration may change that; check the console's guidance then.
- **Export compliance:** the app uses only the encryption built into the PDF format and Android (reading encrypted PDFs); it is open source and publicly available, which usually qualifies for the publicly available exemption. Confirm for the publisher's country when the console asks.
- **Source code:** the app is AGPL; the repository must be public (or the source otherwise offered) by the time the first build reaches anyone outside the publisher's own testing, as the About screen links to it.
- **Trademark:** "PDF" is used descriptively only; a TMview search for "Papricot" (classes 9 and 42) is due before the listing goes public.
