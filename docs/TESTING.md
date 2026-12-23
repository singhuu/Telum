# Release checks

Do these checks with the exact APK of the draft release. Record the source commit, the APK checksum, the device model, the Android version, and the results.

## Build checks

Run this command. The release workflow also runs the checks for the release build.

```sh
./gradlew :app:behaviorChecks :app:assembleDebug :app:assembleRelease :app:lintDebug :app:lintRelease
```

The nine behavior checks run on the Java virtual machine. They examine the idle timer, app profiles, setup app selection, animation settling, and artwork blur. They also examine artist-photo sizing and cross-fade, hidden-app artwork loading, TV listings projections, and Plex parsing. They do not examine a TV device.

## APK identity

- The checksum of the downloaded `telum.apk` agrees with `SHA256SUMS`.
- `apksigner verify --print-certs telum.apk` shows the fingerprint of the release certificate.
- The package is `dev.telum.launcher`. The app name is Telum. The banner shows the Telum dart.

## First start

- On a new installation, the intro plays. OK, Back, or an arrow skips it. The volume buttons do not skip it. With **Motion** set to **Reduced**, the intro is shorter.
- A device without OpenGL ES 3.0 starts setup without the intro.
- The welcome screen shows **Next** after four seconds. Before that, buttons do nothing.
- Each screen from **Bring over your favourites** to **Final touches** has a list on the left and a small Home on the right.
- **Bring over your favourites** lists the installed apps. Remove and add an app. Its tile goes away from the small Home and comes back. Restart Telum. The selection and the order stay.
- With all the apps selected, push OK on **All apps**. No app is selected, the small Home shows no tiles, and **Continue** does not operate. Push OK again. All the apps are selected.
- Hold OK on a selected app. Its row turns light green and shows **OK to place**. When you release OK, the app is not placed.
- Push Up or Down. The row and its tile move together. Push OK. The app stays in its new position.
- Hold OK on an app again and move it. Push Back. The app goes back to its previous position, and **Bring over your favourites** stays on the screen.
- Remove an app from the selection. **Hold OK to move** goes away. Hold OK on that app. It does not move. OK only selects it again.
- Push Right on an app. **Continue** has the highlight. Push Left. The app has the highlight again.
- **Choose a style** shows **Recommended**, **Minimal**, and **Customise**, from top to bottom. **Recommended** has the highlight and the tick. No location is set. Each label is on one line.
- Move the highlight between **Recommended** and **Minimal**. The small Home shows the highlighted style.
- **Minimal** turns off the optional integrations. **Recommended** turns them on only when setup is complete.
- Push OK on **Recommended**. **Final touches** shows immediately. Push Back. Push OK on **Minimal**. The closing screen shows immediately.
- Select **Customise**. Examine each row of **Features**. OK, Left, and Right change it. The small Home shows each change immediately:
  - **Background**: the background changes. With **App colours**, the highlight moves along the top row one time, and the background follows it.
  - **Motion**: the highlight moves along the top row one time.
  - **Live Activities**: a sample programme shows for a video app in the top row.
  - **Music controls**: a sample track shows with its buttons.
  - **Music idle display**: the dim display shows.
  - **Artist photos**: the artist photo replaces the album art.
  - **Weather** and **Temperature**: a closer view of the forecast shows.
  - **App names**: a closer view of the tiles shows.
  - **Clock**: a closer view of the top bar shows.
  - **Font**: a closer view of the title shows.
- Set each switch to off. Its part goes away from the small Home. Set it to on again.
- Change the font on the last row. Push Back. **Keep my settings** has the highlight. Select it. The font does not change.
- Set **Music controls** to off. **Music idle display** and **Artist photos** do not show. Set **Weather** to off. **Temperature** does not show. Set **Live Activities** to off. **Continue** opens the closing screen.
- Examine Back, an interrupted setup, refused permissions, and the return from notification settings. A refused permission or no weather city does not stop the setup.
- With **Artist photos** on, **Artist photos send names to TheAudioDB.** shows below the small Home. It shows only for **Artist photos** in **Features** and for **Music controls** in **Final touches**.
- In **Final touches**, a feature that is not connected shows **Open Settings**, **Allow access**, or **Choose city**. The small Home shows that feature faintly. Connect it. The small Home then shows it clearly.
- In **Final touches**, select **Music controls**. On SHIELD TV, a dialog shows the path. **Open Settings** in the dialog opens the Android settings. A device with a direct screen opens that screen immediately.
- In **Final touches**, allow TV listings access. **Live Activities** shows **Checking…**, then **Connected**. Each app in the top row of Home that shares rows offers its own row choice. Apps below the top row offer none.
- Select a city. **Weather city** shows its name.
- In the city dialog, the Enter key closes the keyboard. With an empty field, it moves to **Cancel**.
- The closing screen shows **Enter Telum** after four seconds. Before that, Back does nothing. After that, Back shows the previous screen. **Enter Telum** opens Home.

