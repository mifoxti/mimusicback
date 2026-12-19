// The room protocol and audio synchronization do not depend on the view layer.
export function roomSnapshot(message) {
  if (!message || typeof message !== 'object') return null;
  const value = message.state || message;
  return value.roomId && Number.isFinite(Number(value.ownerId)) ? value : null;
}

export function queueIds(snapshot) {
  const ids = snapshot.queueTrackKeys?.length
    ? snapshot.queueTrackKeys.map(key => /^srv:(\d+)$/.exec(key)?.[1])
    : snapshot.queueTrackIds || [];
  const current = Number(snapshot.trackId) || Number(/^srv:(\d+)$/.exec(snapshot.trackKey || '')?.[1]);
  return [...new Set([...(ids || []).map(Number).filter(id => Number.isSafeInteger(id) && id > 0), ...(current ? [current] : [])])];
}

export function canControl(snapshot, userId, action) {
  if (!snapshot || Number(snapshot.ownerId) === Number(userId)) return true;
  const flags = {pause:'controlPauseHostOnly',seek:'controlSeekHostOnly',skip:'controlSkipHostOnly',shuffle:'controlShuffleHostOnly',repeat:'controlRepeatHostOnly',playlist:'controlPlaylistHostOnly'};
  return flags[action] ? snapshot[flags[action]] === false : false;
}

export class RoomClock {
  constructor(now = Date.now) { this.now = now; this.offset = 0; this.initialized = false; this.bestRtt = Infinity; }
  observe(snapshot) {
    if (!this.initialized && Number(snapshot.serverTimeMs) > 0) {
      this.offset = Number(snapshot.serverTimeMs) - this.now(); this.initialized = true;
    }
  }
  pong(message) {
    const sent = Number(message.clientTimeMs), server = Number(message.serverTimeMs), received = this.now();
    const rtt = received - sent;
    if (!(sent > 0 && server > 0 && rtt >= 0 && rtt < 10000)) return;
    if (rtt <= this.bestRtt * 1.5) { this.offset = server - (sent + received) / 2; this.initialized = true; }
    this.bestRtt = Math.min(this.bestRtt, rtt);
  }
  position(snapshot) {
    const base = Math.max(0, Number(snapshot.positionSeconds) || 0);
    const anchor = Number(snapshot.wallClockMs) || Number(snapshot.serverTimeMs);
    return base + (snapshot.playing && anchor > 0 ? Math.max(0, this.now() + this.offset - anchor) / 1000 : 0);
  }
}

function aborted(signal) { if (signal?.aborted) throw new DOMException('Room operation cancelled', 'AbortError'); }
function abortable(promise, signal) {
  if (!signal) return promise;
  return new Promise((resolve,reject)=>{
    const cancel = () => { signal.removeEventListener('abort',cancel); reject(new DOMException('Room operation cancelled','AbortError')); };
    signal.addEventListener('abort',cancel,{once:true});
    Promise.resolve(promise).then(value=>{signal.removeEventListener('abort',cancel);resolve(value);},error=>{signal.removeEventListener('abort',cancel);reject(error);});
    if(signal.aborted)cancel();
  });
}
function metadata(audio, signal, timeoutMs) {
  if (audio.readyState >= 1) return Promise.resolve();
  return new Promise((resolve, reject) => {
    const cleanup = () => { clearTimeout(timer); audio.removeEventListener('loadedmetadata', loaded); audio.removeEventListener('error', failed); signal?.removeEventListener('abort', cancelled); };
    const loaded = () => { cleanup(); resolve(); };
    const failed = () => { cleanup(); reject(new Error('Не удалось загрузить аудио комнаты.')); };
    const cancelled = () => { cleanup(); reject(new DOMException('Room operation cancelled','AbortError')); };
    const timer = setTimeout(failed, timeoutMs);
    audio.addEventListener('loadedmetadata', loaded, {once:true}); audio.addEventListener('error', failed, {once:true}); signal?.addEventListener('abort', cancelled, {once:true});
    if (signal?.aborted) cancelled();
  });
}

