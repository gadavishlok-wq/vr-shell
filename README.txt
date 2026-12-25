VR Shell (starter). No Android Studio needed: GitHub builds the APK for you.

UPDATING AFTER A CHANGE
1. On your repository, Add file > Upload files, drag the "app" folder from the new zip, Commit changes.
2. Actions tab: wait for "Build APK" to finish, download VrShell-apk, unzip to get app-debug.apk.
3. UNINSTALL the old VR Shell from the phone first (each build is signed differently), then install the new APK.
4. Open it, allow Camera, and accept "Allow USB debugging" again (tick Always allow).

SET UP THE PHONE (once; needs "SDK Platform-Tools" from developer.android.com on the PC)
Developer options > USB debugging ON, connect by USB, run:  adb tcpip 5555   (repeat after every phone restart)

USE IT
The line at the top of the view shows what the app is doing, including errors.
Look at an app button and hold still ~1.2 s to launch it. Hold still on the screen to tap (move to tap again).
Up/Down scroll. Volume keys re-centre. If looking up moves the cursor down, set PITCH_SIGN = -1f.
