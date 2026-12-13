package dev.jellyfinrust.client

import kotlinx.coroutines.runBlocking

/**
 * A JVM shutdown hook that lets pending work (a sign-out's server call) finish. It runs however the
 * app quits: closing the window, Cmd+Q, or System.exit.
 */
fun pendingWorkShutdownHook(graph: AppGraph, timeoutMs: Long = 5_000): Thread =
    Thread({ runBlocking { graph.finishPendingWork(timeoutMs) } }, "finish-pending-work")
