// Run against an isolated test database with the packaged Java service stopped.
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { setTimeout as sleep } from 'node:timers/promises';
import { once } from 'node:events';
import assert from 'node:assert/strict';

const base = 'http://127.0.0.1:' + (process.env.LMS_PORT || 8080) + '/api';
const unique = () => randomBytes(16).toString('hex');
const time = offset => new Date(Date.now()+offset).toISOString();
let server;
async function start() {
  server = spawn('java',['-jar','backend/target/lms-server.jar'],{stdio:['ignore','ignore','inherit']});
  for(let i=0;i<100;i++) {
    assert.equal(server.exitCode,null);
    if (await fetch(base+'/classes').catch(()=>null)) return;
    await sleep(100);
  }
  throw new Error('Java did not start');
}
async function stop() {
  if (!server || server.exitCode!==null || server.signalCode) return;
  const exited = once(server,'exit');
  server.kill('SIGTERM');
  await exited;
}
async function api(path,token,data,method='POST') {
  const response = await fetch(base+path,{method,headers:{
    'Content-Type':'application/json',Authorization:'Bearer '+token
  },body:JSON.stringify(data)});
  assert.ok(response.ok,path+' '+response.status);
  const text=await response.text();
  return text && JSON.parse(text);
}
const login=async credentials => (await api('/login','',credentials)).token;
try {
  const present = await fetch(base+'/classes').catch(()=>null);
  assert.equal(present,null,'Stop the test Java service first');
  await start();
  const admin=await login({username:'admin',password:process.env.LMS_ADMIN_PASSWORD});
  const account=async role=>{
    const credentials={username:unique(),password:unique()};
    const {id}=await api('/users',admin,{...credentials,role});
    return {id,credentials,token:await login(credentials)};
  };
  const teacher=await account('TEACHER');
  const student=await account('STUDENT');
  const t=teacher.token;
  const c=(await api('/classes',t,{name:'重启恢复',teacher:teacher.id})).id;
  await api('/classes/'+c+'/students',t,{username:student.credentials.username});
  const course='/courses/'+(await api('/courses',t,{title:'恢复测试'})).id;
  await api(course+'/classes/'+c,t,undefined,'PUT');
  const question=(await api(course+'/questions',t,{prompt:'判断',kind:'BOOLEAN',options:['对','错'],correct:[0]})).id;
  const paperId=(await api(course+'/papers',t,{title:'测试',items:[{question,points:7}]})).id;
  const exam='/exams/'+(await api('/exams',t,{classId:c,paperId,starts:time(-1000),ends:time(3000),minutes:1})).id;
  await api(exam+'/start',student.token,{});
  await api(exam+'/answers/0',student.token,{revision:1,choices:[0]},'PUT');
  await stop();
  await sleep(3200);
  await start();
  const fresh=await login(teacher.credentials);
  await sleep(1500);
  const rows=await api(exam+'/results',fresh,undefined,'GET');
  assert.equal(rows[0].score,7);
  assert.equal(rows[0].status,'SUBMITTED');
  console.log('PASS offline auto-submit after Java restart without student login');
} finally {
  await stop();
}
