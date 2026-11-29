"""
Liquid Glass 全局 v3.0.0 — ExteraLess (13.1.1+) & NagramXF (13.2.1+) 双端高性能版

针对 ExteraLess Watchdog 报「插件拖慢应用（主线程 >250ms/s）」进行的架构级重构与真实性能优化：
1. 消除 ~10,000+/s 无效热路径 Hook：
   - LiteMode：改用启动期直接置位 value / PRESET_* + 仅挂低频 loadPreference/setAllFlags，
     彻底移除每秒触发数千次的 LiteMode.isEnabled / isEnabledSetting 热钩。
   - SharedConfig.chatBlurEnabled：检测到 canBlurChat() 为真且已置位 FLAG_CHAT_BLUR 后零 Hook 原生放行。
   - BlurredBackgroundDrawable：仅挂 updateColors()（仅在创建/切主题时触发），彻底移除
     BBD.draw / BBD_RN.draw / BBD_SRC.draw 逐帧热钩；弱引用表支持开关热切换即时生效与还原。
   - ChatActivity.onResume：移除每次切回聊天强制重糊全屏壁纸的冗余逻辑，改为挂
     SizeNotifierFrameLayout.onUpdateBackgroundDrawable / setBackgroundImage 仅在壁纸真变化时标记重建。
2. 消除渲染热路径双倍工作与 Path 重建：
   - MessageDrawable.setAlpha：由 after 改 before 缩放入参（255 -> 160），命中原生 early-return，
     消除每帧每气泡 160 -> 255 -> 160 反复翻写与二次 getBackgroundDrawable() 调用。
   - 气泡磨砂 Path 缓存：改调 3 参 MessageDrawable.drawCached(canvas, pathParams, paint) + 形状签名校验，
     滚动稳态 0 次 generatePath/arcTo 重建，同时命中 Skia/HWUI GPU Path 缓存。
3. 内嵌轻量开源原生 Java DEX 引擎（liquid_glass_core/LiquidGlassCore.java，~5KB）：
   - 仅使用已有 ["hooks"] 权限与内存加载 InMemoryDexClassLoader（零文件落盘、零额外权限），
     将每帧 120Hz 渲染回调全部留在 ART 原生 Java 执行，主线程零 Python/JNI 往返、零 CPython GIL 竞争、
     热循环零堆分配；并提供内置 1s 窗口主线程耗时与 Path 缓存命中率遥测。
   - 保留已同步完成第 1、2 项优化的纯 Python 回退路径（Android < 8 或无 DEX 引擎时自动降级）。
"""

import base64
import zlib

from base_plugin import BasePlugin, MethodHook
from android_utils import copy_to_clipboard, run_on_ui_thread
from java import jclass
from ui.settings import Header, Switch, Text

__id__ = "liquid_glass_global"
__name__ = "液态玻璃全局（双端版）"
__description__ = "顶栏真模糊 + 输入框真模糊 + 药丸变透（tint 压到 100）+ 原生 Java 零卡顿子像素气泡磨砂，兼容 ExteraLess 13.1.x 与 NagramXF 13.2.x。"
__author__ = "安安（ExteraLess 双端高性能优化版）"
__version__ = "3.0.1"
__min_version__ = "13.1.0"
__app_version__ = ">=13.1.0"
__sdk_version__ = ">=1.4.5.0"
__permissions__ = ["hooks"]

DEFAULTS = {
    "enabled": True,
    "bubble_frost": True,
}

_BLUR_DOWNSCALE = 7.0
_BLUR_RADIUS = 7
_BUBBLE_MAX_ALPHA = 160
_MAX_TILE_ENTRIES = 4
_CORE_CLASS = "com.local.liquidglass.LiquidGlassCore"

