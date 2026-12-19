import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';

// Import the deployed browser module itself; no duplicated implementation.
const code = await readFile(new URL('../../src/main/resources/static/colisten.js',import.meta.url),'utf8');
const {ColistenClient,RoomPlayback,RoomClock,roomSnapshot,canControl,queueIds} = await import(`data:text/javascript;base64,${Buffer.from(code).toString('base64')}`);
const snapshot = (fields={}) => ({roomId:'room',ownerId:1,trackId:1,trackKey:'srv:1',queueTrackIds:[1,2],queueTrackKeys:['srv:1','srv:2'],positionSeconds:10,playing:true,stateVersion:1,wallClockMs:1000000,serverTimeMs:1000000,queueRevision:1,participantIds:[1,2],...fields});
class Audio extends EventTarget {
  constructor(){super();this.currentTime=0;this.paused=true;this.duration=300;this.readyState=1;this.src='/tracks/1/stream';this.playbackRate=1;this.ended=false;this.loads=0;this.plays=0;}
  load(){this.loads++;}
  pause(){this.paused=true;}
  async play(){this.plays++;if(this.rejectPlay){const e=new Error('Activation required');e.name='NotAllowedError';throw e;}this.paused=false;}
}
class Socket {
  constructor(){this.readyState=0;this.sent=[];}
  open(){this.readyState=1;this.onopen?.();}
  send(value){this.sent.push(JSON.parse(value));}
  close(code=1000){this.readyState=3;this.onclose?.({code});}
}
function fakeTimers(){
  const timeouts=new Map(),intervals=new Map();let seq=0;
  return {timeouts,intervals,setTimeout(fn){const id=++seq;timeouts.set(id,fn);return id;},clearTimeout(id){timeouts.delete(id);},setInterval(fn){const id=++seq;intervals.set(id,fn);return id;},clearInterval(id){intervals.delete(id);},async tick(){const entries=[...timeouts];timeouts.clear();for(const [,fn]of entries)await fn();}};
}
function fixture({owner=false,getTrack,initial=snapshot(),api:providedApi}={}){
  const timers=fakeTimers(),sockets=[],notices=[],changes=[],storageMap=new Map();let now=1000000;
  const audio=new Audio(),tracks=new Map([[1,{id:1,title:'one'}],[2,{id:2,title:'two'}],[3,{id:3,title:'three'}]]);
  let queue=[tracks.get(1)],index=0,modes={shuffleEnabled:false,repeatMode:'off'};
  const playback=new RoomPlayback({audio,read:()=>({trackId:queue[index]?.id||null,trackKey:queue[index]?`srv:${queue[index].id}`:null,queueTrackIds:queue.map(t=>t.id),queueTrackKeys:queue.map(t=>`srv:${t.id}`),position:audio.currentTime,playing:!audio.paused,...modes}),getTrack:getTrack||((id)=>Promise.resolve(tracks.get(id))),peekTrack:id=>tracks.get(id),onQueue:(q,i)=>{queue=q;index=i;},onModes:(shuffleEnabled,repeatMode)=>{modes={shuffleEnabled,repeatMode};},onPaint(){},onBlocked(){}});
  const requests=[];
  const api=providedApi|| (async(path,options={})=>{requests.push({path,options});return initial;});
  const client=new ColistenClient({api,playback,userId:()=>owner?1:2,token:()=>'token',socketUrl:(id,token)=>`${id}?token=${token}`,createSocket:()=>{const socket=new Socket();sockets.push(socket);return socket;},storage:{getItem:k=>storageMap.get(k),setItem:(k,v)=>storageMap.set(k,v),removeItem:k=>storageMap.delete(k)},now:()=>now,onChange:c=>changes.push(c),notice:n=>notices.push(n),timers});
  return {client,playback,audio,sockets,timers,notices,changes,requests,storageMap,queue:()=>queue,index:()=>index,modes:()=>modes,setNow:value=>{now=value;}};
}

test('accepts typed, legacy untyped and acknowledgement snapshots',()=>{
  assert.equal(roomSnapshot(snapshot()).roomId,'room');
  assert.equal(roomSnapshot({...snapshot(),type:'state'}).roomId,'room');
  assert.equal(roomSnapshot({type:'command_ack',state:snapshot()}).roomId,'room');
  assert.equal(roomSnapshot({type:'remote_command',position:2}),null);
});

