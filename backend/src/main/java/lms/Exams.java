package lms;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

import static lms.Access.*;
import static lms.Accounts.Role.*;
import static lms.Application.require;

@RestController
@Transactional
@RequestMapping("/api")
class Exams {
    enum Kind { SINGLE, MULTIPLE, BOOLEAN }
    record Question(Kind kind, String prompt, List<String> options, List<Integer> correct, String explanation) {}
    record Item(long question, int points) {}
    record Paper(String title, List<Item> items) {}
    record Frozen(Question question, int points) {}
    record Publication(long paperId, long classId, OffsetDateTime starts, OffsetDateTime ends, int minutes) {}
    record Answer(int revision, List<Integer> choices) {}

    private final JsonMapper json = JsonMapper.builder().build();
    private final Access access;
    private final JdbcTemplate db;

    Exams(Access access) {
        this.access = access;
        db = access.db;
    }

    private void author(Accounts.User u, long course, boolean write) {
        u.check(TEACHER);
        access.course(u,course,write);
    }

    private void validate(Question q, List<Integer> selected) {
        require(selected != null && selected.size() == new HashSet<>(selected).size());
        require(selected.stream().allMatch(i -> i!=null && i>=0 && i<q.options.size()));
        require(q.kind==Kind.MULTIPLE || selected.size()<=1);
    }

    @PostMapping("/courses/{course}/questions")
    Map<String,Long> question(@RequestHeader("Authorization") String auth,@PathVariable long course,
                              @RequestBody Question q) {
        return saveQuestion(auth,course,0,q);
    }

    @PutMapping("/courses/{course}/questions/{id}")
    Map<String,Long> saveQuestion(@RequestHeader("Authorization") String auth,@PathVariable long course,
                                 @PathVariable long id,@RequestBody Question q) {
        author(access.user(auth),course,true);
        require(q.kind!=null && text(q.prompt) && q.options!=null && q.options.size()>=2
            && q.options.stream().allMatch(Access::text) && new HashSet<>(q.options).size()==q.options.size());
        require(q.kind!=Kind.BOOLEAN || q.options.equals(List.of("对","错")));
        validate(q,q.correct);
        require(q.kind==Kind.MULTIPLE ? q.correct.size()>=2 : q.correct.size()==1);
        String content = json.writeValueAsString(q);
        if (id==0) id=access.id("insert into questions(course_id,content) values (?,?)",course,content);
        else check(db.update("update questions set content=? where id=? and course_id=?",content,id,course)==1);
        return Map.of("id",id);
    }

    @GetMapping("/courses/{course}/questions")
    List<Map<String,Object>> bank(@RequestHeader("Authorization") String auth,@PathVariable long course) {
        author(access.user(auth),course,false);
        return db.query("select id,content from questions where course_id=? order by id",
            (rs,i) -> Map.<String,Object>of("id",rs.getLong(1),"question",json.readValue(rs.getString(2),Question.class)),course);
    }

    @DeleteMapping("/courses/{course}/questions/{id}")
    void delete(@RequestHeader("Authorization") String auth,@PathVariable long course,@PathVariable long id) {
        author(access.user(auth),course,true);
        check(db.update("delete from questions where id=? and course_id=?",id,course)==1);
    }

    private List<Frozen> resolve(long course, List<Item> items) {
        require(items!=null && !items.isEmpty() && items.size()<=500);
        Set<Long> seen = new HashSet<>();
        var result = new ArrayList<Frozen>();
        for (Item item : items) {
            require(item!=null && item.points>0 && item.points<=100000 && seen.add(item.question));
            var row = access.one("select content from questions where course_id=? and id=? for share",course,item.question);
            result.add(new Frozen(json.readValue((String)row.get("content"),Question.class),item.points));
        }
        return result;
    }

    @PostMapping("/courses/{course}/papers")
    Map<String,Long> paper(@RequestHeader("Authorization") String auth,@PathVariable long course,@RequestBody Paper p) {
        return savePaper(auth,course,0,p);
    }

    @PutMapping("/courses/{course}/papers/{id}")
    Map<String,Long> savePaper(@RequestHeader("Authorization") String auth,@PathVariable long course,
                               @PathVariable long id,@RequestBody Paper p) {
        author(access.user(auth),course,true);
        require(text(p.title));
        resolve(course,p.items);
        var items = json.writeValueAsString(p.items);
        if (id==0) id=access.id("insert into papers(course_id,title,items) values (?,?,?)",course,p.title,items);
        else check(db.update("update papers set title=?,items=? where id=? and course_id=?",p.title,items,id,course)==1);
        return Map.of("id",id);
    }

