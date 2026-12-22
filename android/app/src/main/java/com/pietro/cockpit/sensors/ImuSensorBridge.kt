package com.pietro.cockpit.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import uniffi.cockpit_core.ImuAxis
import uniffi.cockpit_core.ImuEngine
import uniffi.cockpit_core.ImuSnapshot
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bridge Android -> Rust per accelerometro e giroscopio ad alta frequenza.
 *
 * Riceve i campioni su un [HandlerThread] dedicato ("imu-rust") e li inoltra
 * direttamente a [ImuEngine] senza allocazioni sul hot-path, pubblicando uno
 * snapshot FFT/waveform ogni 100 ms (10 Hz).
 *
 * Con l'app fuori dallo schermo nessuno guarda il grafico: resta solo l'accelerometro,
 * a 50 Hz e consegnato a gruppi, che basta per i picchi di g e lascia dormire il processore.
 */
class ImuSensorBridge(context: Context) {

    private val sensorManager =
        context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private val engine = ImuEngine()
    private val closed = AtomicBoolean(false)

    private val _state = MutableStateFlow(engine.snapshot())
    val state: StateFlow<ImuSnapshot> = _state.asStateFlow()

    @Volatile
    private var running = false
    private var onScreen = true
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (closed.get()) return
            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> {
                    val v = event.values
                    engine.pushAccel(v[0], v[1], v[2], event.timestamp)
                }
                Sensor.TYPE_GYROSCOPE -> {
                    val v = event.values
                    engine.pushGyro(v[0], v[1], v[2])
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val snapshotTicker = object : Runnable {
        override fun run() {
            if (!running || closed.get()) return
            _state.value = engine.snapshot()
            handler?.postDelayed(this, SNAPSHOT_INTERVAL_MS)
        }
    }

    @Synchronized
    fun start() {
        if (running || closed.get()) return
        val thread = HandlerThread("imu-rust").apply { start() }
        val threadHandler = Handler(thread.looper)
        handlerThread = thread
        handler = threadHandler
        running = true

        listen(threadHandler)
    }

    @Synchronized
    fun setOnScreen(value: Boolean) {
        if (onScreen == value) return
        onScreen = value
        val target = handler ?: return
        sensorManager.unregisterListener(listener)
        target.removeCallbacks(snapshotTicker)
        listen(target)
    }

    private fun listen(target: Handler) {
        if (onScreen) {
            accelSensor?.let { registerFastest(it, target) }
            gyroSensor?.let { registerFastest(it, target) }
            target.postDelayed(snapshotTicker, SNAPSHOT_INTERVAL_MS)
        } else {
            accelSensor?.let { sensorManager.registerListener(listener, it, BACKGROUND_PERIOD_US, BACKGROUND_BATCH_US, target) }
        }
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        sensorManager.unregisterListener(listener)
        handler?.removeCallbacksAndMessages(null)
        handler = null
        handlerThread?.quitSafely()
        handlerThread = null
    }

    fun setAxis(axis: ImuAxis) {
        if (closed.get()) return
        engine.setAxis(axis)
        _state.value = engine.snapshot()
    }

    fun reset() {
        if (closed.get()) return
        engine.reset()
        _state.value = engine.snapshot()
    }

    @Synchronized
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        stop()
        engine.close()
    }

    private fun registerFastest(sensor: Sensor, targetHandler: Handler) {
        try {
            sensorManager.registerListener(
                listener,
                sensor,
                SensorManager.SENSOR_DELAY_FASTEST,
                targetHandler,
            )
        } catch (_: SecurityException) {
            // Fallback nel caso il dispositivo limiti il sampling rate > 200 Hz
            sensorManager.registerListener(
                listener,
                sensor,
                SensorManager.SENSOR_DELAY_GAME,
                targetHandler,
            )
        }
    }

    private companion object {
        const val SNAPSHOT_INTERVAL_MS = 100L
        const val BACKGROUND_PERIOD_US = 20_000
        const val BACKGROUND_BATCH_US = 5_000_000
    }
}
