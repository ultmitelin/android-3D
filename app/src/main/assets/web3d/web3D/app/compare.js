/**
 * 3DCompare 双模型对比引擎
 * =====================================================================
 * 职责边界：
 *   · 本文件只负责「怎么渲染」：加载模型、相机同步、三视图模式、资源释放；
 *   · 「渲染什么 / 什么时候渲染」由 Kotlin 通过 bridge.js 协议下发。
 *
 * 三视图实现方式（沿用工程内已验证的做法）：
 *   · texture —— model-viewer 原生 PBR 渲染；
 *   · gray    —— 在 model-viewer 暴露的 glTF 材质上临时关闭贴图并改为中性灰，
 *                切换回纹理时用加载后缓存的原值精确还原，不需要重新下载模型；
 *   · normal  —— three.js 独立 canvas 叠加渲染 MeshNormalMaterial。
 *
 * 统一取景（关键，勿改回「共享绝对 radius / target」）：
 *   不同 AI 生成模型的尺度差异可以达到上千倍，model-viewer 的 camera-orbit
 *   radius 与 camera-target 都是**某个具体模型坐标系下的绝对值**，直接跨槽位
 *   复制必然导致大小不一致、位置偏移。
 *
 *   因此每个槽位在加载后都把 model-viewer 自己的「自动框选距离」记为基准，
 *   相机状态只共享归一化量：
 *     theta / phi / fov / zoom（zoom = 当前距离 / 本模型基准距离，1 即刚好框满）
 *   · 纹理 / 灰模：radius = baseRadius × zoom，target 交给 model-viewer 用本模型
 *     包围盒中心（camera-target="auto"）；
 *   · 法线：模型已归零到包围盒中心，距离同样取 baseRadius × zoom，
 *     于是三条渲染路径的构图严格一致。
 */
import * as THREE from 'three';
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js';
import { analyzeModel, pickStatsRoot, describeModelStructure } from './model-stats.js';

const host = window.AppHost;

/* ------------------------------------------------------------------ */
/* 基础状态                                                            */
/* ------------------------------------------------------------------ */

const gltfLoader = new GLTFLoader();

/** 槽位状态：A / B */
const slots = {
  A: createSlot('A', document.getElementById('viewerA'), document.getElementById('normalA'), document.getElementById('hintA')),
  B: createSlot('B', document.getElementById('viewerB'), document.getElementById('normalB'), document.getElementById('hintB'))
};

/**
 * 全局轨道相机参数（纹理 / 灰模 / 法线共用）。
 * 注意这里只有「归一化」量：不含任何绝对值半径或目标点。
 */
const camera = {
  theta: 0,
  phi: Math.PI / 2.2,
  fov: 45,
  /** 取景倍率：1 = 刚好框满本模型（= model-viewer 自动框选），>1 拉远，<1 拉近 */
  zoom: 1,
  /** 最近一次实际使用的取景距离，仅用于上报/诊断，不参与渲染 */
  lastRadius: 0
};

const ZOOM_MIN = 0.2;
const ZOOM_MAX = 6;
const DEG2RAD = Math.PI / 180;

const state = {
  viewMode: 'texture',
  syncEnabled: true,
  disposed: false,
  /** 抑制相机回写的时间戳，避免 A→B→A 的无线回环 */
  suppress: { A: 0, B: 0 },
  /** GLTF 原始场景缓存（法线视图用），key = url */
  gltfCache: new Map(),
  normalLoopHandle: 0
};

function createSlot(name, viewer, canvas, hint) {
  return {
    name,
    viewer,
    canvas,
    hint,
    modelId: null,
    url: null,
    status: 'empty',
    loadStartedAt: 0,
    /** model-viewer 自动框选出的距离，作为该模型的 1.0 倍基准（zoom=1） */
    baseRadius: 0,
    normal: null,
    materialsCached: false,
    /** 参数统计的请求令牌：模型切换时自增，用于丢弃陈旧（已过期）的分析结果 */
    statsToken: 0,
    /** 最近一次统计结果（仅用于诊断；展示数据源在 Kotlin 侧） */
    stats: null
  };
}

function otherSlot(name) {
  return name === 'A' ? slots.B : slots.A;
}

function post(type, payload) {
  if (host && typeof host.post === 'function') {
    host.post(type, payload);
  }
}

/** 数字转字符串：避免指数记数法导致 CSS 属性解析失败 */
function num(value, fallback) {
  const v = Number(value);
  return Number.isFinite(v) ? v.toFixed(6) : fallback;
}

function clamp(value, min, max) {
  return Math.min(max, Math.max(min, value));
}

/**
 * 取景距离：按包围盒的三个半轴分别适配屏幕水平/垂直方向，取最大值。
 *
 * 仅作为「拿不到 model-viewer 自动框选距离」时的兜底（正常路径用 baseRadius）。
 */
function fitDistance(half, fovDeg, aspect) {
  const tanY = Math.tan((fovDeg * DEG2RAD) / 2);
  if (!(tanY > 0) || !(aspect > 0)) {
    return 1;
  }
  const horizontal = Math.max(half.x, half.z) / (tanY * aspect);
  const vertical = Math.max(half.y, half.z) / tanY;
  return Math.max(horizontal, vertical, 1e-5);
}

/** 当前相机对某个包围盒应有的取景距离（仅在拿不到 model-viewer 基准距离时兜底） */
function cameraDistanceFor(half, aspect) {
  return fitDistance(half, camera.fov, aspect) * camera.zoom;
}

/**
 * 读取 model-viewer 自己的自动框选距离，作为本模型的「归一化基准」。
 *
 * 为什么以它为基准，而不是自己算包围盒：
 *   · 不同 AI 模型的尺度差异可达上千倍，model-viewer 的 radius 是绝对值；
 *   · model-viewer 自动框选的结果就是「刚好框满」的距离，拿它作为 1.0 倍，
 *     两个槽位立即具有可比性；
 *   · 纹理/灰模直接用它，法线视图也用同一个距离（模型已归零到包围盒中心，
 *     fov 相同），两边构图严格一致；
 *   · 不依赖 model.getBoundingBox()（不在所有版本上都稳定存在）。
 */