## Home question

- After setup, Telum asks **Make Telum your Home?** if the Home button does not open Telum.
- **Not now** closes the question. **Control centre** › **Telum** shows **Make Telum your Home**.
- **Make Telum Home** opens the Android Home dialog. Select Telum.
- On SHIELD TV with Android TV Home enabled, Telum shows **Android TV Home still opens first**.
- After you disable Android TV Home, the Home button opens Telum. Only one Telum screen is open.
- After a restart, the Home button opens Telum. The intro plays one time.
- When the Home button opens Telum, setup does not ask the question.

## Remote and lifecycle

- Move to each tile. Open an app and return.
- Hold OK to move a tile. Hide an app, restart Telum, and show the app again. Its artwork loads.
- Open and close **Control centre**. Open **All settings**.
- Examine Home, Back, the media buttons, the volume, and voice search with the actual remote.
- Leave Home without input. Make sure that Telum does not draw continuously and writes no watchdog log. Examine again after you return from an app and after the screensaver.

## Setup again

- Select **Run setup again** in **Control centre**. Change the apps, the order, the features, the rows, and the city.
- Select **Exit setup**. The live settings do not change. Each screen between the welcome screen and the closing screen shows this button. It is on the right of the main button. On **Choose a style**, it is the only button. No screen shows a Back button.
- Do it again and select **Save and Enter**. All the changes apply together.
- Android permission changes and a linked Plex account stay. Setup does not undo them.

## Music idle display

- Give notification access and start music. Do not touch the remote for 60 seconds. The apps, the controls, and the clock go away. Dim artwork shows.
- Push an arrow, OK, or Back. The first push shows Home again and opens no app. The next push moves normally.
- Examine play, pause, skip, and volume. Pause or the end of the session shows Home again. A dialog or another app stops the idle timer.
- Examine missing artwork, late artwork, a track change, and new artwork for the same track. Turn artist photos off and on.
- Change tracks while artist photos are on. The photo cross-fades on Home and the dim display without a flash of album art or black.
- Wait through an artwork move and the screensaver timeout. Telum must not keep the display on.
- Set **Music idle display** to off with music controls on. The dim display does not show.

## Live Activities and apps

- Examine the Netflix tile without sign-in. Then examine the rows that Netflix shares with a signed-in member account. Record these as different results.
- Examine known app colors and an app that has no profile. An app without an icon still has a usable tile.
- Allow TV listings. Rows with progress show. Rows that you select in **What each app shows** show. With no rows, the normal app view shows.
- Turn off rows during a query or a download. The results do not come back.
- Link a Plex account that has a personal server. The titles to continue show, with posters and progress. Select one. The Plex app opens that title at the saved position.
- Play a different Plex title and return to Home. The row changes.
- Run setup again without a linked account. Put Plex in the top row. In **Final touches**, select **Plex account** and enter the code. **Plex account** shows **Linked**, and **Plex** shows **Automatic**.
- Stop the Plex server and return to Home. The rows of the other apps show without delay. **Plex account** shows **Server offline**.
- Select **Unlink**. The Plex row goes away. A message tells you if Plex also signed Telum out.

## Privacy and network

- Examine the app without a network connection.
- Refuse each permission. Remove notification access after you gave it.
- Examine the tracked files of the repository. They must not contain account screenshots, private logs, keys, or personal paths.

## Limits of these checks

An emulator media session tests the Android integration only. It does not test Spotify or Netflix. A passing build or a simulated session does not prove support for real accounts, and does not prove protection against burn-in.
