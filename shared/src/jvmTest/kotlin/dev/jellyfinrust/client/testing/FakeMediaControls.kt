package dev.jellyfinrust.client.testing

import dev.jellyfinrust.client.playback.MediaControls
import dev.jellyfinrust.client.playback.NowPlaying
import dev.jellyfinrust.client.playback.RemoteCommand

/** Media controls that record what they are shown; [send] is the user pressing something in them. */
class FakeMediaControls : MediaControls {
    val shown = java.util.concurrent.CopyOnWriteArrayList<NowPlaying>()
    @Volatile
    var opened = 0
    @Volatile
    var closed = 0
    @Volatile
    private var onCommand: ((RemoteCommand) -> Unit)? = null

    fun send(command: RemoteCommand) = onCommand?.invoke(command)

    override fun open(onCommand: (RemoteCommand) -> Unit): MediaControls.Session {
        opened++
        this.onCommand = onCommand
        return object : MediaControls.Session {
            override fun update(now: NowPlaying) { shown += now }
            override fun close() { closed++ }
        }
    }
}
