// TubeNest desktop engine: runs yt-dlp + ffmpeg on the laptop.
// yt-dlp and Deno (its JavaScript helper for YouTube) are downloaded on first run and kept up to date.
const { app } = require('electron');
const { spawn, execFile } = require('child_process');
const fs = require('fs');
const path = require('path');
const https = require('https');
const os = require('os');

const IS_WIN = process.platform === 'win32';
const IS_MAC = process.platform === 'darwin';
const binDir = () => path.join(app.getPath('userData'), 'bin');
const ytdlpPath = () => path.join(binDir(), IS_WIN ? 'yt-dlp.exe' : 'yt-dlp');
const denoPath = () => path.join(binDir(), IS_WIN ? 'deno.exe' : 'deno');
const statePath = () => path.join(app.getPath('userData'), 'state.json');
const histPath = () => path.join(app.getPath('userData'), 'history.json');

function ffmpegPath() {
  let p = require('ffmpeg-static');
  return p ? p.replace('app.asar', 'app.asar.unpacked') : null;
}

const E = {
  ready: false, error: '', updating: false, version: '',
  jobs: [], listener: null, running: 0, max: 2, procs: new Map(),
};

function emit(type, data = {}) { data.type = type; if (E.listener) E.listener(data); }
function readJson(p, d) { try { return JSON.parse(fs.readFileSync(p, 'utf8')); } catch (e) { return d; } }
function writeJson(p, v) { try { fs.writeFileSync(p, JSON.stringify(v)); } catch (e) {} }
const state = () => readJson(statePath(), {});
function setState(k, v) { const s = state(); s[k] = v; writeJson(statePath(), s); }

function engineState(extra = {}) {
  return Object.assign({ ready: E.ready, error: E.error, updating: E.updating, version: E.version, lastUpdate: state().lastUpdate || 0 }, extra);
}

// ---------- downloads of the tools themselves ----------
function fetchTo(url, dest, redirects = 0) {
  return new Promise((resolve, reject) => {
    https.get(url, { headers: { 'User-Agent': 'TubeNest' } }, res => {
      if ([301, 302, 303, 307, 308].includes(res.statusCode) && res.headers.location && redirects < 8) {
        res.resume(); return resolve(fetchTo(new URL(res.headers.location, url).toString(), dest, redirects + 1));
      }
      if (res.statusCode !== 200) { res.resume(); return reject(new Error('HTTP ' + res.statusCode + ' for ' + url)); }
      const tmp = dest + '.part';
      const out = fs.createWriteStream(tmp);
      res.pipe(out);
      out.on('finish', () => out.close(() => { fs.renameSync(tmp, dest); resolve(dest); }));
      out.on('error', reject);
    }).on('error', reject);
  });
}

function ytdlpAsset() {
  if (IS_WIN) return 'yt-dlp.exe';
  if (IS_MAC) return 'yt-dlp_macos';
  return process.arch === 'arm64' ? 'yt-dlp_linux_aarch64' : 'yt-dlp_linux';
}
function denoAsset() {
  const a = process.arch === 'arm64' ? 'aarch64' : 'x86_64';
  if (IS_WIN) return `deno-${a}-pc-windows-msvc.zip`;
  if (IS_MAC) return `deno-${a}-apple-darwin.zip`;
  return `deno-${a}-unknown-linux-gnu.zip`;
}

async function installTools() {
  fs.mkdirSync(binDir(), { recursive: true });
  if (!fs.existsSync(ytdlpPath())) {
    emit('engine', engineState({ toast: 'First run: setting up the download engine (one time, about 60 MB)…' }));
    await fetchTo('https://github.com/yt-dlp/yt-dlp/releases/latest/download/' + ytdlpAsset(), ytdlpPath());
    if (!IS_WIN) fs.chmodSync(ytdlpPath(), 0o755);
    setState('lastUpdate', Date.now());
  }
  if (!fs.existsSync(denoPath())) {
    const zip = path.join(binDir(), 'deno.zip');
    await fetchTo('https://github.com/denoland/deno/releases/latest/download/' + denoAsset(), zip);
    await require('extract-zip')(zip, { dir: binDir() });
    fs.unlinkSync(zip);
    if (!IS_WIN) fs.chmodSync(denoPath(), 0o755);
  }
}

