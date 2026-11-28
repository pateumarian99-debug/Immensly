package com.immensly.hook;

import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.NotificationManager;
import android.os.Build;

import java.util.List;

/**
 * {@link NotificationChannelRedirector} (in axml-core, build-time only) rewrites the
 * original app's own call-sites for {@code NotificationManager.createNotificationChannel(s)}
 * / {@code createNotificationChannelGroup(s)} to invoke the matching static method here
 * instead - same parameter shape, so no register layout changes are needed in the patched
 * bytecode.
 *
 * All this does is prefix the channel/group's user-visible name with this clone's own app
 * label before actually creating it, so when several clones of the same app are installed,
 * Android's system notification settings (which list channels per-app but can look
 * identical between clones sharing the same upstream channel names/ids) are easy to tell
 * apart at a glance. Channel *ids* are left untouched - they are already namespaced per
 * package by the OS, so there is never an actual collision to resolve, only a readability
 * problem this solves.
 */
public final class NotificationChannelIsolation {

    private static volatile String labelPrefix;

    private NotificationChannelIsolation() {}

    static void init(String label) {
        labelPrefix = label;
    }

    public static void createNotificationChannel(NotificationManager manager, NotificationChannel channel) {
        if (labelPrefix != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            renameChannel(channel);
        }
        manager.createNotificationChannel(channel);
    }

    public static void createNotificationChannels(NotificationManager manager, List<NotificationChannel> channels) {
        if (labelPrefix != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            for (NotificationChannel channel : channels) {
                renameChannel(channel);
            }
        }
        manager.createNotificationChannels(channels);
    }

    public static void createNotificationChannelGroup(NotificationManager manager, NotificationChannelGroup group) {
        NotificationChannelGroup toCreate = group;
        if (labelPrefix != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            toCreate = renamedGroup(group);
        }
        manager.createNotificationChannelGroup(toCreate);
    }

    public static void createNotificationChannelGroups(NotificationManager manager, List<NotificationChannelGroup> groups) {
        List<NotificationChannelGroup> toCreate = groups;
        if (labelPrefix != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            toCreate = new java.util.ArrayList<>(groups.size());
            for (NotificationChannelGroup group : groups) {
                toCreate.add(renamedGroup(group));
            }
        }
        manager.createNotificationChannelGroups(toCreate);
    }

    private static void renameChannel(NotificationChannel channel) {
        CharSequence existing = channel.getName();
        channel.setName(prefixed(existing));
    }

    /** Unlike {@link NotificationChannel}, {@link NotificationChannelGroup} has no setName -
     *  its name can only be set through the constructor, so a renamed replacement is built
     *  instead of mutating the original in place. */
    private static NotificationChannelGroup renamedGroup(NotificationChannelGroup group) {
        NotificationChannelGroup renamed = new NotificationChannelGroup(group.getId(), prefixed(group.getName()));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && group.getDescription() != null) {
            renamed.setDescription(group.getDescription());
        }
        return renamed;
    }

    private static CharSequence prefixed(CharSequence existing) {
        if (existing == null || existing.length() == 0) {
            return labelPrefix;
        }
        if (existing.toString().startsWith(labelPrefix + ": ")) {
            // Already prefixed (e.g. the app recreates its channels on every launch) -
            // don't keep stacking prefixes.
            return existing;
        }
        return labelPrefix + ": " + existing;
    }
}