test('clock uses server offset and elapsed load time, then midpoint ping calibration',()=>{
  let now=10000;const clock=new RoomClock(()=>now);
  const state=snapshot({wallClockMs:505000,serverTimeMs:510000,positionSeconds:10});clock.observe(state);
  assert.equal(clock.position(state),15);
  now+=3000;assert.equal(clock.position(state),18);
  clock.pong({clientTimeMs:12900,serverTimeMs:513000});
  assert.equal(clock.offset,500050);assert.equal(clock.position(state),18.05);
  assert.equal(clock.position({...state,playing:false}),10);
});

test('permissions are closed by default and srv queues are canonicalized',()=>{
  assert.equal(canControl(snapshot(),2,'pause'),false);
  assert.equal(canControl(snapshot({controlSeekHostOnly:false}),2,'seek'),true);
  assert.equal(canControl(snapshot(),1,'playlist'),true);
  assert.deepEqual(queueIds(snapshot({queueTrackKeys:['srv:2','local:5','srv:2','srv:3']})),[2,3,1]);
});

test('stale versions and snapshots from a previous room cannot roll back audio',async()=>{
  const f=fixture();await f.client.join('room');
  await f.client.receive(snapshot({stateVersion:4,positionSeconds:40}));
  await f.client.receive(snapshot({stateVersion:3,positionSeconds:3}));
  await f.client.receive(snapshot({roomId:'old',stateVersion:50,positionSeconds:1}));
  assert.equal(f.client.snapshot.stateVersion,4);assert.equal(f.audio.currentTime,40);
});

test('slow obsolete track fetch is cancelled before it can overwrite a newer track',async()=>{
  let release;const delayed=new Promise(resolve=>{release=resolve;});
  const f=fixture({getTrack:id=>id===3?delayed:Promise.resolve({id,title:String(id)})});await f.client.join('room');
  const old=f.client.receive(snapshot({trackId:3,trackKey:'srv:3',stateVersion:2,positionSeconds:3}));
  const oldOutcome=old.catch(error=>error.name);
  await f.client.receive(snapshot({trackId:2,trackKey:'srv:2',stateVersion:3,positionSeconds:20}));
  release({id:3});assert.equal(await oldOutcome,'AbortError');
  assert.equal(f.queue()[f.index()].id,2);assert.equal(f.audio.currentTime,20);
});

test('leaving cancels pending audio work and old socket callbacks',async()=>{
  let release;const delayed=new Promise(resolve=>{release=resolve;});
  const f=fixture({getTrack:id=>id===3?delayed:Promise.resolve({id})});await f.client.join('room');
  const socket=f.sockets[0],oldHandler=socket.onmessage;
  const pending=f.client.receive(snapshot({trackId:3,stateVersion:2})).catch(e=>e.name);
  await f.client.leave();release({id:3});assert.equal(await pending,'AbortError');
  oldHandler({data:JSON.stringify(snapshot({stateVersion:100}))});
  assert.equal(f.client.roomId,null);assert.equal(f.audio.paused,true);assert.equal(f.storageMap.has('mimusic_web_room'),false);
});

test('guest controls send permitted commands without changing local audio',async()=>{
  const f=fixture({initial:snapshot({controlPauseHostOnly:false})});await f.client.join('room');const socket=f.sockets[0];socket.open();socket.sent=[];
  assert.equal(f.client.request('pause',{playing:false}),true);
  assert.equal(f.audio.paused,false);assert.equal(socket.sent.length,1);assert.equal(socket.sent[0].type,'command');
  f.client.request('seek',{position:200});assert.equal(socket.sent.length,1);assert.equal(f.audio.currentTime,10);
  assert.equal(socket.sent[0].expectedQueueRevision,1);
});

test('host executes guest commands serially, publishes own ordering identity and complete modes/queue',async()=>{
  const f=fixture({owner:true});await f.client.join('room');const socket=f.sockets[0];socket.open();socket.sent=[];
  const a=f.client.receive({type:'remote_command',senderSessionId:'guest',senderSeq:900,commandId:'guest:900',position:25,playing:false});
  const b=f.client.receive({type:'remote_command',repeatMode:'all',queueTrackKeys:['srv:2','srv:1'],trackId:2,trackKey:'srv:2',position:0,playing:true});
  await Promise.all([a,b]);
  const states=socket.sent.filter(s=>s.type==='host_state');assert.equal(states.length,2);
  assert.equal(states[0].playing,false);assert.equal(states[0].position,25);
  assert.notEqual(states[0].senderSessionId,'guest');assert.notEqual(states[0].senderSeq,900);
  assert.equal(states[1].trackId,2);assert.equal(states[1].repeatMode,'all');assert.deepEqual(states[1].queueTrackKeys,['srv:2','srv:1']);
  assert.equal(f.queue()[f.index()].id,2);assert.equal(f.modes().repeatMode,'all');
});