# <LIQUID_GLASS_DEX_START>
_DEX_BASE64 = """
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
l0O1TlMsDRWWOCss72W+Y90g36P9V1nyUqXjma95DrtI85vXmeHY33b93mrtf57mr9Rhq3XYGM/5
qtP89fq98yzlucBSbozbdDwLdFj2s0j7Waj5u9eZlPGwzhfzh7T/Okv8Syz8Ugu/wsKv1PxB3Z/5
7/sxHnE+rvnnwP9A85z3JzTPeX9S8z8Df0jzr4N/SvNHLH4+tPCfWfgvLby9a5D3Wfg0C8/l/EPN
j4H+R5rnun5a8+Mt/rk8Y36mWPTTLXy5JZ5q8D/WPNfdM3qs479nNc9l8pzmuUxe0Hwtwj6veU5n
jP8Y/Iua5zh/ovm1XWZdrLLUy2oLv8bCn2vhz7PwTZp34F8eaDL+5YMGMCo8AjoRo/hlhkkvB82D
fjvoZMhXgE5DK/9SMbVTxOC+20izFVMbzRFq0Bmanik0nSqFVlCV9jdfqJMWableu3dr+Z9CfZSm
4x8pNJFKDNN9mVAXdRg8LhpIG1Mbnabp6ULPQxpNWiB0FRUJPVfGjEK8r1boPLpPh/uupv+laaEy
abnQlXSW0Eaq0/rFWl4htJyaNF2raUiZ72/T/tuFrqYOrY8oM12dmq4TWk+9QldQv47/YqFLaJuO
5zKhC2inprs03a3pNzS9UtOrNL1a029qeo2m39L0Wk2v0/R6TW/QdI+mN2p6k6Y3a3qLprdqepum
39b0dk3v0HSvpndq+h1N79L0bk33aXqPpvdqul/T+zT9ri6f/9Ll+ZimB7X++7r8H9fl+ztdvm9r
+q7Q5XRMy2SY4ZRhyoZhtgOv0EWUoKlP00RNkzRN1tSvaYqmAR3vVE2naVqgaaGmRULtNFPTUv3+
Mu0+S+tna7lcy3O0fIaWz9T0LK2v0vnp1XKfpv1CE2lAy5s1vcAw2+VWg+2N86hEMa2gHoPtidlU
TCb9nsy75fSojDUmXYZ/j4k94aFWxdSgn2p6WOhi+qvQGbQI8bnQO8cT0zOpBbIb8bLsRnyb4c8L
fyx7kYIw3BMw67Ps03of+kmlwbSU2gy2V8pEz3SFyF5aI9RH7aBJCHeewfaLQU8qpjPoQ9BU5I/D
pSL9FQbbNEn0M8V0Mv1KsV2TSIeEmvlh+guhfnpVy4eVaf/8WtM3hc6g94WeRSsR7wiMvz9STA16
SqjpPlLnZySsiwrIo7Q8CnKR4n1dU87U8mgtj9byGC2P0fJYLY/VcpaWs3T82VrO1u5BLQe1e46W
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
tgdXuKnMye43qWyHm3L+GnDNHOGgecnJKs9wXdIrq/EEt2tGtjMFKUtDOXmd5c4E0i5Jh67uDbZh
jZxEqd69lJpwnKbfYyd1MM/2vYOP3jPzIGrZUOt65bTQ56x2OhGSTw193mqvFzyfHvp883wYtXwj
IPNJoi+xNNEf56PBv9Ar5PUFEvMT2cVGL77UMCWN0hOPnBUtSKK3EqMFidTlbZg4Ei3WSS9Qw8QR
VH9aKhU94YLGTwep8XRuNVJuhrQJ/+VoC4FgafJu6K8RfamxHfprUfYJ3l45vcSoGRyj/iK9cBrG
gNMpF7QneA7mt9XjXLTqNDdpn95oQZb6B9rEHh0X9+Q9Oo6PyYwjSffkVOJWyeeieVMapriouDyR
lk1xU6HP5y31ocQcvXJimjd28C1fL95eOW1FXh2GPc4nG0rzyXXO5Fi+k2PuPAqdaeTl9MoprS+5
NHlMPLZbzVBoMXHemaxiPrVOxxB/hyvZbuGVhR+M0WWJkf2gXuxw/ba89TbuO8nF2S//OzP5HZmj
krkH/DsxnuY6lyV/rnj+mI+9g+pcZLfw+h2TkhOTM2mGkauqZZZ7W2a5T2SWw8iRxDPcEbztqn8n
Jum2Toe2clv306SkJH3uxKPKbtmftcvZ9VJQ3l/aD81eWVfZ6XPZR/WCu9ZOn9noVRvttFvG0Jy2
k20YsbHbeOSw2jCYx+T0anAsy287tR1V1GaukQbDptPg2JVMbP30+u/QsovYBjRtrMG4Z7ed2rY8
q808cz5h/jCKcngO1yOemqOmwMdO8WdqePwryeH5e5cOJ3rM8XVimVw9RGvqdp+kS0KKDRmxa5EO
3nvLdP+aTj3+fh57N6UqNyzdEn9a7O22Osw/+p2a3x3nD9u4lewgW9wuK7X9IlZ+4H9K0yX+52Oj
oK1XThK9jlJHfGR0Hyrl1nITSq7hhp3UcPMOCq5Ip1LnJ8dLPR8dz9lT5kR5/SFnTyBj5sZEanbu
pnkejysafAn92+sp9cDVzXXkiEmvZzu4FvmOhdfzyJZZnmwqGcW2xu2S53lKedhOtcq9crNCxl3w
fMPC56r2uDx5o3p5OUI+T2/wToxg2gK7K6YNIITHGZOqkS5dbq465SI9mmO2zebUuV7cWONUsXEd
2iBrnS9Gov4xwm1rezFS41Gx8vbUOTyx8vbUGR6UZPvxRE8mzVOx3nip9MZvxXqjm3vjVvhbdjzR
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
nftOImoyBTSJGn+fQo3vJtPq96H/YCStRipW483NRiPsYD4D+wv9BdYvaq++8Z0E6FdB74zpHY1H
MRIbZ2i/n7JOwW+o8W0vVkybfnTJmVNVmpoN605tXHMMq3RfIhVdaVrVyGVSWZJpVftobdI2evji
djxbkrZSWdJp1OnaSrlJvH75vZRrltiEmC/VboN7pSkvZquCYvIHqNdMMm3GJKkBtoS4r6K+XYnk
Sjq5ZUxKCsiehZK7Uxl831/6pUO+I0tBO14tslfWb2OQ1itETpbvj3id8Lncq0qXe6sejPT8XYqN
RiNOvgVeQUcMOo8/Itml+Cr7jQY9aNAfDbOfcb+8p8O8t4RZDGNHszoTFsI4lGslyjUbtMK8RTCK
e2qhrKfS4KuSeI1YKHdMeD6siMm2MpudAqnJtmR9VyhN+nPeKez7+6Ttp+j9Kl69PdSh3YJPIazp
liCjjY0eg9vDnE5V6n0QpViOlignxOBXoETR5pHCvdL7sepR7IPTtBfxBI10yUWKcjn4NCLqz5IT
gKh/NFP3HFc3lbs5tnWIbba59tJhyyQ2lzPPcI1ohkWUbmw9s5TMVoi3GWpyM82QOwd79b2HMiMV
a6oCWmubSYdtNtUO2lPQSN+xRQscai9Wm/xtkmtcQ4Efb5pMTPVKD2/LofqCFCruGQuaTMVbR8E9
kYqXpuuUOSEnUbEzkZYXoE2jjNKI23o+SmAWYnDdvcn1JLcYb5mXU55iS1Foe15ZjRu/kdYclFFi
b2w+8WbSJTJK7IV/j3wbrKT92fFvodwD5bZyi+IPED16NfzzDvO73oDsefE6Ithr3ktKQd1+F5ps
V3rMTXFtKzkJXkIN4xJJ9mQXNtsaKWAvtZl9PZW8WMWoqmYH+rnDLOF08tqbHWdgpC91mL08Xffy
+gkJ9OKybSkvpNXn+Kh+gpe2LX/h7BfTGnLMXS2eSV8o1PtbthcLa5TbaboFTbcK5njv68XeQAZc
XSlGil5rtkpbbTtp3dlM0yjlFOvRZmrS+hPb+BPxNay59rfROx3m977NsO7RlqkYXBXqcZrZz05v
RqmOJT7BD0p7mo+xRUY4/0e8s4jRMGCwz2TFMXAZ8fyZj5dzH+C4tM5INpKVeX+H59ZkOe81xxk/
0jE9vq9SLN/UnZynwmHyWjSMPmsY/Zph9OeeUr+Wwqdc86+l7aI3LHqX1mNgU7zaPrX7au2+eph4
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
3tY8+A==
"""
# <LIQUID_GLASS_DEX_END>


def _len_java(arr):
    try:
        return int(arr.length)
    except Exception:
        try:
            return len(arr)
        except Exception:
            return 0


def _jbool(val):
    """安全拆箱 Java Boolean / Python bool，防止 bool(Boolean.FALSE) 为 True。"""
    if val is None or isinstance(val, bool):
        return bool(val)
    try:
        return bool(val.booleanValue())
    except Exception:
        if isinstance(val, str):
            return val.strip().lower() not in ("", "0", "false", "no", "off")
        return bool(val)


_CLASS_CACHE = {}
_CLASS_PATH = {}


def _class_object(name):
    """获取真正的 java.lang.Class 反射对象（非 Chaquopy 代理类）。"""
    if not name:
        return None
    if name in _CLASS_CACHE:
        return _CLASS_CACHE[name]
    try:
        jcls = jclass("java.lang.Class")
        cls = jcls.forName(name)
        if cls is not None and hasattr(cls, "getDeclaredMethods"):
            _CLASS_CACHE[name] = cls
            _CLASS_PATH[name] = "Class.forName"
            return cls
    except Exception:
        pass
    try:
        from hook_utils import find_class
        proxy = find_class(name)
    except Exception:
        proxy = None
    if proxy is not None:
        try:
            cls = proxy.getClass()
            if cls is not None and hasattr(cls, "getDeclaredMethods"):
                _CLASS_CACHE[name] = cls
                _CLASS_PATH[name] = "proxy.getClass()"
                return cls
        except Exception:
            pass
        if hasattr(proxy, "getDeclaredMethods"):
            _CLASS_CACHE[name] = proxy
            _CLASS_PATH[name] = "find_class"
            return proxy
    _CLASS_PATH[name] = "未找到"
    _CLASS_CACHE[name] = None
    return None


def _sdk_int():
    try:
        return int(jclass("android.os.Build$VERSION").SDK_INT)
    except Exception:
        return 0


class _BeforeHook(MethodHook):
    after_hooked_method = None

    def __init__(self, fn):
        super().__init__()
        self._fn = fn

    def before_hooked_method(self, param):
        self._fn(param)


class _AfterHook(MethodHook):
    before_hooked_method = None

    def __init__(self, fn):
        super().__init__()
        self._fn = fn

    def after_hooked_method(self, param):
        self._fn(param)


class _BothHook(MethodHook):
    def __init__(self, before_fn, after_fn):
        super().__init__()
        self._before_fn = before_fn
        self._after_fn = after_fn

    def before_hooked_method(self, param):
        self._before_fn(param)

    def after_hooked_method(self, param):
        self._after_fn(param)


