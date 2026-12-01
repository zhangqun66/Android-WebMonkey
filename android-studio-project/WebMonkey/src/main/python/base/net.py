# 第 11 期 fix23-py：新版（FongMi 新运行时）py 蜘蛛用的 NetAdapter / JsAdapter，
# 纯 Python 实现（requests + QuickJS wrapper），给 classic 加载器补上
# self.net / self.js。接口形状对照 FongMi/TV fongmi 分支
# chaquo/src/main/python/runtime/net.py（NetAdapter / JsAdapter）核实过，
# 但后端是 requests / QuickJS wrapper，不是 FongMi 的 Java Net / Js 门面，
# 所以有意只做样例（game_live）实际用到的那部分，其余明确报错不装成功。
#
# 样例实际用到的 net 方法（game_live.py + 3 个 helper）：
#   req x3、json x10、map x2、cached x11、openStream x2、stream x1、
#   sleep x1、connect x1（弹幕 websocket）、clearCache x1。
# 样例实际用到的 js 方法：eval x1（斗鱼签名，options 带 globals + 依赖 md5X）。
#
# options 字典的键是按样例实际写法实现的（已逐处核对）：
#   req/json：headers、params、method、postType（"json"）、data、timeout（毫秒）。
#   openStream：headers、timeout（毫秒）、callTimeout（接受，忽略）。
#   cached：ttl（毫秒）、stale、persist（接受，persist 只放内存，不落盘）。
#   connect：timeout、idle、reconnect、headers（见 connect 的说明）。
#   js.eval：globals。
# 没在样例里出现过的键（如 req 的 buffer）按 FongMi _parts 的语义实现，
# 但未经样例验证；未列出的键一律忽略，不报错。

import hashlib
import json
import re
import time

import requests


# ---------------------------------------------------------------------------
# 工具
# ---------------------------------------------------------------------------

def _milliseconds(value, name):
    """FongMi runtime/net.py 的 _milliseconds：只认 int 毫秒，不认 bool。"""
    if isinstance(value, bool) or not isinstance(value, int):
        raise TypeError("%s requires integer milliseconds" % name)
    if value < 0 or value > 9223372036854775807:
        raise ValueError("%s milliseconds must be between 0 and Long.MAX_VALUE" % name)
    return value


def _invalid_constant(value):
    raise ValueError("Invalid JSON constant: " + value)


def _timeout_seconds(options, default_ms=15000):
    """options 里的 timeout 是毫秒（样例 openStream 传 15000）；requests 要秒。"""
    timeout = options.get("timeout") if isinstance(options, dict) else None
    if timeout is None:
        return default_ms / 1000.0
    return _milliseconds(timeout, "timeout") / 1000.0


def _request_kwargs(url, options):
    """把新版 options（headers/params/method/postType/data/timeout）翻成 requests 参数。
    postType 的含义是按样例 + FongMi PR #403 标题（"Support Post raw Methods"）推断的：
    "json" = data 当 JSON 体发；"form" = data 当表单发；"raw" = data 当原始体发；
    不写 postType 时 dict 当表单、str/bytes 当原始体。样例只用了 "json"，其余未经验证。"""
    options = {} if options is None else options
    if not isinstance(options, dict):
        raise TypeError("Request requires an options dict")
    headers = options.get("headers")
    if headers is not None and not isinstance(headers, dict):
        raise TypeError("Request headers require a dict")
    params = options.get("params")
    if params is not None and not isinstance(params, dict):
        raise TypeError("Request params require a dict")
    method = options.get("method") or "GET"
    if not isinstance(method, str):
        raise TypeError("Request method requires a string")
    method = method.upper()
    data = options.get("data")
    post_type = options.get("postType")
    kwargs = {
        "method": method,
        "url": url,
        "headers": dict(headers) if headers else None,
        "params": params,
        "timeout": _timeout_seconds(options),
    }
    if data is not None:
        if post_type == "json":
            kwargs["json"] = data
        else:
            # "form" / "raw" / 缺省：都按 requests 的 data 发
            #（dict -> 表单，str/bytes -> 原始体）。
            kwargs["data"] = data
    if post_type is not None and post_type not in ("json", "form", "raw"):
        raise ValueError("Unknown postType: %s" % (post_type,))
    return kwargs


