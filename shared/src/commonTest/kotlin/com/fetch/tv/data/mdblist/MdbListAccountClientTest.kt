package com.fetch.tv.data.mdblist

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MdbListAccountClientTest {
    @Test
    fun onlyHttpsAddressesOnMdblistComAreShownForTheSignIn() {
        assertTrue(MdbListAccountClient.isMdbListUrl("https://mdblist.com"))
        assertTrue(MdbListAccountClient.isMdbListUrl("https://mdblist.com/device/"))
        assertTrue(MdbListAccountClient.isMdbListUrl("https://mdblist.com/device/?user_code=AB12"))
        assertFalse(MdbListAccountClient.isMdbListUrl("http://mdblist.com/device/"))
        assertFalse(MdbListAccountClient.isMdbListUrl("https://mdblist.com.evil.example/device/"))
        assertFalse(MdbListAccountClient.isMdbListUrl("https://mdblist.com:8443/device/"))
        assertFalse(MdbListAccountClient.isMdbListUrl("https://mdblist.com@evil.example/"))
        assertFalse(MdbListAccountClient.isMdbListUrl("https://evil.example/mdblist.com"))
    }
}
