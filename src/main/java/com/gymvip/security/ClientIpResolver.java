package com.gymvip.security;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** Requires raw servlet peer addresses; only explicitly configured numeric proxy peers may forward IPs. */
@Component
public class ClientIpResolver {
    private final Set<String> trustedProxies;
    @Autowired(required = false) private Environment environment;

    public ClientIpResolver(@Value("${auth.rate-limit.trusted-proxies:${AUTH_TRUSTED_PROXIES:}}") String proxies) {
        trustedProxies = Arrays.stream(proxies.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).map(value -> {
                    String parsed = numericAddress(value);
                    if (parsed == null) throw new IllegalArgumentException("Trusted proxies must be numeric IP addresses");
                    return parsed;
                }).collect(Collectors.toUnmodifiableSet());
    }

    @PostConstruct
    public void verifyRawPeerConfiguration() {
        if (environment != null && !"none".equalsIgnoreCase(environment.getProperty("server.forward-headers-strategy", "none"))) {
            throw new IllegalStateException("Client IP validation requires server.forward-headers-strategy=none; configure AUTH_TRUSTED_PROXIES instead");
        }
    }

    public String resolve(HttpServletRequest request) {
        String peer = numericAddress(request.getRemoteAddr());
        if (peer == null) return "unknown";
        if (!trustedProxies.contains(peer)) return peer;
        String header = request.getHeader("X-Forwarded-For");
        if (header == null || header.isBlank()) {
            String real = numericAddress(request.getHeader("X-Real-IP"));
            return real != null ? real : peer;
        }
        if (header.length() > 4096) return peer;
        String[] hops = header.split(",", -1);
        if (hops.length > 32) return peer;
        String[] parsed = new String[hops.length];
        for (int i = 0; i < hops.length; i++) {
            parsed[i] = numericAddress(hops[i].trim());
            if (parsed[i] == null) return peer;
        }
        String current = peer;
        for (int i = parsed.length - 1; i >= 0 && trustedProxies.contains(current); i--) current = parsed[i];
        return current;
    }

    private static String numericAddress(String value) {
        if (value == null || value.length() > 45 || !value.matches("[0-9a-fA-F:.]+")
                || (!value.contains(".") && !value.contains(":"))) return null;
        try { return InetAddress.getByName(value).getHostAddress(); }
        catch (UnknownHostException ex) { return null; }
    }
}
