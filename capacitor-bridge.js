/* Capacitor bridge for AI Handover Box.
   Makes downloads, sharing, copy/paste, links and the back button work inside the installed app,
   and runs the in-app updater (Settings > General > App updates). Does nothing in a normal browser
   except show the update card as "available in the installed app". */
(function(){
'use strict';
var C = window.Capacitor;
var native = !!(C && C.isNativePlatform && C.isNativePlatform());
var CFG = window.APP_CONFIG || { version:'0.0.0', updateUrl:'' };
var cache = {};
function plugin(name){
  if(cache[name]) return cache[name];
  var p = C && C.Plugins && C.Plugins[name];
  if(!p && C && C.registerPlugin){ try{ p = C.registerPlugin(name); }catch(e){} }
  return (cache[name] = p);
}
function $(id){ return document.getElementById(id); }
function toast(msg, onTap){
  try{
    var t = document.createElement('div');
    t.textContent = msg;
    t.style.cssText = 'position:fixed;left:10px;right:10px;bottom:calc(60px + env(safe-area-inset-bottom));z-index:99999;background:#1e2830;color:#e7edf0;border:1px solid #4caf7d;border-radius:10px;padding:10px 12px;font:600 13px/1.3 sans-serif;text-align:center;box-shadow:0 4px 18px rgba(0,0,0,.5)';
    if(onTap) t.addEventListener('click', function(){ t.remove(); onTap(); });
    document.body.appendChild(t); setTimeout(function(){ t.remove(); }, 6000);
  }catch(e){}
}

/* ---------- 1. Native helpers (only inside the installed app) ---------- */
if(native){
  var blobs = {}, blobKeys = [];
  var _cou = URL.createObjectURL.bind(URL);
  URL.createObjectURL = function(o){          // the app revokes blob URLs right after click(): remember the blob first
    var u = _cou(o);
    if(o instanceof Blob){ blobs[u] = o; blobKeys.push(u); if(blobKeys.length > 20) delete blobs[blobKeys.shift()]; }
    return u;
  };
  var toB64 = function(blob){ return new Promise(function(res, rej){
    var r = new FileReader(); r.onload = function(){ res(String(r.result).split(',')[1] || ''); }; r.onerror = rej; r.readAsDataURL(blob); }); };
  var safeName = function(n){ return String(n || 'file').replace(/[\\\/:*?"<>|]+/g, '_').slice(0, 120) || 'file'; };
  var writeCache = function(blob, name){
    return toB64(blob).then(function(b64){
      return plugin('Filesystem').writeFile({ path:'exports/' + Date.now() + '_' + safeName(name), data:b64, directory:'CACHE', recursive:true });
    }).then(function(r){ return r.uri; });
  };
  var isCancel = function(e){ return /cancel/i.test(String((e && (e.message || e.errorMessage)) || e)); };
  var abort = function(){ try{ return new DOMException('Share canceled', 'AbortError'); }catch(e){ var x = new Error('Share canceled'); x.name = 'AbortError'; return x; } };

  // a) downloads: <a download href="blob:..."> -> share sheet (Save to Drive / Files / WhatsApp ...)
  var _click = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function(){
    var a = this, href = a.href || '';
    if(a.hasAttribute('download') && /^(blob:|data:)/.test(href)){
      var name = a.getAttribute('download') || 'file';
      var get = blobs[href] ? Promise.resolve(blobs[href]) : fetch(href).then(function(r){ return r.blob(); });
      var isApk = /\.apk$/i.test(name);
      get.then(function(b){ return writeCache(b, name); })
         .then(function(uri){
           var share = function(){ return plugin('Share').share({ title:name, files:[uri], dialogTitle:'Save or send ' + name }); };
           if(!isApk) return share();
           return plugin('ApkInstall').install({ uri:uri }).catch(function(e){      // opens the Android installer; old APKs without it fall back to the share sheet
             if(/permission/i.test(String((e && e.message) || e))){ toast('Allow installs from this app in the settings that just opened, then download again.'); return; }
             return share();
           });
         })
         .catch(function(e){ if(!isCancel(e)) toast('Could not save file: ' + (e && e.message || e)); });
      return;
    }
    return _click.apply(a, arguments);
  };

  // b) navigator.share / canShare
  navigator.canShare = function(d){ return !!d && (d.files ? d.files.length > 0 : !!(d.text || d.url || d.title)); };
  navigator.share = function(d){
    d = d || {};
    var files = d.files || [];
    return Promise.all(files.map(function(f){ return writeCache(f, f.name); })).then(function(uris){
      var o = { title:d.title || undefined, text:d.text || undefined, url:d.url || undefined, dialogTitle:d.title || 'Share' };
      if(uris.length) o.files = uris;
      return plugin('Share').share(o);
    }).then(function(){}, function(e){ throw isCancel(e) ? abort() : e; });
  };

  // c) clipboard
  try{
    Object.defineProperty(navigator, 'clipboard', { configurable:true, value:{
      writeText: function(t){ return plugin('Clipboard').write({ string:String(t) }); },
      readText: function(){ return plugin('Clipboard').read().then(function(r){ return (r && r.value) || ''; }); }
    }});
  }catch(e){}

  // d) web links open in an in-app overlay (Chrome Custom Tab), never replace the app
  var isExt = function(u){ return /^https?:\/\//i.test(u || '') && !/^https?:\/\/localhost([:\/]|$)/i.test(u); };
  document.addEventListener('click', function(e){
    var a = e.target && e.target.closest && e.target.closest('a[href]');
    if(a && isExt(a.href) && !a.hasAttribute('download')){ e.preventDefault(); plugin('Browser').open({ url:a.href }); }
  }, true);
  window.open = function(u){ if(isExt(u)) plugin('Browser').open({ url:u }); return null; };

  // e) Android back button: close dialog > leave Settings > minimise
  try{
    plugin('App').addListener('backButton', function(){
      var ds = document.querySelectorAll('dialog[open]');
      if(ds.length){ try{ ds[ds.length - 1].close(); }catch(e){} return; }
      if(window.appBack && window.appBack()) return;
      var st = $('settingsScreen');
      if(st && !st.classList.contains('hidden') && $('settingsBackBtn')){ $('settingsBackBtn').click(); return; }
      plugin('App').minimizeApp();
    });
  }catch(e){}

  // e2) open another installed app by package name (AI apps); resolves false if not installed
  window.nativeOpenApp = function(pkg){
    var L = plugin('AppLauncher');
    return L.canOpenUrl({ url:pkg }).then(function(r){
      if(r && r.value) return L.openUrl({ url:pkg }).then(function(){ return true; });
      return false;
    }).catch(function(){ return false; });
  };
  // e3) status bar follows the app theme
  window.nativeTheme = function(color, dark){
    try{ var S = plugin('StatusBar'); S.setBackgroundColor({ color:color }); S.setStyle({ style: dark ? 'DARK' : 'LIGHT' }); }catch(e){}
  };

  // f) tell the updater this version started fine, then delete old downloaded versions
  try{
    var U0 = plugin('CapacitorUpdater');
    U0.notifyAppReady().then(function(){
      return Promise.all([U0.list(), U0.current()]).then(function(r){
        var cur = r[1] && r[1].bundle && r[1].bundle.id;
        ((r[0] && r[0].bundles) || []).forEach(function(b){ if(b.id !== cur && b.id !== 'builtin') U0.delete({ id:b.id }).catch(function(){}); });
      });
    }).catch(function(){});
  }catch(e){}
}

/* ---------- 2. In-app updater ---------- */
function vnum(v){ return String(v || '0').replace(/^v/i, '').split('.').map(function(x){ return parseInt(x, 10) || 0; }); }
function newer(a, b){ var x = vnum(a), y = vnum(b); for(var i = 0; i < 4; i++){ if((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) > (y[i] || 0); } return false; }
var LSK = 'tankcalc_update_url', LSA = 'tankcalc_update_auto';
function getUrl(){ var u = ''; try{ u = localStorage.getItem(LSK) || ''; }catch(e){} u = (u || CFG.updateUrl || '').trim(); return /YOUR-USER/.test(u) ? '' : u; }
function getJson(url){
  var H = native && plugin('CapacitorHttp');
  if(H && H.get) return H.get({ url:url, headers:{ 'Cache-Control':'no-cache' } }).then(function(r){
    if(r.status >= 400) throw new Error('Server answered ' + r.status);
    return typeof r.data === 'string' ? JSON.parse(r.data) : r.data; });
  return fetch(url, { cache:'no-store' }).then(function(r){ if(!r.ok) throw new Error('Server answered ' + r.status); return r.json(); });
}
var latest = null, busy = false;
function ui(){
  var msg = $('updMsg'), chk = $('updCheckBtn'), ins = $('updInstallBtn'), bar = $('updBar'), wrap = $('updBarWrap');
  return {
    say: function(t){ if(msg) msg.textContent = t; },
    busy: function(b){ busy = b; if(chk) chk.disabled = b; if(ins) ins.disabled = b; },
    showInstall: function(s){ if(ins) ins.classList.toggle('hidden', !s); },
    prog: function(p){ if(wrap) wrap.classList.toggle('hidden', p == null); if(bar && p != null) bar.style.width = Math.max(0, Math.min(100, p)) + '%'; }
  };
}
function check(silent){
  var u = ui();
  if(busy) return Promise.resolve();
  var url = getUrl();
  if(!url){ if(!silent) u.say('No update link yet. Open "Update link (advanced)" below and paste the link to version.json.'); return Promise.resolve(); }
  if(!silent){ u.busy(true); u.showInstall(false); u.say('Checking…'); }
  return getJson(url).then(function(j){
    if(!j || !j.version || !j.url) throw new Error('version.json is missing "version" or "url".');
    latest = j;
    if(newer(j.version, CFG.version)){
      u.showInstall(true);
      u.say('New version ' + j.version + ' is available' + (j.notes ? ': ' + j.notes : '.') + ' Your data is kept.');
      if(silent) toast('Update ' + j.version + ' available. Tap to open Settings.', function(){
        try{ if(window.appGoSettings) window.appGoSettings(); setTimeout(function(){ var c = $('updCard'); if(c) c.scrollIntoView({ block:'center' }); }, 300); }catch(e){} });
    }else if(!silent){ u.say('You have the latest version (' + CFG.version + ').'); }
  }).catch(function(e){ if(!silent) u.say('Could not check: ' + (e && e.message || e) + '. Check your internet connection.'); })
    .then(function(){ u.busy(false); });
}
function install(){
  var u = ui();
  if(!latest || busy) return;
  if(!native){ u.say('Updating works in the installed app only.'); return; }
  var U = plugin('CapacitorUpdater'), h = null;
  u.busy(true); u.prog(0); u.say('Downloading ' + latest.version + '…');
  var ready = U.addListener ? U.addListener('download', function(e){ u.prog(e && e.percent); }) : Promise.resolve(null);
  Promise.resolve(ready).then(function(x){ h = x; return U.download({ url:latest.url, version:String(latest.version) }); })
    .then(function(b){ u.prog(100); u.say('Installing… the app will restart in a moment.'); return new Promise(function(r){ setTimeout(r, 600); }).then(function(){ return U.set({ id:b.id }); }); })
    .catch(function(e){ u.prog(null); u.busy(false); u.say('Update failed: ' + (e && e.message || e) + '. Nothing was changed, try again.'); })
    .then(function(){ if(h && h.remove) h.remove(); });
}
function initUi(){
  var v = $('updVer'); if(!v) return;
  v.textContent = 'Installed version: ' + CFG.version + (native ? '' : ' (updates work in the installed app)');
  var url = $('updUrl'), auto = $('updAuto');
  if(url){ url.value = getUrl(); url.addEventListener('change', function(){ try{ localStorage.setItem(LSK, url.value.trim()); }catch(e){} ui().say('Update link saved. Tap Check for updates.'); }); }
  if(auto){ var on = true; try{ on = localStorage.getItem(LSA) !== '0'; }catch(e){} auto.checked = on;
    auto.addEventListener('change', function(){ try{ localStorage.setItem(LSA, auto.checked ? '1' : '0'); }catch(e){} }); }
  $('updCheckBtn').addEventListener('click', function(){ check(false); });
  $('updInstallBtn').addEventListener('click', install);
  if(native && (!auto || auto.checked)) setTimeout(function(){ check(true); }, 4000);
}
if(document.readyState === 'loading') document.addEventListener('DOMContentLoaded', initUi); else initUi();
})();
