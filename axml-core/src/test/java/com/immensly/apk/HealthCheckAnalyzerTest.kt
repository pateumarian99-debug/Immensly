package com.immensly.apk

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Exercises [HealthCheckAnalyzer] against the prebuilt `IdentifierUser.dex` test fixture,
 * which references TelephonyManager/WifiInfo only - none of the risk signals below - so it's
 * a convenient "clean" APK to assert no false positives, plus the dex-count-based finding.
 */
class HealthCheckAnalyzerTest {

    private fun fixtureDexBytes(): ByteArray =
        javaClass.getResourceAsStream("/com/immensly/dex/fixture/IdentifierUser.dex")!!.use { it.readBytes() }

    @Test
    fun `app with none of the known risk signals reports no findings for a single dex`() {
        val findings = HealthCheckAnalyzer.analyze(listOf(fixtureDexBytes()))
        assertEquals(emptyList(), findings)
    }

    @Test
    fun `multiple dex files are reported as an informational multidex finding`() {
        val findings = HealthCheckAnalyzer.analyze(listOf(fixtureDexBytes(), fixtureDexBytes()))
        assertEquals(1, findings.size)
        assertEquals(HealthCheckAnalyzer.Severity.INFO, findings.single().severity)
        assertTrue(findings.single().title.contains("Multidex"))
    }
}