function captureBaseRadius(slot) {
  try {
    const orbit = slot.viewer.getCameraOrbit();
    if (Number.isFinite(orbit.radius) && orbit.radius > 0) {
      slot.baseRadius = orbit.radius;
      return true;
    }
  } catch (error) { /* ignore */ }
  return false;
}

/** 把某个槽位的取景重置回 model-viewer 自动框选状态（切模型 / 重置相机时用） */
function resetFrameBaseline(slot) {
  slot.baseRadius = 0;
  try {
    slot.viewer.setAttribute('camera-orbit', '0deg 0deg auto');
    slot.viewer.setAttribute('camera-target', 'auto');
  } catch (error) { /* ignore */ }
}

/* ------------------------------------------------------------------ */
/* 模型加载 / 释放                                                     */
/* ------------------------------------------------------------------ */

function applyOrientation(slot, orientation) {
  const value = (orientation || '').trim();
  if (value) {
    slot.viewer.setAttribute('orientation', value);
  } else {
    slot.viewer.removeAttribute('orientation');
  }
}

function showHint(slot, text) {
  slot.hint.textContent = text;
  slot.hint.hidden = !text;
}

function loadModel(payload) {
  const slot = slots[payload.slot];
  if (!slot) {
    return;
  }
  const url = String(payload.url || '');
  if (!url) {
    post('modelError', {
      slot: slot.name,
      modelId: payload.modelId || null,
      code: 'EMPTY_URL',
      message: '模型地址为空'
    });
    return;
  }

  // 切换模型前先清掉上一个模型的叠加层，避免残影与显存泄漏
  destroyNormal(slot);
  restoreMaterials(slot);

  slot.modelId = payload.modelId || null;
  slot.url = url;
  slot.status = 'loading';
  slot.loadStartedAt = (window.performance && performance.now) ? performance.now() : Date.now();

  // 作废上一次的统计任务，避免把旧模型的参数写到新模型上
  slot.statsToken += 1;
  slot.stats = null;

  // 新模型必须先回到自动框选状态，否则会用上一个模型的绝对值半径/目标点
  resetFrameBaseline(slot);

  applyOrientation(slot, payload.orientation);
  showHint(slot, '');

  post('modelLoading', { slot: slot.name, modelId: slot.modelId });

  try {
    slot.viewer.setAttribute('src', url);
    // 只有真实发生变化的 src 才会触发 load；显式 load() 保证同模型重新加载也生效
    if (typeof slot.viewer.load === 'function') {
      slot.viewer.load();
    }
  } catch (error) {
    slot.status = 'error';
    post('modelError', {
      slot: slot.name,
      modelId: slot.modelId,
      code: 'SET_SRC_FAILED',
      message: String((error && error.message) || error)
    });
  }
}

function clearSlot(payload) {
  const slot = slots[payload.slot] || slots[payload.slot === undefined ? '' : payload.slot];
  const target = slot || (payload.slot === 'all' ? null : undefined);
  if (payload.slot === 'all') {
    clearSlot({ slot: 'A' });
    clearSlot({ slot: 'B' });
    return;
  }
  if (!target) {
    return;
  }

  destroyNormal(target);
  restoreMaterials(target);

  try {
    target.viewer.removeAttribute('src');
  } catch (error) {
    console.warn('[3DCompare] 清除模型失败', error);
  }

  target.modelId = null;
  target.url = null;
  target.status = 'empty';
  target.statsToken += 1;
  target.stats = null;
  resetFrameBaseline(target);
  showHint(target, '选择模型 ' + target.name);
  post('slotCleared', { slot: target.name });
}

/* ------------------------------------------------------------------ */
/* 视图模式                                                            */
/* ------------------------------------------------------------------ */

function eachLoadedViewer(fn) {
  for (const name of ['A', 'B']) {
    const slot = slots[name];
    if (slot.viewer && slot.viewer.model) {
      fn(slot);
    }
  }
}

/** 缓存 glTF 材质原值（仅第一次进入灰模时执行） */
function cacheMaterials(slot) {
  const model = slot.viewer.model;
  if (!model || !Array.isArray(model.materials)) {
    return false;
  }
  for (const material of model.materials) {
    if (material.__compareCache) {
      continue;
    }
    const pbr = material.pbrMetallicRoughness;
    const cache = {
      baseColorFactor: null,
      metallic: null,
      roughness: null,
      baseColorTexture: null,
      normalTexture: null,
      occlusionTexture: null,
      emissiveTexture: null,
      emissiveFactor: null
    };
    try {
      if (pbr && typeof pbr.getBaseColorFactor === 'function') {
        const factor = pbr.getBaseColorFactor();
        cache.baseColorFactor = factor ? Array.from(factor) : null;
      }
      if (pbr && typeof pbr.getMetallicFactor === 'function') {
        cache.metallic = pbr.getMetallicFactor();
      }
      if (pbr && typeof pbr.getRoughnessFactor === 'function') {
        cache.roughness = pbr.getRoughnessFactor();
      }
      cache.baseColorTexture = (pbr && pbr.baseColorTexture && pbr.baseColorTexture.texture) || null;
      cache.normalTexture = (material.normalTexture && material.normalTexture.texture) || null;
      cache.occlusionTexture = (material.occlusionTexture && material.occlusionTexture.texture) || null;
      cache.emissiveTexture = (material.emissiveTexture && material.emissiveTexture.texture) || null;
      if (typeof material.getEmissiveFactor === 'function') {
        const emissive = material.getEmissiveFactor();
        cache.emissiveFactor = emissive ? Array.from(emissive) : null;
      }
    } catch (error) {
      console.warn('[3DCompare] 材质缓存失败', error);
    }
    material.__compareCache = cache;
  }
  return true;
}

