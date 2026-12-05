package com.autel.sdksample.tak

import android.app.Activity
import android.os.Bundle

/**
 * Opens TAKPilot2 at power-on of the controller, not Autel Explorer.
 *
 * ## The problem — measured on the controller
 *
 * Autel's launcher (`com.android.launcher3`) sends the intent `android.intent.action.APP_AUTEL`
 * one time for each power-on, as the first statement of its `onCreate`. Explorer was the only
 * application that answered it, thus Explorer took the screen at every power-on.
 *
 * ## The mechanism
 *
 * This activity answers `APP_AUTEL` too. With two applications that answer, Android asks the
 * pilot one time which one to use. "TAKPilot2" + "Always" makes this activity the result of each
 * power-on. It opens TAKPilot2 with the same intent as the icon on the home screen, then closes.
 *
 * Closing without opening TAKPilot2 would leave the Android home screen, so it opens TAKPilot2
 * (design decision).
 *
 * ⚠ THAT ANSWER IS A SETTING ON THE CONTROLLER (design decision). It is the pilot's
 * touch, not a command of this application, and Settings > Apps > TAKPilot2 > Open by default >
 * Clear defaults removes it. Explorer stays complete and opens from its icon.
 *
 * ⚠ DO NOT RENAME THIS CLASS and do not move the `APP_AUTEL` filter to a different activity.
 * Android stores the pilot's answer by the name of this component. With a different name the
 * answer is lost on every controller and the question shows again.
 */
class HomeScreenAtPowerOnActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The icon's intent: a later touch on the icon shows the same task, not a second one.
        packageManager.getLaunchIntentForPackage(packageName)?.let { startActivity(it) }
        // Theme.NoDisplay: finish() must come before onResume.
        finish()
    }
}
