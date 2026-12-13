// ==UserScript==
// @name         稍后看 · 复制与送总结
// @namespace    https://github.com/cui-2017/traveler-toolbox
// @version      1.0.0
// @description  读取 B 站稍后看全部视频，一键复制纯链接（逐行、按添加顺序）；勾选单条生成 video-summary 总结指令；自动记录已总结条目避免重复
// @author       cui-2017
// @match        https://www.bilibili.com/watchlater*
// @grant        GM_xmlhttpRequest
// @grant        GM_setClipboard
// @connect      api.bilibili.com
// @run-at       document-idle
// @noframes
// @updateURL    https://raw.githubusercontent.com/cui-2017/traveler-toolbox/main/scripts/bilibili-watchlater/bilibili-watchlater.user.js
// @downloadURL  https://raw.githubusercontent.com/cui-2017/traveler-toolbox/main/scripts/bilibili-watchlater/bilibili-watchlater.user.js
// @supportURL   https://github.com/cui-2017/traveler-toolbox/issues
// ==/UserScript==

(function () {
  'use strict';

  var CFG = {
    API_PRIMARY: 'https://api.bilibili.com/x/v2/history/toview/web',
    API_FALLBACK: 'https://api.bilibili.com/x/v2/history/toview',
    LS_KEY: 'wb_toview_summarized_v1',
    PROMPT_PREFIX: '用 video-summary 总结这条：'
  };

  var items = [];
  var summarized = loadSummarized();
  var selected = new Set();
  var busy = false;

  /* ---------------- 存储 ---------------- */

  function loadSummarized() {
    try {
      var raw = localStorage.getItem(CFG.LS_KEY);
      return raw ? (JSON.parse(raw) || {}) : {};
    } catch (e) {
      return {};
    }
  }

  function saveSummarized() {
    try {
      localStorage.setItem(CFG.LS_KEY, JSON.stringify(summarized));
    } catch (e) { /* 忽略配额异常 */ }
  }

  /* ---------------- 网络 ---------------- */

  function apiGet(url) {
    return new Promise(function (resolve, reject) {
      if (typeof GM_xmlhttpRequest === 'function') {
        GM_xmlhttpRequest({
          method: 'GET',
          url: url,
          timeout: 20000,
          headers: { 'Referer': 'https://www.bilibili.com/' },
          onload: function (r) {
            try { resolve(JSON.parse(r.responseText)); }
            catch (e) { reject(new Error('响应解析失败')); }
          },
          onerror: function () { reject(new Error('网络错误')); },
          ontimeout: function () { reject(new Error('请求超时')); }
        });
        return;
      }
      fetch(url, { credentials: 'include' })
        .then(function (r) { return r.json(); })
        .then(resolve)
        .catch(reject);
    });
  }

  /* ---------------- 工具 ---------------- */

  function fmtDur(sec) {
    if (!sec || sec < 0) return '';
    var h = Math.floor(sec / 3600);
    var m = Math.floor((sec % 3600) / 60);
    var s = sec % 60;
    var pad = function (n) { return n < 10 ? '0' + n : '' + n; };
    return h ? h + ':' + pad(m) + ':' + pad(s) : m + ':' + pad(s);
  }

  function progText(p, dur) {
    if (typeof p !== 'number') return '未开始';
    if (p === -1 || (dur > 0 && p >= dur)) return '已看完';
    if (p > 0 && dur > 0) return '看到 ' + Math.round(p / dur * 100) + '%';
    return '未开始';
  }

  function fmtDate(ts) {
    var d = new Date(ts);
    var pad = function (n) { return n < 10 ? '0' + n : '' + n; };
    return pad(d.getMonth() + 1) + '-' + pad(d.getDate());
  }

  function normalize(v, idx) {
    var bvid = v.bvid || '';
    var url = '';
    if (bvid) {
      url = 'https://www.bilibili.com/video/' + bvid;
    } else if (v.redirect_url) {
      url = /^https?:/.test(v.redirect_url) ? v.redirect_url : 'https:' + v.redirect_url;
    } else if (v.uri) {
      url = /^https?:/.test(v.uri) ? v.uri : 'https:' + v.uri;
    } else if (v.aid) {
      url = 'https://www.bilibili.com/video/av' + v.aid;
    }
    return {
      key: bvid || ('av' + (v.aid || idx)),
      title: v.title || '(无标题)',
      upper: (v.owner && v.owner.name) || '',
      duration: v.duration || 0,
      progress: typeof v.progress === 'number' ? v.progress : 0,
      url: url
    };
  }

  /* ---------------- 剪贴板 ---------------- */

  function copyText(text) {
    try {
      if (typeof GM_setClipboard === 'function') {
        GM_setClipboard(text, 'text');
        return true;
      }
    } catch (e) { /* 降级 */ }

    try {
      if (navigator.clipboard && window.isSecureContext) {
        navigator.clipboard.writeText(text);
        return true;
      }
    } catch (e) { /* 降级 */ }

    try {
      var ta = document.createElement('textarea');
      ta.value = text;
      ta.style.position = 'fixed';
      ta.style.opacity = '0';
      document.body.appendChild(ta);
      ta.select();
      var ok = document.execCommand('copy');
      document.body.removeChild(ta);
      return ok;
    } catch (e) {
      return false;
    }
  }

  /* ---------------- 样式 ---------------- */

  var CSS = [
    ':host{all:initial;}',
    '*{box-sizing:border-box;margin:0;padding:0;}',
    '.wrap{font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","Microsoft YaHei",sans-serif;font-size:13px;color:#18191c;}',

    '.fab{position:fixed;right:24px;bottom:24px;width:50px;height:50px;border-radius:50%;',
    'background:linear-gradient(135deg,#fb7299,#fc8fab);color:#fff;border:none;cursor:pointer;',
    'box-shadow:0 6px 20px rgba(251,114,153,.42);display:flex;align-items:center;justify-content:center;',
    'font-size:15px;font-weight:600;letter-spacing:1px;pointer-events:auto;transition:transform .16s ease,box-shadow .16s ease;z-index:10;}',
    '.fab:hover{transform:translateY(-2px) scale(1.04);box-shadow:0 10px 26px rgba(251,114,153,.52);}',
    '.fab .badge{position:absolute;top:-4px;right:-4px;min-width:20px;height:20px;padding:0 5px;border-radius:10px;',
    'background:#18191c;color:#fff;font-size:11px;font-weight:600;line-height:20px;text-align:center;}',

    '.panel{position:fixed;right:24px;bottom:88px;width:440px;max-width:calc(100vw - 48px);',
    'background:#fff;border:1px solid #e3e5e7;border-radius:14px;overflow:hidden;pointer-events:auto;',
    'box-shadow:0 12px 40px rgba(0,0,0,.16);display:flex;flex-direction:column;max-height:calc(100vh - 140px);z-index:9;}',
    '.panel[hidden]{display:none;}',

    '.hd{display:flex;align-items:center;gap:8px;padding:13px 14px;border-bottom:1px solid #f1f2f3;flex:0 0 auto;}',
    '.hd .ttl{font-size:14px;font-weight:600;}',
    '.hd .cnt{font-size:12px;color:#9499a0;}',
    '.hd .sp{flex:1;}',
    '.icon{width:26px;height:26px;border:none;background:#f4f5f7;color:#61666d;border-radius:7px;cursor:pointer;',
    'font-size:13px;line-height:1;display:flex;align-items:center;justify-content:center;transition:background .14s;}',
    '.icon:hover{background:#e9ebee;color:#18191c;}',

    '.bar{display:flex;gap:8px;padding:11px 14px 6px;flex:0 0 auto;}',
    '.btn{flex:1;height:34px;border:1px solid transparent;border-radius:8px;cursor:pointer;font-size:12.5px;',
    'font-weight:600;background:#f4f5f7;color:#18191c;transition:all .14s;font-family:inherit;}',
    '.btn:hover{background:#e9ebee;}',
    '.btn.primary{background:#fb7299;color:#fff;}',
    '.btn.primary:hover{background:#e75f86;}',
    '.btn:disabled{opacity:.45;cursor:not-allowed;}',

    '.tip{padding:2px 14px 9px;font-size:11px;color:#9499a0;flex:0 0 auto;}',

    '.list{overflow-y:auto;overscroll-behavior:contain;flex:1 1 auto;border-top:1px solid #f6f7f8;}',
    '.list::-webkit-scrollbar{width:8px;}',
    '.list::-webkit-scrollbar-thumb{background:#dcdfe3;border-radius:4px;}',
    '.list::-webkit-scrollbar-thumb:hover{background:#c9ced4;}',

    '.item{display:flex;gap:9px;align-items:flex-start;padding:9px 14px;border-bottom:1px solid #f6f7f8;transition:background .12s;}',
    '.item:hover{background:#fafbfc;}',
    '.item.done{opacity:.5;}',
    '.item input[type=checkbox]{margin-top:2px;width:14px;height:14px;accent-color:#fb7299;cursor:pointer;flex:0 0 auto;}',
    '.item .idx{flex:0 0 20px;font-size:11px;color:#c9ced4;font-variant-numeric:tabular-nums;padding-top:2px;text-align:right;}',
    '.item .bd{flex:1;min-width:0;}',
    '.item .t{font-size:13px;line-height:1.42;color:#18191c;display:-webkit-box;-webkit-line-clamp:2;',
    '-webkit-box-orient:vertical;overflow:hidden;word-break:break-word;}',
    '.item .m{font-size:11px;color:#9499a0;margin-top:3px;}',
    '.item .tag{display:inline-block;margin-top:4px;padding:1px 6px;border-radius:4px;background:#eef3ff;',
    'color:#3b6ef0;font-size:10px;font-weight:600;}',
    '.mini{flex:0 0 auto;height:26px;padding:0 9px;border-radius:6px;border:1px solid #fb7299;background:#fff;',
    'color:#fb7299;font-size:11.5px;font-weight:600;cursor:pointer;transition:all .14s;font-family:inherit;}',
    '.mini:hover{background:#fb7299;color:#fff;}',

    '.empty{padding:36px 20px;text-align:center;font-size:12.5px;color:#9499a0;line-height:1.7;}',

    '.toast{position:fixed;right:24px;bottom:88px;transform:translateY(calc(100% + 100px));',
    'background:#18191c;color:#fff;font-size:12.5px;padding:9px 14px;border-radius:8px;',
    'box-shadow:0 6px 22px rgba(0,0,0,.28);pointer-events:none;z-index:11;',
    'transition:opacity .2s ease, transform .2s ease;opacity:0;}',
    '.toast.show{opacity:1;transform:translateY(0);}'
  ].join('');

  /* ---------------- 骨架 ---------------- */

  var host = document.createElement('div');
  host.id = 'wb-toview-host';
  host.style.position = 'fixed';
  host.style.right = '0';
  host.style.bottom = '0';
  host.style.zIndex = '2147483000';
  host.style.pointerEvents = 'none';
  document.documentElement.appendChild(host);

  var root = host.attachShadow({ mode: 'open' });

  var style = document.createElement('style');
  style.textContent = CSS;
  root.appendChild(style);

  var wrap = document.createElement('div');
  wrap.className = 'wrap';
  wrap.innerHTML = [
    '<button class="fab" id="fab"><span>稍</span><span class="badge" id="badge">–</span></button>',
    '<div class="panel" id="panel" hidden>',
    '  <div class="hd">',
    '    <span class="ttl">稍后看</span>',
    '    <span class="cnt" id="cnt">读取中…</span>',
    '    <span class="sp"></span>',
    '    <button class="icon" id="reload" title="重新读取">⟳</button>',
    '    <button class="icon" id="shrink" title="收起">✕</button>',
    '  </div>',
    '  <div class="bar">',
    '    <button class="btn primary" id="copyAll">复制全部链接</button>',
    '    <button class="btn" id="copySel">复制选中 (0)</button>',
    '  </div>',
    '  <div class="tip" id="tip">纯链接 · 逐行 · 按添加顺序</div>',
    '  <div class="list" id="list"></div>',
    '</div>',
    '<div class="toast" id="toast"></div>'
  ].join('');
  root.appendChild(wrap);

  var $ = function (id) { return root.getElementById(id); };
  var fabEl = $('fab');
  var badgeEl = $('badge');
  var panelEl = $('panel');
  var cntEl = $('cnt');
  var tipEl = $('tip');
  var listEl = $('list');
  var toastEl = $('toast');
  var copyAllEl = $('copyAll');
  var copySelEl = $('copySel');

  /* ---------------- 交互 ---------------- */

  var toastTimer = null;
  function toast(msg) {
    toastEl.textContent = msg;
    toastEl.classList.add('show');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { toastEl.classList.remove('show'); }, 1900);
  }

  function setCount(text) {
    cntEl.textContent = text;
  }

  function updateSelBtn() {
    copySelEl.textContent = '复制选中 (' + selected.size + ')';
    copySelEl.disabled = selected.size === 0;
  }

  function renderList() {
    listEl.innerHTML = '';

    if (!items.length) {
      var em = document.createElement('div');
      em.className = 'empty';
      em.textContent = '没有读取到视频。稍后看可能是空的，或登录态已失效。';
      listEl.appendChild(em);
      return;
    }

    var frag = document.createDocumentFragment();

    items.forEach(function (it, i) {
      var row = document.createElement('div');
      row.className = 'item' + (summarized[it.key] ? ' done' : '');

      var cb = document.createElement('input');
      cb.type = 'checkbox';
      cb.checked = selected.has(it.key);
      cb.addEventListener('change', function () {
        if (cb.checked) selected.add(it.key);
        else selected.delete(it.key);
        updateSelBtn();
      });

      var idx = document.createElement('span');
      idx.className = 'idx';
      idx.textContent = String(i + 1);

      var bd = document.createElement('div');
      bd.className = 'bd';

      var t = document.createElement('div');
      t.className = 't';
      t.textContent = it.title;
      t.title = it.title;

      var m = document.createElement('div');
      m.className = 'm';
      m.textContent = [it.upper, fmtDur(it.duration), progText(it.progress, it.duration)]
        .filter(Boolean).join(' · ');

      bd.appendChild(t);
      bd.appendChild(m);

      if (summarized[it.key]) {
        var tag = document.createElement('span');
        tag.className = 'tag';
        tag.textContent = '已总结 ' + fmtDate(summarized[it.key]);
        bd.appendChild(tag);
      }

      var send = document.createElement('button');
      send.className = 'mini';
      send.textContent = '送总结';
      send.addEventListener('click', function () { sendOne(it); });

      row.appendChild(cb);
      row.appendChild(idx);
      row.appendChild(bd);
      row.appendChild(send);
      frag.appendChild(row);
    });

    listEl.appendChild(frag);
  }

  function sendOne(it) {
    if (!it.url) {
      toast('这条没有可用链接（可能是失效稿件）');
      return;
    }
    var ok = copyText(CFG.PROMPT_PREFIX + it.url);
    if (!ok) {
      toast('复制失败，请检查浏览器剪贴板权限');
      return;
    }
    summarized[it.key] = Date.now();
    saveSummarized();
    renderList();
    toast('已复制总结指令，去对话框粘贴即可');
  }

  function copyUrls(list) {
    var urls = list.map(function (x) { return x.url; }).filter(Boolean);
    if (!urls.length) {
      toast('没有可复制的链接');
      return;
    }
    var ok = copyText(urls.join('\n'));
    toast(ok ? ('已复制 ' + urls.length + ' 条链接') : '复制失败，请检查浏览器剪贴板权限');
  }

  /* ---------------- 数据加载 ---------------- */

  function load() {
    if (busy) return;
    busy = true;
    setCount('读取中…');
    copyAllEl.disabled = true;

    apiGet(CFG.API_PRIMARY)
      .then(function (res) {
        if (res && res.code === 0) return res;
        return apiGet(CFG.API_FALLBACK);
      })
      .then(function (res) {
        if (!res) throw new Error('无响应');

        if (res.code === -101) throw new Error('未登录：请先在本浏览器登录 B 站');
        if (res.code === -352 || res.code === -412) throw new Error('触发风控（' + res.code + '），请稍后点 ⟳ 重试');
        if (res.code !== 0) throw new Error('接口返回 ' + res.code + (res.message ? '：' + res.message : ''));

        var list = (res.data && res.data.list) || [];
        items = list.map(normalize);
        selected = new Set();

        badgeEl.textContent = items.length > 99 ? '99+' : String(items.length);
        setCount(items.length + ' 条');
        tipEl.textContent = '纯链接 · 逐行 · 按添加顺序' + (items.length >= 100 ? '　（B 站上限 100 条）' : '');

        copyAllEl.disabled = items.length === 0;
        updateSelBtn();
        renderList();
      })
      .catch(function (err) {
        setCount('读取失败');
        items = [];
        badgeEl.textContent = '!';
        tipEl.textContent = err.message || '未知错误';
        renderList();
      })
      .then(function () {
        busy = false;
      });
  }

  /* ---------------- 事件绑定 ---------------- */

  fabEl.addEventListener('click', function () {
    var willOpen = panelEl.hasAttribute('hidden');
    if (willOpen) {
      panelEl.removeAttribute('hidden');
      if (!items.length && !busy) load();
    } else {
      panelEl.setAttribute('hidden', '');
    }
  });

  $('shrink').addEventListener('click', function () {
    panelEl.setAttribute('hidden', '');
  });

  $('reload').addEventListener('click', function () {
    load();
  });

  copyAllEl.addEventListener('click', function () {
    copyUrls(items);
  });

  copySelEl.addEventListener('click', function () {
    copyUrls(items.filter(function (x) { return selected.has(x.key); }));
  });

  /* ---------------- 启动 ---------------- */

  updateSelBtn();
  load();

  // SPA 偶尔会重建 DOM，守护挂载点
  setInterval(function () {
    if (!host.isConnected) {
      document.documentElement.appendChild(host);
    }
  }, 3000);
})();