export class RoomPlayback {
  constructor({audio, read, getTrack, peekTrack, onQueue, onModes, onPaint, onBlocked, metadataTimeout = 15000}) {
    Object.assign(this, {audio,read,getTrack,peekTrack,onQueue,onModes,onPaint,onBlocked,metadataTimeout});
    this.applying = 0; this.blocked = false;
  }
  async apply(snapshot, {signal, position}) {
    this.applying++;
    try {
      const id = Number(snapshot.trackId) || Number(/^srv:(\d+)$/.exec(snapshot.trackKey || '')?.[1]);
      if (!id) { aborted(signal); this.audio.pause(); this.onQueue([], -1); this.onPaint(); return; }
      const track = await abortable(this.getTrack(id, {signal}),signal); aborted(signal);
      const ids = queueIds(snapshot), queue = ids.map(key => key === id ? track : this.peekTrack(key) || {id:key,title:`Трек ${key}`,artist:'MiMusic'});
      const changed = Number(this.read().trackId) !== id || !this.audio.src;
      this.onQueue(queue, ids.indexOf(id));
      this.onModes(Boolean(snapshot.shuffleEnabled), snapshot.repeatMode || 'off');
      if (changed) { this.audio.src = `/tracks/${id}/stream`; this.audio.load(); }
      await metadata(this.audio, signal, this.metadataTimeout); aborted(signal);
      this.correct(position(), Boolean(snapshot.playing), changed);
      if (snapshot.playing && this.audio.paused) {
        try { await abortable(this.audio.play(),signal); aborted(signal); this.setBlocked(false); }
        catch (error) { aborted(signal); if (error.name === 'NotAllowedError') this.setBlocked(true); else throw error; }
      } else if (!snapshot.playing) { this.audio.pause(); this.setBlocked(false); }
      // Metadata and play() can stall while the host timeline keeps moving.
      if (snapshot.playing && !this.audio.paused) this.correct(position(), true);
      this.onPaint();
    } finally { this.applying--; }
  }
  correct(position, playing, force = false) {
    const duration = Number.isFinite(this.audio.duration) ? this.audio.duration : Infinity;
    const target = Math.max(0, Math.min(position, Math.max(0, duration - 0.05)));
    const delta = target - (this.audio.currentTime || 0);
    if (force || Math.abs(delta) > (playing ? 0.11 : 0.015)) { this.audio.currentTime = target; this.audio.playbackRate = 1; }
    else this.audio.playbackRate = playing && Math.abs(delta) > 0.035 ? 1 + Math.sign(delta) * 0.02 : 1;
  }
  setBlocked(value) { if (this.blocked !== value) { this.blocked = value; this.onBlocked?.(value); } }
  async unlock(position) {
    // Called directly by a click handler: play() must retain browser user activation.
    this.correct(position, true, true);
    await this.audio.play(); this.setBlocked(false); this.onPaint();
  }
  stop() { this.audio.pause(); this.audio.playbackRate = 1; this.setBlocked(false); }
}

