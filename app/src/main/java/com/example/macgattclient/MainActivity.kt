package com.example.macgattclient

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var bluetoothStatusIcon: ImageView
    private lateinit var connectButton: MaterialButton

    // Telemetry display widgets
    private lateinit var speedValueText: TextView
    private lateinit var speedProgressBar: LinearProgressIndicator
    private lateinit var rpmValueText: TextView
    private lateinit var rpmProgressBar: LinearProgressIndicator
    private lateinit var fuelValueText: TextView
    private lateinit var fuelProgressBar: LinearProgressIndicator
    private lateinit var tempValueText: TextView
    private lateinit var tempProgressBar: LinearProgressIndicator

    // GPS Navigation widgets
    private lateinit var gpsInputEditText: EditText
    private lateinit var gpsSendButton: MaterialButton
    private lateinit var gpsStatusText: TextView

    // Infotainment Radio widgets
    private lateinit var radioFreqText: TextView
    private lateinit var radioSlider: Slider

    private lateinit var bleClient: GattClientWrapper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusTextView)
        bluetoothStatusIcon = findViewById(R.id.bluetoothStatusIcon)
        connectButton = findViewById(R.id.connectButton)

        // Initialize telemetry views
        speedValueText = findViewById(R.id.speedValueTextView)
        speedProgressBar = findViewById(R.id.speedProgressBar)
        rpmValueText = findViewById(R.id.rpmValueTextView)
        rpmProgressBar = findViewById(R.id.rpmProgressBar)
        fuelValueText = findViewById(R.id.fuelValueTextView)
        fuelProgressBar = findViewById(R.id.fuelProgressBar)
        tempValueText = findViewById(R.id.tempValueTextView)
        tempProgressBar = findViewById(R.id.tempProgressBar)

        // Initialize GPS views
        gpsInputEditText = findViewById(R.id.gpsInputEditText)
        gpsSendButton = findViewById(R.id.gpsSendButton)
        gpsStatusText = findViewById(R.id.gpsStatusTextView)

        // Initialize Radio views
        radioFreqText = findViewById(R.id.radioFreqTextView)
        radioSlider = findViewById(R.id.radioSlider)

        // Initialize GattClientWrapper
        bleClient = GattClientWrapper(
            context = this,
            onDataReceived = { data ->
                runOnUiThread {
                    parseAndDisplayTelemetry(data)
                }
            },
            onStatusChanged = { status ->
                runOnUiThread {
                    updateStatusUI(status)
                }
            },
            onWriteSuccess = { type, value ->
                runOnUiThread {
                    if (type == "GPS") {
                        gpsStatusText.text = "Maps API Connected location set '$value'"
                    } else if (type == "RADIO") {
                        Log.d("MainActivity", "Radio write confirmed frequency: $value MHz")
                    }
                }
            }
        )

        // listener for connection button
        connectButton.setOnClickListener {
            if (bleClient.isConnected()) {
                bleClient.stopClientPipeline()
            } else {
                checkPermissionsAndStart()
            }
        }

        // listener for GPS send button
        gpsSendButton.setOnClickListener {
            val destination = gpsInputEditText.text.toString().trim()
            if (destination.isNotEmpty()) {
                if (bleClient.isConnected()) {
                    bleClient.writeGpsLocation(destination)
                } else {
                    gpsStatusText.text = "Error: Not connected to GATT server"
                }
            } else {
                gpsInputEditText.error = "Please enter a destination"
            }
        }

        // Update local frequency text as slider slides
        radioSlider.addOnChangeListener { _, value, _ ->
            radioFreqText.text = String.format(Locale.US, "%.1f", value)
        }

        // Write the frequency to GATT Server ONLY when user stops moving the slider
        radioSlider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
            }

            override fun onStopTrackingTouch(slider: Slider) {
                val frequencyStr = String.format(Locale.US, "%.1f", slider.value)
                if (bleClient.isConnected()) {
                    bleClient.writeRadioFrequency(frequencyStr)
                } else {
                    Log.w("MainActivity", "Cannot write frequency: Not connected")
                }
            }
        })

        // Auto start scanning on launch
        checkPermissionsAndStart()
    }

    private fun updateStatusUI(status: String) {
        statusText.text = status
        
        val isConnected = status.contains("Connected", ignoreCase = true) || status.contains("Paired", ignoreCase = true)
        
        if (isConnected) {
            connectButton.text = "Disconnect"
            connectButton.setBackgroundColor(getColor(R.color.accent_red))
            bluetoothStatusIcon.setColorFilter(getColor(R.color.secondary))
        } else {
            connectButton.text = "Connect"
            connectButton.setBackgroundColor(getColor(R.color.primary))
            bluetoothStatusIcon.setColorFilter(getColor(R.color.text_secondary))
        }
    }

    private fun parseAndDisplayTelemetry(payload: String) {
        try {
            val metrics = payload.split(",").associate {
                val pairs = it.split(":")
                pairs[0] to pairs[1]
            }

            val speed = metrics["SPEED"]
            val rpm = metrics["RPM"]
            val fuel = metrics["FUEL"]
            val temp = metrics["TEMP"]

            speed?.toIntOrNull()?.let { speedVal ->
                speedValueText.text = speedVal.toString()
                speedProgressBar.progress = speedVal
            }

            rpm?.toIntOrNull()?.let { rpmVal ->
                rpmValueText.text = "$rpmVal RPM"
                rpmProgressBar.progress = rpmVal
            }

            fuel?.toIntOrNull()?.let { fuelVal ->
                fuelValueText.text = "$fuelVal %"
                fuelProgressBar.progress = fuelVal
                
                // Fuel Warning
                if (fuelVal < 15) {
                    fuelProgressBar.setIndicatorColor(getColor(R.color.accent_red))
                } else {
                    fuelProgressBar.setIndicatorColor(getColor(R.color.secondary))
                }
            }

            temp?.toIntOrNull()?.let { tempVal ->
                tempValueText.text = "$tempVal °C"
                tempProgressBar.progress = tempVal

                // Hot Temperature Warning
                if (tempVal > 100) {
                    tempProgressBar.setIndicatorColor(getColor(R.color.accent_red))
                } else {
                    tempProgressBar.setIndicatorColor(getColor(R.color.accent_blue))
                }
            }
        } catch (e: Exception) {
            Log.e("MainActivity", "Error parsing incoming telemetry data: $payload", e)
        }
    }

    private fun checkPermissionsAndStart() {
        val requiredPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val missingPermissions = requiredPermissions.filter {
            ActivityCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missingPermissions.toTypedArray(), 101)
        } else {
            bleClient.startClientPipeline()
        }
    }

    override fun onRequestPermissionsResult(rc: Int, perms: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(rc, perms, results)
        if (rc == 101 && results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) {
            bleClient.startClientPipeline()
        } else {
            statusText.text = "Permissions rejected. Scan failed."
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        bleClient.stopClientPipeline()
    }
}
