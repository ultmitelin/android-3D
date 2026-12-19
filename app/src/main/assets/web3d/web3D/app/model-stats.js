/**
 * ModelStatsAnalyzer —— 从「已加载」的 three.js 场景中统计模型技术参数
 * =====================================================================
 * 设计原则（与 App 其余部分的取舍保持一致）：
 *
 *   1. **只读**：只读取 geometry 属性、材质引用与图片尺寸，绝不 dispose 任何
 *      仍被渲染器使用的 Geometry / Material / Texture，也不会因为统计而触发
 *      模型重新下载。
 *
 *   2. **不重复加载**：分析对象就是 model-viewer 已经解析好的 model.scene，
 *      而不是再发一次 GLTFLoader.loadAsync —— 后者会让同一份 GLB 在内存里
 *      出现两三份副本（model-viewer 一份、法线视图缓存一份、统计再一份）。
 *
 *   3. **不阻塞**：几何统计按时间片（YIELD_MS）让出主线程；表面积这种 O(三角形)
 *      的计算还有独立预算（AREA_TRIANGLE_BUDGET），超预算就放弃该项，
 *      让 UI 显示「暂不可用」，而不是让整页卡住。
 *
 *   4. **不伪造**：任何无法可靠获取的指标都返回 null / 计数 0，绝不用估算值
 *      冒充精确值。例如 Draw Calls 用 geometry.groups 推导，会额外标记
 *      drawCallsExact=false，UI 显示为「≈ N」。
 *
 * 关于图元模式（primitive mode）：
 *   glTF 的 primitive 可能是 TRIANGLES / TRIANGLE_STRIP / TRIANGLE_FAN / POINTS /
 *   LINES / LINE_STRIP / LINE_LOOP。GLTFLoader 在解析时已经：
 *     · 把描边/扇面**转换成普通三角面**（toTrianglesDrawMode）；
 *     · 把 POINTS 建成 THREE.Points、把 LINES 系列建成 THREE.Line 家族。
 *   因此对「已加载场景」我们主要依据对象类型（isPoints / isLine）分流；
 *   同时仍保留 geometry.drawMode 分支，用于兜底处理未经过转换的自定义几何体。
 *   这样绝不会把 POINTS / LINES 误算成三角面。
 *
 * 注意 geometry.drawMode 用的是 three.js 自己的 DrawMode 枚举（TriangleStrip=1），
 * 不是 WebGL 的 gl.TRIANGLE_STRIP（=5）。两套枚举混用会让 strip/fan 被当成线跳过，
 * 导致面数静默变成 0。具体见下方常量注释。
 */

import * as THREE from 'three';

/** 表面积计算预算（三角形个数）；超过后放弃该项并标记 truncated。 */
const AREA_TRIANGLE_BUDGET = 400000;

/** 单次让出主线程前允许连续占用的毫秒数。 */
const YIELD_MS = 6;

/** 每处理多少个三角形检查一次时间（位掩码，必须为 2^n - 1）。 */
const YIELD_CHECK_MASK = 0x3fff;

/*
 * 图元种类用内部字符串表示，而不是数字枚举——因为这里有两套完全不同的枚举，
 * 混用会静默算错（已实际踩过）：
 *
 *   · WebGL 的 gl.TRIANGLES = 4、gl.TRIANGLE_STRIP = 5、gl.TRIANGLE_FAN = 6
 *   · three.js 的 geometry.drawMode：TrianglesDrawMode = 0
 *                                     TriangleStripDrawMode = 1
 *                                     TriangleFanDrawMode = 2
 *
 * 前者用于向 GPU 下指令，后者是 geometry 上的属性值，取值毫无重叠。
 * 用字符串中转可以完全避开这个陷阱，也让下面的判断更可读。
 */
const KIND_TRIANGLES = 'triangles';
const KIND_STRIP = 'strip';
const KIND_FAN = 'fan';
const KIND_POINTS = 'points';
const KIND_LINES = 'lines';

