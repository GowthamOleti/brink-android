# Brink Cast receiver

The receiver adds a Material 3 Expressive Now Playing screen for audio. It displays the episode title, show name, publisher artwork and playback position, with 10-second back and 30-second forward controls. Brink uses the Cast SDK for playback and the built-in player for video. The audio screen uses the artwork palette sent by Android when available and can sample publisher artwork that allows cross-origin pixel access.

Serve this directory over HTTPS and register the `index.html` URL as a Custom Receiver named **Brink** in the Google Cast SDK Developer Console. Register your TV or Chromecast to test the receiver before publishing.

From `android/`, build and install the phone app with the ID assigned by the console. Replace `assembleDebug` with `assembleRelease` for a release APK.

```sh
./gradlew :app:assembleDebug -PbrinkCastReceiverId=YOUR_RECEIVER_ID
```

With no ID configured, the phone uses Google's **Default Media Receiver**. Start a new Cast session after installing the build with the Brink ID.

[Google Cast registration](https://developers.google.com/cast/docs/registration)