# ---------------------------------------------------------------------------
# StreamReader：openStream 返回的读端。样例只用这三个成员：
#   reader.code（int）、reader.close()、reader.read()（取下一块 bytes，无数据返 None）。
# ---------------------------------------------------------------------------

class StreamReader:
    def __init__(self, response):
        self._response = response
        self.code = response.status_code
        self._iterator = None

    def read(self):
        if self._iterator is None:
            self._iterator = self._response.iter_content(chunk_size=65536)
        try:
            return next(self._iterator)
        except StopIteration:
            return None

    def metadata(self):
        return json.dumps({
            "code": self.code,
            "headers": dict(self._response.headers),
            "contentType": self._response.headers.get("Content-Type", ""),
        }, ensure_ascii=False)

    def close(self):
        try:
            self._response.close()
        except Exception:
            pass


# ---------------------------------------------------------------------------
# NetAdapter：requests 版。req 返回新版 dict 形状
#   {"code", "headers", "contentType", "content"}（content 平时是 str，
#   options buffer==3 时是 bytes），不是 requests.Response。
#   json 返回解析后的 JSON 对象本身（和 FongMi 一样）。
# ---------------------------------------------------------------------------

class NetAdapter:
    def __init__(self):
        self._session = requests.Session()
        self._cache = {}  # key -> (json_text, expire_monotonic_seconds)

    # -- 基础请求 -----------------------------------------------------------

    def req(self, url, options=None):
        if not isinstance(url, str):
            raise TypeError("Request requires a URL string")
        kwargs = _request_kwargs(url, options)
        options = {} if options is None else options
        try:
            rsp = self._session.request(**kwargs)
        except requests.RequestException as error:
            # 样例用 response.get("error") 判断失败，所以网络错也返回 dict
            #（带 error、code 0），而不是抛出来。
            return {"code": 0, "headers": {}, "contentType": "", "content": "", "error": str(error)}
        content_type = rsp.headers.get("Content-Type", "")
        if options.get("buffer") == 3:
            content = rsp.content
        else:
            content = rsp.text
        result = {
            "code": rsp.status_code,
            "headers": dict(rsp.headers),
            "contentType": content_type,
            "content": content,
        }
        return result

    def json(self, url, options=None):
        # 和 FongMi 一样：返回解析后的 JSON 本身；网络错 / 非 JSON 直接抛，
        # 不包成 {"error": ...}（样例的 _douyu 只认接口 JSON 里的 error 字段）。
        kwargs = _request_kwargs(url, options)
        rsp = self._session.request(**kwargs)
        text = rsp.text
        try:
            return json.loads(text, parse_constant=_invalid_constant)
        except ValueError:
            raise ValueError("net.json: invalid JSON from %s (HTTP %s)" % (url, rsp.status_code))

    def getCookie(self, url):
        return self._session.cookies.get(url) if isinstance(url, str) else None

    def setCookie(self, url, cookie):
        if not isinstance(url, str) or not isinstance(cookie, str):
            raise TypeError("setCookie requires a URL string and cookie string")
        self._session.cookies.set("Cookie", cookie, domain=url)
        return True

    # -- map / cached / sleep ----------------------------------------------

    def map(self, items, mapper, limit=4):
        # FongMi 要求 list + callable + 正整数 limit；我们顺序执行，
        # 样例的 map 只有 2~3 项，不值得上线程池。
        if not isinstance(items, list) or not callable(mapper) or type(limit) is not int or not 1 <= limit <= 2147483647:
            raise ValueError("map requires a list, callable mapper and positive limit")
        return [mapper(item, index) for index, item in enumerate(list(items))]

    def cached(self, key, options, loader):
        return json.loads(self.cachedText(key, options, loader), parse_constant=_invalid_constant)

    def cachedText(self, key, options, loader):
        if not isinstance(key, str) or not key:
            raise ValueError("cached requires a nonempty string key")
        if not isinstance(options, dict):
            raise TypeError("cached requires an options dict")
        ttl = options.get("ttl")
        _milliseconds(ttl, "cached")
        for flag in ("stale", "persist"):
            if flag in options and not isinstance(options[flag], bool):
                raise TypeError("cached %s requires a boolean" % flag)
        if not callable(loader):
            raise TypeError("cached requires a callable loader")
        now = time.monotonic()
        entry = self._cache.get(key)
        if entry is not None:
            text, expire = entry
            if now < expire:
                return text
            if options.get("stale") is True:
                # stale=True：先返回旧值，后台刷一次（失败就下次再说）。
                # 样例全部是 stale=False，走不到这里。
                import threading

                def _refresh():
                    try:
                        fresh = loader()
                        self._cache[key] = (
                            json.dumps(fresh, ensure_ascii=False, separators=(",", ":"), allow_nan=False),
                            time.monotonic() + ttl / 1000.0,
                        )
                    except Exception:
                        pass

                threading.Thread(target=_refresh, daemon=True).start()
                return text
        value = loader()
        text = json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        # persist=True 也只放内存（不落盘），下次启动重取；已在 APPLY 里说明。
        self._cache[key] = (text, time.monotonic() + ttl / 1000.0)
        return text

    def refresh(self, key, options, loader):
        if not isinstance(key, str) or not key or not isinstance(options, dict) or not callable(loader):
            raise ValueError("refresh requires a key, options and callable loader")
        ttl = options.get("ttl")
        _milliseconds(ttl, "refresh")
        value = loader()
        text = json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        self._cache[key] = (text, time.monotonic() + ttl / 1000.0)
        return value

    def peek(self, key):
        entry = self._cache.get(key)
        if entry is None:
            return None
        text, expire = entry
        if time.monotonic() >= expire:
            return None
        return json.loads(text, parse_constant=_invalid_constant)

    def clearCache(self, key=None):
        if key is None:
            self._cache.clear()
        else:
            self._cache.pop(key, None)

    def sleep(self, ms):
        time.sleep(_milliseconds(ms, "sleep") / 1000.0)

    # -- 流 ------------------------------------------------------------------

    def openStream(self, url, options=None):
        # 样例只用 headers / timeout（毫秒）/ callTimeout（接受，忽略：
        # requests 没有对等的单次调用总时限）。
        if not isinstance(url, str) or (options is not None and not isinstance(options, dict)):
            raise TypeError("Stream requires a URL and options dict")
        options = {} if options is None else options
        headers = options.get("headers")
        if headers is not None and not isinstance(headers, dict):
            raise TypeError("Stream headers require a dict")
        rsp = self._session.get(url, headers=headers, timeout=_timeout_seconds(options), stream=True)
        return StreamReader(rsp)

    def stream(self, source, options=None):
        # 样例只走生成器分支：localProxy 把 flv_stream 生成器包成流返回。
        # 返回的 dict 形状和 FongMi 一致；但“流”最终要由宿主 9978 代理服务
        # 拿去喂播放器——我们没有那个服务，所以 localProxy 的直播路仍堵在 9978，
        # 见 APPLY。这里只保证形状正确，不假装能播。
        if isinstance(source, str):
            body = self.openStream(source, options)
            result = json.loads(body.metadata())
        else:
            if options is not None and (not isinstance(options, dict) or options):
                raise TypeError("Stream body does not accept request options")
            if isinstance(source, (bytes, bytearray, memoryview, dict)):
                raise TypeError("Stream body requires a byte iterable")
            body = source
            result = {"code": 200, "headers": {}, "contentType": "application/octet-stream"}
        result["stream"] = body
        return result

    # -- 未实现（样例不用，明确报错，不装成功）-------------------------------

    def connect(self, url, options, callback):
        # 弹幕 websocket。pip 列表里没有 websocket 客户端，requests 也做不了
        # websocket；手写 stdlib websocket 超出本轮范围。弹幕只是叠加层，
        # 不影响播正片，所以这里明确报错不断言成功。需要弹幕再单独立项。
        raise RuntimeError(
            "net.connect (websocket) is not implemented: no websocket client "
            "is bundled; danmaku needs a separate websocket implementation"
        )

    def batch(self, requests_list, limit=4):
        raise RuntimeError("net.batch is not implemented in this adapter")

    def download(self, url, path, options=None):
        raise RuntimeError("net.download is not implemented in this adapter")

    def ws(self, url, options=None):
        raise RuntimeError("net.ws is not implemented in this adapter")

    def session(self):
        raise RuntimeError("net.session is not implemented in this adapter")

    def close(self):
        try:
            self._session.close()
        except Exception:
            pass

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        self.close()


