// The Cloudflare Worker "show-my-music-lastfm", which looks up Last.fm songs so the API key never ships in the mod.
// This is a copy of the deployed code: change it here and on Cloudflare together.
// Worker settings it needs: a secret LASTFM_API_KEY, and optionally two rate limit bindings, CLIENT_LIMITER (per
// player) and UPSTREAM_LIMITER (all Last.fm calls together). Without the bindings it runs with no limits.
const JSON_HEADERS = {'content-type':'application/json; charset=utf-8','cache-control':'no-store','x-content-type-options':'nosniff'};
const pending = new Map();
function reply(body,status=200,headers={}) { return new Response(JSON.stringify(body),{status,headers:{...JSON_HEADERS,...headers}}); }
function clean(value,max=256) { return typeof value==='string'?value.replace(/[\u0000-\u001f\u007f§]/g,' ').trim().slice(0,max):''; }
export function normalize(data) {
  const rows=data?.recenttracks?.track;
  const track=Array.isArray(rows)?rows[0]:rows;
  if (!track || String(track['@attr']?.nowplaying)!=='true') return {active:false};
  const images=Array.isArray(track.image)?track.image:[];
  const artwork=[...images].reverse().map(i=>i?.['#text']).find(i=>typeof i==='string'&&i.length>0)||'';
  return {active:true,title:clean(track.name),artist:clean(typeof track.artist==='object'?track.artist?.['#text']:track.artist),artwork:clean(artwork,2048),service:'Last.fm',progress:-1,duration:0};
}
async function readLimited(response) {
  if (!response.body) throw Error('Empty response');
  const reader=response.body.getReader();const chunks=[];let size=0;
  try { for(;;) { const {value,done}=await reader.read();if(done)break;size+=value.length;if(size>262144)throw Error('Oversized response');chunks.push(value); } }
  finally { await reader.cancel().catch(()=>{}); }
  const joined=new Uint8Array(size);let offset=0;for(const chunk of chunks){joined.set(chunk,offset);offset+=chunk.length;}
  return JSON.parse(new TextDecoder().decode(joined));
}
// Song length in ms from track.getInfo, cached per track for 30 days. 0 when Last.fm doesn't know it.
// Never throws: a missing duration must not break the now-playing lookup.
async function duration(origin,artist,title,env,ctx,fetchUpstream,cache) {
  if(!artist||!title)return 0;
  const key=new Request(origin+'/v1/duration/'+encodeURIComponent(artist.toLowerCase())+'/'+encodeURIComponent(title.toLowerCase()));
  try {
    const hit=cache&&await cache.match(key);
    if(hit)return (await hit.json()).duration;
    if(env.UPSTREAM_LIMITER && !(await env.UPSTREAM_LIMITER.limit({key:'lastfm'})).success)return 0;
    const upstream=new URL('https://ws.audioscrobbler.com/2.0/');
    upstream.search=new URLSearchParams({method:'track.getInfo',artist,track:title,autocorrect:'1',format:'json',api_key:env.LASTFM_API_KEY});
    const response=await fetchUpstream(upstream,{headers:{'user-agent':'ShowMyMusicGateway/1.0'},signal:AbortSignal.timeout(5000),redirect:'manual'});
    if(!response.ok)return 0;
    const data=await readLimited(response);
    // Error 6 = unknown track: cache the 0 too. Other errors are transient, so don't cache them.
    if(data.error&&Number(data.error)!==6)return 0;
    const ms=Math.max(0,Math.min(86400000,Math.floor(Number(data.track?.duration))||0));
    if(cache)ctx.waitUntil(cache.put(key,reply({duration:ms},200,{'cache-control':'public,max-age=2592000'})));
    return ms;
  } catch { return 0; }
}
export async function handle(request,env,ctx,fetchUpstream=fetch,cache=globalThis.caches?.default) {
  const url=new URL(request.url);
  if(request.method!=='GET') return reply({error:'Only GET is supported.'},405,{allow:'GET'});
  if(url.pathname==='/health') return reply({service:'Show My Music Last.fm gateway',configured:/^[a-f0-9]{32}$/i.test(env.LASTFM_API_KEY||'')});
  const match=/^\/v1\/lastfm\/([A-Za-z0-9_-]{1,100})$/.exec(url.pathname);
  if(!match || url.search) return reply({error:'Use /v1/lastfm/USERNAME.'},400);
  if(!/^[a-f0-9]{32}$/i.test(env.LASTFM_API_KEY||''))return reply({error:'Music service is not configured.'},503);
  const username=match[1].toLowerCase();
  if(env.CLIENT_LIMITER && !(await env.CLIENT_LIMITER.limit({key:request.headers.get('CF-Connecting-IP')||'local'})).success)
    return reply({error:'Too many requests. Try again shortly.'},429,{'retry-after':'30'});
  const cacheKey=new Request(url.origin+'/v1/lastfm/'+username);
  const hit=cache && await cache.match(cacheKey);
  if(hit)return hit;
  // Collapse simultaneous requests for one profile within this Worker instance.
  if(pending.has(username))return (await pending.get(username)).clone();
  if(env.UPSTREAM_LIMITER && !(await env.UPSTREAM_LIMITER.limit({key:'lastfm'})).success)
    return reply({error:'Music service is busy. Try again shortly.'},503,{'retry-after':'10'});
  if(pending.size>=30)return reply({error:'Music service is busy.'},503,{'retry-after':'10'});
  const task=(async()=>{
    try {
      const upstream=new URL('https://ws.audioscrobbler.com/2.0/');
      upstream.search=new URLSearchParams({method:'user.getrecenttracks',user:username,limit:'1',format:'json',api_key:env.LASTFM_API_KEY});
      const response=await fetchUpstream(upstream,{headers:{'user-agent':'ShowMyMusicGateway/1.0'},signal:AbortSignal.timeout(10000),redirect:'manual'});
      if(!response.ok)return reply({error:'Last.fm is temporarily unavailable.'},503,{'retry-after':'30'});
      const data=await readLimited(response);
      if(data.error){
        if(Number(data.error)===6)return reply({error:'Last.fm profile was not found.'},404);
        if(Number(data.error)===17)return reply({error:'This Last.fm profile is private.'},403);
        return reply({error:'Last.fm is temporarily unavailable.'},503,{'retry-after':'30'});
      }
      if(!data.recenttracks)return reply({error:'Last.fm returned an unexpected response.'},502);
      const body=normalize(data);
      if(body.active)body.duration=await duration(url.origin,body.artist,body.title,env,ctx,fetchUpstream,cache);
      const result=reply(body,200,{'cache-control':'public,max-age=10'});
      if(cache)ctx.waitUntil(cache.put(cacheKey,result.clone()));
      return result;
    }catch { return reply({error:'Last.fm lookup timed out or failed.'},503,{'retry-after':'30'}); }
    // Never return upstream error text or URLs: those can contain the API key.
  })();
  pending.set(username,task);
  try{return (await task).clone();}finally{pending.delete(username);}
}
export default {fetch:handle};
