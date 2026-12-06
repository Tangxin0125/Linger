package com.linger.wear.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromStream
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal suspend fun <T> OkHttpClient.readResponse(request: Request, read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!continuation.isActive) throw IOException("Request cancelled")
                        read(it)
                    }
                }
                continuation.resumeWith(result)
            }
        })
    }

private const val MAX_JSON_BYTES = 32L * 1024 * 1024

@OptIn(ExperimentalSerializationApi::class)
internal fun ResponseBody.readJson(json: Json): JsonElement {
    fun tooLarge(): Nothing = throw IOException("Server response exceeded $MAX_JSON_BYTES bytes")
    if (contentLength() > MAX_JSON_BYTES) tooLarge()
    val bounded = object : ForwardingSource(source()) {
        private var remaining = MAX_JSON_BYTES
        override fun read(sink: Buffer, byteCount: Long): Long {
            val read = super.read(sink, minOf(byteCount, remaining + 1))
            if (read > remaining) tooLarge()
            if (read > 0) remaining -= read
            return read
        }
    }.buffer()
    val charset = contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    return if (charset == Charsets.UTF_8) {
        json.decodeFromStream(JsonElement.serializer(), bounded.inputStream())
    } else {
        json.parseToJsonElement(bounded.readString(charset))
    }
}

class NetworkModule(private val context: Context) {

    private val proxySelector = object : ProxySelector() {
        private val system: ProxySelector? = ProxySelector.getDefault()

        override fun select(uri: URI): List<Proxy> {
            val host = uri.host.orEmpty()
            return if (isPrivateHost(host)) {
                listOf(Proxy.NO_PROXY)
            } else {
                system?.select(uri) ?: listOf(Proxy.NO_PROXY)
            }
        }

        override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) {
            system?.connectFailed(uri, sa, ioe)
        }
    }

    val baseClient: OkHttpClient = OkHttpClient.Builder()
        .proxySelector(proxySelector)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val routedClientLock = Any()
    private var routedClient: Pair<Network, OkHttpClient>? = null

    fun clientFor(network: Network?): OkHttpClient {
        if (network == null) return baseClient
        return synchronized(routedClientLock) {
            routedClient?.takeIf { it.first == network }?.let { return@synchronized it.second }
            baseClient.newBuilder()
                .socketFactory(network.socketFactory)
                .dns { hostname -> network.getAllByName(hostname).toList() }
                .build()
                .also { routedClient = network to it }
        }
    }

    private fun isPrivateHost(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".local")) return true
        if (!IPV4_LITERAL.matches(host) && !host.contains(':')) return false
        val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
        if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) {
            return true
        }
        val bytes = address.address
        return bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC
    }

    private companion object {
        val IPV4_LITERAL = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
    }
}

class HighBandwidthNetwork(private val context: Context) {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val guard = Any()
    private var refs = 0
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var network: Network? = null

    suspend fun acquire(): Network? {
        synchronized(guard) {
            if (refs > 0) {
                refs++
                return network
            }
        }
        directNetwork()?.let { wifi ->
            synchronized(guard) {
                if (refs > 0) {
                    refs++
                    return network
                }
                refs = 1
                network = wifi
                callback = null
            }
            return wifi
        }
        val held = request()
        synchronized(guard) {
            if (refs > 0) {
                held.callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
                refs++
                return network
            }
            refs = 1
            network = held.network
            callback = held.callback
        }
        return held.network
    }

    fun release() {
        synchronized(guard) {
            if (refs == 0) return
            refs--
            if (refs > 0) return
            callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
            callback = null
            network = null
        }
    }

    private fun directNetwork(): Network? {
        val active = connectivity.activeNetwork ?: return null
        val caps = connectivity.getNetworkCapabilities(active) ?: return null
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
        val broadband = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        return active.takeIf { broadband }
    }

    private class Held(val network: Network?, val callback: ConnectivityManager.NetworkCallback?)

    private suspend fun request(): Held = suspendCancellableCoroutine { continuation ->
        if (continuation.isCancelled) return@suspendCancellableCoroutine
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var done = false
            private fun finish(network: Network?) {
                if (done) return
                done = true
                if (continuation.isActive) {
                    continuation.resume(Held(network, this))
                } else {
                    runCatching { connectivity.unregisterNetworkCallback(this) }
                }
            }

            override fun onAvailable(network: Network) = finish(network)
            override fun onUnavailable() = finish(null)
            override fun onLost(network: Network) = finish(null)
        }
        try {
            connectivity.requestNetwork(request, callback, NETWORK_TIMEOUT_MS)
            continuation.invokeOnCancellation {
                runCatching { connectivity.unregisterNetworkCallback(callback) }
            }
        } catch (_: Exception) {
            if (continuation.isActive) continuation.resume(Held(null, null))
        }
    }

    private companion object {
        const val NETWORK_TIMEOUT_MS = 3_000
    }
}
