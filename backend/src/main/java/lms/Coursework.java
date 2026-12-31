package lms;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import static lms.Access.*;
import static lms.Accounts.Role.*;
import static lms.Application.require;

@RestController
@RequestMapping("/api")
@Transactional
class Coursework {
    record Task(long courseId, long classId, String title, String instructions, int maximum, OffsetDateTime deadline) {}
    record Extension(OffsetDateTime deadline) {}
    record Grade(int revision, Integer score, String feedback) {}

    private final JdbcTemplate db;
    private final Access access;
    private final Path root;

    Coursework(Access access) throws IOException {
        this.access = access;
        this.db = access.db;
        root = Files.createDirectories(Path.of(System.getenv().getOrDefault("LMS_FILES","./private-files")));
    }

    private void cleanup(UUID id, boolean onCommit) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if ((status == STATUS_COMMITTED) != onCommit) return;
                try {
                    Files.deleteIfExists(root.resolve(id.toString()));
                } catch (IOException ex) {
                    System.getLogger("files").log(System.Logger.Level.WARNING, "File cleanup failed: " + id, ex);
                }
            }
        });
    }

    private UUID store(MultipartFile file, String title, Long course, Long task, Long student) {
        require(!file.isEmpty());
        var id = UUID.randomUUID();
        String name = file.getOriginalFilename();
        require(text(name) && name.length()<=255 && name.chars().noneMatch(Character::isISOControl));
        name = name.replace('/', '_').replace('\\','_');
        cleanup(id,false);
        try (var stream = file.getInputStream()) {
            Files.copy(stream,root.resolve(id.toString()));
        } catch (IOException ex) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.INSUFFICIENT_STORAGE);
        }
        db.update("insert into files(id,filename,title,course_id,task,student) values (?,?,?,?,?,?)",
            id,name,title,course,task,student);
        return id;
    }

    @PostMapping("/courses/{course}/files")
    Map<String,UUID> upload(@RequestHeader("Authorization") String auth,@PathVariable long course,
            @RequestParam String title,@RequestParam MultipartFile file) {
        var u = access.user(auth);
        u.check(TEACHER);
        access.course(u,course,true);
        require(text(title));
        return Map.of("id",store(file,title,course,null,null));
    }

    @GetMapping("/courses/{course}/files")
    List<Map<String,Object>> files(@RequestHeader("Authorization") String auth,@PathVariable long course) {
        var u = access.user(auth);
        permit(u.role()!=ADMIN);
        access.course(u,course,false);
        return db.queryForList("select id,filename,title,uploaded_at from files where course_id=? order by uploaded_at",course);
    }

    @GetMapping("/files/{id}")
    ResponseEntity<FileSystemResource> download(@RequestHeader("Authorization") String auth,@PathVariable UUID id,
                                                @RequestParam(defaultValue="false") boolean preview) throws IOException {
        var u = access.user(auth);
        permit(u.role()!=ADMIN);
        var row = access.one("select * from files where id=?",id);
        if (row.get("course_id") != null) access.course(u,(long)row.get("course_id"),false);
        else {
            access.audience(u,access.one("select * from homework where id=?",row.get("task")));
            permit(u.role()==TEACHER || u.id()==(long)row.get("student"));
        }
        String name = (String)row.get("filename");
        var path = root.resolve(id.toString());
        String type = "application/octet-stream";
        if (preview) {
            try (var stream = Files.newInputStream(path)) {
                String prefix = new String(stream.readNBytes(8),StandardCharsets.ISO_8859_1);
                if (prefix.startsWith("%PDF-")) type="application/pdf";
                if (prefix.startsWith("\u0089PNG\r\n")) type="image/png";
                if (prefix.startsWith("\u00ff\u00d8\u00ff")) type="image/jpeg";
            }
        }
        var disposition = type.equals("application/octet-stream") ? ContentDisposition.attachment() : ContentDisposition.inline();
        return ResponseEntity.ok().header("Content-Type",type)
            .header("Content-Disposition",disposition.filename(name,StandardCharsets.UTF_8).build().toString())
            .header("Cache-Control","private, no-store").header("X-Content-Type-Options","nosniff")
            .header("Content-Security-Policy","sandbox").body(new FileSystemResource(path));
    }

    @DeleteMapping("/files/{id}")
    void delete(@RequestHeader("Authorization") String auth,@PathVariable UUID id) {
        var u = access.user(auth);
        u.check(TEACHER);
        long course = (long)access.one("select course_id from files where id=? and course_id is not null",id).get("course_id");
        access.course(u,course,true);
        db.update("delete from files where id=?",id);
        cleanup(id,true);
    }

    @PostMapping("/homework")
    Map<String,Long> create(@RequestHeader("Authorization") String auth,@RequestBody Task body) {
        access.publish(access.user(auth),body.courseId,body.classId);
        require(text(body.title) && text(body.instructions) && body.maximum>0 && body.deadline!=null
            && body.deadline.toInstant().isAfter(access.now()));
        return Map.of("id",access.id("""
            insert into homework(course_id,class_id,title,instructions,maximum,deadline) values (?,?,?,?,?,?)
            """,body.courseId,body.classId,body.title,body.instructions,body.maximum,body.deadline));
    }

    @GetMapping("/homework")
    List<Map<String,Object>> list(@RequestHeader("Authorization") String auth) {
        var u = access.user(auth);
        permit(u.role()!=ADMIN);
        return db.queryForList("""
            select h.*,s.revision,s.score,s.submitted_at from homework h join courses c on h.course_id=c.id
            left join submissions s on s.task=h.id and s.student=?
            where c.teacher=? or exists(select 1 from memberships where class_id=h.class_id and student=?)
            order by h.deadline
            """,u.id(),u.id(),u.id());
    }

    @PutMapping("/homework/{id}/deadline")
    void extend(@RequestHeader("Authorization") String auth,@PathVariable long id,@RequestBody Extension body) {
        var row = access.one("select * from homework where id=? for update",id);
        access.publish(access.user(auth),(long)row.get("course_id"),(long)row.get("class_id"));
        require(body.deadline!=null && body.deadline.toInstant().isAfter(access.now()));
        db.update("update homework set deadline=? where id=?",body.deadline,id);
    }

    @PostMapping("/homework/{id}/submissions")
    Map<String,Object> submit(@RequestHeader("Authorization") String auth,@PathVariable long id,
            @RequestParam(defaultValue="") String content,@RequestParam(required=false) List<MultipartFile> files) {
        var u = access.user(auth);
        u.check(STUDENT);
        var task = access.one("select * from homework where id=? for share",id);
        access.audience(u,task);
        require(text(content) || files!=null && !files.isEmpty());
        var rows = db.queryForList("""
            insert into submissions(task,student,revision,content,submitted_at)
            select id,?,1,?,clock_timestamp() from homework where id=? and deadline>clock_timestamp()
            on conflict(task,student) do update set revision=submissions.revision+1,content=excluded.content,
                submitted_at=clock_timestamp(),score=null,feedback=null
            returning revision,submitted_at
            """,u.id(),content,id);
        check(!rows.isEmpty());
        db.queryForList("delete from files where task=? and student=? returning id",UUID.class,id,u.id())
            .forEach(old -> cleanup(old,true));
        if (files!=null) for (var f : files) store(f,"",null,id,u.id());
        check(access.exists("select 1 from homework where id=? and deadline>clock_timestamp()",id));
        return rows.getFirst();
    }

    @GetMapping("/homework/{id}")
    Map<String,Object> detail(@RequestHeader("Authorization") String auth,@PathVariable long id) {
        var u = access.user(auth);
        var task = access.one("select * from homework where id=?",id);
        access.audience(u,task);
        var rows = db.queryForList("""
            select a.id as student,a.username,s.revision,s.content,s.submitted_at,s.score,s.feedback,
              case when s.revision is null then 'MISSING' when s.score is null then 'PENDING' else 'GRADED' end as status
            from memberships m join accounts a on a.id=m.student
            left join submissions s on s.task=? and s.student=m.student
            where m.class_id=? and (? or m.student=?) order by m.student
            """,id,task.get("class_id"),u.role()==TEACHER,u.id());
        var files = db.queryForList("select student,id,filename from files where task=? and (? or student=?)",
            id,u.role()==TEACHER,u.id());
        return Map.of("task",task,"submissions",rows,"files",files);
    }

    @PutMapping("/homework/{id}/submissions/{student}")
    void grade(@RequestHeader("Authorization") String auth,@PathVariable long id,@PathVariable long student,
               @RequestBody Grade body) {
        var u = access.user(auth);
        u.check(TEACHER);
        var task = access.one("select * from homework where id=?",id);
        access.audience(u,task);
        require(body.score!=null && body.score>=0 && body.score<=(int)task.get("maximum"));
        check(db.update("""
            update submissions set score=?,feedback=? where task=? and student=? and revision=?
            """,body.score,body.feedback,id,student,body.revision)==1);
    }
}
