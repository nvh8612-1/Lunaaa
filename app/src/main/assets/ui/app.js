// Giao diện <-> Android. AndroidBridge do MainActivity cung cấp qua WebAppBridge.
const QUICK_ROOM = 'gaming-lunaaa-Roblox';   // đồng bộ với RecoveryState.QUICK_ROOM
const DEFAULT_AVATAR = 'https://api.dicebear.com/7.x/avataaars/svg?seed=LunaaDefault';
const SPEAK_THRESHOLD = 0.02;

const S = {
  tab: 'room',
  inCall: false,
  room: '',
  micOn: true,
  speakerOn: true,
  screenOn: false,
  lastRoom: '',
  silence: false,
  peers: [],
  volumes: {},
  levels: {},
  timerId: null,
  seconds: 0,
  unread: 0,
};

const $ = id => document.getElementById(id);
const hasBridge = fn => !!(window.AndroidBridge && typeof window.AndroidBridge[fn] === 'function');
const call = (fn, ...a) => { if (hasBridge(fn)) { try { window.AndroidBridge[fn](...a); } catch (e) {} } };
const avatarOf = seed => `https://api.dicebear.com/7.x/avataaars/svg?seed=${encodeURIComponent(seed)}`;
const colorOf = id => { let h = 0; for (const c of String(id)) h = (h * 31 + c.charCodeAt(0)) % 360; return `hsl(${h} 60% 48%)`; };
const initialOf = name => (name || '?').trim().charAt(0).toUpperCase();
const nowHM = () => new Date().toTimeString().slice(0, 5);
const visual = v => Math.min(1, Math.max(0, v * 3));

document.addEventListener('DOMContentLoaded', () => {
  $('selfAvatar').src = localStorage.getItem('lunaa_avatar') || DEFAULT_AVATAR;
  $('moreAvatar').src = $('selfAvatar').src;
  $('roomInput').value = QUICK_ROOM;
  $('quickRoomText').textContent = QUICK_ROOM;
  updateMicUI();
  updateSpeakerUI();
  updateShareUI();
  const previewOn = getSetting('own_preview');
  call('setSetting', 'own_preview', previewOn);
  renderCall();
  tabBar = mountTabbar041(document.querySelector('.tabdock .u041'), { onSelect: i => switchTab(TAB_NAMES[i], true) });
  // Giao diện: khôi phục theme, mount phần tử 447, 452, 451
  const theme = localStorage.getItem('lunaa_theme') || 'dark';
  document.documentElement.dataset.theme = theme;
  call('setTheme', theme === 'light');
  TOG.noise = mountToggle447(document.getElementById('swNoise'), localStorage.getItem('lunaa_noise') === '1', () => toggleStrongNoise());
  TOG.preview = mountToggle447(document.getElementById('swPreview'), getSetting('own_preview'), () => toggleSetting('own_preview'));
  aiPrompt = mountPrompt452(document.querySelector('.ai-dock .u452'), { onSubmit: aiSend, onStop: aiStop });
  mountMention451(document.querySelector('.chat-dock .u451'), { getNames: () => S.peers.map(p => p.name), onSend: t => sendChatMessage(t) });
  call('loadAiHistory');
  call('onUiReady');
});

// ---------- Tab ----------
const TAB_NAMES = ['room', 'chat', 'ai', 'more'];
let tabBar = null;
const TOG = {};
function switchTab(name, fromBar) {
  S.tab = name;
  document.querySelectorAll('.tab').forEach(t => t.classList.toggle('active', t.id === 'tab-' + name));
  if (!fromBar && tabBar) tabBar.select(TAB_NAMES.indexOf(name));
  if (name === 'chat') {
    S.unread = 0;
    updateBadge();
    setTimeout(() => $('chatList').scrollTop = $('chatList').scrollHeight, 30);
  }
  document.querySelector('.chat-dock').classList.toggle('show', name === 'chat');
  document.querySelector('.ai-dock').classList.toggle('show', name === 'ai');
  requestAnimationFrame(reportVideoRect);
}