/** three.js DrawMode 取值（不依赖 THREE 是否导出这些常量名）。 */
const THREE_DRAW_TRIANGLES = 0;
const THREE_DRAW_TRIANGLE_STRIP = 1;
const THREE_DRAW_TRIANGLE_FAN = 2;

function nowMs() {
  return (typeof performance !== 'undefined' && typeof performance.now === 'function')
    ? performance.now()
    : Date.now();
}

/**
 * 让出主线程。
 *
 * 不能只依赖 requestAnimationFrame：那会强制等一帧（~16ms），大模型上会让统计
 * 慢上好几倍。setTimeout(0) 已经把控制权交回事件循环，渲染帧与手势事件可以插入。
 */
function yieldToMain() {
  return new Promise(function (resolve) {
    setTimeout(resolve, 0);
  });
}

function round(value, digits) {
  if (!Number.isFinite(value)) {
    return null;
  }
  const factor = Math.pow(10, digits);
  const scaled = Math.round(value * factor) / factor;
  return Object.is(scaled, -0) ? 0 : scaled;
}

/* ------------------------------------------------------------------ */
/* 类型判定 / 尺寸读取                                                 */
/* ------------------------------------------------------------------ */

/**
 * 判定一个属性值是否为纹理。
 *
 * 优先用 three.js 自己的 isTexture 标记（最可靠）；为了兼容结构近似的自定义
 * 材质属性，再加一层结构判断（有 uuid + image + mapping）。
 */
function isTexture(value) {
  if (!value || typeof value !== 'object') {
    return false;
  }
  if (value.isTexture === true) {
    return true;
  }
  return typeof value.uuid === 'string' && ('image' in value) && ('mapping' in value);
}

/**
 * 读取纹理图片的真实像素尺寸。
 *
 * 支持的图片来源：
 *   · HTMLImageElement   → naturalWidth / naturalHeight（未解码完成时为 0）
 *   · ImageBitmap        → width / height
 *   · HTMLCanvasElement  → width / height
 *   · HTMLVideoElement   → videoWidth / videoHeight
 *   · CompressedTexture  → mipmaps[0].width / height
 *
 * 图片尚未加载完成时一律返回 null，调用方据此把该纹理标记为 pending，
 * 而不是上报 0×0 把「没拿到」伪装成「尺寸为零」。
 */
function sizeOfTexture(texture) {
  if (!texture) {
    return null;
  }
  const image = texture.image || (texture.source ? texture.source.data : null);

  if (image) {
    const width = Number(image.width || image.naturalWidth || image.videoWidth || 0);
    const height = Number(image.height || image.naturalHeight || image.videoHeight || 0);
    if (width > 0 && height > 0) {
      return { width: Math.round(width), height: Math.round(height) };
    }
  }

  // 压缩纹理（KTX2 / DDS 等）没有 image，但 mipmaps 里带尺寸
  const mipmaps = texture.mipmaps;
  if (Array.isArray(mipmaps) && mipmaps.length > 0) {
    const base = mipmaps[0];
    if (base && base.width > 0 && base.height > 0) {
      return { width: Math.round(base.width), height: Math.round(base.height) };
    }
  }

  return null;
}

/**
 * 解析对象的图元种类。
 *
 * 顺序很重要：先看对象类型（GLTFLoader 已按 primitive mode 建了不同的对象），
 * 再看 geometry.drawMode（兜底：未经转换的自定义几何体）。
 */
function primitiveKindOf(object, geometry) {
  if (object.isPoints) {
    return KIND_POINTS;
  }
  if (object.isLine || object.isLineSegments || object.isLineLoop) {
    return KIND_LINES;
  }
  const drawMode = geometry && geometry.drawMode;
  if (drawMode === THREE_DRAW_TRIANGLE_STRIP) {
    return KIND_STRIP;
  }
  if (drawMode === THREE_DRAW_TRIANGLE_FAN) {
    return KIND_FAN;
  }
  // TrianglesDrawMode(0) 与未设置都按普通三角面处理
  return KIND_TRIANGLES;
}

