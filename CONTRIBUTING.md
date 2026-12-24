# Contributing to Superfly

Thanks for helping. Small changes are as welcome as big ones, and so are reports from people who don't
write code. For anything big, open an [issue](https://github.com/arshad292/superfly-android/issues/new/choose) first, so
nobody works on something for days that doesn't fit.

By taking part you agree to the [code of conduct](CODE_OF_CONDUCT.md).

## Try it on your phone

This is what the project needs most. [Install it](README.md#get-started), use it for a while, then
[tell us how it went](https://github.com/arshad292/superfly-android/issues/new/choose), including if everything worked.
Say which phone, which version of Android, and which apps.

Before you post a screenshot or a recording, check it for private messages, names and your API key.

## Change the code

You need [Android Studio](https://developer.android.com/studio), and Python 3 for the scripts in [dev](dev).

1. Fork the repository, clone your fork, and make a branch.
2. Make your change. [How it works](README.md#how-it-works) says which file does what.
3. Run the same checks as GitHub does:

   ```sh
   ./gradlew testDebugUnitTest lintDebug assembleRelease
   ```

4. Open a pull request that says what changes for the person using the app.

### Without a key or a phone

[dev/fake_gemini.py](dev/fake_gemini.py) stands in for Gemini, so you can call each tool by hand on an emulator:

```sh
./gradlew installDebug -PliveEndpoint=ws://localhost:8765
python3 dev/fake_gemini.py
```

Then type a tool call, such as `open_app {"name": "Settings"}`. [dev/smoke_test.py](dev/smoke_test.py) uses the same
build to check the main features in about 15 seconds. Use an emulator set to English, not your own phone:
the scripts replace the saved key and change some settings.

### Add your language

Superfly decides by a button's name whether to ask first. To teach it your language:

1. Add the words for "send", "delete", "pay", "buy", "install", "allow" and the like to `riskyWords` in
   [ReviewPolicy.kt](app/src/main/java/app/superfly/ReviewPolicy.kt). Phrases, and languages that don't put spaces between
   words, go in `riskyPhrases`.
2. Add a few of them to [ReviewPolicyTest.kt](app/src/test/java/app/superfly/ReviewPolicyTest.kt), along with an ordinary
   button that shouldn't ask.

To translate the app itself, copy [strings.xml](app/src/main/res/values/strings.xml) to a folder for your language, such
as `values-ml` for Malayalam.

## What fits

- **Approvals can get stricter, not looser.** The AI may ask for more of them, never fewer.
  A change that lets something through without asking needs a good reason and a test.
- **Nothing leaves the phone except to Gemini, during a session.** No analytics, and no recordings.
- **Small and quick.** The app has two libraries, OkHttp and Kotlin coroutines. Before you add another, see
  whether Android can already do it.
- **Few words, plain ones.** Each colour has one job, listed in
  [colors.xml](app/src/main/res/values/colors.xml).
- **Lint is strict.** A warning fails the build.

Contributions are under the [MIT license](LICENSE), like the rest of the project.