export class ColistenClient {
  constructor({api, playback, userId, token, socketUrl, createSocket = url => new WebSocket(url), storage, now = Date.now, onChange = ()=>{}, notice = ()=>{}, timers = globalThis, sessionId}) {
    Object.assign(this, {api,playback,userId,token,socketUrl,createSocket,storage,now,onChange,notice,timers});
    this.clock = new RoomClock(now);
    this.sessionId = sessionId || globalThis.crypto?.randomUUID?.() || `${now()}-${Math.random().toString(36).slice(2)}`;
    this.sequence = 0; this.generation = 0; this.roomId = null; this.snapshot = null; this.socket = null;
    this.status = 'idle'; this.retry = 0; this.hostReady = false; this.lastMessageAt = 0; this.lastPongAt = 0; this.pendingHost = false;
  }
  get owner() { return this.snapshot && Number(this.snapshot.ownerId) === Number(this.userId()); }
  get active() { return Boolean(this.roomId); }
  emit(status = this.status) { this.status = status; this.onChange({room:this.snapshot,roomId:this.roomId,status,blocked:this.playback.blocked}); }
  remember() { try { if (this.roomId) this.storage?.setItem('mimusic_web_room', JSON.stringify({roomId:this.roomId,userId:this.userId()})); else this.storage?.removeItem('mimusic_web_room'); } catch {} }
  async restore() {
    let saved; try { saved = JSON.parse(this.storage?.getItem('mimusic_web_room') || 'null'); } catch {}
    if (saved?.roomId && Number(saved.userId) === Number(this.userId())) await this.join(saved.roomId);
  }
  async join(roomId) {
    if (!this.userId()) return;
    if (this.roomId === roomId && this.socket) return;
    if (this.roomId && this.roomId !== roomId) await this.leave();
    this.detach(); this.clock = new RoomClock(this.now); this.generation++; const generation = this.generation;
    this.roomId = roomId; this.snapshot = null; this.hostReady = false; this.retry = 0; this.controller = new AbortController();
    this.emit('connecting');
    try {
      const snapshot = await this.api(`/colisten/room/${encodeURIComponent(roomId)}`, {signal:this.controller.signal});
      if (generation !== this.generation) return;
      this.remember(); const applying = this.accept(snapshot); this.connect(generation); await applying;
    } catch (error) {
      if (generation !== this.generation || error.name === 'AbortError') return;
      if ([401,403,404].includes(error.status)) { await this.leave({notifyServer:false}); throw error; }
      this.scheduleReconnect(generation); this.notice('Связь с комнатой прервана. Переподключаемся…');
    }
  }
  connect(generation = this.generation) {
    if (!this.roomId || generation !== this.generation) return;
    const socket = this.createSocket(this.socketUrl(this.roomId, this.token())); this.socket = socket;
    this.timers.clearTimeout(this.connectTimer);
    this.connectTimer = this.timers.setTimeout(()=>{if(this.socket===socket&&socket.readyState!==1)socket.close();},10000);
    socket.onopen = () => {
      if (this.socket !== socket || generation !== this.generation) return socket.close();
      this.timers.clearTimeout(this.connectTimer); this.retry = 0; this.lastMessageAt = this.now(); this.emit('connected'); this.heartbeat();
      this.timers.clearInterval(this.heartbeatTimer); this.heartbeatTimer = this.timers.setInterval(()=>this.heartbeat(), 2500);
      if (this.owner && this.hostReady) void this.publish(false);
    };
    socket.onmessage = event => {
      if (this.socket !== socket || generation !== this.generation) return;
      this.lastMessageAt = this.now(); let message; try { message = JSON.parse(event.data); } catch { return; }
      void this.receive(message).catch(error => { if (error.name !== 'AbortError') this.notice(error.message); });
    };
    socket.onerror = () => { /* onclose owns retry and keeps one reconnect timer. */ };
    socket.onclose = event => {
      if (this.socket !== socket || generation !== this.generation) return;
      this.socket = null; this.timers.clearTimeout(this.connectTimer); this.timers.clearInterval(this.heartbeatTimer);
      if (event.code === 1008) { void this.leave({notifyServer:false,reason:'Доступ к комнате завершён.'}); return; }
      this.scheduleReconnect(generation);
    };
  }
  scheduleReconnect(generation) {
    if (!this.roomId || generation !== this.generation || this.reconnectTimer) return;
    this.emit('reconnecting');
    this.reconnectTimer = this.timers.setTimeout(async()=>{
      this.reconnectTimer = null;
      if (generation !== this.generation || !this.roomId) return;
      try {
        const snapshot = await this.api(`/colisten/room/${encodeURIComponent(this.roomId)}`, {signal:this.controller.signal});
        if (generation !== this.generation) return;
        void this.accept(snapshot).catch(error=>{if(error.name!=='AbortError')this.notice(error.message);}); this.connect(generation);
      } catch (error) {
        if (generation !== this.generation || error.name === 'AbortError') return;
        if ([401,403,404].includes(error.status)) await this.leave({notifyServer:false,reason:'Комната больше недоступна.'});
        else this.scheduleReconnect(generation);
      }
    }, Math.min(3000, 250 * 2 ** this.retry++));
  }
  send(payload) { if (this.socket?.readyState !== 1) return false; try { this.socket.send(JSON.stringify(payload)); return true; } catch { this.socket?.close(); return false; } }
  stamp(payload) { const seq = ++this.sequence; return {...payload,senderSessionId:this.sessionId,senderSeq:seq,commandId:`${this.sessionId}:${seq}`}; }
  heartbeat() {
    if (!this.roomId) return;
    if (this.now() - this.lastMessageAt > 12000) { this.socket?.close(); return; }
    this.send({type:'ping',clientTimeMs:this.now()}); this.send({type:'request_state'});
    if (this.owner && this.hostReady && !this.playback.applying) void this.publish(false);
    else if (!this.playback.applying && this.snapshot && !this.playback.blocked) this.playback.correct(this.clock.position(this.snapshot),this.snapshot.playing);
  }
  async receive(message) {
    if (message.type === 'pong') { this.clock.pong(message); this.lastPongAt = this.now(); return; }
    if (['room_closed','kicked','replaced','room_left'].includes(message.type)) {
      await this.leave({notifyServer:false,reason:message.type === 'kicked' ? 'Хост исключил вас из комнаты.' : message.type === 'replaced' ? 'Комната открыта в другой вкладке.' : 'Комната закрыта.'}); return;
    }
    if (message.type === 'remote_command') {
      if (!this.owner || !this.hostReady) return;
      const generation = this.generation;
      this.remoteChain = (this.remoteChain || Promise.resolve()).catch(()=>{}).then(async()=>{
        if (generation !== this.generation || !this.roomId) return;
        const current = this.playback.read();
        const replacesQueue = message.queueTrackIds != null || message.queueTrackKeys != null;
        if (replacesQueue && message.expectedQueueRevision != null &&
            (Number(message.expectedQueueRevision) !== Number(this.snapshot.queueRevision) ||
             queueIds(current).join(',') !== queueIds(this.snapshot).join(','))) {
          this.notice('Очередь уже изменилась. Попросите гостя повторить действие.');
          await this.publish(true); return;
        }
        const next = {...this.snapshot,...current,trackId:message.trackId ?? current.trackId,trackKey:message.trackKey ?? current.trackKey,queueTrackIds:message.queueTrackIds ?? current.queueTrackIds,queueTrackKeys:message.queueTrackKeys ?? current.queueTrackKeys,positionSeconds:message.position ?? current.position,playing:message.playing ?? current.playing,shuffleEnabled:message.shuffleEnabled ?? current.shuffleEnabled,repeatMode:message.repeatMode ?? current.repeatMode,wallClockMs:this.now()+this.clock.offset,serverTimeMs:this.now()+this.clock.offset};
        // A queue-only addition to an empty room selects its first track paused.
        if (replacesQueue && !next.trackId && !next.trackKey) {
          const [first] = queueIds(next);
          if (!first) return;
          Object.assign(next, {trackId:first,trackKey:'srv:'+first,positionSeconds:0,playing:false});
        }
        if (message.shuffleEnabled === true && !current.shuffleEnabled) {
          const ids = queueIds(next), index = ids.indexOf(Number(next.trackId)), tail = ids.slice(index + 1);
          for (let i=tail.length-1;i>0;i--) { const j=Math.floor(Math.random()*(i+1)); [tail[i],tail[j]]=[tail[j],tail[i]]; }
          next.queueTrackIds=[...ids.slice(0,index+1),...tail]; next.queueTrackKeys=next.queueTrackIds.map(id=>`srv:${id}`);
        }
        await this.apply(next);
        if (generation === this.generation && this.roomId) {
          this.playback.audio.playbackRate = 1;
          await this.publish(true);
        }
      });
      await this.remoteChain; return;
    }
    if (message.type === 'command_ack' && ['host_unavailable','queue_revision_conflict','forbidden','invalid_payload','out_of_order','missing_ordering'].includes(message.status)) this.notice(message.status === 'host_unavailable' ? 'Хост временно не в сети. Попробуйте после восстановления связи.' : 'Комната изменилась. Повторите действие.');
    const snapshot = roomSnapshot(message); if (snapshot) await this.accept(snapshot);
  }
  async accept(snapshot) {
    if (!this.roomId || snapshot.roomId !== this.roomId) return;
    const version = Number(snapshot.stateVersion) || 0, previous = Number(this.snapshot?.stateVersion) || 0;
    if (this.snapshot && version < previous) return;
    this.clock.observe(snapshot);
    const same = this.snapshot && version === previous && snapshot.trackId === this.snapshot.trackId && snapshot.wallClockMs === this.snapshot.wallClockMs && snapshot.playing === this.snapshot.playing;
    this.snapshot = snapshot; this.emit();
    if (this.owner && this.hostReady) return;
    if (same) {
      if (this.playback.applying || this.playback.blocked) return;
      if (Boolean(this.playback.read().playing) === Boolean(snapshot.playing)) {
        this.playback.correct(this.clock.position(snapshot), snapshot.playing);
        return;
      }
    }
    await this.apply(snapshot);
    if (this.owner) { this.playback.audio.playbackRate = 1; this.hostReady = true; this.emit(); }
  }
  async apply(snapshot) {
    this.applyController?.abort(); const controller = new AbortController(); this.applyController = controller;
    const generation = this.generation;
    try {
      await this.playback.apply(snapshot,{signal:controller.signal,position:()=>this.clock.position(snapshot)});
      aborted(controller.signal);
      if (generation !== this.generation) return;
      this.emit();
    } finally {
      if(this.pendingPublish&&!this.playback.applying){this.pendingPublish=false;void this.publish(true);}
    }
  }
  interruptApply() { if(this.owner&&this.hostReady)this.applyController?.abort(); }
  async publish(explicit = true) {
    if (!this.owner || !this.hostReady) return;
    if (this.playback.applying) { if(explicit)this.pendingPublish=true; return; }
    const current = this.playback.read();
    if(current.playing&&this.playback.blocked){this.playback.setBlocked(false);this.emit();}
    const payload = this.stamp({type:'host_state',...current,baseStateVersion:this.snapshot.stateVersion,explicitAction:explicit});
    if (this.send(payload)) return;
    try {
      const roomId = this.roomId, generation = this.generation;
      const snapshot = await this.api(`/colisten/room/${encodeURIComponent(roomId)}/host-state`,{method:'POST',body:payload,signal:this.controller.signal});
      if (generation === this.generation && snapshot) await this.accept(snapshot);
    } catch (error) { if (error.name !== 'AbortError') this.emit('reconnecting'); }
  }
  request(action, fields) {
    if (!this.active || this.owner) return false;
    if (!this.snapshot) { this.notice('Подключаемся к комнате. Подождите немного.'); return true; }
    if (!canControl(this.snapshot,this.userId(),action)) { this.notice('Этим действием управляет хост комнаты.'); return true; }
    if (!this.send(this.stamp({type:'command',...fields,baseStateVersion:this.snapshot.stateVersion,expectedQueueRevision:this.snapshot.queueRevision,explicitAction:true}))) this.notice('Восстанавливаем связь с комнатой. Повторите действие после подключения.');
    return true;
  }
  async resumeAudio() { if (this.snapshot?.playing) { try { await this.playback.unlock(this.clock.position(this.snapshot)); this.emit(); } catch { this.notice('Не удалось включить звук. Нажмите Play ещё раз.'); } } }
  async settings(fields) { if (this.owner && !this.send(this.stamp({type:'update_settings',...fields}))) this.notice('Дождитесь восстановления связи, затем повторите изменение.'); }
  async kick(userId) { if (this.owner && !this.send(this.stamp({type:'kick',targetUserId:Number(userId)}))) this.notice('Дождитесь восстановления связи, затем повторите действие.'); }
  detach() {
    this.controller?.abort(); this.applyController?.abort();
    this.pendingPublish=false;
    this.timers.clearTimeout(this.reconnectTimer); this.reconnectTimer = null; this.timers.clearTimeout(this.connectTimer); this.timers.clearInterval(this.heartbeatTimer);
    const socket = this.socket; this.socket = null; if (socket) { socket.onclose = null; socket.close(); }
  }
  suspend() { this.detach(); this.generation++; this.emit('reconnecting'); }
  async resume() { if (this.roomId && !this.socket) { this.controller = new AbortController(); this.scheduleReconnect(this.generation); } }
  async leave({notifyServer = true, reason = ''} = {}) {
    const roomId = this.roomId, token = this.token(), guest = this.active && !this.owner;
    const sent = notifyServer && roomId && this.send({type:'leave'});
    this.detach(); this.generation++; this.roomId = null; this.snapshot = null; this.hostReady = false; this.remember();
    if (guest || reason) this.playback.stop(); this.emit('idle'); if (reason) this.notice(reason);
    if (notifyServer && roomId && !sent) { try { await this.api(`/colisten/room/${encodeURIComponent(roomId)}/leave`,{method:'POST',token}); } catch {} }
  }
}
