package lms;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import static lms.Accounts.Role.*;
import static lms.Application.*;
import static org.springframework.http.HttpStatus.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;

@RestController
@RequestMapping("/api")
class Classroom {
    private static final Set<String> TEACHER_COMMANDS = Set.of("approve", "reject", "grant", "allow", "end", "kick", "muteAll", "resolveHand", "endCall");
    record NewClass(String name, long teacher) {}
    record Lesson(long classId, long teacher, boolean ended) {}

    private final JdbcTemplate db;
    private final Accounts accounts;
    private final TransactionTemplate tx;
    private final RestClient media;

    private final Events events;

    Classroom(JdbcTemplate db, Accounts accounts, MediaClient client, Events events, PlatformTransactionManager manager) {
        this.events = events;
        this.db = db;
        this.accounts = accounts;
        tx = new TransactionTemplate(manager);
        media = client.client;
    }

    @DeleteMapping("/classes/{id}/students/{student}")
    void remove(@RequestHeader("Authorization") String auth,@PathVariable long id,@PathVariable long student) {
        var user = accounts.authenticate(auth).user();
        tx.executeWithoutResult(status -> {
            var owner = db.queryForList("select teacher from classes where id=? for update",Long.class,id);
            Access.permit(!owner.isEmpty() && (user.role()==ADMIN || owner.getFirst()==user.id()));
            var lessons = db.queryForList("select id from lessons where class_id=? and not ended for update",Long.class,id);
            if (db.update("delete from memberships where class_id=? and student=?",id,student)==0) return;
            for (long lesson : lessons) {
                try {
                    media.post().uri("/evict").body(Map.of("room",lesson,"actor",student)).retrieve().toBodilessEntity();
                } catch (RestClientException ex) {
                    throw new ResponseStatusException(SERVICE_UNAVAILABLE);
                }
                events.changed(lesson);
            }
        });
    }

    @PostMapping("/classes")
    @org.springframework.transaction.annotation.Transactional
    Map<String, Long> create(@RequestHeader("Authorization") String auth, @RequestBody NewClass body) {
        var user = accounts.authenticate(auth).user();
        if (user.role() != ADMIN && !(user.role() == TEACHER && user.id() == body.teacher()))
            throw new ResponseStatusException(FORBIDDEN);
        require(body.name != null && !body.name.isBlank() && body.name.length() <= 100);
        require(db.queryForObject("select exists(select 1 from accounts where id=? and role='TEACHER' for share)",
                Boolean.class, body.teacher));
        return Map.of("id", db.queryForObject("insert into classes(name,teacher) values (?,?) returning id",
                Long.class, body.name.strip(), body.teacher));
    }

    record Enrollment(String username) {}

    @PostMapping("/classes/{id}/students")
    @org.springframework.transaction.annotation.Transactional
    void enrollByUsername(@RequestHeader("Authorization") String auth, @PathVariable long id,
                          @RequestBody Enrollment input) {
        var user = accounts.authenticate(auth).user();
        Access.permit(user.role() == ADMIN || user.role() == TEACHER && db.queryForObject(
            "select exists(select 1 from classes where id=? and teacher=? for update)", Boolean.class, id, user.id()));
        require(input.username != null && input.username.matches("[a-zA-Z0-9_.-]{1,48}"));
        var ids = db.queryForList("select id from accounts where username=? and role='STUDENT'", Long.class, input.username);
        if (ids.isEmpty()) throw new ResponseStatusException(NOT_FOUND);
        addStudent(user, id, ids.getFirst());
    }

    @PutMapping("/classes/{id}/students/{student}")
    void enroll(@RequestHeader("Authorization") String auth, @PathVariable long id, @PathVariable long student) {
        var user = accounts.authenticate(auth).user();
        user.check(ADMIN);
        addStudent(user, id, student);
    }

    private void addStudent(Accounts.User user, long id, long student) {
        tx.executeWithoutResult(status -> {
            var teachers = db.queryForList("select teacher from classes where id=? for update", Long.class, id);
            if (teachers.isEmpty() || (user.role() != ADMIN && teachers.getFirst() != user.id()))
                throw new ResponseStatusException(FORBIDDEN);
            require(db.queryForObject("select exists(select 1 from accounts where id=? and role='STUDENT' for share)",
                    Boolean.class, student));
            if (member(id, student)) return;
            if (db.queryForObject("select count(*) from memberships where class_id=?", Long.class, id) >= 30)
                throw new ResponseStatusException(CONFLICT);
            db.update("insert into memberships(class_id,student) values (?,?)", id, student);
        });
    }

    private boolean member(long id, long student) {
        return db.queryForObject("select exists(select 1 from memberships where class_id=? and student=?)",
                Boolean.class, id, student);
    }

    @GetMapping("/classes")
    List<Map<String, Object>> list(@RequestHeader("Authorization") String auth) {
        var user = accounts.authenticate(auth).user();
        return db.queryForList("""
                select c.id,c.name,c.teacher,l.id as lesson from classes c
                left join lessons l on l.class_id=c.id and not l.ended
                where ? or c.teacher=? or exists(select 1 from memberships m where m.class_id=c.id and m.student=?)
                  or exists(select 1 from offerings o join courses co on co.id=o.course_id
                            where o.class_id=c.id and co.teacher=?)
                order by c.id
                """, user.role() == ADMIN, user.id(), user.id(), user.id());
    }

