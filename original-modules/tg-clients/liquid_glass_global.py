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
__version__ = "3.0.0"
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
cVZa3sv8Gxb+He2/2pKXah3PAs1z2MWa/2CdGY79fa7fW6P912qeG+8CzXevG+I5Xw2ad68331tr
Kc+FlnJj+HQ8C3VY9rNY+1mk+dHrTcqYuN70y3yhjr/BEv9SC7/Mwq+08Ks0f1j3Z/77jua5nJ/Q
fDni/67mOe9PxvxD/5TmzwH/tOYXgv+B5pssftZa+C4L32vht1j47RZ+t4Xncv6e5q+F/vua57p+
RvM3W/xzecb87LfoD1r4hy3xPAH+h5rnuntWj3X895zmuUye1zyXyYuafwb6FzTP6Yzx7eBf0jzH
+bLmX9V112Kpl9UWfo2FP9/CX2DhWzXvwL980BT8KwD1Y1R4BPQMjOKXGSa9HDQf+h2gUyDvBJ2O
Vv53xdROnQb33WaapZjaaI5Qgyo0nSs0g84RWkmV2t98oU5aqOVl2n2Dlv9XaCL5dfyjhCZRiWG6
nyvURR0Gj4sG0sbURmdqepbQC5BGkxYKbaFioefLmFGE99ULraX7dLj7Nf2WptOVSWcLXUXzhDZT
ndbXa7lJaAWdr+kFmrYq8/3t2n9Y6Grq0PpOZaarS9OI0EbqEbqS+nT8FwtdStt1PJcJXUhXarpL
092a7tF0r6Zf0fQqTa/W9BpNv6rptZp+TdPrNL1e0xs0vVHTfZrepOnNmt6i6a2a3qbp7Zp+XdM7
NP2Gpvs1vVPTb2p6l6Z3a3pA03s0vVfTg7p87tPl+Zimh7T+cV3+h3X5vqHL94+aviV0Bb2j5X/r
cCe0TIbZDtxCF5NHU6+mCZomapqkabKmKZr6DDPeqZoWaDpN0+maFgq1U5mmM/T7Z2r3cq2fpeXZ
Wp6j5Qotz9V0ntZXGmZ+erTcq2mf0CTq1/ImTbcaZru81GB74wIqUUwrKWqwPTGHSsikj8q8W0GP
yVhj0uX497jYEx4KKaYGvaTpb4QuoU+FzqCFiM+F3jmRmJ5NQchuxMuyG/Ftgj8v/LHsRQra4J6A
WZ/lRK1PRD85x2BaTu0G2yuzRM+0SWQvtQhNpDBoMsKtMdh+Mei7iukM+hNoGvLH4dKQ/rMNtmmS
6ceK6RR6VbFdk0RPCjXzw/SnQn30cy3/Rpn2z39pekToDDou9BxagXhHYfx9WjE16HtCTffROj+j
YV2cDXmMlsdALlS8n2vKWVoeq+WxWh6n5XFaHq/l8VrO1nK2jj9HyznaPaDlgHbP1XKulvO0nKf9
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
O+20+yudWn9qfNM4vhOdatoI8V0wQnwXjBDfBTq+C0aI77IRwl2m82W6864pz38dXeb38H6a5fFS
yIMVlTdAvJr6rReWnu9nYsPlfs1vKJsqVfPL0hZQrdNji/r+xjscrmjgd3QvevcsF9+4mp3AVtr/
iEvu5uLv8IlO1PcZ3+tx9fn+LuNAOfvMPWK3K39mNPC/tAnz0EuYZ3nHHVaJK0DjXSE37PSAV3VR
tuuIw6HyPehhrslGktHn+4P0Tx7x85+cZY+lOUenOT9/liNbdGw9ZiXkykj8pNgRiyHnid3wpDzP
jFmUXh3Wy+H6fL/nfRytS3EkeUJexJaA2BJ3Ko7tJzKu3yahscL2sM/XPSmyl8frtDky49rlfl8C
8t5Ipu3epO1uG38Fulw+vT2pr54lfdUmfgza0cVrC7ZHivCun+h7mH2FP5Y7i6koix9JWaRirErV
FZ4gVj3Jnqmh5/ZT35Mzgr5wBH3BCPrxI+jHid6hbY49XeadZJ4be31/ZB+qRPby5DwrdrZoK7dl
xs4WbTk2jLC+9+RMZ67dRWmo6WjgLT5fQ80VUv7xbBVbp6XqdZlb7r4ruT9tzhEFeh+X6EakoV6Z
aUiDU2/gKMbnoNpKV6aOlh9x2L5zWuXPioKOi+jKFT8rC9o2UtC1iZ4aGIXuU+Syuea6EqDZSFdu
HuNpPuenN11Z8rOZ+TZ2zbK9rcxU8V4oW6iF0Dl0SkM2c83J55bcCtnNr93W2q6gmI7iuklxXXJc
ty2uS43rdsZ1trhudVyn4rr8uM4X110W16XEdTviOoNi+ZkSz48zrmuP6xLiebwavfjXlKvvBPMp
ZZaRidXVGzRBJSpzhZ0FCym21jb9h1HT7J/3U9lvrm3Ir1f7Xau2UGytnhjXXRjXubQuqDbC2n+H
fEaWcsd1m+I6z0nv3oWWx+/mHpRlGyVpLTJi7+fdgH6fX5+3jrKeu8K6mhQ7d4Xl0IRysOty6Pel
DLVe0WRJbZpuPjlJzzFMtwDlHxlqwaf2odwR+lbzCPqWEfTzRtDPHkHfNIK+fAT9OSPol4ygP28E
faMeM0y79/td5nc6frFhU7FqSqdxWP8Up3EbfgX2V6Ly+6OBv3I5YST4pbSh/P9OJfNem1v6f9pp
3rNuhPd3jaBfP4K+ZwR9VPTmmZGil7vM30lBPpySD2e5mY9RpTK7YqZUuX6/rWzCZKq1K5lX+USa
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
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