function isTriangleKind(kind) {
  return kind === KIND_TRIANGLES || kind === KIND_STRIP || kind === KIND_FAN;
}

/**
 * 一条图元内实际要绘制的索引区间。
 *
 * 需要同时考虑三件事：
 *   · geometry.drawRange（只渲染属性的一部分）；
 *   · geometry.groups（多材质时把索引切成若干段，每段一次 draw call）；
 *   · index 存在与否（indexed 用 index.count 作为顶点总量基准）。
 *
 * 返回值是「索引空间」的区间；非 indexed 几何体里索引空间 == 顶点空间。
 */
function primitivesOf(geometry, vertexTotal) {
  const range = geometry.drawRange || { start: 0, count: Infinity };
  const rawStart = Number(range.start);
  const rangeStart = Math.max(0, Math.min(Number.isFinite(rawStart) ? rawStart : 0, vertexTotal));
  const rawCount = Number(range.count);
  const rangeCount = Number.isFinite(rawCount) ? Math.max(0, rawCount) : vertexTotal;
  const rangeEnd = Math.min(vertexTotal, rangeStart + rangeCount);

  const groups = Array.isArray(geometry.groups)
    ? geometry.groups.filter(function (group) {
      return group && Number(group.count) > 0;
    })
    : [];

  // 只有一个 group 等价于「整段绘制」，走下面的单区间分支即可
  if (groups.length > 1) {
    const list = [];
    for (const group of groups) {
      const rawGroupStart = Number(group.start) || 0;
      const start = Math.max(rangeStart, Math.min(vertexTotal, rawGroupStart));
      const end = Math.max(start, Math.min(rangeEnd, start + Number(group.count)));
      if (end > start) {
        list.push({ start: start, count: end - start });
      }
    }
    if (list.length > 0) {
      return list;
    }
  }

  return rangeEnd > rangeStart ? [{ start: rangeStart, count: rangeEnd - rangeStart }] : [];
}

/** 一段图元能产生多少个三角形（非三角形图元恒为 0，绝不混算）。 */
function trianglesOf(kind, count) {
  if (kind === KIND_TRIANGLES) {
    return Math.floor(count / 3);
  }
  if (kind === KIND_STRIP || kind === KIND_FAN) {
    return Math.max(0, count - 2);
  }
  return 0;
}

/* ------------------------------------------------------------------ */
/* 材质 / 纹理收集                                                     */
/* ------------------------------------------------------------------ */

/**
 * 收集一个材质上「实际被引用」的纹理。
 *
 * 为什么遍历所有自有属性而不是硬编码 map/normalMap/…：
 *   · 标准 PBR 材质（MeshStandardMaterial / MeshPhysicalMaterial）有 20+ 个贴图槽；
 *   · model-viewer 的 glTF 材质是它自己的包装对象，属性名与 three.js 不完全一致；
 *   · 自定义 ShaderMaterial 的纹理藏在 uniforms 里。
 * 因此用「值是不是 Texture」来判定，既覆盖标准槽位，也能带出自定义纹理，
 * 且天然不会把非纹理属性（颜色、系数）算进来。
 *
 * 另外会读 __compareCache：灰模模式会把材质上的贴图临时置空，缓存里存着原值，
 * 统计时若只读当前材质状态，就会在灰模下错误地报告「没有纹理」。
 */
