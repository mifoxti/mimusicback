/** Bounded, short-lived response cache. Authentication is part of every key. */
export class RequestCache {
  constructor({limit=64,now=Date.now}={}){this.limit=limit;this.now=now;this.entries=new Map();}
  key(token,path){return JSON.stringify([token,path]);}
  get(token,path){const key=this.key(token,path),item=this.entries.get(key);if(!item)return undefined;if(item.until<=this.now()){this.entries.delete(key);return undefined;}this.entries.delete(key);this.entries.set(key,item);return structuredClone(item.value);}
  set(token,path,value,ttl){if(ttl<=0)return;const key=this.key(token,path);this.entries.delete(key);this.entries.set(key,{value:structuredClone(value),until:this.now()+ttl});while(this.entries.size>this.limit)this.entries.delete(this.entries.keys().next().value);}
  clear(){this.entries.clear();}
}
