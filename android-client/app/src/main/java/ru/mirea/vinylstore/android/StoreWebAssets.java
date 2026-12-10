package ru.mirea.vinylstore.android;

import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class StoreWebAssets {
    private static final Set<String> ROUTES = Set.of("/", "/index.html", "/catalog", "/favorites",
            "/cart", "/account", "/orders", "/admin");
    private static final Set<String> PANEL_FILES = Set.of("/admin.html", "/admin.js", "/admin.css", "/favicon.svg");
    private static final Pattern ALBUM_ROUTE = Pattern.compile("/albums/[^/]+/?");
    private static final Pattern PUBLIC_FILE = Pattern.compile("/(assets|audio|design|fonts|frontend-assets)/[A-Za-z0-9._/-]+");
    private static final Pattern RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)", Pattern.CASE_INSENSITIVE);
    private static final Map<String, String> HEADERS = Map.of(
            "Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self'; "
                    + "img-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'self'; frame-ancestors 'none'",
            "X-Content-Type-Options", "nosniff");

    private final AssetManager assets;
    private final Uri origin;

    StoreWebAssets(AssetManager assets, Uri origin) {
        this.assets = assets;
        this.origin = origin;
    }

    boolean isStoreOrigin(Uri uri) {
        return origin.getScheme().equalsIgnoreCase(uri.getScheme())
                && origin.getHost().equalsIgnoreCase(uri.getHost())
                && port(origin) == port(uri) && uri.getUserInfo() == null;
    }

    private static int port(Uri url) {
        if (url.getPort() != -1) return url.getPort();
        return "https".equalsIgnoreCase(url.getScheme()) ? 443 : 80;
    }

    WebResourceResponse intercept(WebResourceRequest request) {
        // API requests and server uploads stay on Chromium's network stack, with same-origin cookies.
        if (!"GET".equals(request.getMethod()) || !isStoreOrigin(request.getUrl())) return null;
        String path = request.getUrl().getPath();
        if (path == null) return null;
        String route = path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        if (request.isForMainFrame() && (ROUTES.contains(route) || ALBUM_ROUTE.matcher(path).matches())) {
            path = "/index.html";
        } else if (!PANEL_FILES.contains(path) && !PUBLIC_FILE.matcher(path).matches()) {
            return null;
        }
        if (request.getUrl().getPathSegments().stream().anyMatch(part -> part.equals("..") || part.equals("."))) {
            return null;
        }
        String file = "store" + path;
        try {
            if (path.startsWith("/audio/") && path.endsWith(".mp3")) {
                String range = request.getRequestHeaders().entrySet().stream()
                        .filter(header -> "Range".equalsIgnoreCase(header.getKey()))
                        .map(Map.Entry::getValue).findFirst().orElse("");
                return audio(file, range);
            }
            String mime = mimeType(path);
            String charset = mime.startsWith("text/") || mime.equals("application/javascript") ? "UTF-8" : null;
            return new WebResourceResponse(mime, charset, 200, "OK", HEADERS, assets.open(file));
        } catch (IOException missing) {
            return null;
        }
    }

    private WebResourceResponse audio(String file, String range) throws IOException {
        AssetFileDescriptor asset = assets.openFd(file);
        long length = asset.getLength();
        var matcher = RANGE.matcher(range);
        if (!matcher.matches() || (matcher.group(1).isEmpty() && matcher.group(2).isEmpty())) {
            return new WebResourceResponse("audio/mpeg", null, 200, "OK",
                    Map.of("Accept-Ranges", "bytes", "Content-Length", Long.toString(length)), asset.createInputStream());
        }
        long start;
        long end;
        try {
            boolean suffix = matcher.group(1).isEmpty();
            start = suffix ? Math.max(0, length - Long.parseLong(matcher.group(2))) : Long.parseLong(matcher.group(1));
            end = suffix || matcher.group(2).isEmpty() ? length - 1 : Math.min(length - 1, Long.parseLong(matcher.group(2)));
        } catch (NumberFormatException invalid) {
            start = length;
            end = length - 1;
        }
        if (start > end) {
            asset.close();
            return new WebResourceResponse("audio/mpeg", null, 416, "Range Not Satisfiable",
                    Map.of("Content-Range", "bytes */" + length), null);
        }
        InputStream input = asset.createInputStream();
        if (input.skip(start) != start) {
            input.close();
            throw new IOException("Could not seek to the audio range");
        }
        long count = end - start + 1;
        return new WebResourceResponse("audio/mpeg", null, 206, "Partial Content", Map.of(
                "Accept-Ranges", "bytes", "Content-Length", Long.toString(count),
                "Content-Range", "bytes " + start + "-" + end + "/" + length), new FilterInputStream(input) {
            private long remaining = count;

            @Override public int read() throws IOException {
                if (remaining == 0) return -1;
                int value = super.read();
                if (value >= 0) remaining--;
                return value;
            }

            @Override public int read(byte[] bytes, int offset, int size) throws IOException {
                if (size == 0) return 0;
                if (remaining == 0) return -1;
                int read = super.read(bytes, offset, (int) Math.min(size, remaining));
                if (read > 0) remaining -= read;
                return read;
            }

            @Override public long skip(long size) throws IOException {
                long skipped = super.skip(Math.min(size, remaining));
                remaining -= skipped;
                return skipped;
            }

            @Override public int available() throws IOException {
                return (int) Math.min(super.available(), remaining);
            }
        });
    }

    private static String mimeType(String path) {
        return switch (path.substring(path.lastIndexOf('.') + 1)) {
            case "html" -> "text/html";
            case "css" -> "text/css";
            case "js" -> "application/javascript";
            case "svg" -> "image/svg+xml";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "ttf" -> "font/ttf";
            default -> "application/octet-stream";
        };
    }
}
