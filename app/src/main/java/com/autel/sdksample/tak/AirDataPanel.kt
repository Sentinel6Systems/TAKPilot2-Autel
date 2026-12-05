package com.autel.sdksample.tak

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.CompoundButtonCompat
import com.autel.sdksample.R
import com.taklite.flightlog.FlightLogFileInfo
import com.taklite.flightlog.FlightLogFileSink
import com.taklite.flightlog.FlightLogUpload
import com.taklite.flightlog.FlightLogUpload.TokenStatus
import com.taklite.flightlog.FlightLogUploader
import com.taklite.util.AppLog

/**
 * The AirData group of Pre-Flight: the upload token, the Upload
 * Automatically switch, the list of flight logs and the Upload Flight Logs Now button.
 *
 * This class is not an Activity: [TakConnectActivity] owns the views (`panel_airdata.xml`),
 * calls [bind] one time, [resume] and [pause] with its own, and [release] when it closes.
 *
 * It holds no rule of the upload. The rules are in `com.taklite.flightlog` (FlightLogUpload,
 * FlightLogUploader); this class shows their state and sends the pilot's choices to them.
 *
 * THE LOCK (`Lock configuration`, [TakConnectActivity.KEY_AIRDATA_LOCKED]) is the one
 * implementation, [ConfigLock]. Locked: the token field, the switch and the Upload check box
 * of each row. The switch and the check boxes are not dimmed (ConfigLock rule 2): they lose
 * their touch response and stay readable. Not locked: the button and the two status lines.
 *
 * The token is never written to the log.
 */
