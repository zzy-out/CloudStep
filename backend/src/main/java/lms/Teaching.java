package lms;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import static lms.Access.*;
import static lms.Accounts.Role.*;
import static lms.Application.require;

@RestController
@RequestMapping("/api")
@Transactional
class Teaching {
    record Course(String title, String description, Long teacher) {}
    record Slot(long courseId, long classId, OffsetDateTime starts, OffsetDateTime ends) {}
    record ClassEdit(String name, Long teacher) {}
    private final Access access;
    private final JdbcTemplate db;

    Teaching(Access access) {
        this.access = access;
        db = access.db;
    }

    @PutMapping("/classes/{id}")
    void editClass(@RequestHeader("Authorization") String auth, @PathVariable long id, @RequestBody ClassEdit body) {
        var u = access.user(auth);
        var old = access.one("select teacher from classes where id=? for update",id);
        access.manage(u, id);
        require(text(body.name) && body.name.length() <= 100);
        if (body.teacher!=null && !body.teacher.equals(old.get("teacher"))) {
            u.check(ADMIN);
            require(access.exists("select 1 from accounts where id=? and role='TEACHER' for share",body.teacher));
            check(!access.exists("select 1 from lessons where class_id=? and not ended",id));
        }
        db.update("update classes set name=?,teacher=coalesce(?,teacher) where id=?",body.name.strip(),body.teacher,id);
    }

    @GetMapping("/classes/{id}/students")
    List<Map<String,Object>> roster(@RequestHeader("Authorization") String auth, @PathVariable long id) {
        access.manage(access.user(auth), id);
        return db.queryForList("""
            select a.id,username,display_name from memberships m join accounts a on a.id=m.student
            where class_id=? order by username
            """, id);
    }

    @GetMapping("/courses")
    List<Map<String,Object>> courses(@RequestHeader("Authorization") String auth) {
        var u = access.user(auth);
        return db.queryForList("""
            select c.*,o.class_id from courses c left join offerings o on o.course_id=c.id
            where ? or c.teacher=? or exists(select 1 from memberships where class_id=o.class_id and student=?)
            order by c.id,o.class_id
            """, u.role() == ADMIN, u.id(), u.id());
    }

    @PostMapping("/courses")
    Map<String,Long> create(@RequestHeader("Authorization") String auth, @RequestBody Course body) {
        var u = access.user(auth);
        long teacher = body.teacher == null ? u.id() : body.teacher;
        permit(u.role() == ADMIN || u.role() == TEACHER && teacher == u.id());
        require(text(body.title) && access.exists("select 1 from accounts where id=? and role='TEACHER'", teacher));
        return Map.of("id", access.id("insert into courses(title,description,teacher) values (?,coalesce(?,''),?)",
                body.title, body.description, teacher));
    }

    @PutMapping("/courses/{id}")
    void edit(@RequestHeader("Authorization") String auth, @PathVariable long id, @RequestBody Course body) {
        var u = access.user(auth);
        var row = access.one("select teacher from courses where id=? for update", id);
        access.course(u,id,true);
        require(text(body.title));
        long teacher = body.teacher == null ? (long)row.get("teacher") : body.teacher;
        if (teacher != (long)row.get("teacher")) {
            u.check(ADMIN);
            require(access.exists("select 1 from accounts where id=? and role='TEACHER'", teacher));
            check(!access.exists("""
                select 1 from schedule s left join lessons l on l.slot=s.id
                where s.course_id=? and not s.cancelled and l.ended is not true
                """, id));
        }
        db.update("update courses set title=?,description=coalesce(?,''),teacher=? where id=?",
                body.title, body.description, teacher, id);
    }

    @PutMapping("/courses/{id}/classes/{classId}")
    void link(@RequestHeader("Authorization") String auth, @PathVariable long id, @PathVariable long classId) {
        var u = access.user(auth);
        access.manage(u, classId);
        access.course(u,id,true);
        require(access.exists("select 1 from classes where id=?", classId));
        db.update("insert into offerings values (?,?) on conflict do nothing", id, classId);
    }

    @PostMapping("/courses/{id}/archive")
    void archive(@RequestHeader("Authorization") String auth, @PathVariable long id) {
        access.one("select id from courses where id=? for update", id);
        access.course(access.user(auth),id,true);
        var blockers = db.queryForList("""
            select 'lesson' as kind,s.id from schedule s left join lessons l on l.slot=s.id
              where s.course_id=? and not s.cancelled and l.ended is not true
            union all select 'homework',id from homework where course_id=? and deadline>clock_timestamp()
            union all select 'exam',id from exams where course_id=? and ends>clock_timestamp()
            """, id,id,id);
        if (!blockers.isEmpty()) throw new Blocked(blockers);
        db.update("update courses set archived=true where id=?",id);
    }