function applyGray(slot) {
  const model = slot.viewer.model;
  if (!model || !Array.isArray(model.materials)) {
    return false;
  }
  cacheMaterials(slot);

  for (const material of model.materials) {
    const pbr = material.pbrMetallicRoughness;
    try {
      if (pbr && pbr.baseColorTexture) {
        pbr.baseColorTexture.setTexture(null);
      }
    } catch (error) { /* 单个材质失败不影响其它材质 */ }
    try {
      if (pbr && typeof pbr.setBaseColorFactor === 'function') {
        pbr.setBaseColorFactor([0.62, 0.6, 0.57, 1]);
      }
    } catch (error) { /* ignore */ }
    try {
      if (pbr && typeof pbr.setMetallicFactor === 'function') {
        pbr.setMetallicFactor(0);
      }
    } catch (error) { /* ignore */ }
    try {
      if (pbr && typeof pbr.setRoughnessFactor === 'function') {
        pbr.setRoughnessFactor(0.68);
      }
    } catch (error) { /* ignore */ }
    try {
      if (material.normalTexture) {
        material.normalTexture.setTexture(null);
      }
    } catch (error) { /* ignore */ }
    try {
      if (material.occlusionTexture) {
        material.occlusionTexture.setTexture(null);
      }
    } catch (error) { /* ignore */ }
    try {
      if (material.emissiveTexture) {
        material.emissiveTexture.setTexture(null);
      }
    } catch (error) { /* ignore */ }
    try {
      if (typeof material.setEmissiveFactor === 'function') {
        material.setEmissiveFactor([0, 0, 0]);
      }
    } catch (error) { /* ignore */ }
  }
  return true;
}

function restoreMaterials(slot) {
  const model = slot.viewer.model;
  if (!model || !Array.isArray(model.materials)) {
    return;
  }
  for (const material of model.materials) {
    const cache = material.__compareCache;
    if (!cache) {
      continue;
    }
    const pbr = material.pbrMetallicRoughness;
    try {
      if (pbr && pbr.baseColorTexture && cache.baseColorTexture) {
        pbr.baseColorTexture.setTexture(cache.baseColorTexture);
      }
    } catch (error) { /* ignore */ }
    try {
      if (pbr && cache.baseColorFactor && typeof pbr.setBaseColorFactor === 'function') {
        pbr.setBaseColorFactor(cache.baseColorFactor);
      }
    } catch (error) { /* ignore */ }
    try {
      if (pbr && typeof cache.metallic === 'number' && typeof pbr.setMetallicFactor === 'function') {
        pbr.setMetallicFactor(cache.metallic);
      }
    } catch (error) { /* ignore */ }
    try {
      if (pbr && typeof cache.roughness === 'number' && typeof pbr.setRoughnessFactor === 'function') {
        pbr.setRoughnessFactor(cache.roughness);
      }
    } catch (error) { /* ignore */ }
    try {
      if (material.normalTexture && cache.normalTexture) {
        material.normalTexture.setTexture(cache.normalTexture);
      }
    } catch (error) { /* ignore */ }
    try {
      if (material.occlusionTexture && cache.occlusionTexture) {
        material.occlusionTexture.setTexture(cache.occlusionTexture);
      }
    } catch (error) { /* ignore */ }
    try {
      if (material.emissiveTexture && cache.emissiveTexture) {
        material.emissiveTexture.setTexture(cache.emissiveTexture);
      }
    } catch (error) { /* ignore */ }
    try {
      if (cache.emissiveFactor && typeof material.setEmissiveFactor === 'function') {
        material.setEmissiveFactor(cache.emissiveFactor);
      }
    } catch (error) { /* ignore */ }
  }
}

function setViewMode(payload) {
  const mode = String(payload.mode || '');
  if (mode !== 'texture' && mode !== 'gray' && mode !== 'normal') {
    post('viewModeChanged', { mode, ok: false, reason: 'UNSUPPORTED_MODE' });
    return;
  }

  state.viewMode = mode;

  if (mode === 'normal') {
    let started = 0;
    eachLoadedViewer((slot) => {
      if (startNormal(slot)) {
        started += 1;
      }
    });
    startNormalLoop();
    post('viewModeChanged', { mode, ok: started > 0, reason: started > 0 ? null : 'NO_MODEL' });
    return;
  }

  // 离开法线视图
  eachLoadedViewer((slot) => destroyNormal(slot));
  stopNormalLoopIfIdle();

  if (mode === 'gray') {
    let applied = 0;
    eachLoadedViewer((slot) => {
      if (applyGray(slot)) {
        applied += 1;
      }
    });
    post('viewModeChanged', { mode, ok: applied > 0, reason: applied > 0 ? null : 'NO_MODEL' });
    return;
  }

  eachLoadedViewer((slot) => restoreMaterials(slot));
  post('viewModeChanged', { mode, ok: true });
}

/** 模型加载完成后按当前模式补齐效果（例如先切灰模再加载模型） */
function applyCurrentModeTo(slot) {
  if (state.viewMode === 'gray') {
    applyGray(slot);
  } else if (state.viewMode === 'normal') {
    startNormal(slot);
    startNormalLoop();
  }
}

/* ------------------------------------------------------------------ */
/* 法线视图（three.js 独立渲染）                                        */
/* ------------------------------------------------------------------ */

function normalSizeOf(slot) {
  const rect = slot.canvas.getBoundingClientRect();
  const width = Math.max(1, Math.round(rect.width || slot.canvas.clientWidth || 1));
  const height = Math.max(1, Math.round(rect.height || slot.canvas.clientHeight || 1));
  return { width, height };
}

function ensureNormal(slot) {
  if (slot.normal) {
    return slot.normal;
  }
  if (!slot.url) {
    return null;
  }

  const { width, height } = normalSizeOf(slot);
  const renderer = new THREE.WebGLRenderer({
    canvas: slot.canvas,
    antialias: true,
    alpha: false
  });
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
  renderer.setSize(width, height, false);
  renderer.setClearColor(0x0d0d14, 1);

  const scene = new THREE.Scene();
  const perspective = new THREE.PerspectiveCamera(45, width / height, 0.01, 2000);

  slot.normal = {
    renderer,
    scene,
    camera: perspective,
    model: null,
    url: slot.url,
    ready: false,
    loading: false,
    /** 以模型包围盒中心归零后的三个半轴长度，用于与纹理视图对齐取景 */
    fitHalf: null
  };

  slot.canvas.hidden = false;
  slot.canvas.addEventListener('webglcontextlost', onNormalContextLost(slot), { once: true });

  return slot.normal;
}

