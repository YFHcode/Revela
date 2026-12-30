package com.revela.capture

import android.annotation.SuppressLint
import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.fitness.FitnessLocal
import com.google.android.gms.fitness.LocalRecordingClient
import com.google.android.gms.fitness.data.LocalDataType
import com.google.android.gms.fitness.data.LocalField
import com.google.android.gms.fitness.request.LocalDataReadRequest
import com.google.android.gms.tasks.Task
import com.revela.core.db.DaySignal
import com.revela.core.db.DaySignalDao
import com.revela.core.db.DaySignalEntity
import com.revela.core.model.DayKeys
import kotlinx.coroutines.suspendCancellableCoroutine
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Steps per finished day, from the recorder in Google Play services: on this
 * phone only, without an account. It counts while Revela sleeps and keeps ten
 * days, which Android would not allow an app to do with the sensor itself.
 */
class StepsCollector(
    private val context: Context,
    private val signals: () -> DaySignalDao,
    private val hasPermission: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    @SuppressLint("MissingPermission") // guarded by hasPermission()
    suspend fun collectOnce() {
        if (!hasPermission() || !isSupported(context)) return
        val client = FitnessLocal.getLocalRecordingClient(context)
        client.subscribe(LocalDataType.TYPE_STEP_COUNT_DELTA).result()

        val zone = ZoneId.systemDefault()
        val today = LocalDate.parse(DayKeys.dayKey(clock(), zone))
        val known = signals().since(today.minusDays(KEPT_DAYS).toString())
            .filter { it.kind == DaySignal.STEPS }.map { it.date }.toSet()
        for (day in (KEPT_DAYS downTo 1L).map { today.minusDays(it) }.filter { it.toString() !in known }) {
            fun start(d: LocalDate) = d.atTime(DayKeys.DAY_BOUNDARY_HOUR.toInt(), 0).atZone(zone).toEpochSecond()
            val steps = client.readData(
                LocalDataReadRequest.Builder()
                    .aggregate(LocalDataType.TYPE_STEP_COUNT_DELTA)
                    .bucketByTime(1, TimeUnit.HOURS)
                    .setTimeRange(start(day), start(day.plusDays(1)), TimeUnit.SECONDS)
                    .build(),
            ).result().buckets.flatMap { it.dataSets }.flatMap { it.dataPoints }
                .sumOf { it.getValue(LocalField.FIELD_STEPS).asInt() }
            // Nothing recorded is a day before the first subscription, not a day in bed.
            if (steps > 0) signals().upsert(listOf(DaySignalEntity(day.toString(), DaySignal.STEPS, steps.toDouble())))
        }
    }

    private suspend fun <T> Task<T>.result(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { cont.resume(it) }
        addOnFailureListener { cont.resumeWithException(it) }
        addOnCanceledListener { cont.cancel() }
    }

    companion object {
        private const val KEPT_DAYS = 9L

        fun isSupported(context: Context): Boolean = GoogleApiAvailability.getInstance()
            .isGooglePlayServicesAvailable(context, LocalRecordingClient.LOCAL_RECORDING_CLIENT_MIN_VERSION_CODE) ==
            ConnectionResult.SUCCESS
    }
}