    @GetMapping("/courses/{course}/papers")
    List<Map<String,Object>> papers(@RequestHeader("Authorization") String auth,@PathVariable long course) {
        author(access.user(auth),course,false);
        return db.query("select id,title,items from papers where course_id=? order by id",
            (rs,i) -> Map.<String,Object>of("id",rs.getLong(1),"title",rs.getString(2),
                "items",json.readValue(rs.getString(3),Item[].class)),course);
    }

    @GetMapping("/papers/{id}")
    Map<String,Object> preview(@RequestHeader("Authorization") String auth,@PathVariable long id) {
        var row = access.one("select * from papers where id=? for share",id);
        long course = (long)row.get("course_id");
        author(access.user(auth),course,false);
        var questions = resolve(course,Arrays.asList(json.readValue((String)row.get("items"),Item[].class)));
        return Map.of("title",row.get("title"),"course",course,"questions",questions,
            "maximum",questions.stream().mapToInt(Frozen::points).sum());
    }

    @PostMapping("/exams")
    Map<String,Long> publish(@RequestHeader("Authorization") String auth,@RequestBody Publication p) {
        require(p.starts!=null && p.ends!=null && p.starts.isBefore(p.ends) && p.ends.toInstant().isAfter(access.now())
                && p.minutes>0 && p.minutes<=525600);
        var paper = preview(auth,p.paperId);
        long course = (long)paper.get("course");
        access.publish(access.user(auth),course,p.classId);
        return Map.of("id",access.id("""
            insert into exams(course_id,class_id,title,starts,ends,minutes,snapshot,maximum) values (?,?,?,?,?,?,?,?)
            """,course,p.classId,paper.get("title"),p.starts,p.ends,p.minutes,
            json.writeValueAsString(paper.get("questions")),paper.get("maximum")));
    }

    @GetMapping("/exams")
    List<Map<String,Object>> exams(@RequestHeader("Authorization") String auth) {
        var u = access.user(auth);
        permit(u.role()!=ADMIN);
        return db.queryForList("""
            select e.id,e.title,e.course_id,e.class_id,e.starts,e.ends,e.minutes,e.maximum,
                a.deadline,a.submitted_at,a.score,
                case when a.score is not null then 'SUBMITTED' when a.deadline<=clock_timestamp() then 'GRADING'
                when a.deadline is not null then 'STARTED' when e.ends<=clock_timestamp() then 'ABSENT'
                when e.starts>clock_timestamp() then 'SCHEDULED' else 'OPEN' end as status
            from exams e join courses c on c.id=e.course_id left join attempts a on a.exam=e.id and a.student=?
            where c.teacher=? or exists(select 1 from memberships where class_id=e.class_id and student=?)
            order by e.starts desc
            """,u.id(),u.id(),u.id());
    }

    private Map<String,Object> exam(String auth,long id) {
        var row = access.one("select * from exams where id=?",id);
        access.audience(access.user(auth),row);
        return row;
    }

    private Map<String,Object> lock(long exam,long student) {
        return access.one("select * from attempts where exam=? and student=? for update",exam,student);
    }

    private Frozen[] snapshot(Map<String,Object> exam) {
        return json.readValue((String)exam.get("snapshot"),Frozen[].class);
    }

    private Map<Integer,Answer> answers(long exam,long student) {
        var result = new HashMap<Integer,Answer>();
        db.query("select position,revision,choices from answers where exam=? and student=?", rs -> {
            var choices = json.readValue(rs.getString(3),Integer[].class);
            result.put(rs.getInt(1),new Answer(rs.getInt(2),Arrays.asList(choices)));
        },exam,student);
        return result;
    }

    @PostMapping("/exams/{id}/start")
    Map<String,Object> start(@RequestHeader("Authorization") String auth,@PathVariable long id) {
        var u = access.user(auth);
        u.check(STUDENT);
        var exam = exam(auth,id);
        db.update("""
            insert into attempts(exam,student,deadline)
            select id,?,least(ends,clock_timestamp()+minutes*interval '1 minute') from exams
            where id=? and starts<=clock_timestamp() and ends>clock_timestamp()
            on conflict do nothing
            """,u.id(),id);
        check(access.exists("select 1 from attempts where exam=? and student=?",id,u.id()));
        return view(exam,lock(id,u.id()),false);
    }