function onNormalContextLost(slot) {
  return function (event) {
    event.preventDefault();
    post('modelError', {
      slot: slot.name,
      modelId: slot.modelId,
      code: 'WEBGL_CONTEXT_LOST',
      message: '法线视图 WebGL 上下文丢失'
    });
    destroyNormal(slot);
  };
}

function loadNormalModel(slot) {
  const normal = slot.normal;
  if (!normal || normal.loading) {
    return;
  }
  normal.loading = true;

  const url = slot.url;
  const orientation = slot.viewer.getAttribute('orientation') || '';

  resolveGltfScene(url)
    .then((sourceScene) => {
      if (state.disposed || slot.normal !== normal || slot.url !== url) {
        return;
      }
      const model = sourceScene.clone(true);
      const normalMat = new THREE.MeshNormalMaterial();

      model.traverse((child) => {
        if (child.isMesh) {
          if (!child.geometry.getAttribute('normal')) {
            child.geometry.computeVertexNormals();
          }
          child.material = normalMat;
        }
      });

      // 与 model-viewer 的 orientation 语义保持一致：先旋转，再以包围盒中心归位
      const words = orientation.trim().split(/\s+/);
      if (words.length === 3) {
        const deg = words.map((value) => (parseFloat(value) || 0) * Math.PI / 180);
        model.rotation.set(deg[0], deg[1], deg[2], 'YXZ');
      }

      model.updateMatrixWorld(true);
      const box = new THREE.Box3().setFromObject(model);
      const center = box.getCenter(new THREE.Vector3());
      const size = box.getSize(new THREE.Vector3());
      model.position.sub(center);
      model.updateMatrixWorld(true);

      // 取景距离不再自己算包围盒：直接用 model-viewer 为本模型自动框选出的
      // baseRadius × zoom。同一份 glTF、同一个 fov，两个渲染路径的构图严格一致。
      normal.fitHalf = { x: size.x / 2, y: size.y / 2, z: size.z / 2 };

      normal.scene.add(model);
      normal.model = model;
      normal.ready = true;
    })
    .catch((error) => {
      if (slot.normal !== normal) {
        return;
      }
      post('modelError', {
        slot: slot.name,
        modelId: slot.modelId,
        code: 'NORMAL_LOAD_FAILED',
        message: String((error && error.message) || error)
      });
    })
    .finally(() => {
      if (slot.normal === normal) {
        normal.loading = false;
      }
    });
}

/** 同一 URL 的 glTF 只解析一次，两个槽位按需 clone */
function resolveGltfScene(url) {
  const cached = state.gltfCache.get(url);
  if (cached) {
    return cached;
  }
  const promise = gltfLoader.loadAsync(url).then((gltf) => gltf.scene);
  state.gltfCache.set(url, promise);
  promise.catch(() => state.gltfCache.delete(url));
  return promise;
}

function startNormal(slot) {
  if (!slot.url) {
    return false;
  }
  const normal = ensureNormal(slot);
  if (!normal) {
    return false;
  }
  slot.viewer.style.visibility = 'hidden';
  slot.canvas.hidden = false;
  slot.canvas.style.pointerEvents = 'auto';
  if (!normal.ready) {
    loadNormalModel(slot);
  }
  return true;
}

function destroyNormal(slot) {
  const normal = slot.normal;
  if (!normal) {
    return;
  }
  state.gltfCache.delete(normal.url);
  if (normal.model) {
    normal.scene.remove(normal.model);
    normal.model.traverse((child) => {
      if (child.isMesh) {
        if (child.geometry) {
          child.geometry.dispose();
        }
        if (child.material && child.material.dispose) {
          child.material.dispose();
        }
      }
    });
    normal.model = null;
  }
  try {
    normal.renderer.dispose();
  } catch (error) {
    console.warn('[3DCompare] 释放法线渲染器失败', error);
  }
  slot.canvas.hidden = true;
  slot.canvas.style.pointerEvents = 'none';
  slot.viewer.style.visibility = '';
  slot.normal = null;
}

function startNormalLoop() {
  if (state.normalLoopHandle) {
    return;
  }
  const tick = () => {
    state.normalLoopHandle = requestAnimationFrame(tick);
    renderNormals();
  };
  state.normalLoopHandle = requestAnimationFrame(tick);
}

function stopNormalLoopIfIdle() {
  const active = slots.A.normal || slots.B.normal;
  if (!active && state.normalLoopHandle) {
    cancelAnimationFrame(state.normalLoopHandle);
    state.normalLoopHandle = 0;
  }
}

function renderNormals() {
  for (const name of ['A', 'B']) {
    const slot = slots[name];
    const normal = slot.normal;
    if (!normal || !normal.ready || !normal.fitHalf) {
      continue;
    }

    const { width, height } = normalSizeOf(slot);
    if (slot.canvas.width !== Math.round(width * normal.renderer.getPixelRatio()) ||
        slot.canvas.height !== Math.round(height * normal.renderer.getPixelRatio())) {
      normal.renderer.setSize(width, height, false);
      normal.camera.aspect = width / height;
      normal.camera.updateProjectionMatrix();
    }

    // 取景距离直接复用 model-viewer 为本模型自动框选出的基准距离 × zoom：
    // 同一份 glTF、同一个 fov、模型已归零到包围盒中心，因此两个渲染路径的
    // 大小与位置严格一致。只有基准不可用（极罕见）时才用自身包围盒兜底。
    const aspect = clamp(width / Math.max(1, height), 0.2, 5);
    const unit = slot.baseRadius > 0
      ? slot.baseRadius
      : cameraDistanceFor(normal.fitHalf, aspect) / Math.max(camera.zoom, 1e-6);
    const radius = Math.max(1e-5, unit * camera.zoom);

    // 近远裁剪面随取景距离自适应，避免米/毫米单位混用的大尺度模型出现深度冲突或裁切
    const near = Math.max(1e-4, radius * 0.01);
    const far = Math.max(radius * 200, near * 1000);
    if (normal.camera.near !== near || normal.camera.far !== far) {
      normal.camera.near = near;
      normal.camera.far = far;
      normal.camera.updateProjectionMatrix();
    }

    // 法线模型已按包围盒中心归零，因此注视点恒为原点。
    // 绝不能用全局 target：那是某个具体模型坐标系下的值，跨槽位毫无意义。
    normal.camera.position.set(
      radius * Math.sin(camera.phi) * Math.sin(camera.theta),
      radius * Math.cos(camera.phi),
      radius * Math.sin(camera.phi) * Math.cos(camera.theta)
    );
    normal.camera.lookAt(0, 0, 0);
    if (normal.camera.fov !== camera.fov) {
      normal.camera.fov = camera.fov;
      normal.camera.updateProjectionMatrix();
    }
    normal.renderer.render(normal.scene, normal.camera);
  }
}