function collectTextures(material, register) {
  if (!material || typeof material !== 'object') {
    return;
  }

  const keys = Object.keys(material);
  for (let i = 0; i < keys.length; i += 1) {
    const key = keys[i];
    if (key.charAt(0) === '_') {
      continue;
    }
    const value = material[key];
    if (isTexture(value)) {
      register(value, key);
    } else if (Array.isArray(value)) {
      for (let j = 0; j < value.length; j += 1) {
        if (isTexture(value[j])) {
          register(value[j], key);
        }
      }
    }
  }

  // ShaderMaterial: uniforms.<name>.value（可能是纹理或纹理数组）
  const uniforms = material.uniforms;
  if (uniforms && typeof uniforms === 'object') {
    const uniformKeys = Object.keys(uniforms);
    for (let i = 0; i < uniformKeys.length; i += 1) {
      const entry = uniforms[uniformKeys[i]];
      if (!entry || typeof entry !== 'object') {
        continue;
      }
      const value = entry.value;
      if (isTexture(value)) {
        register(value, uniformKeys[i]);
      } else if (Array.isArray(value)) {
        for (let j = 0; j < value.length; j += 1) {
          if (isTexture(value[j])) {
            register(value[j], uniformKeys[i]);
          }
        }
      }
    }
  }

  // 灰模模式缓存下来的原始贴图（当前材质上已被置空）
  const cache = material.__compareCache;
  if (cache && typeof cache === 'object') {
    const cacheKeys = Object.keys(cache);
    for (let i = 0; i < cacheKeys.length; i += 1) {
      const value = cache[cacheKeys[i]];
      if (isTexture(value)) {
        register(value, cacheKeys[i]);
      }
    }
  }
}

/* ------------------------------------------------------------------ */
/* 主入口                                                              */
/* ------------------------------------------------------------------ */

/**
 * 判断一个值是否「像」three.js 的 Object3D。
 *
 * 只做结构判断（traverse + updateMatrixWorld），不用 instanceof：
 * model-viewer 打包的是它自己的 three 副本，与页面里 import 的 three 不是同一个类，
 * instanceof 必然返回 false，但对象能力完全一致。
 */
function isObject3DLike(value) {
  return !!value && typeof value === 'object'
    && typeof value.traverse === 'function'
    && typeof value.updateMatrixWorld === 'function';
}

/**
 * 从 model-viewer 的 `model` 对象里找出真正可遍历的场景根。
 *
 * 为什么不只读 `model.scene`：
 *   · `model` 是 model-viewer 自己的 `Model` 类（不是 Object3D），
 *     `model.scene` 在不同版本里可能是 `ModelScene` 包装，也可能直接是 `Scene`；
 *   · 部分版本通过 `model.scenes[]` 暴露，或在 `scene.scene` 上再包一层。
 * 这里按候选顺序逐个结构判断，拿到第一个可遍历的就返回，避免绑死单一属性名。
 *
 * @returns {Object3D|null} 拿不到时返回 null，由调用方决定如何降级
 */
export function pickStatsRoot(model) {
  if (!model) {
    return null;
  }
  const nested = model.scene && model.scene.scene;
  const first = Array.isArray(model.scenes) ? model.scenes[0] : null;
  const candidates = [model.scene, nested, first, model];

  for (let i = 0; i < candidates.length; i += 1) {
    const candidate = candidates[i];
    if (isObject3DLike(candidate) && countRenderables(candidate) > 0) {
      return candidate;
    }
  }

  // 所有候选都没内容：返回 null 让调用方走 GLTFLoader 兜底，
  // 而不是把「空壳场景」当成真实结果上报一堆 0。
  return null;
}

/** 数一个场景里真正参与渲染的对象数，用于判定候选场景是否有效。 */
function countRenderables(object) {
  let count = 0;
  object.traverse(function (child) {
    if (child.isMesh || child.isPoints || child.isLine) {
      count += 1;
    }
  });
  return count;
}

/** 把一个对象的结构压缩成一行日志，用于排查「参数全是暂不可用」。 */
export function describeModelStructure(model) {
  if (!model) {
    return 'model=null';
  }
  const keys = Object.keys(model).slice(0, 16).join(',');
  const scene = model.scene;
  const sceneKeys = scene && typeof scene === 'object'
    ? Object.keys(scene).slice(0, 12).join(',')
    : String(scene);
  return 'modelKeys=[' + keys + '] sceneKeys=[' + sceneKeys + ']'
    + ' sceneIsObject3D=' + isObject3DLike(scene)
    + ' modelIsObject3D=' + isObject3DLike(model);
}

