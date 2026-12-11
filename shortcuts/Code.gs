// Install a separate copy in each person's own, unshared Apps Script project.
const LIMIT_BYTES = 10 * 1024 * 1024;
const HEX = /^[0-9a-f]{64}$/i;

function randomKey_() {
  return (Utilities.getUuid() + Utilities.getUuid()).replace(/-/g, '');
}

function setup() {
  const lock = LockService.getScriptLock();
  lock.waitLock(20000);
  try {
    const props = PropertiesService.getScriptProperties();
    const existing = props.getProperties();
    if (existing.FILE_ID || existing.WRITE_KEY || existing.BINDING) {
      if (!existing.FILE_ID || !existing.WRITE_KEY || !existing.BINDING) {
        throw new Error('기존 연결 설정이 불완전합니다. 프로젝트 속성을 확인하세요.');
      }
      return; // Running setup twice keeps both the file and its write key.
    }
    const binding = randomKey_();
    const file = DriveApp.createFile('톡플러그인 · 받은 카톡.txt', header_(binding), MimeType.PLAIN_TEXT);
    props.setProperties({FILE_ID: file.getId(), WRITE_KEY: randomKey_(), BINDING: binding});
  } finally {
    lock.releaseLock();
  }
}

function header_(binding) {
  return '톡플러그인 · 받은 카톡\n문서 ID ' + binding +
    '\n한국 시간(Asia/Seoul) · 알림 도착 시각 기준. 본문은 기기에서 가린 대화 인용문입니다.\n';
}

function equalKey_(left, right) {
  if (!HEX.test(left) || !HEX.test(right)) return false;
  let different = 0;
  for (let i = 0; i < 64; i++) different |= left.charCodeAt(i) ^ right.charCodeAt(i);
  return different === 0;
}

function parse_(input, secret) {
  if (typeof input !== 'string' || input.length > 80 * 1024) return null;
  const fields = input.split('\n');
  if (fields.length !== 5) return null;
  const [key, id, stamp, room, encoded] = fields;
  if (!equalKey_(key, secret) || !HEX.test(id) || !HEX.test(room)) return null;
  if (!/^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}(Z|[+-]\d\d:\d\d)$/.test(stamp)) return null;
  const date = new Date(stamp);
  if (!Number.isFinite(date.getTime()) || !encoded || !/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(encoded)) return null;
  const body = Utilities.newBlob(Utilities.base64Decode(encoded)).getDataAsString('UTF-8')
    .replace(/[\u0000-\u001f\u007f\u0085\u2028\u2029\u202a-\u202e\u2066-\u2069]/g, ' ').trim();
  if (!body || body.length > 20000) return null;
  return {id, room, date, body};
}

function append_(file, binding, event) {
  if (file.isTrashed() || file.getMimeType() !== MimeType.PLAIN_TEXT) return 'FILE';
  const text = file.getBlob().getDataAsString('UTF-8');
  if (!text.startsWith(header_(binding)) || !text.endsWith('\n')) return 'FILE';
  const marker = '\n기록 ' + event.id.toLowerCase() + '\n';
  if (text.includes(marker)) return 'OK ' + event.id;
  const stamp = Utilities.formatDate(event.date, 'Asia/Seoul', 'yyyy-MM-dd HH:mm:ss');
  const line = marker + stamp + ' | 대화 ' + event.room.toLowerCase().slice(0, 16) + ' | ' + event.body + '\n';
  if (file.getSize() + Utilities.newBlob(line).getBytes().length >= LIMIT_BYTES) return 'FULL';
  file.setContent(text + line);
  return 'OK ' + event.id;
}

function doPost(e) {
  const reply = s => ContentService.createTextOutput(s).setMimeType(ContentService.MimeType.TEXT);
  const props = PropertiesService.getScriptProperties().getProperties();
  if (!props.WRITE_KEY || !props.FILE_ID || !props.BINDING) return reply('SETUP');
  let event;
  try {
    event = parse_(e && e.postData && e.postData.contents, props.WRITE_KEY);
  } catch (_) { return reply('INVALID'); }
  if (!event) return reply('INVALID');
  const lock = LockService.getScriptLock();
  if (!lock.tryLock(15000)) return reply('RETRY');
  try {
    return reply(append_(DriveApp.getFileById(props.FILE_ID), props.BINDING, event));
  } catch (_) {
    return reply('RETRY');
  } finally {
    lock.releaseLock();
  }
}
