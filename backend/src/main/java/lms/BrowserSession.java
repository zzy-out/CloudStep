package lms;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

@Component
class BrowserSession implements Filter {
    static final String COOKIE = "lms_session";

    static String authorization(HttpServletRequest request) {
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (COOKIE.equals(cookie.getName())) return "Bearer " + cookie.getValue();
            }
        }
        return null;
    }

    static String cookie(HttpServletRequest request, String value, long lifetime) {
        return ResponseCookie.from(COOKIE, value).path("/").httpOnly(true).sameSite("Strict")
            .secure(request.isSecure() || Boolean.getBoolean("lms.cookie.secure"))
            .maxAge(lifetime).build().toString();
    }

    @Override
    public void doFilter(ServletRequest input, ServletResponse output, FilterChain chain)
            throws IOException, ServletException {
        var request = (HttpServletRequest) input;
        String auth = authorization(request);
        boolean api = request.getRequestURI().startsWith("/api/");
        boolean browser = auth != null || "1".equals(request.getHeader("X-LMS-Browser"));
        if (api && browser && !java.util.Set.of("GET", "HEAD", "OPTIONS").contains(request.getMethod())
                && !"1".equals(request.getHeader("X-LMS-Browser"))) {
            ((HttpServletResponse) output).sendError(403);
            return;
        }
        if (!api || auth == null || request.getHeader("Authorization") != null) {
            chain.doFilter(input, output);
            return;
        }
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override public String getHeader(String name) {
                return "Authorization".equalsIgnoreCase(name) ? auth : super.getHeader(name);
            }
            @Override public java.util.Enumeration<String> getHeaders(String name) {
                return "Authorization".equalsIgnoreCase(name)
                    ? java.util.Collections.enumeration(java.util.List.of(auth)) : super.getHeaders(name);
            }
        }, output);
    }
}
