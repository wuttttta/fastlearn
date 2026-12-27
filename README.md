# Fastlearn (Android)

[<img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="60">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/wuttttta/fastlearn)

Tap the badge on your phone to add the app to [Obtainium](https://obtainium.imranr.dev/); it then
updates itself from this repo's [releases](https://github.com/wuttttta/fastlearn/releases). You can
also install the APK by hand from the
[latest release](https://github.com/wuttttta/fastlearn/releases/latest).

A small bubble that stays on top of every app. Tap it, drag a box around the part you don't
understand, and Claude explains that part right there. The app you were using stays open underneath.

It needs Android 14 or later and your own Claude API key. It is an independent app, not made by or
connected to Anthropic's Claude app.

## Set it up (Pixel, Android 17)

### 1. Install

Tap the badge above and add the app in Obtainium, or download the APK from the latest release and
open it. If Android asks, allow your browser or Obtainium to install apps.

### 2. Turn on the bubble

1. Open **Fastlearn** and tap **Open Accessibility settings**.
2. Tap **Fastlearn bubble** and turn on **Use Fastlearn bubble**.
3. Android warns that the service can control your screen. Its warning is the same for every service
   of this kind; [what Fastlearn does with it](#privacy) is below. Tap **Allow**.

**If Android says "Restricted setting"** (it can do this for apps that don't come from a store):

1. Close the message, go back to Fastlearn and tap **Open App info**.
2. Tap the **three dots** at the top right, then **Allow restricted settings**, and confirm with your
   PIN or fingerprint.
3. Turn on the bubble again as above.

The menu entry appears only after Android has refused once.

**If the switch can't be turned on at all**, check **Settings › Security & privacy › Advanced
Protection**. While it is on, Android 17 allows only certified accessibility tools such as screen
readers, and Fastlearn can't work. Fastlearn tells you when this is the case.

### 3. Enter your API key

1. Sign in at https://platform.claude.com, open **API keys** and create a key. API use is paid
   separately from a Claude subscription, so the account needs some credit. You can set a monthly
   spending limit there too.
2. Paste the key in Fastlearn and tap **Save key**. The app checks it with a free request.

### 4. Optional: the Quick Settings tile

Tap **Add the Quick Settings tile** in Fastlearn. The tile shows and hides the bubble.

## Use it

- **Tap the bubble.** The screen freezes and dims.
- **Drag a box** around the part you mean. Lifting your finger sends it. **Whole screen** sends
  everything; **Cancel** or Back stops.
- **Read the answer** in the panel, on the side away from your box. Drag its top strip to resize it.
  Swipe it towards the edge, tap ✕ or press Back to close it.
- You can keep using the app underneath while the panel is open. After you touch that app, Back
  belongs to it again.
- **Move the bubble** by dragging it. It remembers its place.

## Messages you may see

| Message | What it means |
|---|---|
| This app blocks screenshots | Banking apps, some video apps and private browser tabs do this. Nothing was sent. |
| The part you marked came out completely black | Usually a protected video inside a normal app. Nothing was sent. |
| No internet connection | The question was not sent. **Try again** sends it without marking again. |
| The API key was not accepted | Enter the key again in Fastlearn. |
| No credit left | Add credit at https://platform.claude.com under Billing. |
| Too many requests | Your API account's rate limit. Wait and tap **Try again**. |

A page that really is completely black can't be told apart from a protected one: Android delivers
both as the same black picture.

## Privacy

- It takes a screenshot **only when you tap the bubble**.
- The accessibility service is used for the screenshot and for drawing the bubble and panel. It does
  not ask Android for the text on the screen, what you type, or the ability to tap for you
  ([its declaration](app/src/main/res/xml/overlay_service.xml)).
- Pictures stay in memory and are never saved on the phone. They go only to the Claude API.
- Two pictures are sent: the marked part, and a smaller view of the **whole screen** so Claude has the
  context. Whatever else is on the screen at that moment is therefore sent too.
- The API key is encrypted with a key held by the Android Keystore. It is not in backups or logs.
- No analytics. The **Speed** list in the app is kept on the phone and holds only times, sizes and
  "Wi-Fi" or "mobile data".

## For developers

Kotlin; plain views in the overlay windows and Compose for the set-up screen. Answers are rendered by
bundled copies of [markdown-it](https://github.com/markdown-it/markdown-it) and
[KaTeX](https://katex.org) in a WebView that has no network access.

- `test.yml` runs on every branch except `main`: unit tests, then `tools/e2e.py` drives the app on an
  Android 17 emulator against a fake Claude API. Report and screenshots land on the `ci-results` branch.
- `release.yml` runs on `main`: builds, signs and publishes the APK. The signing key comes from the
  repo secrets `SIGNING_KEYSTORE_BASE64` and `SIGNING_PASSWORD`.