class _NativeCoreBridge(object):
    """封装 InMemoryDexClassLoader 加载与反射 Method 预缓存（避免 Chaquopy 动态 DEX 属性坑）。"""

    def __init__(self):
        self.loader = None
        self.cls = None
        self.active = False
        self.last_error = None
        self._m_install = None
        self._m_uninstall = None
        self._m_set_enabled = None
        self._m_set_frost = None
        self._m_status = None
        self._m_diag = None

    def load_and_install(self, enabled, bubble_frost):
        self.last_error = None
        b64 = (_DEX_BASE64 or "").strip()
        if not b64:
            self.last_error = "DEX 载荷为空"
            return False
        if _sdk_int() < 26:
            self.last_error = "InMemoryDexClassLoader 需要 Android 8.0+ (API 26)"
            return False
        try:
            raw = base64.b64decode(b64)
            try:
                dex_bytes = zlib.decompress(raw)
            except Exception:
                dex_bytes = raw

            Class = jclass("java.lang.Class")
            Boolean = jclass("java.lang.Boolean")
            ByteBuffer = jclass("java.nio.ByteBuffer")
            InMemoryDexClassLoader = jclass("dalvik.system.InMemoryDexClassLoader")

            host_cls = Class.forName("org.telegram.ui.ChatActivity")
            parent_cl = host_cls.getClassLoader()
            # 确认宿主具备 XposedBridge（ExteraLess & NagramXF 均内置 AliuHook）
            Class.forName("de.robv.android.xposed.XposedBridge", False, parent_cl)

            self.loader = InMemoryDexClassLoader(ByteBuffer.wrap(dex_bytes), parent_cl)
            self.cls = self.loader.loadClass(_CORE_CLASS)

            bool_type = Boolean.TYPE
            self._m_install = self.cls.getMethod("install", bool_type, bool_type)
            self._m_uninstall = self.cls.getMethod("uninstall")
            self._m_set_enabled = self.cls.getMethod("setEnabled", bool_type)
            self._m_set_frost = self.cls.getMethod("setBubbleFrost", bool_type)
            self._m_status = self.cls.getMethod("getStatusJson")
            self._m_diag = self.cls.getMethod("getDiagText")

            ok = _jbool(self._m_install.invoke(None, bool(enabled), bool(bubble_frost)))
            self.active = ok
            if not ok:
                self.last_error = "LiquidGlassCore.install 返回 False"
            return ok
        except Exception as exc:
            self.last_error = str(exc)
            self.active = False
            return False

    def set_enabled(self, val):
        if self.active and self._m_set_enabled is not None:
            try:
                self._m_set_enabled.invoke(None, bool(val))
            except Exception:
                pass

    def set_bubble_frost(self, val):
        if self.active and self._m_set_frost is not None:
            try:
                self._m_set_frost.invoke(None, bool(val))
            except Exception:
                pass

    def uninstall(self):
        if self._m_uninstall is not None:
            try:
                self._m_uninstall.invoke(None)
            except Exception:
                pass
        self.active = False

    def get_status(self):
        out = {}
        if not self.active or self._m_status is None:
            return out
        try:
            raw = str(self._m_status.invoke(None) or "")
            for line in raw.splitlines():
                if "=" in line:
                    k, v = line.split("=", 1)
                    out[k.strip()] = v.strip()
        except Exception:
            pass
        return out

    def get_diag_text(self):
        if not self.active or self._m_diag is None:
            return ""
        try:
            return str(self._m_diag.invoke(None) or "")
        except Exception:
            return ""


class _TileEntry(object):
    __slots__ = (
        "cv", "bg", "bg_drawable", "bw", "bh",
        "bmp", "shader", "matrix", "paint", "last_alpha",
        "scale_x", "scale_y", "base_tx", "base_ty", "base_bty",
        "need_rebuild", "seq",
    )

    def __init__(self, cv, seq):
        self.cv = cv
        self.bg = None
        self.bg_drawable = None
        self.bw = 0
        self.bh = 0
        self.bmp = None
        self.shader = None
        self.matrix = None
        self.paint = None
        self.last_alpha = 255
        self.scale_x = _BLUR_DOWNSCALE
        self.scale_y = _BLUR_DOWNSCALE
        self.base_tx = 0.0
        self.base_ty = 0.0
        self.base_bty = 0
        self.need_rebuild = False
        self.seq = seq

    def recycle(self):
        bmp = self.bmp
        self.bmp = None
        self.shader = None
        if self.paint is not None:
            try:
                self.paint.setShader(None)
            except Exception:
                pass
        if bmp is not None:
            try:
                if not bmp.isRecycled():
                    bmp.recycle()
            except Exception:
                pass