// Nút Back của Android: trả true nếu đã xử lý
function handleBack() {
  if (document.body.classList.contains('fs')) { toggleFullscreenShare(); return true; }
  if (S.tab !== 'room') { switchTab('room'); return true; }
  return false;
}

// ---------- Vào / rời phòng ----------
function createRoom() {
  const id = $('roomInput').value.trim() || genRoomId();
  $('roomInput').value = id;
  call('createRoom', id, currentPreset());
}
function joinRoom() {
  const id = $('roomInput').value.trim();
  if (!id) { toast('Nhập mã phòng trước'); $('roomInput').focus(); return; }
  call('joinRoom', id, currentPreset());
}
function quickJoin() {
  $('roomInput').value = QUICK_ROOM;
  call('joinRoom', QUICK_ROOM, currentPreset());
}
function joinLastRoom() {
  if (!S.lastRoom) return;
  $('roomInput').value = S.lastRoom;
  call('joinRoom', S.lastRoom, currentPreset());
}
function leaveRoom() {
  call('leaveRoom');
  hideCallControls();
}
function genRoomId() { return 'lunaa-' + Math.random().toString(36).substring(2, 8); }
function currentPreset() { return document.querySelector('.chip.active')?.dataset.preset || '780p'; }

// Kotlin gọi khi vào/tạo phòng thành công
function showCallControls(roomId) {
  S.inCall = true;
  S.room = roomId;
  S.peers = [];
  S.levels = {};
  S.seconds = 0;
  if (S.timerId) clearInterval(S.timerId);
  S.timerId = setInterval(() => { S.seconds++; renderTimer(); }, 1000);
  $('chatRoomText').textContent = roomId;
  $('inviteText').textContent = roomId;
  $('statusLine').textContent = 'Trong phòng ' + roomId;
  S.micOn = true;
  updateMicUI();
  renderCall();
  renderTimer();
  if (S.tab !== 'room') switchTab('room');
}

// Kotlin gọi khi rời phòng
function hideCallControls() {
  S.inCall = false;
  S.room = '';
  S.peers = [];
  S.levels = {};
  if (S.timerId) clearInterval(S.timerId);
  S.timerId = null;
  $('statusLine').textContent = 'Chưa vào phòng';
  $('chatRoomText').textContent = 'Chưa vào phòng';
  $('inviteText').textContent = 'Chưa có phòng';
  $('micStatus').textContent = '';
  setSilenceState(false);
  renderCall();
}

// Kotlin gọi với mã phòng gần nhất
function setLastRoom(room) {
  S.lastRoom = room || '';
  $('lastRoomText').textContent = S.lastRoom;
  $('btnLastRoom').classList.toggle('hidden', !S.lastRoom);
}

// ---------- Giao diện khi trong phòng ----------
function renderCall() {
  $('joinView').classList.toggle('hidden', S.inCall);
  $('callView').classList.toggle('hidden', !S.inCall);
  $('callRoom').textContent = S.room || '----';
  renderTiles();
  requestAnimationFrame(reportVideoRect);
}

function renderTimer() {
  const m = Math.floor(S.seconds / 60), s = S.seconds % 60;
  $('callTimerText').textContent = `${m}:${String(s).padStart(2, '0')}`;
}

// Kotlin gọi với JSON [{"id","name","sharing"}]
function onParticipants(json) {
  S.peers = JSON.parse(json);
  renderTiles();
}