function run(args, opts = {}) {
  return new Promise((resolve, reject) => {
    execFile(ytdlpPath(), args, { maxBuffer: 64 * 1024 * 1024, windowsHide: true, ...opts }, (err, out, errOut) => {
      if (err) { err.stderr = errOut; return reject(err); }
      resolve(out);
    });
  });
}

async function start() {
  try {
    await installTools();
    E.version = (await run(['--version'])).trim();
    E.ready = true;
    emit('engine', engineState());
    if (Date.now() - (state().lastUpdate || 0) > 20 * 3600 * 1000) updateEngine();
  } catch (e) {
    E.error = (e.message || String(e)).slice(0, 200);
    emit('engine', engineState());
  }
}

async function updateEngine() {
  if (E.updating || !E.ready) return;
  E.updating = true; emit('engine', engineState());
  let msg;
  try {
    const out = await run(['-U']);
    setState('lastUpdate', Date.now());
    E.version = (await run(['--version'])).trim();
    msg = /up to date/i.test(out) ? 'Engine already up to date' : 'Engine updated';
  } catch (e) { msg = 'Update failed: ' + friendly(e.stderr || e.message); }
  E.updating = false;
  emit('engine', engineState({ toast: msg }));
}

function baseArgs() {
  const a = ['--no-warnings', '--js-runtimes', 'deno:' + denoPath()];
  const ff = ffmpegPath(); if (ff && fs.existsSync(ff)) a.push('--ffmpeg-location', ff);
  return a;
}

// ---------- look up a link ----------
async function probe(reqId, url, playlist) {
  const ev = { reqId };
  try {
    await waitReady();
    const out = await run([...baseArgs(), '--dump-single-json', '--flat-playlist', '--skip-download', playlist ? '--yes-playlist' : '--no-playlist', url]);
    ev.ok = true; ev.info = summarise(JSON.parse(out), url);
  } catch (e) { ev.ok = false; ev.error = friendly(e.stderr || e.message); }
  emit('probe', ev);
}

// ---------- search YouTube inside the app ----------
async function search(reqId, url, start, end) {
  const ev = { reqId, start };
  try {
    await waitReady();
    const out = await run([...baseArgs(), '--dump-single-json', '--flat-playlist', '--skip-download', '--playlist-items', `${start}:${end}`, url]);
    ev.ok = true; ev.items = searchItems(JSON.parse(out));
  } catch (e) { ev.ok = false; ev.error = friendly(e.stderr || e.message); }
  emit('search', ev);
}
// ---------- key takeaways: the talk's own captions, chapters and description ----------
async function notes(reqId, url) {
  const ev = { reqId };
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'tn-notes-'));
  try {
    await waitReady();
    let failure = null;
    try {
      await run([...baseArgs(), '-o', path.join(dir, 'v.%(ext)s'), '--skip-download', '--no-playlist', '--ignore-errors',
        '--write-info-json', '--write-subs', '--write-auto-subs', '--sub-langs', 'en,en-US,en-GB,en-IN,en-orig,hi', '--sub-format', 'vtt', url]);
    } catch (e) { failure = e; }
    const infoP = path.join(dir, 'v.info.json');
    if (!fs.existsSync(infoP)) throw failure || new Error("Couldn't read this video");
    const j = JSON.parse(fs.readFileSync(infoP, 'utf8'));
    const subs = fs.readdirSync(dir).filter(f => f.endsWith('.vtt'));
    const order = ['en', 'en-US', 'en-GB', 'en-IN', 'en-orig', 'hi'];
    const pick = order.map(l => `v.${l}.vtt`).find(n => subs.includes(n)) || subs[0];
    Object.assign(ev, { ok: true, id: j.id, title: j.title || '', channel: j.channel || j.uploader || '', duration: j.duration || 0,
      description: (j.description || '').slice(0, 6000),
      chapters: (j.chapters || []).map(c => ({ start: c.start_time || 0, title: c.title || '' })),
      lang: pick ? pick.slice(2, -4) : '', vtt: pick ? fs.readFileSync(path.join(dir, pick), 'utf8').slice(0, 3000000) : '' });
  } catch (e) { ev.ok = false; ev.error = friendly(e.stderr || e.message); }
  finally { try { fs.rmSync(dir, { recursive: true, force: true }); } catch (e) {} }
  emit('notes', ev);
}