/* ------------------------------------------------------------------ */
/* 相机同步                                                            */
/* ------------------------------------------------------------------ */

/**
 * 从某个槽位的 model-viewer 读取相机。
 * 只提取「可共享」的归一化参数：theta / phi / fov / zoom。
 * 绝对值 radius 与 target 属于该模型的坐标系，跨槽位传播会直接造成错位。
 */
function readCameraFrom(slot) {
  const viewer = slot && slot.viewer;
  if (!viewer) {
    return false;
  }
  try {
    const orbit = viewer.getCameraOrbit();
    const fov = viewer.getFieldOfView();
    if (Number.isFinite(orbit.theta)) {
      camera.theta = orbit.theta;
    }
    if (Number.isFinite(orbit.phi)) {
      camera.phi = orbit.phi;
    }
    if (Number.isFinite(fov) && fov > 0) {
      camera.fov = fov;
    }
    if (Number.isFinite(orbit.radius) && orbit.radius > 0) {
      camera.lastRadius = orbit.radius;
      // 以本模型自动框选出的距离为 1.0 倍，反推出双方可比的取景倍率
      if (slot.baseRadius > 0) {
        camera.zoom = clamp(orbit.radius / slot.baseRadius, ZOOM_MIN, ZOOM_MAX);
      }
    }
    return true;
  } catch (error) {
    return false;
  }
}

/**
 * 把共享相机套到某个槽位上：
 *   radius = 该模型自己的基准距离（自动框选）× zoom；
 *   target 交给 model-viewer 用本模型包围盒中心（写 'auto'，不跨模型传播）。
 *
 * 注意：手式输入（旋转/缩放）必须先在纹理视图里也完整生效，
 * 所以这里不能因为拿不到包围盒数据就整体 bail out。
 */
function applyCameraTo(slot) {
  const viewer = slot && slot.viewer;
  if (!viewer || !viewer.model) {
    return false;
  }
  try {
    const radiusText = slot.baseRadius > 0
      ? num(Math.max(1e-5, slot.baseRadius * camera.zoom), 'auto') + 'm'
      : 'auto';
    viewer.setAttribute('camera-orbit',
      num(camera.theta, '0') + 'rad ' + num(camera.phi, '1.2') + 'rad ' + radiusText);
    // 目标点始终交给 model-viewer 用本模型自己的包围盒中心（auto），
    // 绝不把另一个模型的绝对坐标写进来，否则就是「位置偏了」的根因。
    // 同值不重复写，避免拖动时每帧都触发一次重新取景。
    if (viewer.getAttribute('camera-target') !== 'auto') {
      viewer.setAttribute('camera-target', 'auto');
    }
    const fovText = num(camera.fov, '45') + 'deg';
    if (viewer.getAttribute('field-of-view') !== fovText) {
      viewer.setAttribute('field-of-view', fovText);
    }
    if (typeof viewer.jumpCameraToGoal === 'function') {
      viewer.jumpCameraToGoal();
    }
    if (slot.baseRadius > 0) {
      camera.lastRadius = slot.baseRadius * camera.zoom;
    }
    return true;
  } catch (error) {
    console.warn('[3DCompare] 相机写入失败', error);
    return false;
  }
}

function onCameraChange(slot) {
  if (state.disposed || !state.syncEnabled || state.viewMode === 'normal') {
    return;
  }
  // 加载中的自动框选不是用户操作，不应传播给对侧
  if (slot.status !== 'loaded') {
    return;
  }
  const now = Date.now();
  if (now < state.suppress[slot.name]) {
    return;
  }

  if (!readCameraFrom(slot)) {
    return;
  }

  const peer = otherSlot(slot.name);
  if (peer.viewer && peer.viewer.model && peer.status === 'loaded') {
    state.suppress[peer.name] = now + 180;
    applyCameraTo(peer);
  }

  post('cameraChanged', {
    slot: slot.name,
    theta: Number(camera.theta.toFixed(4)),
    phi: Number(camera.phi.toFixed(4)),
    radius: Number(camera.lastRadius.toFixed(4))
  });
}

function setSyncEnabled(payload) {
  state.syncEnabled = !!payload.enabled;
  if (!state.syncEnabled) {
    return;
  }
  const source = slots.A.viewer && slots.A.viewer.model ? slots.A : (slots.B.viewer && slots.B.viewer.model ? slots.B : null);
  if (!source) {
    return;
  }
  readCameraFrom(source);
  const peer = otherSlot(source.name);
  if (peer.viewer && peer.viewer.model) {
    state.suppress[peer.name] = Date.now() + 200;
    applyCameraTo(peer);
  }
}

function resetCamera(payload) {
  const which = payload.slot || 'all';
  const targets = which === 'all' ? [slots.A, slots.B] : [slots[which]];
  camera.theta = 0;
  camera.phi = Math.PI / 2.2;
  camera.fov = 45;
  camera.zoom = 1;

  for (const slot of targets) {
    if (!slot || !slot.viewer || !slot.viewer.model) {
      continue;
    }
    if (slot.baseRadius <= 0) {
      captureBaseRadius(slot);
    }
    state.suppress[slot.name] = Date.now() + 400;
    applyCameraTo(slot);
  }

  post('cameraChanged', {
    slot: 'all',
    theta: 0,
    phi: Number(camera.phi.toFixed(4)),
    radius: Number(camera.lastRadius.toFixed(4))
  });
}

