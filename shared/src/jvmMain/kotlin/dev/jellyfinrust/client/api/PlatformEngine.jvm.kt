package dev.jellyfinrust.client.api

import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.okhttp.OkHttp

actual val platformEngine: HttpClientEngineFactory<*> = OkHttp
