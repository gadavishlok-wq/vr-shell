VR Shell (starter). No Android Studio needed: GitHub builds the APK for you.

UPDATING AFTER A CHANGE
1. On your repository, Add file > Upload files, drag the "app" folder from the new zip, Commit changes.
2. Actions tab: wait for "Build APK" to finish, download VrShell-apk, unzip to get app-debug.apk.
3. UNINSTALL the old VR Shell from the phone first (each build is signed differently), then install the new APK.
4. Open it, allow Camera, and accept "Allow USB debugging" again (tick Always allow).

SET UP THE PHONE (once; needs "SDK Platform-Tools" from developer.android.com on the PC)
Developer options > USB debugging ON, connect by USB, run:  adb tcpip 5555   (repeat after every phone restart)

USE IT
HAND CONTROL: hold your hand up in front of the phone's rear camera (keep that camera uncovered in the headset).
The cyan dot follows your index fingertip. Pinch thumb and index finger together to tap; pinch, move, release to scroll or drag.
Head control still works when no hand is visible.
The line at the top of the view shows what the app is doing, including errors.
Look at an app button and hold still ~1.2 s to launch it. Hold still on the screen to tap (move to tap again).
Up/Down scroll. Volume keys re-centre. If looking up moves the cursor down, set PITCH_SIGN = -1f.
