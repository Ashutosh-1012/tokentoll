package com.gateway.llm_gateway.ratelimit;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Repeatable-read HttpServletRequest wrapper bounded by maxRequestBytes.
 * Allows RateLimitFilter to parse and validate JSON payloads to estimate TPM
 * costs before Spring MVC's @RequestBody deserializes the same body.
 */
public class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {

    private final byte[] cachedBody;

    public CachedBodyHttpServletRequest(HttpServletRequest request, int maxRequestBytes) throws IOException {
        super(request);
        long declaredLength = request.getContentLengthLong();
        if (declaredLength > maxRequestBytes) {
            throw new PayloadTooLargeException(
                    "Request body exceeds maximum allowed size of " + maxRequestBytes + " bytes");
        }
        this.cachedBody = readBounded(request.getInputStream(), maxRequestBytes);
    }

    private byte[] readBounded(InputStream inputStream, int maxRequestBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(4096, maxRequestBytes));
        byte[] buffer = new byte[4096];
        int total = 0;
        int read;
        while ((read = inputStream.read(buffer)) != -1) {
            total += read;
            if (total > maxRequestBytes) {
                throw new PayloadTooLargeException(
                        "Request body exceeds maximum allowed size of " + maxRequestBytes + " bytes");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    public byte[] getCachedBody() {
        return cachedBody;
    }

    @Override
    public ServletInputStream getInputStream() {
        ByteArrayInputStream bais = new ByteArrayInputStream(cachedBody);
        return new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return bais.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener readListener) {
                // Synchronous buffered stream
            }

            @Override
            public int read() {
                return bais.read();
            }

            @Override
            public int read(byte[] b, int off, int len) {
                return bais.read(b, off, len);
            }
        };
    }

    @Override
    public BufferedReader getReader() {
        String enc = getCharacterEncoding();
        Charset charset = (enc != null && !enc.isBlank()) ? Charset.forName(enc) : StandardCharsets.UTF_8;
        return new BufferedReader(new InputStreamReader(getInputStream(), charset));
    }

    public static class PayloadTooLargeException extends IOException {
        public PayloadTooLargeException(String message) {
            super(message);
        }
    }
}
