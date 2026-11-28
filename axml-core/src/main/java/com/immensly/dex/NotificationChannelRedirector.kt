package com.immensly.dex

/**
 * Redirects `NotificationManager.createNotificationChannel(s)` call-sites in an app's own
 * classes*.dex (including any bundled androidx NotificationManagerCompat code, since that
 * ultimately calls the same framework method from its own compiled bytecode) to matching
 * static wrappers on the injected `com.immensly.hook.NotificationChannelIsolation` class,
 * which prefix the channel's display name with this clone's own app label before creating
 * it. See [DexCallSiteRedirector] for the engine.
 */
object NotificationChannelRedirector {

    private const val ISOLATION_CLASS = "Lcom/immensly/hook/NotificationChannelIsolation;"
    private const val NOTIFICATION_MANAGER = "Landroid/app/NotificationManager;"

    private val targets = listOf(
        DexCallSiteRedirector.Target(
            NOTIFICATION_MANAGER, "createNotificationChannel",
            listOf("Landroid/app/NotificationChannel;"), "V",
            ISOLATION_CLASS, "createNotificationChannel", false,
        ),
        DexCallSiteRedirector.Target(
            NOTIFICATION_MANAGER, "createNotificationChannels",
            listOf("Ljava/util/List;"), "V",
            ISOLATION_CLASS, "createNotificationChannels", false,
        ),
        DexCallSiteRedirector.Target(
            NOTIFICATION_MANAGER, "createNotificationChannelGroup",
            listOf("Landroid/app/NotificationChannelGroup;"), "V",
            ISOLATION_CLASS, "createNotificationChannelGroup", false,
        ),
        DexCallSiteRedirector.Target(
            NOTIFICATION_MANAGER, "createNotificationChannelGroups",
            listOf("Ljava/util/List;"), "V",
            ISOLATION_CLASS, "createNotificationChannelGroups", false,
        ),
    )

    /** Returns the patched dex bytes, or the original bytes unchanged if nothing matched. */
    fun redirect(dexBytes: ByteArray): ByteArray = DexCallSiteRedirector.redirect(dexBytes, targets)
}
