package lms;

import java.time.Instant;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static lms.Accounts.Role.*;
import static org.springframework.http.HttpStatus.*;

@Component
class Access {
    final JdbcTemplate db;
    private final Accounts accounts;

    Access(JdbcTemplate db, Accounts accounts) {
        this.db = db;
        this.accounts = accounts;
    }

    Accounts.User user(String auth) {
        return accounts.authenticate(auth).user();
    }

    static void permit(boolean ok) {
        if (!ok) throw new ResponseStatusException(FORBIDDEN);
    }

    static void check(boolean ok) {
        if (!ok) throw new ResponseStatusException(CONFLICT);
    }

    static boolean text(String s) {
        return s != null && !s.isBlank();
    }

    Map<String,Object> one(String query, Object... args) {
        var rows = db.queryForList(query, args);
        if (rows.isEmpty()) throw new ResponseStatusException(NOT_FOUND);
        return rows.getFirst();
    }

    long id(String sql, Object... args) {
        return db.queryForObject(sql + " returning id", Long.class, args);
    }

    boolean exists(String sql, Object... args) {
        return db.queryForObject("select exists(" + sql + ")", Boolean.class, args);
    }

    Instant now() {
        return db.queryForObject("select clock_timestamp()", java.sql.Timestamp.class).toInstant();
    }

    boolean member(long classId, long student) {
        return exists("select 1 from memberships where class_id=? and student=?", classId, student);
    }

    void manage(Accounts.User u, long classId) {
        permit(u.role() == ADMIN || (u.role() == TEACHER &&
            exists("select 1 from classes where id=? and teacher=?", classId, u.id())));
    }

    void course(Accounts.User u, long course, boolean write) {
        var row = one("select teacher,archived from courses where id=?" + (write ? " for share" : ""), course);
        permit(u.role() == ADMIN || (u.role() == TEACHER && (long)row.get("teacher") == u.id()) ||
            (!write && u.role() == STUDENT && exists("""
                select 1 from offerings o join memberships m using(class_id)
                where o.course_id=? and m.student=?
                """, course, u.id())));
        if (write) check(!(boolean)row.get("archived"));
    }

    void publish(Accounts.User u, long course, long classId) {
        u.check(TEACHER);
        course(u, course, true);
        check(exists("select 1 from offerings where course_id=? and class_id=?", course, classId));
    }

    void audience(Accounts.User u, Map<String,Object> row) {
        if (u.role() == STUDENT) permit(member((long)row.get("class_id"), u.id()));
        else {
            u.check(TEACHER);
            course(u, (long)row.get("course_id"), false);
        }
    }
}
