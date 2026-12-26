package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.CarFacts
import ai.comma.auto.model.MS_TO_KPH
import ai.comma.auto.model.MS_TO_MPH
import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.ceil

/** Explains the car the comma was last in: radar or camera, who brakes, and what that means. */
class YourCarActivity : AppCompatActivity() {
    private var shown: CarFacts? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_your_car)
        padForSystemBars(findViewById(R.id.yourCarRoot))
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        refresh()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    refresh() // the car's details can arrive a while after connecting
                    delay(REFRESH_MS)
                }
            }
        }
    }

    private fun refresh() {
        val orchestrator = CommaAutoApp.orchestrator(this)
        val car = orchestrator.settingsRepo.lastCar() ?: return
        if (car == shown) return
        shown = car
        val note = findViewById<TextView>(R.id.txtCarNote)
        note.isVisible = !car.isComplete
        note.setText(R.string.car_needs_wifi)
        findViewById<TextView>(R.id.txtCarSeen).text =
            getString(R.string.car_seen_fmt, DateFormat.getDateInstance(DateFormat.LONG).format(Date(car.seenAtMs)))
        findViewById<View>(R.id.carCard).isVisible = true

        val rows = findViewById<ViewGroup>(R.id.carRows)
        rows.removeAllViews()
        for (row in carRows(car, orchestrator.currentSettings().isMetric)) {
            val view = layoutInflater.inflate(R.layout.item_car_fact, rows, false)
            view.findViewById<TextView>(R.id.txtFactTitle).setText(row.title)
            view.findViewById<TextView>(R.id.txtFactValue).text = row.value
            view.findViewById<TextView>(R.id.txtFactDetail).text = row.detail
            rows.addView(view)
        }

        findViewById<View>(R.id.hondaCard).isVisible = car.isHonda
        val type = car.hondaType
        findViewById<TextView>(R.id.txtHondaType).apply {
            isVisible = type != null
            type?.let(::setText)
        }
    }

    private companion object {
        const val REFRESH_MS = 3_000L
    }
}

internal class CarRow(@param:StringRes val title: Int, val value: String, val detail: String)

@get:StringRes
private val CarFacts.hondaType: Int?
    get() = when {
        hasHondaFlag(CarFacts.HONDA_NIDEC) -> R.string.honda_nidec
        hasHondaFlag(CarFacts.HONDA_BOSCH_RADARLESS) -> R.string.honda_radarless
        hasHondaFlag(CarFacts.HONDA_BOSCH) -> R.string.honda_bosch
        else -> null
    }

@get:StringRes
internal val CarFacts.sensorsRes: Int
    get() = when (radarUnavailable) {
        null -> R.string.info_unknown
        true -> R.string.car_camera_only
        false -> R.string.car_radar_and_camera
    }

@get:StringRes
internal val CarFacts.speedControlRes: Int
    get() = when {
        passive == true -> R.string.car_speed_you
        openpilotLongitudinalControl == null -> R.string.info_unknown
        openpilotLongitudinalControl -> R.string.car_speed_openpilot
        else -> R.string.car_speed_car
    }

internal fun Context.carRows(car: CarFacts, isMetric: Boolean): List<CarRow> {
    fun row(@StringRes title: Int, @StringRes value: Int, @StringRes vararg details: Int) =
        CarRow(title, getString(value), details.joinToString(" ") { getString(it) })

    fun speed(ms: Double): String {
        // rounded up because it is a lowest speed, except for the noise of 32-bit numbers
        val value = ceil(ms * (if (isMetric) MS_TO_KPH else MS_TO_MPH) - 0.05).toInt()
        return getString(R.string.car_from_speed_fmt, value, getString(if (isMetric) R.string.unit_kmh else R.string.unit_mph))
    }

    val controls = car.openpilotLongitudinalControl
    val steerFrom = car.minSteerSpeed
    val engageFrom = car.minEnableSpeed
    return listOf(
        CarRow(
            R.string.car_model,
            car.model,
            when {
                car.fingerprint.isEmpty() -> getString(R.string.car_model_brand_only)
                car.fuzzyFingerprint == true -> getString(R.string.car_model_guess_fmt, car.fingerprint)
                else -> getString(R.string.car_model_fmt, car.fingerprint)
            },
        ),
        when (car.radarUnavailable) {
            null -> row(R.string.car_sensors, car.sensorsRes, R.string.car_not_told)
            true -> row(R.string.car_sensors, car.sensorsRes, R.string.car_camera_only_text)
            false -> row(R.string.car_sensors, car.sensorsRes, R.string.car_radar_text)
        },
        when {
            car.passive == true -> row(R.string.car_speed, car.speedControlRes, R.string.car_speed_you_text)
            controls == null -> row(R.string.car_speed, car.speedControlRes, R.string.car_not_told)
            controls -> row(R.string.car_speed, car.speedControlRes, R.string.car_speed_openpilot_text)
            car.alphaLongitudinalAvailable == true ->
                row(R.string.car_speed, car.speedControlRes, R.string.car_speed_car_text, R.string.car_speed_alpha_text)
            else -> row(R.string.car_speed, car.speedControlRes, R.string.car_speed_car_text)
        },
        when {
            steerFrom == null -> row(R.string.car_steer, R.string.info_unknown, R.string.car_not_told)
            steerFrom > 0 -> CarRow(R.string.car_steer, speed(steerFrom), getString(R.string.car_steer_text))
            else -> row(R.string.car_steer, R.string.car_no_limit, R.string.car_steer_any_text)
        },
        when {
            engageFrom == null -> row(R.string.car_engage, R.string.info_unknown, R.string.car_not_told)
            engageFrom > 0 -> CarRow(R.string.car_engage, speed(engageFrom), getString(R.string.car_engage_text))
            car.pcmCruise == false -> row(R.string.car_engage, R.string.car_no_limit, R.string.car_engage_any_text)
            else -> row(R.string.car_engage, R.string.car_no_limit, R.string.car_engage_car_text)
        },
        when {
            car.passive == true || controls == false -> row(R.string.car_aeb, R.string.car_aeb_unsure, R.string.car_aeb_untouched)
            controls == true && car.hasHondaFlag(CarFacts.HONDA_BOSCH_RADARLESS) ->
                row(R.string.car_aeb, R.string.car_aeb_off, R.string.car_aeb_honda_camera, R.string.car_aeb_honda)
            controls == true && car.hasHondaFlag(CarFacts.HONDA_BOSCH) ->
                row(R.string.car_aeb, R.string.car_aeb_off, R.string.car_aeb_honda_radar, R.string.car_aeb_honda)
            controls == true && car.alphaLongitudinalAvailable == true -> row(R.string.car_aeb, R.string.car_aeb_maybe_off, R.string.car_aeb_alpha)
            controls == true && car.alphaLongitudinalAvailable == false -> row(R.string.car_aeb, R.string.car_aeb_unsure, R.string.car_aeb_kept)
            else -> row(R.string.car_aeb, R.string.info_unknown, R.string.car_not_told)
        },
    )
}
