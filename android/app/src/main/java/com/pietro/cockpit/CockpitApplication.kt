package com.pietro.cockpit

import android.app.Application
import com.pietro.cockpit.sensors.CellularSensorBridge
import com.pietro.cockpit.sensors.FlightSensorBridge
import com.pietro.cockpit.sensors.ImuSensorBridge

class CockpitApplication : Application() {

    lateinit var flightBridge: FlightSensorBridge
        private set
    lateinit var imuBridge: ImuSensorBridge
        private set
    lateinit var cellularBridge: CellularSensorBridge
        private set

    /** True while the app is on the screen: the sensors then stay on whatever the service does. */
    @Volatile
    var onScreen = false
        set(value) {
            field = value
            imuBridge.setOnScreen(value)
        }

    /** The service turned itself off after staying still (IdleStop): it starts again when the app is opened. */
    @Volatile
    var stoppedWhenIdle = false

    override fun onCreate() {
        super.onCreate()
        flightBridge = FlightSensorBridge(applicationContext)
        imuBridge = ImuSensorBridge(applicationContext)
        cellularBridge = CellularSensorBridge(applicationContext)
    }

    fun startAllSensors() {
        flightBridge.start()
        imuBridge.start()
        cellularBridge.start()
    }

    fun stopAllSensors() {
        flightBridge.stop()
        imuBridge.stop()
        cellularBridge.stop()
    }
}
