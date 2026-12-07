package com.gymvip.config.portal;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;

/** Opt-in public content only. All API, health, actuator and mutation requests retain their existing filters. */
public final class PortalRoutingFilter extends OncePerRequestFilter {
    private final PortalBundle bundle;
    public PortalRoutingFilter(PortalBundle bundle) { this.bundle = bundle; }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        String method = request.getMethod(); String path = request.getRequestURI();
        if (!(method.equals("GET") || method.equals("HEAD"))
            || (path.equals("/") && !prefersHtml(request.getHeader("Accept")))) {
            chain.doFilter(request,response); return;
        }
        byte[] bytes = bundle.asset(path);
        boolean page = bundle.routes().contains(path);
        if (page) bytes = bundle.asset("/index.html");
        if (bytes == null && !path.startsWith("/assets/")) { chain.doFilter(request,response); return; }
        bundle.headers().forEach(response::setHeader);
        if (bytes == null) { response.setStatus(404); return; }
        response.setHeader("X-Frontend-Revision", bundle.sourceSha());
        if (path.startsWith("/assets/")) response.setHeader("Cache-Control", "public, max-age=31536000, immutable");
        String type = page ? MediaType.TEXT_HTML_VALUE
            : MediaTypeFactory.getMediaType(path).orElse(MediaType.APPLICATION_OCTET_STREAM).toString();
        response.setContentType(type);
        if (type.startsWith("text/") || type.contains("javascript")) response.setCharacterEncoding("UTF-8");
        response.setContentLengthLong(bytes.length);
        if (!method.equals("HEAD")) response.getOutputStream().write(bytes);
    }
    private static boolean prefersHtml(String accept) {
        if (accept == null) return false;
        try {
            double html = 0, json = 0;
            for (MediaType type : MediaType.parseMediaTypes(accept)) {
                if (type.getType().equals("text") && type.getSubtype().equals("html")) html = Math.max(html,type.getQualityValue());
                if (type.getType().equals("application") && type.getSubtype().equals("json")) json = Math.max(json,type.getQualityValue());
            }
            return html > 0 && html >= json;
        } catch (IllegalArgumentException invalid) { return false; }
    }
}
