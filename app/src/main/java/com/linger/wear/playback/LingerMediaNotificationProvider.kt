package com.linger.wear.playback

import android.content.Context
import android.content.ContextWrapper
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.linger.wear.R
import com.linger.wear.core.i18n.lingerResources

class LingerMediaNotificationProvider(
    context: Context,
) : MediaNotification.Provider {

    private val localizedContext = object : ContextWrapper(context) {
        override fun getResources() = baseContext.lingerResources()
    }
    private val delegate = DefaultMediaNotificationProvider.Builder(localizedContext)
        .setChannelName(R.string.backend_playback_channel)
        .build()
        .apply { setSmallIcon(R.drawable.ic_stat_linger) }

    override fun createNotification(
        mediaSession: MediaSession,
        mediaButtonPreferences: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification = delegate.createNotification(
        mediaSession,
        mediaButtonPreferences,
        actionFactory,
        onNotificationChangedCallback,
    )

    override fun handleCustomCommand(
        mediaSession: MediaSession,
        action: String,
        extras: android.os.Bundle,
    ): Boolean = delegate.handleCustomCommand(mediaSession, action, extras)

    override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
        delegate.notificationChannelInfo
}
