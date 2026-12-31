package lms;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods=false)
@EnableWebSocket
class Events extends TextWebSocketHandler implements WebSocketConfigurer {
    record Subscription(String auth, long lesson) {}
    private final Map<WebSocketSession,Subscription> clients = new ConcurrentHashMap<>();
    private final Map<WebSocketSession,Instant> waiting = new ConcurrentHashMap<>();
    private final JsonMapper json = JsonMapper.builder().build();
    private final Access access;

    Events(Access access) { this.access = access; }

    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(this,"/ws/lessons").addInterceptors(new org.springframework.web.socket.server.HandshakeInterceptor() {
            @Override public boolean beforeHandshake(org.springframework.http.server.ServerHttpRequest request,
                    org.springframework.http.server.ServerHttpResponse response, WebSocketHandler handler,
                    Map<String,Object> attributes) {
                if (request instanceof org.springframework.http.server.ServletServerHttpRequest servlet) {
                    String auth = BrowserSession.authorization(servlet.getServletRequest());
                    if (auth != null) attributes.put("cookieAuth", auth);
                }
                return true;
            }

            @Override public void afterHandshake(org.springframework.http.server.ServerHttpRequest request,
                    org.springframework.http.server.ServerHttpResponse response, WebSocketHandler handler, Exception error) {}
        });
    }

    @Override public void afterConnectionEstablished(WebSocketSession socket) {
        socket.setTextMessageSizeLimit(2048);
        waiting.put(socket,Instant.now().plusSeconds(10));
    }

    private boolean valid(Subscription sub) {
        try {
            var user = access.user(sub.auth);
            return access.exists("""
                select 1 from lessons l join classes c on c.id=l.class_id left join schedule s on l.slot=s.id
                where l.id=? and not l.ended and (coalesce(s.teacher,c.teacher)=? or
                    exists(select 1 from memberships where class_id=l.class_id and student=?))
                  and not exists(select 1 from removed where lesson=l.id and student=?)
                """,sub.lesson,user.id(),user.id(),user.id());
        } catch (RuntimeException ex) {
            return false;
        }
    }

    @Override protected void handleTextMessage(WebSocketSession socket, TextMessage message) throws IOException {
        if (waiting.remove(socket)==null) { close(socket); return; }
        var sub = json.readValue(message.getPayload(),Subscription.class);
        if (sub != null && socket.getAttributes().get("cookieAuth") instanceof String auth) sub = new Subscription(auth, sub.lesson);
        if (sub==null || sub.auth==null || !valid(sub)) { close(socket); return; }
        synchronized (socket) {
            clients.put(socket,sub);
            socket.sendMessage(new TextMessage("ready"));
        }
    }

    @Override public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        waiting.remove(socket);
        clients.remove(socket);
    }

    private void close(WebSocketSession socket) {
        clients.remove(socket);
        waiting.remove(socket);
        try { socket.close(CloseStatus.POLICY_VIOLATION); } catch (IOException ignored) {}
    }

    @Scheduled(fixedDelay=10000)
    public void sweep() {
        waiting.forEach((s,deadline) -> { if (deadline.isBefore(Instant.now())) close(s); });
        clients.forEach((s,sub) -> { if (!valid(sub)) close(s); });
    }

    void changed(long lesson) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { notifyRoom(lesson); }
            });
        } else notifyRoom(lesson);
    }

    private void notifyRoom(long lesson) {
        clients.forEach((socket,sub) -> {
            if (sub.lesson!=lesson) return;
            try {
                synchronized (socket) {
                    if (socket.isOpen()) socket.sendMessage(new TextMessage("refresh"));
                }
            } catch (IOException | IllegalStateException ex) { close(socket); }
        });
    }
}
