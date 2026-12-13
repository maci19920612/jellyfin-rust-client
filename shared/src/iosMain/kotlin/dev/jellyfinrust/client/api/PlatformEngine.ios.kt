package dev.jellyfinrust.client.api

import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.darwin.Darwin

actual val platformEngine: HttpClientEngineFactory<*> = Darwin
