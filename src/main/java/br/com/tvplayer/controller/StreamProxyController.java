package br.com.tvplayer.controller;

import br.com.tvplayer.model.Channel;
import br.com.tvplayer.service.ChannelService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/channels")
public class StreamProxyController {

    private static final Logger log = LoggerFactory.getLogger(StreamProxyController.class);

    private static final String DEFAULT_USER_AGENT = "VLC/3.0.20";

    private static final Duration SEGMENT_TTL = Duration.ofMinutes(5);

    private record CachedSegment(URI uri, String userAgent, Instant expiresAt) {}

    private final ChannelService channelService;
    private final HttpClient httpClient;
    private final Map<String, CachedSegment> segmentCache = new ConcurrentHashMap<>();

    public StreamProxyController(ChannelService channelService) {
        this.channelService = channelService;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @GetMapping(value = "/{id}/stream", produces = MediaType.ALL_VALUE)
    public ResponseEntity<StreamingResponseBody> proxyStream(
            @PathVariable Long id,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
            @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String accept,
            @RequestHeader(value = HttpHeaders.USER_AGENT, required = false) String userAgent) {

        Channel channel = channelService.findAll(null, null).stream()
                .filter(c -> id.equals(c.getId()))
                .findFirst()
                .orElse(null);

        if (channel == null) {
            log.warn("Proxy stream: canal {} nao encontrado", id);
            return ResponseEntity.notFound().build();
        }

        String rawUrl = channel.getStreamUrl();
        if (rawUrl == null || rawUrl.isBlank()) {
            log.warn("Proxy stream: canal {} sem streamUrl", id);
            return ResponseEntity.notFound().build();
        }

        URI targetUri;
        try {
            targetUri = URI.create(rawUrl.trim());
            validateTargetUri(targetUri);
        } catch (IllegalArgumentException ex) {
            log.warn("Proxy stream: URL invalida para canal {}: {}", id, rawUrl);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }

        String effectiveUa = DEFAULT_USER_AGENT;
        HttpResponse<InputStream> upstream = null;
        int attempts = 0;

        while (attempts < 2) {
            attempts++;
            try {
                upstream = sendUpstream(targetUri, range, accept, effectiveUa);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
            } catch (IOException ex) {
                log.warn("Proxy stream: falha ao conectar em {} (canal {}): {}", targetUri, id, ex.getMessage());
                return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
            }

            int status = upstream.statusCode();
            URI finalUri = upstream.uri();
            boolean retryableStatus = (status == 502 || status == 503 || status == 504)
                    || (status == 404 && !finalUri.equals(targetUri));

            if (retryableStatus && attempts < 2) {
                closeQuietly(upstream.body());
                log.warn("Proxy stream: {} em canal {} ({} -> {}), tentando novamente...",
                        status, id, targetUri, finalUri);
                try {
                    Thread.sleep(250);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
                }
                continue;
            }
            break;
        }

        int statusCode = upstream.statusCode();
        URI finalUri = upstream.uri();
        if (statusCode >= 400) {
            closeQuietly(upstream.body());
            log.warn("Proxy stream: origem retornou {} para canal {} (target={}, final={})",
                    statusCode, id, targetUri, finalUri);
            return ResponseEntity.status(statusCode).build();
        }

        String rawContentType = upstream.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse("");
        if (isPlaylist(rawContentType, finalUri)) {
            byte[] rewrittenBytes = rewritePlaylist(id, finalUri, effectiveUa, upstream.body())
                    .getBytes(StandardCharsets.UTF_8);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.parseMediaType("application/vnd.apple.mpegurl"));
            headers.setContentLength(rewrittenBytes.length);
            headers.setCacheControl("no-store");

            StreamingResponseBody body = out -> {
                out.write(rewrittenBytes);
                out.flush();
            };
            return ResponseEntity.status(HttpStatus.OK).headers(headers).body(body);
        }

        return streamBinaryResponse(upstream, finalUri);
    }

    @GetMapping("/{id}/segment")
    public ResponseEntity<?> proxySegment(
            @PathVariable Long id,
            @RequestParam("token") String token,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
            @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String accept) {

        cleanupExpiredSegments();
        CachedSegment entry = segmentCache.get(token);
        if (entry == null || entry.expiresAt().isBefore(Instant.now())) {
            return ResponseEntity.notFound().build();
        }

        HttpResponse<InputStream> upstream;
        try {
            upstream = sendUpstream(entry.uri(), range, accept, entry.userAgent());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        } catch (IOException ex) {
            log.warn("Proxy segment: falha no canal {} ({}): {}", id, entry.uri(), ex.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }

        int statusCode = upstream.statusCode();
        if (statusCode >= 400) {
            closeQuietly(upstream.body());
            log.warn("Proxy segment: origem retornou {} no canal {} ({})", statusCode, id, upstream.uri());
            return ResponseEntity.status(statusCode).build();
        }

        String rawContentType = upstream.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse("");
        if (isPlaylist(rawContentType, upstream.uri())) {
            String rewritten = rewritePlaylist(id, upstream.uri(), entry.userAgent(), upstream.body());
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.parseMediaType("application/vnd.apple.mpegurl"));
            headers.setCacheControl("no-store");
            return ResponseEntity.status(HttpStatus.OK).headers(headers).body(rewritten);
        }

        return streamBinaryResponse(upstream, upstream.uri());
    }