test('host ignores old audio echo while accepting room metadata',async()=>{
  const f=fixture({owner:true});await f.client.join('room');f.audio.currentTime=80;
  await f.client.receive(snapshot({stateVersion:2,positionSeconds:12,participantIds:[1,2,3]}));
  assert.equal(f.audio.currentTime,80);assert.deepEqual(f.client.snapshot.participantIds,[1,2,3]);
});

test('autoplay rejection is recoverable directly from a user gesture',async()=>{
  const f=fixture();f.audio.rejectPlay=true;await f.client.join('room');assert.equal(f.playback.blocked,true);assert.equal(f.audio.paused,true);
  f.audio.rejectPlay=false;f.setNow(1005000);await f.client.resumeAudio();
  assert.equal(f.audio.paused,false);assert.equal(f.playback.blocked,false);assert.equal(f.audio.currentTime,15);
});

test('transport reconnect retains room and unique session ordering; reload creates a new identity',async()=>{
  const f=fixture();await f.client.join('room');const socket=f.sockets[0];socket.open();socket.close(1006);
  assert.equal(f.client.roomId,'room');assert.equal(f.client.status,'reconnecting');assert.equal(f.timers.timeouts.size,1);
  await f.timers.tick();assert.equal(f.sockets.length,2);f.sockets[1].open();
  assert.equal(f.client.status,'connected');assert.equal(f.timers.intervals.size,1);
  const before=f.client.stamp({type:'command'}),next=f.client.stamp({type:'command'});
  assert.equal(next.senderSeq,before.senderSeq+1);
  const fresh=fixture();assert.notEqual(fresh.client.stamp({}).senderSessionId,before.senderSessionId);
});

test('reload suspension sends no leave and restored same-tab session rejoins',async()=>{
  const f=fixture({owner:true});await f.client.join('room');const socket=f.sockets[0];socket.open();socket.sent=[];
  f.client.suspend();assert.equal(socket.sent.some(s=>s.type==='leave'),false);assert.equal(f.client.roomId,'room');
  assert.equal(JSON.parse(f.storageMap.get('mimusic_web_room')).roomId,'room');
  await f.client.resume();await f.timers.tick();assert.equal(f.sockets.length,2);
  const fresh=fixture();fresh.storageMap.set('mimusic_web_room',JSON.stringify({roomId:'room',userId:2}));await fresh.client.restore();assert.equal(fresh.client.roomId,'room');
});

for(const type of ['room_closed','kicked','replaced','room_left'])test(`${type} ends playback and never reconnects`,async()=>{
  const f=fixture();await f.client.join('room');f.sockets[0].open();
  await f.client.receive({type,roomId:'room'});
  assert.equal(f.client.roomId,null);assert.equal(f.audio.paused,true);assert.equal(f.timers.timeouts.size,0);assert.equal(f.timers.intervals.size,0);
});

test('explicit leave uses WS when live and authenticated REST fallback otherwise',async()=>{
  const f=fixture({owner:true});await f.client.join('room');f.sockets[0].open();await f.client.leave();
  assert.ok(f.sockets[0].sent.some(s=>s.type==='leave'));assert.equal(f.requests.filter(r=>r.path.endsWith('/leave')).length,0);
  const disconnected=fixture();await disconnected.client.join('room');await disconnected.client.leave();
  const leave=disconnected.requests.find(r=>r.path.endsWith('/leave'));assert.equal(leave.options.method,'POST');assert.equal(leave.options.token,'token');
});

test('metadata wait removes listeners when superseded and applies the latest elapsed target',async()=>{
  const f=fixture();await f.client.join('room');f.audio.readyState=0;
  const old=f.client.receive(snapshot({trackId:2,trackKey:'srv:2',stateVersion:2})).catch(e=>e.name);
  await Promise.resolve();await Promise.resolve();
  const newer=f.client.receive(snapshot({trackId:3,trackKey:'srv:3',stateVersion:3,positionSeconds:30}));
  await Promise.resolve();await Promise.resolve();f.setNow(1004000);f.audio.readyState=1;f.audio.dispatchEvent(new Event('loadedmetadata'));
  await newer;assert.equal(await old,'AbortError');assert.equal(f.audio.currentTime,34);assert.equal(f.queue()[f.index()].id,3);
});

