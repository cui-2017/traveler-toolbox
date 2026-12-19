// ==UserScript==
// @name         小红书 · 倍速 / 快进补丁（临时方案）
// @namespace    https://github.com/cui-2017/traveler-toolbox
// @version      1.2.0
// @description  【临时解决办法】Global Speed 等插件在小红书失效期间，直接驱动站内播放器引擎恢复倍速与快进/快退；官方适配（polywock/globalSpeed#909）合并后请停用本脚本
// @author       cui-2017
// @match        https://www.xiaohongshu.com/*
// @match        https://xiaohongshu.com/*
// @run-at       document-start
// @grant        none
// @noframes
// @updateURL    https://raw.githubusercontent.com/cui-2017/traveler-toolbox/main/scripts/xhs-speed-patch/xhs-speed-patch.user.js
// @downloadURL  https://raw.githubusercontent.com/cui-2017/traveler-toolbox/main/scripts/xhs-speed-patch/xhs-speed-patch.user.js
// @supportURL   https://github.com/cui-2017/traveler-toolbox/issues
// ==/UserScript==

// 临时解决办法（workaround），不是官方修复。
// 根因：小红书新版播放器用 WebCodecs 解码、以 MediaStream 播放（video.srcObject = MediaStream），
// Chromium 对 MediaStream 源的 <video> 忽略 playbackRate / currentTime，
// 所以 Global Speed 的常规接管路径在这里倍速与快进/快退同时失效。
// 上游追踪：https://github.com/polywock/globalSpeed/issues/909
// 等 Global Speed 合并小红书适配后，停用并删除本脚本。
// 注意：使用本脚本前，请先在 Global Speed 里把 xiaohongshu.com 设为禁用（不运行），否则两个扩展会冲突。

