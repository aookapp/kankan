package app.kankantv.player;

import android.net.Network;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import javax.net.SocketFactory;

/** One bound TCP connection for an approved, numeric carrier RTSP endpoint. */
final class RtspSockets extends SocketFactory implements Closeable {
    interface BooleanSupplier { boolean getAsBoolean(); }
    private static final int PORT = 554;
    private final Network network;
    private final InetAddress peer;
    private final BooleanSupplier allowed;
    private Socket active;
    private boolean closed;

    RtspSockets(Network network, InetAddress peer, BooleanSupplier allowed) {
        this.network = network;
        this.peer = peer;
        this.allowed = allowed;
    }

    // Parse only canonical dotted IPv4. No hostname lookup, credentials or arbitrary ports.
    static InetAddress endpoint(String url) {
        if (url == null || url.length() > 8192) return null;
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (!"rtsp".equalsIgnoreCase(uri.getScheme()) || host == null ||
                    uri.getRawFragment() != null || uri.getRawUserInfo() != null ||
                    !(host.equals(uri.getRawAuthority()) || (host + ":" + PORT).equals(uri.getRawAuthority())))
                return null;
            String[] parts = host.split("\\.", -1);
            if (parts.length != 4) return null;
            byte[] bytes = new byte[4];
            for (int i = 0; i < 4; i++) bytes[i] = (byte) Integer.parseInt(parts[i]);
            InetAddress ip = InetAddress.getByAddress(bytes);
            return host.equals(ip.getHostAddress()) ? ip : null;
        } catch (IllegalArgumentException | IOException ignored) {
            return null;
        }
    }

    private static IOException denied() { return new IOException("Unsupported RTSP destination"); }

    @Override public Socket createSocket(String host, int port) throws IOException {
        if (port != PORT || !peer.getHostAddress().equals(host) || !allowed.getAsBoolean()) throw denied();
        Socket socket = new Socket(Proxy.NO_PROXY) {
            @Override public OutputStream getOutputStream() throws IOException {
                return controls(super.getOutputStream(), peer, allowed);
            }
        };
        boolean success = false;
        try {
            synchronized (this) {
                if (closed || (active != null && !active.isClosed())) throw denied();
                active = socket;
            }
            network.bindSocket(socket);
            if (!allowed.getAsBoolean()) throw denied();
            socket.connect(new InetSocketAddress(peer, PORT), 3500);
            if (!allowed.getAsBoolean()) throw denied();
            success = true;
            return socket;
        } finally {
            if (!success) socket.close();
        }
    }

    @Override public Socket createSocket() throws IOException { throw denied(); }
    @Override public Socket createSocket(InetAddress ip, int port) throws IOException { throw denied(); }
    @Override public Socket createSocket(String host, int port, InetAddress local, int bind) throws IOException { throw denied(); }
    @Override public Socket createSocket(InetAddress ip, int port, InetAddress local, int bind) throws IOException { throw denied(); }

    @Override public synchronized void close() {
        closed = true;
        if (active != null) try { active.close(); } catch (IOException ignored) {}
    }

    // Media3 1.9.4 sends each control message in a single write. Redirects and
    // SDP control URLs can reuse that socket without going through createSocket.
    static OutputStream controls(OutputStream out, InetAddress peer, BooleanSupplier allowed) {
        return new OutputStream() {
            @Override public void write(int value) throws IOException { throw denied(); }
            @Override public void write(byte[] data, int offset, int size) throws IOException {
                if (size > 16384 || !allowed.getAsBoolean()) throw denied();
                String message = new String(data, offset, size, StandardCharsets.UTF_8);
                if (size < 4 || message.indexOf("\r\n\r\n") != message.length() - 4) throw denied();
                String[] lines = message.split("\r\n");
                if (lines.length < 2) throw denied();
                // Media3 can reply to server-initiated messages with 405.
                if (!lines[0].startsWith("RTSP/1.0 405 ")) {
                    String[] request = lines[0].split(" ", -1);
                    if (request.length != 3 || !"RTSP/1.0".equals(request[2]) ||
                            !peer.equals(endpoint(request[1]))) throw denied();
                }
                for (int i = 1; i < lines.length; i++) {
                    int colon = lines[i].indexOf(':');
                    if (colon <= 0) throw denied();
                    String key = lines[i].substring(0, colon).trim();
                    if (key.equalsIgnoreCase("Authorization") || key.equalsIgnoreCase("Proxy-Authorization"))
                        throw denied();
                }
                out.write(data, offset, size);
            }
        };
    }
}
