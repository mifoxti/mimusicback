import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';

const code=await readFile(new URL('../../src/main/resources/static/request-cache.js',import.meta.url),'utf8');
const {RequestCache}=await import(`data:text/javascript;base64,${Buffer.from(code).toString('base64')}`);

test('separates accounts, anonymous requests, paths and query strings',()=>{
  const cache=new RequestCache({now:()=>1000});
  cache.set('account-a','/me/playlists',[{id:1}],5000);
  cache.set('account-b','/me/playlists',[{id:2}],5000);
  cache.set('','/me/playlists',[],5000);
  cache.set('account-a','/tracks?limit=40',[40],5000);
  cache.set('account-a','/tracks?limit=60',[60],5000);
  assert.deepEqual(cache.get('account-a','/me/playlists'),[{id:1}]);
  assert.deepEqual(cache.get('account-b','/me/playlists'),[{id:2}]);
  assert.deepEqual(cache.get('','/me/playlists'),[]);
  assert.deepEqual(cache.get('account-a','/tracks?limit=40'),[40]);
  assert.deepEqual(cache.get('account-a','/tracks?limit=60'),[60]);
  assert.equal(cache.get('account-c','/me/playlists'),undefined);
  // Delimiters inside a token/path cannot create a composite-key collision.
  cache.set('a,b','c','left',5000);cache.set('a','b,c','right',5000);
  assert.equal(cache.get('a,b','c'),'left');assert.equal(cache.get('a','b,c'),'right');
});

test('expires at the TTL boundary and reads do not extend freshness',()=>{
  let now=1000;const cache=new RequestCache({now:()=>now});
  cache.set('a','/tracks',[1],100);
  now=1099;assert.deepEqual(cache.get('a','/tracks'),[1]);
  now=1100;assert.equal(cache.get('a','/tracks'),undefined);
  assert.equal(cache.entries.size,0);
  cache.set('a','/tracks',[2],0);cache.set('a','/other',[3],-1);
  assert.equal(cache.get('a','/tracks'),undefined);assert.equal(cache.get('a','/other'),undefined);
});

test('clones nested values on insertion and retrieval so UI mutations cannot poison responses',()=>{
  const cache=new RequestCache({now:()=>1000});const source={tracks:[{id:1,genres:['ambient']}],page:{cursor:7}};
  cache.set('a','/playlist',source,5000);
  source.tracks[0].genres.push('changed');source.page.cursor=9;
  const first=cache.get('a','/playlist');assert.deepEqual(first,{tracks:[{id:1,genres:['ambient']}],page:{cursor:7}});
  first.tracks[0].id=99;first.tracks.push({id:2});first.page.cursor=0;
  const second=cache.get('a','/playlist');assert.deepEqual(second,{tracks:[{id:1,genres:['ambient']}],page:{cursor:7}});
  assert.notEqual(first,second);assert.notEqual(first.tracks,second.tracks);
});

test('maintains a bounded least-recently-used cache and updates existing keys without consuming capacity',()=>{
  const cache=new RequestCache({limit:2,now:()=>1000});
  cache.set('a','/one',[1],5000);cache.set('a','/two',[2],5000);
  assert.deepEqual(cache.get('a','/one'),[1]);
  cache.set('a','/three',[3],5000);
  assert.equal(cache.get('a','/two'),undefined);assert.equal(cache.entries.size,2);
  cache.set('a','/one',[11],5000);assert.equal(cache.entries.size,2);
  cache.set('a','/four',[4],5000);
  assert.equal(cache.get('a','/three'),undefined);assert.deepEqual(cache.get('a','/one'),[11]);
  for(let i=0;i<100;i++)cache.set(`user-${i}`,`/tracks?id=${i}`,{id:i},5000);
  assert.equal(cache.entries.size,2);assert.equal(cache.get('user-97','/tracks?id=97'),undefined);assert.deepEqual(cache.get('user-99','/tracks?id=99'),{id:99});
});

test('overwriting refreshes only that entry and clear invalidates all accounts',()=>{
  let now=1000;const cache=new RequestCache({now:()=>now});
  cache.set('a','/me',null,100);cache.set('b','/me',false,100);
  assert.equal(cache.get('a','/me'),null);assert.equal(cache.get('b','/me'),false);
  now=1050;cache.set('a','/me',{id:1},100);
  now=1100;assert.deepEqual(cache.get('a','/me'),{id:1});assert.equal(cache.get('b','/me'),undefined);
  cache.clear();assert.equal(cache.entries.size,0);assert.equal(cache.get('a','/me'),undefined);
});
