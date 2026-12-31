package dev.jellyfinrust.client

import kotlinx.coroutines.runBlocking

/**
 * A JVM shutdown hook that lets pending work (a sign-out's server call) finish, then closes the
 * database and connections. It runs however the app quits: closing the window, Cmd+Q, or System.exit.
 */
fun pendingWorkShutdownHook(graph: AppGraph, timeoutMs: Long = graph.timeouts.exitWaitMs): Thread =
    Thread(
        {
            runBlocking { graph.finishPendingWork(timeoutMs) }
            graph.close()
        },
        "finish-pending-work",
    )