/**
 * 单槽位聚焦：通过 #stage 上的 data-focus 属性隐藏另一侧槽位与分隔线，
 * 由 CSS 把聚焦槽位铺满整个舞台（单模型全屏）。slot 为 none 恢复左右双槽位。
 * 不销毁任何 WebGL 资源，恢复时模型与相机状态原样保留。
 */
function setFocusSlot(payload) {
  const stage = document.getElementById('stage');
  if (!stage) {
    return;
  }
  const which = String(payload.slot || 'none').toUpperCase();
  let visibleNames;
  if (which === 'A' || which === 'B') {
    stage.setAttribute('data-focus', which);
    visibleNames = [which];
  } else {
    stage.removeAttribute('data-focus');
    visibleNames = ['A', 'B'];
  }

  // 槽位宽度变了：重新以 model-viewer 自动框选取景距离为基准，
  // 保持当前的 theta / phi / zoom，让小窗变全屏后模型真正铺满而不是显得偏小。
  refitVisibleSlots(visibleNames);
}

function refitVisibleSlots(names) {
  window.requestAnimationFrame(() => {
    if (state.disposed) {
      return;
    }
    for (const name of names) {
      const slot = slots[name];
      const viewer = slot && slot.viewer;
      if (!viewer || !viewer.model) {
        continue;
      }
      slot.baseRadius = 0;
      try {
        viewer.setAttribute('camera-orbit',
          num(camera.theta, '0') + 'rad ' + num(camera.phi, '1.2') + 'rad auto');
        viewer.setAttribute('camera-target', 'auto');
      } catch (error) { /* ignore */ }
      state.suppress[name] = Date.now() + 300;
      // 再等两帧：等 model-viewer 按新槽位尺寸完成自动框选后读取基准距离
      window.requestAnimationFrame(() => {
        window.requestAnimationFrame(() => {
          if (state.disposed || !viewer.model) {
            return;
          }
          captureBaseRadius(slot);
          applyCameraTo(slot);
        });
      });
    }
  });
}

/* ------------------------------------------------------------------ */
/* 法线视图手势（仅作用于叠加 canvas）                                  */
/* ------------------------------------------------------------------ */

function bindNormalGestures() {
  for (const name of ['A', 'B']) {
    const slot = slots[name];
    const canvas = slot.canvas;
    const pointers = new Map();
    let lastPinch = 0;

    canvas.addEventListener('pointerdown', (event) => {
      canvas.setPointerCapture(event.pointerId);
      pointers.set(event.pointerId, { x: event.clientX, y: event.clientY });
    });

    canvas.addEventListener('pointermove', (event) => {
      const previous = pointers.get(event.pointerId);
      if (!previous) {
        return;
      }
      pointers.set(event.pointerId, { x: event.clientX, y: event.clientY });

      if (pointers.size === 1) {
        const dx = event.clientX - previous.x;
        const dy = event.clientY - previous.y;
        camera.theta -= dx * 0.006;
        camera.phi = Math.min(Math.PI - 0.08, Math.max(0.08, camera.phi - dy * 0.006));
      } else if (pointers.size >= 2) {
        const values = [...pointers.values()];
        const distance = Math.hypot(values[0].x - values[1].x, values[0].y - values[1].y);
        if (lastPinch > 0 && distance > 0) {
          camera.zoom = clamp(camera.zoom * (lastPinch / distance), ZOOM_MIN, ZOOM_MAX);
        }
        lastPinch = distance;
      }
    });

    const endPointer = (event) => {
      pointers.delete(event.pointerId);
      if (pointers.size < 2) {
        lastPinch = 0;
      }
      if (pointers.size === 0) {
        syncFromNormalToViewers();
      }
    };

    canvas.addEventListener('pointerup', endPointer);
    canvas.addEventListener('pointercancel', endPointer);
    canvas.addEventListener('pointerleave', endPointer);

    canvas.addEventListener('wheel', (event) => {
      event.preventDefault();
      camera.zoom = clamp(camera.zoom * Math.exp(event.deltaY * 0.0012), ZOOM_MIN, ZOOM_MAX);
      syncFromNormalToViewers();
    }, { passive: false });

    canvas.addEventListener('dblclick', () => {
      resetCamera({ slot: name });
    });
  }
}

/** 法线视图里调整完相机后，回写到两个 model-viewer，切回纹理时视角不变 */
function syncFromNormalToViewers() {
  for (const name of ['A', 'B']) {
    const slot = slots[name];
    if (!slot.viewer.model) {
      continue;
    }
    state.suppress[slot.name] = Date.now() + 220;
    applyCameraTo(slot);
  }
  post('cameraChanged', {
    slot: 'all',
    theta: Number(camera.theta.toFixed(4)),
    phi: Number(camera.phi.toFixed(4)),
    radius: Number(camera.lastRadius.toFixed(4))
  });
}

/* ------------------------------------------------------------------ */
/* 模型参数统计                                                        */
/* ------------------------------------------------------------------ */

/**
 * 纹理图片可能晚于 model-viewer 的 load 事件完成解码（尤其是大图 / KTX2），
 * 首次统计若发现仍有纹理尺寸未知，会在该延迟后补测一次。
 */
const STATS_TEXTURE_RETRY_MS = 700;

/**
 * 统计用的 glTF 缓存。
 *
 * 只有「从 model-viewer 的 model 里找不到可遍历场景」时才会用到：
 * 此时用 GLTFLoader 自己解析一遍。
 * 刻意与法线视图的 state.gltfCache 分开：那边缓存的是 Scene，
 * 且会被 destroyNormal() 主动删除，两者混用会互相干扰。
 */
const statsGltfCache = new Map();

