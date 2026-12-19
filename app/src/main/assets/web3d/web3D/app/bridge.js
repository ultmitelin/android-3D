/**
 * 原生 ⇄ 网页 双向通信协议（JS 侧实现）
 * =====================================================================
 * 安全模型：
 *   1. 原生只为本应用虚拟域名 (https://appassets.androidplatform.net) 加载的页面
 *      注入 @JavascriptInterface 对象，且页面加载完成后注入、导航离开时移除；
 *   2. JS 侧不接收、不执行任何来自原生的任意代码，只解析 JSON 协议报文；
 *   3. 报文必须带 version 与 type，未知 type 一律忽略并回传错误事件（不回显内容）。
 *
 * 报文结构（双向一致）：
 *   { "v": 1, "type": "<类型>", "payload": { ... }, "ts": <毫秒时间戳> }
 *
 * Kotlin -> JS 指令 type：
 *   loadModel     { slot: "A"|"B", modelId, url, orientation? }
 *   clearSlot     { slot }
 *   setViewMode   { mode: "texture"|"gray"|"normal" }
 *   setSyncEnabled{ enabled: boolean }
 *   resetCamera   { slot?: "A"|"B"|"all" }
 *   setFocusSlot  { slot: "A"|"B"|"none" } // "none" 恢复左右双槽位
 *   dispose       { }                      // 页面离开前释放 WebGL 资源
 *   ping          { nonce }                // 健康检查
 *
 * JS -> Kotlin 事件 type：
 *   ready          { engine, protocolVersion, threeVersion }
 *   modelLoading   { slot, modelId }
 *   modelProgress  { slot, progress }        // 0..1
 *   modelLoaded    { slot, modelId, durationMs }
 *   modelStats     { slot, modelId, stats }   // 模型加载后自动上报的技术参数
 *   modelError     { slot, modelId, code, message }
 *   viewModeChanged{ mode, ok, reason? }
 *   cameraChanged  { slot, theta, phi, radius }
 *   slotCleared    { slot }
 *   disposed       { }
 *   userAction     { action, slot?, detail? }  // 用户在 3D 画布上的操作
 *   protocolError  { code, message }
 */
(function () {
  'use strict';

  const PROTOCOL_VERSION = 1;
  const handlers = new Map();
  let bridgeAvailable = false;

  /** 判断原生桥是否已注入（未注入时事件直接丢弃，避免页面报错） */
  function hasBridge() {
    return !!(window.AppBridge && typeof window.AppBridge.postMessage === 'function');
  }

  /** 发送事件到原生；失败只记录，不影响页面渲染 */
  function post(type, payload) {
    if (!hasBridge()) {
      bridgeAvailable = false;
      return false;
    }
    bridgeAvailable = true;
    try {
      const envelope = JSON.stringify({
        v: PROTOCOL_VERSION,
        type: String(type),
        payload: payload || {},
        ts: Date.now()
      });
      window.AppBridge.postMessage(envelope);
      return true;
    } catch (error) {
      console.warn('[3DCompare] 发送事件失败', type, error);
      return false;
    }
  }

  function on(type, handler) {
    if (!handlers.has(type)) {
      handlers.set(type, []);
    }
    handlers.get(type).push(handler);
    return () => off(type, handler);
  }

  function off(type, handler) {
    const list = handlers.get(type);
    if (!list) {
      return;
    }
    const index = list.indexOf(handler);
    if (index >= 0) {
      list.splice(index, 1);
    }
  }

  /** 解析并分发一条原生指令 */
  function receive(raw) {
    let message;
    try {
      message = typeof raw === 'string' ? JSON.parse(raw) : raw;
    } catch (error) {
      post('protocolError', { code: 'BAD_JSON', message: '指令不是合法 JSON' });
      return;
    }

    if (!message || typeof message.type !== 'string') {
      post('protocolError', { code: 'NO_TYPE', message: '指令缺少 type' });
      return;
    }
    if (Number(message.v) !== PROTOCOL_VERSION) {
      post('protocolError', {
        code: 'VERSION_MISMATCH',
        message: '协议版本不一致: ' + String(message.v)
      });
      return;
    }

    const list = handlers.get(message.type);
    if (!list || list.length === 0) {
      post('protocolError', {
        code: 'UNKNOWN_COMMAND',
        message: '未知指令: ' + message.type
      });
      return;
    }

    const payload = message.payload && typeof message.payload === 'object'
      ? message.payload
      : {};

    for (const handler of list.slice()) {
      try {
        handler(payload, message);
      } catch (error) {
        console.error('[3DCompare] 指令处理异常', message.type, error);
        post('protocolError', {
          code: 'HANDLER_FAILED',
          message: String((error && error.message) || error)
        });
      }
    }
  }

  /**
   * 原生侧调用入口：window.AppHost.receive("<json>")
   * 仅由原生 evaluateJavascript 调用。
   */
  window.AppHost = {
    receive,
    on,
    off,
    post,
    protocolVersion: PROTOCOL_VERSION,
    isBridgeAvailable: hasBridge
  };

  /** 页面就绪后主动上报，原生据此判断可以下发指令 */
  function announceReady() {
    const whenViewerDefined =
      window.customElements && window.customElements.whenDefined
        ? window.customElements.whenDefined('model-viewer')
        : Promise.resolve();

    whenViewerDefined
      .then(function () {
        post('ready', {
          engine: 'model-viewer+three',
          protocolVersion: PROTOCOL_VERSION,
          threeVersion: (window.THREE && window.THREE.REVISION) || 'bundled'
        });
      })
      .catch(function (error) {
        post('protocolError', {
          code: 'ENGINE_UNAVAILABLE',
          message: String((error && error.message) || error)
        });
      });
  }

  if (document.readyState === 'complete' || document.readyState === 'interactive') {
    announceReady();
  } else {
    document.addEventListener('DOMContentLoaded', announceReady, { once: true });
  }
})();
