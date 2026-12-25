(function(){
var RID = "5b9d5f6376ece1bd";
var init = {} || {};
var store = {};
for (var k0 in init) { if (Object.prototype.hasOwnProperty.call(init,k0)) { var v0 = init[k0]; store[k0] = (v0 === null || v0 === undefined) ? "" : String(v0); } }
var seq = 0, waiters = {}, timer = 0, pendingSet = {}, pendingDel = {};
function has(o,k){ return Object.prototype.hasOwnProperty.call(o,k); }
function cloneStore(){ var o = {}; for (var k in store) { if (has(store,k)) o[k] = store[k]; } return o; }
function errResult(res, def){ if (res && res.success === false) return res; return { success: false, msg: def || "请求失败", error: (res && res.error) ? res.error : "" }; }
function post(msg){
  try { if (window.parent && window.parent !== window) { window.parent.postMessage(JSON.stringify(msg), "*"); return true; } } catch(e) {}
  return false;
}
function flush(){
  timer = 0;
  var sets = {}, dels = {}, any = false, k;
  for (k in pendingSet) { if (has(pendingSet,k)) { sets[k] = pendingSet[k]; any = true; } }
  for (k in pendingDel) { if (has(pendingDel,k)) { dels[k] = 1; any = true; } }
  pendingSet = {}; pendingDel = {};
  if (!any) return;
  post({ __zchat_miniapp: 1, rid: RID, type: "shared_patch", set: sets, del: dels });
}
function soon(){
  if (timer) { try { clearTimeout(timer); } catch(e) {} }
  timer = setTimeout(flush, 80);
}
function replaceStore(res){
  if (res && res.data && typeof res.data === "object") {
    var ns = {};
    for (var k in res.data) { if (has(res.data,k)) { var v = res.data[k]; ns[k] = (v === null || v === undefined) ? "" : String(v); } }
    store = ns;
  }
}
function send(type, extra, cb){
  var id = "zc_" + (++seq) + "_" + (new Date()).getTime();
  if (typeof cb === "function") waiters[id] = cb;
  var msg = { __zchat_miniapp: 1, rid: RID, type: type, reqId: id };
  if (extra) { for (var k in extra) { if (has(extra,k)) msg[k] = extra[k]; } }
  if (!post(msg)) {
    if (typeof cb === "function") { delete waiters[id]; cb({ allowed: false, error: "no_parent" }); }
  }
}
function onMsg(ev){
  var d = ev && ev.data;
  if (!d || typeof d !== "string") return;
  var m; try { m = JSON.parse(d); } catch(e) { return; }
  if (!m || m.__zchat_miniapp_res !== 1 || !m.reqId) return;
  var cb = waiters[m.reqId];
  if (!cb) return;
  delete waiters[m.reqId];
  try { cb(m.result || { allowed: false }); } catch(e) {}
}
if (window.addEventListener) window.addEventListener("message", onMsg, false);
else if (window.attachEvent) window.attachEvent("onmessage", onMsg);

/* 小程序共享存储：所有用户读写同一份数据 */
function normVal(v){ if (v === undefined || v === null) return ""; if (typeof v !== "string") { try { return JSON.stringify(v); } catch(e) { return String(v); } } return v; }
var storage = {};
storage.getItem = function(k){ k = String(k); return has(store,k) ? store[k] : null; };
storage.setItem = function(k,v){ k = String(k); v = normVal(v); store[k] = v; pendingSet[k] = v; delete pendingDel[k]; soon(); };
storage.removeItem = function(k){ k = String(k); if (has(store,k)) delete store[k]; pendingDel[k] = 1; delete pendingSet[k]; soon(); };
storage.key = function(i){ var ks = []; for (var k in store) { if (has(store,k)) ks.push(k); } i = parseInt(i,10); return (i >= 0 && i < ks.length) ? ks[i] : null; };
try { Object.defineProperty(storage, "length", { get: function(){ var n = 0; for (var k in store) { if (has(store,k)) n++; } return n; } }); } catch(e) { storage.length = 0; }
storage.all = function(){ return cloneStore(); };
storage.reload = function(cb){
  send("shared_get", null, function(res){
    var ok = !!(res && res.success);
    if (ok) replaceStore(res);
    if (typeof cb === "function") cb(ok ? { success: true, data: cloneStore() } : errResult(res));
  });
};
storage.get = function(key, cb){
  key = String(key);
  storage.reload(function(res){
    if (typeof cb !== "function") return;
    if (res && res.success) cb({ success: true, value: has(store,key) ? store[key] : null });
    else cb(res);
  });
};
storage.set = function(key, value, cb){
  key = String(key); value = normVal(value);
  store[key] = value; delete pendingSet[key]; delete pendingDel[key];
  send("shared_set", { key: key, value: value }, function(res){
    var ok = !!(res && res.success);
    if (ok) replaceStore(res);
    if (typeof cb === "function") cb(ok ? { success: true, data: cloneStore() } : errResult(res));
  });
};
storage.remove = function(key, cb){
  key = String(key);
  if (has(store,key)) delete store[key];
  delete pendingSet[key]; delete pendingDel[key];
  send("shared_remove", { key: key }, function(res){
    var ok = !!(res && res.success);
    if (ok) replaceStore(res);
    if (typeof cb === "function") cb(ok ? { success: true, data: cloneStore() } : errResult(res));
  });
};

function getUserInfo(opts, cb){
  if (typeof opts === "function") { cb = opts; opts = null; }
  if (typeof cb === "function") { send("getUserInfo", null, cb); return; }
  if (typeof Promise === "function") {
    return new Promise(function(resolve){ send("getUserInfo", null, function(r){ resolve(r); }); });
  }
  send("getUserInfo", null, function(){});
}
var api = { storage: storage, getUserInfo: getUserInfo };
try { window.zchat = api; } catch(e) {}
})();