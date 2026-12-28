# Fastlearn (Android)

[<img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="60">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/wuttttta/fastlearn)

Tap the badge on your phone to add the app to [Obtainium](https://obtainium.imranr.dev/); it then
updates itself from this repo's [releases](https://github.com/wuttttta/fastlearn/releases). You can
also install the APK by hand from the
[latest release](https://github.com/wuttttta/fastlearn/releases/latest).

Read anything on your phone and just ask out loud when something is unclear. Claude sees your screen at
that moment and answers aloud, without you touching the phone. A small bubble on top of every app starts
and stops it.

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

### 4. Allow the microphone

Tap **Allow the microphone** in Fastlearn. Android also asks about notifications: one is shown while
Fastlearn is listening, with a **Stop** button.

Speech is recognised in your phone's language. If Android has to download that language first,
Fastlearn tells you.

### 5. Optional: the Quick Settings tile

Tap **Add the Quick Settings tile** in Fastlearn. The tile shows and hides the bubble.

## Use it

### Hands-free

1. **Tap the bubble once.** It turns green: Fastlearn is listening.
2. **Read, in any app.** When something is unclear, ask: *"What does this second paragraph mean?"*
3. **Claude answers aloud**, and a small panel shows the text. It closes by itself 20 seconds after the
   answer; touch it to keep it open.
   Tap the arrow at its top right to shrink it to a thin strip while Claude goes on talking. Later answers stay small too,
   until you tap the strip.
4. **Ask on** whenever you like. Claude remembers what you talked about in this session and always sees
   the screen as it is now.
5. **Tap the bubble again** when you have finished.

Say **"stop"** to end an answer, or just ask the next question over it. If you talk to someone else,
Claude should notice that it isn't meant and stay silent, but that speech is still sent (see
[Privacy](#privacy)), so turn the microphone off before a longer conversation.

**Microphone off for a while:** during a session there is a small microphone button next to the bubble. Tap
it: it turns red, the bubble turns grey, and nothing is heard until you tap it again. The session goes on,
so Claude still knows what you talked about, and an answer it has begun is read to the end.

| Bubble | Meaning |
|---|---|
| Orange | Off: the microphone is not used |
| Green | Listening; brighter while it hears you |
| Yellow | Claude is thinking |
| Blue | Claude is answering |
| Grey | The microphone is off, but the session goes on |

The screen stays on during a session. A session ends when you lock the phone, and after 30 minutes
without a question.

### Subjects: your own material, and a memory

Optional. In Fastlearn, under **What you're learning**, tap **New subject**, for example "Organic
chemistry". Then you can:

- **Tell Claude about yourself:** your level, your goal, the exam date, how you like things explained.
- **Add your material:** PDF, Word (.docx) and text files, or pasted text. There is room for about 80 full
  pages for each subject. For a longer PDF, such as a textbook, you choose the pages you are working on.
  PDFs that are only scanned pictures can't be read.
- **Let it remember:** after each session Claude updates its **learning notes**: what you understand, what
  is still difficult, and how to explain things to you. It reads them before the next session. You can
  read, correct or undo them on the subject's page.
- **Be tested:** say *"quiz me on what I found difficult"* and just answer out loud.
- **Keep your own notes:** each subject has a page **My notes**. Say *"write that down"* and Claude adds it there.
  You can also have it correct or remove something. It changes the page only when you ask.

The subject that is selected when you tap the bubble is the one Claude uses. With **No subject**, nothing is
remembered after the session. Everything is stored only on this phone, unless you connect a website:
uninstalling Fastlearn deletes it.

### Your notes on a website, edited live

Optional. Fastlearn can share its subjects with a website that has the "Learn" pages of
[lllm](https://github.com/cryptid11/lllm). You can then write on a computer while you read and talk on the
phone:

- What you change on the website counts from your next question on, also in the middle of a session.
- What Claude writes for you appears on the open web page.
- If both sides change a page at the same moment, both changes are kept.
- Without internet you can go on; changes are sent when the website can be reached again.

**To connect:** make a link for Fastlearn on the website, and in Fastlearn paste it under **Notes on a
website**. The link opens your notes and nothing else there. All your subjects are then copied to the
website, and new ones appear on both sides.

A subject you delete on the phone is also deleted on the website. One you delete on the website stays on
the phone until you delete it there. After **Disconnect**, or while the Learn pages are turned off on the website,
both sides keep what they have.

### Without talking

- **Hold the bubble.** The screen freezes and dims.
- **Drag a box** around the part you mean. Lifting your finger sends it. **Whole screen** sends
  everything; **Cancel** or Back stops.
- **Read the answer** in the panel, on the side away from your box. Drag its top strip to resize it.
  Swipe it towards the edge, tap ✕ or press Back to close it.

### The bubble

- **Move the bubble** by dragging it. It remembers its place.

## Messages you may see

| Message | What it means |
|---|---|
| This app blocks screenshots | Banking apps, some video apps and private browser tabs do this. Nothing was sent. |
| The part you marked came out completely black | Usually a protected video inside a normal app. Nothing was sent. |
| Fastlearn can't use the microphone | Check its microphone permission, and **Microphone access** in Quick Settings. |
| This phone can't turn speech into text by itself | Only marking a part of the screen works on this phone. |
| The phone's speech recognition keeps failing | Tap the bubble to try again. If it keeps happening, the error number shows why. |
| No internet connection | The question was not sent. **Try again** sends it without marking again. |
| … can't be reached right now | The notes website. Go on as usual: changes are sent when it is back. |
| … no longer accepts this link | Make a new link on the website and connect again. |
| Claude tried to change something in your notes | The words it wanted to replace weren't there exactly once, so nothing was changed. |
| Your API key is saved, but Android can't open it | Try again or restart the phone. If that doesn't help, enter the key again. |
| The API key was not accepted | Enter the key again in Fastlearn. |
| No credit left | Add credit at https://platform.claude.com under Billing. |
| Too many requests | Your API account's rate limit. Wait and tap **Try again**. |

A page that really is completely black can't be told apart from a protected one: Android delivers
both as the same black picture.

## Privacy

- **The microphone is used only during a session**, and not while the button next to the bubble is red. Your voice is turned into text by the
  phone's own offline speech recognition. The sound is not saved and not sent to Claude.
- While it is listening, it takes a screenshot **only when it hears words**. The text of what was said and
  that picture are sent to Claude. This includes things said to someone else: Claude is told to ignore
  those, but only after receiving them.
- While it is not listening, it takes a screenshot **only when you hold the bubble**.
- The accessibility service is used for the screenshot and for drawing the bubble and panel. It does
  not ask Android for the text on the screen, what you type, or the ability to tap for you
  ([its declaration](app/src/main/res/xml/overlay_service.xml)).
- Pictures stay in memory and are never saved on the phone. They go only to the Claude API.
- A spoken question sends the **whole screen**. A marked part is sent with a smaller view of the whole
  screen, for context. Whatever else is on the screen at that moment is therefore sent too.
- With a subject selected, its material, your description, your notes and the learning notes are sent with every
  question. The text of your questions and answers is kept on the phone until it is in the notes, and is
  sent once more to write them. Pictures of the screen are not kept. The API holds the material ready for
  an hour, so that it doesn't have to read all of it again for each question.
- The API key is encrypted with a key held by the Android Keystore. It is not in backups or logs.
- **Only if you connect a website**, your subjects with their material and notes are also sent to that website
  and stored there. It never gets your screen, your questions, Claude's answers or your API key. The link is kept
  encrypted, like the key.
- No analytics. The **Speed** list in the app is kept on the phone and holds only times, sizes and
  "Wi-Fi" or "mobile data".

## For developers

Kotlin; plain views in the overlay windows and Compose for the set-up screen. Answers are rendered by
bundled copies of [markdown-it](https://github.com/markdown-it/markdown-it) and
[KaTeX](https://katex.org) in a WebView that has no network access.

- `test.yml` runs on every branch except `main`: unit tests, then `tools/e2e.py` drives the app on
  Android 17 emulators against a fake Claude API, in three parts at the same time. Reports and screenshots
  land on the `ci-results-touch`, `ci-results-voice` and `ci-results-notes` branches.
  They also install the new build over the latest published release and check that the key survives.
  `tutor/` holds what Claude is told as the tutor, for the website to use as well.
  `tools/fake_site.py` stands in for the notes website, and `tools/site_check.py` checks that a real one keeps
  the same rules.
- `release.yml` runs on `main`: builds, signs and publishes the APK. The signing key comes from the
  repo secrets `SIGNING_KEYSTORE_BASE64` and `SIGNING_PASSWORD`.