(function () {
  'use strict';

  if (window.__xhsSpeedPatch) return;
  window.__xhsSpeedPatch = true;

  // ---- 可调参数 ----
  const RATE_MIN = 0.1;
  const RATE_MAX = 16;
  const HOLD_DELAY = 380;    // ms：按住多久后开始连续快进/快退
  const HOLD_INTERVAL = 120; // ms：连续快进/快退的间隔
  const TOAST_MS = 900;      // ms：左上角操作提示的停留时间

  const entries = new Set(); // { player, engine }
  let rate = 1;

  const isEngine = (v) => v && typeof v === 'object' && 'currentPlaybackRate' in v;
  const isStreamVideo = (v) =>
    v && v.srcObject && typeof MediaStream !== 'undefined' && v.srcObject instanceof MediaStream;

  function unregister(player) {
    for (const e of entries) if (e.player === player) entries.delete(e);
  }

  function register(player, engine) {
    unregister(player);
    entries.add({ player, engine });
    console.log('[xhs-speed] 已截获播放器引擎', engine);
    if (rate !== 1) applyOne({ player, engine }, true);
  }

  // 关键：站点脚本创建播放器时执行 this.cmse = createCmse(...)
  // 在原型上放一个 setter，把这次赋值改写成实例自己的访问器，从而长期拿到引擎引用
  Object.defineProperty(Object.prototype, 'cmse', {
    configurable: true,
    enumerable: false,
    set(value) {
      let cur = value;
      Object.defineProperty(this, 'cmse', {
        configurable: true,
        enumerable: false,
        get() { return cur; },
        set(next) {
          cur = next;
          if (!next) unregister(this);
          else if (isEngine(next)) register(this, next);
        },
      });
      if (isEngine(cur)) register(this, cur);
    },
  });

  function applyOne(e, force) {
    const { player, engine } = e;
    const video = player && player.video;
    if (!video || !video.isConnected) return;

    if (isStreamVideo(video)) {
      // MediaStream 源：写 video.playbackRate 会被 Chromium 忽略，必须走站内引擎
      try { player.playbackRate = rate; } catch (_) {}
      if (force || engine.currentPlaybackRate !== rate) {
        try { engine.currentPlaybackRate = rate; } catch (_) {}
      }
    } else if (force || video.playbackRate !== rate) {
      video.playbackRate = rate;
    }
  }

  function applyAll(force) {
    for (const e of entries) applyOne(e, force);
  }

  // 站点可能把速度重置回 1，每秒校正一次
  setInterval(() => { if (rate !== 1) applyAll(false); }, 1000);

  function activeEntry() {
    let fallback = null;
    for (const e of entries) {
      const v = e.player && e.player.video;
      if (!v || !v.isConnected) continue;
      fallback = e;
      if (!v.paused) return e;
    }
    return fallback;
  }

  function setRate(next) {
    rate = Math.round(Math.min(RATE_MAX, Math.max(RATE_MIN, next)) * 10) / 10;
    applyAll(true);
    console.log('[xhs-speed] 倍速 →', rate + 'x');
    flash(rate.toFixed(1) + '倍');
  }

  // 连续快进时引擎的 currentTime 可能来不及回读，短时间内的下一次跳转基于上次目标累加
  let lastSeek = null; // { entry, time, at }

  function seekBy(delta) {
    const e = activeEntry();
    if (!e) return;
    const p = e.player;
    const now = performance.now();

    let base;
    if (lastSeek && lastSeek.entry === e && now - lastSeek.at < 1500) {
      base = lastSeek.time;
    } else {
      base = Number(p.currentTime);
      if (!Number.isFinite(base)) base = 0;
    }

    let t = base + delta;
    let dur = NaN;
    try { dur = Number(p.duration); } catch (_) {}
    if (!Number.isFinite(dur) || dur <= 0) {
      try { dur = Number(e.player.video.duration); } catch (_) {}
    }
    if (Number.isFinite(dur) && dur > 0) t = Math.min(dur - 0.05, Math.max(0, t));
    else t = Math.max(0, t);

    try { p.currentTime = t; } catch (_) {}
    lastSeek = { entry: e, time: t, at: now };
    console.log('[xhs-speed] 进度 →', t.toFixed(2) + 's');
    flash((delta > 0 ? '快进 ' : '快退 ') + Math.abs(delta) + 's');
  }

  function isTyping(target) {
    if (!target || !target.tagName) return false;
    const tag = target.tagName.toLowerCase();
    return tag === 'input' || tag === 'textarea' || tag === 'select' || target.isContentEditable;
  }

  // ---- 左上角操作提示（半透明） ----
  let toastHost = null;
  let toastEl = null;
  let toastTimer = null;

  function ensureToast() {
    if (toastEl && toastEl.isConnected) return toastEl;

    toastHost = document.createElement('div');
    toastHost.style.position = 'fixed';
    toastHost.style.top = '0';
    toastHost.style.left = '0';
    toastHost.style.zIndex = '2147483647';
    toastHost.style.pointerEvents = 'none';

    const root = toastHost.attachShadow({ mode: 'open' });
    const style = document.createElement('style');
    style.textContent = [
      '.tip{position:fixed;top:16px;left:16px;padding:6px 12px;border-radius:8px;',
      'background:rgba(18,18,18,.42);color:rgba(255,255,255,.92);',
      'font:500 13px/1.4 -apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif;',
      'font-variant-numeric:tabular-nums;letter-spacing:.02em;pointer-events:none;',
      'opacity:0;transform:translateY(-2px);transition:opacity .18s ease,transform .18s ease;',
      '-webkit-backdrop-filter:blur(2px);backdrop-filter:blur(2px);}',
      '.tip.show{opacity:1;transform:none;}',
    ].join('');
    root.appendChild(style);

    toastEl = document.createElement('div');
    toastEl.className = 'tip';
    root.appendChild(toastEl);

    document.documentElement.appendChild(toastHost);
    return toastEl;
  }

  function flash(text) {
    const el = ensureToast();
    el.textContent = text;
    el.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.remove('show'), TOAST_MS);
  }

  // ---- 长按连续快进/快退 ----
  let holdTimer = null;
  let holdCode = null;

  function stopHold() {
    if (holdTimer) { clearTimeout(holdTimer); holdTimer = null; }
    holdCode = null;
  }

  function startHold(code, step) {
    stopHold();
    holdCode = code;
    const tick = () => {
      if (holdCode !== code) return;
      seekBy(step);
      holdTimer = setTimeout(tick, HOLD_INTERVAL);
    };
    holdTimer = setTimeout(tick, HOLD_DELAY);
  }

  window.addEventListener('keydown', (ev) => {
    if (isTyping(ev.target)) return;

    const isArrow = ev.code === 'ArrowLeft' || ev.code === 'ArrowRight';
    // Mac 上用 Command+方向；若被浏览器当成前进/后退拦走，把 ev.metaKey 换成 ev.altKey
    const far = ev.metaKey && isArrow && !ev.ctrlKey && !ev.altKey && !ev.shiftKey;

    // Cmd+C / Cmd+X / Cmd+Z 等组合键一律放行，不抢
    if (ev.ctrlKey || ev.altKey || ev.shiftKey) return;
    if (ev.metaKey && !far) return;

    switch (ev.code) {
      case 'KeyZ':
        if (ev.repeat) return;
        setRate(Math.abs(rate - 2) < 1e-6 ? 1 : 2);
        break;
      case 'KeyC':
        if (ev.repeat) return;
        setRate(rate + 0.1);
        break;
      case 'KeyX':
        if (ev.repeat) return;
        setRate(rate - 0.1);
        break;
      case 'ArrowRight':
      case 'ArrowLeft': {
        if (ev.repeat) return; // 原生重复不处理，统一走下面的定时器
        if (!activeEntry()) return; // 没有在播放时不抢方向键
        const dir = ev.code === 'ArrowRight' ? 1 : -1;
        const step = dir * (far ? 5 : 1);
        ev.preventDefault();
        ev.stopPropagation();
        seekBy(step);
        startHold(ev.code, step);
        break;
      }
    }
  }, true);

  window.addEventListener('keyup', (ev) => {
    if (ev.code === holdCode || ev.key === 'Meta') stopHold();
  }, true);

  window.addEventListener('blur', stopHold);

  // 控制台或其它脚本可调用：xhsSpeed.set(2) / xhsSpeed.seek(10) / xhsSpeed.reset()
  window.xhsSpeed = {
    set: setRate,
    seek: seekBy,
    reset: () => setRate(1),
    get rate() { return rate; },
    get entries() { return [...entries]; },
  };
})();