    static class Blocked extends RuntimeException {
        final List<Map<String,Object>> items;
        Blocked(List<Map<String,Object>> items) { this.items = items; }
    }

    @ExceptionHandler(Blocked.class)
    @ResponseStatus(org.springframework.http.HttpStatus.CONFLICT)
    Object blocked(Blocked ex) { return Map.of("conflicts", ex.items); }

    @GetMapping("/schedule")
    List<Map<String,Object>> schedule(@RequestHeader("Authorization") String auth,
            @RequestParam(required=false) OffsetDateTime from, @RequestParam(required=false) OffsetDateTime to) {
        var u = access.user(auth);
        return db.queryForList("""
            select s.*,c.title,b.name as class_name,a.username,l.id as lesson_id,
              case when s.cancelled then 'CANCELLED' when l.ended then 'ENDED'
                   when l.id is not null then 'LIVE' else 'PLANNED' end as status
            from schedule s join courses c on c.id=s.course_id join classes b on b.id=s.class_id
              join accounts a on a.id=s.teacher left join lessons l on l.slot=s.id
            where (? or s.teacher=? or exists(select 1 from memberships where class_id=s.class_id and student=?))
              and s.ends>coalesce(?::timestamptz,'-infinity') and s.starts<coalesce(?::timestamptz,'infinity')
            order by s.starts
            """, u.role()==ADMIN,u.id(),u.id(),from,to);
    }

    private void editable(Accounts.User u, long id) {
        var slot = access.one("select * from schedule where id=? for update", id);
        permit(u.role()==ADMIN || u.role()==TEACHER && u.id()==(long)slot.get("teacher"));
        check(!(boolean)slot.get("cancelled") && !access.exists("select 1 from lessons where slot=?",id));
    }

    @DeleteMapping("/schedule/{id}")
    void cancel(@RequestHeader("Authorization") String auth, @PathVariable long id) {
        editable(access.user(auth),id);
        db.update("update schedule set cancelled=true where id=?",id);
    }

    @PostMapping("/schedule")
    Map<String,Long> scheduleNew(@RequestHeader("Authorization") String auth,@RequestBody Slot body) {
        return save(auth,0,body);
    }

    @PutMapping("/schedule/{id}")
    Map<String,Long> save(@RequestHeader("Authorization") String auth,@PathVariable long id,@RequestBody Slot body) {
        var u = access.user(auth);
        require(body.starts != null && body.ends != null && body.ends.isAfter(body.starts));
        // Serialize the conflict check and write, including changes affecting two different classes.
        db.execute("lock table schedule in share row exclusive mode");
        if (id != 0) editable(u,id);
        access.course(u,body.courseId,true);
        require(access.exists("select 1 from offerings where course_id=? and class_id=?",body.courseId,body.classId));
        long teacher = (long)access.one("select teacher from courses where id=?", body.courseId).get("teacher");
        var conflicts = db.queryForList("""
            select id,starts,ends from schedule where not cancelled and id<>? and (teacher=? or class_id=?)
            and starts<? and ends>?
            """,id,teacher,body.classId,body.ends,body.starts);
        if (!conflicts.isEmpty()) throw new Blocked(conflicts);
        if (id==0) id = access.id("insert into schedule(course_id,class_id,teacher,starts,ends) values (?,?,?,?,?)",
            body.courseId,body.classId,teacher,body.starts,body.ends);
        else db.update("update schedule set course_id=?,class_id=?,teacher=?,starts=?,ends=? where id=?",
            body.courseId,body.classId,teacher,body.starts,body.ends,id);
        return Map.of("id",id);
    }

    @PostMapping("/schedule/{id}/start")
    Map<String,Long> start(@RequestHeader("Authorization") String auth,@PathVariable long id) {
        var u = access.user(auth);
        u.check(TEACHER);
        var slot = access.one("select * from schedule where id=? for update",id);
        permit(u.id()==(long)slot.get("teacher"));
        check(!(boolean)slot.get("cancelled"));
        var existing = db.queryForList("select id,ended from lessons where slot=?",id);
        if (!existing.isEmpty()) {
            check(!(boolean)existing.getFirst().get("ended"));
            return Map.of("id",(long)existing.getFirst().get("id"));
        }
        return Map.of("id",access.id("insert into lessons(class_id,slot) values (?,?)",slot.get("class_id"),id));
    }
}
