package com.example.bluetoothchattingsystem.bridge

import android.app.Application
import android.util.Log
import info.guardianproject.arti.ArtiProxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

enum class TorState { OFF, STARTING, READY, FAILED }

/** The bundled Tor client. Everything that asks for Tor waits for it; nothing falls back to a direct connection. */
class TorProxy(private val app: Application, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(TorState.OFF)
    val state: StateFlow<TorState> = _state.asStateFlow()
    private var proxy: ArtiProxy? = null
    private var tunnel: TorTunnel? = null

    fun start() {
        if (_state.value == TorState.STARTING || _state.value == TorState.READY) return
        _state.value = TorState.STARTING
        scope.launch(Dispatchers.IO) {
            try {
                proxy = ArtiProxy.Builder(app).setSocksPort(SOCKS_PORT).setLogListener { line ->
                    if (line != null) Log.d("Tor", line)
                }.build().also { it.start() }
                // The native client opens its port before it has a circuit, so prove the way out works.
                var tries = 0
                while (isActive && _state.value == TorState.STARTING) {
                    if (runCatching { socksConnect(MqttBridge.HOST, MqttBridge.TLS_PORT, 45_000).close() }.isSuccess) {
                        _state.value = TorState.READY
                    } else if (++tries > 20) {
                        _state.value = TorState.FAILED
                    } else {
                        kotlinx.coroutines.delay(3_000)
                    }
                }
            } catch (e: Throwable) { // A missing native library is an Error, not an Exception.
                Log.e("Tor", "Could not start Tor", e)
                _state.value = TorState.FAILED
            }
        }
    }

    fun stop() {
        if (_state.value == TorState.OFF) return
        _state.value = TorState.OFF
        tunnel?.close()
        tunnel = null
        val old = proxy
        proxy = null
        scope.launch(Dispatchers.IO) { runCatching { old?.stop() } }
    }

    /** A local address that leads to [host] through Tor and TLS. Waits until Tor is ready. */
    suspend fun tunnelTo(host: String, port: Int): Int {
        state.first { it == TorState.READY }
        return withContext(Dispatchers.IO) {
            tunnel?.close()
            TorTunnel(scope, host, port) { socksConnect(host, port, 60_000) }.also { tunnel = it }.port
        }
    }

    private fun socksConnect(host: String, port: Int, timeoutMs: Int): Socket {
        val socket = Socket(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", SOCKS_PORT)))
        try {
            // Unresolved on purpose: the name must be looked up at the far end, not by this phone.
            socket.connect(InetSocketAddress.createUnresolved(host, port), timeoutMs)
            return socket
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    private companion object {
        const val SOCKS_PORT = 9050
    }
}

/** Accepts one local plain connection at a time and forwards it over an encrypted, name-checked one. */
class TorTunnel(
    scope: CoroutineScope, private val host: String, private val remotePort: Int, private val dial: () -> Socket
) : Closeable {
    private val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort

    private val job: Job = scope.launch(Dispatchers.IO) {
        while (isActive && !server.isClosed) {
            val local = runCatching { server.accept() }.getOrNull() ?: break
            launch {
                try {
                    val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(dial(), host, remotePort, true) as SSLSocket
                    tls.startHandshake()
                    if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, tls.session)) {
                        tls.close()
                        throw SSLPeerUnverifiedException("certificate is not for $host")
                    }
                    val up = launch { pipe(local, tls) }
                    pipe(tls, local)
                    up.cancel()
                } catch (e: Exception) {
                    Log.w("Tor", "Tunnel failed: $e")
                    runCatching { local.close() }
                }
            }
        }
    }

    private fun pipe(from: Socket, to: Socket) {
        try {
            val buffer = ByteArray(8192)
            val input = from.getInputStream()
            val output = to.getOutputStream()
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                output.write(buffer, 0, n)
                output.flush()
            }
        } catch (_: Exception) {
            // Either side hung up.
        } finally {
            runCatching { from.close() }
            runCatching { to.close() }
        }
    }

    override fun close() {
        runCatching { server.close() }
        job.cancel()
    }
}
