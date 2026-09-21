// Local, disposable browser QA fixture. Never deployed with Ktor resources.
// Run: node tools/web-preview.mjs (binds only to loopback; no real database).
import http from 'node:http';
import {readFile} from 'node:fs/promises';
const root = new URL('../src/main/resources/static/', import.meta.url);
const tracks = ['Тихий город','После дождя','Теплее, чем вчера','Линии света','Среди огней','Остаться собой'].map((title,i)=>({id:i+1,title,artist:['Луна & море','Анна Лис','Мягкий свет'][i%3],duration:90}));
const liked = new Set([2]);
const playlists = [{id:10,title:'Неспешное утро',isPublic:true,ownerUserId:1,ownerNickname:'Тестовый слушатель',trackIds:[1,2,3]},{id:11,title:'Город засыпает',isPublic:true,ownerUserId:1,ownerNickname:'Тестовый слушатель',trackIds:[4,5]}];
const colors=['#9e7795','#516e75','#b18875','#677599','#91576d','#829173'];
const wav = Buffer.alloc(44+8000*2*90);
wav.write('RIFF');wav.writeUInt32LE(wav.length-8,4);wav.write('WAVEfmt ',8);wav.writeUInt32LE(16,16);wav.writeUInt16LE(1,20);wav.writeUInt16LE(1,22);wav.writeUInt32LE(8000,24);wav.writeUInt32LE(16000,28);wav.writeUInt16LE(2,32);wav.writeUInt16LE(16,34);wav.write('data',36);wav.writeUInt32LE(wav.length-44,40);
http.createServer(async(req,res)=>{
  const url=new URL(req.url,'http://127.0.0.1');const path=url.pathname;
  const send=(value,status=200,type='application/json')=>{res.writeHead(status,{'Content-Type':type,'Cache-Control':'no-store'});res.end(type==='application/json'?JSON.stringify(value):value);};
  const body=async()=>{let raw='';for await(const part of req)raw+=part;return raw?JSON.parse(raw):{};};
  const list=()=>playlists.map(p=>({...p,trackCount:p.trackIds.length}));
  try{
    if(path==='/admin/'||path==='/admin')return send(await readFile(new URL('../admin/index.html',root)),200,'text/html; charset=utf-8');
    if(path==='/admin/api/login')return send({key:'disposable-admin-test-key',token:'disposable-admin-test-key'});
    if(path.startsWith('/admin/api/'))return send(path.includes('/tracks')?tracks.map(t=>({...t,uploaderUserId:1,uploaderNickname:'Тестовый слушатель'})):[]);
    if(path==='/'||path.startsWith('/web/')){const file=path==='/'?'index.html':path.slice(5)||'index.html';if(!['index.html','app.js','styles.css','mark.svg'].includes(file))return send({},404);const types={html:'text/html; charset=utf-8',js:'text/javascript',css:'text/css',svg:'image/svg+xml'};return send(await readFile(new URL(file,root)),200,types[file.split('.').pop()]);}
    if(path==='/login'||path==='/register'){const data=await body();return data.password==='wrong'?send({},401):send({id:1,nickname:'Тестовый слушатель',token:'disposable-local-test-token'});}
    if(path==='/tracks'||path==='/me/tracks')return send(tracks);
    if(path==='/logout')return send(null,204);
    if(path==='/search'){const q=url.searchParams.get('q')||'';if(q==='error')return send({},500);if(q==='slow')return setTimeout(()=>send([tracks[0]]),1000);return send(tracks.filter(t=>(t.title+' '+t.artist).toLowerCase().includes(q.toLowerCase())));}
    if(path==='/users/1/loved')return send(tracks.filter(t=>liked.has(t.id)));
    if(path==='/me/listen-events')return send({});
    if(path==='/playlists/public'||path==='/me/playlists')return send(list());
    if(path==='/playlists'&&req.method==='POST'){const data=await body();const p={id:playlists.length+10,...data,ownerUserId:1,ownerNickname:'Тестовый слушатель',trackIds:[]};playlists.push(p);return send(p);}
    const playlistRoute=path.match(/^\/playlists\/(\d+)(\/tracks)?$/);
    if(playlistRoute){const p=playlists.find(p=>p.id===Number(playlistRoute[1]));if(!p)return send({},404);if(req.method==='PUT'){const data=await body();Object.assign(p,data);return send(null);}return send({...p,tracks:p.trackIds.map(id=>({...tracks.find(t=>t.id===id),trackId:id}))});}
    const trackRoute=path.match(/^\/tracks\/(\d+)\/(cover|stream|like)$/);
    if(trackRoute){const id=Number(trackRoute[1]);const kind=trackRoute[2];if(kind==='like'){if(!req.headers.authorization)return send({},401);liked.has(id)?liked.delete(id):liked.add(id);return send({status:liked.has(id)});}if(kind==='cover')return send(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 300"><defs><linearGradient id="g" x2="1" y2="1"><stop stop-color="${colors[(id-1)%colors.length]}"/><stop offset="1" stop-color="#241e35"/></linearGradient></defs><rect width="300" height="300" fill="url(#g)"/><circle cx="180" cy="155" r="100" fill="none" stroke="#ffffff35" stroke-width="30"/><circle cx="135" cy="130" r="60" fill="none" stroke="#ffffff40" stroke-width="1"/><text x="24" y="260" fill="#fff9" font-family="sans-serif" font-size="16" letter-spacing="5">MIMUSIC / 0${id}</text></svg>`,200,'image/svg+xml');const range=req.headers.range?.match(/bytes=(\d+)-(\d*)/);if(range){const start=Number(range[1]);const end=Math.min(wav.length-1,range[2]?Number(range[2]):wav.length-1);res.writeHead(206,{'Content-Type':'audio/wav','Accept-Ranges':'bytes','Content-Range':`bytes ${start}-${end}/${wav.length}`,'Content-Length':end-start+1});return res.end(wav.subarray(start,end+1));}return send(wav,200,'audio/wav');}
    if(path==='/app/update/android')return send({downloadUrl:''});
    return send({},404);
  }catch{send({},500);}
}).listen(8766,'127.0.0.1',()=>console.log('Disposable web fixture: http://127.0.0.1:8766 (no database, silent test audio)'));
