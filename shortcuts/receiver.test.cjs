const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const { randomUUID } = require('node:crypto');
const { test } = require('node:test');

function fixture() {
  const files = new Map();
  const settings = {};
  const reply = s => ({ text: s, setMimeType() { return this; } });
  const lock = { held: false, waitLock() { this.held = true; },
    tryLock() { if (this.held) return false; this.held = true; return true; },
    releaseLock() { this.held = false; } };
  const blob = value => ({
    getDataAsString: () => Buffer.from(value).toString('utf8'),
    getBytes: () => Buffer.from(value)
  });
  const env = vm.createContext({
    Utilities: {getUuid: randomUUID, newBlob: blob, base64Decode: s => Buffer.from(s, 'base64'),
                formatDate: d => new Date(d.valueOf() + 9 * 3600000).toISOString().slice(0, 19).replace('T', ' ')},
    MimeType: {PLAIN_TEXT: 'text/plain'}, ContentService: {createTextOutput: reply, MimeType: {TEXT: 'text/plain'}},
    LockService: {getScriptLock: () => lock},
    PropertiesService: {getScriptProperties: () => ({getProperties: () => ({...settings}), setProperties: v => Object.assign(settings, v)})},
    DriveApp: {createFile(name, data, mime) {
      const id = randomUUID();
      const file = { name, data, writes: 0, getId: () => id, getMimeType: () => mime, isTrashed: () => false,
        getBlob: () => blob(file.data), getSize: () => Buffer.byteLength(file.data),
        setContent(s) { assert.ok(lock.held); file.writes++; file.data = s; } };
      files.set(id, file);
      return file;
    }, getFileById: id => files.get(id)}
  });
  vm.runInContext(fs.readFileSync(__dirname+'/Code.gs','utf8'), env);
  env.setup();
  const file = files.get(settings.FILE_ID);
  const send = (body, options={}) => {
    const wire = [settings.WRITE_KEY, 'a'.repeat(64), '2026-12-10T16:00:00.000Z', 'b'.repeat(64),
      Buffer.from(body).toString('base64')];
    for (const [i,v] of Object.entries(options)) wire[i] = v;
    return env.doPost({postData:{contents:wire.join('\n')}}).text;
  };
  return { files, settings, env, file, send, lock };
}

test('one file, idempotent setup and retries, independent repeat, Korean date', () => {
  const a=fixture();
  a.env.setup();
  assert.equal(a.files.size, 1);
  for(let i=0;i<4;i++) assert.equal(a.send('회의 준비'), 'OK '+'a'.repeat(64));
  assert.equal(a.file.writes, 1);
  assert.match(a.file.data, /2026-12-11 01:00:00/);
  assert.equal(a.send('회의 준비',{1:'c'.repeat(64),2:'2026-12-10T16:01:00.000Z'}),'OK '+'c'.repeat(64));
  assert.equal(a.file.data.match(/회의 준비/g).length,2);
});
test('concurrent delivery waits or retries instead of overwriting', () => {
  const a=fixture();
  a.lock.held=true;
  assert.equal(a.send('잠금'), 'RETRY');
  assert.equal(a.file.writes,0);
  a.lock.held=false;
  assert.equal(a.send('잠금'),'OK '+'a'.repeat(64));
});
test('key from another installation, corrupt input and wrong bound file are rejected', () => {
  const a=fixture(), b=fixture();
  for(const overrides of [{0:b.settings.WRITE_KEY},{1:'bad'},{2:'no date'},{3:'room name'},{4:'!!!'}]) {
    assert.equal(a.send('표본',overrides),'INVALID');
  }
  assert.equal(a.file.writes,0);
  a.file.data=b.file.data;
  assert.equal(a.send('표본'),'FILE');
  assert.equal(a.file.data,b.file.data);
});
test('lost acknowledgement after Drive commit does not duplicate; no deleting data when full', () => {
  const a=fixture(), write=a.file.setContent.bind(a.file);
  a.file.setContent=s=>{write(s); throw Error('reply lost');};
  assert.equal(a.send('예시'),'RETRY');
  assert.equal(a.send('예시'),'OK '+'a'.repeat(64));
  assert.equal(a.file.writes,1);
  a.file.getSize=()=>10*1024*1024;
  assert.equal(a.send('다음',{1:'d'.repeat(64)}),'FULL');
  assert.equal(a.file.writes,1);
});
