package org.froonn.all_in_one.feature.status.domain

/**
 * Stateful battery alert evaluator with hysteresis (+/-5%) to prevent notification spam
 * when laptop or phone battery levels hover around configured thresholds.
 */
class BatteryAlertEvaluator(
    private val hysteresisPercent: Int = DEFAULT_HYSTERESIS_PERCENT,
) {
    private val lock = Any()
    private var laptopLowLatched = false
    private var phoneHighLatched = false

    fun shouldNotifyLaptopLow(
        batteryPercent: Int,
        isCharging: Boolean,
        thresholdPercent: Int,
    ): Boolean = synchronized(lock) {
        if (isCharging || batteryPercent >= thresholdPercent + hysteresisPercent) {
            laptopLowLatched = false
            return false
        }
        if (batteryPercent <= thresholdPercent && !laptopLowLatched) {
            laptopLowLatched = true
            return true
        }
        false
    }

    fun shouldNotifyPhoneCharged(
        batteryPercent: Int,
        isCharging: Boolean,
        thresholdPercent: Int,
    ): Boolean = synchronized(lock) {
        if (!isCharging || batteryPercent <= thresholdPercent - hysteresisPercent) {
            phoneHighLatched = false
            return false
        }
        if (batteryPercent >= thresholdPercent && !phoneHighLatched) {
            phoneHighLatched = true
            return true
        }
        false
    }

    companion object {
        const val DEFAULT_HYSTERESIS_PERCENT = 5
    }
}
