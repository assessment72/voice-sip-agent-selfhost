package io.github.sparkcyf.voicesipagent.app

import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/** Plain sockets with TCP_NODELAY; OkHttp layers TLS for the WSS connection on top. */
internal object NoDelaySocketFactory : SocketFactory() {
    private val delegate: SocketFactory = getDefault()

    private fun Socket.noDelay(): Socket = apply { tcpNoDelay = true }

    override fun createSocket(): Socket = delegate.createSocket().noDelay()
    override fun createSocket(host: String, port: Int): Socket = delegate.createSocket(host, port).noDelay()
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        delegate.createSocket(host, port, localHost, localPort).noDelay()
    override fun createSocket(host: InetAddress, port: Int): Socket = delegate.createSocket(host, port).noDelay()
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        delegate.createSocket(address, port, localAddress, localPort).noDelay()
}