# ---------------------------------------------------------------------------
# JsAdapter：QuickJS wrapper 版。API 逐项对 wrapper-java-3.2.3 的 jar 核实过：
#   QuickJSContext.create() / evaluate(String) -> Object /
#   getGlobalObject() -> JSObject / setProperty(JSObject, String, Object) /
#   stringify(JSObject) -> String / parseJSON(String) -> JSObject / destroy()。
# eval 每次建一个新 context（斗鱼签名 5 秒缓存一次，开销可忽略），用完销毁，
# 不留跨调用的状态，也不碰线程安全。md5X 按 FongMi Global.java 预定义：
#   md5X(text) -> MD5 十六进制小写（Crypto.md5）。
# ---------------------------------------------------------------------------

def _md5_function():
    """返回一个 JSCallFunction（dynamic_proxy），供 QuickJS 里调 md5X。
    按 FongMi net.py 里 Mapper/Loader/Listener 的 dynamic_proxy 写法。"""
    from java import dynamic_proxy, jclass

    JSCallFunction = jclass("com.whl.quickjs.wrapper.JSCallFunction")

    class _Md5CallFunction(dynamic_proxy(JSCallFunction)):
        def call(self, args):
            text = ""
            try:
                if args is not None and len(args) > 0:
                    text = args[0]
            except Exception:
                text = ""
            return hashlib.md5(str(text).encode("utf-8")).hexdigest()

    return _Md5CallFunction()


