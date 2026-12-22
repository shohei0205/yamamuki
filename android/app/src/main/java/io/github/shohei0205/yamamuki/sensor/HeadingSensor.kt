// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import io.github.shohei0205.yamamuki.core.Heading
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * 端末を向けている方位角(磁北基準、0〜360°)を流す。
 * 回転ベクトルセンサーを優先し、無い端末では加速度+地磁気センサーから求める。
 * どちらも無い端末では何も流さない。[samplingPeriodUs] はセンサーの値を受け取る間隔の目安(マイクロ秒)で、
 * 長いほど電池の消費が減る。横画面で表示しているときは、画面の上に当たる辺を基準にする。
 */
fun magneticHeadingUpdates(context: Context, samplingPeriodUs: Int): Flow<Double> = callbackFlow {
    val sensorManager = context.getSystemService(SensorManager::class.java)
    val rotationVector = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val magnetometer = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    // 左右の横画面を入れ替えても構成の変更は届かないので、画面の向きは値が届くたびに見る。
    val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    fun screenRotationDeg() = when (display?.rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    val matrix = FloatArray(9)
    val gravity = FloatArray(3)
    val geomagnetic = FloatArray(3)
    var hasGravity = false
    var hasGeomagnetic = false

    val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val ok = when (event.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR -> {
                    SensorManager.getRotationMatrixFromVector(matrix, event.values)
                    true
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    event.values.copyInto(gravity, endIndex = 3)
                    hasGravity = true
                    hasGeomagnetic && SensorManager.getRotationMatrix(matrix, null, gravity, geomagnetic)
                }
                Sensor.TYPE_MAGNETIC_FIELD -> {
                    event.values.copyInto(geomagnetic, endIndex = 3)
                    hasGeomagnetic = true
                    hasGravity && SensorManager.getRotationMatrix(matrix, null, gravity, geomagnetic)
                }
                else -> false
            }
            if (ok) Heading.azimuthFromRotationMatrix(matrix, screenRotationDeg())?.let { trySend(it) }
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
    }

    if (rotationVector != null) {
        sensorManager.registerListener(listener, rotationVector, samplingPeriodUs)
    } else if (accelerometer != null && magnetometer != null) {
        sensorManager.registerListener(listener, accelerometer, samplingPeriodUs)
        sensorManager.registerListener(listener, magnetometer, samplingPeriodUs)
    }
    awaitClose { sensorManager.unregisterListener(listener) }
}

/**
 * 方位の精度が低い(ずれているかもしれない)かを流す。地磁気センサー(無い端末では回転ベクトル)が知らせる
 * 精度が「低い」か「当てにならない」のとき true。センサーが無い端末では何も流さない。
 *
 * 回転ベクトルの精度は、端末によっては補正の状態を表さないため、地磁気センサーの精度を優先して使う。
 * 精度の変化の通知(onAccuracyChanged)は、最初から「当てにならない」のときは届かないので、
 * 値ごとに付いてくる精度も見る。
 */
fun headingAccuracyLowUpdates(context: Context): Flow<Boolean> = callbackFlow {
    val sensorManager = context.getSystemService(SensorManager::class.java)
    val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    fun send(accuracy: Int) {
        trySend(accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE || accuracy == SensorManager.SENSOR_STATUS_ACCURACY_LOW)
    }
    val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) = send(event.accuracy)

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = send(accuracy)
    }

    if (sensor != null) sensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    awaitClose { sensorManager.unregisterListener(listener) }
}
