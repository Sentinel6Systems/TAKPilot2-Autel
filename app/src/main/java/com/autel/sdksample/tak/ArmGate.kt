package com.autel.sdksample.tak

/**
 * May the connect sequence WRITE to this aircraft? Yes only for the EVO II 640T V3.
 *
 * ## Why
 *
 * The connect sequence writes the gimbal upward unlock, the control rates and stick mode, the
 * avoidance switches, the flight limits and the camera defaults (video mode, exposure,
 * recording format, PIP blend). Every value is for the V3. Before this rule, NOTHING checked
 * which aircraft connected: an older EVO II (the 640T Enterprise on a first-generation Smart
 * Controller) would have received all of them.
 *
 * The rule in its simplest form: ONLY THE V3's PRODUCT AND CAMERA PAIR ARMS THE WRITES. Any other
 * aircraft gets telemetry, video and TAK, and no aircraft-specific write.
 *
 * ## The pair, as the V3 reports it
 *
 *  - Product type `EVO_2` (heartbeat; the V3's logs say `productConnected: EVO_2`).
 *  - Camera RAW type `XL726` (`CameraManager.getCameraRealType()`, the camera's own SystemStatus
 *    push before the SDK maps it). ⚠ The RAW id, not the camera product: the patched aar maps
 *    XL726 to XT709, and XT709 is also what XL709, XL725 and XL729 map to.
 *
 * ## Three answers
 *
 *  - [Verdict.ARM] — the V3 pair. The connect sequence runs as it always did.
 *  - [Verdict.HOLD] — something else answered. No writes for this connect.
 *  - [Verdict.WAIT] — not known yet (no product, or the camera has not reported). No writes YET.
 *    ⚠ A V3 whose camera never reports stays here and gets no connect writes. Pre-Flight still
 *    shows the aircraft's values (amber DIFFERENT), and Apply still writes on a press.
 *
 * Names and ids are taken as strings so the rule is a pure function that a unit test can hold
 * without the SDK on the classpath.
 */
object ArmGate {

    enum class Verdict { ARM, HOLD, WAIT }

    /** `AutelProductType.EVO_2.name` — the V3's heartbeat product type. */
    const val V3_PRODUCT = "EVO_2"

    /** The V3 camera's raw id. See `buildsystem/patch-autel-sdk-camera-id.py`. */
    const val V3_CAMERA_RAW = "XL726"

    fun verdict(productTypeName: String?, cameraRealType: String?): Verdict {
        if (productTypeName == null) return Verdict.WAIT
        if (productTypeName != V3_PRODUCT) return Verdict.HOLD
        val camera = cameraRealType?.trim()
        if (camera.isNullOrEmpty()) return Verdict.WAIT
        return if (camera == V3_CAMERA_RAW) Verdict.ARM else Verdict.HOLD
    }
}
