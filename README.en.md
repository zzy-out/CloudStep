# CloudStep

[简体中文](README.md) · English

CloudStep is an open-source, self-hosted learning management system for small classes. Teachers and students join live lessons, manage coursework, and take exams through a web browser.

## Features

- **Teaching** — Manage accounts, classes, courses, schedules, materials, and attendance.
- **Live classrooms** — Hold audio and video lessons for classes of up to 30 students and one teacher. Teachers can share their screens. Students can share after the teacher approves and they select what to share.
- **Assignments** — Publish assignments, accept submissions and attachments, and provide grades and feedback.
- **Exams** — Build question banks and papers, save answers during an exam, automatically submit at the deadline, and grade objective questions.

## Run locally

Install OpenJDK 21, Maven 3.9, Node.js 22.12 or newer, and PostgreSQL. Create an empty PostgreSQL database and a dedicated account with permission to create tables. Use a separate database for integration tests, which create accounts and classes.

From the repository root, set the database credentials and generate local secrets. Run the services in the same shell so the Java and media services share the same media secret.

```sh
export LMS_DB_URL=jdbc:postgresql://127.0.0.1:5432/lms_test
export LMS_DB_USER=lms
export LMS_DB_PASSWORD='your-database-password'
export LMS_ADMIN_PASSWORD="$(openssl rand -hex 20)"
export LMS_MEDIA_SECRET="$(openssl rand -hex 32)"
export LMS_PORT=8080 MEDIA_PORT=4090

(cd media-server && npm ci)
(cd backend && mvn package)
node media-server/server.js &
MEDIA_PID=$!
java -jar backend/target/lms-server.jar &
JAVA_PID=$!
(cd frontend && npm ci && npm run dev)
```

Open [the local app](http://localhost:5173/) and sign in as `admin` with the password set on first startup. Keep that password for subsequent runs against the same database. Create teacher and student accounts, then add students to a class and link the class to a course. Use separate browser profiles or a private window to test both roles in the same classroom. After stopping Vite, stop the two background services with `kill "$JAVA_PID" "$MEDIA_PID"`.

For deployment settings, media connectivity, and interface details, see the [local integration guide in Chinese](docs/课堂联调.md).

## Architecture and verification

CloudStep uses Vue 3 and TypeScript in the browser, Spring Boot and PostgreSQL for application services, and Node.js with mediasoup and its native C++ worker for media forwarding. Install OpenJDK separately when building or deploying the Java service. The application package contains no bundled Java runtime.

- Run `npm run build` in [frontend](frontend/) to type-check and build the web app.
- Run `npm test` in [media-server](media-server/) for media authorization and forwarding checks.
- With the services running against a test database, run [classroom.mjs](tests/classroom.mjs) and [backend.mjs](tests/backend.mjs) with Node.js. The [backend guide in Chinese](docs/后端接口.md) covers API behavior and the restart recovery test.

Local audio and video have been tested in two browsers. Sustained 31-person calls and TURN connectivity over a public network still require validation. See the [release review in Chinese](docs/architecture/04-开源发布审查.md).

## Contributing and licensing

Report reproducible problems through GitHub Issues and submit changes through pull requests. See the [contribution guide in Chinese](CONTRIBUTING.md) for local verification and reporting guidance.

CloudStep's own code is licensed under [Apache-2.0](LICENSE). Third-party components retain their respective licenses.
