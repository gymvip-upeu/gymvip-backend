package com.gymvip.config.portal;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;

/** Immutable public content, verified once at startup; CI provenance is checked before image publication. */
public final class PortalBundle {
    private static final Pattern SHA = Pattern.compile("[a-f0-9]{40}");
    private static final Pattern HASH = Pattern.compile("[a-f0-9]{64}");
    private static final Pattern ASSET = Pattern.compile("assets/[a-zA-Z0-9_+-]+-[a-zA-Z0-9_-]{8,}\\.(?:js|css|jpg|jpeg|png|webp|svg|ico|woff|woff2)");
    private static final Set<String> ROOT_FILES = Set.of("index.html", "gymvip-logo.jpg", "staticwebapp.config.json");
    private static final Set<String> HEADERS = Set.of("Cache-Control", "X-Content-Type-Options", "X-Frame-Options",
        "Referrer-Policy", "Permissions-Policy", "Content-Security-Policy");
    private final String sourceSha;
    private final Set<String> routes;
    private final Map<String,String> headers;
    private final Map<String,byte[]> assets;

    private PortalBundle(String sourceSha, Set<String> routes, Map<String,String> headers, Map<String,byte[]> assets) {
        this.sourceSha = sourceSha; this.routes = Set.copyOf(routes);
        this.headers = Map.copyOf(headers); this.assets = Map.copyOf(assets);
    }
    public String sourceSha() { return sourceSha; }
    public Set<String> routes() { return routes; }
    public Map<String,String> headers() { return headers; }
    public byte[] asset(String path) { return assets.get(path); }

    public static PortalBundle load(Path root) {
        try {
            require(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(root));
            Path metadata = root.resolve("portal-manifest.json");
            require(Files.isRegularFile(metadata, LinkOption.NOFOLLOW_LINKS) && Files.size(metadata) <= 1_000_000);
            var mapper = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            JsonNode manifest = mapper.readTree(Files.readAllBytes(metadata));
            require(manifest.path("schemaVersion").isInt() && manifest.path("schemaVersion").intValue() == 1);
            require(manifest.path("sourceTreeClean").isBoolean() && manifest.path("sourceTreeClean").booleanValue());
            String sha = text(manifest, "sourceSha"); require(SHA.matcher(sha).matches());
            require(text(manifest, "apiBaseUrl").isEmpty());
            require(text(manifest, "assetCacheControl").equals("public, max-age=31536000, immutable"));
            Set<String> routes = new HashSet<>();
            require(manifest.path("routes").isArray() && manifest.path("routes").size() <= 256);
            for (JsonNode item : manifest.path("routes")) {
                require(item.isTextual()); String path = item.textValue();
                require(path.matches("/(?:[a-z0-9-]+(?:/[a-z0-9-]+)*)?")
                    && !path.matches("/(?:api|health|actuator|assets|system|error)(?:/.*)?") && routes.add(path));
            }
            require(routes.containsAll(Set.of("/", "/login", "/activar-cuenta", "/restablecer-contrasena")));
            Map<String,String> headers = new HashMap<>();
            require(manifest.path("headers").isObject());
            manifest.path("headers").fields().forEachRemaining(entry -> {
                require(HEADERS.contains(entry.getKey()) && entry.getValue().isTextual());
                String value = entry.getValue().textValue();
                require(!value.isBlank() && value.length() <= 8000 && !value.contains("\r") && !value.contains("\n"));
                headers.put(entry.getKey(), value);
            });
            require(headers.keySet().equals(HEADERS) && "no-store".equals(headers.get("Cache-Control"))
                && "nosniff".equals(headers.get("X-Content-Type-Options")) && "DENY".equals(headers.get("X-Frame-Options"))
                && headers.get("Content-Security-Policy").contains("frame-ancestors 'none'"));
            Path directory = root.resolve("dist");
            require(Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(directory));
            Set<String> diskFiles = new HashSet<>();
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.toList()) {
                    require(!Files.isSymbolicLink(path));
                    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                        require(path.equals(directory) || path.equals(directory.resolve("assets")));
                    } else {
                        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS));
                        diskFiles.add("/" + directory.relativize(path).toString().replace('\\', '/'));
                    }
                }
            }
            Map<String,byte[]> assets = new HashMap<>(); long total = 0;
            require(manifest.path("files").isArray() && manifest.path("files").size() <= 5000);
            for (JsonNode item : manifest.path("files")) {
                String path = text(item, "path"); String checksum = text(item, "sha256");
                require((ROOT_FILES.contains(path) || ASSET.matcher(path).matches()) && HASH.matcher(checksum).matches());
                require(item.path("sizeBytes").isIntegralNumber() && item.path("sizeBytes").canConvertToLong());
                long size = item.path("sizeBytes").longValue(); require(size > 0 && size <= 20_000_000);
                Path file = directory.resolve(path);
                require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) == size);
                byte[] bytes = Files.readAllBytes(file); total += bytes.length;
                require(total <= 50_000_000 && bytes.length == size
                    && HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).equals(checksum)
                    && assets.putIfAbsent("/" + path, bytes) == null);
            }
            require(assets.containsKey("/index.html"));
            require(assets.keySet().equals(diskFiles));
            return new PortalBundle(sha, routes, headers, assets);
        } catch (Exception failure) {
            throw new IllegalStateException("PORTAL_BUNDLE_REJECTED");
        }
    }
    private static String text(JsonNode node, String key) {
        require(node.path(key).isTextual()); return node.path(key).textValue();
    }
    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("PORTAL_BUNDLE_REJECTED");
    }
}