function resolveGltfForStats(url) {
  if (!url) {
    return Promise.reject(new Error('EMPTY_URL'));
  }
  const cached = statsGltfCache.get(url);
  if (cached) {
    return cached;
  }
  const promise = gltfLoader.loadAsync(url);
  statsGltfCache.set(url, promise);
  promise.catch(function () { statsGltfCache.delete(url); });
  return promise;
}

/**
 * 释放兜底统计解析出来的 glTF。
 *
 * 这些场景只给统计用、从不渲染，所以可以安全地 dispose；
 * 不清会随页面存活一直占着几何/贴图内存。
 */
function disposeStatsCache() {
  statsGltfCache.forEach(function (promise) {
    promise
      .then(function (gltf) {
        const scene = gltf && gltf.scene;
        if (!scene || typeof scene.traverse !== 'function') {
          return;
        }
        scene.traverse(function (child) {
          if (!child.isMesh) {
            return;
          }
          if (child.geometry && child.geometry.dispose) {
            child.geometry.dispose();
          }
          const materials = Array.isArray(child.material) ? child.material : [child.material];
          for (let i = 0; i < materials.length; i += 1) {
            const material = materials[i];
            if (material && material.dispose) {
              material.dispose();
            }
          }
        });
      })
      .catch(function () { /* 解析失败的 promise 无需释放 */ });
  });
  statsGltfCache.clear();
}

/** 动画片段数量：优先 model.animations，其次 glTF JSON。 */
function countAnimations(model) {
  if (model && Array.isArray(model.animations) && model.animations.length > 0) {
    return model.animations.length;
  }
  const parser = model && model.parser;
  const json = parser && parser.json;
  if (json && Array.isArray(json.animations)) {
    return json.animations.length;
  }
  return 0;
}

/**
 * 从 Resource Timing 读取实际传输字节数。
 * appassets 走的是 WebView 自定义协议，通常拿不到（返回 null），
 * 此时由 Kotlin 侧用数据库里的精确文件大小补齐。
 */
function readResourceBytes(url) {
  if (!url || typeof performance === 'undefined' || typeof performance.getEntriesByName !== 'function') {
    return null;
  }
  try {
    const entries = performance.getEntriesByName(url);
    for (let i = entries.length - 1; i >= 0; i -= 1) {
      const size = Number(entries[i].encodedBodySize || entries[i].transferSize || 0);
      if (size > 0) {
        return size;
      }
    }
  } catch (error) { /* ignore */ }
  return null;
}

/**
 * 对某个槽位做一次参数统计并上报。
 *
 * 令牌机制：模型切换 / 清空时 statsToken 自增，分析结果回来时若令牌已变就丢弃，
 * 保证「快速连续切换模型」不会出现参数张冠李戴。
 *
 * @param {object} slot 槽位
 * @param {number} attempt 已重试次数（纹理尺寸可能还没就绪）
 */
function requestModelStats(slot, attempt) {
  const viewer = slot.viewer;
  const model = viewer ? viewer.model : null;
  const root = pickStatsRoot(model);
  const token = ++slot.statsToken;
  const fileSizeBytes = readResourceBytes(slot.url);

  const report = function (stats) {
    if (state.disposed || slot.statsToken !== token) {
      return; // 模型已经换掉了，结果作废
    }

    const previous = slot.stats;
    // 补测只在「纹理更完整」时才覆盖：灰模模式会临时清空材质贴图，
    // 此时补测会把纹理数读成 0，若直接覆盖反而把第一次的正确答案弄丢。
    if (previous && (attempt || 0) > 0 && stats.textureCount < previous.textureCount) {
      return;
    }

    slot.stats = stats;
    post('modelStats', {
      slot: slot.name,
      modelId: slot.modelId,
      stats: stats
    });

    if (stats.texturePending > 0 && (attempt || 0) < 1) {
      window.setTimeout(function () {
        if (!state.disposed && slot.statsToken === token) {
          requestModelStats(slot, (attempt || 0) + 1);
        }
      }, STATS_TEXTURE_RETRY_MS);
    }
  };

  if (root) {
    analyzeModel(root, {
      animationCount: countAnimations(model),
      fileSizeBytes: fileSizeBytes
    })
      .then(report)
      .catch(function (error) {
        console.warn('[3DCompare] 参数统计失败 slot=' + slot.name, error);
      });
    return;
  }

  // 从 model-viewer 的 model 里解析不到可遍历场景，用 GLTFLoader 自己解析一遍。
  // 代价是一次额外解析（有独立缓存，不会反复下载），但能保证参数不会永远缺失。
  console.warn('[3DCompare][STATS] 无法从 model 解析场景，改用 GLTFLoader 兜底 slot='
    + slot.name + ' ' + describeModelStructure(model));

  resolveGltfForStats(slot.url)
    .then(function (gltf) {
      const scene = gltf && gltf.scene;
      const animations = gltf && Array.isArray(gltf.animations) ? gltf.animations.length : 0;
      return analyzeModel(scene, {
        animationCount: animations,
        fileSizeBytes: fileSizeBytes
      });
    })
    .then(report)
    .catch(function (error) {
      console.warn('[3DCompare] 参数统计兜底失败 slot=' + slot.name, error);
      // 连兜底都失败：明确告诉界面「拿不到参数」，而不是一直转圈
      report({ available: false });
    });
}

/* ------------------------------------------------------------------ */
/* model-viewer 事件绑定                                               */
/* ------------------------------------------------------------------ */