function renderTiles() {
  const wrap = $('tiles');
  wrap.querySelectorAll('.tile.peer, .tile.screen').forEach(n => n.remove());
  const sharer = S.peers.find(p => p.sharing);

  if (sharer) {
    const t = document.createElement('div');
    t.className = 'tile screen';
    t.innerHTML = `<div class="video-slot"></div>
      <div class="name-tag">${escapeHtml(sharer.name)} đang chia sẻ màn hình</div>
      <button class="expand" type="button" aria-label="Phóng to"><svg class="ico"><use href="#i-expand"/></svg></button>`;
    t.querySelector('.expand').addEventListener('click', e => {
      e.stopPropagation();
      toggleFullscreenShare();
    });
    wrap.prepend(t);
  }

  S.peers.forEach(p => {
    const t = document.createElement('div');
    t.className = 'tile peer';
    t.dataset.id = p.id;
    t.innerHTML = `<div class="avatar-ring"><div class="init" style="background:${colorOf(p.id)}">${escapeHtml(initialOf(p.name))}</div></div>
      <div class="name-tag">${escapeHtml(p.name)}</div>`;
    const vol = document.createElement('input');
    vol.type = 'range';
    vol.className = 'vol';
    vol.min = 0;
    vol.max = 100;
    vol.value = S.volumes[p.id] ?? 100;
    vol.setAttribute('aria-label', 'Âm lượng của ' + p.name);
    vol.addEventListener('click', e => e.stopPropagation());
    vol.addEventListener('input', () => {
      S.volumes[p.id] = Number(vol.value);
      call('setPeerVolume', p.id, Number(vol.value) / 100);
    });
    t.appendChild(vol);
    wrap.appendChild(t);
  });

  const total = S.peers.length + 1;
  wrap.classList.toggle('has-screen', !!sharer);
  document.querySelector('.stage-card').classList.toggle('sharing', !!sharer);
  wrap.classList.toggle('two', !sharer && total >= 2);
  if (!sharer) wrap.classList.remove('screen-full');
  applyLevels();
  requestAnimationFrame(reportVideoRect);
}

// Kotlin gọi 4 lần mỗi giây: {"self":0.1, "<id>":0.0}
function onAudioLevels(json) {
  S.levels = JSON.parse(json);
  applyLevels();
}

function applyLevels() {
  const selfLv = S.levels.self || 0;
  const selfTile = $('selfTile');
  selfTile.classList.toggle('speaking', S.micOn && selfLv > SPEAK_THRESHOLD);
  $('selfRing').style.boxShadow = S.micOn && selfLv > SPEAK_THRESHOLD ? `0 0 0 ${Math.round(visual(selfLv) * 8)}px rgba(61,220,132,.35)` : '';
  document.querySelectorAll('.tile.peer').forEach(t => {
    const lv = S.levels[t.dataset.id] || 0;
    t.classList.toggle('speaking', lv > SPEAK_THRESHOLD);
  });
}

// Báo Android vị trí khung chia sẻ để đặt video đúng chỗ
function reportVideoRect() {
  if (!hasBridge('setVideoRect')) return;
  const slot = document.querySelector('.video-slot');
  if (!slot || !S.inCall || S.tab !== 'room') { call('setVideoRect', 0, 0, 0, 0); return; }
  const r = slot.getBoundingClientRect();
  call('setVideoRect', r.left, r.top, r.width, r.height);
}

// ---------- Mic / loa / chia sẻ ----------
function toggleMic() {
  S.micOn = !S.micOn;
  updateMicUI();
  call('onMicToggle', S.micOn);
}
// Kotlin gọi khi mic đổi từ popup
function setMicState(on) {
  S.micOn = on;
  updateMicUI();
}
function updateMicUI() {
  const b = $('btnMic');
  b.classList.toggle('off', !S.micOn);
  b.innerHTML = `<svg class="ico"><use href="#${S.micOn ? 'i-mic' : 'i-mic-off'}"/></svg>`;
  b.title = S.micOn ? 'Tắt mic' : 'Bật mic';
  $('selfMicDot').classList.toggle('off', !S.micOn);
  if (!S.micOn) $('selfTile').classList.remove('speaking');
  renderMicStatus();
}

function renderMicStatus() {
  const el = $('micStatus');
  if (!S.inCall) { el.textContent = ''; return; }
  if (!S.micOn) el.textContent = 'Micro đang tắt';
  else if (S.silence) el.textContent = 'Không có tiếng trong 1 phút';
  else el.textContent = 'Micro đang bật';
}

// Kotlin gọi khi lâu không có ai nói
function setSilenceState(on) {
  S.silence = on;
  $('silenceBanner').classList.toggle('hidden', !on);
  renderMicStatus();
}