/**
 * 分析一个已加载的模型场景。
 *
 * @param {Object3D} root 模型根节点（通常是 model-viewer 的 model.scene）
 * @param {Object} [options]
 * @param {number} [options.animationCount] 动画片段数量（model-viewer 的 model.animations）
 * @param {number|null} [options.fileSizeBytes] 已从其他途径获知的原始文件大小
 * @returns {Promise<Object>} 统计结果；任何异常都会退化为「部分字段为空」的结果
 */
export async function analyzeModel(root, options) {
  const opts = options || {};

  const result = {
    /**
     * 是否真的分析到了场景。false 表示「根本拿不到可遍历的对象」，
     * 与「分析成功但这个模型确实没有材质」是两件事，UI 必须区分显示。
     */
    available: false,
    // A. 几何
    vertexCount: 0,
    uniqueVertexCount: 0,
    triangleCount: 0,
    // B. 场景
    meshCount: 0,
    nodeCount: 0,
    // C. 材质
    materialCount: 0,
    textureCount: 0,
    // D. 资源
    fileSizeBytes: Number.isFinite(opts.fileSizeBytes) ? opts.fileSizeBytes : null,
    textures: [],
    textureTotalPixels: 0,
    boundingBox: null,
    surfaceArea: null,
    drawCalls: 0,
    drawCallsExact: false,
    // 扩展
    hasAnimation: (Number(opts.animationCount) || 0) > 0,
    animationCount: Number(opts.animationCount) || 0,
    hasSkeleton: false,
    skinnedMeshCount: 0,
    instancedMeshCount: 0,
    instanceCount: 0,
    pointCount: 0,
    lineCount: 0,
    texturePending: 0,
    truncated: false,
    /** 长度单位为「模型单位」：glTF 没有强制物理单位，不能标成 mm/cm。 */
    unit: 'model'
  };

  if (!root || typeof root.traverse !== 'function') {
    return result;
  }

  try {
    root.updateMatrixWorld(true);

    /* ---------------- 1. 单次遍历场景树 ---------------- */
    const renderables = [];
    const materials = new Set();
    const textureMap = new Map(); // uuid -> { name, texture }

    const registerTexture = function (texture, name) {
      if (!textureMap.has(texture.uuid)) {
        textureMap.set(texture.uuid, { name: String(name || 'texture'), texture: texture });
      }
    };

    const registerMaterial = function (material) {
      if (!material || typeof material !== 'object' || materials.has(material)) {
        return;
      }
      materials.add(material);
      collectTextures(material, registerTexture);
    };

    root.traverse(function (object) {
      // nodeCount：场景树里的每个 Object3D（含根节点）。范围仅限模型自身，
      // App 自己添加的灯光/网格/辅助对象不在这里，所以不会被算进去。
      result.nodeCount += 1;

      if (object.isBone) {
        result.hasSkeleton = true;
      }
      if (object.isSkinnedMesh) {
        result.hasSkeleton = true;
        result.skinnedMeshCount += 1;
      }

      if (object.isMesh || object.isPoints || object.isLine) {
        renderables.push(object);
        if (Array.isArray(object.material)) {
          for (let i = 0; i < object.material.length; i += 1) {
            registerMaterial(object.material[i]);
          }
        } else {
          registerMaterial(object.material);
        }
      }
    });

    /* ---------------- 2. 几何统计（含表面积） ---------------- */
    const budget = { remaining: AREA_TRIANGLE_BUDGET };
    const uniqueGeometries = new Set();

    let areaTotal = 0;
    let areaValid = true;
    let checkCounter = 0;
    let lastYieldAt = nowMs();

    const vertexA = new THREE.Vector3();
    const vertexB = new THREE.Vector3();
    const vertexC = new THREE.Vector3();

    for (let index = 0; index < renderables.length; index += 1) {
      const object = renderables[index];
      const geometry = object.geometry;
      if (!geometry) {
        continue;
      }

      const kind = primitiveKindOf(object, geometry);
      const position = typeof geometry.getAttribute === 'function'
        ? geometry.getAttribute('position')
        : (geometry.attributes ? geometry.attributes.position : null);
      const positionCount = position && Number.isFinite(position.count) ? position.count : 0;

      // 对象类型计数：Mesh 才是 Mesh；Points / Line 单独计数，避免混为一谈
      if (object.isMesh) {
        result.meshCount += 1;
      } else if (object.isPoints) {
        result.pointCount += 1;
      } else if (object.isLine) {
        result.lineCount += 1;
      }

      // InstancedMesh：一个对象覆盖多个实例，实例数与对象数必须分开统计
      let instances = 1;
      if (object.isInstancedMesh) {
        result.instancedMeshCount += 1;
        instances = Math.max(1, Math.floor(Number(object.count) || 0));
        result.instanceCount += instances;
      }

      // 顶点：按「渲染出来的顶点属性总量」统计（含实例），
      // 这是用户最直观的「顶点数」；唯一顶点数另算，避免共享 geometry 重复累加。
      result.vertexCount += positionCount * instances;
      if (positionCount > 0 && !uniqueGeometries.has(geometry)) {
        uniqueGeometries.add(geometry);
        result.uniqueVertexCount += positionCount;
      }

      // 索引总量：indexed 用 index.count，non-indexed 用 position.count
      const vertexTotal = geometry.index && Number.isFinite(geometry.index.count)
        ? geometry.index.count
        : positionCount;

      const primitives = primitivesOf(geometry, vertexTotal);

      let meshTriangles = 0;
      for (let p = 0; p < primitives.length; p += 1) {
        meshTriangles += trianglesOf(kind, primitives[p].count);
      }
      result.triangleCount += meshTriangles * instances;

      // Draw call：每个 group / 图元段一次调用；InstancedMesh 的多实例仍是一次调用。
      // 这是按几何结构推导的上界，受视锥剔除等影响可能偏大，故标记为「非精确」。
      result.drawCalls += primitives.length;

      /* ---- 表面积：只对三角图元计算，世界坐标 ---- */
      if (isTriangleKind(kind) && meshTriangles > 0 && position && areaValid) {
        const matrix = object.matrixWorld;
        const indexAttribute = geometry.index;

        const areaAt = function (i0, i1, i2) {
          vertexA.set(position.getX(i0), position.getY(i0), position.getZ(i0)).applyMatrix4(matrix);
          vertexB.set(position.getX(i1), position.getY(i1), position.getZ(i1)).applyMatrix4(matrix);
          vertexC.set(position.getX(i2), position.getY(i2), position.getZ(i2)).applyMatrix4(matrix);
          const abx = vertexB.x - vertexA.x;
          const aby = vertexB.y - vertexA.y;
          const abz = vertexB.z - vertexA.z;
          const acx = vertexC.x - vertexA.x;
          const acy = vertexC.y - vertexA.y;
          const acz = vertexC.z - vertexA.z;
          const cx = aby * acz - abz * acy;
          const cy = abz * acx - abx * acz;
          const cz = abx * acy - aby * acx;
          return 0.5 * Math.sqrt(cx * cx + cy * cy + cz * cz);
        };

        const resolveVertex = function (i) {
          return indexAttribute ? indexAttribute.getX(i) : i;
        };

        let meshArea = 0;
        let aborted = false;

        for (let p = 0; p < primitives.length && !aborted; p += 1) {
          const start = primitives[p].start;
          const end = start + primitives[p].count;

          if (kind === KIND_TRIANGLES) {
            for (let i = start; i + 2 < end; i += 3) {
              if (budget.remaining <= 0) {
                aborted = true;
                break;
              }
              meshArea += areaAt(resolveVertex(i), resolveVertex(i + 1), resolveVertex(i + 2));
              budget.remaining -= 1;
              checkCounter += 1;
              if ((checkCounter & YIELD_CHECK_MASK) === 0 && nowMs() - lastYieldAt > YIELD_MS) {
                // eslint-disable-next-line no-await-in-loop
                await yieldToMain();
                lastYieldAt = nowMs();
              }
            }
          } else if (kind === KIND_STRIP) {
            for (let i = start; i + 2 < end; i += 1) {
              if (budget.remaining <= 0) {
                aborted = true;
                break;
              }
              // 条带的绕序逐三角形交替
              const even = ((i - start) & 1) === 0;
              meshArea += even
                ? areaAt(resolveVertex(i), resolveVertex(i + 1), resolveVertex(i + 2))
                : areaAt(resolveVertex(i + 1), resolveVertex(i), resolveVertex(i + 2));
              budget.remaining -= 1;
              checkCounter += 1;
              if ((checkCounter & YIELD_CHECK_MASK) === 0 && nowMs() - lastYieldAt > YIELD_MS) {
                // eslint-disable-next-line no-await-in-loop
                await yieldToMain();
                lastYieldAt = nowMs();
              }
            }
          } else if (kind === KIND_FAN) {
            const first = resolveVertex(start);
            for (let i = start + 1; i + 1 < end; i += 1) {
              if (budget.remaining <= 0) {
                aborted = true;
                break;
              }
              meshArea += areaAt(first, resolveVertex(i), resolveVertex(i + 1));
              budget.remaining -= 1;
              checkCounter += 1;
              if ((checkCounter & YIELD_CHECK_MASK) === 0 && nowMs() - lastYieldAt > YIELD_MS) {
                // eslint-disable-next-line no-await-in-loop
                await yieldToMain();
                lastYieldAt = nowMs();
              }
            }
          }
        }

        if (aborted) {
          // 预算不够：宁可报「暂不可用」，也不上报一个偏小的错误值
          areaValid = false;
          result.truncated = true;
        } else {
          // 实例化模型：几何相同，实例数即倍数（统计的是场景内可见总表面积）
          areaTotal += meshArea * instances;
        }
      }

      if (nowMs() - lastYieldAt > YIELD_MS) {
        // eslint-disable-next-line no-await-in-loop
        await yieldToMain();
        lastYieldAt = nowMs();
      }
    }

    result.surfaceArea = areaValid ? round(areaTotal, 4) : null;

    /* ---------------- 3. 材质 / 纹理汇总 ---------------- */
    result.materialCount = materials.size;

    let totalPixels = 0;
    const textureList = [];
    textureMap.forEach(function (entry) {
      const size = sizeOfTexture(entry.texture);
      if (size) {
        totalPixels += size.width * size.height;
        textureList.push({ name: entry.name, width: size.width, height: size.height });
      } else {
        result.texturePending += 1;
        textureList.push({ name: entry.name, width: null, height: null });
      }
    });

    // 大的排前面，UI 里最重要的信息（主贴图分辨率）不用滚动就能看到
    textureList.sort(function (left, right) {
      const leftPixels = (left.width || 0) * (left.height || 0);
      const rightPixels = (right.width || 0) * (right.height || 0);
      return rightPixels - leftPixels;
    });

    result.textures = textureList;
    result.textureCount = textureMap.size;
    // 只要还有纹理没解码完成，总数就只是「下界」，宁可报 null（暂不可用）
    // 也不上报一个偏小的像素总量。尺寸全部就绪后由重试补齐。
    result.textureTotalPixels = result.texturePending > 0 ? null : totalPixels;

    /* ---------------- 4. 包围盒（世界坐标） ---------------- */
    try {
      const box = new THREE.Box3().setFromObject(root);
      if (!box.isEmpty()) {
        const size = box.getSize(new THREE.Vector3());
        result.boundingBox = {
          x: round(size.x, 6),
          y: round(size.y, 6),
          z: round(size.z, 6)
        };
      }
    } catch (error) {
      result.boundingBox = null;
    }

    result.available = true;
    return result;
  } catch (error) {
    // 统计失败绝不能影响渲染：返回已收集到的部分结果。
    // 只要遍历到过节点，就仍然算「可用」——隐藏掉已经正确的数字反而更槽。
    console.warn('[3DCompare] 模型参数统计中断', error);
    result.available = result.nodeCount > 0;
    result.truncated = true;
    return result;
  }
}
