package com.autel.sdksample.tak

import android.content.Context
import android.os.Build
import com.autel.common.CallbackWithOneParam
import com.autel.common.error.AutelError
import com.autel.sdk.dsp.EvoDsp
import com.autel.sdk.product.BaseProduct
import com.taklite.util.AppLog

/**
 * The survey lines: what controller this is, and what aircraft linked to it. READ-ONLY.
 *
 * ## Why
 *
 * The application knows one aircraft (EVO II 640T V3) on one controller (Smart Controller V3,
 * Android 11). Another aircraft, for example an EVO II Dual 640T Enterprise on a first-generation
 * Smart Controller (Android 7), can be added to the library only when its identity comes from
 * the aircraft itself. With the Debug log on, a link writes these lines to the app log. Each
 * line starts with `survey:`.
 *
 * ## What is read, and why each read is safe (one-shot reads only, checked in the aar)
 *
 *  - `CameraManager.getCameraRealType()` / `getCameraModel()` (protocol20): plain field reads.
 *    The raw type is written from every camera SystemStatus push BEFORE the SDK maps it, thus it
 *    is there also when the SDK calls the camera UNKNOWN.
 *  - `AircraftHeatBeatManager2.getHeartBeatInfo()`: a field read of the last heartbeat. Its raw
 *    `Type` is the product number that `AutelProductType.find` maps; an unknown number shows
 *    here when the product type says UNKNOWN. Read only after `productConnected`, when the SDK
 *    has made that singleton (its `getInstance` makes one if none exists).
 *  - `EvoDsp.getDeviceVersionInfo`: ONE request and ONE answer (`FirmwareManager` →
 *    `BaseController.sendPacket` registers the callback, and `callbackSucc` / the timeout thread
 *    removes it). The SDK passes `FirmwareDeviceInfo$VersionBean`, which implements
 *    `DeviceVersionInfo`. Sent once per link.
 *  - `android.os.Build` and the display metrics: no aircraft traffic.
 *
 * ⚠ The version list carries SERIAL NUMBERS. Keep a log with survey lines private; do not
 * publish it.
 */
object LinkSurvey {
    private const val TAG = "LinkSurvey"

    /** After the camera enumerates (measured T+4.1 s) and the connect writes (T+4.5 s), the same
     *  moment as [AircraftSettingsDump]. */
    private const val IDENTITY_DELAY_MS = 15000L

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    @Volatile private var surveyedProduct: BaseProduct? = null

    /** One line at app start: the controller. Also in every link block, because the Debug log
     *  is usually turned on after the app starts. */
    fun logController(context: Context) {
        runCatching { AppLog.i(TAG, "survey: controller ${controllerLine(context)}") }
            .onFailure { AppLog.w(TAG, "survey: controller read failed: ${it.message}") }
    }

    /** Called from `productConnected`, before the arm sequence. Once per product. */
    fun onProductConnected(product: BaseProduct?) {
        if (product == null || product === surveyedProduct) return
        surveyedProduct = product
        val ctx = com.autel.sdksample.TestApplication.getInstance()
        runCatching {
            AppLog.i(TAG, "survey: ---- link ----")
            ctx?.let { AppLog.i(TAG, "survey: controller ${controllerLine(it)}") }
            val type = product.type
            AppLog.i(TAG, "survey: product type=${type?.name} value=${type?.value} " +
                "class=${product.javaClass.simpleName}")
            logHeartbeat()
            logCamera()
        }.onFailure { AppLog.w(TAG, "survey: link read failed: ${it.message}") }
        handler.postDelayed({ logIdentity(product) }, IDENTITY_DELAY_MS)
    }

    fun onProductDisconnected() {
        surveyedProduct = null
        handler.removeCallbacksAndMessages(null)
    }

    private fun logIdentity(product: BaseProduct) {
        if (product !== AutelProductHolder.product) return
        runCatching {
            logHeartbeat()
            logCamera()
            AppLog.i(TAG, "survey: arm gate ${AutelProductHolder.armVerdict()}")
        }.onFailure { AppLog.w(TAG, "survey: identity read failed: ${it.message}") }
        readDeviceVersions(product)
    }

    private fun logHeartbeat() {
        val hb = com.autel.AutelNet2.aircraft.flycontroller.AircraftHeatBeatManager2
            .getInstance().heartBeatInfo
        if (hb == null) { AppLog.i(TAG, "survey: heartbeat = <none yet>"); return }
        AppLog.i(TAG, "survey: heartbeat rawType=${hb.type} product=${hb.product?.name} " +
            "versionId=${hb.versionId}")
    }

    private fun logCamera() {
        val cm = com.autel.camera.protocol.protocol20.CameraManager.instance()
        AppLog.i(TAG, "survey: camera realType=${cm.cameraRealType} model=${cm.cameraModel} " +
            "sdkCamera=${AutelProductHolder.camera?.javaClass?.simpleName}")
    }

    private fun readDeviceVersions(product: BaseProduct) {
        val dsp = product.dsp as? EvoDsp
        if (dsp == null) {
            AppLog.i(TAG, "survey: versions = <no EvoDsp on ${product.javaClass.simpleName}>")
            return
        }
        runCatching {
            dsp.getDeviceVersionInfo(object :
                CallbackWithOneParam<List<com.autel.common.dsp.evo.DeviceVersionInfo>> {
                override fun onSuccess(list: List<com.autel.common.dsp.evo.DeviceVersionInfo>?) {
                    runCatching {
                        if (list.isNullOrEmpty()) { AppLog.i(TAG, "survey: versions = <empty>"); return }
                        for (v in list) {
                            AppLog.i(TAG, "survey: version component=${v.componentName} " +
                                "software=${v.software} hardware=${v.hardware} " +
                                "bootloader=${v.bootloader} serial=${v.serialNumber}")
                        }
                    }.onFailure { AppLog.w(TAG, "survey: versions unreadable: ${it.message}") }
                }
                override fun onFailure(error: AutelError?) {
                    AppLog.i(TAG, "survey: versions = <failed: ${error?.description}>")
                }
            })
        }.onFailure { AppLog.w(TAG, "survey: versions request threw: ${it.message}") }
    }

    private fun controllerLine(context: Context): String {
        val cfg = context.resources.configuration
        val dm = context.resources.displayMetrics
        return "maker=${Build.MANUFACTURER} model=${Build.MODEL} device=${Build.DEVICE} " +
            "android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT} " +
            "screen=${cfg.screenWidthDp}x${cfg.screenHeightDp}dp sw=${cfg.smallestScreenWidthDp}dp " +
            "px=${dm.widthPixels}x${dm.heightPixels} density=${dm.density}"
    }
}
