import {ColistenClient, RoomPlayback, canControl} from './colisten.js';
import {RequestCache} from './request-cache.js';
// The session token and active room are restored only for the current browser tab.
const $ = (id) => document.getElementById(id);
const paths = {
  home: '<path d="m3 10 9-7 9 7v10H3Z"/><path d="M9 20v-7h6v7"/>',
  search: '<circle cx="10.5" cy="10.5" r="6.5"/><path d="m16 16 5 5"/>',
  library: '<path d="M4 4v16M9 4v16m5-15 5 15M3 4h2m3 0h2"/>',
  heart: '<path d="M20.8 4.6a5.5 5.5 0 0 0-7.8 0L12 5.7l-1.1-1.1a5.5 5.5 0 0 0-7.8 7.8L12 21l8.8-8.6a5.5 5.5 0 0 0 0-7.8Z"/>',
  music: '<path d="M9 18V5l11-2v13M9 9l11-2"/><ellipse cx="6" cy="18" rx="3" ry="2.5"/><ellipse cx="17" cy="16" rx="3" ry="2.5"/>',
  play: '<path d="m9 5 11 7-11 7Z" fill="currentColor" stroke="none"/>',
  pause: '<path d="M8 5v14M16 5v14" stroke-width="4"/>',
  next: '<path d="m5 5 11 7-11 7Z" fill="currentColor" stroke="none"/><path d="M19 5v14"/>',
  previous: '<path d="m19 5-11 7 11 7Z" fill="currentColor" stroke="none"/><path d="M5 5v14"/>',
  plus: '<path d="M12 5v14M5 12h14"/>', close: '<path d="m6 6 12 12M18 6 6 18"/>',
  arrow: '<path d="M4 12h16m-6-6 6 6-6 6"/>',
  user: '<circle cx="12" cy="8" r="3.5"/><path d="M5 21v-2a7 7 0 0 1 14 0v2"/>',
  queue: '<path d="M4 5h16M4 10h16M4 15h8M4 20h8m5-6 5 3-5 3Z"/>',
  volume: '<path d="M4 9h4l5-4v14l-5-4H4Z"/><path d="M17 8a6 6 0 0 1 0 8m3-11a10 10 0 0 1 0 14"/>',
  mute: '<path d="M4 9h4l5-4v14l-5-4H4Zm13 0 5 6m0-6-5 6"/>',
  shuffle: '<path d="M3 6h3c5 0 7 12 12 12h3m-4-4 4 4-4 4M3 18h3c2 0 3-2 4-4m4-4c1-2 2-4 4-4h3m-4-4 4 4-4 4"/>',
  repeat: '<path d="M4 9V6h15l-3-3m4 12v3H5l3 3M19 6l-3 3M5 18l3-3"/>',
  upload: '<path d="M12 16V3m-5 5 5-5 5 5M4 15v6h16v-6"/>',
  rooms: '<path d="M8 12a3 3 0 1 0 0-6 3 3 0 0 0 0 6Zm8-1a2.5 2.5 0 1 0 0-5M2.5 20a5.5 5.5 0 0 1 11 0m2.5-4a4.5 4.5 0 0 1 5.5 4"/>',
  settings: '<circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.7 1.7 0 0 0 .34 1.88l.06.06-2.1 2.1-.06-.06A1.7 1.7 0 0 0 15.76 18a1.7 1.7 0 0 0-1.02 1.56V20h-3v-.44A1.7 1.7 0 0 0 10.72 18a1.7 1.7 0 0 0-1.88.34l-.06.06-2.1-2.1.06-.06A1.7 1.7 0 0 0 7.08 14.4 1.7 1.7 0 0 0 5.52 13.4H5v-3h.52A1.7 1.7 0 0 0 7.08 9.38a1.7 1.7 0 0 0-.34-1.88l-.06-.06 2.1-2.1.06.06A1.7 1.7 0 0 0 10.72 5a1.7 1.7 0 0 0 1.02-1.56V3h3v.44A1.7 1.7 0 0 0 15.76 5a1.7 1.7 0 0 0 1.88-.34l.06-.06 2.1 2.1-.06.06a1.7 1.7 0 0 0-.34 1.88 1.7 1.7 0 0 0 1.56 1.02H21v3h-.04A1.7 1.7 0 0 0 19.4 15Z"/>',
};
const icon = (name) => `<svg class="icon ${name === 'heart' ? 'heart-icon' : ''}" viewBox="0 0 24 24" aria-hidden="true">${paths[name] || paths.music}</svg>`;
document.querySelectorAll('[data-icon]').forEach((el) => { el.innerHTML = icon(el.dataset.icon); });
const esc = (value) => String(value ?? '').replace(/[&<>"']/g, (char) => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char]));
const clock = (s) => { const n = Math.max(0, Math.floor(Number(s) || 0)); return `${Math.floor(n / 60)}:${String(n % 60).padStart(2, '0')}`; };
const pluralRules = new Intl.PluralRules('ru');
const trackCount = (count) => `${count} ${pluralRules.select(count) === 'one' ? 'трек' : pluralRules.select(count) === 'few' ? 'трека' : 'треков'}`;
const audio = $('audio');
const state = { user: null, token: sessionStorage.getItem('mimusic_web_session') || '', authVersion: 0, liked: new Set(), playlists: [], tracks: new Map(), visible: [], queue: [], index: -1, repeat: 0, shuffle: false, view: 'home', viewVersion: 0, playVersion: 0, playlist: null, room: null, roomCards: [], roomStatus:'idle', roomBlocked:false, paletteEnabled: localStorage.getItem('mimusic-web-palette') !== 'off' };
let viewRequest, searchTimer, toastTimer, roomProgressTimer, fullPlayerTimer, paletteAnimation, dialogVersion = 0, playlistRemovalPending = false;
const pendingLikes = new Set();
const apiCache = new RequestCache();
let apiRevision = 0;
const current = () => state.queue[state.index];
const normalize = (track) => {
  const id = Number(track.id ?? track.trackId);
  if (!Number.isSafeInteger(id) || id < 1) return null;
  const value = {...state.tracks.get(id), ...track, id, title: track.title || 'Без названия', artist: track.artist || 'Неизвестный исполнитель'};
  state.tracks.set(id, value);
  return value;
};
const normalizeList = (data) => Array.isArray(data) ? data.map(normalize).filter(Boolean) : [];
const cover = (track, extra = '',size=256) => `<span class="cover-art ${extra}">${icon('music')}<img src="/tracks/${track.id}/cover?size=${size}" alt="" loading="lazy" decoding="async"></span>`;
// A failed cover keeps the CSS artwork underneath, without an inline handler.
document.addEventListener('error', (event) => { if (event.target instanceof HTMLImageElement) event.target.hidden = true; }, true);

function toast(message) {
  clearTimeout(toastTimer); $('toast').textContent = message; $('toast').hidden = false;
  toastTimer = setTimeout(() => { $('toast').hidden = true; }, 5000);
}
function resetAccount() {
  apiCache.clear();apiRevision++;
  void leaveRoom();
  state.authVersion++; state.token = ''; state.user = null; state.liked.clear(); state.playlists = [];
  sessionStorage.removeItem('mimusic_web_session');
  renderAccount(); updateLikes();
  void renderView();
}
async function api(path, {method = 'GET', body, signal, token = state.token, cacheMs=0} = {}) {
  if(signal?.aborted)throw new DOMException('Navigation cancelled','AbortError');
  if(method!=='GET'){apiCache.clear();apiRevision++;}
  const revision=apiRevision;
  if(method==='GET'&&cacheMs>0){const cached=apiCache.get(token,path);if(cached!==undefined)return cached;}
  const controller = new AbortController();
  const abort = () => controller.abort();
  if (signal?.aborted) abort(); else signal?.addEventListener('abort', abort, {once:true});
  const timeout = setTimeout(abort, body instanceof FormData ? 180000 : 20000);
  try {
    const headers = {Accept: 'application/json'};
    if (token) headers.Authorization = `Bearer ${token}`;
    if (body && !(body instanceof FormData)) headers['Content-Type'] = 'application/json';
    const response = await fetch(path, {method, headers, body: body instanceof FormData ? body : body ? JSON.stringify(body) : undefined, signal:controller.signal, credentials:'same-origin'});
    if (!response.ok) {
      if (response.status === 401 && token && token === state.token) { resetAccount(); toast('Сеанс завершён. Войдите снова.'); }
      const messages = {400:'Проверьте введённые данные.',401:'Неверный логин или пароль, либо сеанс завершён.',403:'У вас нет доступа к этому действию.',404:'Запись не найдена.',409:'Такая запись уже существует.',413:'Файл слишком большой для сервера.',415:'Этот формат файла не поддерживается.',429:'Слишком много запросов. Попробуйте немного позже.'};
      let detail='';if([400,409,413,415,429,503].includes(response.status)){const text=await response.text();if(text.length<400&&!/[<>]/.test(text))detail=text;}
      const error = new Error(detail || messages[response.status] || 'Сервер временно недоступен. Попробуйте ещё раз.'); error.status = response.status; throw error;
    }
    if (response.status === 204) return null;
    const text = await response.text();const data=text?JSON.parse(text):null;
    if(method==='GET'&&cacheMs>0&&revision===apiRevision)apiCache.set(token,path,data,cacheMs);
    return data;
  } catch (error) {
    if (signal?.aborted) throw new DOMException('Navigation cancelled', 'AbortError');
    if (error.name === 'AbortError') throw new Error('Сервер не ответил вовремя. Попробуйте ещё раз.');
    if (error instanceof TypeError) throw new Error('Не удалось связаться с сервером. Проверьте подключение.');
    throw error;
  } finally { clearTimeout(timeout); signal?.removeEventListener('abort', abort); }
}
const empty = (title, message, action = '') => `<div class="empty-state">${icon('music')}<h2>${esc(title)}</h2><p>${esc(message)}</p>${action}</div>`;
const loginRequired = () => empty('Ваша музыка ждёт', 'Войдите в аккаунт MiMusic, чтобы открыть любимые треки и плейлисты.', '<button class="button" data-action="login">Войти в MiMusic</button>');
const likeButton = (track) => `<button class="icon-button like-button" data-action="like" data-id="${track.id}" aria-pressed="${state.liked.has(track.id)}" aria-label="${state.liked.has(track.id) ? 'Убрать из избранного' : 'В избранное'}: ${esc(track.title)}">${icon('heart')}</button>`;
const moreButton = (track) => `<button class="icon-button" data-action="add" data-id="${track.id}" aria-label="Добавить: ${esc(track.title)}">${icon('plus')}</button>`;
function tiles(tracks) {
  return `<div class="track-grid">${tracks.map((track) => `<article class="track-tile ${current()?.id === track.id ? 'is-current' : ''}" data-track="${track.id}"><div class="tile-cover"><button class="tile-play" data-action="play" data-id="${track.id}" aria-label="Слушать ${esc(track.title)}">${cover(track)}<span class="tile-overlay">${icon('play')}</span></button></div><button class="tile-title" data-action="play" data-id="${track.id}">${esc(track.title)}</button><div class="tile-sub"><p class="tile-artist">${esc(track.artist)}</p>${likeButton(track)}</div></article>`).join('')}</div>`;
}
function rows(tracks, editable = false, startIndex = 0, pageSize = 100) {
  if (!tracks.length) return empty('Пока ничего нет', 'Здесь появятся добавленные треки.');
  return `<div class="track-table">${tracks.slice(0,pageSize).map((track, index) => `<div class="track-row ${current()?.id === track.id ? 'is-current' : ''}" data-track="${track.id}"><button class="row-play" data-action="play" data-id="${track.id}" aria-label="Слушать ${esc(track.title)}">${startIndex + index + 1}</button>${cover(track)}<div style="min-width:0"><button class="row-title" data-action="play" data-id="${track.id}">${esc(track.title)}</button><p class="row-subtitle">${esc(track.artist)}</p></div><span class="row-artist">${esc(track.artist)}</span><span class="row-duration">${track.duration ? clock(track.duration) : '—'}</span>${likeButton(track)}${editable ? `<button class="icon-button" data-action="remove" data-id="${track.id}" aria-label="Убрать из плейлиста: ${esc(track.title)}">${icon('close')}</button>` : moreButton(track)}</div>`).join('')}</div>${tracks.length>pageSize?`<button class="button secondary" data-action="rows-more" data-row-count="${startIndex + pageSize}" data-editable="${editable}">Показать ещё</button>`:''}`;
}
function playlistCards(playlists) {
  return `<div class="playlist-grid">${playlists.map((p) => `<a href="#playlist/${p.id}" class="playlist-card"><div class="playlist-symbol">${icon('library')}</div><div><strong>${esc(p.title || 'Без названия')}</strong><p>${trackCount(Number(p.trackCount) || 0)}${p.ownerNickname ? ' · ' + esc(p.ownerNickname) : ''}</p></div></a>`).join('')}</div>`;
}
function intro(title, subtitle, eyebrow = 'ВАШЕ ПРОСТРАНСТВО') { return `<div class="intro"><p class="eyebrow">${eyebrow}</p><h1>${esc(title)}</h1><p>${esc(subtitle)}</p></div>`; }
function renderAccount() {
  $('accountLabel').textContent = state.user?.nickname || 'Войти';
  $('accountButton').setAttribute('aria-label', state.user ? `Аккаунт ${state.user.nickname}` : 'Войти');
  $('accountAvatar').innerHTML = state.user ? `<img src="/users/${state.user.id}/avatar?v=${state.authVersion}" alt="">` : icon('user');
  $('sidebarPlaylists').innerHTML = state.user ? state.playlists.length ? state.playlists.slice(0,10).map((p) => `<a href="#playlist/${p.id}">${esc(p.title)}</a>`).join('') : '<p class="muted">Первая подборка начинается с любимого трека.</p>' : '<p class="muted">Войдите, чтобы увидеть свои подборки.</p>';
}
function showMoreRows(button) {
  const offset = Number(button.dataset.rowCount);
  const table = button.previousElementSibling;
  if (!table?.classList.contains('track-table') || !Number.isSafeInteger(offset)) return;
  const batch = state.visible.slice(offset, offset + 100);
  if (!batch.length) { button.remove(); return; }
  const template = document.createElement('template');
  template.innerHTML = rows(batch, button.dataset.editable === 'true', offset);
  table.append(...template.content.querySelector('.track-table').children);
  const count = offset + batch.length;
  if (count >= state.visible.length) button.remove();
  else button.dataset.rowCount = String(count);
  updateLikes();
  paintPlayback();
}

function route() { return location.hash.slice(1) || 'home'; }
async function renderView() {
  clearInterval(roomProgressTimer); roomProgressTimer = null;
  const version = ++state.viewVersion;
  viewRequest?.abort(); viewRequest = new AbortController(); const signal = viewRequest.signal;
  state.view = route(); state.playlist = null;
  const view = state.view; const base = view.split(/[/?]/)[0];
  document.querySelectorAll('[data-nav]').forEach((el) => { const active = el.dataset.nav === base || (base === 'playlist' && el.dataset.nav === 'library'); el.classList.toggle('active', active); if(active) el.setAttribute('aria-current','page'); else el.removeAttribute('aria-current'); });
  if (base !== 'search') $('searchInput').value = '';
  const q = new URLSearchParams(view.split('?')[1]).get('q') || '';
  if (base === 'search' && $('searchInput').value !== q) $('searchInput').value = q;
  $('content').setAttribute('aria-busy','true');
  $('content').innerHTML = '<div class="loading-state"><span class="spinner"></span><p>Загружаем музыку…</p></div>';
  const request = (url) => api(url,{signal,cacheMs:url.startsWith('/colisten')?0:15000});
  try {
    let html = ''; let visible = [];
    if (base === 'home') {
      const [tracksResult, playlistsResult] = await Promise.allSettled([request('/tracks?limit=40'),request('/playlists/public?limit=6')]);
      if (tracksResult.status === 'rejected') throw tracksResult.reason;
      visible = normalizeList(tracksResult.value);
      const first = visible[0]; const playlists = playlistsResult.status === 'fulfilled' ? playlistsResult.value : [];
      html = intro(state.user ? `Привет, ${state.user.nickname}` : 'В своём ритме', 'Знакомые мелодии и новые открытия. Всё, что хочется слушать.', 'ХОРОШИЙ ДЕНЬ ДЛЯ МУЗЫКИ');
      html += `<section class="hero"><div class="hero-copy"><p class="eyebrow">ВАША СЛЕДУЮЩАЯ ЛЮБИМАЯ ПЕСНЯ</p><h2>Нажмите play.<br>Остальное — музыка.</h2><p class="description">Откройте свежие треки из каталога<br>и найдите что-то близкое.</p>${first ? `<button class="button" data-action="play" data-id="${first.id}">${icon('play')}Слушать сейчас</button>` : '<button class="button" data-action="upload">Загрузить первый трек</button>'}</div><div class="hero-art" aria-hidden="true"><span class="hero-tag">MIMUSIC COLLECTION</span><div class="vinyl">${first ? cover(first) : '<span class="cover-art">' + icon('music') + '</span>'}</div><span class="art-caption">SOUNDTRACK TO YOUR DAY</span></div></section>`;
      html += `<section class="section"><div class="section-heading"><h2>Новые поступления</h2><a class="section-link" href="#search">Все треки ${icon('arrow')}</a></div>${visible.length ? tiles(visible.slice(0,5)) : empty('Каталог ещё пуст', 'Загрузите музыку, чтобы она появилась здесь.')}</section>`;
      html += `<section class="section discovery-section"><div class="section-heading"><h2>Продолжайте открывать</h2><span class="muted">Больше музыки для вашего вечера</span></div>${visible.length > 5 ? tiles(visible.slice(5,10)) : `<div class="discovery-cards"><a href="#search" class="discovery-card"><span>${icon('search')}</span><strong>Исследуйте каталог</strong><p>Находите музыку по названию и исполнителю.</p></a><a href="#rooms" class="discovery-card"><span>${icon('rooms')}</span><strong>Слушайте вместе</strong><p>Зайдите в открытую комнату или создайте свою.</p></a><a href="#library" class="discovery-card"><span>${icon('library')}</span><strong>Соберите медиатеку</strong><p>Любимые треки и собственные подборки всегда рядом.</p></a></div>`}</section>`;
      html += `<section class="section discovery-section"><div class="section-heading"><h2>Музыка объединяет</h2><a class="section-link" href="#rooms">Открытые комнаты ${icon('arrow')}</a></div><div class="discovery-cards"><a href="#rooms" class="discovery-card"><span>${icon('rooms')}</span><strong>Совместное прослушивание</strong><p>Синхронизируйте музыку с друзьями в одной комнате.</p></a><a href="#friends" class="discovery-card"><span>${icon('user')}</span><strong>Друзья онлайн</strong><p>Смотрите, кто сейчас слушает музыку.</p></a><a href="#uploads" class="discovery-card"><span>${icon('upload')}</span><strong>Поделитесь треком</strong><p>Загрузите музыку в общий каталог MiMusic.</p></a></div></section>`;
      if (playlists.length) html += `<section class="section"><div class="section-heading"><h2>Собрано с настроением</h2><span class="muted">Плейлисты сообщества</span></div>${playlistCards(playlists)}</section>`;
      if (playlistsResult.status === 'rejected') html += '<p class="error-message">Плейлисты сейчас недоступны. Обновите страницу чуть позже.</p>';
    } else if (base === 'search') {
      html = intro(q ? `Результаты: ${q}` : 'Найдите своё звучание', 'Поиск по названию трека и исполнителю.', 'КАТАЛОГ');
      if (q && q.length < 2) html += empty('Ещё один символ', 'Введите хотя бы два символа для поиска.');
      else { visible = normalizeList(await request(q ? `/search?q=${encodeURIComponent(q)}&limit=100` : '/tracks?limit=200')); html += visible.length ? rows(visible) : empty('Ничего не найдено', 'Попробуйте другое название или имя исполнителя.'); }
    } else if (['favorites','library','uploads'].includes(base)) {
      if (!state.user) html = loginRequired();
      else if (base === 'library') {
        const playlists = await request('/me/playlists');
        if (version !== state.viewVersion) return;
        state.playlists = playlists; renderAccount();
        html = intro('Ваша медиатека','Всё, что хочется сохранить и услышать снова.');
        html += '<div class="upload-actions"><button class="button" data-action="create">'+icon('plus')+'Создать плейлист</button><button class="button secondary" data-action="upload">'+icon('upload')+'Загрузить трек</button></div>';
        html += '<div class="library-feature-grid"><a class="library-feature favorite-feature" href="#favorites"><span>'+icon('heart')+'</span><div><strong>Любимые треки</strong><p>Всё, что особенно близко</p></div><b>Открыть</b></a><a class="library-feature upload-feature" href="#uploads"><span>'+icon('upload')+'</span><div><strong>Мои загрузки</strong><p>Музыка, которой вы поделились</p></div><b>Открыть</b></a></div>';
        html += playlists.length ? playlistCards(playlists) : empty('Создайте первую подборку','Для дороги, вечера дома или того самого настроения.');
      } else {
        visible = normalizeList(await request(base === 'favorites' ? `/users/${state.user.id}/loved` : '/me/tracks?limit=200'));
        if (version !== state.viewVersion) return;
        if (base === 'favorites') state.liked = new Set(visible.map((t)=>t.id));
        html = intro(base === 'favorites' ? 'Любимые треки' : 'Мои загрузки', `${trackCount(visible.length)} в коллекции`);
        html += visible.length ? `<div class="playlist-actions"><button class="button" data-action="play" data-id="${visible[0].id}">${icon('play')}Слушать всё</button></div>${rows(visible)}` : empty('Коллекция начинается с одного трека','Нажмите на сердечко в каталоге или загрузите свою музыку.','<a class="button" href="#search">В каталог</a>');
      }
    } else if (base === 'playlist' && /^playlist\/\d+$/.test(view)) {
      const playlist = await request(`/playlists/${view.split('/')[1]}`);
      if (version !== state.viewVersion) return;
      state.playlist = playlist; visible = normalizeList(playlist.tracks);
      const own = Number(playlist.ownerUserId) === state.user?.id;
      html = intro(playlist.title || 'Без названия', `${playlist.ownerNickname || 'MiMusic'} · ${trackCount(visible.length)} · ${playlist.isPublic ? 'Публичный' : 'Личный'} плейлист`, 'ПЛЕЙЛИСТ');
      html += `<div class="playlist-actions">${visible.length ? `<button class="button" data-action="play" data-id="${visible[0].id}">${icon('play')}Слушать</button>` : ''}${visible.length ? '<button class="button secondary" data-action="queue-playlist">В очередь</button>' : ''}${own ? '<button class="button secondary" data-action="edit-playlist">Редактировать</button>' : ''}<a class="button secondary" href="#search">Найти музыку</a></div>${rows(visible,own)}`;
    } else if (base === 'profile') {
      if (!state.user) html = loginRequired();
      else {
        const [me, stats, uploads, playlists] = await Promise.all([request('/me'), request('/me/stats'), request('/me/tracks?limit=6'), request('/me/playlists')]);
        state.user = {...state.user, ...me}; state.playlists = playlists; renderAccount();
        html = `<section class="profile-hero"><img src="/users/${state.user.id}/avatar?v=${state.authVersion}" alt="" class="profile-avatar"><div><p class="eyebrow">ВАШ ПРОФИЛЬ</p><h1>${esc(me.nickname)}</h1><p>${esc(me.bio || 'Расскажите немного о своей музыке в приложении MiMusic.')}</p><div class="profile-stats"><span><b>${stats.tracksCount}</b> загрузок</span><span><b>${stats.playlistsCount}</b> плейлистов</span><span><b>${stats.friendsCount}</b> друзей</span></div></div><a href="#library" class="button secondary">Медиатека</a></section>`;
        html += `<section class="section"><div class="section-heading"><h2>Ваши свежие загрузки</h2><a class="section-link" href="#uploads">Все ${icon('arrow')}</a></div>${normalizeList(uploads).length ? tiles(normalizeList(uploads)) : empty('Пока без загрузок','Добавьте первый трек в общий каталог.','<button class="button" data-action="upload">Загрузить трек</button>')}</section>`;
      }
    } else if (base === 'friends') {
      if (!state.user) html = loginRequired(); else {
        const friends = await request('/friends');
        html = intro('Друзья','Кто сейчас рядом с музыкой.', 'СОЦИАЛЬНОЕ');
        html += `<div class="friend-grid">${friends.length ? friends.map((friend)=>`<article class="friend-card"><img src="/users/${friend.id}/avatar" alt=""><div><strong>@${esc(friend.username)}</strong><p><i class="presence ${friend.online?'online':''}"></i>${friend.online ? friend.nowPlaying ? `Слушает ${esc(friend.nowPlaying.title)}` : 'Сейчас онлайн' : 'Не в сети'}</p></div>${friend.activeColistenRoomId ? `<a href="#room/${esc(friend.activeColistenRoomId)}" class="chip">В комнате</a>` : ''}</article>`).join('') : empty('Пока нет друзей','Когда друзья появятся в приложении, здесь будет видно, кто онлайн.')}</div>`;
      }
    } else if (base === 'rooms' || (base === 'room' && /^room\/.+/.test(view))) {
      if (!state.user) html = loginRequired(); else {
        const rooms = (await request('/colisten/rooms/open')).filter(item=>item.roomId!==roomClient.roomId); state.roomCards = rooms;
        html = intro('Слушаем вместе','Открытые комнаты и общая музыка в одном ритме.', 'COLISTEN');
        html += `<div class="playlist-actions"><button class="button" data-action="create-room" ${roomClient.active?'hidden':''}>${icon('rooms')}Создать комнату</button></div><div id="roomSession" class="room-session" aria-live="polite">${roomSessionHtml()}</div>`;
        html += `<div class="room-grid">${rooms.length ? rooms.map((room)=>{const position=(Number(room.positionSeconds)||0)+(room.playing?Math.max(0,(Number(room.serverTimeMs)||Number(room.wallClockMs))-(Number(room.wallClockMs)||Number(room.serverTimeMs)))/1000:0);return `<article class="room-card"><span class="room-wave room-cover">${room.trackId?`<img src="/tracks/${room.trackId}/cover?size=256" alt="">`:icon('music')}<i data-room-progress data-duration="${Number(room.durationSeconds)||0}" data-position="${position}" data-playing="${Boolean(room.playing)}" data-received-at="${Date.now()}"></i></span><div><p class="eyebrow">@${esc(room.ownerNickname)} · ${room.listenersCount} слушают</p><h2>${esc(room.trackTitle || 'Музыка скоро начнётся')}</h2><p>${esc(room.trackArtist || 'Комната ждёт первый трек')} · ${room.playing ? 'играет' : 'на паузе'}</p></div><button class="button secondary" data-action="join-room" data-room="${esc(room.roomId)}">Присоединиться</button></article>`}).join('') : roomClient.active ? '' : empty('Открытых комнат пока нет','Создайте комнату или дождитесь приглашения.')}</div>`;
      }
    } else if (base === 'settings') {
      html = intro('Настройки сайта','Только то, что влияет на ощущение от музыки.', 'ВЕБ-ПЛЕЕР');
      html += `<div class="settings-card"><div><strong>Цвета от обложки</strong><p>Мягко меняет палитру сайта, когда начинается новый трек.</p></div><button class="chip ${state.paletteEnabled?'active':''}" data-action="palette-toggle" aria-pressed="${state.paletteEnabled}">${state.paletteEnabled?'Включено':'Выключено'}</button></div>`;
    } else html = empty('Такой страницы нет','Вернитесь в каталог и выберите музыку.','<a class="button" href="#home">На главную</a>');
    if (version !== state.viewVersion) return;
    state.visible = visible; $('content').innerHTML = html; updateLikes(); syncRoomCardProgress(base); paintPlayback();
    if (base === 'room') { const roomId = decodeURIComponent(view.split('/')[1] || ''); if (roomId && roomClient.roomId !== roomId) void joinRoom(roomId).catch(error=>toast(error.message)); }
    document.title = base === 'home' ? 'MiMusic — музыка рядом' : `${$('content').querySelector('h1')?.textContent || 'MiMusic'} — MiMusic`;
  } catch (error) {
    if (version !== state.viewVersion || error.name === 'AbortError') return;
    $('content').innerHTML = empty('Не удалось загрузить музыку',error.message,'<button class="button" data-action="retry">Попробовать снова</button>');
  } finally { if (version === state.viewVersion) $('content').setAttribute('aria-busy','false'); }
}
function navigate(hash) { if (location.hash === '#' + hash) void renderView(); else location.hash = hash; }
window.addEventListener('hashchange',()=>{ void renderView(); });
function search() { const q = $('searchInput').value.trim(); navigate('search' + (q ? '?q=' + encodeURIComponent(q) : '')); }
$('searchForm').addEventListener('submit',(event)=>{ event.preventDefault(); clearTimeout(searchTimer); search(); });
$('searchInput').addEventListener('input',()=>{ clearTimeout(searchTimer); searchTimer = setTimeout(search,300); });

function openDialog(html) { dialogVersion++; $('dialogBody').innerHTML = html; if (!$('dialog').open) $('dialog').showModal(); }
function closeDialog() { dialogVersion++; $('dialog').close(); $('dialogBody').replaceChildren(); }
$('closeDialog').addEventListener('click',closeDialog);
$('dialog').addEventListener('cancel',(event)=>{ event.preventDefault(); closeDialog(); });
function formError(form, message) { const el = form.querySelector('[role=alert]'); if(el) el.textContent = message; }
function authDialog(register = false) {
  openDialog(`<h2 id="dialogTitle">${register ? 'Добро пожаловать' : 'С возвращением'}</h2><p class="muted">Ваша музыка уже здесь.</p><form id="authForm"><label>${register ? 'Никнейм' : 'Никнейм или почта'}<input name="login" autocomplete="username" required maxlength="255" autofocus></label>${register ? '<label>Почта (необязательно)<input type="email" name="email" autocomplete="email"></label>' : ''}<label>Пароль<input name="password" type="password" autocomplete="${register ? 'new-password' : 'current-password'}" required maxlength="100"></label>${register ? '<label>Ключ приглашения<input name="inviteCode" placeholder="XXXXX-XXXXX-XXXXX" autocomplete="off"></label>' : ''}<p class="error-message" role="alert"></p><button class="button" type="submit">${register ? 'Создать аккаунт' : 'Войти'}</button></form><button class="text-button switch-auth" id="switchAuth">${register ? 'Уже есть аккаунт? Войти' : 'Нет аккаунта? Зарегистрироваться'}</button><p class="dialog-note">Сеанс сохраняется при обновлении этой вкладки. Пароль не сохраняется.</p>`);
  $('switchAuth').onclick = () => authDialog(!register);
  const version = dialogVersion;
  $('authForm').onsubmit = async (event) => {
    event.preventDefault(); const form = event.currentTarget; const button = form.querySelector('[type=submit]'); button.disabled = true; formError(form,'');
    try {
      const values = Object.fromEntries(new FormData(form)); values.login = values.login.trim(); if (!values.email) delete values.email;
      const user = await api(register ? '/register' : '/login',{method:'POST',body:values,token:''});
      if (version !== dialogVersion) return;
      if (!user?.token || !Number.isSafeInteger(user.id)) throw new Error('Сервер вернул неполные данные аккаунта.');
      state.authVersion++; state.user = {id:user.id,nickname:user.nickname}; state.token = user.token; sessionStorage.setItem('mimusic_web_session', user.token);
      const authVersion = state.authVersion;
      const [liked,playlists] = await Promise.allSettled([api(`/users/${user.id}/loved`),api('/me/playlists')]);
      if (authVersion !== state.authVersion) return;
      state.liked = new Set(liked.status === 'fulfilled' ? normalizeList(liked.value).map((t)=>t.id) : []);
      state.playlists = playlists.status === 'fulfilled' ? playlists.value : [];
      renderAccount(); if (version === dialogVersion) closeDialog(); updateLikes(); void renderView();
      if (liked.status === 'rejected' || playlists.status === 'rejected') toast('Вход выполнен. Часть медиатеки загрузится при открытии раздела.');
    } catch (error) { if (version === dialogVersion) formError(form,error.message); }
    finally { button.disabled = false; }
  };
}
function accountDialog() {
  if (!state.user) return authDialog();
  navigate('profile');
}
function accountMenu() {
  if (!state.user) return authDialog();
  openDialog(`<h2 id="dialogTitle">${esc(state.user.nickname)}</h2><p class="muted">Вы вошли в MiMusic.</p><div class="upload-actions"><a class="button" href="#library" id="openLibrary">Моя медиатека</a><button class="button secondary" id="logout">Выйти</button></div>`);
  $('openLibrary').onclick = closeDialog;
  $('logout').onclick = async (event) => {
    event.currentTarget.disabled = true;
    try { await api('/logout', {method:'POST'}); }
    catch (error) { if (state.token) { toast('Сервер не подтвердил выход. Попробуйте снова.'); if ($('logout')) $('logout').disabled=false; return; } }
    resetAccount(); closeDialog(); void renderView(); toast('Вы вышли из веб-сеанса.');
  };
}
$('accountButton').onclick = accountDialog;
function updateLikes() {
  document.querySelectorAll('.like-button').forEach((el)=>{ const id=Number(el.dataset.id); const liked=state.liked.has(id); el.setAttribute('aria-pressed',String(liked)); el.setAttribute('aria-label',`${liked?'Убрать из избранного':'В избранное'}: ${state.tracks.get(id)?.title || ''}`); el.disabled=pendingLikes.has(id); });
  $('playerLike').disabled = !current() || pendingLikes.has(current()?.id);
  $('playerLike').setAttribute('aria-pressed',String(state.liked.has(current()?.id)));
  $('playerLike').setAttribute('aria-label',state.liked.has(current()?.id) ? 'Убрать из избранного' : 'В избранное');
  $('fullLike').setAttribute('aria-pressed',String(state.liked.has(current()?.id))); $('fullLike').disabled = !current() || pendingLikes.has(current()?.id);
}
async function toggleLike(id) {
  if (!state.user) return authDialog(); if(pendingLikes.has(id)) return;
  const version = state.authVersion; pendingLikes.add(id); updateLikes();
  try {
    const result = await api(`/tracks/${id}/like`,{method:'POST',body:{userId:state.user.id}});
    if (version !== state.authVersion) return;
    result.status ? state.liked.add(id) : state.liked.delete(id);
    if(state.view === 'favorites') void renderView();
  } catch(error) { toast(error.message); }
  finally { pendingLikes.delete(id); updateLikes(); }
}
function playlistForm(edit = false) {
  if(!state.user) return authDialog();
  const existing = edit ? state.playlist : null;
  if(edit && !existing) return;
  openDialog(`<h2 id="dialogTitle">${edit ? 'Ваш плейлист' : 'Новый плейлист'}</h2><p class="muted">Соберите музыку под своё настроение.</p><form id="playlistForm"><label>Название<input name="title" required maxlength="150" value="${esc(existing?.title || '')}" placeholder="Например, по дороге домой"></label><label class="check-label"><input name="isPublic" type="checkbox" ${existing?.isPublic ? 'checked' : ''}>Показывать всем</label><p role="alert" class="error-message"></p><button type="submit" class="button">${edit ? 'Сохранить' : 'Создать'}</button></form>`);
  const version = dialogVersion;
  $('playlistForm').onsubmit = async(event)=>{
    event.preventDefault(); const form=event.currentTarget; const button=form.querySelector('[type=submit]'); button.disabled=true;
    const title=form.elements.title.value.trim(); if(!title){ formError(form,'Введите название.'); button.disabled=false; return; }
    try { const result=await api(existing ? `/playlists/${existing.id}` : '/playlists',{method:existing ? 'PUT':'POST',body:{title,isPublic:form.elements.isPublic.checked}}); if(version!==dialogVersion)return; state.playlists=await api('/me/playlists'); renderAccount(); closeDialog(); navigate(`playlist/${existing?.id || result.id}`); }
    catch(error){ if(version===dialogVersion)formError(form,error.message); } finally {button.disabled=false;}
  };
}
$('newPlaylist').onclick=()=>playlistForm();
async function addToPlaylist(id) {
  if(!state.user)return authDialog();
  openDialog('<h2 id="dialogTitle">Добавить в плейлист</h2><div class="loading-state"><span class="spinner"></span></div>');
  const version=dialogVersion;
  try {
    const playlists=await api('/me/playlists'); if(version!==dialogVersion)return;
    if(!playlists.length){ openDialog('<h2 id="dialogTitle">Сначала создайте плейлист</h2><p class="muted">Потом добавьте в него этот трек.</p><button class="button" id="createFirst">Создать плейлист</button>'); $('createFirst').onclick=()=>playlistForm(); return; }
    openDialog(`<h2 id="dialogTitle">Добавить в плейлист</h2><p class="muted">${esc(state.tracks.get(id)?.title)}</p><form id="addForm"><label>Плейлист<select name="playlist">${playlists.map((p)=>`<option value="${p.id}">${esc(p.title)}</option>`).join('')}</select></label><p class="error-message" role="alert"></p><button class="button" type="submit">Добавить</button></form>`);
    const formVersion=dialogVersion;
    $('addForm').onsubmit=async(event)=>{
      event.preventDefault(); const form=event.currentTarget;const button=form.querySelector('button');button.disabled=true;
      try { const pid=Number(form.elements.playlist.value);const playlist=await api(`/playlists/${pid}`); const ids=playlist.tracks.map((t)=>Number(t.trackId)); if(ids.includes(id)){toast('Этот трек уже есть в плейлисте.');closeDialog();return;} await api(`/playlists/${pid}/tracks`,{method:'PUT',body:{trackIds:[...ids,id]}}); if(formVersion===dialogVersion){closeDialog();toast('Трек добавлен в плейлист.');if(state.view===`playlist/${pid}`)void renderView();} }
      catch(error){if(formVersion===dialogVersion)formError(form,error.message);}finally{button.disabled=false;}
    };
  }catch(error){if(version===dialogVersion){closeDialog();toast(error.message);}}
}
async function removeFromPlaylist(id, button) {
  const playlist=state.playlist;if(!playlist||Number(playlist.ownerUserId)!==state.user?.id)return;
  if(playlistRemovalPending)return;
  playlistRemovalPending=true;
  button.disabled=true;
  try { const fresh=await api(`/playlists/${playlist.id}`); await api(`/playlists/${playlist.id}/tracks`,{method:'PUT',body:{trackIds:fresh.tracks.map((t)=>Number(t.trackId)).filter((tid)=>tid!==id)}});if(state.playlist?.id===playlist.id)void renderView(); }
  catch(error){toast(error.message);}finally{button.disabled=false;playlistRemovalPending=false;}
}
function uploadDialog() {
  if(!state.user)return authDialog();
  openDialog('<h2 id="dialogTitle">Добавьте своё звучание</h2><p class="muted">Трек появится в общем каталоге MiMusic. Загружайте музыку, которой можете поделиться.</p><form id="uploadForm"><label>Аудиофайл · MP3, M4A или WAV<input name="file" type="file" accept="audio/mpeg,audio/mp4,audio/wav,.mp3,.m4a,.wav" required></label><label>Название (необязательно)<input name="title" maxlength="255" placeholder="Из метаданных файла"></label><label>Исполнитель (необязательно)<input name="artist" maxlength="255"></label><label>Обложка (необязательно)<input name="cover" type="file" accept="image/png,image/jpeg,image/webp"></label><p role="alert" class="error-message"></p><button type="submit" class="button">Загрузить</button></form><p class="dialog-note">После загрузки сервер обработает аудио. Это может занять несколько минут.</p>');
  const version=dialogVersion;
  $('uploadForm').onsubmit=async(event)=>{
    event.preventDefault();const form=event.currentTarget;const button=form.querySelector('button');button.disabled=true;button.textContent='Загрузка и обработка…';
    const data=new FormData(form);if(!form.elements.cover.files.length)data.delete('cover');
    try{await api('/upload/track',{method:'POST',body:data});if(version===dialogVersion){closeDialog();navigate('uploads');}toast('Трек загружен.');}
    catch(error){if(version===dialogVersion)formError(form,error.message);}finally{button.disabled=false;button.textContent='Загрузить';}
  };
}

function paintPlayback() {
  const track=current();const active=!!track&&!audio.paused;
  $('playPause').innerHTML=icon(active?'pause':'play');$('playPause').setAttribute('aria-label',active?'Пауза':'Воспроизвести');
  $('fullPlayPause').innerHTML=icon(active?'pause':'play');$('fullPlayPause').setAttribute('aria-label',active?'Пауза':'Воспроизвести');
  for(const id of ['playPause','previous','next','fullPlayPause','fullPrevious','fullNext','fullShuffle','fullRepeat','fullQueue','fullMute','fullVolume'])$(id).disabled=!track;
  for (const id of ['playPause','fullPlayPause']) $(id).disabled = !track || (!state.roomBlocked && !mayControl('pause'));
  for (const id of ['previous','next','fullPrevious','fullNext']) $(id).disabled = !track || !mayControl('skip');
  for (const id of ['shuffle','queueShuffle','fullShuffle']) $(id).disabled = !track || !mayControl('shuffle');
  for (const id of ['repeat','queueRepeat','fullRepeat']) $(id).disabled = !track || !mayControl('repeat');
  document.querySelectorAll('[data-track]').forEach((el)=>el.classList.toggle('is-current',Number(el.dataset.track)===track?.id));
  if('mediaSession' in navigator)navigator.mediaSession.playbackState=track?(active?'playing':'paused'):'none';
}
async function joinRoom(roomId) {
  if (!state.user) return authDialog();
  await roomClient.join(roomId);
}
function playbackState() {
  return {trackId:current()?.id || null,trackKey:current()?`srv:${current().id}`:null,queueTrackIds:state.queue.map(track=>track.id),queueTrackKeys:state.queue.map(track=>`srv:${track.id}`),position:audio.currentTime || 0,playing:Boolean(current()) && !audio.paused && !audio.ended,shuffleEnabled:state.shuffle,repeatMode:['off','all','one'][state.repeat]};
}
function mayControl(action) { return !roomClient.active || Boolean(state.room && (!roomClient.owner || roomClient.hostReady) && canControl(state.room,state.user?.id,action)); }
const roomControls = [['controlPauseHostOnly','Пауза'],['controlSeekHostOnly','Перемотка'],['controlSkipHostOnly','Смена трека'],['controlShuffleHostOnly','Перемешивание'],['controlRepeatHostOnly','Повтор'],['controlPlaylistHostOnly','Очередь']];
function participantCount(count) {
  const form = pluralRules.select(count);
  return count+' '+(form==='one'?'участник':form==='few'?'участника':'участников');
}
function roomSessionHtml() {
  if (!roomClient.active) return '';
  const room = state.room, owner = roomClient.owner;
  const status = {connecting:'Подключаемся к комнате…',connected:room?.hostRecovering?'Хост восстанавливает соединение…':'Вы слушаете вместе',reconnecting:'Связь прервана. Переподключаемся…'}[state.roomStatus] || 'Комната совместного прослушивания';
  let html = `<div class="room-session-heading"><strong>${esc(status)}</strong><button class="button secondary" data-action="leave-room">${owner?'Закрыть комнату':'Выйти'}</button></div>`;
  if (state.roomBlocked) html += '<p>Браузер ждёт вашего нажатия, чтобы включить звук.</p><button class="button" data-action="room-resume">Включить звук и синхронизироваться</button>';
  if (room) html += `<p class="muted">${participantCount(room.participantIds?.length || 1)} · ${owner?'Вы — хост':'Управление зависит от разрешений хоста'}</p>`;
  if (room && mayControl('playlist')) html += '<div class="playlist-actions"><a class="button secondary" href="#search">Добавить треки</a><a class="button secondary" href="#library">Выбрать плейлист</a></div>';
  if (owner) {
    const controls = roomControls;
    html += `<details class="room-controls"><summary>Разрешения гостей</summary><div class="playlist-actions">${controls.map(([field,label])=>`<button class="chip ${room[field]===false?'active':''}" aria-pressed="${room[field]===false}" data-action="room-setting" data-field="${field}">${label}: ${room[field]===false?'разрешено':'только хост'}</button>`).join('')}</div><button class="chip" data-action="room-setting" data-field="privateRoom">${room.isOpen?'Открытая комната':'Только друзья'} · изменить</button></details>`;
    const guests = (room.participantIds || []).filter(id=>Number(id)!==Number(state.user.id));
    if (guests.length) html += `<details><summary>Участники</summary>${guests.map(id=>`<p>Слушатель ${id} <button class="chip" data-action="room-kick" data-id="${id}">Исключить</button></p>`).join('')}</details>`;
  }
  return html;
}
let roomUiHtml = '';
const roomPlayback = new RoomPlayback({
  audio, read:playbackState,
  getTrack:async(id,{signal})=>state.tracks.get(id) || normalize(await api(`/tracks/${id}`,{signal})),
  peekTrack:id=>state.tracks.get(id),
  onQueue:(queue,index)=>{if(current()?.id!==queue[index]?.id)reportedTrack=null;state.queue=queue;state.index=index;},
  onModes:(shuffle,repeat)=>{state.shuffle=shuffle;state.repeat=Math.max(0,['off','all','one'].indexOf(repeat));paintModes();},
  onPaint:()=>{if(current())paintTrack();else{audio.removeAttribute('src');audio.load();$('playerTitle').textContent='Комната ждёт первый трек';$('playerArtist').textContent='MiMusic';paintPlayback();paintPosition();renderQueue();}},
  onBlocked:blocked=>{if(blocked)toast('Нажмите Play, чтобы включить звук комнаты.');},
});
const roomClient = new ColistenClient({
  api,playback:roomPlayback,userId:()=>state.user?.id,token:()=>state.token,storage:sessionStorage,
  socketUrl:(id,token)=>`${location.protocol==='https:'?'wss:':'ws:'}//${location.host}/ws/room/${encodeURIComponent(id)}?token=${encodeURIComponent(token)}`,
  notice:toast,
  onChange:({room,status,blocked})=>{state.room=room;state.roomStatus=status;state.roomBlocked=blocked;paintPlayback();paintPosition();const html=roomSessionHtml();const panel=$('roomSession');
    if(panel&&html!==roomUiHtml){
      const expanded=Array.from(panel.querySelectorAll('details'),item=>item.open);
      const focus=panel.contains(document.activeElement)?document.activeElement.dataset.field:null;
      panel.innerHTML=html;
      panel.querySelectorAll('details').forEach((item,index)=>item.open=Boolean(expanded[index]));
      if(focus) Array.from(panel.querySelectorAll('[data-field]')).find(el=>el.dataset.field===focus)?.focus({preventScroll:true});
      roomUiHtml=html;
    }
    const create=document.querySelector('[data-action="create-room"]');
    if(create)create.hidden=roomClient.active;},
});
function leaveRoom() { return roomClient.leave(); }
window.addEventListener('pagehide',()=>roomClient.suspend());
window.addEventListener('pageshow',()=>void roomClient.resume());
window.addEventListener('online',()=>void roomClient.resume());
document.addEventListener('visibilitychange',()=>{if(!document.hidden){void roomClient.resume();roomClient.heartbeat();}});
function syncRoomCardProgress(base) {
  clearInterval(roomProgressTimer); roomProgressTimer = null;
  if (base !== 'rooms' && base !== 'room') return;
  const refresh = () => {
    const now = Date.now();
    document.querySelectorAll('[data-room-progress]').forEach((el) => {
      const duration = Number(el.dataset.duration) || 0;
      const position = Number(el.dataset.position) || 0;
      const playing = el.dataset.playing === 'true';
      const receivedAt = Number(el.dataset.receivedAt) || now;
      const currentPosition = playing ? position + Math.max(0, (now - receivedAt) / 1000) : position;
      el.style.setProperty('--room-progress', `${duration ? Math.min(100, currentPosition / duration * 100) : 0}%`);
    });
  };
  refresh(); roomProgressTimer = setInterval(refresh, 750);
}
function configureRoom() {
  if(!state.user)return authDialog();
  if(roomClient.active)return;
  const summary = current() ? esc(current().title)+' · '+trackCount(state.queue.length) : 'После создания комнаты выберите треки или плейлист.';
  openDialog(`<h2 id="dialogTitle">Создать комнату</h2><p class="muted">${summary}</p>
    <form id="newRoomForm">
      <label class="field-label">Кто может войти<select name="access">
        <option value="friends">Только друзья</option><option value="open">Все</option>
      </select></label>
      <fieldset class="room-permissions"><legend>Права гостей</legend>
      ${roomControls.map(([field,label])=>`<label><input type="checkbox" name="${field}"> ${label}</label>`).join('')}
      </fieldset>
      <p role="alert"></p><button class="button" type="submit">Создать комнату</button>
    </form>`);
  $('newRoomForm').onsubmit=async event=>{
    event.preventDefault();
    const form=event.currentTarget, values=new FormData(form), button=form.querySelector('button');
    if(button.disabled)return;
    button.disabled=true;
    try {
      await createRoom(values.get('access')==='open',Object.fromEntries(roomControls.map(([key])=>[key,!values.has(key)])));
      if(form.isConnected)closeDialog();
    } catch (error) { form.querySelector('[role=alert]').textContent=error.message;button.disabled=false; }
  };
}

function addQueueTracks(tracks) {
  if(!mayControl('playlist'))return toast('Менять очередь может только хост.');
  const ids=new Set(state.queue.map(track=>track.id));
  const additions=[];
  for(const track of tracks)if(track&&!ids.has(track.id)){ids.add(track.id);additions.push(track);}
  if(!additions.length)return toast('Эти треки уже в очереди.');
  if(ids.size>1000)return toast('В очереди может быть до 1000 треков.');
  const queue=[...state.queue,...additions];
  if(roomClient.request('playlist',{queueTrackIds:queue.map(t=>t.id),queueTrackKeys:queue.map(t=>'srv:'+t.id)}))return;
  state.queue=queue;
  if(state.index<0){void playIndex(0);return;}
  renderQueue();pushRoomState();
  toast('В очередь добавлено · '+trackCount(additions.length));
}

function chooseTrackDestination(id){
  if(!mayControl('playlist'))return void addToPlaylist(id);
  openDialog(`<h2 id="dialogTitle">${esc(state.tracks.get(id)?.title)}</h2>
    <div class="playlist-actions"><button class="button" id="enqueueOne">${roomClient.active?'В очередь комнаты':'В очередь'}</button>
    <button class="button secondary" id="saveOne">В плейлист</button></div>`);
  $('enqueueOne').onclick=()=>{closeDialog();addQueueTracks([state.tracks.get(id)]);};
  $('saveOne').onclick=()=>{closeDialog();void addToPlaylist(id);};
}

async function createRoom(isOpen=true, permissions={}) {
  if (!state.user) return authDialog();
  if(roomClient.active)return;
  const {trackId,trackKey,queueTrackKeys,position,playing,shuffleEnabled,repeatMode} = playbackState();
  const created = await api('/colisten/room', {method:'POST', body:{
    isOpen, ...permissions, trackId, trackKey, queueTrackKeys, positionSeconds:position, playing, shuffleEnabled, repeatMode,
  }});
  await joinRoom(created.roomId);
  if(route()==='rooms')await renderView();else navigate('rooms');
}
function pushRoomState() { void roomClient.publish(true); }
function paintTrack() {
  const track=current();if(!track)return;
  $('playerTitle').textContent=track.title;$('playerArtist').textContent=track.artist;
  $('fullPlayerTitle').textContent=track.title;$('fullPlayerArtist').textContent=track.artist;
  if ($('playerCover').dataset.trackId !== String(track.id)) {
    $('playerCover').dataset.trackId=String(track.id);
    $('playerCover').innerHTML=cover(track);
    $('fullPlayerArt').innerHTML=cover(track,'',512);
    applyTrackPalette(track);
  }
  updateLikes();paintPlayback();paintPosition();renderQueue();
  if('mediaSession' in navigator&&'MediaMetadata' in window){navigator.mediaSession.metadata=new MediaMetadata({title:track.title,artist:track.artist,album:'MiMusic',artwork:[{src:new URL(`/tracks/${track.id}/cover`,location.origin).href}]});}
}
function paintPosition(){
  const duration=Number.isFinite(audio.duration)?audio.duration:0;const position=audio.currentTime||0;
  $('elapsed').textContent=clock(position);$('duration').textContent=clock(duration||current()?.duration);
  $('seek').disabled=!duration||!mayControl('seek');$('fullSeek').disabled=$('seek').disabled;$('seek').max=String(duration||100);
  $('seek').value=String(position);
  $('seek').style.setProperty('--progress',`${duration?Math.min(100,position/duration*100):0}%`);
  $('seek').setAttribute('aria-valuetext',`${clock(position)} из ${clock(duration)}`);
  $('fullElapsed').textContent=$('elapsed').textContent;$('fullDuration').textContent=$('duration').textContent;$('fullSeek').max=$('seek').max;$('fullSeek').value=$('seek').value;$('fullSeek').style.setProperty('--progress',$('seek').style.getPropertyValue('--progress'));
}

function applyTrackPalette(track) {
  if (!state.paletteEnabled || !track) return document.documentElement.classList.remove('track-palette');
  const image = new Image(); image.crossOrigin = 'anonymous'; image.src = `/tracks/${track.id}/cover?size=96`;
  image.onload = () => { try {
    if(current()?.id!==track.id||!state.paletteEnabled)return;
    const canvas = document.createElement('canvas'); canvas.width = canvas.height = 24;
    const ctx = canvas.getContext('2d', {willReadFrequently:true}); ctx.drawImage(image, 0, 0, 24, 24);
    const pixels = ctx.getImageData(0,0,24,24).data; const samples = [];
    for (let i=0;i<pixels.length;i+=4) { const [r,g,b] = [pixels[i],pixels[i+1],pixels[i+2]]; const max=Math.max(r,g,b), min=Math.min(r,g,b); if (max-min > 32 && max > 48) samples.push([r,g,b]); }
    const source = samples.length ? samples : [[137,89,122]];
    const average = source.reduce((sum,value)=>sum.map((n,index)=>n+value[index]),[0,0,0]).map((n)=>Math.round(n/source.length));
    const vivid = source.sort((a,b)=>(Math.max(...b)-Math.min(...b))-(Math.max(...a)-Math.min(...a)))[0] || average;
    const mix = (color, amount, base) => color.map((value,index)=>Math.round(value*amount+base[index]*(1-amount)));
    const css = (color) => `rgb(${color.join(' ')})`;
    const root = document.documentElement;
    const palette = {
      '--track-rgb': vivid.join(','),
      '--track-accent': css(mix(vivid,.86,[255,236,247])),
      '--track-deep': css(mix(average,.38,[17,13,22])),
      '--track-panel': css(mix(average,.25,[33,27,39])),
      '--track-glow': css(mix(vivid,.52,[17,13,22])),
    };
    const previous = Object.fromEntries(Object.keys(palette).map((key) => [key, getComputedStyle(root).getPropertyValue(key).trim()]));
    paletteAnimation?.cancel();
    Object.entries(palette).forEach(([key, value]) => root.style.setProperty(key, value));
    paletteAnimation = root.animate([previous, palette], {duration: 1500, easing: 'cubic-bezier(.22,.8,.25,1)'});
    document.documentElement.classList.add('track-palette');
  } catch { document.documentElement.classList.remove('track-palette'); } };
  image.onerror = () => {if(current()?.id===track.id)document.documentElement.classList.remove('track-palette');};
}
function toggleFullPlayer(show = !$('fullPlayer').hidden) {
  const player = $('fullPlayer'); clearTimeout(fullPlayerTimer);
  if (show) {
    player.hidden = false; player.setAttribute('aria-hidden', 'false');
    document.body.classList.add('full-player-open');
    requestAnimationFrame(() => player.classList.add('is-open'));
    return;
  }
  player.classList.remove('is-open'); player.setAttribute('aria-hidden', 'true');
  document.body.classList.remove('full-player-open');
  fullPlayerTimer = setTimeout(() => { if (!player.classList.contains('is-open')) player.hidden = true; }, 420);
}
$('closeFullPlayer').onclick = () => toggleFullPlayer(false);
$('fullPlayPause').onclick = () => void togglePlayback(); $('fullPrevious').onclick = previous; $('fullNext').onclick = () => next();
$('fullSeek').addEventListener('input', () => { $('seek').value = $('fullSeek').value; $('seek').dispatchEvent(new Event('input')); });
$('fullSeek').addEventListener('change', () => seekTo($('fullSeek').value));
$('fullLike').onclick = () => { if (current()) void toggleLike(current().id); }; $('fullShuffle').onclick = toggleShuffle; $('fullRepeat').onclick = toggleRepeat;
$('fullQueue').onclick = () => { toggleFullPlayer(false); showQueue(true); }; $('fullMute').onclick = () => $('mute').click();
$('fullVolume').addEventListener('input', () => { $('volume').value = $('fullVolume').value; $('volume').dispatchEvent(new Event('input')); });
$('fullRoom').onclick = () => { toggleFullPlayer(false); navigate('rooms'); };
$('miniRoom').onclick = () => navigate('rooms');
$('playerCover').closest('.now-playing').addEventListener('click', (event) => { if (!event.target.closest('button')) toggleFullPlayer(true); });
let reportedTrack = null;
async function playIndex(index) {
  if(index<0||index>=state.queue.length)return;
  if(roomClient.request('skip',{trackId:state.queue[index].id,trackKey:`srv:${state.queue[index].id}`,position:0,playing:true}))return;
  if(!mayControl('skip'))return toast('Подождите подключения к комнате.');
  roomClient.interruptApply();
  const version=++state.playVersion;state.index=index;reportedTrack=null;
  audio.src=`/tracks/${current().id}/stream`;audio.load();paintTrack();
  try{await audio.play();if(version===state.playVersion){paintPlayback();pushRoomState();}}
  catch(error){if(version===state.playVersion&&error.name!=='AbortError')toast(error.name==='NotAllowedError'?'Нажмите кнопку воспроизведения, чтобы включить звук.':'Не удалось воспроизвести трек. Попробуйте другой.');}
}
function startTrack(id){
  if(current()?.id===id){void togglePlayback();return;}
  const index=state.visible.findIndex((t)=>t.id===id);
  if(roomClient.active&&!roomClient.owner){
    const existing=state.queue.findIndex(track=>track.id===id);if(existing>=0)return void playIndex(existing);
    if(!mayControl('skip')||!mayControl('playlist'))return toast('Хост ограничил смену треков и очереди.');
    const queue=index>=0?state.visible:[state.tracks.get(id)].filter(Boolean);
    roomClient.request('playlist',{trackId:id,trackKey:`srv:${id}`,queueTrackIds:queue.map(t=>t.id),queueTrackKeys:queue.map(t=>`srv:${t.id}`),position:0,playing:true});return;
  }
  if(!mayControl('skip'))return toast('Подождите подключения к комнате.');
  state.queue=index>=0?[...state.visible]:[state.tracks.get(id)].filter(Boolean);state.index=index>=0?index:0;
  if(state.shuffle)shuffleTail();void playIndex(state.index);
}
async function togglePlayback(){
  if(!current())return;
  if(state.roomBlocked&&state.room?.playing)return roomClient.resumeAudio();
  if(roomClient.request('pause',{playing:audio.paused}))return;
  if(!mayControl('pause'))return toast('Подождите подключения к комнате.');
  roomClient.interruptApply();
  if(!audio.paused){audio.pause();pushRoomState();return;}
  try{await audio.play();pushRoomState();}catch(error){if(error.name!=='AbortError')toast('Не удалось включить воспроизведение. Попробуйте ещё раз.');}
}
function next(auto=false){
  if(!current())return;
  if(auto&&roomClient.active&&!roomClient.owner){roomClient.send({type:'request_state'});return;}
  if(auto&&state.repeat===2){audio.currentTime=0;void audio.play().then(pushRoomState).catch(()=>toast('Нажмите Play для продолжения.'));return;}
  let index=state.index+1;
  if(index>=state.queue.length){if(state.repeat===1||!auto)index=0;else{paintPlayback();pushRoomState();return;}}
  void playIndex(index);
}
function previous(){if(audio.currentTime>3){seekTo(0);return;}void playIndex(Math.max(0,state.index-1));}
function shuffleTail(){const tail=state.queue.slice(state.index+1);for(let i=tail.length-1;i>0;i--){const j=Math.floor(Math.random()*(i+1));[tail[i],tail[j]]=[tail[j],tail[i]];}state.queue=[...state.queue.slice(0,state.index+1),...tail];renderQueue();}
function renderQueue(){
  if($('queuePanel').hidden)return;
  $('queueList').innerHTML=state.queue.length?state.queue.map((track,i)=>`<button class="queue-item ${i===state.index?'current':''}" data-action="queue-play" data-index="${i}"><span>${i+1}</span><div><strong>${esc(track.title)}</strong><p>${esc(track.artist)}</p></div></button>`).join(''):'<p class="muted">Выберите трек, и здесь появится очередь.</p>';
}
function showQueue(show){$('queuePanel').hidden=!show;$('queueToggle').setAttribute('aria-expanded',String(show));if(show)renderQueue();}
$('queueToggle').onclick=()=>showQueue($('queuePanel').hidden);$('closeQueue').onclick=()=>showQueue(false);
$('playPause').onclick=()=>void togglePlayback();$('next').onclick=()=>next();$('previous').onclick=previous;
$('playerLike').onclick=()=>{if(current())void toggleLike(current().id);};
function paintModes(){for(const id of ['shuffle','queueShuffle','fullShuffle'])$(id).setAttribute('aria-pressed',String(state.shuffle));const label=['Повтор выключен','Повтор очереди','Повтор трека'][state.repeat];for(const id of ['repeat','queueRepeat','fullRepeat'])$(id).setAttribute('aria-pressed',String(state.repeat!==0));$('repeat').setAttribute('aria-label',label);$('fullRepeat').setAttribute('aria-label',label);$('repeat').innerHTML=state.repeat===2?'1':icon('repeat');$('queueRepeat').textContent=label;}
function toggleShuffle(){if(roomClient.request('shuffle',{shuffleEnabled:!state.shuffle}))return;if(!mayControl('shuffle'))return;roomClient.interruptApply();state.shuffle=!state.shuffle;paintModes();if(state.shuffle)shuffleTail();pushRoomState();toast(state.shuffle?'Оставшаяся очередь перемешана.':'Следующие подборки будут играть по порядку.');}
function toggleRepeat(){const repeat=(state.repeat+1)%3;if(roomClient.request('repeat',{repeatMode:['off','all','one'][repeat]}))return;if(!mayControl('repeat'))return;roomClient.interruptApply();state.repeat=repeat;paintModes();pushRoomState();toast(['Повтор выключен','Повтор очереди','Повтор трека'][state.repeat]);}
$('shuffle').onclick=toggleShuffle;$('queueShuffle').onclick=toggleShuffle;
$('repeat').onclick=toggleRepeat;$('queueRepeat').onclick=toggleRepeat;
function seekTo(value){if(!Number.isFinite(audio.duration))return;const position=Math.max(0,Math.min(audio.duration,Number(value)||0));if(roomClient.request('seek',{position}))return;if(!mayControl('seek'))return;roomClient.interruptApply();audio.currentTime=position;paintPosition();pushRoomState();}
$('seek').addEventListener('input',()=>{$('elapsed').textContent=clock($('seek').value);});
$('seek').addEventListener('change',()=>seekTo($('seek').value));
audio.volume=.8;
function paintVolume(){const value=audio.muted?0:audio.volume;for(const id of ['volume','fullVolume']){$(id).value=String(value);$(id).style.setProperty('--progress',`${value*100}%`);}$('mute').innerHTML=icon(audio.muted||!audio.volume?'mute':'volume');$('fullMute').innerHTML=$('mute').innerHTML;$('mute').setAttribute('aria-label',audio.muted?'Включить звук':'Выключить звук');$('fullMute').setAttribute('aria-label',$('mute').getAttribute('aria-label'));}
$('volume').addEventListener('input',()=>{audio.volume=Number($('volume').value);audio.muted=false;paintVolume();});
$('mute').onclick=()=>{audio.muted=!audio.muted;paintVolume();};paintVolume();
audio.addEventListener('timeupdate',()=>{
  paintPosition();
  // Count a listen only after actual playback, once per queue entry.
  if(state.user&&current()&&reportedTrack!==current().id&&audio.currentTime>=Math.min(30,(audio.duration||60)/2)){
    reportedTrack=current().id;void api('/me/listen-events',{method:'POST',body:{trackId:current().id}}).catch(()=>{});
  }
});
audio.addEventListener('loadedmetadata',paintPosition);audio.addEventListener('durationchange',paintPosition);
audio.addEventListener('play',paintPlayback);audio.addEventListener('pause',paintPlayback);audio.addEventListener('ended',()=>next(true));
audio.addEventListener('error',()=>{paintPlayback();if(current())toast('Аудиофайл недоступен или его формат не поддерживается браузером.');});
if('mediaSession' in navigator){
  const handlers={play:()=>{if(audio.paused)void togglePlayback();},pause:()=>{if(!audio.paused)void togglePlayback();},previoustrack:previous,nexttrack:()=>next(),seekto:(details)=>seekTo(details.seekTime)};
  for(const [name,handler] of Object.entries(handlers)){try{navigator.mediaSession.setActionHandler(name,handler);}catch{/* Optional browser capability. */}}
}
document.addEventListener('keydown',(event)=>{
  if($('dialog').open||event.ctrlKey||event.metaKey||event.altKey||event.target.closest('input,textarea,select,button,a,[contenteditable=true]'))return;
  if(event.key==='/'){event.preventDefault();$('searchInput').focus();}
  if(event.code==='Space'&&current()){event.preventDefault();void togglePlayback();}
  if(event.key==='Escape')showQueue(false);
});
document.addEventListener('click',(event)=>{
  const link=event.target.closest('a[href^="#"]');
  if(link){clearTimeout(searchTimer);if(link.classList.contains('skip-link')){event.preventDefault();$('content').focus();return;}}
  const button=event.target.closest('[data-action]');if(!button||button.disabled)return;
  const id=Number(button.dataset.id);
  switch(button.dataset.action){
    case 'rows-more':showMoreRows(button);break;
    case 'play':startTrack(id);break;case 'like':void toggleLike(id);break;case 'add':chooseTrackDestination(id);break;
    case 'login':authDialog();break;case 'retry':void renderView();break;case 'create':playlistForm();break;
    case 'edit-playlist':playlistForm(true);break;case 'upload':uploadDialog();break;
    case 'remove':void removeFromPlaylist(id,button);break;case 'queue-play':void playIndex(Number(button.dataset.index));break;
    case 'join-room':void joinRoom(button.dataset.room).catch((error)=>toast(error.message));break;
    case 'create-room':configureRoom();break;
    case 'queue-playlist':addQueueTracks(state.visible);break;
    case 'leave-room':void leaveRoom().then(()=>renderView());break;
    case 'room-resume':void roomClient.resumeAudio();break;
    case 'room-setting':{const field=button.dataset.field;void roomClient.settings(field==='privateRoom'?{privateRoom:state.room?.isOpen}:{[field]:state.room?.[field]===false});break;}
    case 'room-kick':void roomClient.kick(id);break;
    case 'palette-toggle':state.paletteEnabled=!state.paletteEnabled;localStorage.setItem('mimusic-web-palette',state.paletteEnabled?'on':'off');if(!state.paletteEnabled)document.documentElement.classList.remove('track-palette');else applyTrackPalette(current());void renderView();break;
  }
});
$('downloadApp').onclick=async()=>{
  const button=$('downloadApp');button.disabled=true;
  try{const info=await api('/app/update/android?versionCode=0');if(!info.downloadUrl)throw new Error('Сборка Android пока не опубликована.');const url=new URL(info.downloadUrl,location.origin);if(url.origin!==location.origin||!url.pathname.startsWith('/app/releases/android/'))throw new Error('Ссылка на сборку недоступна.');location.assign(url.href);}
  catch(error){toast(error.message);}finally{button.disabled=false;}
};
async function restoreBrowserSession() {
  if (!state.token) return;
  const restoreToken=state.token,restoreVersion=state.authVersion;
  try {
    const me = await api('/me');
    if(state.token!==restoreToken||state.authVersion!==restoreVersion)return;
    state.authVersion++; state.user = {id:me.id, nickname:me.nickname, ...me};
    renderAccount();void roomClient.restore().catch(error=>toast(error.message));
    const authVersion=state.authVersion,revision=apiRevision;
    void Promise.allSettled([api(`/users/${me.id}/loved`,{cacheMs:15000}),api('/me/playlists',{cacheMs:15000})]).then(([liked,playlists])=>{
      if(authVersion!==state.authVersion||revision!==apiRevision)return;
      if(liked.status==='fulfilled')state.liked=new Set(normalizeList(liked.value).map(track=>track.id));
      if(playlists.status==='fulfilled')state.playlists=playlists.value;
      renderAccount();updateLikes();
    });
  } catch(error) { if(error.status===401)resetAccount();else toast('Не удалось восстановить сеанс. Повторим после подключения.'); }
}
void renderView();
void restoreBrowserSession().finally(()=>{renderAccount();if(state.user)void renderView();});
window.addEventListener('online',()=>{if(state.token&&!state.user)void restoreBrowserSession().then(()=>renderView());});
