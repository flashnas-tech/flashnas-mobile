package com.hea.cli

import com.hea.cli.mobile.client.ClientStorageCapacity
import kotlin.test.Test
import kotlin.test.assertEquals

class ClientStorageCapacityTest {
    @Test fun decimalCapacityMatchesDiskManufacturers() {
        assertEquals("994.66 GB", ClientStorageCapacity.format(994662584320L))
        assertEquals("1 TB", ClientStorageCapacity.format(1000000000000L))
        assertEquals("1 GB", ClientStorageCapacity.format(1000000000L))
        assertEquals("1.25 GB", ClientStorageCapacity.format(1250000000L))
        assertEquals("0 B", ClientStorageCapacity.format(0))
        assertEquals("9.22 EB", ClientStorageCapacity.format(Long.MAX_VALUE))
    }
    @Test fun invalidFreeCapacityDoesNotShowNegativeOrOverflowedUsage() {
        assertEquals("750 MB", ClientStorageCapacity.used(1000000000L, 250000000L))
        assertEquals("0 B", ClientStorageCapacity.used(100, 101))
        assertEquals("100 B", ClientStorageCapacity.used(100, -1))
        assertEquals("0 B", ClientStorageCapacity.used(-1, 1))
    }
}
