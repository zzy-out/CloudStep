CREATE TABLE IF NOT EXISTS accounts (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username text NOT NULL UNIQUE,
    credentials text NOT NULL,
    role text NOT NULL CHECK (role IN ('ADMIN','TEACHER','STUDENT'))
);
CREATE TABLE IF NOT EXISTS classes (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name text NOT NULL,
    teacher bigint NOT NULL REFERENCES accounts(id)
);
CREATE TABLE IF NOT EXISTS memberships (
    class_id bigint REFERENCES classes(id),
    student bigint REFERENCES accounts(id),
    PRIMARY KEY (class_id, student)
);
CREATE TABLE IF NOT EXISTS lessons (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    class_id bigint NOT NULL REFERENCES classes(id),
    ended boolean NOT NULL DEFAULT false
);
CREATE UNIQUE INDEX IF NOT EXISTS one_live_lesson ON lessons(class_id) WHERE NOT ended;

ALTER TABLE accounts ADD COLUMN IF NOT EXISTS display_name text;
CREATE TABLE IF NOT EXISTS courses (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    title text NOT NULL, description text NOT NULL,
    teacher bigint NOT NULL REFERENCES accounts(id),
    archived boolean NOT NULL DEFAULT false
);
CREATE TABLE IF NOT EXISTS offerings (
    course_id bigint REFERENCES courses(id), class_id bigint REFERENCES classes(id),
    PRIMARY KEY(course_id,class_id)
);
CREATE TABLE IF NOT EXISTS schedule (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    course_id bigint NOT NULL, class_id bigint NOT NULL,
    teacher bigint NOT NULL REFERENCES accounts(id),
    starts timestamptz NOT NULL, ends timestamptz NOT NULL CHECK(ends>starts),
    cancelled boolean NOT NULL DEFAULT false,
    FOREIGN KEY(course_id,class_id) REFERENCES offerings
);
ALTER TABLE lessons ADD COLUMN IF NOT EXISTS slot bigint UNIQUE REFERENCES schedule(id);
CREATE TABLE IF NOT EXISTS removed (
    lesson bigint REFERENCES lessons(id), student bigint REFERENCES accounts(id),
    PRIMARY KEY(lesson,student)
);
CREATE TABLE IF NOT EXISTS rollcalls (
    lesson bigint PRIMARY KEY REFERENCES lessons(id), closed boolean NOT NULL DEFAULT false
);
CREATE TABLE IF NOT EXISTS attendance (
    lesson bigint REFERENCES rollcalls(lesson), student bigint REFERENCES accounts(id),
    signed_at timestamptz, PRIMARY KEY(lesson,student)
);
CREATE TABLE IF NOT EXISTS homework (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    course_id bigint NOT NULL, class_id bigint NOT NULL,
    title text NOT NULL, instructions text NOT NULL,
    maximum integer NOT NULL CHECK(maximum>0), deadline timestamptz NOT NULL,
    FOREIGN KEY(course_id,class_id) REFERENCES offerings
);
CREATE TABLE IF NOT EXISTS submissions (
    task bigint REFERENCES homework(id), student bigint REFERENCES accounts(id),
    revision integer NOT NULL, content text NOT NULL, submitted_at timestamptz NOT NULL,
    score integer, feedback text, PRIMARY KEY(task,student)
);
CREATE TABLE IF NOT EXISTS files (
    id uuid PRIMARY KEY, filename text NOT NULL, title text NOT NULL,
    course_id bigint REFERENCES courses(id), task bigint, student bigint,
    FOREIGN KEY(task,student) REFERENCES submissions,
    CHECK ((course_id IS NOT NULL AND task IS NULL AND student IS NULL)
        OR (course_id IS NULL AND task IS NOT NULL AND student IS NOT NULL))
);
CREATE TABLE IF NOT EXISTS questions (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    course_id bigint NOT NULL REFERENCES courses(id), content text NOT NULL
);
CREATE TABLE IF NOT EXISTS papers (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    course_id bigint NOT NULL REFERENCES courses(id), title text NOT NULL, items text NOT NULL
);
CREATE TABLE IF NOT EXISTS exams (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    course_id bigint NOT NULL, class_id bigint NOT NULL, title text NOT NULL,
    starts timestamptz NOT NULL, ends timestamptz NOT NULL CHECK(ends>starts),
    minutes integer NOT NULL CHECK(minutes>0), snapshot text NOT NULL, maximum integer NOT NULL,
    FOREIGN KEY(course_id,class_id) REFERENCES offerings
);
CREATE TABLE IF NOT EXISTS attempts (
    exam bigint REFERENCES exams(id), student bigint REFERENCES accounts(id),
    deadline timestamptz NOT NULL, submitted_at timestamptz, score integer,
    PRIMARY KEY(exam,student)
);
CREATE TABLE IF NOT EXISTS answers (
    exam bigint, student bigint, position integer, revision integer NOT NULL,
    choices text NOT NULL, PRIMARY KEY(exam,student,position),
    FOREIGN KEY(exam,student) REFERENCES attempts
);
CREATE INDEX IF NOT EXISTS due_attempts ON attempts(deadline) WHERE submitted_at IS NULL;
CREATE INDEX IF NOT EXISTS student_classes ON memberships(student,class_id);
CREATE INDEX IF NOT EXISTS course_files ON files(course_id);
CREATE INDEX IF NOT EXISTS task_files ON files(task,student);
ALTER TABLE files ADD COLUMN IF NOT EXISTS uploaded_at timestamptz DEFAULT now();
CREATE TABLE IF NOT EXISTS classroom_actions (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    lesson bigint NOT NULL REFERENCES lessons(id),
    actor bigint NOT NULL REFERENCES accounts(id),
    action text NOT NULL, target bigint, source text,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