function searchItems(j) {
  return (j.entries || []).filter(e => e && String(e.id || '').length === 11 && /watch\?v=|\/shorts\//.test(e.url || ''))
    .map(e => ({ id: e.id, url: e.url, title: e.title || '', channel: e.channel || e.uploader || '', duration: e.duration || 0,
      views: e.view_count || 0, live: e.live_status === 'is_live' || e.live_status === 'is_upcoming',
      isShort: /\/shorts\//.test(e.url), thumb: `https://i.ytimg.com/vi/${e.id}/mqdefault.jpg` }));
}

function lastThumb(o) { const t = o.thumbnails || []; return t.length ? (t[t.length - 1].url || '') : (o.thumbnail || ''); }
function summarise(j, url) {
  const isList = j._type === 'playlist' || Array.isArray(j.entries);
  const s = { title: j.title || url, uploader: j.uploader || j.channel || '', duration: j.duration || 0, views: j.view_count || 0, isPlaylist: isList };
  let thumb = j.thumbnail || '';
  if (isList) {
    const en = j.entries || [];
    s.count = j.playlist_count || en.length;
    s.entries = en.slice(0, 60).map(e => ({ title: e.title, duration: e.duration || 0 }));
    if (!thumb && en[0]) thumb = lastThumb(en[0]);
  }
  s.thumb = thumb || lastThumb(j);
  s.heights = [...new Set((j.formats || []).filter(f => f.height && f.vcodec !== 'none').map(f => f.height))].sort((a, b) => a - b);
  s.isShort = /\/shorts\//.test(url) || (j.width && j.height && j.width < j.height);
  return s;
}

// ---------- queue ----------
let seq = 0;
function toJson(j) { const { proc, ...rest } = j; return rest; }

function enqueue(spec) {
  const job = {
    id: 'j' + Date.now() + '-' + (++seq), url: spec.url, kind: spec.kind || 'video', quality: spec.quality || 'best',
    audioFormat: spec.audioFormat || 'mp3', subs: !!spec.subs, sponsor: !!spec.sponsor, playlist: !!spec.playlist,
    title: spec.title || spec.url, thumb: spec.thumb || '', created: Date.now(),
    status: 'queued', progress: 0, eta: -1, stage: 'Waiting in line', error: '', item: '', files: [],
  };
  E.jobs.unshift(job);
  emit('job', toJson(job));
  pump();
  return job.id;
}

function pump() {
  while (E.running < E.max) {
    const next = [...E.jobs].reverse().find(j => j.status === 'queued');
    if (!next) return;
    E.running++;
    runJob(next).finally(() => { E.running--; pump(); });
  }
}

function cancel(id) {
  const j = E.jobs.find(x => x.id === id); if (!j) return;
  if (j.status === 'queued' || j.status === 'running') {
    j.status = 'cancelled'; j.stage = 'Cancelled';
    const p = E.procs.get(id); if (p) { try { IS_WIN ? spawn('taskkill', ['/pid', String(p.pid), '/T', '/F']) : p.kill('SIGTERM'); } catch (e) {} }
  }
  emit('job', toJson(j));
}
function clearFinished() { E.jobs = E.jobs.filter(j => j.status === 'queued' || j.status === 'running'); }
const activeCount = () => E.jobs.filter(j => j.status === 'queued' || j.status === 'running').length;

async function waitReady() {
  for (let i = 0; i < 1200 && (!E.ready || E.updating); i++) {
    if (E.error) throw new Error('Engine failed to start: ' + E.error);
    await new Promise(r => setTimeout(r, 250));
  }
}

// Where finished files go. Default: this computer's Videos / Music folders.
// If you pick Google Drive or OneDrive (their desktop apps sync a folder), files land there instead.
function cloudFolders() {
  const out = {};
  const home = app.getPath('home');
  const ok = p => { try { return p && fs.statSync(p).isDirectory(); } catch (e) { return false; } };
  // OneDrive
  for (const p of [process.env.OneDriveConsumer, process.env.OneDrive, path.join(home, 'OneDrive')]) if (ok(p)) { out.onedrive = p; break; }
  // Google Drive for desktop
  const g = [];
  if (process.platform === 'win32') for (const l of 'GHIJKLMNOPQRSTUVWXYZDEF') g.push(l + ':\\My Drive');
  g.push(path.join(home, 'Google Drive', 'My Drive'), path.join(home, 'My Drive'), path.join(home, 'Google Drive'));
  try {
    const cs = path.join(home, 'Library', 'CloudStorage');
    for (const d of fs.readdirSync(cs)) {
      if (d.startsWith('GoogleDrive')) g.unshift(path.join(cs, d, 'My Drive'));
      if (d.startsWith('OneDrive') && !out.onedrive) out.onedrive = path.join(cs, d);
    }
  } catch (e) {}
  for (const p of g) if (ok(p)) { out.gdrive = p; break; }
  return out;
}

function saveTo() {
  const s = state();
  const t = s.saveTo || (cloudFolders().gdrive ? 'gdrive' : 'local');
  if (t === 'custom' && s.saveFolder) return { kind: t, base: s.saveFolder };
  if (t === 'gdrive' || t === 'onedrive') { const c = cloudFolders()[t]; if (c) return { kind: t, base: c }; }
  return { kind: 'local', base: null };
}

function outDir(kind) {
  const t = saveTo();
  if (t.kind === 'custom') return kind === 'audio' ? path.join(t.base, 'Audio') : t.base;
  if (t.base) return path.join(t.base, 'TubeNest', kind === 'audio' ? 'Audio' : '');
  const base = kind === 'audio' ? app.getPath('music') : app.getPath('videos');
  return path.join(base, 'TubeNest');
}

async function quickTitle(job) {
  try {
    const out = await run([...baseArgs(), '--print', '%(title)s', '--print', '%(thumbnail)s', '--skip-download', '--no-playlist', job.url]);
    const l = out.trim().split(/\r?\n/);
    if (l[0]) job.title = l[0]; if (l[1]) job.thumb = l[1];
    emit('job', toJson(job));
  } catch (e) {}
}

const STAGES = [
  [/^\[Merger\]/, 'Joining video + sound'], [/^\[ExtractAudio\]/, 'Making audio file'],
  [/^\[EmbedSubtitle\]/, 'Adding subtitles'], [/^\[EmbedThumbnail\]/, 'Adding cover art'],
  [/^\[(SponsorBlock|ModifyChapters)\]/, 'Skipping sponsors'], [/^\[youtube/, 'Reading video page'],
  [/^\[download\] Destination/, 'Downloading'],
];

async function runJob(job) {
  if (job.status !== 'queued') return;
  try {
    await waitReady();
    if (job.status !== 'queued') return;
    job.status = 'running'; job.stage = 'Connecting'; emit('job', toJson(job));
    if (!job.thumb && !job.playlist) await quickTitle(job);

    const dir = outDir(job.kind);
    fs.mkdirSync(dir, { recursive: true });
    const listFile = path.join(os.tmpdir(), 'tubenest-' + job.id + '.txt');
    const name = job.playlist ? '%(playlist_title).60B/%(playlist_index)03d - %(title).80B [%(id)s].%(ext)s' : '%(title).90B [%(id)s].%(ext)s';
    const a = [...baseArgs(), '--newline', '--no-mtime', '--embed-metadata', '-N', '4',
      '-P', dir, '-o', name, '--print-to-file', 'after_move:filepath', listFile,
      '--progress-template', 'download:[TN]%(progress._percent_str)s|%(progress.eta)s',
      job.playlist ? '--yes-playlist' : '--no-playlist'];
    if (job.playlist) a.push('--ignore-errors');
    if (job.kind === 'audio') {
      a.push('-f', 'ba/b', '-x', '--audio-format', job.audioFormat, '--audio-quality', '0', '--embed-thumbnail');
    } else {
      a.push('-f', 'bv*+ba/b', '-S', (job.quality === 'best' ? 'res' : 'res:' + job.quality) + ',ext:mp4:m4a', '--merge-output-format', 'mp4');
      if (job.subs) a.push('--write-subs', '--write-auto-subs', '--sub-langs', 'en.*,hi', '--embed-subs');
    }
    if (job.sponsor) a.push('--sponsorblock-remove', 'sponsor,selfpromo,interaction');
    a.push(job.url);

    let errText = '', last = 0;
    await new Promise((resolve, reject) => {
      const p = spawn(ytdlpPath(), a, { windowsHide: true });
      E.procs.set(job.id, p);
      const onLine = line => {
        const m = line.match(/^\[TN\]\s*([\d.]+)%\|(\S+)/);
        if (m) { job.progress = +m[1]; job.eta = m[2] === 'NA' ? -1 : +m[2]; job.stage = 'Downloading'; }
        const it = line.match(/item (\d+) of (\d+)/); if (it) job.item = it[1] + ' of ' + it[2];
        for (const [re, st] of STAGES) if (re.test(line)) job.stage = st;
        if (/ERROR/.test(line)) errText = line;
        const now = Date.now(); if (now - last > 400) { last = now; emit('job', toJson(job)); }
      };
      let buf = '';
      const feed = d => { buf += d.toString(); let i; while ((i = buf.search(/[\r\n]/)) >= 0) { const l = buf.slice(0, i).trim(); buf = buf.slice(i + 1); if (l) onLine(l); } };
      p.stdout.on('data', feed); p.stderr.on('data', feed);
      p.on('error', reject);
      p.on('close', code => { E.procs.delete(job.id); code === 0 ? resolve() : reject(new Error(errText || ('yt-dlp exited with ' + code))); });
    });
    if (job.status === 'cancelled') return;
    const files = fs.existsSync(listFile) ? fs.readFileSync(listFile, 'utf8').split(/\r?\n/).filter(Boolean) : [];
    try { fs.unlinkSync(listFile); } catch (e) {}
    const uniq = [...new Set(files)].filter(f => fs.existsSync(f));
    if (!uniq.length) throw new Error('Nothing was downloaded');
    job.files = uniq.map(f => ({ name: path.basename(f), uri: f, path: f, size: fs.statSync(f).size, mime: job.kind === 'audio' ? 'audio/*' : 'video/mp4' }));
    job.status = 'done'; job.progress = 100; job.stage = 'Saved';
    addHistory(job);
    emit('done-note', { title: job.title, kind: job.kind });
  } catch (e) {
    if (job.status !== 'cancelled') { job.status = 'error'; job.error = friendly(e.stderr || e.message); job.stage = 'Failed'; }
  } finally {
    emit('job', toJson(job));
  }
}

function friendly(m) {
  m = String(m || '');
  const lines = m.split(/\r?\n/);
  const err = (lines.reverse().find(l => /ERROR/.test(l)) || lines.find(l => l.trim()) || m).replace(/^.*?ERROR:\s*/, '').trim();
  if (/Sign in to confirm/i.test(err)) return "YouTube asked to confirm you're not a bot. Try again later or on another network.";
  if (/Private video/i.test(err)) return 'This video is private.';
  if (/members-only|Join this channel/i.test(err)) return 'Members-only video.';
  if (/Unsupported URL/i.test(err)) return "That doesn't look like a video link.";
  if (/HTTP Error 403/.test(err)) return 'YouTube refused the download (403). Click Update engine in Settings, then retry.';
  if (/ENOTFOUND|EAI_AGAIN|getaddrinfo/i.test(err)) return 'No internet connection.';
  return err.slice(0, 220);
}

// ---------- library ----------
function library() { return readJson(histPath(), []); }
function addHistory(job) {
  const h = library();
  h.unshift({ id: job.id, title: job.title, thumb: job.thumb, kind: job.kind, url: job.url, when: Date.now(), playlist: job.playlist, files: job.files });
  writeJson(histPath(), h.slice(0, 1000));
}
function forget(id) { writeJson(histPath(), library().filter(x => x.id !== id)); }

module.exports = { E, cloudFolders, saveTo, setState, state, start, updateEngine, engineState, probe, search, searchItems, notes, enqueue, cancel, clearFinished, activeCount, library, forget, outDir, toJson };
