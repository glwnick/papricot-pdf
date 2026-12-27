# Privacy policy

The privacy policy for Papricot's page on gn33.eu (`https://gn33.eu/papricot/privacy.html`), which the Play Console and the app's About screen link to.
The app is published by a private person under the name GN33, so the policy is written in the publisher's own voice, and the publisher is the one responsible for it (the GDPR's data controller).
It has not been reviewed by a lawyer.
The page itself is `public/papricot/privacy.html` in the `gn33-site` repository; change both together, and the date at the top of both.
`scripts/check-store-listing.py` checks that this text and the About screen's privacy statement do not drift apart on the essentials.
Keep it true: if the app ever adds anything that sends data or asks for a permission, update this page and the Data safety answers in `docs/STORE.md` first.
It describes what the app does today; a feature that stores more on the device is added here in the version that brings it.
Everything below the line is the page itself.

---

# Papricot PDF - Privacy Policy

Last updated: 27 December 2026

## Who is responsible

Papricot PDF ("the app") is made and published by Nicu Glavan, an independent developer, under the name GN33.
I am responsible for the app and for this policy.
If you have any question about it, write to me at contact.gn33@gmail.com.

## In short

The app collects no personal data.
It has no ads, no analytics, no accounts and no payments, and it has no permission to use the internet, so it cannot send anything anywhere.
Your documents stay where they are, and what the app remembers about them stays on your device, where I never see it.

## Your documents

The app opens only the files you choose: in Android's file picker, from another app that sends or opens a file with it, or from your list of recent files.
It reads the file where it is and keeps no copy of it, other than those described here.
When another app hands it a file it can only stream, the app keeps a temporary copy in its own private storage while the document is open and deletes it when you leave.
Documents are read in a separate, isolated part of the app that has no access to anything but the file it is given.

The app changes a file only when you save.
It first writes the new version in its own private storage and checks it, then writes it into your file, or into a new file you choose with "Save a copy", and deletes its own.
Merging, splitting, compressing, protecting and turning pages into pictures work the same way: the app reads the files you pick, prepares the result in its own private storage, and writes it only where you say.
A picture you pick for a stamp is read once, through Android's picker, and kept in memory until you leave the document; once you place it, it is part of your document.
Of pictures you turn into pages the app writes only the picture itself, without the place, time or camera noted in the file.
When you share pages as pictures with another app, those pictures stay in the app's private storage for about a day, so that the other app has time to read them, and are then deleted the next time you start the app or share.

What you redact or remove as hidden data is gone from the file once you save it, but not from other copies you have, the original included if you saved a copy.
Marking something for redaction does not take it out yet, and the app says so before you save, print or share.

If a document has a password, you type it in the app, which uses it only to open that document and keeps it in memory until you close it.
The same holds for a password you protect a document with: it goes into the document you save, as the PDF standard describes, and nowhere else.
If you lose it, nobody can recover it, the publisher included.
It is never saved.

A form can hold small programs that calculate its fields.
They run only while you fill it in, in the same isolated part of the app, and cannot reach anything but the form.

## Your signatures and certificates

A signature you save (drawn, typed or made from a picture you pick) is kept encrypted in the app's own private storage, with a key that Android keeps and gives to nobody.
If you turn on "Lock signatures", Android lets the app use that key only after you confirm it is you, with your fingerprint, face or screen lock.
Android does this check itself: the app never sees your fingerprint, face or PIN, only whether the check passed.

To sign digitally you can add a certificate from a file, make one in the app, or use one already in Android.
The private key of one from a file or made in the app is kept by Android's key store, which never gives it out again, not even to the app.
The file's password is used once, to open it, and is never saved.
One already in Android stays there; the app keeps only the name Android gives it.
If you choose to trust someone's certificate, the app keeps that certificate, which holds their name and whatever else they had put in it.

A document you sign holds your signature, and when you sign it digitally also your certificate, the time, and the reason and place if you give them.
Whoever you give the document to can read them.

Checking a digital signature happens on your device: the app asks nobody, so it cannot know whether whoever issued a certificate has withdrawn it, and it says so.

## What the app keeps on your device