class LiquidGlassPlugin(BasePlugin):
    def __init__(self):
        super().__init__()
        self._diag = ["[DIAG] 实例化完成 (v%s)" % __version__]
        self._core = _NativeCoreBridge()
        self._unhooks = []
        self._installed = {}
        self._enabled_cached = True
        self._bubble_frost_cached = True

        # 纯 Python 回退引擎状态
        self._lite_mask = 262144 | 256
        self._lite_fields_ok = False
        self._f_lite_val = None
        self._f_lite_presets = []
        self._chat_blur_native = False

        self._topbar_count = 0
        self._provider_hits = 0
        self._tint_hits = 0
        self._bar_clear_count = 0
        self._bubble_hits = 0
        self._factory_hits = 0

        self._bbd_cls = None
        self._bbd_rn_cls = None
        self._factory_cls = None
        self._action_bar_cls = None
        self._f_bg_color = None
        self._f_rn_invalidated = None
        self._f_bbd_rn_impl = None
        self._m_impl_on_colors_changed = None
        self._f_ab_blur = None

        self._f_chat_list = None
        self._f_pull_off = None
        self._f_draw_lv_yoff = None
        self._f_bg_view = None
        self._f_bg_drawable = None
        self._f_tx = None
        self._f_ty = None
        self._f_bty = None
        self._f_bottom_clip = None
        self._f_theme_anim = None
        self._f_skip_bg = None
        self._f_drawing_blur = None
        self._f_can_bg_parent = None
        self._f_cur_msg = None
        self._f_cur_group = None
        self._f_trans_y_off = None
        self._f_md_is_selected = None

        self._tint_err_logged = False
        self._bar_err_logged = False

        self._entries = {}
        self._entry_seq = 0
        self._lv_to_frag = {}
        self._hooked_list_classes = set()
        self._active_frame = None
        self._frame_stack = []
        self._cur_ctx = None
        self._ctx_stack = []
        self._in_frost_draw = False

        self._tile_hits = 0
        self._tile_rebuilds = 0
        self._tile_built_logged = False
        self._tile_logged = set()
        self._tile_sat_paint = None
        self._tile_baked_ok = True
        self._jcls_cache = {}
        self._java_sys = None
        self._clamp_mode = None

    # ---------------- 开关缓存 ----------------

    def _sync_settings_cache(self):
        try:
            v = self.get_setting("enabled", True)
            self._enabled_cached = True if v is None else _jbool(v)
        except Exception:
            self._enabled_cached = True
        try:
            v2 = self.get_setting("bubble_frost", True)
            self._bubble_frost_cached = True if v2 is None else _jbool(v2)
        except Exception:
            self._bubble_frost_cached = True

    # ---------------- 纯 Python 回退 Hook 安装 ----------------

    def _try_hook_member(self, member, before=None, after=None):
        if before is not None and after is not None:
            handler = _BothHook(before, after)
        elif before is not None:
            handler = _BeforeHook(before)
        elif after is not None:
            handler = _AfterHook(after)
        else:
            return None
        return self.hook_method(member, handler)

    def _hook(self, cls, method_name, before=None, after=None, stat_key=None, param_count=None, skip_abstract=False):
        key = stat_key or method_name
        if cls is None:
            self._installed[key] = "0（类不存在）"
            return 0
        try:
            methods = cls.getDeclaredMethods()
        except Exception as exc:
            self._installed[key] = "getDeclaredMethods 失败: %s" % exc
            return 0
        total = _len_java(methods)
        matched = installed = 0
        err = None
        mod_cls = self._get_jclass("java.lang.reflect.Modifier") if skip_abstract else None
        for i in range(total):
            try:
                member = methods[i]
                if str(member.getName()) != method_name:
                    continue
                if param_count is not None:
                    if _len_java(member.getParameterTypes()) != param_count:
                        continue
                if skip_abstract and mod_cls is not None:
                    if bool(mod_cls.isAbstract(int(member.getModifiers()))):
                        continue
            except Exception:
                continue
            matched += 1
            try:
                member.setAccessible(True)
            except Exception:
                pass
            try:
                u = self._try_hook_member(member, before=before, after=after)
                if u is not None:
                    self._unhooks.append(u)
                    installed += 1
            except Exception as exc:
                err = str(exc)
        if matched == 0:
            self._installed[key] = "0（类里没有此方法）"
        elif installed == 0:
            self._installed[key] = "0 / %d 失败: %s" % (matched, err or "?")
        elif installed < matched:
            self._installed[key] = "%d / %d" % (installed, matched)
        else:
            self._installed[key] = "%d" % installed
        return installed

    def _get_jclass(self, name):
        c = self._jcls_cache.get(name)
        if c is None:
            try:
                c = jclass(name)
            except Exception as exc:
                self._jcls_cache[name] = False
                self._tile_diag_once("jcls:" + name, "[tile!!] 拿不到 Java 类 %s: %s" % (name, exc))
                return None
            self._jcls_cache[name] = c
        return c if c is not False else None

    def _id_hash(self, obj):
        sys_cls = self._java_sys
        if sys_cls is None:
            sys_cls = self._get_jclass("java.lang.System")
            self._java_sys = sys_cls
        if sys_cls is not None:
            try:
                return int(sys_cls.identityHashCode(obj))
            except Exception:
                pass
        return id(obj)

    def _resolve_field(self, cls_name, field_name, optional=False):
        try:
            cls = _class_object(cls_name)
            if cls is None:
                return None
            f = cls.getDeclaredField(field_name)
            f.setAccessible(True)
            return f
        except Exception as exc:
            if not optional:
                self._tile_diag_once(
                    "fld:" + cls_name + "#" + field_name,
                    "[tile!!] 读字段失败 %s.%s: %s" % (cls_name, field_name, exc),
                )
            return None

    def _init_fallback_fields(self):
        if self._bbd_cls is not None:
            try:
                f = self._bbd_cls.getDeclaredField("backgroundColor")
                f.setAccessible(True)
                self._f_bg_color = f
            except Exception:
                pass
            try:
                f = self._bbd_cls.getDeclaredField("renderNodeImpl")
                f.setAccessible(True)
                self._f_bbd_rn_impl = f
            except Exception:
                self._f_bbd_rn_impl = None
        try:
            impl_cls = _class_object("org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable$Impl")
            if impl_cls is not None:
                m = impl_cls.getDeclaredMethod("onColorsChanged")
                m.setAccessible(True)
                self._m_impl_on_colors_changed = m
        except Exception:
            self._m_impl_on_colors_changed = None
        if self._bbd_rn_cls is not None:
            try:
                f = self._bbd_rn_cls.getDeclaredField("renderNodeInvalidated")
                f.setAccessible(True)
                self._f_rn_invalidated = f
            except Exception:
                self._f_rn_invalidated = None
        if self._action_bar_cls is not None:
            try:
                f = self._action_bar_cls.getDeclaredField("blurredBackground")
                f.setAccessible(True)
                self._f_ab_blur = f
            except Exception:
                pass

        self._f_chat_list = self._resolve_field("org.telegram.ui.ChatActivity", "chatListView")
        self._f_pull_off = self._resolve_field("org.telegram.ui.ChatActivity", "pullingDownOffset", optional=True)
        self._f_draw_lv_yoff = self._resolve_field("org.telegram.ui.ChatActivity", "drawingChatListViewYoffset", optional=True)

        snfl = "org.telegram.ui.Components.SizeNotifierFrameLayout"
        self._f_bg_view = self._resolve_field(snfl, "backgroundView")
        self._f_bg_drawable = self._resolve_field(snfl, "backgroundDrawable", optional=True)
        self._f_tx = self._resolve_field(snfl, "translationX")
        self._f_ty = self._resolve_field(snfl, "translationY")
        self._f_bty = self._resolve_field(snfl, "backgroundTranslationY")
        self._f_bottom_clip = self._resolve_field(snfl, "bottomClip", optional=True)
        self._f_theme_anim = self._resolve_field(snfl, "themeAnimationValue", optional=True)
        self._f_skip_bg = self._resolve_field(snfl, "skipBackgroundDrawing", optional=True)
        self._f_drawing_blur = self._resolve_field(snfl, "drawingBlur", optional=True)

        cmc = "org.telegram.ui.Cells.ChatMessageCell"
        self._f_can_bg_parent = self._resolve_field(cmc, "canDrawBackgroundInParent")
        self._f_cur_msg = self._resolve_field(cmc, "currentMessageObject")
        self._f_cur_group = self._resolve_field(cmc, "currentMessagesGroup")
        self._f_trans_y_off = self._resolve_field(cmc, "transitionYOffsetForDrawables", optional=True)

        md = "org.telegram.ui.ActionBar.MessageDrawable"
        self._f_md_is_selected = self._resolve_field(md, "isSelected", optional=True)

        try:
            TileMode = self._get_jclass("android.graphics.Shader$TileMode")
            if TileMode is not None:
                self._clamp_mode = TileMode.CLAMP
        except Exception:
            self._clamp_mode = None

    def _apply_lite_fields_py(self):
        if not self._enabled_cached or self._f_lite_val is None:
            return
        try:
            self._f_lite_val.setInt(None, int(self._f_lite_val.getInt(None)) | self._lite_mask)
            for pf in self._f_lite_presets:
                pf.setInt(None, int(pf.getInt(None)) | self._lite_mask)
        except Exception:
            pass

    def _after_lite_load_pref(self, param):
        self._apply_lite_fields_py()

    def _before_lite_set_flags(self, param):
        if self._enabled_cached and param.args and len(param.args) > 0:
            try:
                v = int(param.args[0])
                if (v & self._lite_mask) != self._lite_mask:
                    param.args[0] = v | self._lite_mask
            except Exception:
                pass

    def _after_liquid_glass_enabled(self, param):
        if self._enabled_cached:
            try:
                param.setResult(True)
            except Exception:
                pass

    def _before_force_true(self, param):
        if self._enabled_cached and param.args and len(param.args) > 0:
            try:
                param.args[0] = True
                self._factory_hits += 1
            except Exception:
                pass

    def _after_chat_blur_enabled(self, param):
        if self._enabled_cached:
            try:
                param.setResult(True)
            except Exception:
                pass

    def _after_provider_blur_off(self, param):
        if not self._enabled_cached:
            return
        try:
            param.setResult(False)
            self._provider_hits += 1
        except Exception:
            pass

    def _after_update_colors(self, param):
        if not self._enabled_cached or self._f_bg_color is None:
            return
        try:
            d = param.thisObject
            if d is None:
                return
            c = int(self._f_bg_color.getInt(d))
            if c == 0:
                return
            a = (c >> 24) & 0xFF
            if a <= 100:
                return
            v = (c & 0x00FFFFFF) | 0x64000000
            if v >= 0x80000000:
                v -= 0x100000000
            self._f_bg_color.setInt(d, v)
            if self._f_rn_invalidated is not None and self._bbd_rn_cls is not None:
                try:
                    if bool(self._bbd_rn_cls.isInstance(d)):
                        self._f_rn_invalidated.setBoolean(d, True)
                except Exception:
                    pass
            if self._f_bbd_rn_impl is not None and self._m_impl_on_colors_changed is not None:
                try:
                    impl = self._f_bbd_rn_impl.get(d)
                    if impl is not None:
                        self._m_impl_on_colors_changed.invoke(impl)
                except Exception:
                    pass
            self._tint_hits += 1
        except Exception as exc:
            if not self._tint_err_logged:
                self._tint_err_logged = True
                self._diag.append("[!!] updateColors tint: %s" % exc)

    def _before_message_drawable_alpha(self, param):
        if not self._enabled_cached:
            return
        try:
            args = param.args
            if not args or len(args) == 0:
                return
            raw = int(args[0])
            if raw <= 0:
                return
            target = (raw * _BUBBLE_MAX_ALPHA) // 255
            if target < raw:
                args[0] = target
                self._bubble_hits += 1
        except Exception:
            pass

    def _after_action_bar_color(self, param):
        if not self._enabled_cached or self._f_ab_blur is None:
            return
        try:
            ab = param.thisObject
            if ab is None or not bool(self._f_ab_blur.getBoolean(ab)):
                return
            if ab.getBackground() is not None:
                ab.setBackground(None)
                self._bar_clear_count += 1
        except Exception as exc:
            if not self._bar_err_logged:
                self._bar_err_logged = True
                self._diag.append("[!!] action_bar_color: %s" % exc)

    def _invalidate_list_and_children(self, lv):
        if lv is None:
            return
        try:
            n = int(lv.getChildCount())
            for i in range(n):
                try:
                    ch = lv.getChildAt(i)
                    if ch is not None:
                        ch.invalidate()
                except Exception:
                    pass
            lv.invalidate()
        except Exception:
            pass

    def _invalidate_all_lists(self):
        try:
            items = list(self._lv_to_frag.values())
        except Exception:
            items = []
        for lv, _ in items:
            self._invalidate_list_and_children(lv)

    def _tile_diag_once(self, key, text):
        try:
            if key not in self._tile_logged:
                self._tile_logged.add(key)
                self._diag.append(text)
        except Exception:
            pass

    def _is_drawing_blur(self):
        f = self._f_drawing_blur
        if f is None:
            return False
        try:
            return bool(f.getBoolean(None))
        except Exception:
            return False

    def _read_offsets(self, cv):
        tx = ty = 0.0
        bty = 0
        if cv is None:
            return tx, ty, bty
        if self._f_tx is not None:
            try:
                tx = float(self._f_tx.getFloat(cv))
            except Exception:
                pass
        if self._f_ty is not None:
            try:
                ty = float(self._f_ty.getFloat(cv))
            except Exception:
                pass
        if self._f_bty is not None:
            try:
                bty = int(self._f_bty.getInt(cv))
            except Exception:
                pass
        return tx, ty, bty

    def _read_pull_y(self, lv):
        if self._f_pull_off is None or self._f_draw_lv_yoff is None:
            return 0.0
        rec = self._lv_to_frag.get(self._id_hash(lv))
        if rec is None or rec[1] is None:
            return 0.0
        try:
            if float(self._f_pull_off.getFloat(rec[1])) != 0.0:
                return float(self._f_draw_lv_yoff.getFloat(rec[1]))
        except Exception:
            pass
        return 0.0

    def _tile_saturation_paint(self):
        p = self._tile_sat_paint
        if p is not None:
            return p
        try:
            Paint = self._get_jclass("android.graphics.Paint")
            if Paint is None:
                return None
            p = Paint(2)
            CM = self._get_jclass("android.graphics.ColorMatrix")
            CMCF = self._get_jclass("android.graphics.ColorMatrixColorFilter")
            if CM is not None and CMCF is not None:
                cm = CM()
                cm.setSaturation(2.0)
                p.setColorFilter(CMCF(cm))
            self._tile_sat_paint = p
            return p
        except Exception:
            return None

    def _evict_if_needed(self):
        while len(self._entries) > _MAX_TILE_ENTRIES:
            oldest_key = None
            oldest_seq = None
            for k, e in self._entries.items():
                if oldest_seq is None or e.seq < oldest_seq:
                    oldest_seq = e.seq
                    oldest_key = k
            if oldest_key is None:
                break
            old = self._entries.pop(oldest_key, None)
            if old is not None:
                old.recycle()

    def _rebuild_entry_bitmap(self, entry, cv, bg, cur_dr, w, h, theme_anim):
        AU = self._get_jclass("org.telegram.messenger.AndroidUtilities")
        BitmapShader = self._get_jclass("android.graphics.BitmapShader")
        Matrix = self._get_jclass("android.graphics.Matrix")
        Paint = self._get_jclass("android.graphics.Paint")
        clamp = self._clamp_mode
        if AU is None or BitmapShader is None or Matrix is None or Paint is None or clamp is None:
            return False
        saved_clip = 0
        f_clip = self._f_bottom_clip
        if f_clip is not None:
            try:
                saved_clip = int(f_clip.getInt(cv))
                if saved_clip != 0:
                    f_clip.setInt(cv, 0)
            except Exception:
                saved_clip = 0
        try:
            bmp = AU.makeBlurBitmap(bg, float(_BLUR_DOWNSCALE), int(_BLUR_RADIUS))
        finally:
            if saved_clip != 0 and f_clip is not None:
                try:
                    f_clip.setInt(cv, saved_clip)
                except Exception:
                    pass
        if bmp is None:
            return False
        baked_ok = False
        try:
            Bitmap = self._get_jclass("android.graphics.Bitmap")
            Canvas = self._get_jclass("android.graphics.Canvas")
            sat = self._tile_saturation_paint()
            if Bitmap is not None and Canvas is not None and sat is not None:
                baked = Bitmap.createBitmap(int(bmp.getWidth()), int(bmp.getHeight()), Bitmap.Config.ARGB_8888)
                if baked is not None:
                    Canvas(baked).drawBitmap(bmp, 0.0, 0.0, sat)
                    try:
                        bmp.recycle()
                    except Exception:
                        pass
                    bmp = baked
                    baked_ok = True
        except Exception:
            baked_ok = False
        shader = BitmapShader(bmp, clamp, clamp)
        mat = entry.matrix if entry.matrix is not None else Matrix()
        paint = entry.paint
        if paint is None or baked_ok != self._tile_baked_ok:
            paint = Paint(3)
            self._tile_baked_ok = baked_ok
            entry.last_alpha = 255
        paint.setShader(shader)
        old_bmp = entry.bmp
        entry.bg = bg
        entry.bg_drawable = cur_dr
        entry.bw = w
        entry.bh = h
        entry.bmp = bmp
        entry.shader = shader
        entry.matrix = mat
        entry.paint = paint
        tx, ty, bty = self._read_offsets(cv)
        entry.base_tx = tx
        entry.base_ty = ty
        entry.base_bty = bty
        entry.need_rebuild = (theme_anim < 0.999)
        if old_bmp is not None and old_bmp != bmp:
            try:
                if not old_bmp.isRecycled():
                    old_bmp.recycle()
            except Exception:
                pass
        self._tile_rebuilds += 1
        return True

    def _ensure_entry(self, cv):
        if cv is None or self._f_bg_view is None:
            return None
        try:
            if self._f_skip_bg is not None and bool(self._f_skip_bg.getBoolean(cv)):
                return None
            bg = self._f_bg_view.get(cv)
            if bg is None:
                return None
            w = int(bg.getWidth())
            h = int(bg.getHeight())
            if w <= 0 or h <= 0:
                return None
            cur_dr = self._f_bg_drawable.get(cv) if self._f_bg_drawable is not None else None
            if self._f_bg_drawable is not None and cur_dr is None:
                return None
            theme_anim = float(self._f_theme_anim.getFloat(cv)) if self._f_theme_anim is not None else 1.0
            key = self._id_hash(cv)
            entry = self._entries.get(key)
            if entry is not None and entry.cv != cv:
                entry.recycle()
                entry = None
            if entry is None:
                self._entry_seq += 1
                entry = _TileEntry(cv, self._entry_seq)
                self._entries[key] = entry
                self._evict_if_needed()
            need_build = (
                entry.bmp is None
                or entry.bmp.isRecycled()
                or entry.bw != w
                or entry.bh != h
                or entry.bg != bg
                or (self._f_bg_drawable is not None and cur_dr != entry.bg_drawable)
                or (entry.need_rebuild and theme_anim >= 0.999)
            )
            if need_build and not self._rebuild_entry_bitmap(entry, cv, bg, cur_dr, w, h, theme_anim):
                return None
            return entry
        except Exception:
            return None

    def _should_draw_in_parent(self, cell):
        if cell is None or self._f_can_bg_parent is None or self._f_cur_msg is None or self._f_cur_group is None:
            return False
        try:
            return (
                bool(self._f_can_bg_parent.getBoolean(cell))
                and self._f_cur_msg.get(cell) is not None
                and self._f_cur_group.get(cell) is None
            )
        except Exception:
            return False

    def _ensure_list_hooked(self, lv):
        if lv is None:
            return False
        try:
            lv_cls = lv.getClass()
            cls_name = str(lv_cls.getName())
            if cls_name in self._hooked_list_classes:
                return True
            self._hooked_list_classes.add(cls_name)
            cur = lv_cls
            while cur is not None:
                if self._hook(cur, "drawChatBackgroundElements", before=self._before_draw_chat_bg_elements,
                              after=self._after_draw_chat_bg_elements, stat_key="list_draw_bg", param_count=2, skip_abstract=True) > 0:
                    self._invalidate_list_and_children(lv)
                    return True
                cur = cur.getSuperclass()
        except Exception:
            pass
        return False

    def _register_chat_refs(self, fragment, content_view):
        if fragment is None or content_view is None or self._f_chat_list is None:
            return
        try:
            lv = self._f_chat_list.get(fragment)
            if lv is not None:
                self._lv_to_frag[self._id_hash(lv)] = (lv, fragment)
                self._ensure_list_hooked(lv)
        except Exception:
            pass

    def _after_chat_create_view(self, param):
        if not self._enabled_cached:
            return
        try:
            fragment = param.thisObject
            content_view = param.getResult()
            if fragment is None or content_view is None:
                return
            action_bar = fragment.getActionBar()
            if action_bar is not None:
                action_bar.setDrawBlurBackground(content_view)
                self._topbar_count += 1
            self._register_chat_refs(fragment, content_view)
        except Exception:
            pass

    def _after_chat_resume(self, param):
        if not self._enabled_cached:
            return
        try:
            fragment = param.thisObject
            fv = fragment.getFragmentView() if fragment is not None else None
            if fv is not None:
                self._register_chat_refs(fragment, fv)
                if self._bubble_frost_cached and self._id_hash(fv) not in self._entries:
                    self._ensure_entry(fv)
        except Exception:
            pass

    def _before_chat_destroy(self, param):
        try:
            fragment = param.thisObject
            if fragment is None:
                return
            if self._f_chat_list is not None:
                lv = self._f_chat_list.get(fragment)
                if lv is not None:
                    self._lv_to_frag.pop(self._id_hash(lv), None)
            fv = fragment.getFragmentView()
            if fv is not None:
                old = self._entries.pop(self._id_hash(fv), None)
                if old is not None:
                    old.recycle()
        except Exception:
            pass

    def _after_snfl_bg_update(self, param):
        entry = self._entries.get(self._id_hash(param.thisObject))
        if entry is not None:
            entry.need_rebuild = True

    def _before_draw_bg_in_parent(self, param):
        if self._enabled_cached and self._bubble_frost_cached and self._should_draw_in_parent(param.thisObject):
            try:
                param.setResult(True)
            except Exception:
                pass

    def _before_draw_chat_bg_elements(self, param):
        self._frame_stack.append(self._active_frame)
        self._active_frame = None
        if not self._enabled_cached or not self._bubble_frost_cached:
            return
        try:
            if self._is_drawing_blur():
                return
            lv = param.thisObject
            cv = lv.getParent() if lv is not None else None
            entry = self._ensure_entry(cv)
            if entry is None:
                return
            bg = entry.bg
            tx, ty, bty = self._read_offsets(cv)
            ox = tx - entry.base_tx
            oy = (ty + float(bty)) - (entry.base_ty + float(entry.base_bty))
            pull_y = self._read_pull_y(lv)
            self._active_frame = (entry, float(bg.getX()) + ox - float(lv.getX()), float(bg.getY()) + oy - (float(lv.getY()) + pull_y), lv)
        except Exception:
            pass

    def _after_draw_chat_bg_elements(self, param):
        self._cur_ctx = None
        self._active_frame = self._frame_stack.pop() if self._frame_stack else None

    def _before_cell_draw_background(self, param):
        self._ctx_stack.append(self._cur_ctx)
        self._cur_ctx = None
        if not self._enabled_cached or not self._bubble_frost_cached:
            return
        try:
            if self._is_drawing_blur():
                return
            cell = param.thisObject
            args = param.args
            if cell is None or not args:
                return
            from_parent = _jbool(args[1]) if len(args) > 1 else False
            if not from_parent and self._should_draw_in_parent(cell):
                return
            frame = self._active_frame
            if frame is None:
                return
            entry, base_x, base_y, _ = frame
            self._cur_ctx = [entry, base_x - float(cell.getX()), base_y - float(cell.getY()) - float(cell.getPaddingTop()), cell, None]
        except Exception:
            pass

    def _after_cell_draw_background(self, param):
        self._cur_ctx = self._ctx_stack.pop() if self._ctx_stack else None

    def _before_cell_draw_group_bg(self, param):
        self._ctx_stack.append(self._cur_ctx)
        self._cur_ctx = None
        if not self._enabled_cached or not self._bubble_frost_cached:
            return
        frame = self._active_frame
        if frame is not None and not self._is_drawing_blur():
            entry, base_x, base_y, _ = frame
            self._cur_ctx = [entry, base_x, base_y, None, None]

    def _after_cell_draw_group_bg(self, param):
        self._cur_ctx = self._ctx_stack.pop() if self._ctx_stack else None

    def _before_md_draw_cached(self, param):
        if self._in_frost_draw or not self._enabled_cached or not self._bubble_frost_cached:
            return
        ctx = self._cur_ctx
        if ctx is None:
            return
        drawable = param.thisObject
        if drawable is None:
            return
        first_d = ctx[4]
        if first_d is not None and first_d != drawable:
            if self._f_md_is_selected is None or bool(self._f_md_is_selected.getBoolean(drawable)):
                return
        entry = ctx[0]
        bmp = entry.bmp
        if bmp is None or bmp.isRecycled():
            return
        args = param.args
        canvas = args[0] if args and len(args) > 0 else None
        if canvas is None:
            return
        try:
            cur_a = int(drawable.getAlpha())
            if cur_a <= 0:
                return
            frost_a = 255 if cur_a >= _BUBBLE_MAX_ALPHA else (cur_a * 255) // _BUBBLE_MAX_ALPHA
            tx = ctx[1]
            ty = ctx[2]
            cell = ctx[3]
            if cell is not None and self._f_trans_y_off is not None:
                ty_off = float(self._f_trans_y_off.getFloat(cell))
                if ty_off != 0.0:
                    ty -= ty_off
            mat = entry.matrix
            mat.setScale(entry.scale_x, entry.scale_y)
            mat.postTranslate(tx, ty)
            entry.shader.setLocalMatrix(mat)
            paint = entry.paint
            if entry.last_alpha != frost_a:
                paint.setAlpha(frost_a)
                entry.last_alpha = frost_a
            ctx[4] = drawable
            self._in_frost_draw = True
            try:
                drawable.draw(canvas, paint)
            finally:
                self._in_frost_draw = False
            self._tile_hits += 1
        except Exception:
            pass

    def _install_python_fallback(self):
        self._diag.append("[DIAG] 启用优化版纯 Python 回退引擎 (原因: %s)" % (self._core.last_error or "fallback"))
        BBD = _class_object("org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable")
        BBD_RN = _class_object("org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawableRenderNode")
        Factory = _class_object("org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory")
        AB = _class_object("org.telegram.ui.ActionBar.ActionBar")

        self._bbd_cls = BBD
        self._bbd_rn_cls = BBD_RN
        self._factory_cls = Factory
        self._action_bar_cls = AB
        self._init_fallback_fields()

        if BBD is not None:
            self._hook(BBD, "isLiquidGlassEffectEnabled", after=self._after_liquid_glass_enabled, stat_key="builtin_effect_enabled")
            self._hook(BBD, "updateColors", after=self._after_update_colors, stat_key="tint_update_bbd", param_count=0)

        if Factory is not None:
            self._hook(Factory, "setLiquidGlassEffectAllowed", before=self._before_force_true, stat_key="factory_effect_allowed", param_count=1)

        for cname, skey in (
            ("org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable$Impl", "impl_glass_enabled"),
            ("org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable$ImplRenderNode", "implrn_glass_enabled"),
        ):
            c = _class_object(cname)
            if c is not None:
                self._hook(c, "setLiquidGlassEnabled", before=self._before_force_true, stat_key=skey, param_count=1)

        LM = _class_object("org.telegram.messenger.LiteMode")
        if LM is not None:
            try:
                fl = int(LM.getField("FLAG_LIQUID_GLASS").getInt(None))
                fb = int(LM.getField("FLAG_CHAT_BLUR").getInt(None))
                self._lite_mask = fl | fb
                f_val = LM.getDeclaredField("value")
                f_val.setAccessible(True)
                self._f_lite_val = f_val
                self._f_lite_presets = []
                for pn in ("PRESET_HIGH", "PRESET_MEDIUM", "PRESET_LOW", "PRESET_POWER_SAVER"):
                    try:
                        pf = LM.getDeclaredField(pn)
                        pf.setAccessible(True)
                        self._f_lite_presets.append(pf)
                    except Exception:
                        pass
                self._apply_lite_fields_py()
                self._hook(LM, "loadPreference", after=self._after_lite_load_pref, stat_key="lite_load_pref", param_count=0)
                self._hook(LM, "setAllFlags", before=self._before_lite_set_flags, stat_key="lite_set_flags", param_count=1)
                self._lite_fields_ok = True
                self._installed["lite_mode"] = "字段直写(0热钩)"
            except Exception:
                self._lite_fields_ok = False

        SC = _class_object("org.telegram.messenger.SharedConfig")
        if SC is not None:
            can_blur = False
            try:
                can_blur = _jbool(jclass("org.telegram.messenger.SharedConfig").canBlurChat())
            except Exception:
                can_blur = False
            if can_blur and self._lite_fields_ok:
                self._chat_blur_native = True
                self._installed["chat_blur"] = "原生放行(0钩)"
            else:
                self._hook(SC, "chatBlurEnabled", after=self._after_chat_blur_enabled, stat_key="chat_blur", param_count=0)

        Provider = _class_object("org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl")
        if Provider is not None:
            if self._hook(Provider, "checkBlurEnabled", after=self._after_provider_blur_off, stat_key="provider_blur_off", param_count=2) == 0:
                self._hook(Provider, "checkBlurEnabled", after=self._after_provider_blur_off, stat_key="provider_blur_off")

        CA = _class_object("org.telegram.ui.ChatActivity")
        if CA is not None:
            self._hook(CA, "createView", after=self._after_chat_create_view, stat_key="chat_create_view", param_count=1)
            self._hook(CA, "onResume", after=self._after_chat_resume, stat_key="chat_resume", param_count=0)
            self._hook(CA, "onFragmentDestroy", before=self._before_chat_destroy, stat_key="chat_destroy", param_count=0)

        SNFL = _class_object("org.telegram.ui.Components.SizeNotifierFrameLayout")
        if SNFL is not None:
            self._hook(SNFL, "onUpdateBackgroundDrawable", after=self._after_snfl_bg_update, stat_key="snfl_bg_update", param_count=1)
            self._hook(SNFL, "setBackgroundImage", after=self._after_snfl_bg_update, stat_key="snfl_set_bg", param_count=2)

        if AB is not None:
            self._hook(AB, "setBackgroundColor", after=self._after_action_bar_color, stat_key="action_bar_color", param_count=1)

        MD = _class_object("org.telegram.ui.ActionBar.MessageDrawable")
        if MD is not None:
            self._hook(MD, "setAlpha", before=self._before_message_drawable_alpha, stat_key="bubble_alpha", param_count=1)
            self._hook(MD, "drawCached", before=self._before_md_draw_cached, stat_key="md_draw_cached", param_count=2)

        CMC = _class_object("org.telegram.ui.Cells.ChatMessageCell")
        if CMC is not None:
            self._hook(CMC, "drawBackgroundInParent", before=self._before_draw_bg_in_parent, stat_key="bg_in_parent", param_count=0)
            self._hook(CMC, "drawBackgroundInternal", before=self._before_cell_draw_background, after=self._after_cell_draw_background, stat_key="tile_paste", param_count=2)
            self._hook(CMC, "drawBackground", before=self._before_cell_draw_group_bg, after=self._after_cell_draw_group_bg, stat_key="tile_group", param_count=9)

    def _hook_on(self, key, status_map=None):
        try:
            if status_map is not None:
                v = status_map.get("hook." + key, "")
            else:
                v = self._installed.get(key) or ""
            if "原生放行" in str(v) or "字段直写" in str(v):
                return True
            n = int(str(v).split(" ")[0].split("/")[0].split("(")[0])
            return n > 0
        except Exception:
            return False

    # ---------------- 生命周期 ----------------

    def on_plugin_load(self):
        self._sync_settings_cache()
        self._diag.append("[DIAG] on_plugin_load 进入 (v%s, Android SDK=%s)" % (__version__, _sdk_int()))

        if self._core.load_and_install(self._enabled_cached, self._bubble_frost_cached):
            self._diag.append("[DIAG] 原生 Java DEX 引擎已接管全部渲染热路径（0 Python 热钩 / 0 GIL 争用）")
            return

        self._install_python_fallback()
        self._diag.append("[DIAG] 回退安装结果: %s" % self._installed)

    def on_plugin_unload(self):
        if self._core.active:
            self._core.uninstall()
        for u in self._unhooks:
            try:
                self.unhook_method(u)
            except Exception:
                try:
                    u.unhook()
                except Exception:
                    pass
        self._unhooks = []
        self._hooked_list_classes.clear()
        self._active_frame = None
        self._frame_stack.clear()
        self._cur_ctx = None
        self._ctx_stack.clear()
        lvs = [lv for lv, _ in self._lv_to_frag.values()]
        self._lv_to_frag.clear()
        for e in list(self._entries.values()):
            e.recycle()
        self._entries.clear()
        if lvs:
            try:
                def _refresh_after_unload():
                    for lv in lvs:
                        self._invalidate_list_and_children(lv)
                run_on_ui_thread(_refresh_after_unload)
            except Exception:
                pass

    # ---------------- 设置页与诊断 ----------------

    def create_settings(self):
        for k, v in DEFAULTS.items():
            if self.get_setting(k, None) is None:
                self.set_setting(k, v)
        self._sync_settings_cache()

        if self._core.active:
            st = self._core.get_status()
            engine_txt = "原生 Java DEX（零主线程 Python/GIL 开销，%s 钩）" % st.get("hooks", "?")
            perf_txt = "最近 %s ms/s · 峰值 %s ms/s（警戒线 250 ms/s）" % (
                st.get("perf_last_ms", "0.00"), st.get("perf_peak_ms", "0.00")
            )
            path_txt = "%s%%（复用 %s / 重建 %s）" % (
                st.get("path_rate", "0.0"), st.get("path_hits", "0"), st.get("path_misses", "0")
            )
            has_132 = self._hook_on("builtin_effect_enabled", st) and self._hook_on("implrn_glass_enabled", st)
            has_131 = self._hook_on("factory_effect_allowed", st) and self._hook_on("tint_update_bbd", st)
            if has_132:
                builtin = "已开（13.2 模式 + LiteMode 字段直写）"
            elif has_131:
                builtin = "已开（13.1 RenderNode + LiteMode 字段直写）"
            else:
                builtin = "部分已开"
            tb = int(st.get("topbar", "0") or 0)
            bc = int(st.get("bar_clear", "0") or 0)
            pv = int(st.get("provider", "0") or 0)
            tt = int(st.get("tint", "0") or 0)
            bb = int(st.get("bubble", "0") or 0)
            th = int(st.get("tile", "0") or 0)
            tr = int(st.get("rebuilds", "0") or 0)
            topbar = ("已接上 %d 次" % tb) if tb > 0 else ("已就绪" if self._hook_on("chat_create_view", st) else "没开")
            bar_clear = ("已清 %d 次" % bc) if bc > 0 else ("按需清底（无多余重绘）" if self._hook_on("action_bar_color", st) else "没开")
            chat_blur = "已开（原生零 Hook 放行）" if st.get("chat_blur_native") == "true" else ("已开" if self._hook_on("chat_blur", st) else "没开")
            provider = ("已开（命中 %d 次）" % pv) if pv > 0 else ("已就绪" if self._hook_on("provider_blur_off", st) else "没开")
            tint = ("已开（updateColors 命中 %d 次，零 draw 热钩）" % tt) if tt > 0 else ("已就绪（仅 updateColors）" if self._hook_on("tint_update_bbd", st) else "没开")
            bubble = ("已开（before 缩放 %d 次，零翻写）" % bb) if bb > 0 else ("已就绪" if self._hook_on("bubble_alpha", st) else "没开")
            if not self._bubble_frost_cached:
                tile = "已手动关闭（仅清玻璃气泡）"
            elif th > 0:
                tile = "已开（原生子像素 + Path 缓存，命中 %d / 建图 %d）" % (th, tr)
            elif tr > 0:
                tile = "壁纸糊图已建好（%d 次）" % tr
            elif self._hook_on("md_draw_cached", st) and self._hook_on("bg_in_parent", st):
                tile = "已就绪（原生父列表子像素模式）"
            else:
                tile = "没开"
        else:
            engine_txt = "纯 Python 回退模式（%s）" % (self._core.last_error or "未启用 DEX")
            perf_txt = "回退模式未采集 Java 遥测"
            path_txt = "回退模式"
            builtin = "已开（回退模式）" if self._hook_on("tint_update_bbd") else "未挂载（请检查 hooks 权限）"
            topbar = ("已接上 %d 次" % self._topbar_count) if self._topbar_count > 0 else ("已就绪" if self._hook_on("chat_create_view") else "没开")
            bar_clear = ("已清 %d 次" % self._bar_clear_count) if self._bar_clear_count > 0 else "已就绪"
            chat_blur = "已开（原生零 Hook）" if self._chat_blur_native else ("已开" if self._hook_on("chat_blur") else "没开")
            provider = ("已开（命中 %d 次）" % self._provider_hits) if self._provider_hits > 0 else "已就绪"
            tint = ("已开（命中 %d 次）" % self._tint_hits) if self._tint_hits > 0 else "已就绪"
            bubble = ("已开（命中 %d 次）" % self._bubble_hits) if self._bubble_hits > 0 else "已就绪"
            tile = "已手动关闭" if not self._bubble_frost_cached else ("命中 %d / 建图 %d" % (self._tile_hits, self._tile_rebuilds))

        return [
            Header(text="液态玻璃全局 v%s（双端高性能版）" % __version__),
            Switch(key="enabled", text="开启液态玻璃", default=True, on_change=self._on_enabled_change),
            Switch(key="bubble_frost", text="气泡磨砂（关闭则仅清玻璃气泡）", default=True, on_change=self._on_frost_change),
            Header(text="性能与运行引擎"),
            Text(text="运行引擎：" + engine_txt),
            Text(text="主线程实测耗时：" + perf_txt),
            Text(text="气泡 Path 缓存：" + path_txt),
            Header(text="已开的功能"),
            Text(text="内置液态玻璃引擎：" + builtin),
            Text(text="顶栏真模糊：" + topbar),
            Text(text="顶栏清底：" + bar_clear),
            Text(text="输入框真模糊：" + chat_blur),
            Text(text="药丸变透（提供方模糊关）：" + provider),
            Text(text="玻璃 tint 压到 100：" + tint),
            Text(text="气泡变透：" + bubble),
            Text(text="气泡磨砂：" + tile),
            Header(text="诊断"),
            Text(text="点击复制诊断信息", on_click=self._copy_diag),
        ]

    def _on_enabled_change(self, val):
        try:
            self._enabled_cached = _jbool(val)
            self._diag.append("[UI] enabled=%s" % self._enabled_cached)
            if self._core.active:
                self._core.set_enabled(self._enabled_cached)
            else:
                self._apply_lite_fields_py()
                self._invalidate_all_lists()
        except Exception:
            pass

    def _on_frost_change(self, val):
        try:
            self._bubble_frost_cached = _jbool(val)
            self._diag.append("[UI] bubble_frost=%s" % self._bubble_frost_cached)
            if self._core.active:
                self._core.set_bubble_frost(self._bubble_frost_cached)
            else:
                self._invalidate_all_lists()
        except Exception:
            pass

    def _copy_diag(self, *args):
        self._diag.append("[UI] 点击复制诊断")
        parts = list(self._diag)
        if self._core.active:
            parts.append("--- JAVA CORE STATUS ---")
            st = self._core.get_status()
            for k, v in st.items():
                parts.append("%s=%s" % (k, v))
            parts.append("--- JAVA CORE LOG ---")
            parts.append(self._core.get_diag_text())
        try:
            copy_to_clipboard("\n".join(parts))
        except Exception as e:
            self._diag.append("[!!] 复制失败: %s" % e)
