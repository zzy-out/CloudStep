package lms;

import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static lms.Access.*;
import static lms.Accounts.Role.*;

@RestController
@RequestMapping("/api/lessons/{id}/attendance")
@Transactional
class Attendance {
    private final Access access;
    private final Classroom classroom;
    private final Events events;
    private final JdbcTemplate db;

    Attendance(Access access, Classroom classroom, Events events) {
        this.access = access;
        this.classroom = classroom;
        this.events = events;
        db = access.db;
    }

    private Map<String,Object> lesson(Accounts.User u,long id,boolean live) {
        var row = access.one("""
            select l.class_id,l.ended,coalesce(s.teacher,c.teacher) as teacher from lessons l
            join classes c on c.id=l.class_id left join schedule s on s.id=l.slot
            where l.id=? for share of l
            """,id);
        if (u.role()==TEACHER) permit(u.id()==(long)row.get("teacher"));
        else permit(u.role()==STUDENT && access.member((long)row.get("class_id"),u.id()));
        if (live) check(!(boolean)row.get("ended"));
        return row;
    }

    @PostMapping
    void open(@RequestHeader("Authorization") String auth,@PathVariable long id) {
        var teacher = access.user(auth);
        teacher.check(TEACHER);
        var row = lesson(teacher,id,true);
        db.update("insert into rollcalls(lesson) values (?)",id);
        db.update("insert into attendance(lesson,student) select ?,student from memberships where class_id=?",
            id,row.get("class_id"));
        events.changed(id);
    }

    record Presence(String connection) {}

    @PostMapping("/sign")
    Map<String,Object> sign(@RequestHeader("Authorization") String auth,@PathVariable long id,@RequestBody Presence body) {
        var student = access.user(auth);
        student.check(STUDENT);
        lesson(student,id,true);
        Application.require(text(body.connection));
        permit(classroom.command(auth,id,Map.of("action","state","connection",body.connection)).getStatusCode().is2xxSuccessful());
        check(access.exists("select 1 from rollcalls where lesson=? and not closed for share",id));
        check(db.update("update attendance set signed_at=coalesce(signed_at,clock_timestamp()) where lesson=? and student=?",
            id,student.id())==1);
        events.changed(id);
        return read(auth,id);
    }

    @PostMapping("/close")
    void close(@RequestHeader("Authorization") String auth,@PathVariable long id) {
        var teacher = access.user(auth);
        teacher.check(TEACHER);
        lesson(teacher,id,true);
        check(db.update("update rollcalls set closed=true where lesson=?",id)==1);
        events.changed(id);
    }

    @GetMapping
    Map<String,Object> read(@RequestHeader("Authorization") String auth,@PathVariable long id) {
        var u = access.user(auth);
        lesson(u,id,false);
        var calls = db.queryForList("select closed from rollcalls where lesson=?",Boolean.class,id);
        if (calls.isEmpty()) return Map.of("status","NOT_STARTED");
        boolean closed = calls.getFirst();
        var rows = db.queryForList("""
            select student,username,signed_at,case when signed_at is not null then 'PRESENT'
            when ? then 'ABSENT' else 'PENDING' end as status
            from attendance join accounts on accounts.id=student where lesson=? and (? or student=?) order by username
            """,closed,id,u.role()==TEACHER,u.id());
        long present = rows.stream().filter(r -> r.get("signed_at")!=null).count();
        return Map.of("status",closed?"CLOSED":"OPEN","rows",rows,"expected",rows.size(),
            "present",present,"absent",closed ? rows.size()-present : 0);
    }
}