class AirDataPanel(
    private val activity: Activity,
    /** True while the motors are on. The button is disabled then. */
    private val motorsOn: () -> Boolean,
) {
    private val prefs = activity.getSharedPreferences(TakConnectActivity.PREFS, Activity.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var token: EditText
    private lateinit var tokenStatus: TextView
    private lateinit var auto: SwitchCompat
    private lateinit var list: LinearLayout
    private lateinit var uploadNow: Button
    private lateinit var status: TextView

    private var bound = false
    /** True while this class sets the switch itself: its listener then does nothing. */
    private var settingSwitch = false

    private fun locked(): Boolean = prefs.getBoolean(TakConnectActivity.KEY_AIRDATA_LOCKED, false)

    /** Wires the panel. Call ONE time, after the layout is set. */
    fun bind() {
        // A build with no application key shows the group WHOLE, with a small note (design
        // decision). The lock, the token, the switch and the
        // check boxes work and keep their values, so that they are ready when the key comes.
        // Nothing is sent: FlightLogUploader makes no call with no key.
        activity.findViewById<TextView>(R.id.airdataNoKeyNote).apply {
            text = FlightLogUpload.NO_KEY_TEXT
            visibility = if (FlightLogUploader.available) View.GONE else View.VISIBLE
        }
        token = activity.findViewById(R.id.airdataToken)
        tokenStatus = activity.findViewById(R.id.airdataTokenStatus)
        auto = activity.findViewById(R.id.airdataAuto)
        list = activity.findViewById(R.id.airdataList)
        uploadNow = activity.findViewById(R.id.airdataUploadNow)
        status = activity.findViewById(R.id.airdataStatus)

        token.setText(FlightLogUploader.token())
        PasswordEye.attach(token)
        // Saved on edit. The uploader checks a complete token with AirData.
        token.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!locked()) FlightLogUploader.setToken(s?.toString().orEmpty())
            }
        })

        auto.setOnCheckedChangeListener { _, on ->
            if (settingSwitch) return@setOnCheckedChangeListener
            // A locked switch has no touch response, but a drag can still move it.
            if (locked() || !FlightLogUploader.setAutoEnabled(on)) render()
            else AppLog.v(TAG, "tap: Upload Automatically -> $on")
        }

        uploadNow.setOnClickListener {
            AppLog.v(TAG, "tap: Upload Flight Logs Now")
            FlightLogUploader.uploadNow()
        }

        // "Locked once a configuration exists": the first time this
        // screen opens with a token of the correct form, the group is locked.
        if (!prefs.contains(TakConnectActivity.KEY_AIRDATA_LOCKED) &&
            FlightLogUpload.tokenFormOk(FlightLogUploader.token())
        ) {
            prefs.edit().putBoolean(TakConnectActivity.KEY_AIRDATA_LOCKED, true).apply()
        }
        ConfigLock.install(
            activity, R.id.airdataLockConfig, TakConnectActivity.KEY_AIRDATA_LOCKED,
            listOf(R.id.airdataToken),
            "Unlock AirData settings?",
            "The lock prevents an accidental change to the upload token and to the " +
                "flight logs that go to AirData.",
            afterChange = { isLocked ->
                // A locked token field is disabled, so its eye cannot show it. Mask it too.
                if (isLocked) PasswordEye.mask(token)
                auto.isClickable = !isLocked
                auto.isFocusable = !isLocked
                render()
            },
        )

        bound = true
        FlightLogUploader.listener = { if (!activity.isDestroyed) render() }
        render()
    }

    /** The screen is in front: reads the folder again and keeps the button state current. */
    fun resume() {
        if (!bound) return
        FlightLogUploader.refreshFiles()
        handler.removeCallbacks(buttonTick)
        handler.post(buttonTick)
    }

    fun pause() {
        handler.removeCallbacks(buttonTick)
    }

    fun release() {
        handler.removeCallbacks(buttonTick)
        if (bound) FlightLogUploader.listener = null
    }

    /** The internet and the motors change with no event, thus the button is checked on a tick. */
    private val buttonTick = object : Runnable {
        override fun run() {
            renderButton()
            handler.postDelayed(this, BUTTON_TICK_MS)
        }
    }

    private fun render() {
        if (!bound) return
        val state = FlightLogUploader.tokenStatus()
        tokenStatus.text = state.text
        tokenStatus.setTextColor(color(when (state) {
            TokenStatus.ACCEPTED -> R.color.tp_state_go
            TokenStatus.REFUSED, TokenStatus.BAD_FORM -> R.color.tp_text_warn
            else -> R.color.tp_text_secondary
        }))

        settingSwitch = true
        auto.isChecked = FlightLogUploader.autoEnabled
        settingSwitch = false

        list.removeAllViews()
        val files = FlightLogUploader.files
        if (files.isEmpty()) list.addView(text("No flight logs.", R.color.tp_text_secondary))
        for (f in files) list.addView(row(f))

        status.text = FlightLogUploader.statusLine
        renderButton()
    }

    /**
     * Disabled with no token, with no internet, while the motors are on, and during a run.
     * With no application key the button is always available: a touch sends nothing and puts
     * the words of the note in the status line.
     */
    private fun renderButton() {
        if (!bound) return
        if (!FlightLogUploader.available) {
            uploadNow.isEnabled = true
            return
        }
        uploadNow.isEnabled = FlightLogUpload.tokenFormOk(FlightLogUploader.token()) &&
            !FlightLogUploader.busy &&
            runCatching { NetworkStatus.hasInternet(activity) }.getOrDefault(false) &&
            !runCatching { motorsOn() }.getOrDefault(true)
    }

    /** One flight log: start time, size and state, and the Upload check box. */
    private fun row(f: FlightLogFileInfo): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
        }
        val failed = f.state == FlightLogFileSink.STATE_NEW && f.failure != null
        val label = text(
            "${FlightLogUpload.startText(f.name)}  ·  ${FlightLogUpload.sizeText(f.sizeBytes)}  ·  " +
                FlightLogUpload.stateText(f),
            if (failed) R.color.tp_text_warn else R.color.tp_text_primary,
        )
        row.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (f.state != FlightLogFileSink.STATE_UPLOADED) {
            val isLocked = locked()
            row.addView(CheckBox(activity).apply {
                text = "Upload"
                setTextColor(color(R.color.tp_text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                CompoundButtonCompat.setButtonTintList(
                    this, ContextCompat.getColorStateList(activity, R.color.tp_accent))
                isChecked = f.state != FlightLogUpload.STATE_SKIPPED
                // Locked is not disabled: full contrast, no touch response.
                isClickable = !isLocked
                isFocusable = !isLocked
                setOnCheckedChangeListener { _, upload ->
                    AppLog.v(TAG, "tap: Upload check box of ${f.name} -> $upload")
                    FlightLogUploader.setSkipped(f.name, skip = !upload)
                }
            })
        }
        return row
    }

    private fun text(s: String, colorRes: Int) = TextView(activity).apply {
        text = s
        setTextColor(color(colorRes))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    }

    private fun color(res: Int) = ContextCompat.getColor(activity, res)
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    private companion object {
        const val TAG = "AirDataPanel"
        const val BUTTON_TICK_MS = 2_000L
    }
}
