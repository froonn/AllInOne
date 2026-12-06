package org.froonn.all_in_one.feature.bridge.network

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkInterfaceScannerTest {

    @Test
    fun classifiesAndroidNetworkInterfacesCorrectly() {
        assertEquals(InterfaceKind.WIFI, SystemNetworkInterfaceScanner.classifyInterface("wlan0"))
        assertEquals(InterfaceKind.HOTSPOT, SystemNetworkInterfaceScanner.classifyInterface("swlan0"))
        assertEquals(InterfaceKind.HOTSPOT, SystemNetworkInterfaceScanner.classifyInterface("ap0"))
        assertEquals(InterfaceKind.USB_TETHER, SystemNetworkInterfaceScanner.classifyInterface("rndis0"))
        assertEquals(InterfaceKind.WIREGUARD, SystemNetworkInterfaceScanner.classifyInterface("tun0"))
        assertEquals(InterfaceKind.WIREGUARD, SystemNetworkInterfaceScanner.classifyInterface("wg0"))
        assertEquals(InterfaceKind.OTHER, SystemNetworkInterfaceScanner.classifyInterface("rmnet_data0"))
    }
}