    private HttpResponse<InputStream> sendUpstream(
            URI targetUri, String range, String accept, String userAgent)
            throws IOException, InterruptedException {
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(targetUri)
                .timeout(Duration.ofSeconds(30))
                .GET()
                .header(HttpHeaders.USER_AGENT, userAgent)
                .header(HttpHeaders.ACCEPT, (accept == null || accept.isBlank()) ? "*/*" : accept);

        if (range != null && !range.isBlank()) {
            reqBuilder.header(HttpHeaders.RANGE, range);
        }

        return httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private String rewritePlaylist(Long channelId, URI baseUri, String userAgent, InputStream body) {
        String content;
        try (InputStream in = body; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            in.transferTo(out);
            content = out.toString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return "";
        }

        StringBuilder sb = new StringBuilder(content.length() + 256);
        for (String line : content.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                sb.append(line).append('\n');
                continue;
            }
            URI resolved = baseUri.resolve(trimmed);
            try {
                validateTargetUri(resolved);
                String token = UUID.randomUUID().toString();
                segmentCache.put(
                        token, new CachedSegment(resolved, userAgent, Instant.now().plus(SEGMENT_TTL)));
                sb.append("/api/channels/").append(channelId).append("/segment?token=").append(token);
            } catch (IllegalArgumentException ex) {
                sb.append(line);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private ResponseEntity<StreamingResponseBody> streamBinaryResponse(
            HttpResponse<InputStream> upstream, URI targetUri) {
        MediaType contentType = resolveContentType(
                upstream.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(null), targetUri);

        HttpHeaders responseHeaders = new HttpHeaders();
        responseHeaders.setContentType(contentType);
        upstream.headers().firstValue(HttpHeaders.ACCEPT_RANGES)
                .ifPresent(v -> responseHeaders.set(HttpHeaders.ACCEPT_RANGES, v));
        upstream.headers().firstValue(HttpHeaders.CONTENT_RANGE)
                .ifPresent(v -> responseHeaders.set(HttpHeaders.CONTENT_RANGE, v));
        upstream.headers().firstValue(HttpHeaders.CONTENT_LENGTH)
                .ifPresent(len -> {
                    try {
                        responseHeaders.setContentLength(Long.parseLong(len));
                    } catch (NumberFormatException ignored) {
                    }
                });

        StreamingResponseBody body = (OutputStream out) -> {
            try (InputStream in = upstream.body()) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    out.flush();
                }
            } catch (IOException ignored) {
            }
        };

        return ResponseEntity.status(upstream.statusCode())
                .headers(responseHeaders)
                .body(body);
    }

    private boolean isPlaylist(String contentType, URI uri) {
        String lowerCt = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (lowerCt.contains("mpegurl") || lowerCt.contains("x-mpegurl")) {
            return true;
        }
        String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);
        return path.endsWith(".m3u8");
    }

    private void cleanupExpiredSegments() {
        Instant now = Instant.now();
        segmentCache.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now));
    }

    private void validateTargetUri(URI uri) {
        String scheme = uri.getScheme();
        if (scheme == null) {
            throw new IllegalArgumentException("Missing scheme");
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if (!lowerScheme.equals("http") && !lowerScheme.equals("https")) {
            throw new IllegalArgumentException("Unsupported scheme");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Missing host");
        }
        try {
            InetAddress address = InetAddress.getByName(host);
            if (address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isAnyLocalAddress()) {
                throw new IllegalArgumentException("Disallowed local address");
            }
        } catch (IOException ex) {
            throw new IllegalArgumentException("Invalid host", ex);
        }
    }

    private MediaType resolveContentType(String upstreamHeader, URI targetUri) {
        if (upstreamHeader != null && !upstreamHeader.isBlank()) {
            try {
                return MediaType.parseMediaType(upstreamHeader.split(";")[0].trim());
            } catch (Exception ignored) {
            }
        }
        String path = targetUri.getPath() == null ? "" : targetUri.getPath().toLowerCase(Locale.ROOT);
        if (path.endsWith(".m3u8")) {
            return MediaType.parseMediaType("application/vnd.apple.mpegurl");
        }
        if (path.endsWith(".mp4")) {
            return MediaType.valueOf("video/mp4");
        }
        if (path.endsWith(".ts")) {
            return MediaType.valueOf("video/mp2t");
        }
        return MediaType.APPLICATION_OCTET_STREAM;
    }

    private void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }
}