def _to_js(ctx, value):
    """Python 值 -> QuickJS 全局属性值。str/int/float/bool 直传；
    dict/list 先 json.dumps 再 parseJSON；其余类型明确报错。"""
    if value is None or isinstance(value, (str, bool, int, float)):
        return value
    if isinstance(value, (dict, list)):
        text = json.dumps(value, ensure_ascii=False, allow_nan=False)
        return ctx.parseJSON(text)
    raise TypeError("js global value type not supported: %s" % type(value).__name__)


def _from_js(result):
    """QuickJS evaluate 的返回值 -> Python 值。字符串/数字/布尔直出；
    JS 对象用 stringify 转 JSON 再解析；其余原样返回。"""
    if result is None or isinstance(result, (str, bool, int, float)):
        return result
    stringify = getattr(result, "stringify", None)
    if callable(stringify):
        try:
            return json.loads(stringify(), parse_constant=_invalid_constant)
        except Exception:
            return str(result)
    return result


class JsAdapter:
    def __init__(self):
        pass

    def eval(self, source, options=None):
        # 和 FongMi runtime/net.py JsAdapter.eval 一致的签名与校验。
        if not isinstance(source, str) or (options is not None and not isinstance(options, dict)):
            raise TypeError("Script requires source and an options dict")
        from java import jclass

        QuickJSContext = jclass("com.whl.quickjs.wrapper.QuickJSContext")
        ctx = QuickJSContext.create()
        try:
            glob = ctx.getGlobalObject()
            ctx.setProperty(glob, "md5X", _md5_function())
            if options:
                for key, value in (options.get("globals") or {}).items():
                    if not isinstance(key, str):
                        raise TypeError("js global name requires a string")
                    ctx.setProperty(glob, key, _to_js(ctx, value))
            return _from_js(ctx.evaluate(source))
        finally:
            try:
                ctx.destroy()
            except Exception:
                pass