function toggleSpeaker() {
  S.speakerOn = !S.speakerOn;
  call('onSpeakerToggle', S.speakerOn);
  updateSpeakerUI();
}
// Kotlin gọi khi trạng thái loa đổi
function setSpeakerState(on) {
  S.speakerOn = on;
  updateSpeakerUI();
}
function updateSpeakerUI() {
  const b = $('btnSpeaker');
  b.classList.toggle('on', S.speakerOn);
  b.innerHTML = `<svg class="ico"><use href="#${S.speakerOn ? 'i-speaker' : 'i-speaker-off'}"/></svg>`;
}

function toggleScreenShare() {
  call('toggleScreenShare');
}
// Toàn màn hình: ô chia sẻ phủ kín màn hình, nút < để thoát
function toggleFullscreenShare() {
  document.body.classList.toggle('fs');
  requestAnimationFrame(reportVideoRect);
  setTimeout(reportVideoRect, 120);
}

// Kotlin gọi khi trạng thái chia sẻ đổi
function setScreenState(on) {
  S.screenOn = on;
  updateShareUI();
}
function updateShareUI() {
  $('btnShare').classList.toggle('on', S.screenOn);
  $('swShare').classList.toggle('on', S.screenOn);
  $('shareState').textContent = S.screenOn ? 'Đang chia sẻ' : 'Tắt';
}

// ---------- Chat ----------
// Kotlin gọi với JSON {"name","text","self","time","room"}
function onChatMessage(json) {
  const m = JSON.parse(json);
  $('chatEmpty')?.remove();
  const wrap = document.createElement('div');
  wrap.className = 'msg-wrap' + (m.self ? ' me' : '');
  const bubble = document.createElement('div');
  bubble.className = 'msg' + (m.self ? ' me' : '');
  bubble.innerHTML = `${m.self ? '' : `<div class="who">${escapeHtml(m.name)}</div>`}
    <div class="text">${escapeHtml(m.text)}</div>`;
  const meta = document.createElement('div');
  meta.className = 'meta';
  meta.textContent = `#${m.room || 'Local'} (${m.time || nowHM()})`;
  wrap.append(bubble, meta);
  $('chatList').appendChild(wrap);
  $('chatList').scrollTop = $('chatList').scrollHeight;

  if (!m.self && !m.hist && S.tab !== 'chat') {
    S.unread++;
    updateBadge();
  }
}

function sendChatMessage(text) {
  if (text) call('sendChat', text);
}

// Kotlin gọi khi nạp xong lịch sử Local từ máy chủ
function onLocalHistory(text) {
  const list = JSON.parse(text);
  $('chatList').innerHTML = '';
  list.forEach(m => onChatMessage(JSON.stringify(m)));
}

// Kotlin gọi với tin của kênh Local
function onLocalMessage(json) {
  onChatMessage(json);
}

function updateBadge() {
  const b = $('chatBadge');
  b.textContent = S.unread > 9 ? '9+' : String(S.unread);
  b.classList.toggle('hidden', S.unread === 0);
}

// ---------- Tab More ----------
const SETTING_DEFAULTS = { own_preview: false };
function getSetting(key) {
  const v = localStorage.getItem('lunaa_' + key);
  return v === null ? SETTING_DEFAULTS[key] : v === '1';
}
function toggleSetting(key) {
  const on = !getSetting(key);
  localStorage.setItem('lunaa_' + key, on ? '1' : '0');
  call('setSetting', key, on);
}
function toggleStrongNoise() {
  const on = localStorage.getItem('lunaa_noise') !== '1';
  localStorage.setItem('lunaa_noise', on ? '1' : '0');
  if (TOG.noise) TOG.noise.set(on);
  call('setStrongNoise', on);
  toast(on ? 'Đã bật khử tiếng ồn mạnh, áp dụng khi vào phòng mới' : 'Đã tắt khử tiếng ồn mạnh');
}
function selectPreset(preset, el) {
  document.querySelectorAll('.chip').forEach(c => c.classList.remove('active'));
  el.classList.add('active');
  call('setPreset', preset);
}