    @PutMapping("/exams/{id}/answers/{position}")
    Answer save(@RequestHeader("Authorization") String auth,@PathVariable long id,
                @PathVariable int position,@RequestBody Answer answer) {
        var u = access.user(auth);
        u.check(STUDENT);
        var paper = snapshot(exam(auth,id));
        require(position>=0 && position<paper.length && answer.revision>0);
        validate(paper[position].question,answer.choices);
        var attempt = lock(id,u.id());
        check(attempt.get("score")==null && access.now().isBefore(((Timestamp)attempt.get("deadline")).toInstant()));
        int saved = db.update("""
            insert into answers(exam,student,position,revision,choices) values (?,?,?,?,?)
            on conflict(exam,student,position) do update set revision=excluded.revision,choices=excluded.choices
            where answers.revision < excluded.revision or
               (answers.revision=excluded.revision and answers.choices=excluded.choices)
            """,id,u.id(),position,answer.revision,json.writeValueAsString(answer.choices));
        check(saved==1);
        return answer;
    }

    @PostMapping("/exams/{id}/submit")
    Map<String,Object> submit(@RequestHeader("Authorization") String auth,@PathVariable long id) {
        var u = access.user(auth);
        u.check(STUDENT);
        return view(exam(auth,id),lock(id,u.id()),true);
    }

    @GetMapping("/exams/{id}/attempt")
    Map<String,Object> resume(@RequestHeader("Authorization") String auth,@PathVariable long id) {
        var u = access.user(auth);
        u.check(STUDENT);
        return view(exam(auth,id),lock(id,u.id()),false);
    }

    private Map<String,Object> view(Map<String,Object> exam, Map<String,Object> attempt, boolean submit) {
        long id = (long)attempt.get("exam"), student = (long)attempt.get("student");
        var items = snapshot(exam);
        var saved = answers(id,student);
        Instant now = access.now();
        Instant deadline = ((Timestamp)attempt.get("deadline")).toInstant();
        boolean reveal = !now.isBefore(((Timestamp)exam.get("ends")).toInstant());
        boolean finished = submit || !now.isBefore(deadline) || attempt.get("score")!=null;
        var questions = new ArrayList<Map<String,Object>>();
        int total = 0;
        for (int i=0; i<items.length; i++) {
            var q = items[i].question;
            var answer = saved.getOrDefault(i,new Answer(0,List.of()));
            int points = new HashSet<>(q.correct).equals(new HashSet<>(answer.choices)) ? items[i].points : 0;
            total += points;
            if (finished && !reveal) continue;
            var item = new LinkedHashMap<String,Object>();
            item.put("position",i);
            item.put("kind",q.kind);
            item.put("prompt",q.prompt);
            item.put("options",q.options);
            item.put("points",items[i].points);
            item.put("answer",answer);
            if (reveal) {
                item.put("correct",q.correct);
                item.put("explanation",q.explanation);
                item.put("earned",points);
            }
            questions.add(item);
        }
        if (finished && attempt.get("score")==null) {
            db.update("update attempts set submitted_at=least(deadline,clock_timestamp()),score=? where exam=? and student=?",
                total,id,student);
            attempt = lock(id,student);
        }
        return Map.of("attempt",attempt,"questions",questions,"serverTime",now,"maximum",exam.get("maximum"));
    }

    @Scheduled(fixedDelay=1000)
    public void expire() {
        var due = db.queryForList("""
            select * from attempts where submitted_at is null and deadline<=now()
            order by deadline limit 100 for update skip locked
            """);
        for (var attempt : due) view(access.one("select * from exams where id=?",attempt.get("exam")),attempt,true);
    }

    @GetMapping("/exams/{id}/results")
    List<Map<String,Object>> results(@RequestHeader("Authorization") String auth,@PathVariable long id) {
        access.user(auth).check(TEACHER);
        var exam = exam(auth,id);
        return db.queryForList("""
            select m.student,a.username,t.deadline,t.submitted_at,t.score,
              case when t.score is not null then 'SUBMITTED' when t.deadline<=clock_timestamp() then 'GRADING'
                   when t.deadline is not null then 'STARTED' when ?<=clock_timestamp() then 'ABSENT'
                   else 'NOT_STARTED' end as status
            from memberships m join accounts a on a.id=m.student
            left join attempts t on t.student=m.student and t.exam=?
            where m.class_id=? order by m.student
            """,exam.get("ends"),id,exam.get("class_id"));
    }
}
