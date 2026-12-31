package lms;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.concurrent.Semaphore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import static lms.Application.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/api")
class Accounts {
    enum Role { ADMIN, TEACHER, STUDENT }
    record User(long id, String username, Role role) {
        void check(Role allowed) {
            if (role != allowed) throw new ResponseStatusException(FORBIDDEN);
        }
    }
    record Login(String username, String password) {}
    record NewUser(String username, String password, Role role, String name) {}
    record Session(User user, String connection, Instant expires) {}

    private final JdbcTemplate db;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    private final MediaClient media;

    private record Limit(long window, int count) {}
    private final Map<String, Limit> limits = new HashMap<>();
    private final Semaphore hashes = new Semaphore(8);
    private final TransactionTemplate transactions;
    private final String dummySalt = token();

    private synchronized void limit(String key, int maximum) {
        long window = Instant.now().getEpochSecond() / 60;
        limits.values().removeIf(value -> value.window != window);
        var previous = limits.get(key);
        if ((previous == null && limits.size() >= 10000) || (previous != null && previous.count >= maximum))
            throw new ResponseStatusException(TOO_MANY_REQUESTS);
        limits.put(key, new Limit(window, previous == null ? 1 : previous.count + 1));
    }

    Accounts(JdbcTemplate db, MediaClient media, PlatformTransactionManager manager) {
        transactions = new TransactionTemplate(manager);
        this.media = media;
        this.db = db;
        if (!db.queryForObject("select exists(select 1 from accounts where role='ADMIN')", Boolean.class)) {
            insert(new NewUser("admin", env("LMS_ADMIN_PASSWORD"), Role.ADMIN, "管理员"));
        }
    }

    private String token() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private byte[] derive(String password, String salt) {
        var spec = new PBEKeySpec(password.toCharArray(), Base64.getUrlDecoder().decode(salt), 600000, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        } finally {
            spec.clearPassword();
        }
    }

    private User insert(NewUser input) {
        require(input.username != null && input.username.matches("[a-zA-Z0-9_.-]{1,48}") && input.role != null);
        require(input.password != null && input.password.length() >= 12 && input.password.length() <= 256);
        String salt = token();
        String hash = Base64.getEncoder().encodeToString(derive(input.password, salt));
        long id = db.queryForObject("insert into accounts(username,credentials,role,display_name) values (?,?,?,?) returning id",
                Long.class, input.username, salt + ":" + hash, input.role.name(), input.name);
        return new User(id, input.username, input.role);
    }

    @PostMapping("/login")
    Map<String, Object> login(@RequestBody Login input, HttpServletRequest request, HttpServletResponse response) {
        require(input.username != null && input.username.matches("[a-zA-Z0-9_.-]{1,48}")
            && input.password != null && input.password.length() <= 256);
        limit("ip:" + request.getRemoteAddr(), 120);
        limit("account:" + input.username, 10);
        if (!hashes.tryAcquire()) throw new ResponseStatusException(TOO_MANY_REQUESTS);
        try {
            var credentials = db.queryForList("select credentials from accounts where username=?", String.class, input.username);
            String[] parts = credentials.isEmpty()
                ? new String[]{dummySalt, Base64.getEncoder().encodeToString(new byte[32])}
                : credentials.getFirst().split(":");
            boolean valid = MessageDigest.isEqual(derive(input.password, parts[0]), Base64.getDecoder().decode(parts[1]));
            if (!valid || credentials.isEmpty()) throw new ResponseStatusException(UNAUTHORIZED);

            String key = token();
            Session session = transactions.execute(status -> {
                var users = db.query("select id,username,role from accounts where username=? and credentials=? for share",
                    (rs, row) -> new User(rs.getLong(1), rs.getString(2), Role.valueOf(rs.getString(3))),
                    input.username, credentials.getFirst());
                if (users.isEmpty()) throw new ResponseStatusException(UNAUTHORIZED);
                sessions.values().removeIf(s -> !s.expires.isAfter(Instant.now()));
                var created = new Session(users.getFirst(), token(), Instant.now().plusSeconds(28800));
                sessions.put("Bearer " + key, created);
                return created;
            });
            response.setHeader("Cache-Control", "no-store");
            if ("1".equals(request.getHeader("X-LMS-Browser"))) {
                media.disconnect(sessions.remove(java.util.Objects.toString(BrowserSession.authorization(request), "")));
                response.addHeader("Set-Cookie", BrowserSession.cookie(request, key, 28800));
                return Map.of("user", session.user, "expires", session.expires);
            }
            return Map.of("token", key, "user", session.user, "expires", session.expires);
        } finally {
            hashes.release();
        }
    }

    Session authenticate(String auth) {
        var session = sessions.get(auth);
        if (session == null || !session.expires.isAfter(Instant.now()))
            throw new ResponseStatusException(UNAUTHORIZED);
        return session;
    }

    @PostMapping("/users")
    User create(@RequestHeader("Authorization") String auth, @RequestBody NewUser input) {
        authenticate(auth).user.check(Role.ADMIN);
        return insert(input);
    }

    @GetMapping("/me")
    Map<String,Object> me(@RequestHeader("Authorization") String auth) {
        return db.queryForMap("select id,username,display_name,role from accounts where id=?", authenticate(auth).user.id);
    }

    @GetMapping("/users")
    List<Map<String,Object>> users(@RequestHeader("Authorization") String auth) {
        authenticate(auth).user.check(Role.ADMIN);
        return db.queryForList("select id,username,display_name,role from accounts order by id");
    }

    @PutMapping("/users/{id}")
    @Transactional
    void edit(@RequestHeader("Authorization") String auth, @PathVariable long id, @RequestBody NewUser input) {
        var admin = authenticate(auth).user;
        admin.check(Role.ADMIN);
        require(input.role != null && input.username != null && input.username.matches("[a-zA-Z0-9_.-]{1,48}"));
        var roles = db.queryForList("select role from accounts where id=? for update", String.class, id);
        if (roles.isEmpty()) throw new ResponseStatusException(NOT_FOUND);
        if (!roles.getFirst().equals(input.role.name())) {
            Access.check(id != admin.id);
            Access.check(!db.queryForObject("""
                select exists(select 1 from classes where teacher=? union all select 1 from courses where teacher=?)
                """, Boolean.class, id, id));
            db.update("delete from memberships where student=?", id);
        }
        if (input.password != null) {
            require(input.password.length() >= 12 && input.password.length() <= 256);
            String salt = token();
            db.update("update accounts set credentials=? where id=?",
                salt + ":" + Base64.getEncoder().encodeToString(derive(input.password, salt)), id);
        }
        db.update("update accounts set username=?,display_name=?,role=? where id=?",
            input.username, input.name, input.role.name(), id);
        sessions.forEach((key,value) -> {
            if (value.user.id==id && sessions.remove(key,value)) media.disconnect(value);
        });
    }

    @PostMapping("/logout")
    void logout(@RequestHeader("Authorization") String auth, HttpServletRequest request, HttpServletResponse response) {
        response.addHeader("Set-Cookie", BrowserSession.cookie(request, "", 0));
        media.disconnect(sessions.remove(auth));
    }
}

@RestControllerAdvice
class Errors {
    @ExceptionHandler(MissingRequestHeaderException.class)
    @ResponseStatus(UNAUTHORIZED)
    void missingAuthorization() {}

    @ExceptionHandler(DuplicateKeyException.class)
    @ResponseStatus(CONFLICT)
    void duplicate() {}
}
