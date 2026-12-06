package org.froonn.all_in_one.feature.bridge.service

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo

class BridgeNsdAdvertiser(
    private val context: Context,
) {
    private val nsdManager: NsdManager?
        get() = context.getSystemService(NsdManager::class.java)

    private var registrationListener: NsdManager.RegistrationListener? = null

    fun register(port: Int, deviceName: String, certSha256Prefix: String) {
        unregister()
        val manager = nsdManager ?: return

        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "AllInOne-$deviceName"
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("v", "1")
            setAttribute("device", deviceName)
            setAttribute("fp", certSha256Prefix.take(16))
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                registrationListener = null
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }

        registrationListener = listener
        runCatching {
            manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            registrationListener = null
        }
    }

    fun unregister() {
        val listener = registrationListener ?: return
        registrationListener = null
        runCatching { nsdManager?.unregisterService(listener) }
    }

    companion object {
        const val SERVICE_TYPE = "_allinone._tcp."
    }
}