function changeAvatar() {
  const seed = Math.random().toString(36).substring(7);
  const url = avatarOf(seed);
  $('selfAvatar').src = url;
  $('moreAvatar').src = url;
  localStorage.setItem('lunaa_avatar', url);
  call('updateAvatar', url);
  toast('Đã đổi avatar');
}

function connectShizuku() { call('connectShizuku'); }
function testMic() { call('testMic'); }

function copyRoomId() {
  if (!S.room) { toast('Chưa vào phòng'); return; }
  try { navigator.clipboard.writeText(S.room); } catch (e) {}
  toast('Đã sao chép: ' + S.room);
}

// ---------- Tiện ích ----------
function toast(msg) {
  const t = document.createElement('div');
  t.textContent = msg;
  t.style.cssText = 'position:fixed;left:50%;bottom:110px;transform:translateX(-50%);z-index:20;padding:10px 16px;border-radius:14px;background:rgba(18,21,29,.95);border:1px solid rgba(255,255,255,.12);font-size:13px;box-shadow:0 10px 30px rgba(0,0,0,.4);animation:pop .25s ease';
  document.body.appendChild(t);
  setTimeout(() => t.remove(), 1800);
}

function escapeHtml(s) {
  return String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

window.addEventListener('resize', () => requestAnimationFrame(reportVideoRect));

// ---------- Cập nhật ----------
// Kotlin gọi khi GitHub có bản mới hơn bản đang cài
function setUpdateAvailable(name) {
  $('updateName').textContent = 'Phiên bản: ' + (name || '');
  $('updateDlg').classList.remove('hidden');
}
function installUpdate() {
  $('updateName').textContent = 'Đang tải bản cập nhật...';
  call('installUpdate');
}
function laterUpdate() { $('updateDlg').classList.add('hidden'); }
function setVersion(v) { /* đã bỏ hiển thị phiên bản */ }

// ---------- Giao diện sáng/tối ----------
function setTheme(light) {
  document.documentElement.dataset.theme = light ? 'light' : 'dark';
  localStorage.setItem('lunaa_theme', light ? 'light' : 'dark');
  call('setTheme', !!light);
}

// ---------- Trợ lý AI (lịch sử chỉ giữ trong phiên) ----------
S.ai = [];
let aiPrompt = null, aiThinkNode = null, aiThink = null, aiPending = false;
function aiSend(text) {
  S.ai.push({ role: 'user', text });
  aiSave();
  aiPending = true;
  const tpl = document.getElementById('thinkTpl').content.firstElementChild.cloneNode(true);
  aiThinkNode = tpl;
  aiThink = mountThinking453(tpl);
  aiRender();
  aiPrompt.setGenerating(true);
  call('askAi', JSON.stringify({ messages: S.ai.slice(-20) }));
}
function aiStop() {
  if (!aiPending) return;
  aiPending = false;
  aiThink.done('Đã dừng');
  aiPrompt.setGenerating(false);
}
// Kotlin gọi khi AI trả lời
function onAiReply(text) {
  if (!aiPending) return;
  aiPending = false;
  S.ai.push({ role: 'model', text });
  aiSave();
  aiThink.done(null);
  aiPrompt.setGenerating(false);
  aiRender();
}
function aiRender() {
  const box = $('aiList');
  box.innerHTML = '';
  S.ai.forEach(m => {
    const d = document.createElement('div');
    d.className = 'msg' + (m.role === 'user' ? ' me' : '');
    d.textContent = m.text;
    box.appendChild(d);
  });
  if (aiPending && aiThinkNode) box.appendChild(aiThinkNode);
  box.scrollTop = box.scrollHeight;
}

// Lịch sử Gemini: lưu trên máy, khóa theo tên thiết bị
function aiSave() {
  call('saveAiHistory', JSON.stringify(S.ai.slice(-100)));
}
// Kotlin gọi khi mở app để nạp lịch sử của thiết bị này
function onAiHistory(json) {
  try { S.ai = JSON.parse(json) || []; } catch (e) { S.ai = []; }
  aiRender();
}
