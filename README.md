<img src="docs/banner.png" alt="Superfly. Any app, just your voice. Open source for Android.">

[![Check](https://github.com/arshad292/superfly-android/actions/workflows/check.yml/badge.svg)](https://github.com/arshad292/superfly-android/actions/workflows/check.yml)
[![Android 11 or later](https://img.shields.io/badge/Android-11_or_later-5b2aca)](#get-started)
[![MIT license](https://img.shields.io/badge/license-MIT-5b2aca)](LICENSE)
[![Pull requests welcome](https://img.shields.io/badge/pull_requests-welcome-fe9592)](CONTRIBUTING.md)

**Tell your Android phone what you want done, and it does it in your apps.** Say "text Sam that I'm running
ten minutes late", and Superfly opens Messages, finds Sam, types it, and asks you before it sends.

<p align="center"><img src="docs/demo.gif" width="400" alt="Superfly texts Sam and asks before sending. Then it sets a timer, finds the Golden Gate Bridge, turns the volume up, calls Mum and sums up a page."></p>

It's a small native app that uses Google's Gemini Live with your own API key. It has no servers and no
tracking.

> [!WARNING]
> Superfly can do almost anything on your phone that you can, and it sends your screen to Google while
> it's on. Read [Privacy and safety](#privacy-and-safety) before you use it.

> [!NOTE]
> **This is an early version.** It's been tested on an Android 17 emulator with a stand-in for Gemini, but not
> yet on real phones or older versions of Android. The app in these pictures is real; its replies were
> scripted. [Trying it on your phone](CONTRIBUTING.md#try-it-on-your-phone) is the most useful thing you can do.

[Things to say](#things-to-say) · [Get started](#get-started) · [Privacy and safety](#privacy-and-safety) ·
[Limits](#limits) · [Cost](#cost) · [How it works](#how-it-works) · [Contribute](#contribute)

## Things to say

| "Text Sam that I'm running ten minutes late" | "Take me to the Golden Gate Bridge" | "Call Mum" | "Sum this page up" |
| --- | --- | --- | --- |
| <img src="docs/text.png" alt="Superfly asks “Tap Send SMS in Messages?” with a ring around the send button"> | <img src="docs/maps.png" alt="Google Maps showing the Golden Gate Bridge, with Superfly listening"> | <img src="docs/call.png" alt="Superfly asks “Tap Call in Contacts?” with a ring around the call button"> | <img src="docs/sum.png" alt="A card with a four-line summary on top of a long article"> |
| Asks before it sends | Searches inside the app | Asks before it calls | Reads the whole page |

It isn't a list of commands. Say what you want in your own words, in any app: "timer, ten minutes", "louder",
"find the cheapest one on this page", "where do I change my ringtone?"

## What it does

- **Listens or reads.** Talk or type, switch at any time, and interrupt it or change your mind halfway.
- **Works across apps.** It taps, types, scrolls, and goes from one app to the next until it's done.
- **Shows you how.** Ask where something is, and it circles it, draws an arrow or adds a note on top of the app.
  Longer answers go on a card you can scroll.
- **Works in batches.** It can plan several taps ahead and do them in one go, which is much quicker than
  one at a time. If you'd rather follow along, ask it to go slower.
- **Reads what you can't see yet.** In browsers and some other apps it gets the whole page, not just the
  part on screen.
- **Asks before anything serious,** such as sending, buying, deleting or installing.
- **Stops when you touch the screen.** Then it waits for your next request.
- **Starts from the power button,** if you make it your phone's digital assistant.

## Get started

You need a phone with Android 11 or later, a computer with
[Android Studio](https://developer.android.com/studio), and a Gemini API key.

1. **Get a key** from [Google AI Studio](https://aistudio.google.com/apikey). A paid key is the private
   choice, as explained below. Google requires you to be 18 or older.
2. **Install Superfly.** Turn on
   [USB debugging](https://developer.android.com/studio/debug/dev-options) on your phone, connect it, and run:

   ```sh
   git clone https://github.com/arshad292/superfly-android.git
   cd superfly-android
   ./gradlew installRelease
   ```

   If it can't find Java, use the one inside Android Studio. On a Mac:
   `export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`
3. **Open Superfly** and follow the steps on its screen.

To update, run `git pull` and then the last command again.

## Privacy and safety

**What leaves your phone.** While a session is on, Superfly sends Google your voice, the text on your
screen, a picture of it up to once a second, and the names of your apps. A session ends when you stop it,
turn the screen off, or do nothing for three minutes. Between sessions it sends nothing. It has no
servers or analytics of its own and keeps no recordings.

**Free keys aren't private.** With a free key, Google's
[terms](https://ai.google.dev/gemini-api/terms) let it use what you send to improve its products, and
people may read it. With a paid key, it isn't used that way. In the European Economic Area, Switzerland and
the UK, use a paid key: the terms ask for one.

**What needs your approval.** Sending, posting, buying, deleting, installing, granting permissions,
submitting forms, and opening web addresses that could carry something out all wait for your tap on Allow.
The check is part of the app, so text on the screen can't talk the AI out of it. It goes by the names of
buttons, in about fifteen languages, and by the AI's own judgement. It can miss a button with an unusual
name, so keep an eye on what it's doing.

**Text that tries to give orders.** A web page or message could try to trick the AI. It's told to ignore
instructions on the screen, and the approvals limit the damage, but no AI gets this right every time. Don't
use Superfly near anything you couldn't bear to lose or leak, such as your bank.

**Passwords** are yours to type. Superfly refuses to, and takes no pictures while you do.

## Limits

- **It isn't on Google Play.** Play doesn't allow apps that act on their own through Android's
  accessibility service, which is how Superfly sees and taps.
- **Some screens are closed to it.** On Android 17 that includes permission prompts and the Wi-Fi settings.
  They only open up to accessibility tools for people with disabilities. Superfly isn't one, and doesn't
  claim to be. It asks you to do that part.
- **It doesn't work with Android's
  [Advanced Protection](https://support.google.com/android/answer/16339980) on,** for the same reason.
- **Some apps have little to read.** Games draw their own screens, so Superfly has to go by the picture.
  Apps that block screenshots can only be read as text.

## Cost

You pay Google directly. In December 2026 it listed about 2 US cents a minute for listening and watching,
and 2 more for each minute that Gemini speaks. It also charges for each request according to how much of the
session Gemini still remembers, so long sessions cost more per request than short ones.

Superfly keeps that memory short and skips pictures of a screen that hasn't changed. Check
[Google's current prices](https://ai.google.dev/gemini-api/docs/pricing) for `gemini-live-1`, and keep an eye on
your usage in AI Studio. Free keys have daily limits.

## How it works

```mermaid
flowchart TB
    you(["You"]) -- "voice or text" --> gemini["Gemini Live"]
    gemini -- "tap, type, scroll…" --> policy{"Needs your<br>approval?"}
    policy -- "no" --> phone["Your apps"]
    policy -- "yes: you tap Allow" --> phone
    phone -- "what's on screen now" --> gemini
    gemini -- "voice, captions, drawings" --> you
```

Gemini hears you and sees the screen. To act, it calls one of Superfly's tools, such as `tap`, `open_app` or
`point_at`. Each one waits for the screen to settle and answers with what's on it now, so Gemini can go
straight on to the next step.

| In [app/src/main/java/app/superfly](app/src/main/java/app/superfly) | |
| --- | --- |
| `SuperflyService`, `Session` | The floating button, and one conversation from start to end |
| `LiveClient`, `AudioIo` | The connection to Gemini, the microphone and the voice |
| `SessionSetup`, `Tools` | What Gemini is told, and what it can ask for |
| `PhoneActions`, `ScreenReader` | Doing it, and describing the screen as text and pictures |
| `ReviewPolicy` | What needs your approval |
| `Overlay`, `Panel`, `MicButton`, `StageView` | Everything Superfly draws over other apps |
| `MainActivity`, `Steps` | The setup screen |

It uses two libraries, OkHttp and Kotlin coroutines. The design follows Material 3. Its colours, and what
each one stands for, are in [colors.xml](app/src/main/res/values/colors.xml).

## Contribute

Everyone's welcome, whether or not you write code. [CONTRIBUTING.md](CONTRIBUTING.md) gets you from a fresh
copy to a working change, and you don't need a key or a phone to start.

Where help counts most right now:

- **Try it on a real phone** and [say how it went](https://github.com/arshad292/superfly-android/issues/new/choose),
  above all on Android 11 to 16.
- **Make approvals safer in your language.** Superfly knows the words for "send", "buy" and "delete" in
  about fifteen languages. [Adding yours](CONTRIBUTING.md#add-your-language) takes a few lines.
- **Translate the app.** So far it's only in English.
- **Find a button it should have asked about** and didn't.

Questions and ideas are welcome in [Discussions](https://github.com/arshad292/superfly-android/discussions). If you
find a way around the approvals, or anything else that could hurt people, please
[report it privately](SECURITY.md).

## License

[MIT](LICENSE)
