package com.immensly.dex

import com.android.tools.smali.dexlib2.ReferenceType
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction35c
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Exercises [IdentitySpoofRedirector] against a real compiled dex (produced by `javac`
 * + `d8`, not hand-crafted), fixed at
 * `src/test/resources/com/immensly/dex/fixture/IdentifierUser.dex`. It's the dex form of:
 *
 * ```java
 * package com.immensly.dex.fixture;
 * public class IdentifierUser {
 *     public String readImei(TelephonyManager tm) { return tm.getImei(); }
 *     public String readMac(WifiInfo info) { return info.getMacAddress(); }
 *     public String readAndroidId(ContentResolver r) { return Settings.Secure.getString(r, Settings.Secure.ANDROID_ID); }
 *     public String readSerial() { return Build.getSerial(); }
 *     public String unrelated(String s) { return s.trim(); }
 * }
 * ```
 */
class IdentitySpoofRedirectorTest {

    private fun loadFixtureDex(): ByteArray =
        javaClass.getResourceAsStream("/com/immensly/dex/fixture/IdentifierUser.dex")!!.use { it.readBytes() }

    private fun methodCallTargets(dexBytes: ByteArray, methodName: String): List<MethodReference> {
        val dexFile = DexBackedDexFile(null, dexBytes)
        val classDef = dexFile.classes.single { it.type == "Lcom/immensly/dex/fixture/IdentifierUser;" }
        val method = classDef.methods.single { it.name == methodName }
        return method.implementation!!.instructions
            .filterIsInstance<Instruction35c>()
            .filter { it.referenceType == ReferenceType.METHOD }
            .map { it.reference as MethodReference }
    }

    @Test
    fun `redirect rewrites matched getters to IdentitySpoof and leaves others untouched`() {
        val original = loadFixtureDex()
        val redirected = IdentitySpoofRedirector.redirect(original)

        assertTrue(redirected.isNotEmpty())
        // Still a loadable dex.
        DexBackedDexFile(null, redirected)

        val imeiCalls = methodCallTargets(redirected, "readImei")
        assertEquals(1, imeiCalls.size)
        assertEquals("Lcom/immensly/hook/IdentitySpoof;", imeiCalls[0].definingClass)
        assertEquals("getImei", imeiCalls[0].name)

        val macCalls = methodCallTargets(redirected, "readMac")
        assertEquals("Lcom/immensly/hook/IdentitySpoof;", macCalls[0].definingClass)
        assertEquals("getMacAddress", macCalls[0].name)

        val androidIdCalls = methodCallTargets(redirected, "readAndroidId")
        assertEquals("Lcom/immensly/hook/IdentitySpoof;", androidIdCalls[0].definingClass)
        assertEquals("getSecureString", androidIdCalls[0].name)

        val serialCalls = methodCallTargets(redirected, "readSerial")
        assertEquals("Lcom/immensly/hook/IdentitySpoof;", serialCalls[0].definingClass)
        assertEquals("getSerial", serialCalls[0].name)

        // Unrelated calls (String.trim()) must not be touched.
        val unrelatedCalls = methodCallTargets(redirected, "unrelated")
        assertFalse(unrelatedCalls.any { it.definingClass == "Lcom/immensly/hook/IdentitySpoof;" })
    }

    @Test
    fun `redirect returns original bytes unchanged when nothing matches`() {
        // A trivial dex with no target call-sites: re-running over an already-redirected
        // fixture's output should be a no-op (every matched call now points at
        // IdentitySpoof, which isn't itself a redirection target).
        val original = loadFixtureDex()
        val redirectedOnce = IdentitySpoofRedirector.redirect(original)
        val redirectedTwice = IdentitySpoofRedirector.redirect(redirectedOnce)

        assertTrue(redirectedOnce.contentEquals(redirectedTwice))
    }
}
