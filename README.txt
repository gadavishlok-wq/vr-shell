VR Shell (starter). No Android Studio needed: GitHub builds the APK for you.

BUILD THE APK (free GitHub account)
1. Create a new empty repository on github.com.
2. Upload the CONTENTS of this folder (settings.gradle.kts, app, .github, ...) using "Add file > Upload files".
   If the hidden .github folder does not upload, use "Add file > Create new file", type
   .github/workflows/build.yml as the name, and paste the file's text.
3. Open the Actions tab, wait for "Build APK" to finish (about 3-5 minutes), open the run,
   and download the "VrShell-apk" artifact. Unzip it to get app-debug.apk.
4. Send app-debug.apk to the phone and install it (allow "install unknown apps" when asked).
   If the build fails, copy the error text from the run and send it to Claude.

SET UP THE PHONE (once; needs "SDK Platform-Tools" from developer.android.com on the PC, no Studio)
1. Phone: Settings > About phone > Software information > tap Build number 7 times;
   then Developer options > USB debugging ON.
2. Connect the phone to the PC by USB, accept the prompt, and run:  adb tcpip 5555
   (repeat after every phone restart).

USE IT
Open VR Shell, tick "Always allow" on the USB debugging prompt, put the phone in the headset.
Look at an app button and hold still ~1.2 s to launch it. Hold still on the screen to tap.
Volume keys re-centre. If looking up moves the cursor down, set PITCH_SIGN = -1f in MainActivity.kt.
