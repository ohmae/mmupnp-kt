/*
 * Copyright 2026 OHMAE Ryosuke
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package net.mm2d.mmupnp.verification.android

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import net.mm2d.mmupnp.Action
import net.mm2d.mmupnp.Argument
import net.mm2d.mmupnp.ArgumentDirection
import net.mm2d.mmupnp.Device
import net.mm2d.mmupnp.StateVariable
import net.mm2d.mmupnp.Udn
import net.mm2d.mmupnp.cp.ControlPoint
import net.mm2d.mmupnp.host.DeviceDefinition
import net.mm2d.mmupnp.host.DeviceHost
import net.mm2d.mmupnp.host.ServiceDefinition

/**
 * Android 12（API 31）および Android 17（API 37）での `:mmupnp-core` 検証用最小アクティビティ。
 */
class MainActivity : Activity() {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val controlPoint: ControlPoint = ControlPoint()
    private val deviceHost: DeviceHost = DeviceHost(
        device = buildVerificationDeviceDefinition(),
    )
    private lateinit var controller: VerificationUpnpController

    private lateinit var statusText: TextView
    private lateinit var devicesText: TextView

    @SuppressLint("SetTextI18n")
    override fun onCreate(
        savedInstanceState: Bundle?,
    ) {
        super.onCreate(savedInstanceState)

        controller = VerificationUpnpController(
            controlPoint = controlPoint,
            deviceHost = deviceHost,
            createMulticastLock = {
                val wifi = applicationContext.getSystemService(WifiManager::class.java)
                wifi?.createMulticastLock("mmupnp-verification")?.let { lock ->
                    lock.setReferenceCounted(false)
                    WifiMulticastLockHandle(lock)
                }
            },
            onStatusChanged = ::updateStatus,
        )

        val padding = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        statusText = TextView(this)
        devicesText = TextView(this)

        val requestPermissionButton = Button(this).apply {
            text = "Request ACCESS_LOCAL_NETWORK"
            isEnabled = Build.VERSION.SDK_INT >= API_ANDROID_17
            setOnClickListener {
                requestPermissions(
                    arrayOf(PERMISSION_ACCESS_LOCAL_NETWORK),
                    REQUEST_CODE_LOCAL_NETWORK,
                )
            }
        }
        val startCpButton = Button(this).apply {
            text = "Start ControlPoint & M-SEARCH"
            setOnClickListener {
                scope.launch {
                    controller.startControlPoint()
                }
            }
        }
        val stopCpButton = Button(this).apply {
            text = "Stop ControlPoint"
            setOnClickListener {
                scope.launch {
                    controller.stopControlPoint()
                }
            }
        }
        val startHostButton = Button(this).apply {
            text = "Start DeviceHost"
            setOnClickListener {
                scope.launch {
                    controller.startDeviceHost()
                }
            }
        }
        val stopHostButton = Button(this).apply {
            text = "Stop DeviceHost"
            setOnClickListener {
                scope.launch {
                    controller.stopDeviceHost()
                }
            }
        }

        root.addView(statusText)
        root.addView(requestPermissionButton)
        root.addView(startCpButton)
        root.addView(stopCpButton)
        root.addView(startHostButton)
        root.addView(stopHostButton)
        root.addView(devicesText)

        setContentView(
            ScrollView(this).apply {
                addView(root)
            },
        )

        updateStatus("Ready")
        scope.launch {
            controlPoint.devices.collect { list ->
                renderDevices(list)
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_LOCAL_NETWORK) {
            updateStatus("Permission result updated")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::controller.isInitialized) {
            controller.close()
        } else {
            controlPoint.close()
            deviceHost.close()
        }
        scope.cancel()
    }

    private fun updateStatus(
        message: String,
    ) {
        val permState = if (Build.VERSION.SDK_INT >= API_ANDROID_17) {
            val granted = checkSelfPermission(PERMISSION_ACCESS_LOCAL_NETWORK) ==
                PackageManager.PERMISSION_GRANTED
            if (granted) "GRANTED" else "DENIED"
        } else {
            "N/A (API < 37)"
        }
        runOnUiThread {
            statusText.text = buildString {
                appendLine("SDK_INT: ${Build.VERSION.SDK_INT}")
                appendLine("ACCESS_LOCAL_NETWORK: $permState")
                appendLine("Status: $message")
            }
        }
    }

    private fun renderDevices(
        devices: List<Device>,
    ) {
        val summary = buildString {
            appendLine("Discovered devices: ${devices.size}")
            for (device in devices) {
                val loadedServices = device.services.count { it.description != null }
                appendLine("- ${device.friendlyName} (${device.services.size} services, SCPD=$loadedServices)")
                appendLine("  ${device.location}")
            }
        }
        runOnUiThread {
            devicesText.text = summary
        }
    }

    private fun buildVerificationDeviceDefinition(): DeviceDefinition =
        DeviceDefinition(
            udn = Udn.random(),
            deviceType = "urn:schemas-upnp-org:device:Basic:1",
            friendlyName = "mmupnp Android Verification Device",
            manufacturer = "mm2d.net",
            modelName = "AndroidVerification",
            services = listOf(
                ServiceDefinition(
                    serviceType = "urn:schemas-upnp-org:service:Echo:1",
                    serviceId = "urn:upnp-org:serviceId:Echo",
                    actions = listOf(
                        Action(
                            name = "Ping",
                            arguments = listOf(
                                Argument(
                                    name = "Message",
                                    direction = ArgumentDirection.IN,
                                    relatedStateVariableName = "Status",
                                ),
                            ),
                        ),
                    ),
                    stateVariables = listOf(
                        StateVariable(
                            name = "Status",
                            dataType = "string",
                            sendEvents = true,
                            defaultValue = "ready",
                        ),
                    ),
                ),
            ),
        )

    private companion object {
        const val API_ANDROID_17: Int = 37
        const val PERMISSION_ACCESS_LOCAL_NETWORK: String = "android.permission.ACCESS_LOCAL_NETWORK"
        const val REQUEST_CODE_LOCAL_NETWORK: Int = 1001
    }
}