test('aborting a track request releases apply immediately even if an adapter ignores its signal',async()=>{
  const never=new Promise(()=>{});const f=fixture({getTrack:id=>id===3?never:Promise.resolve({id})});await f.client.join('room');
  const pending=f.client.receive(snapshot({trackId:3,stateVersion:2})).catch(e=>e.name);
  await f.client.leave();assert.equal(await pending,'AbortError');assert.equal(f.playback.applying,0);
});

test('same-version snapshot can recover unexpected guest pause after suspension',async()=>{
  const f=fixture();await f.client.join('room');f.audio.pause();f.setNow(1002000);
  await f.client.receive(snapshot());assert.equal(f.audio.paused,false);assert.equal(f.audio.currentTime,12);
});

test('an unopened transport times out and reconnects rather than staying stuck',async()=>{
  const f=fixture();await f.client.join('room');assert.equal(f.sockets[0].readyState,0);
  await f.timers.tick();assert.equal(f.client.status,'reconnecting');assert.equal(f.client.roomId,'room');
  await f.timers.tick();assert.equal(f.sockets.length,2);
});

test('successful explicit host playback clears an earlier autoplay block',async()=>{
  const f=fixture({owner:true});f.audio.rejectPlay=true;await f.client.join('room');assert.equal(f.playback.blocked,true);
  f.audio.rejectPlay=false;await f.audio.play();await f.client.publish(true);
  assert.equal(f.playback.blocked,false);assert.equal(f.changes.at(-1).blocked,false);
});

test('a forwarded queue edit cannot overwrite a host queue changed since forwarding',async()=>{
  const f=fixture({owner:true});await f.client.join('room');f.sockets[0].open();
  await f.client.receive(snapshot({stateVersion:2,queueRevision:2}));
  await f.client.receive({type:'remote_command',expectedQueueRevision:1,queueTrackKeys:['srv:3'],trackId:3});
  assert.deepEqual(f.queue().map(t=>t.id),[1,2]);assert.equal(f.queue()[f.index()].id,1);
  assert.ok(f.notices.some(message=>message.includes('Очередь уже изменилась')));
});

test('guest corrects stale audio on repeated snapshots without loading the track again', async()=>{
  const f = fixture();
  await f.client.join('room');
  f.setNow(1001000);
  f.audio.currentTime = 10.74;
  await f.client.accept(snapshot());
  assert.equal(f.audio.currentTime,11);
  assert.equal(f.audio.loads,0);
  f.audio.currentTime = 10.94;
  await f.client.accept(snapshot());
  assert.equal(f.audio.currentTime,10.94);
  assert.equal(f.audio.playbackRate,1.02);
  await f.client.leave();
  assert.equal(f.audio.playbackRate,1);
});

test('paused position changes apply even for small seeks', async()=>{
  const f = fixture({initial:snapshot({playing:false})});
  await f.client.join('room');
  await f.client.accept(snapshot({playing:false,stateVersion:2,positionSeconds:10.08}));
  assert.equal(f.audio.currentTime,10.08);
  assert.equal(f.audio.paused,true);
  assert.equal(f.audio.playbackRate,1);
});

test('guest accounts for time spent waiting for play()', async()=>{
  const f = fixture();
  f.audio.play = async()=>{ f.setNow(1000250); f.audio.paused=false; };
  await f.client.join('room');
  assert.equal(f.audio.currentTime,10.25);
});

test('guest may edit only the queue and preserve the paused host position', async()=>{
  const initial=snapshot({playing:false,controlPlaylistHostOnly:false,controlPauseHostOnly:true,controlSkipHostOnly:true});
  const f=fixture({owner:true,initial});
  await f.client.join('room');
  f.audio.currentTime=23;
  await f.client.receive({type:'remote_command',expectedQueueRevision:1,queueTrackKeys:['srv:1','srv:2','srv:3']});
  assert.deepEqual(f.queue().map(item=>item.id),[1,2,3]);
  assert.equal(f.index(),0);
  assert.equal(f.audio.paused,true);
  assert.equal(f.audio.currentTime,23);
  assert.equal(f.audio.loads,0);
});

test('first guest addition to an empty room selects a paused track',async()=>{
  const f=fixture({owner:true,initial:snapshot({trackId:null,trackKey:null,queueTrackIds:[],queueTrackKeys:[],playing:false})});
  await f.client.join('room');
  await f.client.receive({type:'remote_command',expectedQueueRevision:1,queueTrackKeys:['srv:2','srv:3']});
  assert.deepEqual(f.queue().map(item=>item.id),[2,3]);
  assert.equal(f.audio.paused,true);
  assert.equal(f.audio.currentTime,0);
});
