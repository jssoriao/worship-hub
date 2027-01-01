package dev.jssoriao.worshiphub.app.audio

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.jssoriao.worshiphub.app.PlayerModel
import dev.jssoriao.worshiphub.app.WorshipHubApp

/**
 * The lock screen, the notification, headsets and watches: a media session for the open song. The service keeps playing
 * while the app is in the background (it is a foreground service while the song plays) and shows the system's media
 * controls: play, pause, back and forward 5 s, and seeking.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = (application as WorshipHubApp).model.player
        session = MediaSession.Builder(this, SessionPlayer(player)).setCallback(Policy()).build()
    }

    /** Who may control the session: this app and the system's trusted controllers keep everything; any other app may only play, pause and seek. */
    private inner class Policy : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val builder = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            if (!ControllerPolicy.fullAccess(controller.isTrusted, controller.packageName, packageName)) {
                builder.setAvailablePlayerCommands(ControllerPolicy.limited())
            }
            return builder.build()
        }
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        // swiped away while paused: nothing to keep going
        if (session?.player?.isPlaying != true) stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}

/** The open song as the media session sees it; commands go to [PlayerModel]. */
@OptIn(UnstableApi::class)
class SessionPlayer(private val model: PlayerModel) : SimpleBasePlayer(Looper.getMainLooper()) {
    init {
        model.onChange = { invalidateState() }
    }

    override fun getState(): State {
        val song = model.song
        val ready = model.phase == PlayerModel.Phase.Ready
        val commands = Player.Commands.Builder()
            .addAll(*ControllerPolicy.LIMITED)
            .addAll(Player.COMMAND_STOP, Player.COMMAND_RELEASE)
            .build()
        val builder = State.Builder()
            .setAvailableCommands(commands)
            .setSeekBackIncrementMs(5_000)
            .setSeekForwardIncrementMs(5_000)
            .setPlayWhenReady(model.isPlaying, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (song == null) Player.STATE_IDLE else if (ready) Player.STATE_READY else Player.STATE_BUFFERING)
        if (song != null) {
            val metadata = MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist).build()
            builder.setPlaylist(
                listOf(
                    MediaItemData.Builder(song.id)
                        .setMediaItem(MediaItem.Builder().setMediaId(song.id).setMediaMetadata(metadata).build())
                        .setMediaMetadata(metadata)
                        .setDurationUs((model.duration * 1_000_000).toLong())
                        .setIsSeekable(true)
                        .build(),
                ),
            )
            builder.setContentPositionMs(
                PositionSupplier.getExtrapolating((model.engine.position * 1000).toLong(), if (model.isPlaying) model.engine.tempo.toFloat() else 0f),
            )
        }
        return builder.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) model.play() else model.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_BACK -> model.skip(-5.0)
            Player.COMMAND_SEEK_FORWARD -> model.skip(5.0)
            else -> model.seek(positionMs / 1000.0)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        model.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        model.onChange = null
        return Futures.immediateVoidFuture()
    }
}

/** Which commands a controller of the media session gets. Pure, so it is tested. */
object ControllerPolicy {
    /** What any app may do: play, pause, seek, and read what is playing. */
    val LIMITED = intArrayOf(
        Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
        Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_METADATA,
    )
    fun fullAccess(isTrusted: Boolean, controllerPackage: String, ownPackage: String) = isTrusted || controllerPackage == ownPackage
    fun limited(): Player.Commands = Player.Commands.Builder().addAll(*LIMITED).build()
}
