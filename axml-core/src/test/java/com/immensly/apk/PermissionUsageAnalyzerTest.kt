package com.immensly.apk

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Exercises [PermissionUsageAnalyzer] against the prebuilt `IdentifierUser.dex` test fixture
 * (see com.immensly.dex.IdentitySpoofRedirectorTest), which calls
 * TelephonyManager.getImei()/WifiInfo.getMacAddress() but touches nothing camera/location
 * related - a convenient stand-in for "an app that declares more permissions than it uses".
 */
class PermissionUsageAnalyzerTest {

    private fun fixtureDexBytes(): ByteArray =
        javaClass.getResourceAsStream("/com/immensly/dex/fixture/IdentifierUser.dex")!!.use { it.readBytes() }

    @Test
    fun `permission with a matching API reference is reported used`() {
        val results = PermissionUsageAnalyzer.analyze(
            declaredPermissions = listOf("android.permission.READ_PHONE_STATE"),
            dexFiles = listOf(fixtureDexBytes()),
        )
        assertEquals(
            listOf(PermissionUsageAnalyzer.PermissionUsage("android.permission.READ_PHONE_STATE", PermissionUsageAnalyzer.UsageStatus.USED)),
            results,
        )
    }

    @Test
    fun `permission with no matching API reference is reported likely unused`() {
        val results = PermissionUsageAnalyzer.analyze(
            declaredPermissions = listOf("android.permission.CAMERA"),
            dexFiles = listOf(fixtureDexBytes()),
        )
        assertEquals(
            listOf(PermissionUsageAnalyzer.PermissionUsage("android.permission.CAMERA", PermissionUsageAnalyzer.UsageStatus.LIKELY_UNUSED)),
            results,
        )
    }

    @Test
    fun `permission with no known API signature is reported not analyzed`() {
        val results = PermissionUsageAnalyzer.analyze(
            declaredPermissions = listOf("android.permission.INTERNET"),
            dexFiles = listOf(fixtureDexBytes()),
        )
        assertEquals(
            listOf(PermissionUsageAnalyzer.PermissionUsage("android.permission.INTERNET", PermissionUsageAnalyzer.UsageStatus.NOT_ANALYZED)),
            results,
        )
    }
}