function describeForDiagnostics(viewer) {
  try {
    const canvas = viewer.shadowRoot ? viewer.shadowRoot.querySelector('canvas') : null;
    const model = viewer.model || null;
    let bounds = 'n/a';
    if (model && typeof model.getBoundingBox === 'function') {
      try {
        const box = model.getBoundingBox();
        const size = box.getSize();
        const center = box.getCenter();
        bounds = 'size=' + [size.x, size.y, size.z]
          .map(function (v) { return Number(v).toFixed(4); }).join(',') +
          ' center=' + [center.x, center.y, center.z]
            .map(function (v) { return Number(v).toFixed(4); }).join(',');
      } catch (e) { bounds = 'box-error:' + e; }
    }
    const orbit = (function () {
      try { const o = viewer.getCameraOrbit(); return 'theta=' + o.theta + ' phi=' + o.phi + ' radius=' + o.radius; }
      catch (e) { return 'orbit-error:' + e; }
    })();
    const target = (function () {
      try { const t = viewer.getCameraTarget(); return t.x + ',' + t.y + ',' + t.z; }
      catch (e) { return 'target-error:' + e; }
    })();
    const gl = (function () {
      try { return canvas && (canvas.getContext('webgl2') || canvas.getContext('webgl')) ? 'ok' : 'none'; }
      catch (e) { return 'gl-error:' + e; }
    })();
    return 'model=' + (model ? 'yes' : 'no') + ' bounds[' + bounds + '] orbit[' + orbit +
      '] target[' + target + '] canvas=' + (canvas ? canvas.width + 'x' + canvas.height : 'null') +
      ' cssSize=' + viewer.clientWidth + 'x' + viewer.clientHeight + ' webgl=' + gl;
  } catch (error) {
    return 'diagnostics-failed:' + error;
  }
}

function bindViewerEvents() {
  for (const name of ['A', 'B']) {
    const slot = slots[name];
    const viewer = slot.viewer;

    viewer.addEventListener('load', () => {
      slot.status = 'loaded';
      const now = (window.performance && performance.now) ? performance.now() : Date.now();
      const duration = Math.max(0, Math.round(now - slot.loadStartedAt));
      showHint(slot, '');

      // 关键：先强制回到 model-viewer 的自动框选（radius=auto），这是本模型
      // 「刚好框满」的距离，作为该槽位的 1.0 倍基准（baseRadius）；
      // 再在下一帧读取它并套上共享的 theta / phi / fov / zoom。
      // 这样纹理 / 灰模 / 法线三条渲染路径共用同一套取景语义，
      // 既不会跨模型传播绝对值半径或目标点，也不会因为拿不到包围盒而失去同步。
      slot.baseRadius = 0;
      try {
        viewer.setAttribute('camera-orbit',
          num(camera.theta, '0') + 'rad ' + num(camera.phi, '1.2') + 'rad auto');
        viewer.setAttribute('camera-target', 'auto');
      } catch (error) { /* ignore */ }

      state.suppress[slot.name] = Date.now() + 300;

      window.requestAnimationFrame(() => {
        if (state.disposed || !viewer.model) {
          return;
        }
        captureBaseRadius(slot);
        applyCameraTo(slot);

        const peer = otherSlot(slot.name);
        if (state.syncEnabled && peer.viewer && peer.viewer.model && peer.baseRadius > 0) {
          state.suppress[peer.name] = Date.now() + 300;
          applyCameraTo(peer);
        }

        // 取景基准就绪后再套用当前视图模式，保证法线视图第一帧就用对距离
        applyCurrentModeTo(slot);
      });

      // 诊断：确认模型真的进入了场景、相机是否合理、WebGL 是否可用。
      // 这类问题（模型已加载但画面全黑）在没有日志时几乎无法定位。
      console.log('[3DCompare][DIAG] slot=' + slot.name + ' ' + describeForDiagnostics(viewer));

      post('modelLoaded', {
        slot: slot.name,
        modelId: slot.modelId,
        durationMs: duration
      });

      // 参数统计：直接分析已加载的 model.scene，不重新下载模型
      requestModelStats(slot, 0);
    });

    viewer.addEventListener('error', (event) => {
      slot.status = 'error';
      const detail = event && event.detail ? event.detail : {};
      post('modelError', {
        slot: slot.name,
        modelId: slot.modelId,
        code: String(detail.type || 'LOAD_FAILED'),
        message: String(detail.message || '模型加载失败')
      });
    });

    viewer.addEventListener('progress', (event) => {
      const detail = event && event.detail ? event.detail : {};
      const total = Number(detail.totalProgress);
      if (Number.isFinite(total)) {
        post('modelProgress', {
          slot: slot.name,
          progress: Math.max(0, Math.min(1, total))
        });
      }
    });

    viewer.addEventListener('camera-change', () => onCameraChange(slot));

    viewer.addEventListener('model-visibility', (event) => {
      const detail = event && event.detail ? event.detail : {};
      post('userAction', {
        action: detail.visible ? 'modelVisible' : 'modelHidden',
        slot: slot.name
      });
    });
  }
}

/* ------------------------------------------------------------------ */
/* 指令注册 / 释放                                                     */
/* ------------------------------------------------------------------ */

function dispose() {
  if (state.disposed) {
    return;
  }
  state.disposed = true;

  for (const name of ['A', 'B']) {
    const slot = slots[name];
    destroyNormal(slot);
    restoreMaterials(slot);
    try {
      slot.viewer.removeAttribute('src');
    } catch (error) { /* ignore */ }
  }

  stopNormalLoopIfIdle();
  state.gltfCache.clear();
  disposeStatsCache();

  // 主动释放 WebGL 上下文，避免 WebView 销毁后 GPU 资源滞留
  for (const name of ['A', 'B']) {
    try {
      const viewer = slots[name].viewer;
      if (viewer && typeof viewer.destroy === 'function') {
        viewer.destroy();
      }
    } catch (error) { /* ignore */ }
  }

  post('disposed', {});
}

function registerCommands() {
  host.on('loadModel', loadModel);
  host.on('clearSlot', clearSlot);
  host.on('setViewMode', setViewMode);
  host.on('setSyncEnabled', setSyncEnabled);
  host.on('resetCamera', resetCamera);
  host.on('setFocusSlot', setFocusSlot);
  host.on('dispose', dispose);
  // 原生可能错过早期 ready 事件，ping 时补发一次，保证指令队列能被唤醒
  host.on('ping', () => {
    host.post('ready', { engine: 'model-viewer+three', protocolVersion: 1, replying: 'ping' });
  });
}

function boot() {
  if (!host) {
    console.error('[3DCompare] AppHost 未初始化');
    return;
  }
  registerCommands();
  bindViewerEvents();
  bindNormalGestures();

  window.addEventListener('pagehide', dispose);
  window.addEventListener('beforeunload', dispose);
}

boot();