    @PostMapping("/classes/{id}/lessons")
    @org.springframework.transaction.annotation.Transactional
    Map<String, Long> start(@RequestHeader("Authorization") String auth, @PathVariable long id) {
        var teacher = accounts.authenticate(auth).user();
        teacher.check(TEACHER);
        if (!db.queryForObject("select exists(select 1 from classes where id=? and teacher=? for share)",
                Boolean.class, id, teacher.id())) throw new ResponseStatusException(FORBIDDEN);
        var started = db.queryForList("""
                insert into lessons(class_id) values (?)
                on conflict (class_id) where not ended do update set class_id=excluded.class_id
                where lessons.slot is null returning id
                """, Long.class, id);
        Access.check(!started.isEmpty());
        return Map.of("id",started.getFirst());
    }

    @GetMapping("/lessons")
    List<Map<String,Object>> history(@RequestHeader("Authorization") String auth) {
        var user = accounts.authenticate(auth).user();
        Access.permit(user.role()!=ADMIN);
        return db.queryForList("""
            select l.id,l.class_id,l.slot,l.ended,s.course_id,coalesce(s.teacher,c.teacher) as teacher,
                   case when r.closed then 'CLOSED' when r.closed is null then 'NOT_STARTED' else 'OPEN' end as attendance
            from lessons l join classes c on c.id=l.class_id left join schedule s on s.id=l.slot
            left join rollcalls r on r.lesson=l.id
            where coalesce(s.teacher,c.teacher)=? or exists(
                select 1 from memberships m where m.class_id=l.class_id and m.student=?)
            order by l.id desc
            """,user.id(),user.id());
    }

    @PostMapping("/lessons/{id}/media")
    ResponseEntity<byte[]> command(@RequestHeader("Authorization") String auth, @PathVariable long id,
                                   @RequestBody Map<String, Object> body) {
        var session = accounts.authenticate(auth);
        var user = session.user();
        require(body.get("action") instanceof String);
        String action = (String) body.get("action");
        if (TEACHER_COMMANDS.contains(action)) user.check(TEACHER);
        return tx.execute(status -> {
            // End-of-class must not race a new join. Shared locks allow concurrent participant requests.
            boolean end = "end".equals(action);
            boolean kick = "kick".equals(action);
            var lessons = db.query("""
                    select l.class_id,coalesce(s.teacher,c.teacher),ended from lessons l join classes c on c.id=l.class_id
                    left join schedule s on s.id=l.slot
                    where l.id=?
                    """ + (end || kick ? " for update of l" : " for share of l"),
                    (rs, row) -> new Lesson(rs.getLong(1), rs.getLong(2), rs.getBoolean(3)), id);
            if (lessons.isEmpty()) throw new ResponseStatusException(NOT_FOUND);
            var lesson = lessons.getFirst();
            boolean teacher = lesson.teacher == user.id() && user.role() == TEACHER;
            if (!teacher && (end || user.role() != STUDENT || !member(lesson.classId, user.id())))
                throw new ResponseStatusException(FORBIDDEN);
            if (lesson.ended) throw new ResponseStatusException(GONE);
            Access.permit(!db.queryForObject("select exists(select 1 from removed where lesson=? and student=?)",
                    Boolean.class,id,user.id()));
            try {
                var bytes = media.post().uri("/rooms/{id}", id).contentType(APPLICATION_JSON)
                        .body(Map.of("actor", user.id(), "teacher", teacher, "name", user.username(),
                                "session", session.connection(), "command", body))
                        .retrieve().body(byte[].class);
                if (end) {
                    db.update("update lessons set ended=true where id=?", id);
                    db.update("update rollcalls set closed=true where lesson=?",id);
                }
                if (kick) db.update("insert into removed(lesson,student) values (?,?) on conflict do nothing",id,body.get("target"));
                if (TEACHER_COMMANDS.contains(action) || Set.of("activate","stop").contains(action)) {
                    db.update("insert into classroom_actions(lesson,actor,action,target,source) values (?,?,?,?,?)",
                        id,user.id(),action,body.get("target") instanceof Number n ? n.longValue() : null,
                        body.get("source") instanceof String s ? s : null);
                }
                if (!Set.of("state","resume","transport","connect","consume","unsubscribe","iceServers").contains(action)) events.changed(id);
                return ResponseEntity.ok().contentType(APPLICATION_JSON).body(bytes);
            } catch (RestClientResponseException e) {
                if (e.getStatusCode().is4xxClientError())
                    return ResponseEntity.status(e.getStatusCode()).contentType(APPLICATION_JSON)
                            .body(e.getResponseBodyAsByteArray());
                throw new ResponseStatusException(SERVICE_UNAVAILABLE);
            } catch (RestClientException e) {
                throw new ResponseStatusException(SERVICE_UNAVAILABLE);
            }
        });
    }
}
