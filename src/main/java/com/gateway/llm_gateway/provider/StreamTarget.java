package com.gateway.llm_gateway.provider;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Wraps SseEmitter to enforce the critical streaming failover boundary:
 *
 *   "Failover is allowed ONLY before the first chunk reaches the client."
 *
 * HOW IT WORKS:
 * - Before any chunk is sent (hasSentFirstChunk() == false), an upstream failure
 *   throws ProviderException to the ProviderRouter, which silently switches to
 *   the next backup provider without the client ever knowing.
 * - As soon as sendChunk() succeeds for the first token, firstChunkSent becomes true.
 *   After that point, if the upstream stream breaks mid-response, we CANNOT switch
 *   providers (that would stitch two unrelated answers together). Instead we emit
 *   an SSE error event and complete the stream cleanly.
 * - Client disconnects (IOException during send) mark clientDisconnected=true so
 *   adapters immediately close the upstream HTTP stream and stop wasting tokens.
 */
public class StreamTarget {

    private final SseEmitter emitter;
    private final AtomicBoolean firstChunkSent = new AtomicBoolean(false);
    private final AtomicBoolean clientDisconnected = new AtomicBoolean(false);
    private final AtomicBoolean completed = new AtomicBoolean(false);

    public StreamTarget(SseEmitter emitter) {
        this.emitter = emitter;
    }

    /**
     * Sends a single token/delta chunk to the client.
     * Marks firstChunkSent=true upon successful write.
     */
    public void sendChunk(String data) throws IOException {
        try {
            emitter.send(SseEmitter.event().data(data));
            firstChunkSent.set(true);
        } catch (IOException | IllegalStateException e) {
            clientDisconnected.set(true);
            throw new IOException("Client disconnected while writing SSE chunk", e);
        }
    }

    /**
     * Sends the terminal [DONE] frame and closes the SseEmitter cleanly.
     */
    public void complete() {
        if (completed.compareAndSet(false, true)) {
            try {
                emitter.send(SseEmitter.event().data("[DONE]"));
                emitter.complete();
            } catch (Exception ignored) {
                // Client already disconnected
            }
        }
    }

    /**
     * Handles a mid-stream provider error after chunk 1 has already been sent.
     */
    public void failMidStream(String message) {
        if (completed.compareAndSet(false, true)) {
            try {
                String safeMsg = message == null ? "Upstream stream interrupted" : message.replace("\"", "'");
                emitter.send(SseEmitter.event()
                        .name("error")
                        .data("{\"error\":{\"type\":\"provider_error\",\"message\":\"" + safeMsg + "\"}}"));
                emitter.complete();
            } catch (Exception ignored) {
                // Client already disconnected
            }
        }
    }

    public boolean hasSentFirstChunk() {
        return firstChunkSent.get();
    }

    public boolean isClientDisconnected() {
        return clientDisconnected.get();
    }

    public void markClientDisconnected() {
        clientDisconnected.set(true);
    }
}
