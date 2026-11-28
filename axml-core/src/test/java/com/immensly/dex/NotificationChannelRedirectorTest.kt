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
 * Exercises [NotificationChannelRedirector] against a real compiled dex (produced by
 * `javac` + `d8`), fixed at `src/test/resources/com/immensly/dex/fixture/NotifUser.dex`.
 * It's the dex form of:
 *
 * ```java
 * package com.immensly.dex.fixture;
 * public class NotifUser {
 *     public void createChannel(NotificationManager mgr, NotificationChannel channel) { mgr.createNotificationChannel(channel); }
 *     public void createChannels(NotificationManager mgr, List<NotificationChannel> channels) { mgr.createNotificationChannels(channels); }
 *     public void createGroup(NotificationManager mgr, NotificationChannelGroup group) { mgr.createNotificationChannelGroup(group); }
 *     public void createGroups(NotificationManager mgr, List<NotificationChannelGroup> groups) { mgr.createNotificationChannelGroups(groups); }
 *     public String unrelated(String s) { return s.trim(); }
 * }
 * ```
 */
class NotificationChannelRedirectorTest {

    private fun loadFixtureDex(): ByteArray =
        javaClass.getResourceAsStream("/com/immensly/dex/fixture/NotifUser.dex")!!.use { it.readBytes() }

    private fun methodCallTargets(dexBytes: ByteArray, methodName: String): List<MethodReference> {
        val dexFile = DexBackedDexFile(null, dexBytes)
        val classDef = dexFile.classes.single { it.type == "Lcom/immensly/dex/fixture/NotifUser;" }
        val method = classDef.methods.single { it.name == methodName }
        return method.implementation!!.instructions
            .filterIsInstance<Instruction35c>()
            .filter { it.referenceType == ReferenceType.METHOD }
            .map { it.reference as MethodReference }
    }

    @Test
    fun `redirect rewrites matched NotificationManager calls to NotificationChannelIsolation and leaves others untouched`() {
        val original = loadFixtureDex()
        val redirected = NotificationChannelRedirector.redirect(original)

        assertTrue(redirected.isNotEmpty())
        DexBackedDexFile(null, redirected)

        val channelCalls = methodCallTargets(redirected, "createChannel")
        assertEquals(1, channelCalls.size)
        assertEquals("Lcom/immensly/hook/NotificationChannelIsolation;", channelCalls[0].definingClass)
        assertEquals("createNotificationChannel", channelCalls[0].name)

        val channelsCalls = methodCallTargets(redirected, "createChannels")
        assertEquals("Lcom/immensly/hook/NotificationChannelIsolation;", channelsCalls[0].definingClass)
        assertEquals("createNotificationChannels", channelsCalls[0].name)

        val groupCalls = methodCallTargets(redirected, "createGroup")
        assertEquals("Lcom/immensly/hook/NotificationChannelIsolation;", groupCalls[0].definingClass)
        assertEquals("createNotificationChannelGroup", groupCalls[0].name)

        val groupsCalls = methodCallTargets(redirected, "createGroups")
        assertEquals("Lcom/immensly/hook/NotificationChannelIsolation;", groupsCalls[0].definingClass)
        assertEquals("createNotificationChannelGroups", groupsCalls[0].name)

        val unrelatedCalls = methodCallTargets(redirected, "unrelated")
        assertFalse(unrelatedCalls.any { it.definingClass == "Lcom/immensly/hook/NotificationChannelIsolation;" })
    }

    @Test
    fun `redirect returns original bytes unchanged when nothing matches`() {
        val original = loadFixtureDex()
        val redirectedOnce = NotificationChannelRedirector.redirect(original)
        val redirectedTwice = NotificationChannelRedirector.redirect(redirectedOnce)

        assertTrue(redirectedOnce.contentEquals(redirectedTwice))
    }
}
