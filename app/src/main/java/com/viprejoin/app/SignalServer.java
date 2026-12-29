package com.viprejoin.app;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

/** Listens on this phone only (127.0.0.1) for the Delta script saying it is in game, kicked or frozen. */
final class SignalServer extends Thread {
    interface Listener { void onSignal(String name); }

    static final int PORT = 8765;
    private final Listener listener;
    private final ServerSocket socket;

    SignalServer(Listener listener) throws IOException {
        super("signals");
        this.listener = listener;
        this.socket = new ServerSocket(PORT, 20, InetAddress.getByName("127.0.0.1"));
        setDaemon(true);
    }

    @Override public void run() {
        while (!socket.isClosed()) {
            try (Socket client = socket.accept()) {
                client.setSoTimeout(3000);
                String line = firstLine(client.getInputStream());
                String name = line.contains(" /alive") ? "alive" : line.contains(" /kicked") ? "kicked"
                        : line.contains(" /frozen") ? "frozen" : line.contains(" /loading") ? "loading" : null;
                if (name != null) listener.onSignal(name);
                client.getOutputStream().write(("HTTP/1.1 " + (name != null ? "200 OK" : "404 Not Found")
                        + "\r\nContent-Type: text/plain\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok").getBytes("US-ASCII"));
            } catch (IOException ignored) {
                // One bad connection, or the socket was closed by quit()
            }
        }
    }

    /** Reads the whole request header but only keeps the first line. */
    private static String firstLine(InputStream in) throws IOException {
        StringBuilder text = new StringBuilder();
        int c;
        while (text.length() < 8192 && (c = in.read()) != -1) {
            text.append((char) c);
            if (text.length() >= 4 && text.substring(text.length() - 4).equals("\r\n\r\n")) break;
        }
        int end = text.indexOf("\r\n");
        return end < 0 ? text.toString() : text.substring(0, end);
    }

    void quit() {
        try { socket.close(); } catch (IOException ignored) { }
    }
}