So that you can find your way back to your documents, the app saves a few things in its own private storage:

- your settings, such as the theme, reading colors, how pages are laid out, and the colors and sizes of your annotating tools;
- your recent files: each file's name, where it is, when you last opened it, a small picture of its first page, whether you marked it as a favorite, the page and zoom where you left it, and your bookmarks in it;
- the permission Android gives the app to open those files again, and to save into them where you allowed it;
- the changes you made to a document and have not saved yet, including what you typed into notes, text boxes and form fields (but never into a form's password field) and the pages you inserted, so that they are not lost if the app stops; they are deleted when you save or discard them, or when the file leaves your recent files;
- the signatures you save, and the certificates you add or choose to trust (see above);
- the fonts you add for writing on pages: a cleaned copy of each, which you can remove in the app;
- crash reports, if the app ever crashes (see below).

You can turn the history off, or use incognito mode, in which the app remembers nothing new about the files you open and keeps no unsaved changes.
You can remove one file from the list, clear the whole list, or delete all of the app's data in Settings.
Uninstalling the app, or clearing its data in your phone's settings, also deletes all of it.

## Crash reports

If the app crashes, it writes a report on your device: the app and Android versions, the device model, the time and the technical details of the error.
It holds no content of your documents, though an error's details can name a file.
The report stays on your device; you can read it in Settings, under Crash reports, and delete it there.
It leaves your device only if you choose to share it, through Android's share menu, with an app and a person you pick.

## Android's backup

Nothing the app keeps is copied to your Google account by Android's cloud backup.
When you move to a new device with a cable or directly from your old one, Android carries over your settings, and nothing else: your recent files, places, bookmarks, signatures, certificates and fonts stay behind.

## Things other apps do

Some features hand something to another app on your device, only when you ask for it:

- A link in a document opens only after the app shows you its full address and you confirm; your browser or another app then opens it.
- Text you select can be copied to the clipboard, shared with an app you pick, or sent to an app that offers to process it, such as a dictionary or a translator.
- Signing with a certificate kept in Android asks Android, which shows you its list and signs with the one you choose.
- Printing sends the document to the print service you choose.
- Pages you share as pictures go to the app you pick.
- A file you open from a cloud storage app is fetched by that app.

What those apps do with it is covered by their own privacy policies.

## Your keyboard

When you type a document password, and everywhere in the app while incognito mode is on, the app asks your keyboard not to learn from what you type.

## What the app does not do

- It has no permission to use the internet, so it cannot send or receive anything.
- It does not show ads and contains no advertising, analytics or tracking code.
- It does not use crash-reporting services; crash reports stay on your device as described above.
- It does not ask for an account, an email address or any other contact details.
- It sells nothing: there are no payments, subscriptions or in-app purchases.
- It asks for no permission to your files, photos, contacts, location, camera or microphone: it sees only the files and pictures you pick.

## This website

This website sets no cookies, has no analytics or tracking, and loads nothing from other sites.
Like any web server, the company that hosts it keeps short-lived technical logs of requests (such as the IP address, the time and the page asked for) to keep the service running and secure.
I do not use these logs to identify anyone.

## Google Play

When you download the app from Google Play, Google processes data under its own [privacy policy](https://policies.google.com/privacy).
Google gives me statistics about the app, such as how many people installed it.
If you allowed your phone to share usage and diagnostics data with Google, Google may also give me reports of crashes and freezes, which include technical details such as the device model and Android version.
These reports do not include your name, your contact details or your documents, and I use them only to fix problems in the app.

## Children

The app is not aimed at children, and it collects no personal data from anyone, including children.

## Your rights

Under data protection laws such as the EU's General Data Protection Regulation (GDPR), you have the right to ask what personal data I hold about you, and to have it corrected or deleted.
Through the app I hold no personal data about you, as everything stays on your device.
If you email me, I use your email address and your message only to answer you, and delete them when the conversation is over.
You can also complain to the data protection authority in your country.

## Changes to this policy

If the app changes in a way that affects your privacy, I will update this page before that version of the app is released, and change the date at the top.

## Contact

Nicu Glavan
contact.gn33@gmail.com
