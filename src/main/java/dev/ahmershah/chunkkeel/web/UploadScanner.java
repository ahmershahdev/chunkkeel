package dev.ahmershah.chunkkeel.web;

import dev.ahmershah.chunkkeel.engine.Content;
import dev.ahmershah.chunkkeel.engine.EngineException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static dev.ahmershah.chunkkeel.engine.EngineException.Kind.*;

/** Optional ClamAV clamd INSTREAM integration, using a fixed trusted service address. */
@Component
public final class UploadScanner {
    private final String host;
    private final int port;

    public UploadScanner(@Value("${chunkkeel.scanner-host}") String host, @Value("${chunkkeel.scanner-port}") int port) {
        if (port < 1 || port > 65535 || (!host.isBlank() && !host.matches("[A-Za-z0-9.:-]{1,253}"))) {
            throw new IllegalArgumentException("Invalid scanner configuration");
        }
        this.host = host;
        this.port = port;
    }

    public boolean enabled() { return !host.isBlank(); }

    public void scan(InputStream source) throws IOException {
        if (!enabled()) return;
        try (var socket = new Socket()) {
            Thread deadline = Thread.startVirtualThread(() -> {
                try {
                    Thread.sleep(30_000);
                    socket.close();
                } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                catch (IOException ignored) { }
            });
            try {
                socket.connect(new InetSocketAddress(host, port), 3_000);
                socket.setSoTimeout(15_000);
                var output = new DataOutputStream(socket.getOutputStream());
                output.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
                byte[] part;
                long sent = 0;
                while ((part = source.readNBytes(64 * 1024)).length > 0) {
                    sent += part.length;
                    if (sent > Content.MAX_OBJECT_BYTES) throw new EngineException(TOO_LARGE, "File exceeds scanner size limit");
                    output.writeInt(part.length);
                    output.write(part);
                }
                output.writeInt(0);
                output.flush();
                var response = new java.io.ByteArrayOutputStream();
                int value;
                var scannerInput = socket.getInputStream();
                while ((value = scannerInput.read()) != -1 && value != 0 && value != '\n') {
                    if (response.size() >= 1024) throw new EngineException(UNAVAILABLE, "Malformed malware scanner verdict");
                    response.write(value);
                }
                if (value == -1) throw new EngineException(UNAVAILABLE, "Incomplete malware scanner verdict");
                String result = response.toString(StandardCharsets.US_ASCII).strip();
                if (result.equals("stream: OK")) return;
                if (result.endsWith(" FOUND")) throw new EngineException(INVALID, "Upload rejected by the malware scanner");
                throw new EngineException(UNAVAILABLE, "Malware scanner did not return a clean verdict");
            } finally { deadline.interrupt(); }
        } catch (EngineException ex) { throw ex; }
        catch (IOException ex) { throw new EngineException(UNAVAILABLE, "Malware scanner is unavailable. Retry when scanner health is restored"); }
    }
}
